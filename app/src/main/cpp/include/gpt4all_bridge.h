#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>

class LLModel;

namespace gpt4all_android {

struct ModelInspectionResult {
    bool isValid = false;
    bool isEmbeddingModel = false;
    int32_t maxContextLength = -1;
    int32_t layerCount = -1;
    uint64_t requiredMemBytes = 0;
    uint64_t systemTotalRamBytes = 0;
    uint64_t systemAvailableRamBytes = 0;
    std::string chatTemplate;
    std::string errorMessage;
};

struct GenerationParams {
    int32_t maxTokens = 512;
    int32_t topK = 40;
    float topP = 0.9f;
    float minP = 0.05f;
    float temperature = 0.7f;
    int32_t nBatch = 16;
    float repeatPenalty = 1.1f;
    int32_t repeatLastN = 64;
    float contextErase = 0.5f;
};

class EngineSession {
public:
    EngineSession();
    ~EngineSession();

    EngineSession(const EngineSession &) = delete;
    EngineSession &operator=(const EngineSession &) = delete;

    static void setImplementationsSearchPath(const std::string &nativeLibDir);
    static bool checkBackendAvailable(std::string &errorOut);
    static std::string engineVersion();
    static uint64_t getAvailableRamBytes();
    static uint64_t getTotalRamBytes();

    static ModelInspectionResult inspectModel(const std::string &modelPath, int32_t requestedContextLength);

    bool loadModel(
        const std::string &modelPath,
        int32_t contextLength,
        int32_t threadCount,
        const std::function<bool(float)> &progressCallback,
        std::string &errorOut
    );

    bool generate(
        const std::string &prompt,
        const GenerationParams &params,
        const std::function<bool(const std::string &)> &onTokenChunk,
        std::string &errorOut
    );

    void requestStop();
    void unloadModel();

    bool isModelLoaded() const;
    bool isGenerating() const;
    int32_t contextLength() const;
    std::string loadedModelPath() const;

private:
    mutable std::mutex m_mutex;
    std::unique_ptr<LLModel> m_model;
    std::string m_loadedModelPath;
    std::atomic<bool> m_isGenerating{false};
    std::atomic<bool> m_stopRequested{false};
};

} // namespace gpt4all_android
