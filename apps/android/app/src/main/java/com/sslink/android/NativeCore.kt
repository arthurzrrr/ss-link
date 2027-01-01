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

    external fun nativeRunFrame()
    external fun nativeGetFps(): Double
    external fun nativeGetSampleRate(): Int
    external fun nativeGetVideoFrame(): IntArray
    external fun nativeGetVideoWidth(): Int
    external fun nativeGetVideoHeight(): Int
    external fun nativeDrainAudio(): ShortArray
    external fun nativeSetJoypadMask(mask: Int)
    external fun nativeSetPointer(x: Int, y: Int, pressed: Boolean)
    external fun nativeGetMemorySize(id: Int): Long
    external fun nativeReadMemory(id: Int, offset: Int, length: Int): ByteArray
    external fun nativeReadGameMemory(address: Int, length: Int): ByteArray
    external fun nativeWriteGameMemory(address: Int, bytes: ByteArray): Boolean
    external fun nativeGetGameMemoryRegions(maxRegions: Int = 512): IntArray
    external fun nativeStopGame()
    external fun nativeIsCoreLoaded(): Boolean
}
