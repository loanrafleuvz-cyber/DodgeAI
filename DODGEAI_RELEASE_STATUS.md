# DodgeAI — état de la version candidate 0.3

DodgeAI est un prototype Android d'analyse d'écran pour Brawl Stars. Cette branche prépare une version candidate vérifiable, mais ce n'est pas encore une version d'esquive automatique prête pour les parties réelles.

## Objectif produit
- Le joueur conserve le contrôle du joystick gauche.
- L'analyse vise à suivre plusieurs objets en mouvement et à estimer leurs trajectoires.
- Le moteur est conçu pour rechercher une direction de correction dans les 360 degrés.
- Aucun choix de cible ni aucune commande tactile n'est actuellement envoyé au jeu.

## Ce qui existe dans le code
- Capture d'écran Android via MediaProjection, après autorisation explicite.
- Analyse native C++ des pixels RGBA.
- Filtrage heuristique de pixels colorés/lumineux, regroupement en composantes et suivi temporel multi-objets.
- Estimation de vitesse et calcul expérimental de risque/direction si une position du joueur est fournie.
- Affichage du nombre d'objets suivis dans l'application.

## Blocages fonctionnels connus
1. Position du joueur non détectée : CaptureService transmet actuellement playerX = -1 et playerY = -1. Le calcul du risque autour du joueur ne s'exécute donc pas en partie.
2. Pas de classification sémantique : les blobs ne sont pas distingués entre projectiles, brawlers, effets, décor ou interface.
3. Pas d'apprentissage des attaques : aucun modèle entraîné ni base de patterns par brawler adverse n'est inclus.
4. Pas de correction tactile : aucune intégration d'accessibilité/gestes n'applique une correction au joystick. Le vecteur calculé par le moteur est une donnée de diagnostic.
5. Pas de validation appareil : l'APK CI doit encore être installée et testée sur un OPPO A53s sous Android 12, avec une vraie partie.

## Critères obligatoires avant une version finale jouable
- Localiser le joueur de façon stable, indépendamment du brawler choisi.
- Séparer projectiles, ennemis, effets et obstacles avec des mesures de précision/erreurs.
- Suivre les projectiles rapides et multiples sur plusieurs images et prédire leur proximité avec le joueur.
- Tester les patterns d'attaques de plusieurs brawlers, sur des séquences annotées.
- Définir une correction qui se combine au mouvement manuel sans annuler ni bloquer le joystick.
- Valider les performances, la chauffe, la latence et le cycle de vie de capture sur l'OPPO A53s.
- Prévoir un interrupteur d'urgence et un mode observation sans correction.

## Compilation
Ouvrir le dossier DodgeAI_0_1_pret/DodgeAI dans Android Studio et lancer une compilation de l'application. La CI GitHub Actions produit un APK de diagnostic lorsque le workflow Android est déclenché.

## Prudence
La capture d'écran nécessite l'autorisation Android de l'utilisateur. L'application ne doit pas tenter de contourner les protections du jeu, ni prétendre qu'une détection heuristique constitue une IA entraînée. Toute fonction de commande tactile doit être testée séparément et rester désactivable.