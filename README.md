# GPT4All for Android (Offline ARM64 GGUF Engine)

A genuine offline Android port of the upstream [nomic-ai/gpt4all](https://github.com/nomic-ai/gpt4all) inference backend, running local GGUF language models directly on `arm64-v8a` Android devices using the Android NDK, CMake, JNI, and Jetpack Compose—with zero cloud AI dependencies and zero network calls.

## Architecture Overview

1. **Upstream Native Inference Core (`app/src/main/cpp/`)**
   - Reuses upstream `gpt4all-backend` (`llmodel`, `llmodel_c`, `llmodel_shared`, `dlhandle`, `llamamodel`, `sysinfo`) directly.
   - Reuses the exact pinned upstream `llama.cpp-mainline` submodule (`nomic-ai/llama.cpp` commit `11f734c3b0334dbae4823b4a7467764e447fc6d6`), including `ggml`, `ggml-aarch64` NEON kernels, `ggml-quants`, and `llamafile/sgemm`.
   - Built via CMake (`3.22.1`) and Android NDK (`27.2.12479018`) for `arm64-v8a`, producing:
     - `libllamamodel-mainline-cpu.so` (upstream LLaMA/GGUF implementation loaded dynamically by `llmodel`)
     - `libllmodel.so` (upstream model abstraction and backend loader)
     - `libgpt4all_jni.so` (Android session lifecycle, RAM check, GGUF inspection, streaming JNI bridge)
     - `libc++_shared.so`

2. **JNI Bridge (`com.example.nativebridge`)**
   - `Gpt4AllNative`: JNI bindings for engine initialization, device RAM queries (`/proc/meminfo`), GGUF compatibility probing, model loading with progress callbacks, token-by-token UTF-8 byte-array streaming, lock-free stop requests, and safe model unloading.
   - `Gpt4AllLocalEngine`: Thread-confined background inference executor (`Executors.newSingleThreadExecutor`) so model loading and generation never block the Android UI thread.

3. **GGUF Model Manager (`com.example.model`)**
   - `GgufModelManager`: Imports `.gguf` files via Android's Storage Access Framework (`ActivityResultContracts.OpenDocument`) using 64 KB buffered streaming into private app storage (`filesDir/models`) without loading multi-GB files into heap RAM.
   - `GgufHeaderReader`: Inspects GGUF v1–v3 headers (`general.architecture`, `general.name`, `general.file_type`, `tokenizer.chat_template`, context length) before/after import.

4. **Offline Chat UI (`com.example.ui.screens`, `com.example.viewmodel`, `com.example.chat`)**
   - `ChatPromptFormatter`: Formats multi-turn history using the GGUF's embedded chat template (ChatML, Llama 3, Gemma, Phi-3, Llama 2 `[INST]`, or Alpaca fallback).
   - `ChatViewModel` & `ChatScreen`: Displays honest engine states (`Native Engine Ready`, `No Model Loaded`, `Model Loading`, `Model Loaded`, `Generating`, `Generation Stopped`, `Model Error`), streaming responses, stop generation button, Model Manager, and inference parameters.

## GGUF Import & Offline Usage

1. Transfer a compatible quantized `.gguf` model to your phone's storage (for example via USB or local Downloads).
2. Open **GPT4All** on an `arm64-v8a` Android device.
3. Tap **Import .gguf** (or **Load GGUF** in the top bar) and select the `.gguf` file via the Android system file picker.
4. Once copied into private app storage, tap **Load** in the **Local GGUF Models** dialog.
5. Enable Airplane Mode / disable Wi-Fi and mobile data, then type a prompt and send. Tokens stream directly from the device CPU.

## Model Compatibility & Device RAM Considerations

- **Supported GGUF Versions**: GGUF v1–v3 (completion architectures supported by upstream `llamamodel.cpp`, including `llama`, `qwen2`, `gemma`, `gemma2`, `phi3`, `mistral`, `starcoder2`, `granite`, etc.; embedding-only models like `nomic-bert`/`bert` are rejected for chat).
- **Recommended Phone Models**:
  - **4–6 GB RAM phones**: 1B–2B models in `Q4_K_M` or `Q4_0` (e.g., Llama 3.2 1B, Qwen 2.5 1.5B, Gemma 2 2B) with context length `512`–`2048`.
  - **8–12 GB+ RAM phones**: Up to 3B–7B `Q4_K_M` models depending on free memory.
- Models are memory-mapped (`mmap`), and the native bridge refuses models whose estimated weight + KV-cache memory exceeds 90% of system RAM, displaying a clear error instead of crashing silently.

## Building the APK

### Requirements
- JDK 17+
- Android SDK Platform 35 (`platforms;android-35`), Build-Tools `35.0.0`
- Android NDK `27.2.12479018`
- CMake `3.22.1`

### Build Commands
```bash
chmod +x gradlew
./gradlew --no-daemon clean assembleDebug
./gradlew --no-daemon testDebugUnitTest
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk` (uses AGP's automatic standard debug signing—no custom `debug.keystore` required).

## Manual On-Device Offline Verification Checklist

Because physical Android hardware / ARM64 device execution is not available in headless CI containers, verify on a real `arm64-v8a` Android device:
1. Install `app-debug.apk` (`adb install app/build/outputs/apk/debug/app-debug.apk`).
2. Launch the app and verify status shows `Native Engine Ready` / `No Model Loaded`.
3. Import a small quantized `.gguf` file (e.g., `Llama-3.2-1B-Instruct-Q4_K_M.gguf`) and tap **Load**.
4. Turn on Airplane Mode (Wi-Fi and mobile data off).
5. Send a prompt, confirm real tokens stream to the chat bubble, tap **Stop** mid-generation to verify cancellation, and tap **Unload** to verify memory release.

## Troubleshooting

- **Native engine unavailable / ABI error**: Ensure you are running on an `arm64-v8a` device (not an `x86_64` emulator without ARM64 support).
- **Out of memory when loading**: Lower **Context Length** (`1024` or `512`) in **Settings**, close background apps, or use a smaller quantization (`Q4_0` / `Q4_K_S`) or smaller parameter count.
- **Invalid GGUF header**: Re-check that the selected file is an uncorrupted `.gguf` file (not `.bin` GGML or HTML download stub).

## Third-Party Licenses

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), [app/src/main/cpp/LICENSE.txt](app/src/main/cpp/LICENSE.txt), and [app/src/main/cpp/third_party/llama.cpp-mainline/LICENSE](app/src/main/cpp/third_party/llama.cpp-mainline/LICENSE).
