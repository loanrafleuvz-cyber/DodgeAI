DodgeAI TensorFlow Lite model

Required runtime model filename: dodgeai.tflite

Place the trained model in this directory:
app/src/main/assets/dodgeai.tflite

Expected model:
- TensorFlow Lite object detector compatible with the TensorFlow Lite Task Vision ObjectDetector API.
- Must include TFLite Model Metadata and object labels.
- Input should be an RGB image; the Task Vision API handles model input preprocessing.
- Classes should distinguish at least the controlled player/brawler and hostile projectiles.
  Recommended labels: player, projectile. Additional classes may include ally, enemy,
  or other projectile types, but the integration must map the exact exported labels.

No model binary is included yet. The runtime adapter will fail to initialize until the
trained model is supplied. Do not treat this adapter as active detection or claim that
the current capture service uses TFLite until the model is installed and the pipeline
is connected and tested.
