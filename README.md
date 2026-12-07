# Safety Recorder

Android safety recorder starter project. It asks for microphone permission before recording and displays an ongoing notification with a Stop action.

Features: PCM 16-bit mono WAV, app-private output folder, foreground microphone service, explicit permission flow, no app-added noise suppression or automatic gain control.

Limitations: voice clarity at 7–10 metres is not guaranteed; pocket placement can muffle sound. Recording is not hidden: the ongoing notification and Android microphone indicator remain visible. Global volume-key interception is not included because Android does not provide reliable cross-device support while locked or while another app is active.

Open in Android Studio, sync Gradle, and build the app debug variant. This initial source has not yet been built or device-tested.

Recordings are stored in the app-specific Music/SafetyRecorder folder. Export them before uninstalling.