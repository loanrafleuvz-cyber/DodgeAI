#!/usr/bin/env python3
"""Extract full-resolution gameplay frames for manual YOLO annotation."""
import argparse
import cv2
from pathlib import Path
p=argparse.ArgumentParser()
p.add_argument('--video',required=True); p.add_argument('--out',default='dataset/images/raw')
p.add_argument('--every',type=float,default=3.0); p.add_argument('--prefix',default=None)
p.add_argument('--quality',type=int,default=94); p.add_argument('--start',type=float,default=0.0); p.add_argument('--end',type=float,default=None)
a=p.parse_args(); src=Path(a.video); cap=cv2.VideoCapture(str(src))
if not cap.isOpened(): raise SystemExit(f'Cannot open video: {src}')
fps=cap.get(cv2.CAP_PROP_FPS) or 30.0; frames=int(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0)
duration=frames/fps if frames else 0; end=min(a.end,duration) if a.end is not None and duration else duration
if end<=a.start: raise SystemExit('Invalid start/end range')
out=Path(a.out); out.mkdir(parents=True,exist_ok=True); prefix=a.prefix or src.stem.replace(' ','_'); written=0
for ms in range(int(a.start*1000),int(end*1000),max(1,int(a.every*1000))):
    cap.set(cv2.CAP_PROP_POS_MSEC,ms); ok,frame=cap.read()
    if not ok: continue
    path=out/f'{prefix}_{ms/1000:08.3f}s.jpg'
    cv2.imwrite(str(path),frame,[cv2.IMWRITE_JPEG_QUALITY,a.quality]); written+=1
cap.release(); print(f'Extracted {written} frames from {src} ({duration:.2f}s, {fps:.3f} fps) to {out}')
