package com.example.voice

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Manages the offline Vosk English speech model (`vosk-model-small-en-us-0.15`).
 *
 * Supports TWO zero-friction installation paths:
 * 1. Bundled inside APK at `app/src/main/assets/model-en-us/` (copied automatically to internal storage on first run).
 * 2. Imported directly on the phone from a downloaded `.zip` archive via Settings -> Import Vosk Model ZIP.
 */
class VoskModelManager(private val context: Context) {

    private val modelRootDir: File
        get() = File(context.filesDir, MODEL_STORAGE_DIR)

    /**
     * Checks whether a valid Vosk model directory (containing `am/final.mdl` or `conf/model.conf`)
     * is already unpacked in app storage.
     */
    fun getInstalledModelDir(): File? {
        return findValidModelDir(modelRootDir)
    }

    fun isModelInstalled(): Boolean = getInstalledModelDir() != null

    /**
     * Ensures the Vosk model is unpacked and ready.
     * If not already in internal storage, checks if `assets/model-en-us` was bundled in the APK
     * and extracts it automatically.
     */
    suspend fun ensureModelReady(): File? = withContext(Dispatchers.IO) {
        getInstalledModelDir()?.let { return@withContext it }

        if (hasBundledAssetModel()) {
            Log.i(TAG, "Unpacking bundled Vosk model from assets/$ASSET_MODEL_DIR...")
            runCatching {
                modelRootDir.deleteRecursively()
                modelRootDir.mkdirs()
                copyAssetFolder(ASSET_MODEL_DIR, modelRootDir)
            }.onFailure { err ->
                Log.e(TAG, "Failed to unpack bundled Vosk model", err)
            }
            return@withContext getInstalledModelDir()
        }
        null
    }

    /**
     * Imports a user-selected `vosk-model-small-en-us-0.15.zip` archive via Android's document picker.
     * Validates every zip entry path to prevent Zip Slip directory traversal.
     */
    suspend fun importModelFromZip(zipUri: Uri): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val targetDir = modelRootDir
            targetDir.deleteRecursively()
            targetDir.mkdirs()
            val canonicalTarget = targetDir.canonicalPath

            val inputStream = context.contentResolver.openInputStream(zipUri)
                ?: throw IllegalStateException("Unable to open selected ZIP file.")

            ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
                val buffer = ByteArray(16 * 1024)
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(targetDir, entry.name)
                    // Zip Slip path traversal guard
                    if (!outFile.canonicalPath.startsWith("$canonicalTarget${File.separator}") &&
                        outFile.canonicalPath != canonicalTarget
                    ) {
                        throw SecurityException("Blocked unsafe ZIP entry path: ${entry.name}")
                    }

                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            var len: Int
                            while (zis.read(buffer).also { len = it } > 0) {
                                fos.write(buffer, 0, len)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            findValidModelDir(targetDir)
                ?: throw IllegalArgumentException(
                    "ZIP extracted, but no valid Vosk model folder (am/final.mdl & conf/model.conf) was found inside."
                )
        }
    }

    private fun hasBundledAssetModel(): Boolean {
        return runCatching {
            val entries = context.assets.list(ASSET_MODEL_DIR)
            !entries.isNullOrEmpty() && (entries.contains("am") || entries.contains("conf"))
        }.getOrDefault(false)
    }

    private fun copyAssetFolder(assetPath: String, destDir: File) {
        val children = context.assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            // Leaf file
            destDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                FileOutputStream(destDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            destDir.mkdirs()
            for (child in children) {
                copyAssetFolder("$assetPath/$child", File(destDir, child))
            }
        }
    }

    /**
     * Locates the actual Vosk model directory even if the ZIP extracted into a nested folder
     * like `vosk-model-small-en-us-0.15/`.
     */
    private fun findValidModelDir(root: File): File? {
        if (!root.exists() || !root.isDirectory) return null
        if (isVoskModelFolder(root)) return root

        // Check one level deep (typical for official vosk-model-small-en-us-0.15.zip)
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && isVoskModelFolder(child)) {
                return child
            }
        }
        return null
    }

    private fun isVoskModelFolder(dir: File): Boolean {
        val amDir = File(dir, "am")
        val confDir = File(dir, "conf")
        return amDir.isDirectory && confDir.isDirectory
    }

    companion object {
        private const val TAG = "VoskModelManager"
        const val ASSET_MODEL_DIR = "model-en-us"
        private const val MODEL_STORAGE_DIR = "vosk-model-en-us"
    }
}
