package com.sslink.android

/**
 * JNI bridge for the Azahar libretro core and the Android frontend.
 * All core lifecycle and retro_run calls are serialized on the native side.
 */
object NativeCore {
    init {
        System.loadLibrary("sslink_native")
    }

    external fun nativeStartGame(
        corePath: String,
        gamePath: String,
        saveDirectory: String,
        systemDirectory: String
    ): String

    external fun nativeRunFrame()\n    external fun nativeGetFps(): Double\n    external fun nativeGetSampleRate(): Int
    external fun nativeGetVideoFrame(): IntArray
    external fun nativeGetVideoWidth(): Int
    external fun nativeGetVideoHeight(): Int
    external fun nativeDrainAudio(): ShortArray
    external fun nativeSetJoypadMask(mask: Int)
    external fun nativeSetPointer(x: Int, y: Int, pressed: Boolean)
    external fun nativeGetMemorySize(id: Int): Long
    external fun nativeReadMemory(id: Int, offset: Int, length: Int): ByteArray
    external fun nativeStopGame()
    external fun nativeIsCoreLoaded(): Boolean
}
