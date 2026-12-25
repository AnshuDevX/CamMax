
# Third-Party Notices

CamMax is developed and maintained by Anshu Dixit (AnshuDevX).

CamMax's original source code is licensed under the Apache License 2.0. Third-party components retain their respective copyrights and licenses.

## Third-Party Components

| Component | Version | License |
|---|---|---|
| AndroidX CameraX | 1.4.2 | Apache 2.0 |
| Jetpack Compose BOM | 2025.08.00 | Apache 2.0 |
| Google LiteRT | 1.4.1 | Apache 2.0 |
| Kotlin Coroutines | 1.9.0 | Apache 2.0 |
| RNNoise | Vendored source | BSD 3-Clause |
| JUnit | 4.13.2 | EPL 1.0 |

This table identifies selected direct dependencies and is not an exhaustive inventory of transitive dependencies.

## RNNoise

CamMax incorporates RNNoise for native audio noise suppression.

Upstream repository:
https://github.com/xiph/rnnoise

Source revision:
1cbdbcf1283499bbb2230a6b0f126eb9b236defd

Copyright holders:

- Mozilla
- Jean-Marc Valin
- Xiph.Org Foundation
- Mark Borgerding

The original copyright notices, redistribution conditions, and warranty disclaimers are retained in the bundled license files.

## Google MediaPipe Models

CamMax includes the following on-device model files:

- face_landmarks_detector.tflite
- hand_detector.tflite
- hand_landmarks_detector.tflite

The bundled project notices identify these models as Google MediaPipe components distributed under Apache License 2.0.

Upstream project:
https://github.com/google-ai-edge/mediapipe

The original model provenance, source URLs, and SHA-256 checksums are recorded in Vision.txt.

Independent verification of model redistribution terms remains pending.

## Bundled License Files

Original third-party notices are retained at:

- CamMax-clean-source/app/src/main/assets/licenses/Apache-2.0.txt
- CamMax-clean-source/app/src/main/assets/licenses/RNNoise.txt
- CamMax-clean-source/app/src/main/assets/licenses/Vision.txt
- CamMax-clean-source/app/src/main/cpp/rnnoise/COPYING

These notices must be preserved when redistributing applicable components.

## Attribution

CamMax acknowledges the developers, researchers, and open-source communities responsible for these technologies.

No affiliation with or endorsement by these organizations is implied.

## License Scope

The CamMax project license does not override third-party licenses.

Copyright 2026 Anshu Dixit.
