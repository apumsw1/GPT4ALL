#include "gpt4all_bridge.h"
#include "gpt4all-backend/llmodel.h"
#include "gpt4all-backend/sysinfo.h"

#include <android/log.h>
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <stdexcept>
#include <thread>

#define LOG_TAG "GPT4AllNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace fs = std::filesystem;

namespace gpt4all_android {

namespace {

bool verifyGgufHeader(const std::string &modelPath, std::string &errorOut) {
    if (modelPath.empty()) {
        errorOut = "Model path is empty.";
        return false;
    }

    std::error_code ec;
    if (!fs::exists(modelPath, ec) || !fs::is_regular_file(modelPath, ec)) {
        errorOut = "Model file does not exist or is not a regular file: " + modelPath;
        return false;
    }

    auto fileSize = fs::file_size(modelPath, ec);
    if (ec || fileSize < 24) {
        errorOut = "Model file is too small or unreadable to be a valid GGUF file.";
        return false;
    }

    std::ifstream in(modelPath, std::ios::binary);
    if (!in.is_open()) {
        errorOut = "Unable to open model file: " + std::string(std::strerror(errno));
        return false;
    }

    char magic[4] = {0, 0, 0, 0};
    in.read(magic, 4);
    if (!in || std::memcmp(magic, "GGUF", 4) != 0) {
        errorOut = "Invalid GGUF header (expected 'GGUF' magic bytes).";
        return false;
    }

    uint32_t version = 0;
    in.read(reinterpret_cast<char *>(&version), sizeof(version));
    if (!in || version < 1 || version > 3) {
        errorOut = "Unsupported GGUF format version: " + std::to_string(version);
        return false;
    }

    return true;
}

uint64_t readMemAvailableBytesFromProc() {
    std::ifstream file("/proc/meminfo");
    if (!file.is_open()) {
        return 0;
    }
    std::string line;
    while (std::getline(file, line)) {
        if (line.rfind("MemAvailable:", 0) == 0) {
            std::istringstream iss(line.substr(line.find(':') + 1));
            uint64_t kb = 0;
            if (iss >> kb) {
                return kb * 1024ULL;
            }
        }
    }
    return 0;
}

} // namespace

EngineSession::EngineSession() = default;

EngineSession::~EngineSession() {
    unloadModel();
}

void EngineSession::setImplementationsSearchPath(const std::string &nativeLibDir) {
    if (!nativeLibDir.empty()) {
        LLModel::Implementation::setImplementationsSearchPath(nativeLibDir);
        LOGI("Set GPT4All implementations search path: %s", nativeLibDir.c_str());
    }
}

bool EngineSession::checkBackendAvailable(std::string &errorOut) {
    try {
        const auto &searchPath = LLModel::Implementation::implementationsSearchPath();
        if (searchPath.empty() || searchPath == ".") {
            errorOut = "Native library search path has not been initialized.";
            return false;
        }
        std::error_code ec;
        const fs::path implPath = fs::path(searchPath) / "libllamamodel-mainline-cpu.so";
        if (!fs::exists(implPath, ec)) {
            errorOut = "Backend library libllamamodel-mainline-cpu.so not found in " + searchPath;
            return false;
        }
        // Trigger backend probe via maxContextLength with a nonexistent path or check file presence;
        // constructGlobalLlama is invoked internally without requiring an actual model file.
        return true;
    } catch (const std::exception &e) {
        errorOut = e.what();
        return false;
    }
}

std::string EngineSession::engineVersion() {
    return "GPT4All llmodel + llama.cpp-mainline (11f734c3)";
}

uint64_t EngineSession::getTotalRamBytes() {
    long long bytes = getSystemTotalRAMInBytes();
    return bytes > 0 ? static_cast<uint64_t>(bytes) : 0ULL;
}

uint64_t EngineSession::getAvailableRamBytes() {
    uint64_t avail = readMemAvailableBytesFromProc();
    if (avail > 0) {
        return avail;
    }
    return getTotalRamBytes();
}

ModelInspectionResult EngineSession::inspectModel(
    const std::string &modelPath,
    int32_t requestedContextLength
) {
    ModelInspectionResult result;
    result.systemTotalRamBytes = getTotalRamBytes();
    result.systemAvailableRamBytes = getAvailableRamBytes();

    std::string headerErr;
    if (!verifyGgufHeader(modelPath, headerErr)) {
        result.errorMessage = headerErr;
        return result;
    }

    try {
        const int32_t clampedCtx = std::clamp(requestedContextLength, 128, 32768);
        std::unique_ptr<LLModel> probe(LLModel::Implementation::construct(modelPath, "cpu", clampedCtx));
        if (!probe) {
            result.errorMessage = "Could not construct GPT4All CPU backend for this model.";
            return result;
        }

        result.isEmbeddingModel = LLModel::Implementation::isEmbeddingModel(modelPath);
        result.maxContextLength = LLModel::Implementation::maxContextLength(modelPath);
        result.layerCount = LLModel::Implementation::layerCount(modelPath);
        result.requiredMemBytes = probe->requiredMem(modelPath, clampedCtx, 0);

        auto tmpl = LLModel::Implementation::chatTemplate(modelPath.c_str());
        if (tmpl.has_value()) {
            result.chatTemplate = tmpl.value();
        }

        if (result.isEmbeddingModel) {
            result.isValid = false;
            result.errorMessage = "Selected GGUF is an embedding-only model and does not support chat completion.";
            return result;
        }

        result.isValid = true;
    } catch (const LLModel::BadArchError &e) {
        result.errorMessage = std::string("Unsupported GGUF architecture: ") + e.what();
    } catch (const LLModel::UnsupportedModelError &e) {
        result.errorMessage = std::string("Unsupported GGUF file format: ") + e.what();
    } catch (const LLModel::MissingImplementationError &e) {
        result.errorMessage = std::string("GPT4All CPU backend unavailable: ") + e.what();
    } catch (const std::exception &e) {
        result.errorMessage = e.what();
    }

    return result;
}

bool EngineSession::loadModel(
    const std::string &modelPath,
    int32_t contextLength,
    int32_t threadCount,
    const std::function<bool(float)> &progressCallback,
    std::string &errorOut
) {
    if (m_isGenerating.load()) {
        errorOut = "Cannot load a model while generation is still in progress.";
        return false;
    }

    std::lock_guard<std::mutex> lock(m_mutex);

    std::string headerErr;
    if (!verifyGgufHeader(modelPath, headerErr)) {
        errorOut = headerErr;
        return false;
    }

    // Unload existing model first to release native memory before mapping a new one.
    if (m_model) {
        LOGI("Unloading previously loaded model: %s", m_loadedModelPath.c_str());
        m_model.reset();
        m_loadedModelPath.clear();
    }

    const int32_t safeCtx = std::clamp(contextLength, 256, 8192);
    const int32_t hwThreads = static_cast<int32_t>(std::thread::hardware_concurrency());
    const int32_t safeThreads = threadCount > 0
        ? std::clamp(threadCount, 1, std::max(1, hwThreads))
        : std::clamp(hwThreads > 0 ? std::min(4, hwThreads) : 4, 1, 8);

    try {
        std::unique_ptr<LLModel> candidate(LLModel::Implementation::construct(modelPath, "cpu", safeCtx));
        if (!candidate) {
            errorOut = "Failed to initialize GPT4All CPU backend.";
            return false;
        }

        if (candidate->isEmbeddingModel(modelPath)) {
            errorOut = "Embedding-only GGUF models are not supported for chat generation.";
            return false;
        }

        const uint64_t totalRam = getTotalRamBytes();
        const uint64_t availRam = getAvailableRamBytes();
        const size_t reqMem = candidate->requiredMem(modelPath, safeCtx, 0);
        if (totalRam > 0 && reqMem > static_cast<size_t>(totalRam * 0.90)) {
            std::ostringstream oss;
            oss << "Model requires approximately " << (reqMem / (1024 * 1024))
                << " MB RAM at context " << safeCtx
                << ", which exceeds safe device RAM (" << (totalRam / (1024 * 1024))
                << " MB total, " << (availRam / (1024 * 1024)) << " MB available).";
            errorOut = oss.str();
            return false;
        }

        if (progressCallback) {
            candidate->setProgressCallback([&progressCallback](float progress) -> bool {
                return progressCallback(progress);
            });
        }

        LOGI("Loading GGUF model: %s (n_ctx=%d, threads=%d)", modelPath.c_str(), safeCtx, safeThreads);
        const bool ok = candidate->loadModel(modelPath, safeCtx, 0);
        candidate->setProgressCallback(nullptr);

        if (!ok || !candidate->isModelLoaded()) {
            errorOut = "llama.cpp failed to load GGUF model or allocate KV cache (insufficient RAM or corrupt tensor data).";
            return false;
        }

        candidate->setThreadCount(safeThreads);
        m_model = std::move(candidate);
        m_loadedModelPath = modelPath;
        LOGI("Model loaded successfully. Effective n_ctx=%d", m_model->contextLength());
        return true;
    } catch (const std::bad_alloc &) {
        m_model.reset();
        m_loadedModelPath.clear();
        errorOut = "Native out-of-memory error while loading model. Try a smaller quantization or lower context length.";
        return false;
    } catch (const LLModel::BadArchError &e) {
        errorOut = std::string("Unsupported GGUF architecture: ") + e.what();
        return false;
    } catch (const LLModel::UnsupportedModelError &e) {
        errorOut = std::string("Unsupported GGUF model format: ") + e.what();
        return false;
    } catch (const std::exception &e) {
        m_model.reset();
        m_loadedModelPath.clear();
        errorOut = e.what();
        return false;
    }
}

bool EngineSession::generate(
    const std::string &prompt,
    const GenerationParams &params,
    const std::function<bool(const std::string &)> &onTokenChunk,
    std::string &errorOut
) {
    bool expected = false;
    if (!m_isGenerating.compare_exchange_strong(expected, true)) {
        errorOut = "Another inference session is already active.";
        return false;
    }

    struct GeneratingGuard {
        std::atomic<bool> &flag;
        ~GeneratingGuard() { flag.store(false); }
    } guard{m_isGenerating};

    std::lock_guard<std::mutex> lock(m_mutex);

    if (!m_model || !m_model->isModelLoaded()) {
        errorOut = "No GGUF model is currently loaded.";
        return false;
    }

    if (prompt.empty()) {
        errorOut = "Prompt cannot be empty.";
        return false;
    }

    m_stopRequested.store(false);

    LLModel::PromptContext ctx;
    ctx.n_predict = std::clamp(params.maxTokens, 1, 4096);
    ctx.top_k = std::max(1, params.topK);
    ctx.top_p = std::clamp(params.topP, 0.05f, 1.0f);
    ctx.min_p = std::clamp(params.minP, 0.0f, 1.0f);
    ctx.temp = std::clamp(params.temperature, 0.0f, 2.0f);
    ctx.n_batch = std::clamp(params.nBatch, 1, 64);
    ctx.repeat_penalty = std::clamp(params.repeatPenalty, 1.0f, 2.0f);
    ctx.repeat_last_n = std::clamp(params.repeatLastN, 0, 512);
    ctx.contextErase = std::clamp(params.contextErase, 0.1f, 0.9f);

    try {
        m_model->prompt(
            prompt,
            [this](std::span<const LLModel::Token>, bool) -> bool {
                return !m_stopRequested.load();
            },
            [this, &onTokenChunk](LLModel::Token tokenId, std::string_view piece) -> bool {
                if (m_stopRequested.load()) {
                    return false;
                }
                if (tokenId == -1) {
                    return false;
                }
                if (!piece.empty() && onTokenChunk) {
                    return onTokenChunk(std::string(piece));
                }
                return !m_stopRequested.load();
            },
            ctx
        );
        return true;
    } catch (const std::bad_alloc &) {
        errorOut = "Out of native memory during generation.";
        return false;
    } catch (const std::exception &e) {
        errorOut = e.what();
        return false;
    }
}

void EngineSession::requestStop() {
    m_stopRequested.store(true);
}

void EngineSession::unloadModel() {
    m_stopRequested.store(true);
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_model) {
        LOGI("Unloading GGUF model: %s", m_loadedModelPath.c_str());
        m_model.reset();
        m_loadedModelPath.clear();
    }
}

bool EngineSession::isModelLoaded() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_model && m_model->isModelLoaded();
}

bool EngineSession::isGenerating() const {
    return m_isGenerating.load();
}

int32_t EngineSession::contextLength() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (!m_model || !m_model->isModelLoaded()) {
        return 0;
    }
    return m_model->contextLength();
}

std::string EngineSession::loadedModelPath() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_loadedModelPath;
}

} // namespace gpt4all_android
