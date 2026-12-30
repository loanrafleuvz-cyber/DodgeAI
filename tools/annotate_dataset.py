#!/usr/bin/env python3
"""Small offline YOLO box annotator for DodgeAI's five classes."""
import argparse
from pathlib import Path
import tkinter as tk
from tkinter import messagebox
from PIL import Image, ImageTk

CLASSES = ["PLAYER", "ENEMY", "ALLY", "ENEMY_PROJECTILE", "ALLY_PROJECTILE"]
COLORS = ["#32dc6e", "#ff4b4b", "#419bff", "#ffd22d", "#8ab8ff"]

class Annotator:
    def __init__(self, images: Path, labels: Path, max_w: int, max_h: int):
        self.images_dir, self.labels_dir = images, labels
        self.labels_dir.mkdir(parents=True, exist_ok=True)
        self.files = sorted(p for p in images.iterdir() if p.suffix.lower() in {".jpg", ".jpeg", ".png"})
        if not self.files:
            raise SystemExit(f"Aucune image trouvée dans {images}")
        self.index, self.selected = 0, 0
        self.boxes = []
        self.drag_start = None
        self.scale = 1.0
        self.offset = (0, 0)
        self.photo = None
        self.root = tk.Tk()
        self.root.title("DodgeAI — annotation YOLO")
        self.root.geometry(f"{max_w+24}x{max_h+110}")
        self.info = tk.StringVar()
        self.help = tk.StringVar()
        top = tk.Frame(self.root); top.pack(fill="x")
        tk.Label(top, textvariable=self.info, anchor="w").pack(fill="x")
        tk.Label(top, textvariable=self.help, anchor="w", fg="#555").pack(fill="x")
        self.canvas = tk.Canvas(self.root, width=max_w, height=max_h, bg="#20242b", cursor="cross")
        self.canvas.pack(expand=True)
        self.canvas.bind("<ButtonPress-1>", self.start_box)
        self.canvas.bind("<B1-Motion>", self.drag_box)
        self.canvas.bind("<ButtonRelease-1>", self.finish_box)
        self.root.bind("<Key>", self.key)
        self.load()
        self.root.mainloop()

    def label_path(self):
        return self.labels_dir / (self.files[self.index].stem + ".txt")

    def load(self):
        self.image = Image.open(self.files[self.index]).convert("RGB")
        self.w, self.h = self.image.size
        self.boxes = []
        path = self.label_path()
        if path.exists():
            for line in path.read_text(encoding="utf-8").splitlines():
                parts = line.split()
                if len(parts) != 5: continue
                cls, xc, yc, bw, bh = map(float, parts)
                self.boxes.append((int(cls), (xc-bw/2)*self.w, (yc-bh/2)*self.h,
                                   (xc+bw/2)*self.w, (yc+bh/2)*self.h))
        self.draw()

    def draw(self):
        cw, ch = int(self.canvas["width"]), int(self.canvas["height"])
        self.scale = min(cw/self.w, ch/self.h)
        dw, dh = int(self.w*self.scale), int(self.h*self.scale)
        self.offset = ((cw-dw)//2, (ch-dh)//2)
        shown = self.image.resize((dw, dh), Image.Resampling.LANCZOS)
        self.photo = ImageTk.PhotoImage(shown)
        self.canvas.delete("all")
        ox, oy = self.offset
        self.canvas.create_image(ox, oy, image=self.photo, anchor="nw")
        for cls, x1, y1, x2, y2 in self.boxes:
            color = COLORS[cls]
            self.canvas.create_rectangle(ox+x1*self.scale, oy+y1*self.scale,
                ox+x2*self.scale, oy+y2*self.scale, outline=color, width=2)
            self.canvas.create_text(ox+x1*self.scale+3, oy+y1*self.scale+3,
                text=CLASSES[cls], fill=color, anchor="nw")
        self.info.set(f"{self.index+1}/{len(self.files)}  {self.files[self.index].name}  |  {self.w}×{self.h}  |  {len(self.boxes)} boîte(s)")
        self.help.set(f"Classe : {self.selected} {CLASSES[self.selected]}   |   0-4 choisir classe • glisser dessiner • Suppr retirer dernière • S enregistrer • ←/→ image • E image vide")
    def image_point(self, event):
        ox, oy = self.offset
        x, y = (event.x-ox)/self.scale, (event.y-oy)/self.scale
        return max(0,min(self.w,x)), max(0,min(self.h,y))
    def start_box(self, event):
        self.drag_start = self.image_point(event)
    def drag_box(self, event):
        if self.drag_start is None: return
        self.draw()
        x1,y1=self.drag_start; x2,y2=self.image_point(event); ox,oy=self.offset
        self.canvas.create_rectangle(ox+x1*self.scale,oy+y1*self.scale,ox+x2*self.scale,oy+y2*self.scale,
                                     outline=COLORS[self.selected],width=2,dash=(5,3))
    def finish_box(self, event):
        if self.drag_start is None: return
        x1,y1=self.drag_start; x2,y2=self.image_point(event); self.drag_start=None
        if abs(x2-x1)>=3 and abs(y2-y1)>=3:
            self.boxes.append((self.selected,min(x1,x2),min(y1,y2),max(x1,x2),max(y1,y2)))
        self.draw()
    def save(self):
        lines=[]
        for cls,x1,y1,x2,y2 in self.boxes:
            xc=((x1+x2)/2)/self.w; yc=((y1+y2)/2)/self.h
            bw=(x2-x1)/self.w; bh=(y2-y1)/self.h
            lines.append(f"{cls} {xc:.6f} {yc:.6f} {bw:.6f} {bh:.6f}")
        self.label_path().write_text("\n".join(lines)+("\n" if lines else ""),encoding="utf-8")
    def key(self,event):
        k=event.keysym.lower()
        if k in ["0","1","2","3","4"]:
            self.selected=int(k); self.draw()
        elif k in ["s"]:
            self.save(); self.draw()
        elif k in ["right","n"]:
            self.save(); self.index=min(len(self.files)-1,self.index+1); self.load()
        elif k in ["left","p"]:
            self.save(); self.index=max(0,self.index-1); self.load()
        elif k in ["backspace","delete"]:
            if self.boxes: self.boxes.pop()
            self.draw()
        elif k=="e":
            self.boxes=[]; self.save(); self.draw()
        elif k=="q":
            self.save(); self.root.destroy()

if __name__ == "__main__":
    ap=argparse.ArgumentParser()
    ap.add_argument("--images",default="dataset/images/raw")
    ap.add_argument("--labels",default="dataset/labels/raw")
    ap.add_argument("--width",type=int,default=1280)
    ap.add_argument("--height",type=int,default=720)
    a=ap.parse_args()
    Annotator(Path(a.images),Path(a.labels),a.width,a.height)
