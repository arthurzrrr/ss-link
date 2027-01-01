#include <jni.h>
#include <dlfcn.h>

#include <array>
#include <mutex>
#include <sstream>
#include <string>

namespace {
std::mutex core_mutex;
void* core_handle = nullptr;

constexpr std::array<const char*, 24> required_symbols = {
    "retro_api_version",
    "retro_set_environment",
    "retro_set_video_refresh",
    "retro_set_audio_sample",
    "retro_set_audio_sample_batch",
    "retro_set_input_poll",
    "retro_set_input_state",
    "retro_init",
    "retro_deinit",
    "retro_get_system_info",
    "retro_get_system_av_info",
    "retro_set_controller_port_device",
    "retro_reset",
    "retro_run",
    "retro_serialize_size",
    "retro_serialize",
    "retro_unserialize",
    "retro_cheat_reset",
    "retro_cheat_set",
    "retro_load_game",
    "retro_unload_game",
    "retro_get_region",
    "retro_get_memory_data",
    "retro_get_memory_size",
};

std::string inspect_core(void* handle) {
    std::ostringstream missing;
    bool first = true;
    for (const char* symbol : required_symbols) {
        dlerror();
        if (dlsym(handle, symbol) == nullptr) {
            if (!first) missing << ", ";
            missing << symbol;
            first = false;
        }
    }

    if (!first) {
        return "Biblioteca encontrada, mas faltam funções libretro: " + missing.str();
    }

    using ApiVersion = unsigned (*)();
    auto api_version = reinterpret_cast<ApiVersion>(dlsym(handle, "retro_api_version"));
    const unsigned version = api_version();
    if (version != 1) {
        return "Versão libretro incompatível: " + std::to_string(version);
    }
    return "Núcleo Azahar carregado. API libretro v1; pronto para conectar o frontend.";
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_sslink_android_NativeCore_nativeLoadCore(
    JNIEnv* env, jobject /* thiz */, jstring path) {
    if (path == nullptr) {
        return env->NewStringUTF("Caminho do núcleo vazio.");
    }

    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (chars == nullptr) {
        return env->NewStringUTF("Não foi possível ler o caminho do núcleo.");
    }
    const std::string core_path(chars);
    env->ReleaseStringUTFChars(path, chars);

    std::lock_guard<std::mutex> lock(core_mutex);
    if (core_handle != nullptr) {
        dlclose(core_handle);
        core_handle = nullptr;
    }

    dlerror();
    core_handle = dlopen(core_path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (core_handle == nullptr) {
        const char* error = dlerror();
        return env->NewStringUTF(error != nullptr ? error : "Falha ao abrir o núcleo.");
    }

    const std::string result = inspect_core(core_handle);
    if (result.rfind("Núcleo Azahar carregado.", 0) != 0) {
        dlclose(core_handle);
        core_handle = nullptr;
    }
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_sslink_android_NativeCore_nativeUnloadCore(
    JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(core_mutex);
    if (core_handle != nullptr) {
        dlclose(core_handle);
        core_handle = nullptr;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sslink_android_NativeCore_nativeIsCoreLoaded(
    JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(core_mutex);
    return core_handle != nullptr ? JNI_TRUE : JNI_FALSE;
}
