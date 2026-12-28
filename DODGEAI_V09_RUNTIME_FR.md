# DodgeAI v0.9 — correction du pipeline vision

## Correctifs Android
- Prétraitement YOLO en letterbox 640×640 : l'image du jeu conserve son ratio au lieu d'être étirée.
- Inversion du letterbox avant de renvoyer les boîtes : coordonnées normalisées dans l'image de capture d'origine.
- Conversion des pixels de MediaProjection en respectant `rowStride` et `pixelStride`.
- Le modèle TFLite est non compressé dans l'APK afin que `AssetManager.openFd()` puisse l'ouvrir.
- Les pistes génériques non classées ne sont plus dessinées comme des hitboxes. Sans modèle compatible, l'overlay affiche un état IA inactif et n'invente pas de couleurs.

## Contrat du modèle
Fichier attendu : `app/src/main/assets/dodgeai_yolo.tflite`.

- entrée : `[1, 640, 640, 3]`, FLOAT32 RGB normalisé entre 0 et 1 ;
- sortie : `[1, 9, N]` ou `[1, N, 9]`, FLOAT32 ;
- colonnes/canaux : centre X, centre Y, largeur, hauteur, puis scores des cinq classes ;
- coordonnées des boîtes dans l'espace 640×640, en pixels ;
- classes dans cet ordre exact :
  0. PLAYER
  1. ENEMY
  2. ALLY
  3. ENEMY_PROJECTILE
  4. ALLY_PROJECTILE

Un modèle COCO générique ou un modèle entraîné avec un ordre différent des classes ne convient pas.

## Ce qui manque encore avant une reconnaissance réellement fonctionnelle
Le ZIP dataset existant contient 329 images extraites, mais **aucune annotation validée**. Il n'existe donc pas encore de checkpoint DodgeAI entraîné ni de fichier TFLite de reconnaissance Brawl Stars à intégrer. La compilation Android seule ne peut pas créer ces connaissances.

Cycle nécessaire sur PC :
1. Annoter les sprites de Brawlers et les projectiles dans les images (format YOLO), sans inventer l'équipe ou le propriétaire d'un projectile incertain.
2. Ajouter des séquences plus denses de parties réelles : les images actuelles sont espacées et peuvent manquer les projectiles rapides.
3. Entraîner avec `python tools/train.py --epochs 100 --imgsz 640`.
4. Vérifier les résultats sur des parties séparées de celles utilisées pour l'entraînement.
5. Exporter avec `python tools/export_tflite.py --weights runs/detect/dodgeai_v05/weights/best.pt`.
6. Placer le modèle à l'emplacement indiqué ci-dessus, puis reconstruire l'APK.

## Limites de validation
- La correction géométrique est implémentée, mais doit être vérifiée sur l'OPPO A53s en orientation de jeu réelle.
- Les boîtes sont des boîtes visuelles prédites, pas les hitboxes internes officielles du jeu.
- Aucun déplacement du joystick n'est automatisé ou modifié.
- Ne pas considérer une build sans modèle comme une version de reconnaissance prête.
