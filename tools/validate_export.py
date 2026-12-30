#!/usr/bin/env python3
"""Evaluate best.pt and export candidates; Android integration is separate."""
import argparse
from pathlib import Path
from ultralytics import YOLO
p=argparse.ArgumentParser(); p.add_argument('--weights',default='runs/detect/dodgeai_v05/weights/best.pt'); p.add_argument('--data',default='configs/brawl_stars.yaml'); p.add_argument('--imgsz',type=int,default=640); a=p.parse_args()
weights=Path(a.weights)
if not weights.exists(): raise SystemExit(f'Weights not found: {weights}')
m=YOLO(str(weights)); metrics=m.val(data=a.data,imgsz=a.imgsz,plots=True)
print(f'mAP50={metrics.box.map50:.4f} mAP50-95={metrics.box.map:.4f}')
for fmt in ('onnx','tflite'):
    try: print(f'{fmt}: {m.export(format=fmt,imgsz=a.imgsz)}')
    except Exception as e: print(f'{fmt} export skipped: {e}')
