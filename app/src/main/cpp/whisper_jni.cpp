// JNI bridge to whisper.cpp for on-phone transcription (com.openmemo.glasses.transcription.WhisperNative).
#include <jni.h>
#include <string>
#include <android/log.h>
#include "whisper.h"

#define LOG_TAG "OpenMemoWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {
// Segments Whisper rates likelier silence than speech are dropped.
constexpr float NO_SPEECH_MAX = 0.6f;
struct ProgressTarget {
    JNIEnv *env;
    jobject listener;
    jmethodID method;
};

void on_progress(whisper_context *, whisper_state *, int progress, void *user_data) {
    auto *target = static_cast<ProgressTarget *>(user_data);
    target->env->CallVoidMethod(target->listener, target->method, progress);
}

bool should_abort(void *user_data) {
    auto *target = static_cast<ProgressTarget *>(user_data);
    jclass cls = target->env->GetObjectClass(target->listener);
    jmethodID cancelled = target->env->GetMethodID(cls, "isCancelled", "()Z");
    return target->env->CallBooleanMethod(target->listener, cancelled);
}

std::string timestamp(int64_t centiseconds) {
    int64_t total = centiseconds / 100;
    char buf[16];
    snprintf(buf, sizeof(buf), "%02lld:%02lld:%02lld", (long long) (total / 3600), (long long) (total / 60 % 60), (long long) (total % 60));
    return buf;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_openmemo_glasses_transcription_WhisperNative_init(JNIEnv *env, jobject, jstring model_path) {
    const char *path = env->GetStringUTFChars(model_path, nullptr);
    whisper_context_params params = whisper_context_default_params();
    whisper_context *ctx = whisper_init_from_file_with_params(path, params);
    env->ReleaseStringUTFChars(model_path, path);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_openmemo_glasses_transcription_WhisperNative_free(JNIEnv *, jobject, jlong ctx) {
    whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

/**
 * Transcribes 16 kHz mono float samples. Returns UTF-8 bytes of "[hh:mm:ss] text" lines offset by offsetSec,
 * or null on failure. Bytes, not a Java string: a segment can end inside a multi-byte character.
 */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_openmemo_glasses_transcription_WhisperNative_transcribe(
        JNIEnv *env, jobject, jlong ctx_ptr, jfloatArray samples, jstring language, jint threads,
        jint offset_sec, jobject listener) {
    auto *ctx = reinterpret_cast<whisper_context *>(ctx_ptr);
    const char *lang = env->GetStringUTFChars(language, nullptr);
    std::string lang_copy = lang;
    env->ReleaseStringUTFChars(language, lang);

    ProgressTarget target{env, listener, env->GetMethodID(env->GetObjectClass(listener), "onProgress", "(I)V")};
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = lang_copy.empty() ? "auto" : lang_copy.c_str();
    params.n_threads = threads;
    params.no_context = true;
    params.suppress_nst = true; // no "[music]"-style tokens
    params.progress_callback = on_progress;
    params.progress_callback_user_data = &target;
    params.abort_callback = should_abort;
    params.abort_callback_user_data = &target;

    jsize count = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    int rc = whisper_full(ctx, params, data, count);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    if (rc != 0) {
        LOGI("whisper_full failed: %d", rc);
        return nullptr;
    }
    std::string out;
    const int segments = whisper_full_n_segments(ctx);
    // All-day audio is mostly quiet: Whisper then invents phrases ("תודה רבה") and repeats a line over and
    // over. Keep only segments it thinks hold speech, and drop a line identical to the one before.
    std::string previous;
    for (int i = 0; i < segments; ++i) {
        if (whisper_full_get_segment_no_speech_prob(ctx, i) > NO_SPEECH_MAX) continue;
        std::string text = whisper_full_get_segment_text(ctx, i);
        if (text == previous) continue;
        previous = text;
        int64_t start = whisper_full_get_segment_t0(ctx, i) + (int64_t) offset_sec * 100;
        out += "[" + timestamp(start) + "] " + text + "\n";
    }
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return bytes;
}
