package com.sslink.android

/**
 * Thin JNI loader for the patched Azahar libretro shared library.
 *
 * The core is loaded from app-private storage. This class only validates
 * the libretro entry points; video/audio/input callbacks and game execution
 * are implemented by the frontend in the next integration stage.
 */
object NativeCore {
    init {
        System.loadLibrary("sslink_native")
    }

    external fun nativeLoadCore(absolutePath: String): String
    external fun nativeUnloadCore()
    external fun nativeIsCoreLoaded(): Boolean
}
