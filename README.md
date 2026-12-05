# Dialo

An AI-native Android dialer and multimodal personal assistant built with Kotlin and Jetpack Compose.

Dialo replaces the system phone app (`ROLE_DIALER`) and integrates with Android's system assistant role (`ROLE_ASSISTANT`), combining traditional telephony with live AI call screening/takeover, real-time voice conversations with an animated Sakura avatar, an encrypted virtual file system for personal memory, and a policy-gated device tool gateway.

> **New to Dialo?** Follow the step-by-step **[Setup Guide (SETUP.md)](SETUP.md)** with screenshots for APK installation, permissions, PC-free AI Audio Helper pairing, Superlinked SIE + Gemini/OpenAI setup, and MCP remote calling.

---

**Dialo Cloud is deprecated due to high response latency and has no planned release.** Android uses bring your own key (BYOK).

## Track 1 Use Case: Agentic Businesses in India

Dialo helps an Indian wholesaler handle credit-extension requests that arrive by phone. In the demo, a kirana retailer calls in Hinglish to request more time to pay an invoice. Dialo captures the invoice, amount and requested date, then flags the request for the owner’s decision. The owner can use Dialo Chat to review the call and approve a calendar follow-up.

[Run the live demo](TRACK1_DEMO.md)

---

## Integration with Superlinked SIE

Dialo uses [Superlinked Inference Engine (SIE)](https://superlinked.com/docs) (`https://api.superlinked.com/v1`) as its primary **BYOK (Bring Your Own Key)** inference provider on Android, with all keys encrypted at rest in Android Keystore (`SecretStore`).

### Where SIE is Used in Dialo

| Role in Dialo | Settings Location | API Endpoint | Tested / Supported Models | Used For |
| --- | --- | --- | --- | --- |
| **Chat Assistant** | **Settings → AI → Chat assistant** | `POST /chat/completions` | `deepseek-ai/DeepSeek-V4.1-Flash-1017` (recommended), `Qwen/Qwen3.8-27B-FP8`, `Qwen/Qwen3.5-4B`, `zai-org/GLM-5.3-Flash:relay` | Streaming chat, Hinglish/multilingual reasoning, and function/tool calling (`DefaultToolRegistry`) |
| **Speech-to-Text** | **Settings → AI → Speech-to-text** | `POST /audio/transcriptions` | `nvidia/parakeet-tdt-0.6b-v3`, Whisper/transcribe models | On-demand voice dictation (`VoiceDictation`) in chat |
| **Embedding Model** | **Settings → AI → Embedding model** | `POST /embeddings` (`CloudEmbeddingClient`) | SIE embedding models (e.g., `BAAI/bge-m3`, `embed` / `bge` / `minilm` / `e5` / `gte-` models) | Semantic search over call records (`CallSearchIndex`) and RAG over PDF/Word/text Library docs (`LibrarySearchIndex`) |

> Live bidirectional voice (`Gemini Live` / `OpenAI Realtime`) and image generation/editing are configured separately under **Settings → AI → Models**.

### Set up SIE on Android

1. Sign in to the [Superlinked Console](https://console.superlinked.com/), open **API keys**, and create a US-region key with **Inference** scope. [Serverless quickstart](https://superlinked.com/serverless/quickstart) · [Region and account guidance](https://superlinked.com/docs/cloud/faq)
2. In Dialo, go to **Settings → AI → Add provider → Superlinked SIE** (preset base URL: `https://api.superlinked.com/v1`).
3. Paste your key into **API key** and tap **Save and load models**.
4. Under **Settings → AI → Models**, select **Superlinked SIE** for:
   - **Chat assistant** (e.g., `deepseek-ai/DeepSeek-V4.1-Flash-1017`)
   - **Speech-to-text** (optional, e.g., `nvidia/parakeet-tdt-0.6b-v3`)
   - **Embedding model** (e.g., an SIE embedding model) — selecting an embedding model automatically backfills `CallSearchIndex` and `LibrarySearchIndex` in the background. You can also **Reindex** or **Delete** the call search index anytime under **Settings → AI → Call search index**.

---

## Remote Telephony MCP Server (OAuth 2.1 + WebSocket Proxy)

Dialo exposes an **MCP (Model Context Protocol)** server in `backend/app/mcp_server/` (`FastMCP` with OAuth 2.1 + PKCE in `backend/app/mcp_oauth/`) so external AI clients (such as ChatGPT or Claude) can place, monitor, and search calls through the user's connected Android phone.

### Architecture

- **Android Phone = Execution & Encrypted Storage:** The phone maintains a persistent WebSocket (`DeviceConnection.kt` ↔ `DeviceConnectionHub` in `backend/app/gateway/service.py`), executes SIM calls (`RemoteCallDispatcher`), pushes live `call_event` / `call_result` updates, and holds the encrypted `CallRecords` (`ai_calls.enc`) + `CallSearchIndex` (`call_search_index.enc`).
- **Backend Server = OAuth Gateway & WebSocket Proxy:** Authenticates MCP clients via OAuth 2.1, relays call commands (`make_call`, `cancel_call`) to the phone, and proxies `search_call_history` directly to the phone's encrypted semantic index over WebSocket RPC (`request_device` / `rpc_response`) — falling back to PostgreSQL keyword search only if the phone is offline.

### Exposed MCP Tools (`backend/app/mcp_server/server.py`)

| MCP Tool | Scope | Description |
| --- | --- | --- |
| `list_devices` | `devices:read` | Discover authorized Android phones and SIMs |
| `get_device_status` | `devices:read` | Check online status, call state, and AI/dialer readiness |
| `make_call` | `calls:write` | Initiate an asynchronous AI-powered phone call (with device approval support) |
| `schedule_call` | `calls:write` | Schedule an AI call for a future ISO-8601 timestamp |
| `get_call_status` | `calls:read` | Check progress of a call by `call_id` |
| `get_call_result` | `calls:read` | Retrieve structured outcome, summary, key findings, action items, and commitments |
| `get_call_transcript` | `transcripts:read` | Retrieve paginated speaker-labelled transcript entries |
| `cancel_call` | `calls:write` | Cancel a scheduled, queued, or active call |
| `list_calls` | `calls:read` | List calls requested through the authorized connection |
| `search_call_history` | `calls:read` | Semantic + keyword search over saved AI call notes, summaries, and transcripts (proxies to the phone's `CallSearchIndex` when online, with cloud keyword fallback when offline) |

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

### 5. Semantic Search & On-Device Document RAG (PDF, Word, Text)
- **Call History Semantic Search (`CallSearchIndex`)**: Speaker-split transcript, note, and summary chunks embedded via `CloudEmbeddingClient` (`ModelRole.EMBEDDING`), stored in an encrypted binary `ByteBuffer` (`vec_b64`) index (`call_search_index.enc`), with a `0.55` semantic cosine threshold, automatic on-demand backfill, and offline keyword fallback.
- **PDF & Word (`.docx`) Library RAG (`LibrarySearchIndex`, `DocumentExtractor`)**: Upload `.pdf` (`pdfbox-android`) or `.docx` (`word/document.xml`) files directly from **Chat `+` → Files** or **Library**. Files keep their native `.pdf`/`.docx` names while extracted UTF-8 text is stored encrypted in `VirtualFileSystem` and indexed into `library_search_index.enc` using overlapping, heading-aware chunks with 1-based line ranges.
- **RAG & Document Tools**: `search_library` (supports direct `file_id`, `path_prefix`, and hybrid semantic + keyword ranking), `list_library_docs`, `get_doc_outline`, `read_library_doc`, `search_call_history`, plus `ls`, `glob`, `grep`, `read_file`, `write_file`, `edit_file`, `delete_file`, and `present_file`.

### 6. Encrypted Virtual File System & Personal Memory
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

### Build & Install Debug APK
```bash
cd android-companion
./gradlew assembleDebug
./gradlew installDebug   # installs onto a connected ADB device
```
On Windows PowerShell (with Android Studio JBR):
```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
cd android-companion
.\gradlew.bat installDebug --console=plain
```

### Run Android Unit Tests
```bash
cd android-companion
./gradlew testDebugUnitTest
```

### Run Backend / MCP Server & Tests
```bash
cd backend
python -m venv .venv
# Activate .venv, install dependencies, configure .env from .env.example
pytest tests/unit -q
uvicorn app.main:app --host 0.0.0.0 --port 8000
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
