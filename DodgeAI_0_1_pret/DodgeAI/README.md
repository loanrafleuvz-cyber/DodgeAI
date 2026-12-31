# DodgeAI — prototype Android 0.1

Projet Android Studio (Kotlin + C++17), base de travail pour OPPO A53s / Android 12.

## Ce qui est codé
- Demande d'autorisation Android MediaProjection.
- Service au premier plan pour capturer l'écran avec consentement.
- Détection expérimentale de petits objets colorés par composantes connexes.
- Association temporelle simple des détections pour estimer leur vitesse.
- Suivi temporel rudimentaire des objets colorés et calcul d'un vecteur d'esquive prédictif à 48 directions, avec marge de sécurité, horizon temporel et continuité directionnelle.
- Le moteur ne choisit pas de cible et n'essaie pas de diriger le joueur vers un ennemi.

## Ce qui n'est PAS encore opérationnel
- Ce projet n'est pas un APK prêt à installer et n'a pas été compilé/testé sur l'OPPO.
- Une calibration manuelle X/Y en pourcentage de l'écran alimente maintenant le planificateur. Elle représente un point fixe : le suivi automatique du brawler en mouvement reste à implémenter.
- Les seuils de couleur sont génériques et doivent être calibrés sur une capture réelle du jeu.
- La mémoire des attaques est actuellement une association de trajectoires, pas encore un apprentissage fiable des profils de chaque ennemi.
- Aucun geste tactile n'est envoyé au jeu. Le mélange joystick manuel + correction automatique n'est pas implémenté.
- Le C++ calcule une direction d'esquive, mais l'interface Android ne l'applique pas.

## Calibration actuelle\nDans l'application, renseigner X et Y (0–100 %) correspondant à la position habituelle du brawler dans l'image capturée. La calibration est enregistrée localement. Elle doit être vérifiée en jeu : si la caméra ou la zone de jeu se décale, les coordonnées fixes ne suivent pas le personnage. Le détecteur colorimétrique est expérimental et peut confondre projectiles, effets et décor.\n\n## Construire
1. Ouvrir ce dossier dans Android Studio récent.
2. Installer Android SDK 35 et NDK/CMake depuis SDK Manager.
3. Synchroniser Gradle puis compiler `app`.
4. Installer sur le téléphone. Autoriser la capture d'écran uniquement lorsque tu la démarres.

## Architecture de l'étape suivante
1. Calibrer la zone de jeu, le joueur et les couleurs/formes des projectiles sur une vidéo.
2. Ajouter un suivi multi-objets robuste (vitesse, direction, confiance, historique).
3. Apprendre des signatures d'attaque par ennemi (rafale, éventail, radial, ligne, zone) lorsque l'identité est visuellement identifiable.
4. Tester une esquive hybride hors ligne : `v_final = normaliser(v_manuel + λ * v_esquive)`, avec λ qui augmente avec le risque.
5. Étudier séparément la faisabilité d'une entrée tactile hybride sur Android/ColorOS. L'accessibilité et les restrictions Android peuvent empêcher de combiner proprement le joystick physique/manuel et les gestes synthétiques.

## Sécurité / respect du contrôle
La capture est visible et soumise au consentement Android. Aucun contournement de protections, injection cachée ou contrôle à distance n'est inclus.
