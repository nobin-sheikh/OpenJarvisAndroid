# Open Jarvis for Android

A small Kotlin app: you type a command, it reads the screen through an accessibility service, asks your OpenJarvis server what to do, and performs one action at a time (open app, tap text, type, scroll, back, home), up to 8 steps.

## Build
1. Open this folder in Android Studio (Koala or newer, JDK 17). It will sync Gradle and create the wrapper.
2. Run on your phone (USB debugging) or build an APK.

## Build the APK on GitHub (no PC needed)
1. Create a new GitHub repo and upload this project's contents to its root (including the hidden `.github` folder).
2. Pushing to `main` runs the **Build APK** workflow (Actions tab). Open the finished run and download the `OpenJarvis-debug-apk` artifact (a zip containing the APK).
3. Easier on a phone: tag a release (e.g. tag `v0.1`). The workflow then attaches `OpenJarvis-debug.apk` to the repo's Releases page, where you can tap to download it.
4. Open the APK on your phone and allow "install unknown apps" for your browser/file manager.
It builds a debug-signed APK, which is fine for personal use.

## Set up
1. On the server, make sure your OpenJarvis instance is reachable from the phone (same Wi-Fi, or a VPN/Tailscale address).
2. In the app set **Server URL**, **Chat path** and **Model**. The app sends an OpenAI-style request:
   `POST {url}{path}` with `{"model", "messages", "temperature"}` and reads `choices[0].message.content`.
   If your OpenJarvis server uses a different route or format, change the path, or edit `JarvisClient.chat`.
3. Tap **Enable accessibility service**, choose *Open Jarvis*, switch it on.
   (On Android 13+ for sideloaded apps: App info > ⋮ > *Allow restricted settings* first.)
4. Type a command such as `open Settings and scroll down` and tap **Run command**.

## "Hey Jarvis" voice trigger
Tap **3. Start "Hey Jarvis" listening** and grant the microphone (and notification) permission. A foreground service keeps listening.
- "Hey Jarvis open WhatsApp" runs "open WhatsApp" immediately.
- "Hey Jarvis" alone: the notification changes to "Listening...", then say the command.
It uses Android's built-in speech recognizer (`WakeWordService.kt`), so it needs the phone's speech service (Google) and usually an internet connection. Some phones play a small beep each time recognition restarts, and battery use is higher than a dedicated wake-word engine (e.g. Porcupine, which needs an access key).

## ElevenLabs voice
Enter your ElevenLabs API key and a **Voice ID** (copy it from your voice in the ElevenLabs dashboard), then tap **Test voice**. Replies are fetched from `POST https://api.elevenlabs.io/v1/text-to-speech/{voice_id}` and played as mp3. The default model is `eleven_flash_v2_5` (low latency); change it in the "Voice model" field if you prefer another.
If there is no key, no internet, or ElevenLabs returns an error, the app falls back to the phone's built-in voice (the log says so). Offline mode always uses the built-in voice.
The API key is stored in plain app preferences on the phone.

## Offline mode
Turn on **Use offline server** to send requests to a server on the phone instead of your online one (no internet needed once models are downloaded). It uses the same chat path and OpenAI-style request, so any local server with `/v1/chat/completions` works:
- Termux: install and start a server such as Ollama (`ollama serve`, then `ollama pull qwen2.5:1.5b`) or llama.cpp's `llama-server`. Check what your Termux repo offers; package names vary. Default URL is `http://127.0.0.1:11434` (Ollama's port); change it for other servers.
- Use a small model; phones are slow, and the reply timeout is 3 minutes.
- Offline mode also asks Android for on-device speech recognition for "Hey Jarvis". Download the offline speech language pack in your phone's speech settings (Google app > Settings > Voice > Offline speech recognition), or it won't work without internet.

## Notes
- Cleartext HTTP is enabled so a LAN server works. Use HTTPS or a VPN if the phone leaves your network.
- The model can only choose from the fixed action list in `JarvisAccessibilityService`; anything else is ignored.
- Files: `MainActivity.kt` (settings + log UI), `JarvisClient.kt` (server calls), `JarvisAccessibilityService.kt` (screen reading + actions).
