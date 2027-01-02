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
    external fun nativeSetVideoEnabled(enabled: Boolean)
    external fun nativeSetGameClock(millisecondsSince2000: Long): Boolean
    external fun nativeGetFps(): Double
    external fun nativeGetSampleRate(): Int
    external fun nativeGetVideoFrame(): IntArray
    external fun nativeCopyVideoFrame(target: IntArray): Boolean
    external fun nativeGetVideoWidth(): Int
    external fun nativeGetVideoHeight(): Int
    external fun nativeDrainAudio(target: ShortArray): Int
    external fun nativeReadGameMemoryU32(address: Long): Long
    external fun nativeSetJoypadMask(mask: Int)
    external fun nativeSetPointer(x: Int, y: Int, pressed: Boolean)
    external fun nativeGetMemorySize(id: Int): Long
    external fun nativeReadMemory(id: Int, offset: Int, length: Int): ByteArray
    external fun nativeReadGameMemory(address: Long, length: Int): ByteArray
    external fun nativeWriteGameMemory(address: Long, bytes: ByteArray): Boolean
    external fun nativeGetGameMemoryRegions(maxRegions: Int = 512): LongArray
    external fun nativeStopGame()
    external fun nativeIsCoreLoaded(): Boolean
}
