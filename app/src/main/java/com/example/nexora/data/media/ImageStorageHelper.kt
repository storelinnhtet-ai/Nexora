package com.example.nexora.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Copies user-picked Photo Picker images into app-private storage (compressed JPEG)
 * so images remain durable across restarts and can be bundled into Backup V2 ZIP archives
 * without needing any broad storage permissions.
 */
class ImageStorageHelper(private val context: Context) {

    fun imagesRoot(): File = File(context.filesDir, "nexora_images").apply { mkdirs() }
    fun productsDir(): File = File(imagesRoot(), "products").apply { mkdirs() }
    fun categoriesDir(): File = File(imagesRoot(), "categories").apply { mkdirs() }

    suspend fun importImage(uri: Uri, isCategory: Boolean): String? = withContext(Dispatchers.IO) {
        val targetDir = if (isCategory) categoriesDir() else productsDir()
        val fileName = "${UUID.randomUUID()}.jpg"
        val outFile = File(targetDir, fileName)
        runCatching {
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            var sample = 1
            val maxDim = 960
            while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                ?: return@runCatching null
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            bitmap.recycle()
            val folder = if (isCategory) "categories" else "products"
            "$folder/$fileName"
        }.getOrElse {
            outFile.delete()
            null
        }
    }

    fun resolveFile(relativePath: String?): File? {
        if (relativePath.isNullOrBlank()) return null
        val root = imagesRoot().canonicalFile
        val candidate = File(root, relativePath).canonicalFile
        // Guard against path traversal
        if (!candidate.path.startsWith(root.path + File.separator)) return null
        return candidate.takeIf { it.exists() && it.isFile }
    }

    fun deleteRelative(relativePath: String?) {
        resolveFile(relativePath)?.delete()
    }
}
