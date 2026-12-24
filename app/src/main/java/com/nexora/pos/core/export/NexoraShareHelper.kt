package com.nexora.pos.core.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Safe Android Sharesheet helper using [FileProvider] content URIs.
 * Never exposes private `file://` file-system paths to external apps.
 */
object NexoraShareHelper {

    fun contentUriForCacheFile(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun buildShareFileIntent(
        context: Context,
        file: File,
        mimeType: String,
        chooserTitle: String
    ): Intent {
        val uri = contentUriForCacheFile(context, file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildSharePngIntent(context: Context, pngFile: File, title: String): Intent =
        buildShareFileIntent(context, pngFile, "image/png", title)

    fun buildSharePdfIntent(context: Context, pdfFile: File, title: String): Intent =
        buildShareFileIntent(context, pdfFile, "application/pdf", title)

    fun buildShareCsvIntent(context: Context, csvFile: File, title: String): Intent =
        buildShareFileIntent(context, csvFile, "text/csv", title)
}
