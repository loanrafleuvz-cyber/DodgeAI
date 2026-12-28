# Annoter les images DodgeAI sur Windows

L'outil est local et fonctionne hors ligne. Il crée les fichiers YOLO attendus par l'entraînement.

## Installation
Depuis le dossier du projet, dans PowerShell :

```powershell
py -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
```

Extraire le ZIP du dataset. Copier ou utiliser le dossier `dodgeai_v05_work\dataset\images\raw` comme source.

## Lancer l'outil
```powershell
python tools\annotate_dataset.py --images "CHEMIN\dodgeai_v05_work\dataset\images\raw" --labels "dataset\labels\raw"
``

## Utilisation
- Cliquer-glisser autour du sprite d'un Brawler ou d'un projectile.
- Touches 0 à 4 pour choisir la classe.
- Flèche droite / N : image suivante (enregistrement automatique).
- Flèche gauche / P : image précédente.
- S : enregistrer.
- Suppr / Retour arrière : retirer la dernière boîte.
- E : enregistrer une image sans objet annotable.
- Q : enregistrer et quitter.

## Classes
0 PLAYER (le Brawler contrôlé par Fs astral dans cette séquence)
1 ENEMY
2 ALLY
3 ENEMY_PROJECTILE
4 ALLY_PROJECTILE

Encadrer le corps visible, pas l'ombre, les effets ou la traînée. Ne pas deviner l'équipe d'un personnage ni le propriétaire d'un tir quand ce n'est pas clair. Les fichiers labels portent exactement le même nom de base que les images.

**Important :** une image sans label n'est pas automatiquement une image négative. Utiliser E uniquement après avoir vérifié qu'il n'y a aucun objet annotable. Le modèle ne doit être entraîné qu'après vérification des annotations.
