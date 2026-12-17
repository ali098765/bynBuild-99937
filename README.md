# ALAD Nova 1.2.0

A new Android app project created from scratch. The supplied ALAD ZIP was used as a product reference only; its source code was not copied into this project.

## Implemented in this build
- Kotlin + Jetpack Compose Android application (`com.alad.nova`).
- Arabic-first dark interface with RTL-friendly Arabic text.
- Android SpeechRecognizer microphone capture with partial and final results.
- English and several other source-language choices.
- Cloud translation using MyMemory, plus optional Gemini 3.8 Flash translation when the user supplies their own API key.
- Arabic output style prompt selection for a broad set of Arabic regional dialect labels. Actual dialect quality depends on Gemini; MyMemory generally returns standard Arabic.
- Android TextToSpeech playback with adjustable speech rate. Playback is restricted to Arabic voices whose installed voice metadata identifies them as female; availability depends on the device TTS engine and installed voices.
- Persistent translation history, copy, share, and save actions.
- Adjustable saved preferences for recognition mode, playback-audio gain/gate, and speech rate. Android's standard microphone SpeechRecognizer does not expose true sensitivity or noise-suppression DSP controls; the gain/gate affect only the captured playback-audio path.
- Draggable floating translation text window using Android overlay permission; long-press closes it.
- Android 10+ playback-audio capture using MediaProjection + AudioPlaybackCapture, with an explicit system consent prompt and a foreground service.
- Playback audio is split into PCM batches, converted to WAV, and sent to Gemini 3.8 Flash for paired source transcription and Arabic dialect translation. Batch size follows the selected mode (Fast 3s, Balanced 5s, Accurate 8s). This requires the user’s own Gemini API key and an internet connection.
- Basic digital gain and a simple amplitude gate are applied to captured playback audio using the sensitivity/noise controls. This is not advanced noise cancellation.
- Captured-audio results update the app transcript, translation history, and an already-open floating translation window.
- GitHub Actions workflow to build and upload a debug APK.

## Not included / not yet production-ready
- Playback capture is limited by Android 10+, user consent, device support, and source-app capture policy. Apps that mark playback as non-capturable cannot be captured. The implementation processes audio in three-, five-, or eight-second batches depending on the selected mode, so it is not zero-latency streaming. Capturing and playing apps must also be in the same Android user profile.
- Whisper, Parakeet, Zipformer and offline translation models are not bundled. They require compatible runtime integrations and large model files.
- No claim is made that every Arabic dialect is perfectly supported. Gemini may follow the requested dialect prompt; MyMemory does not guarantee dialect output.
- The floating overlay can be refreshed when each audio batch is translated, but it is not a word-by-word live subtitle stream.
- The Gemini API key is encrypted at rest with an AES-GCM key held in Android Keystore. It is sent to Google over HTTPS in the request header.
- The project has not yet been verified with a successful APK build in this environment because Gradle distribution/dependency downloads may be blocked by network DNS. GitHub Actions is configured to build it; the first remote build must be checked for dependency/API issues.

## Build
Push to `main` or `master`, or run **Build ALAD Nova APK** manually in GitHub Actions. The workflow uses the runner's preinstalled Android SDK and explicitly installs platform-tools, Android 35, and build-tools 35.0.0. It does not request the obsolete SDK package named `tools`.

Local build: `./gradlew assembleDebug` (JDK 17 and Android SDK 35 required; Gradle 8.7 is downloaded by the wrapper).
