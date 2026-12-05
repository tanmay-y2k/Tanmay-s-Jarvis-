package com.example.voice

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Manages the custom trained Picovoice Porcupine `.ppn` wake-word model file for "Thia".
 *
 * IMPORTANT: A wake word requires a genuinely trained custom `.ppn` model rather than just a text label.
 * This manager integrates a real `.ppn` binary trained for "Thia" on Picovoice Console:
 * 1. Automatically extracts a bundled `app/src/main/assets/wakeword/thia_en_android.ppn` if present, OR
 * 2. Allows importing a user-trained `.ppn` file directly on the phone via Settings -> Import "Thia" .ppn Model.
 */
class WakeWordModelManager(private val context: Context) {

    private val wakeDir: File
        get() = File(context.filesDir, WAKEWORD_STORAGE_DIR)

    private val customThiaFile: File
        get() = File(wakeDir, CUSTOM_PPN_FILENAME)

    fun getCustomThiaPpnFile(): File? {
        return customThiaFile.takeIf { it.exists() && it.length() > 128L }
    }

    fun hasCustomThiaPpn(): Boolean = getCustomThiaPpnFile() != null

    /**
     * Checks internal storage or unpacks `assets/wakeword/thia_en_android.ppn` if bundled in the APK.
     */
    suspend fun ensureCustomPpnReady(): File? = withContext(Dispatchers.IO) {
        getCustomThiaPpnFile()?.let { return@withContext it }

        val assetPath = "$ASSET_WAKEWORD_DIR/$CUSTOM_PPN_FILENAME"
        val hasBundled = runCatching {
            context.assets.list(ASSET_WAKEWORD_DIR)?.contains(CUSTOM_PPN_FILENAME) == true
        }.getOrDefault(false)

        if (hasBundled) {
            runCatching {
                wakeDir.mkdirs()
                context.assets.open(assetPath).use { input ->
                    FileOutputStream(customThiaFile).use { output ->
                        input.copyTo(output)
                    }
                }
                Log.i(TAG, "Unpacked bundled custom Thia wake-word model to ${customThiaFile.absolutePath}")
            }.onFailure { err ->
                Log.e(TAG, "Failed to unpack bundled .ppn wake-word model", err)
            }
            return@withContext getCustomThiaPpnFile()
        }
        null
    }

    /**
     * Imports a user-trained Porcupine `.ppn` file (`thia_en_android.ppn`) from phone storage.
     */
    suspend fun importPpnFile(uri: Uri): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            wakeDir.mkdirs()
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot read selected .ppn file.")

            val tempFile = File(wakeDir, "import_temp.ppn")
            input.use { ins ->
                FileOutputStream(tempFile).use { outs ->
                    ins.copyTo(outs)
                }
            }
            if (tempFile.length() < 128L) {
                tempFile.delete()
                throw IllegalArgumentException("Selected file is too small to be a valid Porcupine .ppn model.")
            }
            if (customThiaFile.exists()) customThiaFile.delete()
            if (!tempFile.renameTo(customThiaFile)) {
                tempFile.copyTo(customThiaFile, overwrite = true)
                tempFile.delete()
            }
            customThiaFile
        }
    }

    companion object {
        private const val TAG = "WakeWordModelManager"
        const val ASSET_WAKEWORD_DIR = "wakeword"
        const val CUSTOM_PPN_FILENAME = "thia_en_android.ppn"
        private const val WAKEWORD_STORAGE_DIR = "wakeword"
    }
}
