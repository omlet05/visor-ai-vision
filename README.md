# Visor AI Vision — v0.2.0 (Astra Edition)

**Hands-free Astra Local + Gemini Live multimodal AI and visual accessibility companion for Meta smart glasses, powered by the Visor Development Kit (VDK).**

[![Version: 0.2.0](https://img.shields.io/badge/Version-0.2.0_Astra_Edition-FFD60A.svg)](#whats-new-in-v020-astra-edition)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Visor VDK](https://img.shields.io/badge/Visor_VDK-0.1.3-4CC9F0.svg)](https://github.com/macedonga/visor-kit)
[![Android API 31+](https://img.shields.io/badge/Android-API_31%2B-4ADE80.svg)](https://developer.android.com)
[![ABI arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a-9E9EAC.svg)](#build-from-source)

Visor AI Vision combines **accessibility-first visual assistance for blind and low-vision wearers**, **Astra Local** (on-device smart scene/gyro gating, episodic visual memory, streaming sentence speech, live translation, and Android XR safety guardrails), **Gemini Live (Astra Cloud)** full-duplex audio+video, and a **private loopback OpenAI-compatible server** inside one Android companion app and one persistent VDK session.

---

## What's New in v0.2.0 (Astra Edition)

- **Astra Local Pipeline (100% On-Device)**:
  - **Smart Frame & Gyro Gating (`YuvSceneChangeDetector`)**: Sub-2 ms luminance MAD + optional `Scope.MOTION` (10 Hz glasses gyroscope) skips static scenes and blurry head turns, triggering promptly once your gaze settles.
  - **Episodic Visual Memory (`VisualMemoryStore`)**: Rolling 15-minute (max 60 entries) memory ring buffer recording HD/Live/OCR/Translate/Gemini Live observations for grounded recall (*"Where did I put my keys?"*, *"Qu'est-ce que j'ai vu ?"*).
  - **Streaming Sentence Speech (`StreamingSentenceBuffer` + `SpeechOut.speakStreaming`)**: Speaks each complete sentence as soon as local AI finishes generating it for low time-to-first-word latency.
  - **Dual-Mode Offline Live Translate (`LiveTranslator`)**: Instant HD Sign Translate, continuous Live Camera Translate (`LIVE_TRANSLATE_CAMERA`), and Offline Voice Live Translate (`Scope.MICROPHONE` → `visor.voice.transcripts()`).
  - **Zero-Silence Audio Earcons (`EarconPlayer`)**: Synthesized harmonic `AudioTrack` cues (capture, thinking, live start/stop, translate, barge-in, alert) fired synchronously before async IPC.
- **Gemini Live (Astra Cloud) Full-Duplex Audio + Video**:
  - Bidirectional `BidiGenerateContent` WebSocket streaming glasses microphone PCM (`LiveAudioDecoder` → 16 kHz mono resampler) + ~1 FPS camera JPEG (`LiveVideoDecoder`) with low-latency 24 kHz PCM playout (`LiveAudioPlayout`), sub-15 ms instant barge-in (toggleable), `sessionResumption`, optional Google Search grounding, `vision_recall_memory` tool bridge, and **automatic fallback to Astra Local** if cloud connectivity drops.
  - Supports `gemini-3.8-live`, `gemini-4-live`, `gemini-3.8-live-extended-thinking`, and custom model IDs with 5 prebuilt voices (`Puck`, `Charon`, `Kore`, `Fenrir`, `Aoede`) and 3 personas (`Accessibility`, `Assistant`, `Live Translate`).
- **Android XR Best Practices & Guided Vision**:
  - **Guided Vision Conversational Reframing** in both Gemini Live and Astra Local prompts (tells blind/low-vision users how to re-aim their head when signs, labels, or doorways are off-center or cut off).
  - **Wear-State, Thermal & Battery Guardrail**: Automatically pauses active Live Vision, Gemini Live, or Voice Translate when glasses are removed (`worn == false`), folded (`folded == true`), overheating (`SEVERE` / `CRITICAL` / `SHUTDOWN`), or critically low on battery (`<= 10%` and not charging).
- **VDK Assistant Tool Bridge (`Scope.ASSISTANT`)**:
  - Exposes `vision_recall_memory`, `vision_describe_now`, and `vision_translate_now` to Visor's assistant with graceful optional-scope degradation.

---

## Feature Matrix

| Tab | Capabilities |
| --- | --- |
| **Tab 1 — Vision (Accessibility + Astra)** | - **Giant `>= 76dp` Primary Actions**: Describe Scene (HD Photo), Read Text (Offline OCR), Translate Sign, Start/Stop Real-Time Vision, Start/Stop Gemini Live (Astra), Start/Stop Voice Translate, plus HD Live Photo without stopping the stream.<br>- **5 Real-Time Modes**: Offline OCR, Built-in Hybrid VLM (in-process), Live Camera Translate, Gemini Live (Astra Cloud), and Optional External VLM.<br>- **Episodic Visual Memory Card**: Rolling observation count, latest entries, natural-language Recall query, and one-tap Clear.<br>- **Astra Smart Vision & XR Card**: Smart Frame Gating + Sensitivity (`Low` / `Medium` / `High`), Earcons, Streaming Speech, Auto-Pause Unworn/Thermal/Low Battery, and Target Translation Language (`fr`, `en`, `es`, `de`, `it`, `pt`, `ja`, `zh`, `ar`).<br>- **Gemini Live Card**: Live status/transcript/stats banner + Android Keystore encrypted API key config, Model, Voice, Persona, Vision, Search, and Barge-In toggles.<br>- **Hands-Free Controls**: Debounced glasses gestures (`TRIPLE_TAP` / `PALM_HOLD`) + EN/FR voice triggers (`vision`, `describe`, `read text`, `translate`, `recall`, `gemini live`, `voice translate`, `stop vision`, `local ai`, `nano`). |
| **Tab 2 — Local AI (Hybrid Engine & Server)** | - **Loopback OpenAI-Compatible Server**: Ktor CIO server bound strictly to `http://127.0.0.1:8765/v1` serving `/v1/models`, `/health`, and `/v1/chat/completions` (SSE streaming + JSON + multimodal base64) for `visor-hybrid`, `aicore-gemini-nano`, and `litertlm-local`.<br>- **Automatic Hybrid Routing**: Android AICore (Gemini Nano) when unlocked/foreground → automatic fallback to in-process LiteRT-LM (`.litertlm`, e.g. **Gemma 4 E2B / E4B** or **Gemma 3n E2B / E4B** multimodal for Pixel Tensor G5) when locked, off-screen, or unsupported.<br>- **Model Manager & Telemetry**: SAF `.litertlm` importer, resumable HTTPS preset/custom downloader, GPU/CPU selector, Quick Test streaming prompt, and unified 7-scope VDK connection status. |

---

## Architecture

A single `AiVisionService` (`foregroundServiceType="specialUse"`) hosts one VDK connection (Core scopes: `CAMERA`, `INPUTS`, `VOICE`, `STATE`; Optional scopes: `MOTION`, `ASSISTANT`, `MICROPHONE`), `OpenAiLocalServer`, Astra Local engines, Gemini Live, and the shared `HybridRouter`.

```mermaid
flowchart LR
    Glasses["Meta Smart Glasses"] <-->|"Bluetooth / Wi-Fi Direct"| Visor["Visor App (com.macedonga.visor)"]

    subgraph App["Visor AI Vision v0.2.0 (com.visorapps.aivision)"]
        Service["AiVisionService (Single FGS + VDK Session + XR Guardrails)"]
        Server["OpenAiLocalServer (127.0.0.1:8765/v1)"]
        Astra["Astra Local (Scene/Gyro Gate + Memory + Translator + Earcons)"]
        GeminiLive["GeminiLiveClient (Full-Duplex 16k/24k PCM + 1 FPS Vision)"]
        Router["HybridRouter (AICore -> LiteRT-LM)"]
        OCR["ML Kit OCR (Offline)"]
        Speech["SpeechOut (Streaming voice.speak + TTS)"]
    end

    Visor <-->|"VDK IPC (Core + Motion/Assistant/Mic)"| Service
    Visor -->|"OpenAI Chat Completions (visor-hybrid)"| Server
    Service --> Astra
    Service --> GeminiLive
    Service --> Speech
    Speech -->|"Spoken Replies"| Visor
    Server --> Router
    Astra -->|"Direct In-Process JPEG & Text"| Router
    Astra -->|"Offline OCR & Fallback"| OCR
    GeminiLive -.->|"Auto Fallback on Drop"| Astra
    GeminiLive <-->|"Memory Recall Tool"| Astra
```

---

## Setup Guide

### 1. Prerequisites
- Android **12+ (API 31+)** on **arm64-v8a**.
- **[Visor](https://github.com/macedonga/visor) (`com.macedonga.visor`) v4.1.0+** installed and paired with your Meta smart glasses.

### 2. Install & Grant VDK Permissions
1. Install **Visor AI Vision** alongside **Visor**.
2. Open the app and allow notifications so the unified foreground service stays reliable in the background.
3. Tap **Grant Visor Permissions** to approve Core scopes (`CAMERA`, `INPUTS`, `VOICE`, `STATE`) and Optional Astra scopes (`MOTION`, `ASSISTANT`, `MICROPHONE`). Core Vision remains fully usable even if optional scopes are not granted yet.

### 3. Load an On-Device `.litertlm` Model (Recommended for Astra Local)
1. Open the **Local AI** tab.
2. Download **Gemma 4 E2B IT (Multimodal)** (or import **Gemma 4 E4B** / **Gemma 3n E2B / E4B** `.litertlm` via SAF) — ideal for full offline vision, translation, and memory recall on Pixel Tensor G5 even while the phone screen is locked.

### 4. Configure Gemini Live / Astra Cloud (Optional)
1. On the **Vision** tab, expand **Gemini Live (Astra Cloud) Settings**.
2. Paste your Google AI Studio API key and tap **Save API Key** (stored AES-256-GCM encrypted in Android Keystore).
3. Choose your model (`gemini-3.8-live`, `gemini-4-live`, etc.), voice, persona, and toggles, then tap **Start Gemini Live (Astra)** or say *"Hey Meta, gemini live"*.

### 5. Connect Visor's Assistant to the Local Server (Optional)
1. Open **Visor → Meta AI → Provider: Other**.
2. Set **Server** to `http://127.0.0.1:8765/v1` and **Model** to `visor-hybrid`. Leave the API key empty.

---

## Privacy & Security

- **Zero Google ML Kit Telemetry**: `TransportBackendDiscovery`, `JobInfoSchedulerService`, and `AlarmManagerSchedulerBroadcastReceiver` (`com.google.android.datatransport.*`) are removed via `tools:node="remove"` and verified to have **0 matches** in the merged manifest.
- **Strict Loopback Binding**: `OpenAiLocalServer` binds strictly to `127.0.0.1` — never exposed on Wi-Fi or LAN.
- **Hardware-Backed Keystore**: Both the Gemini Live API key and optional External VLM API key are encrypted with AES-256-GCM in `AndroidKeyStore` (`SecretStore.kt`), transmitted strictly via headers (`x-goog-api-key` / `Authorization`), and never placed in URLs, logs, or error strings.
- **No Cloud Backup & Zero Serial Logging**: `android:allowBackup="false"` with full `data_extraction_rules.xml` exclusions. Glasses serial numbers are never read, stored, or logged.

---

## Known Limitations

- **Android AICore Foreground Restriction**: Android OS enforces foreground-app execution for Android AICore / Gemini Nano (`BACKGROUND_USE_BLOCKED` when another app is in the foreground or the screen is off/locked). Load a local `.litertlm` multimodal model in the **Local AI** tab for reliable background & screen-off operation.
- **Device Hardware**: LiteRT-LM native libraries target `arm64-v8a`. Multimodal 2B–4B models benefit from devices with 8 GB+ RAM; GPU initialization failures fall back cleanly to CPU.

---

## Build from Source

```bash
git clone https://github.com/omlet05/visor-ai-vision.git
cd visor-ai-vision

echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleDebug :app:lintDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

---

## Localization & Credits

- Complete **English** (`values/strings.xml`) and **French** (`values-fr/strings.xml`) UI, spoken prompts, voice commands, and TalkBack labels.
- Built on **[Visor](https://github.com/macedonga/visor)** and **[`macedonga/visor-kit`](https://github.com/macedonga/visor-kit)**.
- **Disclaimer**: Independent open-source community project under the [Apache License 2.0](LICENSE). Not affiliated with Meta Platforms, Inc. or Google LLC.
