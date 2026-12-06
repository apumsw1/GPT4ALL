#include "gpt4all_bridge.h"

#include <jni.h>
#include <cstdint>
#include <string>

using gpt4all_android::EngineSession;
using gpt4all_android::GenerationParams;
using gpt4all_android::ModelInspectionResult;

namespace {

std::string jstringToStdString(JNIEnv *env, jstring str) {
    if (!str) return {};
    const char *chars = env->GetStringUTFChars(str, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(str, chars);
    return out;
}

jstring stdStringToJstring(JNIEnv *env, const std::string &str) {
    return env->NewStringUTF(str.c_str());
}

EngineSession *fromHandle(jlong handle) {
    if (handle == 0) return nullptr;
    return reinterpret_cast<EngineSession *>(handle);
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeGetEngineVersion(JNIEnv *env, jobject) {
    return stdStringToJstring(env, EngineSession::engineVersion());
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeSetBackendSearchPath(
    JNIEnv *env,
    jobject,
    jstring nativeLibDir
) {
    EngineSession::setImplementationsSearchPath(jstringToStdString(env, nativeLibDir));
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeCheckAvailabilityError(JNIEnv *env, jobject) {
    std::string err;
    if (EngineSession::checkBackendAvailable(err)) {
        return nullptr;
    }
    return stdStringToJstring(env, err);
}

JNIEXPORT jlong JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeCreateSession(JNIEnv *, jobject) {
    auto *session = new EngineSession();
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeDestroySession(JNIEnv *, jobject, jlong handle) {
    auto *session = fromHandle(handle);
    delete session;
}

JNIEXPORT jlongArray JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeGetDeviceRamInfo(JNIEnv *env, jobject) {
    jlong values[2] = {
        static_cast<jlong>(EngineSession::getTotalRamBytes()),
        static_cast<jlong>(EngineSession::getAvailableRamBytes())
    };
    jlongArray arr = env->NewLongArray(2);
    if (arr) {
        env->SetLongArrayRegion(arr, 0, 2, values);
    }
    return arr;
}

JNIEXPORT jobject JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeInspectModel(
    JNIEnv *env,
    jobject,
    jstring modelPath,
    jint requestedContextLength
) {
    const std::string path = jstringToStdString(env, modelPath);
    const ModelInspectionResult info = EngineSession::inspectModel(path, requestedContextLength);

    jclass cls = env->FindClass("com/example/nativebridge/NativeModelInspection");
    if (!cls) return nullptr;
    jmethodID ctor = env->GetMethodID(
        cls,
        "<init>",
        "(ZZIIJJJLjava/lang/String;Ljava/lang/String;)V"
    );
    if (!ctor) return nullptr;

    jstring jTemplate = stdStringToJstring(env, info.chatTemplate);
    jstring jError = info.errorMessage.empty() ? nullptr : stdStringToJstring(env, info.errorMessage);

    jobject obj = env->NewObject(
        cls,
        ctor,
        static_cast<jboolean>(info.isValid),
        static_cast<jboolean>(info.isEmbeddingModel),
        static_cast<jint>(info.maxContextLength),
        static_cast<jint>(info.layerCount),
        static_cast<jlong>(info.requiredMemBytes),
        static_cast<jlong>(info.systemTotalRamBytes),
        static_cast<jlong>(info.systemAvailableRamBytes),
        jTemplate,
        jError
    );

    if (jTemplate) env->DeleteLocalRef(jTemplate);
    if (jError) env->DeleteLocalRef(jError);
    env->DeleteLocalRef(cls);
    return obj;
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeLoadModel(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring modelPath,
    jint contextLength,
    jint threadCount,
    jobject progressListener
) {
    auto *session = fromHandle(handle);
    if (!session) {
        return stdStringToJstring(env, "Native engine session is not initialized.");
    }

    jmethodID onProgressMethod = nullptr;
    if (progressListener) {
        jclass listenerCls = env->GetObjectClass(progressListener);
        if (listenerCls) {
            onProgressMethod = env->GetMethodID(listenerCls, "onProgress", "(F)Z");
            env->DeleteLocalRef(listenerCls);
        }
    }

    std::string errorOut;
    const bool loaded = session->loadModel(
        jstringToStdString(env, modelPath),
        static_cast<int32_t>(contextLength),
        static_cast<int32_t>(threadCount),
        [env, progressListener, onProgressMethod](float progress) -> bool {
            if (!progressListener || !onProgressMethod) return true;
            jboolean keepGoing = env->CallBooleanMethod(progressListener, onProgressMethod, static_cast<jfloat>(progress));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
            return keepGoing == JNI_TRUE;
        },
        errorOut
    );

    if (loaded) {
        return nullptr;
    }
    return stdStringToJstring(env, errorOut.empty() ? "Failed to load GGUF model." : errorOut);
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeGenerate(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring prompt,
    jint maxTokens,
    jfloat temperature,
    jfloat topP,
    jint topK,
    jfloat minP,
    jfloat repeatPenalty,
    jint repeatLastN,
    jobject tokenListener
) {
    auto *session = fromHandle(handle);
    if (!session) {
        return stdStringToJstring(env, "Native engine session is not initialized.");
    }

    jmethodID onTokenBytesMethod = nullptr;
    if (tokenListener) {
        jclass listenerCls = env->GetObjectClass(tokenListener);
        if (listenerCls) {
            onTokenBytesMethod = env->GetMethodID(listenerCls, "onTokenBytes", "([B)Z");
            env->DeleteLocalRef(listenerCls);
        }
    }

    GenerationParams params;
    params.maxTokens = maxTokens;
    params.temperature = temperature;
    params.topP = topP;
    params.topK = topK;
    params.minP = minP;
    params.repeatPenalty = repeatPenalty;
    params.repeatLastN = repeatLastN;

    std::string errorOut;
    const bool ok = session->generate(
        jstringToStdString(env, prompt),
        params,
        [env, tokenListener, onTokenBytesMethod](const std::string &chunk) -> bool {
            if (!tokenListener || !onTokenBytesMethod) return true;
            const jsize len = static_cast<jsize>(chunk.size());
            jbyteArray bytes = env->NewByteArray(len);
            if (!bytes) return false;
            env->SetByteArrayRegion(bytes, 0, len, reinterpret_cast<const jbyte *>(chunk.data()));
            jboolean keepGoing = env->CallBooleanMethod(tokenListener, onTokenBytesMethod, bytes);
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
            return keepGoing == JNI_TRUE;
        },
        errorOut
    );

    if (ok) {
        return nullptr;
    }
    return stdStringToJstring(env, errorOut.empty() ? "Native generation failed." : errorOut);
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeStopGeneration(JNIEnv *, jobject, jlong handle) {
    auto *session = fromHandle(handle);
    if (session) {
        session->requestStop();
    }
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeUnloadModel(JNIEnv *, jobject, jlong handle) {
    auto *session = fromHandle(handle);
    if (session) {
        session->unloadModel();
    }
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeIsModelLoaded(JNIEnv *, jobject, jlong handle) {
    auto *session = fromHandle(handle);
    return (session && session->isModelLoaded()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_Gpt4AllNative_nativeGetLoadedContextLength(JNIEnv *, jobject, jlong handle) {
    auto *session = fromHandle(handle);
    return session ? static_cast<jint>(session->contextLength()) : 0;
}

} // extern "C"
