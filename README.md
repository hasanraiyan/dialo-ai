# Dialo

An AI-native Android dialer and multimodal personal assistant built with Kotlin and Jetpack Compose.

Dialo replaces the system phone app (`ROLE_DIALER`) and integrates with Android's system assistant role (`ROLE_ASSISTANT`), combining traditional telephony with live AI call screening/takeover, real-time voice conversations with an animated Sakura avatar, an encrypted virtual file system for personal memory, and a policy-gated device tool gateway.

---

**Dialo Cloud is deprecated due to high response latency and has no planned release.** Android uses bring your own key (BYOK).

## Integration with Superlinked SIE

Dialo uses [Superlinked Inference Engine (SIE)](https://superlinked.com/docs) for streaming Android chat and model-directed tool calls. A user can ask Dialo a question, let the model request an available Android tool, and get an answer based on the tool result. SIE runs inference while Dialo handles conversation state, tool permissions, and device actions.

Android connects directly to SIE's OpenAI-compatible API with the user's own key. The app stores the key in its Android Keystore-backed encrypted store. No shared hackathon key or Dialo Cloud account is required. [SIE integration reference](https://superlinked.com/docs/integrations)

### Set up SIE on Android

1. Sign in to the [Superlinked Console](https://console.superlinked.com/), open **API keys**, and create a US-region key with **Inference** scope. Copy the key when it is shown. [Serverless quickstart](https://superlinked.com/serverless/quickstart) · [Region and account guidance](https://superlinked.com/docs/cloud/faq)
2. In Dialo, go to **Settings → AI → Add provider → Superlinked SIE**. **Get API key** opens the same official console. The preset uses `https://api.superlinked.com/v1`.
3. Paste your key into **API key**, then tap **Save and load models**. This checks access by listing models.
4. Return to **Settings → AI → Chat assistant**, pick **Superlinked SIE**, and choose **DeepSeek Flash** or one of the other tested chat models. Optionally, open **Settings → AI → Speech-to-text** to select `nvidia/parakeet-tdt-0.6b-v3` (or another SIE transcription model) for voice dictation. Open Dialo chat and send a message. Usage is tracked in your Superlinked account.

### Models tested with streaming tool calls

| Model | SIE model ID |
| --- | --- |
| **DeepSeek Flash** (recommended) | `deepseek-ai/DeepSeek-V4.1-Flash-1017` |
| Qwen 27B | `Qwen/Qwen3.8-27B-FP8` |
| Qwen 4B | `Qwen/Qwen3.5-4B` |
| GLM Flash | `zai-org/GLM-5.3-Flash:relay` |

Each model returned a streamed function call in a direct API probe using a synthetic tool. Account access and rollout can affect which models appear in the picker. The SIE preset supports text chat and speech-to-text (`nvidia/parakeet-tdt-0.6b-v3` and `whisper`/`transcribe` models). Live voice and image generation/editing are configured separately. An additional API probe also verified streamed tool calling with `zai-org/GLM-5.4`. It is not part of the preset's current model list.

### Demo walkthrough

1. Show the SIE provider preset, its **Get API key** link, and the selected chat model. Keep the key masked.
2. Ask a simple question and show the response streaming in Dialo.
3. Ask Dialo to find an item in a demo text file already imported into the Library, with Library tools enabled. Show the tool step and the answer based on the file contents. This demonstrates SIE tool calling and Dialo's on-device tool execution in the same conversation.

SIE also exposes models for document search, reranking, OCR, and transcription. Transcription models (such as `nvidia/parakeet-tdt-0.6b-v3` and `openai/whisper-large-v3-turbo`) can be selected in **Settings → AI → Models → Speech-to-text** for voice dictation (`VoiceDictation`). Examples from the configured account's catalogue for document search, reranking, and OCR include `BAAI/bge-m3`, `Qwen/Qwen3-Reranker-0.6B`, and `docling:ocr`; these remain candidates for future features and are outside the Android SIE picker. [SIE documentation and model catalogue](https://superlinked.com/docs)

## Repository Structure

```text
dialo/
├── android-companion/   # Android application (Gradle / Kotlin / Jetpack Compose)
├── backend/             # Dialo Cloud FastAPI backend (4-role AI gateway, auth, credits, admin)
├── website/             # Admin & web dashboard (Next.js)
└── LICENSE              # Apache License 2.0
```

---

## Features

### 1. Full Android Dialer & In-Call UI
- **Default Phone App (`ROLE_DIALER`)**: Implements `InCallService` (`DialerInCallService`) with a custom `InCallActivity`, incoming call screen, keypad, smart dial, recents, contacts, call details, blocked numbers, voicemail, and call recordings.
- **Encrypted Call Records**: Call transcripts, notes, and outcomes are sealed locally using Android Keystore AES-256-GCM (`SecretStore`).

### 2. AI Call Screening & Live Call Takeover
- **Live AI Call Handling (`AiCallSession`)**: Hand over an active or incoming call to a live voice model that listens to the caller, speaks into the call, maintains a per-call scratchpad, and flags items for the user.
- **Strict Tool Isolation**: SIM call AI tools (`note`, `set_caller`, `set_outcome`, `flag_for_user`, `end_call`) are isolated inside `AiCallSession` and never exposed to the general assistant tool registry.
- **Automation & Personas**: Configurable call-handling rules, default instructions, never-AI number lists, and custom personas (`AiAutomation`, `AiPersona`).
- **PC-Free Wireless Debugging Audio Helper**: Pairs directly with the device's own Wireless Debugging ADB daemon via `libadb-android` (`SelfAdb`, `PairingFlow`, `HelperControl`) to start the local shell-UID audio helper on `127.0.0.1:8799` for call audio capture/injection without a PC.

### 3. Multimodal Assistant (Chat & Real-Time Voice)
- **Multi-Provider Support (`AiStore`, `AiApi`)**:
  - **Superlinked SIE** — streaming text chat, tool calling, and speech-to-text (`nvidia/parakeet-tdt-0.6b-v3`) with a personal SIE key
  - **Google Gemini** (`https://generativelanguage.googleapis.com`) — Gemini Live (`bidiGenerateContent`), chat, image, and speech-to-text models
  - **OpenAI** (`https://api.openai.com/v1`) — Realtime, GPT chat, image, and speech-to-text (`whisper-1`, `gpt-4o-transcribe`, `gpt-4o-mini-transcribe`) models
  - **OpenAI-Compatible** — Any custom HTTPS endpoint (including `/audio/transcriptions` for STT)
- **Keystore-Backed Secrets**: API keys are encrypted at rest with a hardware-backed/Android Keystore key (`SecretStore`).
- **Rich Chat UI**: Streaming responses with Markdown, tables, strikethrough, LaTeX (`Markwon`), code highlighting, voice dictation (`VoiceDictation`), camera/library image attachments, and image generation/editing (`ImageService`).
- **Sakura Voice Avatar**: Real-time voice sessions (`DialoVoiceSession`, `GeminiLiveClient`) drive an animated Sakura avatar (`SakuraRigLayers`, `SakuraPcmAnalysis`, `assets/voice_avatar/`) with PCM audio lip-sync, idle motion, facial expressions, and reactions.

### 4. System Assistant Integration (`ROLE_ASSISTANT`)
- Implements Android's `VoiceInteractionService` (`DialoAssistantService`, `DialoSessionService`, `DialoRecognitionService`).
- Triggered on demand without local wake-word detection, always-on microphone capture, or underlying screen/view-hierarchy scraping.

### 5. Encrypted Virtual File System & Personal Memory
- **Unified VFS (`VirtualFileSystem`)**: Exposes `/user/` (personal memory), `/workspace/` (thread workspace), and authorized `/library/` paths.
- **Tink Streaming Encryption**: Backed by `EncryptedFileStore` using Google Tink `StreamingAead` and Android Keystore keys.
- **Policy-Gated Memory**: Personal memory reads/writes are authorized per turn via `PersonalMemoryPolicy`.

### 6. Central Tool Registry & Discovery Gateway
Tools are registered in `DefaultToolRegistry` and exposed through `ToolDiscoveryGateway` with runtime scoping (`CHAT`, `VOICE`, `BOTH`), argument validation (`StrictJson`), token budgeting (`ToolBudget`), and risk/approval policies across 12 tool groups:

| Group ID | Domain |
| --- | --- |
| `filesystem` | Sandboxed VFS operations (`ls`, `glob`, `grep`, `read_file`, `write_file`, `edit_file`, `delete_file`, `present_file`) |
| `phone` | Call history, contacts, SMS composition, and AI call preparation |
| `call_assistant` | Automation rules, personas, default instructions, and never-AI numbers |
| `internet` | Web search and weather forecasts |
| `avatar` | Sakura avatar expressions and reactions |
| `image` | Image generation and editing |
| `calendar` | Device calendar read/write via `CalendarRepository` |
| `notifications` | Notification intelligence via `NotificationListener` |
| `apps` | Installed app discovery and launching |
| `alarms` | Alarm and timer intents |
| `navigation` | Geo and navigation intents |
| `device` | Device actions and intent execution |

---

## Tech Stack

- **Language**: Kotlin `1.9.24` (JVM 17)
- **UI**: Jetpack Compose (BOM `2024.09.03`), Material 3, Markwon `4.6.2`
- **Build**: Android Gradle Plugin `8.5.2`, Gradle `9.6.0`
- **SDK**: `minSdk = 26`, `targetSdk = 34`, `compileSdk = 34`
- **Networking**: OkHttp `4.12.0`
- **Camera**: CameraX `1.3.4`
- **Security / Crypto**: Google Tink (`tink-android:1.24.0`), Android Keystore, BouncyCastle, Conscrypt
- **On-Device ADB**: `libadb-android:3.1.1`

---

## Building & Testing

All Android project files live in `android-companion/`.

### Prerequisites
- JDK 17
- Android SDK (Platform 34)

### Build Debug APK
```bash
cd android-companion
./gradlew assembleDebug
```
On Windows PowerShell:
```powershell
cd android-companion
.\gradlew.bat assembleDebug
```

### Run Unit Tests
```bash
cd android-companion
./gradlew testDebugUnitTest
```

### Release Signing
Release builds read signing configuration from environment variables when `ANDROID_KEYSTORE_PATH` is set and points to a valid keystore:
- `ANDROID_KEYSTORE_PATH`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Optional version overrides via Gradle properties or environment variables:
- `versionCode` / `ANDROID_VERSION_CODE`
- `versionName` / `ANDROID_VERSION_NAME`

---

## Backend AI Gateway & Superlinked Serverless

For the hackathon, the `backend/` AI gateway uses a simplified **4-role model configuration** defined in `backend/app/core/models.py`, with **Superlinked Serverless** ([https://superlinked.com/serverless](https://superlinked.com/serverless)) powering the DeepSeek LLM inference endpoint.

Each of the 4 roles has its model name and provider type (`gemini`, `openai`, or `openai-compatible`) hardcoded in `backend/app/core/models.py`, and reads its Base URL and API Key from 8 environment variables (see `backend/.env.example`):

| Role | Provider Type | Base URL Env Var | API Key Env Var | Default / Hackathon Endpoint |
| --- | --- | --- | --- | --- |
| **Voice** | `gemini` | `DIALO_VOICE_BASE_URL` | `DIALO_VOICE_API_KEY` | Gemini Live WebSocket endpoint |
| **LLM (DeepSeek)** | `openai-compatible` | `DIALO_LLM_BASE_URL` | `DIALO_LLM_API_KEY` | [Superlinked Serverless](https://superlinked.com/serverless) (`https://api.superlinked.com/v1`, model `deepseek-ai/DeepSeek-V4.1-Flash-1017`) |
| **Image Generation** | `openai` | `DIALO_IMAGE_GEN_BASE_URL` | `DIALO_IMAGE_GEN_API_KEY` | `https://api.openai.com/v1` |
| **Image Edit** | `openai` | `DIALO_IMAGE_EDIT_BASE_URL` | `DIALO_IMAGE_EDIT_API_KEY` | `https://api.openai.com/v1` |

To list available models from your configured `DIALO_LLM_BASE_URL` (e.g. to verify the exact DeepSeek model ID on Superlinked Serverless once `DIALO_LLM_API_KEY` is set in `backend/.env`):

```bash
cd backend
python -m app.core.models
```

---

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
