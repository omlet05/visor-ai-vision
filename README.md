# Visor AI Vision

**Hands-free hybrid on-device AI and visual accessibility companion for Meta smart glasses, powered by the Visor Development Kit (VDK).**

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Visor VDK](https://img.shields.io/badge/Visor_VDK-0.1.3-4CC9F0.svg)](https://github.com/macedonga/visor-kit)
[![Android API 31+](https://img.shields.io/badge/Android-API_31%2B-4ADE80.svg)](https://developer.android.com)
[![ABI arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a-FFD60A.svg)](#build-from-source)

Visor AI Vision combines **accessibility-first visual assistance for blind and low-vision wearers** with a **private, offline hybrid on-device AI engine and OpenAI-compatible loopback server** inside a single Android companion app and one persistent VDK session.

---

## What It Does

| Area | Capabilities |
| --- | --- |
| **Tab 1 — Vision (Accessibility)** | - **HD Photo Analysis**: `takePhoto()` (or `takeLivePhoto()` while live streaming without interrupting the feed) with **100% offline ML Kit OCR** and **direct in-process hybrid VLM scene description** (zero HTTP overhead).<br>- **Real-Time Live Vision**: Continuous `camera.live()` stream decoded via `LiveVideoDecoder` + `YuvFrameConverter`, configurable 1.5s–8.0s cadence, in-flight guard, and Jaccard/bigram `SpeechDeduplicator` so static scenes never repeat endlessly.<br>- **Hands-Free Triggers**: Configurable debounced glasses gestures (`TRIPLE_TAP` → HD describe/read, `PALM_HOLD` → toggle Live Vision) plus cold-start and active voice triggers (`vision`, `describe`, `décris`, `read text`, `lis`, `live vision`, `stop vision`).<br>- **Accessible Output & UI**: Direct spoken replies to glasses (`voice.speak` / `voice.reply` chunked `<= 500` chars) with Android accessibility `TextToSpeech` fallback, tactile haptics, and a WCAG 2.2 AA / TalkBack-first OLED high-contrast UI (`#000000` background, `>= 76dp` primary action buttons, `LiveRegionMode.Polite`, backend attribution).<br>- **Optional External VLM Override**: Disabled by default (uses Built-in Hybrid AI in-process); optionally routes Vision to any remote or LAN OpenAI-compatible VLM with AES-256-GCM Keystore API key storage. |
| **Tab 2 — Local AI (Hybrid Engine & Server)** | - **Loopback OpenAI-Compatible Server**: Ktor CIO server bound strictly to `http://127.0.0.1:8765/v1` (configurable port) exposing `/v1/models`, `/health`, and `/v1/chat/completions` (SSE streaming, non-streaming JSON, and multimodal `image_url` base64 payloads) for models `visor-hybrid`, `aicore-gemini-nano`, and `litertlm-local`.<br>- **Automatic Hybrid Routing**: Uses **Android AICore (Gemini Nano)** when unlocked and available, and transparently falls back to in-process **LiteRT-LM** (`.litertlm` models such as **Gemma 4 E2B IT Multimodal** or **Qwen2.5 1.5B**) when the screen is off/locked, in background, or unsupported — keeping voice & vision working **100% offline with the phone locked in your pocket**.<br>- **Built-In Model Manager**: Storage Access Framework `.litertlm` file importer, resumable HTTPS preset/custom URL downloader (optional ephemeral Hugging Face Bearer token), GPU/CPU accelerator selector with automatic CPU fallback, and model metadata inspection.<br>- **Direct Voice AI & Quick Test**: Handles `"local ai"`, `"ia locale"`, and `"nano"` voice queries through the same single VDK session, plus an in-app streaming Quick Test prompt card and live telemetry (active backend, lockscreen state, fallback reason, latency, chars/s). |

---

## Architecture

A single `AiVisionService` (`foregroundServiceType="specialUse"`) hosts one VDK connection (`Scope.CAMERA`, `Scope.INPUTS`, `Scope.VOICE`, `Scope.STATE`), the `OpenAiLocalServer`, and the shared in-process `HybridRouter`. Vision analysis invokes `HybridRouter` directly in-process with JPEG bytes (zero base64/JSON/loopback overhead) and falls back to offline ML Kit OCR if no VLM backend is ready.

```mermaid
flowchart LR
    Glasses["Meta Smart Glasses"] <-->|"Bluetooth / Wi-Fi Direct"| Visor["Visor App (com.macedonga.visor)"]

    subgraph App["Visor AI Vision (com.visorapps.aivision)"]
        Service["AiVisionService (Single Foreground Service + VDK Session)"]
        Server["OpenAiLocalServer (127.0.0.1:8765/v1)"]
        Analyzer["VisionAnalyzer (In-Process HD & Live)"]
        Router["HybridRouter (Auto / Local / AICore)"]
        AiCore["Android AICore (Gemini Nano)"]
        LiteRT["LiteRT-LM In-Process (.litertlm)"]
        OCR["ML Kit Text Recognition (Offline OCR)"]
        Speech["SpeechOut (voice.speak + TTS + Haptics)"]
    end

    Visor <-->|"VDK IPC (CAMERA, INPUTS, VOICE, STATE)"| Service
    Visor -->|"OpenAI Chat Completions (visor-hybrid)"| Server
    Service --> Analyzer
    Service --> Speech
    Speech -->|"Spoken Replies"| Visor
    Server --> Router
    Analyzer -->|"Direct In-Process JPEG"| Router
    Analyzer -->|"Offline OCR & Fallback"| OCR
    Router -->|"Unlocked / Foreground"| AiCore
    Router -->|"Locked / Background / Multimodal Fallback"| LiteRT
```

---

## Setup Guide

### 1. Prerequisites
- An Android phone running **Android 12+ (API 31+)** on **arm64-v8a**.
- **[Visor](https://github.com/macedonga/visor) (`com.macedonga.visor`) v4.1.0+** installed and paired with your Meta smart glasses.

### 2. Install & Grant VDK Permissions
1. Install the **Visor AI Vision** APK alongside **Visor**.
2. Open **Visor AI Vision** and allow notification permission when prompted (required for the persistent background foreground service).
3. Tap **Grant Visor Permissions** (or **Local AI → Request Scopes**) to approve `Scope.CAMERA`, `Scope.INPUTS`, `Scope.VOICE`, and `Scope.STATE` in Visor.

### 3. Load an On-Device `.litertlm` Model (Recommended)
1. Switch to the **Local AI** tab.
2. Under **LiteRT-LM On-Device Models**, download a curated preset (for example, **Gemma 4 E2B IT (Multimodal)** for full offline text + vision, or **Qwen2.5 1.5B Instruct** for fast text) or tap **Import .litertlm file** via Android's file picker.
3. Wait for the model to load — it will automatically reload on future service starts and power both Vision and Visor's assistant even while your phone screen is locked.

### 4. Connect Visor's Assistant to the Local Server (Optional)
To use Visor AI Vision's hybrid local AI as Visor's built-in voice assistant:
1. Open **Visor → Meta AI → Provider: Other**.
2. Set **Server** to `http://127.0.0.1:8765/v1` (copyable in one tap from the **Local AI** tab).
3. Set **Model** to `visor-hybrid` (or `aicore-gemini-nano` / `litertlm-local`). Leave the API key empty.

---

## Privacy & Security

- **Zero Google ML Kit Telemetry**: Google `datatransport` / CCT uploader services and receivers (`TransportBackendDiscovery`, `JobInfoSchedulerService`, `AlarmManagerSchedulerBroadcastReceiver`) are stripped at manifest merge time via `tools:node="remove"` and verified to have **0 matches** in the merged manifest.
- **Strict Loopback Binding**: `OpenAiLocalServer` binds strictly to `127.0.0.1` — never exposed on Wi-Fi or LAN.
- **Hardware-Backed Secret Storage**: The optional external VLM API key is encrypted with AES-256-GCM in `AndroidKeyStore` (`SecretStore.kt`) and never logged. Optional Hugging Face download tokens stay strictly in ephemeral memory and are never persisted or forwarded across HTTP redirects.
- **No Cloud Backup & Zero Serial Logging**: `android:allowBackup="false"` with full `data_extraction_rules.xml` exclusions. Glasses serial numbers are never read, stored, or logged.

---

## Known Limitations

- **Android AICore Foreground Restriction**: Android OS enforces foreground-app execution for Android AICore / Gemini Nano (`BACKGROUND_USE_BLOCKED` or OS inference restrictions when another app is in the foreground or the screen is off/locked). For reliable hands-free operation from your glasses while the phone is locked or in another app, **load a local `.litertlm` model** (such as *Gemma 4 E2B IT Multimodal*) in the **Local AI** tab so `HybridRouter` falls back automatically to in-process LiteRT-LM.
- **Device Hardware**: LiteRT-LM native libraries target `arm64-v8a`. Multimodal 2B models require ~3–4 GB of free RAM and ~3 GB of storage; devices whose GPU delegate cannot initialize a model automatically fall back to CPU.

---

## Build from Source

### Requirements
- **JDK 21**
- **Android SDK** with **Platform 37** (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`)
- Gradle Wrapper (`9.7.1`, included in repo)

### Build Commands
```bash
git clone https://github.com/omlet05/visor-ai-vision.git
cd visor-ai-vision

# Point Gradle to your Android SDK (or export ANDROID_HOME)
echo "sdk.dir=/path/to/android-sdk" > local.properties

# Assemble debug APK and run Android Lint
./gradlew :app:assembleDebug :app:lintDebug
```

The debug APK is written to:
`app/build/outputs/apk/debug/app-debug.apk`

---

## Localization

Visor AI Vision ships with complete **English** (`values/strings.xml`) and **French** (`values-fr/strings.xml`) UI, spoken prompts, voice command routing, and TalkBack accessibility labels (`locales_config.xml`).

---

## Credits & Disclaimer

- Built on **[Visor](https://github.com/macedonga/visor)** and the **[Visor Development Kit (`macedonga/visor-kit`)](https://github.com/macedonga/visor-kit)**.
- Uses [Google LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM), [ML Kit GenAI Prompt API](https://developers.google.com/ml-kit/genai), [ML Kit Text Recognition](https://developers.google.com/ml-kit/vision/text-recognition), and [Ktor CIO](https://ktor.io/).
- **Disclaimer**: Independent open-source community project licensed under the [Apache License 2.0](LICENSE). Not affiliated with, endorsed by, or sponsored by Meta Platforms, Inc. or Google LLC.
