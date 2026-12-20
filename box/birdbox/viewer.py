"""Shows the birdbox dashboard full screen on a Raspberry Pi desktop.

When the Pi runs a desktop, the desktop owns the screen, so the birdbox service draws its dashboard
into /run/birdbox/screen.png and this small window shows it (refreshed twice a second).
Started automatically at login (installed by install.sh); run `birdbox-screen` to start it by hand.
Double-click or press Escape to close it; the box keeps recording either way.
"""
import argparse
import sys
import tkinter as tk
from pathlib import Path


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--image", default="/run/birdbox/screen.png")
    ap.add_argument("--windowed", action="store_true", help="a normal window instead of full screen")
    a = ap.parse_args(argv)
    try:
        from PIL import Image, ImageTk
    except ImportError:
        print("needs Pillow (python3-pil)", file=sys.stderr)
        return 1

    root = tk.Tk()
    root.title("birdbox")
    root.configure(bg="black", cursor="none")
    if not a.windowed:
        root.attributes("-fullscreen", True)
    label = tk.Label(root, bg="black", fg="#8c96a6", text="waiting for birdbox…", font=("DejaVu Sans", 14))
    label.pack(expand=True, fill="both")
    root.bind("<Escape>", lambda e: root.destroy())
    label.bind("<Double-Button-1>", lambda e: root.destroy())
    state = {"mtime": 0.0, "photo": None}
    path = Path(a.image)

    def refresh():
        try:
            m = path.stat().st_mtime
            if m != state["mtime"]:
                img = Image.open(path)
                img.load()
                w, h = max(root.winfo_width(), 1), max(root.winfo_height(), 1)
                if w > 1 and h > 1:
                    scale = min(w / img.width, h / img.height)
                    img = img.resize((max(1, int(img.width * scale)), max(1, int(img.height * scale))))
                state["photo"] = ImageTk.PhotoImage(img)
                label.configure(image=state["photo"], text="")
                state["mtime"] = m
        except (OSError, ValueError):
            pass  # not written yet, or being replaced
        root.after(500, refresh)

    refresh()
    root.mainloop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
