# Sources de données et de logique — DodgeAI

Ce document distingue les ressources effectivement intégrées des sources publiques identifiées. Une source référencée n'est pas considérée comme intégrée tant que ses images et annotations n'ont pas été importées et vérifiées dans le projet Roboflow.

## Logique d'esquive

- Référence examinée : https://github.com/sonREvenge/BS
- Fichier étudié : `agent/features/autododge.js`.
- Principes retenus pour une réimplémentation indépendante dans DodgeAI : estimation du danger futur, comparaison de directions candidates, pénalisation des obstacles, continuité de direction et verrouillage temporel anti-oscillation.
- DodgeAI ne copie pas le code Frida et n'injecte pas de code dans le jeu. Le planificateur natif travaille sur les pistes visuelles disponibles.
- Le dépôt source comporte une licence restrictive « source available » : ne pas redistribuer son code ni en incorporer des portions sans autorisation explicite.

## Jeux de données publics identifiés

| Source | Volume/version observé | Classes utiles | Licence affichée | Utilisation prévue |
|---|---:|---|---|---|
| https://universe.roboflow.com/bloxxy/brawl-stars-dataset | v23, 2 551 images | Me, Friendly, Enemy, Ball, Gem, PP, Hot_Zone, etc. | MIT | Source candidate principale pour scènes de match et rôles |
| https://universe.roboflow.com/brawl-stars-1ugik/brawl-stars-tiu3s | v3, 245 images | Player, Teammate, Enemy | CC BY 4.0 | Complément ciblé pour distinguer joueur, alliés et adversaires |
| https://universe.roboflow.com/bot-eraa8/brawl-stars-kkdko | environ 752 images dans la recherche | Métadonnées de classes manifestement polluées par du texte d'export | CC BY 4.0 | Ne pas importer sans nettoyage préalable |
| https://universe.roboflow.com/yolo-ifkzx/brawl-stars-7ybb6 | v4, 998 images | player, wall, enemy et labels bruités | CC BY 4.0 | À auditer ; import antérieur non confirmé |

La version v23 du jeu de données Bloxxy a été exportée au format YOLOv8 par Roboflow. Le fichier d'export n'a pas encore été transféré dans le projet DodgeAI : l'environnement d'exécution n'a pas pu télécharger le paquet Roboflow. Ne pas compter ces 2 551 images comme intégrées.

## Dépôt d'assets graphiques

- Source : https://github.com/ThalesGitHubUser/BS-assets
- Son README annonce environ 68,11 Go et 750 986 fichiers (mise à jour annoncée en février 2024).
- Il s'agit d'assets extraits de versions du jeu, pas d'un dataset de captures de gameplay annotées.
- Aucun fichier LICENSE n'a été trouvé à la racine lors de la vérification. Le README renvoie à la politique Fan Content de Supercell.
- Ne pas télécharger ou redistribuer en masse. N'extraire que les ressources nécessaires après vérification des droits et de la pertinence. Les sprites peuvent aider à reconnaître des apparences, mais ne remplacent pas des captures réelles pour apprendre les trajectoires.

## Roboflow DodgeAI — état à la date de la vérification

- Lots existants : 500 images de brawlers et 222 images de projectiles.
- Les tâches de contrôle existent, mais aucune image n'est approuvée dans ces deux tâches.
- Les classes du projet contiennent des doublons sémantiques et des noms hétérogènes (`Player`, `Me`, `player`, `Friendly`, `Teammate`, `Enemy`, `enemy`, etc.).
- Aucune version de Dataset ni aucun modèle TFLite entraîné ne doit être considéré comme disponible à ce stade.

## Règles d'intégration

1. Préserver les annotations d'origine et la licence de chaque source.
2. Harmoniser les classes seulement après contrôle visuel des images ; ne pas déduire le rôle d'un brawler à partir de son nom.
3. Séparer les captures de gameplay des sprites isolés.
4. Éviter les doublons entre jeux de données et maintenir des splits train/validation/test sans fuite d'images quasi identiques.
5. Évaluer les performances sur des séquences de jeu réelles avant de produire un modèle mobile TFLite.


## Importation effectuée le 31 décembre 2026

- Fork Roboflow Universe réussi : `brawl-stars-1ugik/brawl-stars-tiu3s` (245 images, classes Player/Teammate/Enemy, licence CC BY 4.0).
- Les 245 images ont été liées au projet privé DodgeAI Local Detector, sans images manquantes ni ignorées ; 245 annotations ont été copiées.
- Lot créé : `7PWGOqO0CQsAJ7g9K8n0`.
- Tâche de vérification créée : `6a7X8iYwzfpKHZZc13Dh`, assignée à `loanrafleuvz@gmail.com`. Les 245 annotations sont marquées annotées, mais aucune n'est approuvée.
- Contrôle structurel d'un échantillon de 10 images : boîtes décodées correctement, labels Player/Teammate/Enemy présents et cohérents dans les métadonnées. La géométrie n'a pas encore été vérifiée visuellement sur les pixels.
- Le fork du dataset Bloxxy de 2 551 images a été refusé par Roboflow car le workspace n'avait pas les crédits nécessaires. Aucun de ces 2 551 éléments n'a été importé.
- Les 245 images restent dans un lot de vérification : elles ne sont pas encore dans le Dataset d'entraînement. Le projet indique toujours 0 image dans le Dataset, 0 split et 0 version.
