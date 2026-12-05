# Dialo Setup Guide (Android App, Audio Helper, SIE, Live Voice & MCP)

Follow these steps to install Dialo on your Android phone, grant permissions, start the PC-free AI Audio Helper, configure **Superlinked SIE** + **Gemini / OpenAI**, and enable **MCP** and **Semantic Search / Document RAG**.

---

## Step 1: Download & Install the App

1. Download `dialo-release.apk` from the GitHub Release:
   > **Download APK:** https://github.com/hasanraiyan/dialo-ai/releases/download/v0.1.0/dialo-release.apk
   *(Release page: https://github.com/hasanraiyan/dialo-ai/releases/tag/v0.1.0)*
2. Open the downloaded `.apk` file on your Android phone (from your browser's Downloads or the Files app).
3. If Android prompts **"For your security, your phone currently isn't allowed to install unknown apps from this source"**, tap **Settings** → enable **Allow from this source** → go back and tap **Install**.
4. *(Optional, via PC & ADB)*:
   ```powershell
   adb install -r dialo-release.apk
   ```

---

## Step 2: Grant Permissions & Set Default Phone App

1. Open **Dialo** and tap **More (⋮)** in the top-right → **Settings**.
2. Tap **Setup & Audio Helper** (`Permissions, pairing, and audio helper`).
3. Under **Phone setup**:
   - Tap **Allow permissions** and grant:
     - **Phone & Call Logs** (required to place, screen, and manage calls)
     - **Contacts** (required to match caller names and search contacts)
     - **Microphone** (required for live voice calls, voice chat, and dictation)
     - **Notifications** (recommended for incoming calls, call summaries, and MCP approval alerts)
     - **Camera** *(optional, only if you want to take photos in Dialo Chat)*
   - Tap **Default phone app** and select **Dialo Phone** (`ROLE_DIALER`) so Dialo can handle incoming/outgoing calls and live AI call takeover.

<p align="center">
  <img src="docs/images/02-settings-main.png" alt="Dialo Settings" width="280" />
  <img src="docs/images/03-setup-helper.png" alt="Set up Dialo Phone and AI Audio Helper" width="280" />
</p>

---

## Step 3: Set Up the AI Audio Helper (PC-Free Wireless Debugging)

The **AI Audio Helper** runs locally on `127.0.0.1:8799` using Android's shell UID so the live AI can hear the caller and speak into the carrier call audio path — **without needing a PC**.

> **Requirements:**
> - Your phone must be connected to **Wi-Fi** during pairing and starting the helper.
> - **Notifications permission** must be allowed (the 6-digit pairing code is entered directly in a notification box).

### 3.1 Enable Developer Options & Wireless Debugging
1. In Dialo **Settings → Setup & Audio Helper**, under **AI calling (optional)**:
   - Tap **Open About phone** (or open Android **Settings → About phone → Software information**).
   - Tap **Build number** **7 times** until Android says **"Developer mode has been turned on"**.
2. Go back to Dialo and tap **Open Developer options** (or Android **Settings → Developer options**).
3. Scroll down and turn **ON** **Wireless debugging** (tap **Allow** if prompted for your Wi-Fi network).

### 3.2 Pair via the Notification Code Box (Important!)
1. Go back to Dialo **Settings → Setup & Audio Helper** and tap **Pair**.
   - Dialo starts mDNS discovery and posts a **"Dialo pairing"** notification with an **"Enter code"** action, then opens **Developer options**.
2. Tap **Wireless debugging** → **Pair device with pairing code**.
   - **Stay on this screen** (do not press Back or switch apps, otherwise Android cancels the pairing code).
3. Swipe down your **notification shade**, find the **"Dialo pairing"** notification, tap **Enter code**, type the **6-digit pairing code** shown on the screen, and submit.
4. Dialo automatically detects the pairing port and shows a **"Dialo helper"** status notification once paired.

### 3.3 Start the Audio Helper (& Audio Lab)
1. Return to Dialo **Settings → Setup & Audio Helper** and tap **Start helper**.
2. Wait a few seconds until **AI audio helper** shows:
   > **`Running. AI call audio and recording are ready.`**
3. *(Optional)* Tap **Open Audio Lab** to view live pairing/helper logs or test call audio routing.
4. *(Note)* The helper stops when your phone **reboots** or after an **app update** — just open **Settings → Setup & Audio Helper** and tap **Start helper** (or **Restart helper**) again. No need to re-pair!

### 3.4 Test Call Audio & `Who the AI listens to` (Device-Specific)
Different Android manufacturers (Samsung, Xiaomi, Pixel, OnePlus, etc.) route the downlink caller audio differently:
- Make **1–2 quick test AI calls** first.
- If the **other person's voice is not reaching the AI** (the AI cannot hear the caller), open **Dialo → Settings → AI settings → Voice call options → Who the AI listens to** and tap to switch between **`Other person on call (default)`** and **`Alternate stream`**.
- You can also toggle **Mute mic while AI talks** if the AI hears its own echo or goes silent mid-sentence.

---

## Step 4: Configure AI Providers & Models (SIE + Gemini / OpenAI)

Open **Dialo → More (⋮) → Settings → AI settings** and turn **ON** **Enable Dialo AI**.

### 4.1 Add Superlinked SIE (for LLM, STT & Embeddings)
1. Get your SIE key from [Superlinked Console](https://console.superlinked.com/) → **API keys** (US-region key with **Inference** scope).
2. In Dialo **AI settings**, tap **+ Add provider → Superlinked SIE** (uses `https://api.superlinked.com/v1`).
3. Paste your API key and tap **Save and load models**.

### 4.2 Add Google Gemini or OpenAI (for Live Voice Calls)
Live carrier voice calls and Sakura Voice require a **bidirectional realtime voice model** (Gemini Live or OpenAI Realtime).
1. Tap **+ Add provider → Google Gemini** (or **OpenAI**).
2. Paste your Gemini API key (from [Google AI Studio](https://aistudio.google.com/)) or OpenAI API key and tap **Save and load models**.

### 4.3 Assign Each Model Role

Under **Settings → AI → Models**, set:

| Model Role | Recommended Provider | Tested / Example Model | Used For |
| --- | --- | --- | --- |
| **Voice calls** | **Google Gemini** or **OpenAI** | `gemini-4-live` (or OpenAI Realtime) | Real-time bidirectional voice calls & Sakura Voice |
| **Chat assistant** | **Superlinked SIE** | `deepseek-ai/DeepSeek-V4.1-Flash-1017` | Streaming chat, tool calling (`search_library`, `search_call_history`, `prepare_ai_call`), and call summaries |
| **Speech-to-text** | **Superlinked SIE** | `openai/whisper-large-v3-turbo` or `nvidia/parakeet-tdt-0.6b-v3` | Voice dictation in chat |
| **Embedding model** | **Superlinked SIE** | `BAAI/bge-m3` | Semantic search over call transcripts (`CallSearchIndex`) and PDF/Word RAG (`LibrarySearchIndex`) |
| **Image generation / editing** *(optional)* | **Google Gemini** or **OpenAI** | `gemini-3.1-flash-lite-image` | Generating or editing images in chat |

<p align="center">
  <img src="docs/images/04-settings-ai.png" alt="AI Settings Providers and Models" width="280" />
  <img src="docs/images/05-settings-ai-indexes.png" alt="AI Settings STT and Embedding Model" width="280" />
</p>

---

## Step 5: Verify Search Indexes, Document RAG & MCP Remote Calling

Scroll down in **Settings → AI**:

### 5.1 Semantic Search & Document RAG Indexes
- Selecting an **Embedding model** (`BAAI/bge-m3`) automatically indexes your saved AI calls and Library documents in the background.
- Under **Automation & Persona**, you can inspect and manage both encrypted local indexes anytime:
  - **Call search index:** Shows `X of Y calls indexed` with **Reindex** and **Delete** buttons.
  - **Library search index:** Shows `X of Y docs indexed` with **Reindex** and **Delete** buttons.
- **Upload PDF / Word / Text Docs:** Tap **`+` → Files** in Chat (or **`+`** in **Library**) to upload `.pdf`, `.docx`, `.txt`, or `.md` files. Dialo extracts the text on-device, keeps the original filename, and indexes chunks for `search_library`, `get_doc_outline`, and `read_library_doc`.

### 5.2 Remote Calling & MCP Connection
1. Under **Remote Calling & Cloud Account**, tap **Sign in** with Google.
2. Turn **ON** **Enable Remote Calling**.
3. Confirm the status shows:
   > **`Gateway connected · Ready for MCP calls`**
4. Connect your MCP client (e.g., ChatGPT / Claude) to your Dialo backend `/mcp` URL via OAuth 2.1. When your phone is online, MCP tools (`make_call`, `search_call_history`, `get_call_result`, `get_call_transcript`, `list_calls`) proxy directly to your phone.

<p align="center">
  <img src="docs/images/06-settings-ai-search-indexes.png" alt="Remote Calling and Cloud Account" width="280" />
  <img src="docs/images/07-settings-ai-automation.png" alt="Call and Library Search Index Controls" width="280" />
</p>
