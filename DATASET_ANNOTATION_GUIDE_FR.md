# DodgeAI v0.5 — préparation et annotation du dataset

## Contenu
- `dataset/images/raw/` : images de gameplay extraites en pleine résolution depuis les deux vidéos fournies.
- `dataset/labels/raw/` : à remplir avec un fichier `.txt` par image annotée.
- `configs/brawl_stars.yaml` : noms et ordre des cinq classes YOLO.
- `tools/` : extraction, préparation train/validation, entraînement et export.

Les images ne sont **pas annotées**. Aucun détecteur n'a encore été entraîné. Les aperçus JPEG 160×72 du dossier `DODGEAI_V0_5_SAMPLES` ne doivent pas être utilisés pour l'entraînement.

## Classes — ordre obligatoire
| ID | Classe | À encadrer |
|---:|---|---|
| 0 | `PLAYER` | Le Brawler contrôlé par le joueur dans cette partie (pseudo Fs astral comme indice auxiliaire, jamais comme seule preuve). |
| 1 | `ENEMY` | Chaque Brawler adverse visible. |
| 2 | `ALLY` | Chaque Brawler allié visible, à exclure des alertes ennemies. |
| 3 | `ENEMY_PROJECTILE` | Projectile tiré par un adversaire, même s'il est petit ou en mouvement. |
| 4 | `ALLY_PROJECTILE` | Projectile allié identifiable, pour éviter de le traiter comme une menace. |

## Règles d'annotation
1. Encadrer le corps/sprite visible, pas le cercle d'ombre, les étincelles, la traînée, les dégâts flottants ni l'effet d'explosion.
2. Pour un projectile, encadrer le projectile lui-même, pas toute sa traînée lumineuse. Si sa classe ou son propriétaire est incertain, ne pas inventer : laisser l'objet non annoté et noter le cas dans un journal.
3. Ne pas annoter menus, écrans de sélection, boutons, décor, murs, herbe, obstacles, texte du HUD ou effets sans Brawler/projectile identifiable.
4. Ne pas confondre le Brawler du joueur avec un allié. Vérifier le contexte de la séquence et le pseudo si visible.
5. Annoter les objets partiellement masqués s'ils restent reconnaissables. Ne pas compléter une boîte entière à travers une occultation importante.
6. Garder les boîtes serrées et cohérentes d'une image à l'autre. Elles représentent des boîtes visuelles d'entraînement, pas les hitboxes internes exactes du jeu.
7. Écarter les images de menus et les images floues/inexploitables plutôt que d'ajouter des labels douteux.

## Format YOLO
Pour chaque image `nom.jpg`, créer `dataset/labels/raw/nom.txt`. Une ligne par objet :

```text
<class_id> <x_center> <y_center> <width> <height>
```

Les coordonnées sont normalisées entre 0 et 1 par rapport à la largeur et à la hauteur de l'image. Une image sans objet annotable doit avoir un fichier `.txt` vide.

## Workflow recommandé
1. Ouvrir les images du dossier `dataset/images/raw/` dans un outil d'annotation YOLO (par exemple CVAT ou Label Studio configuré en détection d'objets).
2. Déclarer les cinq classes exactement dans l'ordre ci-dessus.
3. Annoter un premier lot diversifié : toutes les cartes/arènes, différents Brawlers, tailles de projectiles, déplacements, croisements et occultations.
4. Faire vérifier les labels PLAYER/ALLY/ENEMY et l'appartenance des projectiles avant d'entraîner.
5. Placer les fichiers `.txt` correspondants dans `dataset/labels/raw/` en conservant exactement le nom de l'image.
6. Depuis la racine du projet :

```bash
python -m venv .venv
# Windows : .venv\\Scripts\\activate
# Linux/macOS : source .venv/bin/activate
pip install -r requirements.txt
python tools/split_dataset.py
python tools/train.py --epochs 100 --imgsz 640
python tools/validate_export.py
```

Le split se fait par préfixe de vidéo pour éviter que des images quasi identiques d'une même vidéo se retrouvent à la fois en entraînement et en validation. Avec seulement deux sources, les scores de validation resteront provisoires : ajouter d'autres parties avant de juger la généralisation.

## Limites importantes
- 329 images ont été extraites à intervalles réguliers : 296 de la vidéo paysage d'environ 19 min 42 s (une image toutes les 4 s) et 33 de la vidéo portrait d'environ 49 s (une image toutes les 1,5 s).
- Cette sélection couvre les vidéos mais peut manquer les projectiles rapides. Après annotation initiale, extraire des séquences plus denses autour des attaques et ajouter des parties avec d'autres Brawlers/cartes.
- Le modèle n'identifie pas automatiquement le joueur uniquement grâce au pseudo. L'identité PLAYER doit être annotée dans les séquences ; le pseudo OCR pourra ensuite être un indice complémentaire.
- L'export ONNX/TFLite produit un modèle candidat. L'intégration et l'optimisation Android (runtime, résolution, FPS, mémoire, permissions) sont une étape séparée qui doit être testée sur le téléphone.
- Aucune correction automatique du joystick n'est incluse ici. Le contrôle manuel reste inchangé.
