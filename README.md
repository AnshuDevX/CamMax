
<div align="center">

# 📸 CamMax

### An Open-Source Computational Camera for Android

**Capture Naturally. Process Intelligently. Create Freely.**

![Platform](https://img.shields.io/badge/Platform-Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![C++](https://img.shields.io/badge/C++-00599C?style=for-the-badge&logo=cplusplus&logoColor=white)
![Status](https://img.shields.io/badge/Status-Experimental-orange?style=for-the-badge)
![Android](https://img.shields.io/badge/Android-8.0+-green?style=for-the-badge)

[Features](#features) • [Architecture](#architecture) • [Build](#building-from-source) • [Known Limitations](#known-limitations) • [Contributing](#contributing)

</div>

---

## About CamMax

CamMax is an independently developed Android camera project exploring computational photography, real-time image processing, advanced video recording, and intelligent audio processing.

The project aims to provide greater control over mobile photography while maintaining a practical, accessible, and privacy-conscious camera experience.

CamMax is designed around local processing rather than dependence on paid cloud-based image processing services.

> CamMax is an experimental project under active development. Hardware compatibility, image quality, and recording reliability may vary between Android devices.

## Features

### Photography

- Natural and Beauty photography modes
- Real-time image processing
- Adjustable brightness, saturation, glow, and zoom
- Camera exposure and focus controls
- RAW photography on supported hardware
- Burst photography
- Image quality ranking
- Multi-frame image processing
- Highlight and shadow management

### Experimental Computational Photography

| Feature | Description | Status |
|---|---|---|
| Smart HDR | Multi-exposure image fusion | Experimental |
| Night Fusion | Multi-frame low-light processing | Experimental |
| Astro Photography | Extended exposure capture | Experimental |
| Star Trails | Multi-exposure light accumulation | Experimental |
| Light Painting | Bright-pixel accumulation | Experimental |
| Super Resolution | Multi-frame resolution reconstruction | Experimental |
| Panorama | Image alignment and stitching | Experimental |
| Macro | Close-range photography controls | Hardware dependent |
| RAW Capture | Unprocessed image capture | Hardware dependent |

The presence of an implementation does not guarantee consistent results across all devices. These features require further physical testing and optimization.

### Video Recording

- Dedicated video recording pipeline
- Portrait and landscape recording
- Real-time visual adjustments
- Experimental motion stabilization
- Slow-motion and time-lapse modes
- Recording recovery mechanisms
- Android media storage integration

### Audio Processing

- Native audio processing using C and C++
- RNNoise-based noise suppression
- Internal and external microphone support
- Adjustable noise suppression
- Audio signal processing and limiting
- Experimental USB microphone routing

### On-Device Intelligence

CamMax explores local machine learning for camera-related processing, including face and hand detection.

The project prioritizes on-device processing wherever possible to reduce network dependency and improve user privacy.

## Architecture

CamMax combines Android camera APIs, native processing, graphics rendering, and local machine learning.

```mermaid
flowchart TD
    A[Camera Hardware] --> B[CameraX and Camera2]
    B --> C[Capture Pipeline]
    C --> D[Image Processing Engine]
    C --> E[Video Recording Engine]
    D --> F[Computational Photography]
    D --> G[OpenGL Rendering]
    H[Microphone Input] --> I[Native Audio Processing]
    I --> J[RNNoise Processing]
    J --> E
    F --> K[Media Storage]
    E --> K
    G --> L[Live Camera Preview]
    M[On-Device ML Models] --> D
```

### Technology Stack

| Technology | Purpose |
|---|---|
| Kotlin | Android application logic |
| Jetpack Compose | User interface |
| CameraX | Camera integration |
| Camera2 | Hardware-level camera controls |
| C / C++ | Native audio processing |
| JNI | Kotlin and native code integration |
| OpenGL / EGL | Graphics and rendering |
| RNNoise | Audio noise suppression |
| TensorFlow Lite / LiteRT | On-device inference |
| Gradle | Build and dependency management |
| JUnit | Unit testing |

## Project Structure

```text
CamMax/
└── CamMax-clean-source/
    ├── app/
    │   ├── src/
    │   └── build.gradle.kts
    ├── gradle/
    ├── build.gradle.kts
    ├── settings.gradle.kts
    ├── gradle.properties
    ├── gradlew
    └── gradlew.bat
```

## Building from Source

### Requirements

- Android Studio
- Compatible Android SDK
- Compatible JDK
- Android NDK and CMake for native components
- Android device running Android 8.0 or later

### Clone the Repository

```bash
git clone https://github.com/AnshuDevX/CamMax.git
cd CamMax/CamMax-clean-source
```

Open the `CamMax-clean-source` directory in Android Studio and allow Gradle synchronization to complete.

### Build Debug APK

Linux or macOS:

```bash
./gradlew assembleDebug
```

Windows:

```powershell
.\gradlew.bat assembleDebug
```

Expected APK output directory:

```text
app/build/outputs/apk/debug/
```

### Run Unit Tests

```powershell
.\gradlew.bat testDebugUnitTest
```

A fresh build and device compatibility verification are recommended before distributing an APK.

## Known Limitations

CamMax is not currently presented as a production-ready replacement for a manufacturer's stock camera application.

Areas requiring investigation and improvement include:

| Area | Known Limitation or Investigation |
|---|---|
| Camera preview | Recovery after rendering failures |
| Video recording | Long-duration recording reliability |
| Recording recovery | Interrupted or incomplete MP4 files |
| External microphone | USB audio routing compatibility |
| Audio recording | Missing audio and synchronization failures |
| Image processing | Processing latency on low-end devices |
| Night photography | Noise, motion artifacts, and exposure quality |
| Astrophotography | Advanced astronomical calibration |
| Panorama | Alignment and stitching accuracy |
| Stabilization | Advanced motion compensation |
| Super Resolution | Reconstruction quality validation |
| Device compatibility | Differences between Android camera hardware |
| Thermal management | Performance during sustained workloads |

Some entries represent architectural limitations or potential failure paths rather than independently reproduced bugs.

Community testing is encouraged to help identify reproducible problems.

## Development Roadmap

- [ ] Expand physical device compatibility testing
- [ ] Improve camera preview recovery
- [ ] Optimize image processing performance
- [ ] Improve long-duration video recording
- [ ] Improve external microphone reliability
- [ ] Strengthen interrupted recording recovery
- [ ] Improve low-light image reconstruction
- [ ] Expand automated test coverage
- [ ] Introduce reproducible release builds
- [ ] Complete security and dependency review
- [ ] Improve developer documentation

## Privacy

CamMax prioritizes local camera and audio processing.

Camera and microphone permissions are required for relevant capture functionality. The project aims to minimize unnecessary access to personal information.

A comprehensive privacy and security review remains part of the development roadmap.

## Contributing

Contributions, technical feedback, and device compatibility reports are welcome.

Developers can contribute through:

- Bug reports and reproducible test cases
- Camera pipeline improvements
- Native audio processing
- Image processing optimization
- Android hardware compatibility testing
- Security improvements
- Documentation
- Automated testing

### Reporting a Bug

Please include:

1. Device manufacturer and model
2. Android version
3. CamMax version or commit
4. Steps to reproduce
5. Expected behavior
6. Actual behavior
7. Relevant logs or screenshots, if available

Please remove personal information from logs before submitting them.

[Report an Issue](https://github.com/AnshuDevX/CamMax/issues)

## Security

Please avoid publicly posting sensitive security findings, private credentials, or personal media.

Responsible vulnerability reporting procedures will be documented as the project develops.

## License

The project is being prepared for open-source distribution.

Final licensing and third-party component verification are pending. Third-party libraries and bundled models remain subject to their respective licenses.

## Acknowledgements

CamMax builds upon technologies and work from the Android and open-source developer communities, including:

- Android Open Source Project
- Android Jetpack
- Kotlin
- Xiph.Org RNNoise
- TensorFlow Lite / LiteRT

## Developer

<div align="center">

### Anshu Dixit

Independent Developer · India

Android Development • Software Engineering • Computational Photography • Open Source

[![GitHub](https://img.shields.io/badge/GitHub-AnshuDevX-181717?style=for-the-badge&logo=github)](https://github.com/AnshuDevX)

---

**CamMax — Exploring the possibilities of mobile photography.**

Developed with curiosity, experimentation, and a commitment to continuous improvement.

Copyright © 2026 Anshu Dixit

</div>
