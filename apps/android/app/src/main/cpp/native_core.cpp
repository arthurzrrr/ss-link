#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>

#include "libretro.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <chrono>
#include <mutex>
#include <limits>
#include <string>
#include <vector>

namespace {
using SetEnvironment = void (*)(retro_environment_t);
using SetVideo = void (*)(retro_video_refresh_t);
using SetAudioBatch = void (*)(retro_audio_sample_batch_t);
using SetInputPoll = void (*)(retro_input_poll_t);
using SetInputState = void (*)(retro_input_state_t);
using Init = void (*)();
using Deinit = void (*)();
using LoadGame = bool (*)(const retro_game_info*);
using UnloadGame = void (*)();
using Run = void (*)();
using ApiVersion = unsigned (*)();
using GetMemoryData = void* (*)(unsigned);
using GetMemorySize = size_t (*)(unsigned);
using GetSystemAvInfo = void (*)(retro_system_av_info*);
using SslinkRead = bool (*)(uint32_t, void*, uint32_t);
using SslinkWrite = bool (*)(uint32_t, const void*, uint32_t);
using SslinkRegions = uint32_t (*)(uint32_t*, uint32_t);
using SslinkSetClock = bool (*)(uint64_t);

std::mutex video_mutex;
std::mutex audio_mutex;
std::mutex core_mutex;
void* core_handle = nullptr;
bool initialized = false;
bool game_loaded = false;
SetEnvironment core_set_environment = nullptr;
SetVideo core_set_video = nullptr;
SetAudioBatch core_set_audio_batch = nullptr;
SetInputPoll core_set_input_poll = nullptr;
SetInputState core_set_input_state = nullptr;
Init core_init = nullptr;
Deinit core_deinit = nullptr;
LoadGame core_load_game = nullptr;
UnloadGame core_unload_game = nullptr;
Run core_run = nullptr;
GetMemoryData core_get_memory_data = nullptr;
GetMemorySize core_get_memory_size = nullptr;
GetSystemAvInfo core_get_system_av_info = nullptr;
SslinkRead core_sslink_read = nullptr;
SslinkWrite core_sslink_write = nullptr;
SslinkRegions core_sslink_regions = nullptr;
SslinkSetClock core_sslink_set_clock = nullptr;
double core_fps = 60.0;
double core_sample_rate = 32728.0;

std::string system_directory;
std::string save_directory;
std::vector<uint32_t> video_pixels;
std::atomic<uint32_t> video_callback_counter{0};
std::atomic<uint64_t> video_source_callbacks{0};
unsigned video_width = 0;
unsigned video_height = 0;
constexpr size_t audio_capacity = 96000;
std::array<int16_t, audio_capacity> audio_samples{};
size_t audio_head = 0;
size_t audio_size = 0;
std::atomic<uint16_t> joypad_mask{0};
std::atomic<int16_t> pointer_x{0};
std::atomic<int16_t> pointer_y{0};
std::atomic<bool> pointer_pressed{false};
std::atomic<bool> video_enabled{true};

// Lightweight profiling counters. These measure the frontend-visible costs;
// deeper Dynarmic/Pica/Vulkan scopes will be added in the core patch series.
using ProfileClock = std::chrono::steady_clock;
std::atomic<uint64_t> run_total_ns{0};
std::atomic<uint64_t> run_max_ns{0};
std::atomic<uint64_t> run_count{0};
std::atomic<uint64_t> video_total_ns{0};
std::atomic<uint64_t> video_count{0};
std::atomic<uint64_t> audio_total_ns{0};
std::atomic<uint64_t> audio_count{0};
ProfileClock::time_point profile_window_start = ProfileClock::now();

void record_max(std::atomic<uint64_t>& target, uint64_t value) {
    uint64_t previous = target.load(std::memory_order_relaxed);
    while (previous < value &&
           !target.compare_exchange_weak(previous, value, std::memory_order_relaxed)) {}
}


void log_message(retro_log_level level, const char* format, ...) {
    const char* tag = level >= RETRO_LOG_ERROR ? "E" : level >= RETRO_LOG_WARN ? "W" : "I";
    va_list args;
    va_start(args, format);
    __android_log_vprint(
        level >= RETRO_LOG_ERROR ? ANDROID_LOG_ERROR :
        level >= RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO,
        "ss-link/Azahar", format, args);
    va_end(args);
    (void)tag;
}

bool environment_callback(unsigned command, void* data) {
    switch (command) {
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
            *static_cast<bool*>(data) = true;
            return true;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
            *static_cast<char**>(data) = const_cast<char*>(system_directory.c_str());
            return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            *static_cast<char**>(data) = const_cast<char*>(save_directory.c_str());
            return true;
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE: {
            auto* callback = static_cast<retro_log_callback*>(data);
            callback->log = log_message;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
            *static_cast<unsigned*>(data) = 2;
            return true;
        case RETRO_ENVIRONMENT_GET_LANGUAGE:
            *static_cast<unsigned*>(data) = RETRO_LANGUAGE_PORTUGUESE_BRAZIL;
            return true;
        case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
            *static_cast<bool*>(data) = true;
            return true;
        case RETRO_ENVIRONMENT_GET_AUDIO_VIDEO_ENABLE:
            *static_cast<int*>(data) = RETRO_AV_ENABLE_AUDIO |
                (video_enabled.load(std::memory_order_relaxed) ? RETRO_AV_ENABLE_VIDEO : 0);
            return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
            return *static_cast<retro_pixel_format*>(data) == RETRO_PIXEL_FORMAT_XRGB8888;
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL:
        case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_GEOMETRY:
        case RETRO_ENVIRONMENT_SET_MESSAGE:
        case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
        case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
            *static_cast<bool*>(data) = false;
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto* variable = static_cast<retro_variable*>(data);
            if (!variable || !variable->key) return false;

            // Pokémon X/Y does not need bit-exact shader multiplication.
            // Disabling the accuracy path reduces GPU shader work on mobile.
            if (std::strcmp(variable->key, "citra_shaders_accurate_mul") == 0) {
                variable->value = "disabled";
                return true;
            }
            // Pokémon X/Y runs on the original 3DS and does not require New 3DS mode.
            // Community reports indicate disabling New 3DS mode can reduce stutter.
            if (std::strcmp(variable->key, "citra_is_new_3ds") == 0) {
                variable->value = "Original 3DS";
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
            return true;
        case RETRO_ENVIRONMENT_GET_JIT_CAPABLE:
            // Android ARM64 supports executable memory and Azahar's Dynarmic
            // JIT. This frontend is not subject to the iOS JIT restrictions.
            *static_cast<bool*>(data) = true;
            return true;
        default:
            return false;
    }
}

void video_callback(const void* data, unsigned width, unsigned height, size_t pitch) {
    const auto profile_start = ProfileClock::now();
    video_source_callbacks.fetch_add(1, std::memory_order_relaxed);
    if (!data || width == 0 || height == 0 || pitch < width * sizeof(uint32_t)) return;
    // The 3DS core can emit 60 video callbacks per second. On slower phones,
    // converting and copying every full frame starves the audio writer. Keep
    // the core running at its native rate but publish every second frame.
    if ((video_callback_counter.fetch_add(1, std::memory_order_relaxed) & 1u) != 0u)
        return;
    std::lock_guard<std::mutex> lock(video_mutex);
    video_width = width;
    video_height = height;
    const size_t pixel_count = static_cast<size_t>(width) * height;
    if (video_pixels.size() != pixel_count) video_pixels.resize(pixel_count);
    const auto* bytes = static_cast<const uint8_t*>(data);
    for (unsigned y = 0; y < height; ++y) {
        const auto* row = reinterpret_cast<const uint32_t*>(
            bytes + static_cast<size_t>(y) * pitch);
        for (unsigned x = 0; x < width; ++x) {
            video_pixels[static_cast<size_t>(y) * width + x] = row[x] | 0xFF000000u;
        }
    }
    video_total_ns.fetch_add(static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            ProfileClock::now() - profile_start).count()), std::memory_order_relaxed);
    video_count.fetch_add(1, std::memory_order_relaxed);
}

size_t audio_callback(const int16_t* data, size_t frames) {
    const auto profile_start = ProfileClock::now();
    if (!data || frames == 0) return frames;
    std::lock_guard<std::mutex> lock(audio_mutex);
    size_t samples = frames * 2;
    const int16_t* source = data;

    // Keep only the newest audio when the consumer falls behind. The fixed-size
    // ring avoids vector growth and the O(n) front erase on the emulation thread.
    if (samples >= audio_capacity) {
        source += samples - audio_capacity;
        samples = audio_capacity;
        std::memcpy(audio_samples.data(), source, audio_capacity * sizeof(int16_t));
        audio_head = 0;
        audio_size = audio_capacity;
        return frames;
    }

    const size_t overflow = audio_size + samples > audio_capacity
        ? audio_size + samples - audio_capacity : 0;
    audio_head = (audio_head + overflow) % audio_capacity;
    audio_size -= overflow;

    const size_t tail = (audio_head + audio_size) % audio_capacity;
    const size_t first_count = std::min(samples, audio_capacity - tail);
    std::memcpy(audio_samples.data() + tail, source, first_count * sizeof(int16_t));
    const size_t second_count = samples - first_count;
    if (second_count > 0) {
        std::memcpy(audio_samples.data(), source + first_count,
                    second_count * sizeof(int16_t));
    }
    audio_size += samples;
    audio_total_ns.fetch_add(static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            ProfileClock::now() - profile_start).count()), std::memory_order_relaxed);
    audio_count.fetch_add(1, std::memory_order_relaxed);
    return frames;
}

void input_poll_callback() {}

int16_t input_state_callback(unsigned port, unsigned device, unsigned index, unsigned id) {
    (void)index;
    if (port != 0) return 0;
    if (device == RETRO_DEVICE_JOYPAD) {
        const uint16_t mask = joypad_mask.load();
        if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return static_cast<int16_t>(mask);
        if (id < 16) return (mask & (1u << id)) ? 1 : 0;
    }
    if (device == RETRO_DEVICE_POINTER) {
        if (id == RETRO_DEVICE_ID_POINTER_X) return pointer_x.load();
        if (id == RETRO_DEVICE_ID_POINTER_Y) return pointer_y.load();
        if (id == RETRO_DEVICE_ID_POINTER_PRESSED) return pointer_pressed.load() ? 1 : 0;
        if (id == RETRO_DEVICE_ID_POINTER_COUNT) return pointer_pressed.load() ? 1 : 0;
    }
    return 0;
}

template <typename T>
bool load_symbol(T& target, const char* name) {
    target = reinterpret_cast<T>(dlsym(core_handle, name));
    return target != nullptr;
}

void close_core_locked() {
    if (game_loaded && core_unload_game) core_unload_game();
    game_loaded = false;
    if (initialized && core_deinit) core_deinit();
    initialized = false;
    if (core_handle) dlclose(core_handle);
    core_handle = nullptr;
    core_set_environment = nullptr;
    core_set_video = nullptr;
    core_set_audio_batch = nullptr;
    core_set_input_poll = nullptr;
    core_set_input_state = nullptr;
    core_init = nullptr;
    core_deinit = nullptr;
    core_load_game = nullptr;
    core_unload_game = nullptr;
    core_run = nullptr;
    core_get_memory_data = nullptr;
    core_get_memory_size = nullptr;
    core_get_system_av_info = nullptr;
    core_sslink_read = nullptr;
    core_sslink_write = nullptr;
    core_sslink_regions = nullptr;
    core_sslink_set_clock = nullptr;
    core_fps = 60.0;
    core_sample_rate = 32728.0;
}

jstring make_string(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_sslink_android_NativeCore_nativeStartGame(
    JNIEnv* env, jobject, jstring core_path, jstring game_path,
    jstring save_path, jstring system_path) {
    if (!core_path || !game_path || !save_path || !system_path)
        return make_string(env, "Core, game, or directory path is empty.");

    const char* core_chars = env->GetStringUTFChars(core_path, nullptr);
    const char* game_chars = env->GetStringUTFChars(game_path, nullptr);
    const char* save_chars = env->GetStringUTFChars(save_path, nullptr);
    const char* system_chars = env->GetStringUTFChars(system_path, nullptr);
    if (!core_chars || !game_chars || !save_chars || !system_chars) {
        if (core_chars) env->ReleaseStringUTFChars(core_path, core_chars);
        if (game_chars) env->ReleaseStringUTFChars(game_path, game_chars);
        if (save_chars) env->ReleaseStringUTFChars(save_path, save_chars);
        if (system_chars) env->ReleaseStringUTFChars(system_path, system_chars);
        return make_string(env, "Could not read the provided paths.");
    }
    const std::string core_file(core_chars), game_file(game_chars);
    save_directory = save_chars;
    system_directory = system_chars;
    env->ReleaseStringUTFChars(core_path, core_chars);
    env->ReleaseStringUTFChars(game_path, game_chars);
    env->ReleaseStringUTFChars(save_path, save_chars);
    env->ReleaseStringUTFChars(system_path, system_chars);

    std::lock_guard<std::mutex> lifecycle_lock(core_mutex);
    { std::lock_guard<std::mutex> video_lock(video_mutex); video_pixels.clear(); }
    { std::lock_guard<std::mutex> audio_lock(audio_mutex); audio_head = 0; audio_size = 0; }
    close_core_locked();

    core_handle = dlopen(core_file.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!core_handle) {
        const char* error = dlerror();
        return make_string(env, error ? error : "Failed to open the Azahar core.");
    }

    ApiVersion api_version = nullptr;
    const bool symbols_ok =
        load_symbol(api_version, "retro_api_version") &&
        load_symbol(core_set_environment, "retro_set_environment") &&
        load_symbol(core_set_video, "retro_set_video_refresh") &&
        load_symbol(core_set_audio_batch, "retro_set_audio_sample_batch") &&
        load_symbol(core_set_input_poll, "retro_set_input_poll") &&
        load_symbol(core_set_input_state, "retro_set_input_state") &&
        load_symbol(core_init, "retro_init") &&
        load_symbol(core_deinit, "retro_deinit") &&
        load_symbol(core_load_game, "retro_load_game") &&
        load_symbol(core_unload_game, "retro_unload_game") &&
        load_symbol(core_run, "retro_run") &&
        load_symbol(core_get_memory_data, "retro_get_memory_data") &&
        load_symbol(core_get_memory_size, "retro_get_memory_size") &&
        load_symbol(core_get_system_av_info, "retro_get_system_av_info") &&
        load_symbol(core_sslink_read, "sslink_read") &&
        load_symbol(core_sslink_write, "sslink_write") &&
        load_symbol(core_sslink_regions, "sslink_regions");
    load_symbol(core_sslink_set_clock, "sslink_set_clock");

    if (!symbols_ok || api_version() != RETRO_API_VERSION) {
        close_core_locked();
        return make_string(env, "The core does not provide a complete libretro v1 API.");
    }

    core_set_environment(environment_callback);
    core_set_video(video_callback);
    core_set_audio_batch(audio_callback);
    core_set_input_poll(input_poll_callback);
    core_set_input_state(input_state_callback);
    core_init();
    initialized = true;

    retro_game_info info{};
    info.path = game_file.c_str();
    if (!core_load_game(&info)) {
        close_core_locked();
        return make_string(env, "Azahar rejected the ROM. Make sure it is decrypted and compatible.");
    }
    game_loaded = true;
    retro_system_av_info av_info{};
    core_get_system_av_info(&av_info);
    if (av_info.timing.fps > 1.0 && av_info.timing.fps < 1000.0)
        core_fps = av_info.timing.fps;
    if (av_info.timing.sample_rate > 8000.0 && av_info.timing.sample_rate < 192000.0)
        core_sample_rate = av_info.timing.sample_rate;
    return make_string(env, "Game loaded by the Azahar core. Libretro frontend is active.");
}

extern "C" JNIEXPORT void JNICALL
Java_com_sslink_android_NativeCore_nativeRunFrame(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_run) return;

    const auto start = ProfileClock::now();
    core_run();
    const uint64_t elapsed = static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            ProfileClock::now() - start).count());
    run_total_ns.fetch_add(elapsed, std::memory_order_relaxed);
    record_max(run_max_ns, elapsed);
    run_count.fetch_add(1, std::memory_order_relaxed);

    const auto now = ProfileClock::now();
    if (now - profile_window_start >= std::chrono::seconds(5)) {
        const uint64_t runs = run_count.exchange(0, std::memory_order_relaxed);
        const uint64_t run_ns = run_total_ns.exchange(0, std::memory_order_relaxed);
        const uint64_t run_max = run_max_ns.exchange(0, std::memory_order_relaxed);
        const uint64_t videos = video_count.exchange(0, std::memory_order_relaxed);
        const uint64_t source_videos = video_source_callbacks.exchange(0, std::memory_order_relaxed);
        const uint64_t video_ns = video_total_ns.exchange(0, std::memory_order_relaxed);
        const uint64_t audios = audio_count.exchange(0, std::memory_order_relaxed);
        const uint64_t audio_ns = audio_total_ns.exchange(0, std::memory_order_relaxed);
        const double run_avg_ms = runs ? (static_cast<double>(run_ns) / runs / 1.0e6) : 0.0;
        const double run_max_ms = static_cast<double>(run_max) / 1.0e6;
        const double video_avg_ms = videos ? (static_cast<double>(video_ns) / videos / 1.0e6) : 0.0;
        const double audio_avg_ms = audios ? (static_cast<double>(audio_ns) / audios / 1.0e6) : 0.0;
        __android_log_print(ANDROID_LOG_INFO, "ss-link/Perf",
            "5s profile: frames=%llu run_avg=%.2fms run_max=%.2fms video_source_callbacks=%llu video_published=%llu video_copy_avg=%.2fms audio_callbacks=%llu audio_cb_avg=%.3fms",
            static_cast<unsigned long long>(runs), run_avg_ms, run_max_ms,
            static_cast<unsigned long long>(source_videos),
            static_cast<unsigned long long>(videos), video_avg_ms,
            static_cast<unsigned long long>(audios), audio_avg_ms);
        profile_window_start = now;
    }
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_sslink_android_NativeCore_nativeGetVideoFrame(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(video_mutex);
    if (video_pixels.empty()) return env->NewIntArray(0);
    const jsize size = static_cast<jsize>(video_pixels.size());
    jintArray result = env->NewIntArray(size);
    if (result) env->SetIntArrayRegion(result, 0, size,
        reinterpret_cast<const jint*>(video_pixels.data()));
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sslink_android_NativeCore_nativeCopyVideoFrame(
    JNIEnv* env, jobject, jintArray target) {
    if (!target) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(video_mutex);
    const jsize target_size = env->GetArrayLength(target);
    if (target_size < 0 || static_cast<size_t>(target_size) != video_pixels.size())
        return JNI_FALSE;
    if (target_size > 0) {
        env->SetIntArrayRegion(target, 0, target_size,
            reinterpret_cast<const jint*>(video_pixels.data()));
        if (env->ExceptionCheck()) return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sslink_android_NativeCore_nativeGetVideoWidth(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(video_mutex);
    return static_cast<jint>(video_width);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sslink_android_NativeCore_nativeGetVideoHeight(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(video_mutex);
    return static_cast<jint>(video_height);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sslink_android_NativeCore_nativeDrainAudio(JNIEnv* env, jobject, jshortArray target) {
    if (!target) return 0;
    const jsize capacity = env->GetArrayLength(target);
    if (capacity <= 0) return 0;

    std::lock_guard<std::mutex> lock(audio_mutex);
    const size_t count = std::min(audio_size, static_cast<size_t>(capacity));
    if (count == 0) return 0;

    const size_t first_count = std::min(count, audio_capacity - audio_head);
    env->SetShortArrayRegion(target, 0, static_cast<jsize>(first_count),
                             audio_samples.data() + audio_head);
    const size_t second_count = count - first_count;
    if (second_count > 0 && !env->ExceptionCheck()) {
        env->SetShortArrayRegion(target, static_cast<jsize>(first_count),
                                 static_cast<jsize>(second_count), audio_samples.data());
    }
    if (env->ExceptionCheck()) return 0;

    audio_head = (audio_head + count) % audio_capacity;
    audio_size -= count;
    if (audio_size == 0) audio_head = 0;
    return static_cast<jint>(count);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_sslink_android_NativeCore_nativeReadGameMemoryU32(JNIEnv*, jobject, jlong address) {
    if (address < 0 || static_cast<uint64_t>(address) > UINT32_MAX - 3)
        return static_cast<jlong>(-1);
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_sslink_read) return static_cast<jlong>(-1);
    uint32_t value = 0;
    if (!core_sslink_read(static_cast<uint32_t>(address), &value, sizeof(value)))
        return static_cast<jlong>(-1);
    return static_cast<jlong>(value);
}

extern "C" JNIEXPORT void JNICALL
Java_com_sslink_android_NativeCore_nativeSetVideoEnabled(JNIEnv*, jobject, jboolean enabled) {
    video_enabled.store(enabled == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_sslink_android_NativeCore_nativeSetJoypadMask(JNIEnv*, jobject, jint mask) {
    joypad_mask.store(static_cast<uint16_t>(mask & 0xFFFF));
}

extern "C" JNIEXPORT void JNICALL
Java_com_sslink_android_NativeCore_nativeSetPointer(JNIEnv*, jobject, jint x, jint y, jboolean pressed) {
    pointer_x.store(static_cast<int16_t>(std::clamp(x, -32767, 32767)));
    pointer_y.store(static_cast<int16_t>(std::clamp(y, -32767, 32767)));
    pointer_pressed.store(pressed == JNI_TRUE);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_sslink_android_NativeCore_nativeGetMemorySize(JNIEnv*, jobject, jint id) {
    std::lock_guard<std::mutex> lock(core_mutex);
    return game_loaded && core_get_memory_size ? static_cast<jlong>(core_get_memory_size(static_cast<unsigned>(id))) : 0;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_sslink_android_NativeCore_nativeReadMemory(JNIEnv* env, jobject, jint id, jint offset, jint length) {
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_get_memory_data || offset < 0 || length < 0)
        return env->NewByteArray(0);
    const size_t size = core_get_memory_size(static_cast<unsigned>(id));
    void* data = core_get_memory_data(static_cast<unsigned>(id));
    if (!data || static_cast<size_t>(offset) > size || static_cast<size_t>(length) > size - static_cast<size_t>(offset))
        return env->NewByteArray(0);
    jbyteArray result = env->NewByteArray(length);
    if (result && length > 0)
        env->SetByteArrayRegion(result, 0, length, reinterpret_cast<const jbyte*>(data) + offset);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_sslink_android_NativeCore_nativeStopGame(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(core_mutex);
    close_core_locked();
    { std::lock_guard<std::mutex> video_lock(video_mutex); video_pixels.clear(); video_width = video_height = 0; video_callback_counter.store(0); }
    { std::lock_guard<std::mutex> audio_lock(audio_mutex); audio_head = 0; audio_size = 0; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sslink_android_NativeCore_nativeIsCoreLoaded(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(core_mutex);
    return core_handle != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_sslink_android_NativeCore_nativeGetFps(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(core_mutex);
    return core_fps;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sslink_android_NativeCore_nativeGetSampleRate(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(core_mutex);
    return static_cast<jint>(core_sample_rate);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sslink_android_NativeCore_nativeSetGameClock(
    JNIEnv*, jobject, jlong milliseconds_since_2000) {
    if (milliseconds_since_2000 < 0) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_sslink_set_clock) return JNI_FALSE;
    return core_sslink_set_clock(static_cast<uint64_t>(milliseconds_since_2000))
        ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_sslink_android_NativeCore_nativeReadGameMemory(
    JNIEnv* env, jobject, jlong address, jint length) {
    if (address < 0 || static_cast<uint64_t>(address) > UINT32_MAX ||
        length <= 0 || length > (16 * 1024 * 1024))
        return env->NewByteArray(0);
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_sslink_read) return env->NewByteArray(0);
    std::vector<uint8_t> bytes(static_cast<size_t>(length));
    if (!core_sslink_read(static_cast<uint32_t>(address), bytes.data(),
                          static_cast<uint32_t>(length)))
        return env->NewByteArray(0);
    jbyteArray result = env->NewByteArray(length);
    if (result) env->SetByteArrayRegion(result, 0, length,
        reinterpret_cast<const jbyte*>(bytes.data()));
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sslink_android_NativeCore_nativeWriteGameMemory(
    JNIEnv* env, jobject, jlong address, jbyteArray input) {
    if (!input || address < 0 || static_cast<uint64_t>(address) > UINT32_MAX)
        return JNI_FALSE;
    const jsize length = env->GetArrayLength(input);
    if (length <= 0 || length > (16 * 1024 * 1024)) return JNI_FALSE;
    std::vector<uint8_t> bytes(static_cast<size_t>(length));
    env->GetByteArrayRegion(input, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_sslink_write) return JNI_FALSE;
    return core_sslink_write(static_cast<uint32_t>(address), bytes.data(),
                             static_cast<uint32_t>(length)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_sslink_android_NativeCore_nativeGetGameMemoryRegions(
    JNIEnv* env, jobject, jint max_regions) {
    if (max_regions <= 0) return env->NewLongArray(0);
    const uint32_t capacity = static_cast<uint32_t>(std::min(max_regions, 512));
    std::lock_guard<std::mutex> lock(core_mutex);
    if (!game_loaded || !core_sslink_regions) return env->NewLongArray(0);
    std::vector<uint32_t> zones(static_cast<size_t>(capacity) * 2);
    const uint32_t count = std::min(core_sslink_regions(zones.data(), capacity), capacity);
    if (count == 0) return env->NewLongArray(0);
    std::vector<jlong> values(static_cast<size_t>(count) * 2);
    for (uint32_t i = 0; i < count * 2; ++i)
        values[i] = static_cast<jlong>(zones[i]);
    jlongArray result = env->NewLongArray(static_cast<jsize>(values.size()));
    if (result) env->SetLongArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
}
