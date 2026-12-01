package com.example.voice

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.prefs.SpeechLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/**
 * Manages offline Vosk speech models with first-class support for Indian English (`en-IN`),
 * Hindi (`hi-IN`), and general English (`en-US`).
 *
 * Supported model folders inside `app/src/main/assets/` (auto-unpacked on first run):
 * - `assets/model-en-in/` (recommended: `vosk-model-small-en-in-0.4`)
 * - `assets/model-hi-in/` (recommended: `vosk-model-small-hi-0.22`)
 * - `assets/model-en-us/` (fallback: `vosk-model-small-en-us-0.15`)
 *
 * Users can also import any downloaded Vosk `.zip` right on their phone via Settings.
 */
class VoskModelManager(private val context: Context) {

    private val modelRootDir: File
        get() = File(context.filesDir, MODEL_STORAGE_DIR)

    fun getInstalledModelDir(): File? = findValidModelDir(modelRootDir)

    fun isModelInstalled(): Boolean = getInstalledModelDir() != null

    /**
     * Ensures a valid offline Vosk model is unpacked in internal storage.
     * Checks preferred language asset directories in priority order based on [preferredLanguage].
     */
    suspend fun ensureModelReady(preferredLanguage: SpeechLanguage = SpeechLanguage.ENGLISH_IN): File? =
        withContext(Dispatchers.IO) {
            getInstalledModelDir()?.let { return@withContext it }

            val candidateAssetDirs = when (preferredLanguage) {
                SpeechLanguage.HINDI_IN -> listOf("model-hi-in", "model-en-in", "model-en-us")
                else -> listOf("model-en-in", "model-hi-in", "model-en-us")
            }

            val bundledAsset = candidateAssetDirs.firstOrNull { hasBundledAssetModel(it) }
            if (bundledAsset != null) {
                Log.i(TAG, "Unpacking bundled offline Vosk model from assets/$bundledAsset...")
                runCatching {
                    modelRootDir.deleteRecursively()
                    modelRootDir.mkdirs()
                    copyAssetFolder(bundledAsset, modelRootDir)
                }.onFailure { err ->
                    Log.e(TAG, "Failed to unpack bundled Vosk model", err)
                }
                return@withContext getInstalledModelDir()
            }
            null
        }

    /**
     * Imports a user-selected Vosk `.zip` (e.g., `vosk-model-small-en-in-0.4.zip` or `vosk-model-small-hi-0.22.zip`)
     * with strict Zip Slip path traversal validation.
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
                    "ZIP extracted, but no valid Vosk model folder (am/ & conf/) was found inside."
                )
        }
    }

    private fun hasBundledAssetModel(assetDirName: String): Boolean {
        return runCatching {
            val entries = context.assets.list(assetDirName)
            !entries.isNullOrEmpty() && (entries.contains("am") || entries.contains("conf"))
        }.getOrDefault(false)
    }

    private fun copyAssetFolder(assetPath: String, destDir: File) {
        val children = context.assets.list(assetPath) ?: return
        if (children.isEmpty()) {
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

    private fun findValidModelDir(root: File): File? {
        if (!root.exists() || !root.isDirectory) return null
        if (isVoskModelFolder(root)) return root
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && isVoskModelFolder(child)) {
                return child
            }
        }
        return null
    }

    private fun isVoskModelFolder(dir: File): Boolean {
        return File(dir, "am").isDirectory && File(dir, "conf").isDirectory
    }

    companion object {
        private const val TAG = "VoskModelManager"
        private const val MODEL_STORAGE_DIR = "vosk-model-offline"
    }
}
