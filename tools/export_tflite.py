#!/usr/bin/env python3
"""Export a trained DodgeAI YOLO checkpoint as the float32 TFLite model used by Android."""
import argparse
import shutil
from pathlib import Path
from ultralytics import YOLO

parser = argparse.ArgumentParser()
parser.add_argument("--weights", default="runs/detect/dodgeai_v05/weights/best.pt")
parser.add_argument("--output", default="DodgeAI_0_1_pret/DodgeAI/app/src/main/assets/dodgeai_yolo.tflite")
parser.add_argument("--imgsz", type=int, default=640)
args = parser.parse_args()

weights = Path(args.weights)
if not weights.is_file():
    raise SystemExit(f"Checkpoint introuvable: {weights}")

model = YOLO(str(weights))
exported = Path(model.export(format="tflite", imgsz=args.imgsz, half=False, int8=False, nms=False))
destination = Path(args.output)
destination.parent.mkdir(parents=True, exist_ok=True)
if exported.resolve() != destination.resolve():
    shutil.copy2(exported, destination)
print(f"Modèle TFLite exporté: {destination}")
print("Copiez ce fichier dans assets/dodgeai_yolo.tflite puis reconstruisez l'APK.")
