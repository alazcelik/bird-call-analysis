"""The phone link: newline-delimited JSON over Bluetooth RFCOMM or TCP (see PROTOCOL.md).

Each connection gets its own thread. Requests are answered in order; captures and status are
pushed to every connection that has said hello."""
import base64
import datetime as dt
import json
import queue
import socket
import threading
import time

from . import __version__
from .media import compressed, thumb
from .state import cpu_temp, disk_free_mb, throttled

PROTOCOL = 1
MAX_LINE = 256 * 1024
STATUS_EVERY_S = 5.0


class Hub:
    def __init__(self, cfg, state, store):
        self.cfg, self.state, self.store = cfg, state, store
        self.conns = set()
        self.lock = threading.Lock()
        store.on_change = self.event_changed
        threading.Thread(target=self._status_loop, daemon=True, name="status-push").start()

    # --- status ---------------------------------------------------------------------------------
    def status(self):
        st, cfg = self.state, self.cfg
        now = time.time()
        day0 = dt.datetime.combine(dt.date.today(), dt.time()).timestamp()
        today, total = self.store.counts(day0, day0 + 86400)
        under_now, under_since_boot = throttled()
        return {
            "time": round(now, 1), "time_ok": st.time_ok(), "uptime_s": int(now - st.t_start),
            "recording": st.mic_ok and not st.paused, "paused": st.paused,
            "mic": {"ok": st.mic_ok, "name": st.mic_name},
            "level_db": round(st.level_db, 1),
            "latitude": cfg.latitude, "longitude": cfg.longitude, "location_source": st.location_source,
            "today": today, "total_captures": total, "last_event": st.last_event,
            "disk_free_mb": disk_free_mb(cfg.data_dir), "cpu_temp_c": cpu_temp(),
            "power_ok": not under_now, "power_warning": under_since_boot,
            "clients": st.clients, "settings": st.settings(),
        }

    def _status_loop(self):
        while True:
            time.sleep(STATUS_EVERY_S)
            if self.conns:
                self.push({"push": "status", "status": self.status()})

    # --- pushes ---------------------------------------------------------------------------------
    def event_changed(self, entry_id):
        ev = self.store.event(entry_id)
        if ev is None:
            return
        st = self.state
        st.last_event = ev
        with self.lock:  # newest first, one row per capture
            rest = [e for e in st.recent if e["id"] != ev["id"]]
            st.recent.clear()
            st.recent.extend(sorted(rest + [ev], key=lambda e: -e["id"])[:st.recent.maxlen])
        self.push({"push": "event", "event": ev})

    def push(self, msg):
        with self.lock:
            conns = [c for c in self.conns if c.ready]
        for c in conns:
            c.send(msg)

    def add(self, conn):
        with self.lock:
            self.conns.add(conn)
            self.state.clients = len(self.conns)

    def remove(self, conn):
        with self.lock:
            self.conns.discard(conn)
            self.state.clients = len(self.conns)

    # --- one connection -------------------------------------------------------------------------
    def serve(self, rfile, wfile, peer, on_close=None):
        """Runs a connection until it closes. rfile/wfile are binary file objects."""
        conn = Conn(self, wfile, peer)
        self.add(conn)
        print(f"phone connected: {peer}", flush=True)
        try:
            while True:
                line = rfile.readline(MAX_LINE + 1)
                if not line:
                    break
                if len(line) > MAX_LINE:
                    conn.send({"ok": False, "error": "bad_args", "message": "line too long"})
                    break
                line = line.strip()
                if line:
                    conn.handle(line)
        except (OSError, ValueError) as e:
            print(f"phone {peer}: {e}", flush=True)
        finally:
            self.remove(conn)
            conn.close()
            if on_close:
                on_close()
            print(f"phone disconnected: {peer}", flush=True)


class Conn:
    """Writes go through a queue and a writer thread, so a slow Bluetooth link never blocks the
    listening loop. Pushes are dropped (not replies) when a phone falls far behind."""

    def __init__(self, hub, wfile, peer):
        self.hub, self.wfile, self.peer = hub, wfile, peer
        self.ready = False
        self.closed = False
        self.out = queue.Queue(maxsize=200)
        threading.Thread(target=self._writer, daemon=True, name=f"write {peer}").start()

    def send(self, msg):
        if self.closed:
            return
        data = (json.dumps(msg, separators=(",", ":")) + "\n").encode()
        if "push" in msg:
            try:
                self.out.put_nowait(data)
            except queue.Full:
                pass
        else:
            self.out.put(data)

    def _writer(self):
        while True:
            data = self.out.get()
            if data is None:
                return
            try:
                self.wfile.write(data)
                self.wfile.flush()
            except (OSError, ValueError):
                self.closed = True
                return

    def close(self):
        self.closed = True
        try:
            self.out.put_nowait(None)
        except queue.Full:
            pass

    def handle(self, line: bytes):
        try:
            req = json.loads(line)
            if not isinstance(req, dict):
                raise ValueError
        except ValueError:
            self.send({"ok": False, "error": "bad_args", "message": "not a JSON object"})
            return
        rid, cmd = req.get("id"), req.get("cmd")
        try:
            if cmd == "hello":
                res = self.hello(req)
            elif not self.ready:
                raise Problem("need_hello", "say hello with the code first")
            else:
                fn = getattr(self, "cmd_" + str(cmd), None)
                if fn is None:
                    raise Problem("unknown_cmd", f"unknown command {cmd!r}")
                res = fn(req)
            self.send({"id": rid, "ok": True, **res})
        except Problem as p:
            self.send({"id": rid, "ok": False, "error": p.code, "message": p.message})
        except (ValueError, TypeError, KeyError) as e:
            self.send({"id": rid, "ok": False, "error": "bad_args", "message": str(e)})
        except Exception as e:
            print("request failed:", repr(e), flush=True)
            self.send({"id": rid, "ok": False, "error": "internal", "message": str(e)})

    # --- commands -------------------------------------------------------------------------------
    def hello(self, req):
        hub = self.hub
        if hub.cfg.require_code and str(req.get("code", "")).strip() != hub.state.code:
            raise Problem("bad_code", "wrong code: use the 4 digits shown on the box screen")
        self.ready = True
        return {"box": {"name": hub.cfg.box_name, "id": hub.state.box_id, "version": __version__,
                        "protocol": PROTOCOL}, "status": hub.status()}

    def cmd_status(self, req):
        return {"status": self.hub.status()}

    def cmd_events(self, req):
        after = int(req.get("after_id", 0))
        limit = max(1, min(int(req.get("limit", 100)), 500))
        events, more = self.hub.store.events(after, limit)
        return {"events": events, "more": more}

    def cmd_thumb(self, req):
        path = self.hub.store.clip_path(int(req["capture"]))
        if path is None:
            raise Problem("not_found", "no clip for this capture")
        return {"format": "jpeg", "image": base64.b64encode(thumb(path).read_bytes()).decode()}

    def cmd_clip(self, req):
        path = self.hub.store.clip_path(int(req["capture"]))
        if path is None:
            raise Problem("not_found", "no clip for this capture")
        data = compressed(path).read_bytes()
        offset = max(0, int(req.get("offset", 0)))
        size = max(1, min(int(req.get("size", 49152)), 131072))
        part = data[offset:offset + size]
        return {"format": "webm-opus", "total": len(data), "offset": offset,
                "data": base64.b64encode(part).decode()}

    def cmd_set(self, req):
        st = self.hub.state
        changes = {k: req[k] for k in ("paused", "threshold", "watch_list", "unknown_sounds", "latitude", "longitude")
                   if k in req}
        st.apply(changes)
        if "time" in req:
            t = float(req["time"])
            if t < 1.6e9:
                raise ValueError("time looks wrong")
            if st.set_time(t):
                print("clock set from the phone", flush=True)
        return {"status": self.hub.status()}

    def cmd_summary(self, req):
        day = dt.date.fromisoformat(req["day"]) if req.get("day") else dt.date.today()
        return self.hub.store.summary(day)


class Problem(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code, self.message = code, message


def serve_tcp(hub, port, host="0.0.0.0"):
    """Listens on a TCP port in a background thread. Returns the listening socket."""
    srv = socket.create_server((host, port), reuse_port=False)
    srv.settimeout(None)

    def loop():
        while True:
            try:
                sock, addr = srv.accept()
            except OSError:
                return
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            threading.Thread(target=_run_socket, args=(hub, sock, f"tcp {addr[0]}"), daemon=True).start()

    threading.Thread(target=loop, daemon=True, name="tcp-accept").start()
    return srv


def _run_socket(hub, sock, peer):
    rfile, wfile = sock.makefile("rb"), sock.makefile("wb")
    try:
        hub.serve(rfile, wfile, peer)
    finally:
        for f in (rfile, wfile, sock):
            try:
                f.close()
            except OSError:
                pass
