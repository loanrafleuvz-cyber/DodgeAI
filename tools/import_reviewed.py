#!/usr/bin/env python3
"""Import only human-reviewed YOLO labels into the raw training dataset."""
import argparse, shutil
from pathlib import Path
p=argparse.ArgumentParser()
p.add_argument("--images",default="dataset/review_queue/images")
p.add_argument("--labels",default="dataset/review_queue/labels")
p.add_argument("--dest-images",default="dataset/images/raw")
p.add_argument("--dest-labels",default="dataset/labels/raw")
a=p.parse_args()
imgs=Path(a.images); labs=Path(a.labels); di=Path(a.dest_images); dl=Path(a.dest_labels)
di.mkdir(parents=True,exist_ok=True); dl.mkdir(parents=True,exist_ok=True)
allowed={".jpg",".jpeg",".png"}; imported=0
for image in sorted(imgs.iterdir()):
    if image.suffix.lower() not in allowed: continue
    label=labs/(image.stem+".txt")
    if not label.is_file(): continue
    for line_no,line in enumerate(label.read_text(encoding="utf-8").splitlines(),1):
        parts=line.split()
        if len(parts)!=5: raise SystemExit(f"{label}:{line_no}: expected 5 YOLO fields")
        cls=int(parts[0]); vals=[float(v) for v in parts[1:]]
        if cls not in range(5) or any(v<0 or v>1 for v in vals):
            raise SystemExit(f"{label}:{line_no}: invalid class or normalized coordinate")
        if vals[2]<=0 or vals[3]<=0: raise SystemExit(f"{label}:{line_no}: box width/height must be > 0")
    target_i=di/image.name; target_l=dl/label.name
    if target_i.exists() or target_l.exists(): raise SystemExit(f"Refusing to overwrite existing sample: {image.name}")
    shutil.copy2(image,target_i); shutil.copy2(label,target_l); imported+=1
print(f"Imported {imported} reviewed image/label pairs. Unreviewed predictions were not imported.")
