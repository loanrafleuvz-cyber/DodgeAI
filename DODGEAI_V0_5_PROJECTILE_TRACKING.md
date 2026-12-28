# DodgeAI v0.5 — suivi des projectiles et hitboxes

## Affichage cible
- Joueur : vert.
- Brawlers ennemis : rouge.
- Projectiles ennemis : jaune.
- Alliés, effets, décor et interface : aucun cadre.
- Le joystick manuel reste entièrement contrôlé par le joueur.

## Contrat de détection
Chaque détection doit fournir une classe sémantique (PLAYER, ENEMY ou ENEMY_PROJECTILE), une boîte normalisée (cx, cy, width, height), une confiance et un identifiant de piste stable. Les détections non classées ne doivent pas être dessinées comme des hitboxes.

## Suivi des projectiles
Associer les observations entre images avec une prédiction de mouvement, une distance normalisée et un recouvrement de boîtes. Lisser la position sans retarder excessivement les projectiles rapides. Conserver une piste brièvement pendant une occlusion, puis la supprimer. Estimer la vitesse à partir des horodatages réels des images et extrapoler une trajectoire courte.

## Sécurité contre les faux positifs
Le moteur actuel de v0.4 détecte uniquement les changements de pixels et renvoie des régions de mouvement génériques. Il ne sait pas distinguer un projectile d'un Brawler, d'un effet visuel ou d'une animation. Une forme petite ou allongée ne suffit pas à prouver qu'il s'agit d'un projectile. En conséquence, aucune région générique ne doit être coloriée en jaune avant validation d'un classificateur sur des captures annotées.

## Données nécessaires avant activation des couleurs
Créer un jeu d'images/vidéos annotées de vraies parties comprenant :
- Brawlers joueurs, ennemis et alliés (boîtes séparées par classe) ;
- projectiles ennemis, y compris rapides, petits, multiples et partiellement masqués ;
- effets visuels ressemblant à des projectiles mais qui ne doivent pas être détectés ;
- plusieurs cartes, skins, brawlers et résolutions.

Mesurer précision, rappel et stabilité d'identité sur des séquences qui ne servent pas à l'entraînement. Le joueur doit être identifié indépendamment du Brawler choisi ; le pseudo « Fs astral » peut être un indice auxiliaire, jamais la seule preuve.

## État de départ
La branche part de v0.4 (89d9c9d). La capture MediaProjection et le suivi générique existent. La détection sémantique, les hitboxes exactes du jeu et la classification fiable des projectiles ne sont pas encore implémentées. Les rectangles obtenus depuis l'image seront des estimations visuelles, pas les hitboxes internes de Brawl Stars.