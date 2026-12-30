#!/usr/bin/env python3
"""Download public Roboflow Brawl Stars datasets and merge compatible YOLO labels.

No manual image review is performed. Only class names with an explicit semantic
alias are mapped; unknown classes are skipped rather than guessed.
"""
from __future__ import annotations
import argparse, os, shutil, subprocess, sys
from pathlib import Path
import yaml

SOURCES = [
    ("bloxxy", "brawl-stars-dataset", 13),
    ("yolo-ifkzx", "brawl-stars-7ybb6", 4),
    ("bsv", "brawl-stars-vtq0k", 6),
    ("testing-roboflow-oni5k", "brawl-stars-detection", 1),
    ("bsv", "brawl-stars-yhnt2", 8),
    ("tytiks-workspace", "bs-multi-object-detection-0pnlg", 1),
    ("juxlaque-bqj5n", "brawl-stars-bot-v3-xvvzo-0tknw", 1),
]

# Canonical DodgeAI IDs: 0 PLAYER, 1 ENEMY, 2 ALLY,
# 3 ENEMY_PROJECTILE, 4 ALLY_PROJECTILE.
ALIASES = {
    "player": 0, "player_position": 0, "self": 0, "me": 0,
    "enemy": 1, "enemy_position": 1, "opponent": 1,
    "ally": 2, "teammate": 2, "team_mate": 2, "friendly": 2,
    "enemy_projectile": 3, "projectile_enemy": 3, "enemy_bullet": 3,
    "ally_projectile": 4, "friendly_projectile": 4, "ally_bullet": 4,
}
CANONICAL = ["PLAYER", "ENEMY", "ALLY", "ENEMY_PROJECTILE", "ALLY_PROJECTILE"]

def norm(s: str) -> str:
    return "_".join(str(s).strip().lower().replace("-", " ").replace("/", " ").split())

def run(cmd):
    print("+", " ".join(map(str, cmd)), flush=True)
    subprocess.run(cmd, check=True)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="dataset/public_merged")
    ap.add_argument("--work", default="dataset/public_sources")
    ap.add_argument("--roboflow-key", default=os.getenv("ROBOFLOW_API_KEY"))
    ap.add_argument("--skip-download", action="store_true")
    args = ap.parse_args()
    if not args.roboflow_key and not args.skip_download:
        raise SystemExit("Set ROBOFLOW_API_KEY (Roboflow public dataset exports require an API key).")
    try:
        from roboflow import Roboflow
    except ImportError:
        raise SystemExit("Install dependencies first: pip install -r requirements-training.txt")

    work, out = Path(args.work), Path(args.out)
    work.mkdir(parents=True, exist_ok=True)
    for p in ("images/train", "images/val", "labels/train", "labels/val"):
        (out / p).mkdir(parents=True, exist_ok=True)

    rf = Roboflow(api_key=args.roboflow_key) if not args.skip_download else None
    stats = {"downloaded": 0, "images": 0, "boxes": 0, "unmapped_classes": {}}
    for ws, project_name, version in SOURCES:
        name = f"{ws}__{project_name}__v{version}"
        root = work / name
        if not args.skip_download and not root.exists():
            try:
                project = rf.workspace(ws).project(project_name)
                dataset = project.version(version).download("yolov11", location=str(root))
                root = Path(dataset.location)
                stats["downloaded"] += 1
            except Exception as exc:
                print(f"[SKIP DOWNLOAD] {name}: {exc}")
                continue
        if not root.exists():
            print(f"[SKIP MISSING] {root}")
            continue
        yaml_path = root / "data.yaml"
        if not yaml_path.exists():
            yaml_path = root / "data.yml"
        if not yaml_path.exists():
            print(f"[SKIP NO YAML] {root}")
            continue
        meta = yaml.safe_load(yaml_path.read_text(encoding="utf-8"))
        names = meta.get("names", [])
        if isinstance(names, dict):
            names = [names[k] for k in sorted(names, key=lambda x: int(x))]
        mapping = {}
        for idx, label in enumerate(names):
            key = norm(label)
            if key in ALIASES:
                mapping[idx] = ALIASES[key]
            else:
                stats["unmapped_classes"][f"{name}:{label}"] = 1

        for split in ("train", "valid", "val", "test"):
            img_dir = root / split / "images"
            lab_dir = root / split / "labels"
            if not img_dir.exists():
                continue
            target_split = "val" if split in ("valid", "val", "test") else "train"
            for img in img_dir.iterdir():
                if img.suffix.lower() not in (".jpg", ".jpeg", ".png", ".webp"):
                    continue
                label_file = lab_dir / (img.stem + ".txt")
                rows = []
                if label_file.exists():
                    for line in label_file.read_text(encoding="utf-8").splitlines():
                        parts = line.split()
                        if len(parts) != 5:
                            continue
                        try:
                            source_id = int(float(parts[0]))
                            if source_id not in mapping:
                                continue
                            vals = [float(x) for x in parts[1:]]
                            if not all(0 <= v <= 1 for v in vals):
                                continue
                            rows.append(str(mapping[source_id]) + " " + " ".join(f"{v:.6f}" for v in vals))
                        except ValueError:
                            continue
                # Avoid overwriting when source datasets reuse image filenames.
                dest_name = f"{name}__{img.name}"
                shutil.copy2(img, out / "images" / target_split / dest_name)
                (out / "labels" / target_split / (Path(dest_name).stem + ".txt")).write_text(
                    "\n".join(rows) + ("\n" if rows else ""), encoding="utf-8")
                stats["images"] += 1
                stats["boxes"] += len(rows)

    (out / "data.yaml").write_text(
        yaml.safe_dump({"path": str(out.resolve()), "train": "images/train",
                        "val": "images/val", "names": {i: n for i, n in enumerate(CANONICAL)}},
                       sort_keys=False), encoding="utf-8")
    (out / "merge_report.yaml").write_text(yaml.safe_dump(stats, sort_keys=False), encoding="utf-8")
    print(yaml.safe_dump(stats, sort_keys=False))
    print(f"Dataset prêt (à auditer avant entraînement): {out}")

if __name__ == "__main__":
    main()
