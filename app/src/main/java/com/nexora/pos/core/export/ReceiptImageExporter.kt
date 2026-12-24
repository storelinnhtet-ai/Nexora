package com.nexora.pos.core.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptDocument
import com.nexora.pos.core.data.receipt.ReceiptTextFormatter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

object ReceiptFileNames {
    private val UNSAFE_REGEX = Regex("[^A-Za-z0-9_-]")

    fun buildSafeFileName(
        prefix: String,
        identifier: String,
        extension: String,
        isReprint: Boolean = false
    ): String {
        val safePrefix = UNSAFE_REGEX.replace(prefix.trim(), "_").trim('_').ifEmpty { "nexora" }
        val safeId = UNSAFE_REGEX.replace(identifier.trim(), "_").trim('_').ifEmpty { "doc" }
        val safeExt = UNSAFE_REGEX.replace(extension.trim().lowercase(), "").ifEmpty { "bin" }
        val suffix = if (isReprint) "_reprint" else ""
        return "${safePrefix}_${safeId}${suffix}.$safeExt"
    }
}

/**
 * High-resolution PNG receipt renderer and scoped-storage exporter.
 *
 * Uses Android's native [StaticLayout] text shaping so Burmese Unicode glyphs render cleanly
 * without requiring third-party font engines or network downloads.
 */
object ReceiptImageExporter {

    fun renderReceiptBitmap(
        doc: ReceiptDocument,
        paperWidthMm: Int = 58,
        isBurmese: Boolean = true,
        targetWidthPx: Int = if (paperWidthMm == 80) 1152 else 768
    ): Bitmap {
        val text = ReceiptTextFormatter.formatPlainText(doc, paperWidthMm, isBurmese)
        return renderTextBlockBitmap(text, targetWidthPx)
    }

    fun renderTextBlockBitmap(
        text: String,
        targetWidthPx: Int = 768
    ): Bitmap {
        val safeWidth = targetWidthPx.coerceAtLeast(200)
        val paddingPx = (safeWidth * 0.05f).toInt().coerceAtLeast(16)
        val contentWidth = safeWidth - paddingPx * 2
        val fontSizePx = if (safeWidth <= 400) 18f else if (safeWidth <= 600) 21f else 28f

        val paint = TextPaint().apply {
            isAntiAlias = true
            color = Color.BLACK
            textSize = fontSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }

        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(6f, 1.12f)
            .setIncludePad(true)
            .build()

        val totalHeight = (layout.height + paddingPx * 2).coerceAtLeast(120)
        val bitmap = Bitmap.createBitmap(safeWidth, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.save()
        canvas.translate(paddingPx.toFloat(), paddingPx.toFloat())
        layout.draw(canvas)
        canvas.restore()
        return bitmap
    }

    /** Saves a receipt PNG into app cache `receipts/` for safe FileProvider sharing. */
    fun savePngToCache(
        context: Context,
        doc: ReceiptDocument,
        paperWidthMm: Int = 58,
        isBurmese: Boolean = true
    ): NexoraResult<File> {
        val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
        val fileName = ReceiptFileNames.buildSafeFileName(
            prefix = "NEXORA_${doc.type.name}",
            identifier = doc.receiptNo,
            extension = "png",
            isReprint = doc.isReprint
        )
        val target = File(dir, fileName)
        val bitmap = renderReceiptBitmap(doc, paperWidthMm, isBurmese)
        return try {
            FileOutputStream(target).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    return NexoraResult.Failure(NexoraError.HardwareError(com.nexora.pos.core.common.HardwareDevice.STORAGE, "png_compress_failed"))
                }
                out.flush()
            }
            NexoraResult.Success(target)
        } catch (e: IOException) {
            runCatching { target.delete() }
            NexoraResult.Failure(NexoraError.HardwareError(com.nexora.pos.core.common.HardwareDevice.STORAGE, "png_write_failed:${e.message}"))
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Saves a receipt PNG to the user's Pictures/NEXORA directory using scoped-storage MediaStore.
     * Avoids broad storage permissions and cleans up pending entries on write failures.
     */
    fun savePngToMediaStore(
        context: Context,
        doc: ReceiptDocument,
        paperWidthMm: Int = 58,
        isBurmese: Boolean = true
    ): NexoraResult<Uri> {
        val resolver = context.contentResolver
        val fileName = ReceiptFileNames.buildSafeFileName(
            prefix = "NEXORA_${doc.type.name}",
            identifier = "${doc.receiptNo}_${doc.issuedAtEpochMs}",
            extension = "png",
            isReprint = doc.isReprint
        )
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NEXORA")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return NexoraResult.Failure(
                NexoraError.HardwareError(com.nexora.pos.core.common.HardwareDevice.STORAGE, "mediastore_insert_failed")
            )

        val bitmap = renderReceiptBitmap(doc, paperWidthMm, isBurmese)
        return try {
            val stream = resolver.openOutputStream(uri)
                ?: throw IOException("openOutputStream returned null")
            stream.use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("PNG compression failed")
                }
                out.flush()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            NexoraResult.Success(uri)
        } catch (e: IOException) {
            runCatching { resolver.delete(uri, null, null) }
            NexoraResult.Failure(
                NexoraError.HardwareError(com.nexora.pos.core.common.HardwareDevice.STORAGE, "mediastore_write_failed:${e.message}")
            )
        } finally {
            bitmap.recycle()
        }
    }
}
