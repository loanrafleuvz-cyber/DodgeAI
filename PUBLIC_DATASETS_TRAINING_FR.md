# Fusion des bases publiques Brawl Stars

Cette étape ajoute un collecteur qui télécharge plusieurs exports Roboflow publics et fusionne les annotations YOLO compatibles avec les cinq classes DodgeAI.

## Sources configurées

- Bloxxy / brawl-stars-dataset / v13 (7 179 images annoncées, licence MIT)
- yolo-ifkzx / brawl-stars-7ybb6 / v4 (998 images annoncées, CC BY 4.0)
- bsv / brawl-stars-vtq0k / v6 (464 images annoncées, MIT)
- testing-roboflow-oni5k / brawl-stars-detection / v1 (357 images annoncées, CC BY 4.0)
- bsv / brawl-stars-yhnt2 / v8 (231 images annoncées, CC BY 4.0)
- tytiks-workspace / bs-multi-object-detection-0pnlg / v1 (697 images annoncées, CC BY 4.0)
- juxlaque-bqj5n / brawl-stars-bot-v3-xvvzo-0tknw / v1 (484 images annoncées, CC BY 4.0)

Les quantités sont celles affichées par les pages publiques consultées; elles ne garantissent pas le nombre final d'images utilisables. Respecter les licences et conserver l'attribution des sources CC BY.

## Lancement sous Windows

```powershell
py -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements-training.txt
$env:ROBOFLOW_API_KEY="TA_CLE_ROBOFLOW"
python tools/merge_public_brawl_datasets.py
```

Le script produit `dataset/public_merged/`, avec images, labels YOLO et `data.yaml`. Le rapport `merge_report.yaml` indique le nombre d'images/boîtes fusionnées et les classes source ignorées.

## Important : fusion sans tri manuel ≠ vérité garantie

Aucun tri manuel des images n'est fait. En revanche, seules les étiquettes dont le nom correspond explicitement à une classe DodgeAI sont remappées. Les classes inconnues sont ignorées, jamais devinées. Par exemple, une classe `ammo` peut être une icône de munitions dans le HUD et n'est donc pas automatiquement assimilée à un projectile.

Le mélange de splits des sources peut introduire des doublons entre entraînement et validation. Le rapport est un assemblage initial, pas une validation scientifique. Ne pas remplacer le modèle Android avant d'avoir évalué les performances sur des gameplays distincts.

## Entraînement après téléchargement

```powershell
yolo detect train model=yolo11n.pt data=dataset/public_merged/data.yaml imgsz=640 epochs=100 batch=16
```

Le meilleur checkpoint sera dans `runs/detect/train/weights/best.pt`. Il faudra ensuite l'exporter avec le script d'export TFLite DodgeAI et vérifier le format exact des tenseurs attendu par `VisionDetector.kt`.

## Limites

- Les jeux de données Roboflow peuvent nécessiter une clé API pour exporter les archives.
- Le script ne télécharge pas automatiquement toutes les vidéos YouTube.
- Les datasets d'identification des Brawlers (classes par personnage) ne permettent pas, à eux seuls, de savoir si le Brawler est un allié ou un ennemi.
- Les projectiles alliés/ennemis ne sont pas forcément présents dans les bases.
- Les vidéos de gameplay du dataset Hugging Face ne sont pas converties automatiquement ici : leur structure et leurs annotations doivent être adaptées avant de les mélanger aux labels YOLO.
