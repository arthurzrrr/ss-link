package com.sslink.android

import android.content.Context
import java.io.File

/**
 * Extracts the Azahar libretro core bundled in the APK into app-private storage
 * and asks the JNI loader to validate its libretro entry points.
 *
 * This does not start a game yet; the libretro frontend is a separate stage.
 */
object AzaharCoreInstaller {
    private const val ASSET_PATH = "azahar/azahar_libretro.so"
    private const val CORE_FILE_NAME = "azahar_libretro.so"

    fun installAndLoad(context: Context): String {
        val coreFile = File(context.noBackupFilesDir, CORE_FILE_NAME)
        val assetLength = context.assets.open(ASSET_PATH).use { it.available().toLong() }

        if (!coreFile.exists() || coreFile.length() != assetLength) {
            val temporaryFile = File(context.noBackupFilesDir, "$CORE_FILE_NAME.tmp")
            context.assets.open(ASSET_PATH).use { input ->
                temporaryFile.outputStream().use { output -> input.copyTo(output) }
            }
            if (!temporaryFile.renameTo(coreFile)) {
                temporaryFile.delete()
                return "Não foi possível instalar o núcleo Azahar no armazenamento do app."
            }
        }

        return NativeCore.nativeLoadCore(coreFile.absolutePath)
    }
}
