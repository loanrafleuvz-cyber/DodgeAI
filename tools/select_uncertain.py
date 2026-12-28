#!/usr/bin/env python3
"""Rank gameplay frames for human review; this does NOT train or auto-label."""
import argparse, csv, shutil
from pathlib import Path
from ultralytics import YOLO
p=argparse.ArgumentParser()
p.add_argument("--weights",required=True)
p.add_argument("--images",default="dataset/inbox")
p.add_argument("--out",default="dataset/review_queue")
p.add_argument("--max-samples",type=int,default=200)
p.add_argument("--imgsz",type=int,default=640)
p.add_argument("--conf",type=float,default=0.05)
a=p.parse_args()
src=Path(a.images); out=Path(a.out); image_out=out/"images"
if not src.is_dir(): raise SystemExit(f"Image folder not found: {src}")
image_out.mkdir(parents=True,exist_ok=True)
model=YOLO(a.weights)
ranked=[]
for path in sorted(src.iterdir()):
    if path.suffix.lower() not in {".jpg",".jpeg",".png"}: continue
    result=model.predict(source=str(path),imgsz=a.imgsz,conf=a.conf,verbose=False)[0]
    confs=result.boxes.conf.tolist() if result.boxes is not None else []
    min_conf=min(confs) if confs else 0.0
    score=(1.0-min_conf) + (0.15 if not confs else 0.0)
    ranked.append((score,path,min_conf,len(confs)))
ranked.sort(key=lambda x:x[0],reverse=True)
selected=ranked[:max(0,a.max_samples)]
with (out/"review_manifest.csv").open("w",newline="",encoding="utf-8") as f:
    w=csv.writer(f); w.writerow(["image","review_score","min_confidence","detections","status"])
    for score,path,mc,n in selected:
        shutil.copy2(path,image_out/path.name)
        w.writerow([path.name,f"{score:.4f}",f"{mc:.4f}",n,"NEEDS_HUMAN_REVIEW"])
print(f"{len(selected)} uncertain candidates copied to {image_out}. No labels were generated.")
