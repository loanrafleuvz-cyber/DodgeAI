# DodgeAI v0.5 — dataset tools

See [`DATASET_ANNOTATION_GUIDE_FR.md`](DATASET_ANNOTATION_GUIDE_FR.md) for the complete French workflow.

The repository contains scripts only. Put full-resolution gameplay frames under `dataset/images/raw/` and matching YOLO labels under `dataset/labels/raw/`. Raw frames and trained weights are intentionally excluded from Git by `.gitignore`.

Five class IDs are fixed: `PLAYER`, `ENEMY`, `ALLY`, `ENEMY_PROJECTILE`, `ALLY_PROJECTILE`. Training is blocked until labels exist.
