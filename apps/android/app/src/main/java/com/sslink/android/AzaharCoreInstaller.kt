package com.sslink.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * Copies the selected user-owned ROM and bundled Azahar core into app-private
 * storage, then starts the libretro frontend through JNI.
 */
object AzaharCoreInstaller {
    @Volatile
    internal var programTails: ThreeDsProgramLayout.Tails? = null
        private set

    private const val CORE_ASSET = "azahar/azahar_libretro.so"
    private const val CORE_NAME = "azahar_libretro.so"

    fun installAndStart(context: Context, romUri: Uri): String {
        programTails = null
        AzaharGameMemory.invalidate()
        val root = File(context.filesDir, "azahar").apply { mkdirs() }
        val coreDir = File(root, "core").apply { mkdirs() }
        val saveDir = File(root, "saves").apply { mkdirs() }
        val systemDir = File(root, "system").apply { mkdirs() }
        val romDir = File(root, "roms").apply { mkdirs() }

        val coreFile = File(coreDir, CORE_NAME)
        context.assets.open(CORE_ASSET).use { input ->
            coreFile.outputStream().use { output -> input.copyTo(output) }
        }

        val displayName = context.contentResolver.query(
            romUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "selected_game.3ds"

        val safeName = displayName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val extension = safeName.substringAfterLast('.', "3ds").lowercase()
        val romFile = File(romDir, "selected_game.$extension")
        val input = context.contentResolver.openInputStream(romUri)
            ?: return "Could not open the selected file."
        input.use { source ->
            romFile.outputStream().use { output -> source.copyTo(output) }
        }

        if (!romFile.exists() || romFile.length() == 0L) {
            return "The selected file is empty or could not be copied."
        }

        programTails = ThreeDsProgramLayout.read(romFile)

        return NativeCore.nativeStartGame(
            coreFile.absolutePath,
            romFile.absolutePath,
            saveDir.absolutePath,
            systemDir.absolutePath
        )
    }
}
