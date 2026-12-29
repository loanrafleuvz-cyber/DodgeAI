# Intégration Roboflow Android — DodgeAI

Cette branche ajoute un appel optionnel au Workflow Roboflow depuis la capture Android.

## Workflow configuré
- Workspace : `loans-workspace-dviha`
- Workflow : `brawl-stars-detection-en-combat-1798533206069`
- Endpoint REST : `https://serverless.roboflow.com/infer/workflows/loans-workspace-dviha/brawl-stars-detection-en-combat-1798533206069`
- Image : entrée `image`, encodée JPEG puis Base64.
- Authentification : en-tête `Authorization: Bearer`.

## Configurer l'application
1. Installer l'APK de cette branche (après validation du build).
2. Ouvrir DodgeAI.
3. Appuyer sur **Configurer la clé API Roboflow**.
4. Coller la clé privée depuis https://app.roboflow.com/settings/api.
5. Enregistrer, puis démarrer la capture.

La clé n'est pas intégrée au code source ni compilée dans l'APK. Cette version prototype la conserve dans les préférences privées de l'application ; ce stockage n'est pas un coffre-fort contre un appareil compromis/rooté. Pour une distribution publique, préférer un proxy serveur qui garde la clé hors du téléphone.

## Fréquence et limites
- L'application envoie au maximum une image toutes les ~900 ms et n'autorise qu'une requête simultanée.
- Chaque image envoyée consomme les crédits de l'espace Roboflow selon le workflow.
- La détection cloud dépend d'Internet et de la latence du serveur ; elle ne peut pas garantir une esquive en temps réel à chaque image.
- Sans clé ou si l'API échoue, DodgeAI retombe sur le modèle TFLite local s'il est présent. Aucun déplacement automatique du joystick n'est appliqué.

## Classes attendues
Le parseur Android reconnaît les noms suivants (insensibles à la casse) :
- `player`, `self`, `me`, `player_position` → joueur vert.
- `enemy`, `opponent`, `enemy_position` → ennemi rouge.
- `ally`, `teammate`, `team_mate`, `friendly` → allié bleu.
- `enemy_projectile`, `projectile_enemy`, `enemy_bullet` → projectile ennemi jaune.
- `ally_projectile`, `friendly_projectile`, `ally_bullet` → projectile allié bleu.

Le Workflow doit renvoyer une liste `predictions` avec `class` (ou `label`), `x`, `y`, `width`, `height` et idéalement `confidence`. Les coordonnées sont supposées être des centres/tailles en pixels (ou toutes normalisées entre 0 et 1). Si la sortie réelle diffère, le parseur devra être adapté après un test avec une image exemple. Les classes inconnues sont ignorées ; elles ne sont jamais reclassées arbitrairement.

## Important avant utilisation
L'intégration doit être validée par compilation Android et test sur un vrai retour du Workflow. Les cadres restent des estimations visuelles, pas les hitboxes internes du jeu. L'API cloud est un prototype d'analyse d'images espacées, pas un flux vidéo temps réel.
