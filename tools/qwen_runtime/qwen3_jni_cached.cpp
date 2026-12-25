// Longmao TTS patched checkpoint JNI (derived from qwen3-android native/qwen3_jni.cpp
// at 2edb35f87b709a070b2d5379f77e5c52a1daa585 and VoiceBox's synthesis.patch,
// with the default-path delegation removed so every Qwen3 call goes through this implementation):
// SPDX-License-Identifier: AGPL-3.0-only
// Upstream: https://github.com/Renakoni/VoiceBag/blob/69a77976d2f114423f1deb8ba992587da92e852e/Android/model/qwen3/synthesis.patch
//   1) caches qt_extract_voice_ref output per reference-audio PCM hash (up to 8 voices)
//      so ICL chunks reuse ref_spk_emb/ref_codes and skip speaker encoder + codec encode;
//   2) clamps max_new_tokens against the patched 2048-entry Talker KV cache using a
//      conservative UTF-8 byte upper bound for prompt tokens.
// Rebuild together with the KV 4096->2048 binary patch via prepare_runtime_v8.ps1.
#include "audio-io.h"
#include "qwen.h"

#include <android/log.h>
#include <jni.h>

#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
// Keep in lockstep with the Talker KV cache size in pipeline-tts.cpp
// (patched from 4096 to 2048 in all shipped libqwen3_jni.so variants).
constexpr int kTalkerKvContext = 2048;
// Specials + chat-template tokens not represented by text UTF-8 bytes.
constexpr int kPromptFixedTokens = 128;
constexpr int kKvSafetyMargin = 8;
// At most a handful of voices are used in one app session; 8 covers A/B use.
constexpr size_t kMaxCachedVoices = 8;
// 12.5 Hz codec: 24000 / 1920 = 12.5 frames per second.
constexpr int kCodecHopSamples = 1920;

void fail(JNIEnv * env, const char * message) {
    if (!env->ExceptionCheck()) {
        jclass type = env->FindClass("java/lang/IllegalStateException");
        if (type) {
            env->ThrowNew(type, message);
        }
    }
}

std::string utf8(JNIEnv * env, jbyteArray value) {
    if (!value) {
        return {};
    }
    std::string result(static_cast<size_t>(env->GetArrayLength(value)), '\0');
    env->GetByteArrayRegion(value, 0, static_cast<jsize>(result.size()),
                            reinterpret_cast<jbyte *>(result.data()));
    return result;
}

void log_message(qt_log_level level, const char * message, void *) {
    const int priorities[] = {ANDROID_LOG_DEBUG, ANDROID_LOG_INFO, ANDROID_LOG_WARN, ANDROID_LOG_ERROR};
    __android_log_write(priorities[level], "QwenNative", message);
}

struct WorkerAttachment {
    JavaVM * vm = nullptr;
    JNIEnv * env = nullptr;

    ~WorkerAttachment() {
        if (vm) {
            vm->DetachCurrentThread();
        }
    }
};

JNIEnv * worker_env(JavaVM * vm) {
    JNIEnv * env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) {
        return env;
    }
    thread_local WorkerAttachment attachment;
    if (vm->AttachCurrentThread(&attachment.env, nullptr) != JNI_OK) {
        return nullptr;
    }
    attachment.vm = vm;
    return attachment.env;
}

struct Stream {
    JavaVM * vm;
    jobject sink;
    jmethodID receive;
    jmethodID cancelled;
    std::atomic<bool> callback_failed{false};
};

bool callback_failed(JNIEnv * env, Stream & stream) {
    if (!env || env->ExceptionCheck()) {
        if (env) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
        stream.callback_failed = true;
    }
    return stream.callback_failed;
}

bool emit_audio(const float * samples, int count, void * data) {
    auto & stream = *static_cast<Stream *>(data);
    JNIEnv * env = worker_env(stream.vm);
    if (callback_failed(env, stream)) {
        return false;
    }
    jfloatArray pcm = env->NewFloatArray(count);
    if (!pcm || callback_failed(env, stream)) {
        callback_failed(env, stream);
        stream.callback_failed = true;
        return false;
    }
    env->SetFloatArrayRegion(pcm, 0, count, samples);
    const bool accepted = !callback_failed(env, stream) &&
        env->CallBooleanMethod(stream.sink, stream.receive, pcm);
    env->DeleteLocalRef(pcm);
    return !callback_failed(env, stream) && accepted;
}

bool should_cancel(void * data) {
    auto & stream = *static_cast<Stream *>(data);
    JNIEnv * env = worker_env(stream.vm);
    if (callback_failed(env, stream)) {
        return true;
    }
    const bool cancelled = env->CallBooleanMethod(stream.sink, stream.cancelled);
    return callback_failed(env, stream) || cancelled;
}

uint64_t fnv1a64(const void * data, size_t size) {
    const auto * bytes = static_cast<const uint8_t *>(data);
    uint64_t hash = 1469598103934665603ULL;
    for (size_t i = 0; i < size; ++i) {
        hash ^= bytes[i];
        hash *= 1099511628211ULL;
    }
    return hash;
}

struct CachedVoiceRef {
    jlong owner = 0;
    uint64_t hash = 0;
    int n_samples = 0;
    qt_voice_ref ref{};

    ~CachedVoiceRef() {
        qt_voice_ref_free(&ref);
    }
};

std::mutex g_voice_mutex;
std::vector<std::shared_ptr<CachedVoiceRef>> g_voice_cache;

void clear_voice_cache(jlong handle) {
    std::lock_guard<std::mutex> lock(g_voice_mutex);
    if (handle == 0) {
        g_voice_cache.clear();
        return;
    }
    auto it = g_voice_cache.begin();
    while (it != g_voice_cache.end()) {
        if ((*it)->owner == handle) {
            it = g_voice_cache.erase(it);
        } else {
            ++it;
        }
    }
}

std::shared_ptr<CachedVoiceRef> find_voice_ref(jlong handle, uint64_t hash, int n_samples) {
    std::lock_guard<std::mutex> lock(g_voice_mutex);
    for (auto it = g_voice_cache.begin(); it != g_voice_cache.end(); ++it) {
        // Copy the shared_ptr before erasing: `entry` must not alias the vector
        // element, otherwise erase() drops the last reference, destroys the
        // cached voice (qt_voice_ref_free resets ref_T to 0) and the following
        // insert/return uses a dangling shared_ptr.
        auto entry = *it;
        if (entry->owner == handle && entry->hash == hash && entry->n_samples == n_samples) {
            g_voice_cache.erase(it);
            g_voice_cache.insert(g_voice_cache.begin(), entry);
            return entry;
        }
    }
    return nullptr;
}

std::shared_ptr<CachedVoiceRef> store_voice_ref(const std::shared_ptr<CachedVoiceRef> & candidate) {
    std::lock_guard<std::mutex> lock(g_voice_mutex);
    for (const auto & entry : g_voice_cache) {
        if (entry->owner == candidate->owner && entry->hash == candidate->hash &&
                entry->n_samples == candidate->n_samples) {
            return entry;
        }
    }
    g_voice_cache.insert(g_voice_cache.begin(), candidate);
    if (g_voice_cache.size() > kMaxCachedVoices) {
        g_voice_cache.resize(kMaxCachedVoices);
    }
    return candidate;
}

// BPE token count is at most UTF-8 byte count; this conservative upper bound
// guarantees prompt_T + max_new_tokens <= 2048 so the patched Talker KV cache
// can never overflow during prefill or decode.
int clamp_max_new_tokens(const qt_tts_params & params,
                         size_t text_bytes,
                         size_t transcript_bytes,
                         int ref_frames,
                         const char * mode) {
    const long long prompt_upper = static_cast<long long>(text_bytes) +
        static_cast<long long>(transcript_bytes) + static_cast<long long>(ref_frames) +
        kPromptFixedTokens;
    const long long available = static_cast<long long>(kTalkerKvContext) -
        prompt_upper - kKvSafetyMargin;
    if (available < 1) {
        throw std::runtime_error("Qwen3 提示过长：参考原文或待朗读文本超过 KV 上下文上限，请缩短后重试");
    }
    int effective = params.max_new_tokens;
    if (static_cast<long long>(effective) > available) {
        effective = static_cast<int>(available);
        __android_log_print(ANDROID_LOG_INFO, "QwenNative",
            "[Qwen3] KV=%d prompt_upper=%lld mode=%s ref_T=%d clamp max_new_tokens %d -> %d",
            kTalkerKvContext, prompt_upper, mode, ref_frames, params.max_new_tokens, effective);
    }
    return effective;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_com_qwen3_android_Engine_open(
        JNIEnv * env, jclass, jbyteArray talker_arg, jbyteArray codec_arg, jbyteArray device_arg,
        jbyteArray codec_device_arg) {
    try {
        const auto talker = utf8(env, talker_arg);
        const auto codec = utf8(env, codec_arg);
        const auto device = utf8(env, device_arg);
        const auto codec_device = utf8(env, codec_device_arg);
        if (env->ExceptionCheck()) {
            return 0;
        }
        qt_log_set(log_message, nullptr);
        qt_init_params params;
        qt_init_default_params(&params);
        params.talker_path = talker.c_str();
        params.codec_path = codec.c_str();
        params.device = device.c_str();
        qt_context * ctx = qt_init_with_codec_device(&params, codec_device.empty() ? nullptr : codec_device.c_str());
        if (!ctx) {
            fail(env, qt_last_error());
        } else {
            clear_voice_cache(0);
        }
        return reinterpret_cast<jlong>(ctx);
    } catch (const std::exception & error) {
        fail(env, error.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_qwen3_android_Engine_close(JNIEnv *, jclass, jlong handle) {
    qt_free(reinterpret_cast<qt_context *>(handle));
    clear_voice_cache(handle);
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_qwen3_android_Engine_synthesizeConfigured(
        JNIEnv * env, jclass, jlong handle, jbyteArray text_arg, jbyteArray language_arg,
        jbyteArray reference_arg, jbyteArray transcript_arg, jbyteArray speaker_arg,
        jboolean do_sample, jfloat temperature, jint top_k, jfloat top_p, jfloat repetition_penalty,
        jboolean subtalker_dosample, jfloat subtalker_temperature, jint subtalker_top_k, jfloat subtalker_top_p,
        jint max_new_tokens, jlong seed, jobject sink) {
    try {
        const auto text = utf8(env, text_arg);
        const auto language = utf8(env, language_arg);
        const auto reference = utf8(env, reference_arg);
        const auto transcript = utf8(env, transcript_arg);
        const auto speaker = utf8(env, speaker_arg);
        if (env->ExceptionCheck()) {
            return false;
        }

        qt_tts_params params;
        qt_tts_default_params(&params);
        params.text = text.c_str();
        params.lang = language.c_str();
        params.speaker = speaker.empty() ? nullptr : speaker.c_str();
        params.seed = seed;
        // At top_p == 0 the official nucleus filter retains only its best token.
        // The native samplers use zero temperature for that same greedy path.
        params.temperature = do_sample && top_p > 0 ? temperature : 0.0f;
        params.top_k = top_k;
        params.top_p = top_p;
        params.repetition_penalty = repetition_penalty;
        params.subtalker_temperature = subtalker_dosample && subtalker_top_p > 0 ? subtalker_temperature : 0.0f;
        params.subtalker_top_k = subtalker_top_k;
        params.subtalker_top_p = subtalker_top_p;
        params.max_new_tokens = max_new_tokens;

        std::unique_ptr<float, decltype(&std::free)> ref(nullptr, &std::free);
        std::shared_ptr<CachedVoiceRef> voice_keepalive;
        int ref_frames = 0;
        const char * ref_mode = "none";
        if (!reference.empty()) {
            int ref_n_samples = 0;
            ref.reset(audio_read_mono(reference.c_str(), 24000, &ref_n_samples));
            if (!ref || ref_n_samples <= 0) {
                throw std::runtime_error("Unable to read the reference WAV");
            }
            if (!transcript.empty()) {
                const size_t ref_bytes = static_cast<size_t>(ref_n_samples) * sizeof(float);
                const uint64_t hash = fnv1a64(ref.get(), ref_bytes);
                voice_keepalive = find_voice_ref(handle, hash, ref_n_samples);
                if (voice_keepalive) {
                    __android_log_print(ANDROID_LOG_INFO, "QwenNative",
                        "[Qwen3] voice ref cache hit: ref_T=%d samples=%d",
                        voice_keepalive->ref.ref_T, ref_n_samples);
                } else {
                    auto fresh = std::make_shared<CachedVoiceRef>();
                    fresh->owner = handle;
                    fresh->hash = hash;
                    fresh->n_samples = ref_n_samples;
                    // 对齐上游 _load_ref_audio_with_silence：提取 ICL 参考码前在参考音频尾部补 0.5 s 静音，
                    // 否则参考音频最后一个音素会渗入生成音频开头（实测开头出现不属于文本的短促发音）。
                    constexpr int kRefTrailingSilenceSamples = 12000;  // 0.5 s @ 24 kHz
                    std::vector<float> ref_with_silence(
                        static_cast<size_t>(ref_n_samples) + kRefTrailingSilenceSamples, 0.0f);
                    std::memcpy(ref_with_silence.data(), ref.get(),
                                static_cast<size_t>(ref_n_samples) * sizeof(float));
                    const auto status = qt_extract_voice_ref(
                        reinterpret_cast<qt_context *>(handle), ref_with_silence.data(),
                        static_cast<int>(ref_with_silence.size()), &fresh->ref);
                    if (status != QT_STATUS_OK) {
                        throw std::runtime_error(qt_last_error());
                    }
                    voice_keepalive = store_voice_ref(fresh);
                    __android_log_print(ANDROID_LOG_INFO, "QwenNative",
                        "[Qwen3] voice ref cached: ref_T=%d samples=%d", voice_keepalive->ref.ref_T, ref_n_samples);
                }
                params.ref_spk_emb = voice_keepalive->ref.ref_spk_emb;
                params.ref_spk_dim = voice_keepalive->ref.ref_spk_dim;
                params.ref_codes = voice_keepalive->ref.ref_codes;
                params.ref_T = voice_keepalive->ref.ref_T;
                params.ref_audio_24k = nullptr;
                params.ref_n_samples = 0;
                params.ref_text = transcript.c_str();
                ref_frames = voice_keepalive->ref.ref_T;
                ref_mode = "icl";
            } else {
                params.ref_audio_24k = ref.get();
                params.ref_n_samples = ref_n_samples;
                params.ref_text = nullptr;
                ref_mode = "xvector";
            }
        }

        params.max_new_tokens = clamp_max_new_tokens(
            params, text.size(), (!transcript.empty() && !reference.empty()) ? transcript.size() : 0,
            ref_frames, ref_mode);

        Stream stream{};
        env->GetJavaVM(&stream.vm);
        const jclass type = env->GetObjectClass(sink);
        stream.receive = env->GetMethodID(type, "receive", "([F)Z");
        stream.cancelled = env->GetMethodID(type, "isCancelled", "()Z");
        if (env->ExceptionCheck()) {
            return false;
        }
        stream.sink = env->NewGlobalRef(sink);
        if (!stream.sink) {
            return false;
        }
        params.on_chunk = emit_audio;
        params.on_chunk_user_data = &stream;
        params.cancel = should_cancel;
        params.cancel_user_data = &stream;
        qt_audio audio{};
        const auto status = qt_synthesize(reinterpret_cast<qt_context *>(handle), &params, &audio);
        qt_audio_free(&audio);
        env->DeleteGlobalRef(stream.sink);
        if (stream.callback_failed) {
            fail(env, "PCM callback failed");
        } else if (status != QT_STATUS_OK && status != QT_STATUS_CANCELLED) {
            fail(env, qt_last_error());
        }
        return status == QT_STATUS_OK;
    } catch (const std::exception & error) {
        fail(env, error.what());
        return false;
    }
}