#!/usr/bin/env python3
"""Train a compact YOLO detector after manual annotation."""
import argparse
from ultralytics import YOLO
p=argparse.ArgumentParser(); p.add_argument('--data',default='configs/brawl_stars.yaml'); p.add_argument('--model',default='yolo11n.pt'); p.add_argument('--epochs',type=int,default=100); p.add_argument('--imgsz',type=int,default=640); p.add_argument('--batch',type=int,default=8); p.add_argument('--device',default=''); a=p.parse_args()
model=YOLO(a.model)
model.train(data=a.data,epochs=a.epochs,imgsz=a.imgsz,batch=a.batch,device=a.device or None,project='runs/detect',name='dodgeai_v05',patience=25,close_mosaic=10,plots=True)
