# DodgeAI — apprentissage progressif contrôlé

## Ce que fait cette étape
Le modèle en production ne se réentraîne jamais tout seul pendant une partie. Les nouvelles captures sont d'abord placées dans une boîte de collecte (dataset/inbox/). Un modèle candidat peut ensuite classer les images où il semble hésiter. Un humain vérifie et corrige les annotations avant qu'elles rejoignent le dataset d'entraînement.

## Cycle recommandé
1. Copier des captures/frames de nouvelles parties dans dataset/inbox/ (avec l'accord du joueur ; supprimer les captures contenant des informations privées).
2. Lancer : python tools/select_uncertain.py --weights chemin/vers/best.pt --images dataset/inbox
3. Ouvrir dataset/review_queue/images/ dans CVAT ou Label Studio et annoter les cinq classes définies dans configs/brawl_stars.yaml.
4. Enregistrer les labels YOLO corrigés dans dataset/review_queue/labels/, avec le même nom de base que chaque image.
5. Importer uniquement les paires revues : python tools/import_reviewed.py
6. Refaire le split, entraîner un modèle candidat et comparer ses résultats à l'ancien modèle sur un jeu de validation indépendant.
7. Ne remplacer le modèle utilisé par DodgeAI qu'après validation manuelle et tests Android.

## Garanties et limites
- Les prédictions du modèle ne sont jamais transformées automatiquement en vérité terrain.
- Les images sans détection sont aussi candidates à la revue, mais leur absence d'objet doit être confirmée par un annotateur.
- Le script de sélection classe les images par confiance basse ; ce score est un indicateur simple, pas une mesure parfaite de l'incertitude.
- Aucun entraînement n'a lieu sur le téléphone. L'entraînement se fait sur PC ou dans un environnement disposant des ressources nécessaires.
- Cette étape est un pipeline hors ligne à partir de captures fournies. Elle n'ajoute pas encore un enregistreur automatique dans Android ni un export depuis le téléphone.
- Les captures d'écran peuvent contenir pseudo, notifications ou autres informations privées : collecter uniquement ce qui est nécessaire et conserver les fichiers localement.

## Critère d'acceptation
Un échantillon ne rejoint dataset/images/raw et dataset/labels/raw que si son fichier label a été créé ou vérifié par une personne. Les cinq IDs restent : 0 PLAYER, 1 ENEMY, 2 ALLY, 3 ENEMY_PROJECTILE, 4 ALLY_PROJECTILE.
