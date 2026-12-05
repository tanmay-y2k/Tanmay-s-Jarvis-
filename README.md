# Thia: Hands-Free Voice Assistant for Android

Thia is a personal voice assistant for Android that listens for the wake word **"Thia"** and runs your commands by voice. Wake word detection, speech recognition and phone commands work **offline**. Internet is used only for optional online answers.

> Status: early beta. Expect bugs, and please report them as Issues.

## Features

**Voice and wake word**
- Always-on wake word "Thia" through a foreground service (works with the screen off)
- Offline speech recognition with Vosk, or Android's on-device recognizer (English India and Hindi)
- Works with Hindi, English and Hinglish commands
- Fast response: one continuous microphone stream from wake word to command
- Whisper and low-voice support with automatic gain
- Auto-correct for misheard words, with multiple recognition candidates and a learning feature
- Fewer false wake-ups when people are talking nearby

**Phone control**
- Flashlight, time, date, battery
- Call contacts by name
- Lock or wake the screen, go home, recent apps, close app
- Open any app by name, open system settings
- Brightness, Do Not Disturb, timers and alarms

**Music**
- Built-in music player with playlists and liked songs
- "Play [song]", "play my liked songs", pause, next, previous, volume

**Custom commands**
- Create your own voice routines (for example "Study mode": turn on Do Not Disturb, open an app, start a timer)

**Hybrid online mode (optional)**
- Ask general questions and get short spoken answers using a Gemini API key, or free Wikipedia summaries without a key
- If the internet is off, Thia asks before opening the Wi-Fi panel
- Offline commands never need internet

## Requirements
- Android 8.0 (API 26) or newer
- Microphone, notification, contacts, phone and music permissions
- A Vosk speech model (import the `.zip` in Settings, for example `vosk-model-small-en-us-0.15` or the small Indian English model)

## Install (no PC needed)
1. Open the **Actions** tab of this repository.
2. Run **Build Jarvis APK** and wait for it to finish.
3. Download the `Jarvis-debug-apk` artifact, extract it and install the APK.
4. Open Thia, grant permissions, and import a Vosk model in Settings.

## Example commands
- "Thia, flashlight on"
- "Thia, call Mom"
- "Thia, open WhatsApp"
- "Thia, set a timer for 5 minutes"
- "Thia, play my liked songs"
- "Thia, who is Albert Einstein?" (online)

## Limitations
- Android does not let normal apps run while the phone is fully powered off, or power the phone on or off.
- Android 12 and newer restrict starting apps from the background, so some commands work best with the screen on.
- Unlike Google's built-in assistant, Thia cannot use the phone's special low-power hotword chip, so always-on listening uses some battery.
- Turning Wi-Fi or mobile data on automatically is not allowed by Android, so Thia opens the system panel and you tap once.

## Privacy
- Wake word detection and speech recognition run on your device.
- Online questions are sent to Google's Gemini API or Wikipedia only when you ask them. Do not say private information in online questions.
- Your API key is stored on your device.

## Tech
Kotlin, Jetpack Compose, Vosk, Android SpeechRecognizer, Media3 ExoPlayer, Room, DataStore, foreground services.

## Contributing
Bug reports and ideas are welcome. Please open an Issue.

## License
Add a license file (for example MIT) before sharing the project publicly.
