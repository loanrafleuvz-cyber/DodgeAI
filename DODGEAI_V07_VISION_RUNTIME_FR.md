# DodgeAI v0.7 — reconnaissance IA sur Android

Cette branche ajoute le **runtime TensorFlow Lite** et le branche sur la capture d'écran.

## Classes du modèle

L'ordre des classes est contractuel et doit correspondre à `configs/brawl_stars.yaml` :

| ID | Classe | Couleur overlay |
|---:|---|---|
| 0 | PLAYER | Vert |
| 1 | ENEMY | Rouge |
| 2 | ALLY | Bleu |
| 3 | ENEMY_PROJECTILE | Jaune |
| 4 | ALLY_PROJECTILE | Bleu |

Le joueur doit être annoté comme `PLAYER` quel que soit le Brawler utilisé. Le pseudo « Fs astral » peut aider à vérifier l'identité pendant l'annotation, mais le détecteur ne doit pas apprendre un Brawler unique.

## Construire le modèle

1. Annoter les images avec les 5 classes ci-dessus. Les images du dataset déjà extrait ne sont **pas annotées** : elles ne suffisent donc pas à entraîner un détecteur fiable.
2. Entraîner sur PC :
   ```bash
   python tools/train.py --data configs/brawl_stars.yaml --model yolo11n.pt --epochs 100 --imgsz 640
   ```
3. Exporter le meilleur checkpoint :
   ```bash
   python tools/export_tflite.py --weights runs/detect/dodgeai_v05/weights/best.pt
   ```
4. Vérifier que le fichier est créé ici :
   `DodgeAI_0_1_pret/DodgeAI/app/src/main/assets/dodgeai_yolo.tflite`
5. Recompiler l'APK.

## Contrat Android

- Entrée : RGB float32, 640×640, valeurs normalisées entre 0 et 1.
- Sortie : tenseur YOLO brut, 5 classes, format `[1, 9, N]` ou `[1, N, 9]`, boîtes `cx, cy, largeur, hauteur` en pixels du modèle.
- Le runtime applique un seuil de confiance et une suppression des doublons (NMS).
- Inference limitée à environ 5,5 images/seconde pour ménager le téléphone.
- Si le fichier modèle manque, DodgeAI garde les pistes de mouvement grises. Il ne prétend pas faire de reconnaissance.

## Limites à valider

Le runtime est un premier raccord logiciel, pas une preuve de précision. Il faut vérifier la sortie du modèle exporté, les performances et la position des boîtes sur l'OPPO A53s. La détection d'un projectile et son propriétaire restent difficiles si le projectile est minuscule, masqué ou si sa couleur change. Aucun contrôle du joystick n'est ajouté par ce changement.
