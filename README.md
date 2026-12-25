# English Call

A voice conversation partner for learning English, built like a phone call.

- The app speaks first, opens a topic, reacts to what you say and keeps the conversation going.
- You answer with your voice; it answers out loud.
- Gentle corrections inside the conversation, never a grammar lecture.
- Android app (Kotlin + Compose) + a Cloudflare Worker that runs the conversation model on Workers AI (free allowance).

## Layout

- `app/` Android application. Voice in: Android SpeechRecognizer, with automatic fallback to server speech-to-text when the device has no recognizer. Voice out: Android TextToSpeech.
- `worker/worker.js` Cloudflare Worker: `/api/chat` (conversation), `/api/stt` (Whisper fallback).
- `.github/workflows/build.yml` builds the signed APK and captures screenshots on an emulator.

## Build

The APK is built by GitHub Actions on every push to `main`. Secrets used by the build:

| Secret | Meaning |
| --- | --- |
| `KEYSTORE_B64` | base64 of the release keystore |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |
| `APP_KEY` | shared key the app sends to the worker |

## Worker

```
ACCOUNT_ID=... CF_TOKEN=... APP_KEY=... bash worker/deploy.sh
```
