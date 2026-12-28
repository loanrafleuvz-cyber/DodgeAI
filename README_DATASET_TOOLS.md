# DodgeAI v0.5 — dataset tools

See DATASET_ANNOTATION_GUIDE_FR.md for the annotation workflow and INCREMENTAL_LEARNING_FR.md for the controlled review/retraining cycle.

The repository contains scripts only. Put full-resolution gameplay frames under dataset/images/raw/ and matching YOLO labels under dataset/labels/raw/. Raw frames and trained weights are intentionally excluded from Git by .gitignore.

For new gameplay samples, place frames in dataset/inbox/, run tools/select_uncertain.py with a trained candidate model, manually annotate the selected images, then run tools/import_reviewed.py. Predictions are never accepted as ground truth automatically.

Five class IDs are fixed: PLAYER, ENEMY, ALLY, ENEMY_PROJECTILE, ALLY_PROJECTILE. Training is blocked until labels exist. This workflow is offline; it does not yet record gameplay from Android or train on the phone.
