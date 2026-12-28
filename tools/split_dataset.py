#!/usr/bin/env python3
"""Split manually labeled YOLO frames by source video prefix."""
import argparse,random,shutil
from pathlib import Path
p=argparse.ArgumentParser(); p.add_argument('--images',default='dataset/images/raw'); p.add_argument('--labels',default='dataset/labels/raw'); p.add_argument('--out',default='dataset'); p.add_argument('--val-ratio',type=float,default=.2); p.add_argument('--seed',type=int,default=42); a=p.parse_args()
imgs=Path(a.images); labs=Path(a.labels); out=Path(a.out); valid=[]
for im in sorted(imgs.glob('*')):
    if im.suffix.lower() not in {'.jpg','.jpeg','.png'}: continue
    lab=labs/(im.stem+'.txt')
    if lab.exists(): valid.append((im,lab))
if len(valid)<2: raise SystemExit('Need at least 2 labeled images with matching .txt files.')
groups={}
for pair in valid: groups.setdefault(pair[0].stem.split('_')[0],[]).append(pair)
keys=list(groups); random.Random(a.seed).shuffle(keys)
if len(keys)<2: raise SystemExit('Need labeled frames from at least two source-video prefixes for a leakage-safe split.')
val_keys=set(keys[:max(1,round(len(keys)*a.val_ratio))])
for split in ('train','val'):
    (out/'images'/split).mkdir(parents=True,exist_ok=True); (out/'labels'/split).mkdir(parents=True,exist_ok=True)
for key,pairs in groups.items():
    split='val' if key in val_keys else 'train'
    for im,lab in pairs:
        shutil.copy2(im,out/'images'/split/im.name); shutil.copy2(lab,out/'labels'/split/(im.stem+'.txt'))
print(f'{len(valid)} labeled images copied. Train groups: {len(keys)-len(val_keys)}, val groups: {len(val_keys)}')
