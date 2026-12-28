# DodgeAI — v0.5 diagnostic build status

This branch contains the existing Android prototype plus v0.5 tracking requirements and two reduced gameplay preview images. It is not a finished semantic Brawler/projectile detector.

## Available in the current Android code
- Android screen capture through MediaProjection after explicit user permission.
- Native C++ frame-difference analysis and heuristic moving-region tracking.
- Basic position/velocity estimates for detected regions.
- Floating overlay and diagnostic display.

## Not implemented or not validated
- Reliable PLAYER / ENEMY / ENEMY_PROJECTILE classification.
- Stable identification of the controlled Brawler (including the user's nickname as an auxiliary cue).
- Accurate game hitboxes. Any rectangles from screen analysis are visual estimates, not the game's internal collision geometry.
- Reliable exclusion of allies, attack effects, map animations, and interface elements.
- Validated multi-projectile trajectory prediction and collision-risk estimation.
- Any automatic touch correction. The manual joystick remains untouched; the current engine does not inject movement.
- Reliable overlay persistence over Brawl Stars on the target OPPO A53s / Android 12.

## Samples
The images in DODGEAI_V0_5_SAMPLES are tiny, reduced previews for documentation only. They are not suitable for training or evaluating a detector. Full-resolution gameplay frames must be extracted and manually annotated before training and measuring a semantic detector.

## Build
The APK workflow builds the current Android prototype as a debug APK. A successful CI build confirms compilation only; it does not confirm semantic detection, in-game overlay stability, or dodge assistance. Install and test on the target phone before treating it as usable.

## Safety and limitations
Capture requires Android's explicit MediaProjection permission. The app must not bypass game protections. Any future movement-assistance feature must remain separately testable, user-controlled, and disableable.
