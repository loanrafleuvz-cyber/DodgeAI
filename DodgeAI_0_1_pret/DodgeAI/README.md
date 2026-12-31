# DodgeAI — prototype Android 0.1

Projet Android Studio (Kotlin + C++17), base de travail pour OPPO A53s / Android 10.

## Ce qui est codé
- Demande d'autorisation Android MediaProjection.
- Service au premier plan pour capturer l'écran avec consentement.
- Détection expérimentale de petits objets colorés par composantes connexes.
- Association temporelle des détections pour estimer leur vitesse.
- Planificateur prédictif inspiré des principes généraux d'Autododge : 48 directions candidates, estimation du rapprochement entre trajectoires, marge de sécurité, pénalité des limites d'écran et courte stabilisation de direction.
- Vérification de quelques paramètres d'entrée et suppression progressive des pistes perdues.
- Le moteur ne choisit pas de cible et n'essaie pas de diriger le joueur vers un ennemi.

## Ce qui n'est PAS encore opérationnel
- Ce projet n'est pas un APK prêt à installer et n'a pas été compilé/testé sur l'OPPO.
- La position du joueur est encore fournie par une calibration manuelle X/Y en pourcentage de l'écran. Elle représente un point fixe : le suivi automatique du brawler en mouvement reste à implémenter.
- Les seuils de couleur sont génériques et peuvent confondre projectiles, effets et décor.
- Le suivi des projectiles repose encore sur des détections colorimétriques, pas sur le modèle TFLite.
- Aucun geste tactile n'est envoyé au jeu. Le mélange joystick manuel + correction automatique n'est pas implémenté.
- Le C++ calcule une direction d'esquive, mais l'interface Android ne l'applique pas.
- Le modèle binaire `app/src/main/assets/dodgeai.tflite` n'est pas présent ; l'adaptateur TFLite ajouté précédemment n'est donc pas encore utilisable.

## Calibration actuelle
Dans l'application, renseigner X et Y (0–100 %) correspondant à la position habituelle du brawler dans l'image capturée. La calibration est enregistrée localement. Elle doit être vérifiée en jeu : si la caméra ou la zone de jeu se décale, les coordonnées fixes ne suivent pas le personnage.

## Construire
1. Ouvrir ce dossier dans Android Studio récent.
2. Installer Android SDK 35 et NDK/CMake depuis SDK Manager.
3. Synchroniser Gradle puis compiler `app`.
4. Installer sur le téléphone. Autoriser la capture d'écran uniquement lorsque tu la démarres.

## Étapes suivantes
1. Brancher le détecteur TFLite sur les images de capture et convertir ses boîtes en pistes de projectiles/joueurs.
2. Remplacer la position fixe par un suivi visuel du brawler, sans dépendre d'un personnage particulier.
3. Évaluer le planificateur sur des séquences enregistrées avec des métriques de collision évitée, de fausses alertes et de stabilité.
4. Étudier séparément la faisabilité d'une entrée tactile hybride sur Android/ColorOS. Les restrictions Android peuvent empêcher de combiner proprement le joystick manuel et des gestes synthétiques.

## Note de provenance
Le moteur DodgeAI réimplémente indépendamment des principes généraux de planification de trajectoire. Il ne copie pas le code source de REvengeBS : le dépôt d'origine est soumis à une licence Source-Available restrictive qui interdit notamment la redistribution et la diffusion de dérivés sans autorisation.

## Sécurité / respect du contrôle
La capture est visible et soumise au consentement Android. Aucun contournement de protections, injection cachée ou contrôle à distance n'est inclus.
