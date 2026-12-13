#include <jni.h>
#include <chromaprint.h>
#include <cstdint>
#include <vector>

extern "C" JNIEXPORT jintArray JNICALL
Java_com_almog_spotv_radio_RadioNativeFingerprint_fingerprint(
    JNIEnv* env, jobject, jshortArray pcm, jint rate, jint channels) {
    if (!pcm || rate < 8000 || rate > 96000 || channels < 1 || channels > 2) return nullptr;
    jsize size = env->GetArrayLength(pcm);
    if (size > rate * channels * 12 || size < rate * channels * 8 || size % channels) return nullptr;
    auto* ctx = chromaprint_new(CHROMAPRINT_ALGORITHM_DEFAULT);
    if (!ctx) return nullptr;
    jshort* data = env->GetShortArrayElements(pcm, nullptr);
    bool ok = data && chromaprint_start(ctx, rate, channels) &&
        chromaprint_feed(ctx, reinterpret_cast<const int16_t*>(data), size) && chromaprint_finish(ctx);
    if (data) env->ReleaseShortArrayElements(pcm, data, JNI_ABORT);

    uint32_t* raw = nullptr;
    int length = 0;
    jintArray result = nullptr;
    if (ok && chromaprint_get_raw_fingerprint(ctx, &raw, &length) && length > 0 && length <= 120) {
        result = env->NewIntArray(length);
        if (result) {
            std::vector<jint> signedBits(raw, raw + length);
            env->SetIntArrayRegion(result, 0, length, signedBits.data());
        }
    }
    if (raw) chromaprint_dealloc(raw);
    chromaprint_free(ctx);
    return result;
}
