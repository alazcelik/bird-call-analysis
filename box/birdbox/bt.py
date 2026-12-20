"""Bluetooth: registers an RFCOMM serial-port service with BlueZ over D-Bus, keeps the box
discoverable under its name, and hands each phone connection to the Hub.

Needs the Debian packages bluez, python3-dbus and python3-gi (install.sh installs them; the venv is
created with --system-site-packages so it can import them). The phone connects without pairing
(insecure RFCOMM); the 4-digit code on the screen is checked by the protocol instead.
"""
import os
import socket
import threading

SERVICE_UUID = "8f3c2a71-5b9e-4d1a-9c47-2e6b8d0f1a35"
PROFILE_PATH = "/org/birdbox/profile"
AGENT_PATH = "/org/birdbox/agent"
CHANNEL = 22


def start(hub, name):
    """Starts Bluetooth in a background thread. Returns False (and says why) if it can't."""
    try:
        import dbus  # noqa: F401
        import dbus.mainloop.glib  # noqa: F401
        import dbus.service  # noqa: F401
        from gi.repository import GLib  # noqa: F401
    except ImportError as e:
        print(f"Bluetooth off: {e} (install python3-dbus and python3-gi)", flush=True)
        return False
    ok = threading.Event()
    threading.Thread(target=_run, args=(hub, name, ok), daemon=True, name="bluetooth").start()
    ok.wait(10)
    return ok.is_set()


def _run(hub, name, ok):
    import dbus
    import dbus.mainloop.glib
    import dbus.service
    from gi.repository import GLib

    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    bus = dbus.SystemBus()

    class Profile(dbus.service.Object):
        @dbus.service.method("org.bluez.Profile1", in_signature="", out_signature="")
        def Release(self):
            pass

        @dbus.service.method("org.bluez.Profile1", in_signature="oha{sv}", out_signature="")
        def NewConnection(self, device, fd, props):
            fd = os.dup(fd.take())
            sock = socket.socket(fileno=fd)
            sock.setblocking(True)
            peer = "bluetooth " + str(device).rsplit("/", 1)[-1].replace("dev_", "").replace("_", ":")
            threading.Thread(target=_serve_bt, args=(hub, sock, peer), daemon=True).start()

        @dbus.service.method("org.bluez.Profile1", in_signature="o", out_signature="")
        def RequestDisconnection(self, device):
            pass

    class Agent(dbus.service.Object):
        """Accepts pairing without a PIN if a phone insists on pairing ("just works")."""

        @dbus.service.method("org.bluez.Agent1", in_signature="", out_signature="")
        def Release(self):
            pass

        @dbus.service.method("org.bluez.Agent1", in_signature="ou", out_signature="")
        def RequestConfirmation(self, device, passkey):
            pass

        @dbus.service.method("org.bluez.Agent1", in_signature="o", out_signature="")
        def RequestAuthorization(self, device):
            pass

        @dbus.service.method("org.bluez.Agent1", in_signature="os", out_signature="")
        def AuthorizeService(self, device, uuid):
            pass

        @dbus.service.method("org.bluez.Agent1", in_signature="", out_signature="")
        def Cancel(self):
            pass

    try:
        Profile(bus, PROFILE_PATH)
        Agent(bus, AGENT_PATH)
        manager = dbus.Interface(bus.get_object("org.bluez", "/org/bluez"), "org.bluez.ProfileManager1")
        manager.RegisterProfile(PROFILE_PATH, SERVICE_UUID, {
            "Name": "BirdBox", "Role": "server", "Channel": dbus.UInt16(CHANNEL),
            "RequireAuthentication": False, "RequireAuthorization": False, "AutoConnect": False,
        })
        agents = dbus.Interface(bus.get_object("org.bluez", "/org/bluez"), "org.bluez.AgentManager1")
        agents.RegisterAgent(AGENT_PATH, "NoInputNoOutput")
        agents.RequestDefaultAgent(AGENT_PATH)
        _adapter_setup(bus, name)
    except dbus.exceptions.DBusException as e:
        print(f"Bluetooth off: {e.get_dbus_message()}", flush=True)
        return
    print(f"Bluetooth on: discoverable as {name!r}", flush=True)
    ok.set()

    # BlueZ sometimes drops "discoverable" (e.g. after a phone disconnects): reassert it.
    def keep_discoverable():
        try:
            _adapter_setup(bus, name)
        except Exception:
            pass
        return True

    GLib.timeout_add_seconds(60, keep_discoverable)
    GLib.MainLoop().run()


def _adapter_setup(bus, name):
    import dbus

    om = dbus.Interface(bus.get_object("org.bluez", "/"), "org.freedesktop.DBus.ObjectManager")
    for path, ifaces in om.GetManagedObjects().items():
        if "org.bluez.Adapter1" not in ifaces:
            continue
        props = dbus.Interface(bus.get_object("org.bluez", path), "org.freedesktop.DBus.Properties")
        a = ifaces["org.bluez.Adapter1"]
        if not a.get("Powered"):
            props.Set("org.bluez.Adapter1", "Powered", dbus.Boolean(True))
        if str(a.get("Alias", "")) != name:
            props.Set("org.bluez.Adapter1", "Alias", dbus.String(name))
        props.Set("org.bluez.Adapter1", "DiscoverableTimeout", dbus.UInt32(0))
        props.Set("org.bluez.Adapter1", "PairableTimeout", dbus.UInt32(0))
        if not a.get("Discoverable"):
            props.Set("org.bluez.Adapter1", "Discoverable", dbus.Boolean(True))
        if not a.get("Pairable"):
            props.Set("org.bluez.Adapter1", "Pairable", dbus.Boolean(True))
        return


def _serve_bt(hub, sock, peer):
    rfile, wfile = sock.makefile("rb"), sock.makefile("wb")
    try:
        hub.serve(rfile, wfile, peer)
    finally:
        for f in (rfile, wfile, sock):
            try:
                f.close()
            except OSError:
                pass
