# ACRUX

Personal Android AI assistant built with Kotlin and Jetpack Compose.

## First batch
- Futuristic control-center home
- Groq-powered text chat using an OpenAI-compatible endpoint
- Tap-to-use Android speech recognition and Text-to-Speech responses
- Custom assistant name and greeting
- Auto, English, Hindi and Hinglish language settings
- Quick web search and 5-minute timer intents
- Basic app / website opening command
- Private preferences for settings and API key
- GitHub Actions debug APK workflow

## Build APK
Every push to `main` starts **ACRUX Android APK**. You can also run it from Actions → ACRUX Android APK → Run workflow. The debug APK is uploaded as the `ACRUX-debug-apk` artifact.

## AI setup
Open ACRUX → Settings and enter your own Groq API key. It is saved in app-private preferences and is not stored in this repository. AI chat requires internet access.

## Privacy and limitations
Microphone permission is requested only after tapping voice input. This build uses Android's system speech recognition and does not store raw audio. Always-on wake-word and clap activation are not included yet; they require a user-visible foreground service and explicit microphone/battery controls.

Package: `com.acrux.assistant`
