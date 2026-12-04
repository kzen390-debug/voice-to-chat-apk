# VoiceToChat APK (Floating Mic + Auto-Send Accessibility Service)

An Android app (Kotlin) that floats a draggable microphone bubble over any app (Messenger, WhatsApp, ChatGPT, Discord, Telegram, etc.), transcribes your speech in real time, types it into the active chat box, and automatically taps **Send**.

## How to Build the `.apk` on GitHub (No Local Android Studio Needed)

1. Open the **Actions** tab in your GitHub repository.
2. Wait for the **Build Android Debug APK** workflow to finish (~2 minutes).
3. Click the completed workflow run and download the **`VoiceToChat-debug-apk`** artifact (`app-debug.apk`).
4. Transfer `app-debug.apk` to your Android phone and install it (enable *Install unknown apps* if prompted).

## Setup on Android

1. Open **VoiceToChat** and grant the 3 required permissions:
   - **Microphone** (`RECORD_AUDIO`)
   - **Display over other apps** (`SYSTEM_ALERT_WINDOW`)
   - **Accessibility Service** (enable **VoiceToChat Auto-Send** in Android Accessibility settings)
2. Choose your speech language (e.g. `en-US`, `en-PH`, `fil-PH`) and toggle **Auto-Send** / **Continuous Mic** as desired.
3. Tap **Start Floating Mic**, switch to Messenger, WhatsApp, or ChatGPT, tap the floating mic bubble, and speak!
