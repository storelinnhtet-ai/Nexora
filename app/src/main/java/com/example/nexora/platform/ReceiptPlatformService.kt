package com.example.nexora.platform

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.nexora.data.prefs.AppPreferences
import com.example.nexora.data.repo.SaleDetailBundle
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PairedPrinterDevice(
    val name: String,
    val address: String
)

/**
 * Pure-Kotlin ESC/POS raster bit-image encoder (GS v 0).
 * Converts any Canvas-rendered monochrome/grayscale receipt Bitmap into printer bytes,
 * guaranteeing pixel-perfect Burmese script rendering on thermal printers lacking Myanmar fonts.
 */
object EscPosRasterEncoder {
    fun encodeBitmap(bitmap: Bitmap, targetWidthPx: Int): ByteArray {
        val scaled = if (bitmap.width != targetWidthPx) {
            val h = ((bitmap.height.toLong() * targetWidthPx) / bitmap.width.toLong()).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, targetWidthPx, h, true)
        } else {
            bitmap
        }
        val width = scaled.width
        val height = scaled.height
        val widthBytes = (width + 7) / 8

        val out = ByteArrayOutputStream()
        // Initialize printer: ESC @
        out.write(byteArrayOf(0x1B, 0x40))
        // Raster bit image header: GS v 0 m xL xH yL yH
        out.write(byteArrayOf(0x1D, 0x76, 0x30, 0x00))
        out.write(widthBytes and 0xFF)
        out.write((widthBytes shr 8) and 0xFF)
        out.write(height and 0xFF)
        out.write((height shr 8) and 0xFF)

        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)

        for (y in 0 until height) {
            for (xByte in 0 until widthBytes) {
                var b = 0
                for (bit in 0..7) {
                    val x = xByte * 8 + bit
                    if (x < width) {
                        val color = pixels[y * width + x]
                        val r = Color.red(color)
                        val g = Color.green(color)
                        val bl = Color.blue(color)
                        val luminance = (r * 299 + g * 587 + bl * 114) / 1000
                        if (luminance < 160) {
                            b = b or (1 shl (7 - bit))
                        }
                    }
                }
                out.write(b)
            }
        }
        // Feed 4 lines & partial cut: ESC d 4, GS V 66 0
        out.write(byteArrayOf(0x1B, 0x64, 0x04, 0x1D, 0x56, 0x42, 0x00))
        if (scaled !== bitmap) scaled.recycle()
        return out.toByteArray()
    }
}

class ReceiptPlatformService(private val context: Context) {

    fun renderReceiptBitmap(
        bundle: SaleDetailBundle,
        prefs: AppPreferences,
        widthPx: Int = if (prefs.printerPaperWidthMm == 80) 576 else 384
    ): Bitmap {
        val pad = if (widthPx >= 576) 28 else 18
        val contentWidth = widthPx - pad * 2
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(bundle.sale.soldAtEpochMs))

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = if (widthPx >= 576) 30f else 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = if (widthPx >= 576) 22f else 18f
        }
        val boldPaint = TextPaint(bodyPaint).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val linePaint = Paint().apply {
            color = Color.BLACK
            strokeWidth = 2f
        }

        // Pre-measure height via helper layout pass
        val lines = mutableListOf<Triple<String, TextPaint, Layout.Alignment>>()
        lines.add(Triple(prefs.businessName, titlePaint, Layout.Alignment.ALIGN_CENTER))
        if (prefs.businessDescription.isNotBlank()) {
            lines.add(Triple(prefs.businessDescription, bodyPaint, Layout.Alignment.ALIGN_CENTER))
        }
        if (prefs.businessPhone.isNotBlank()) {
            lines.add(Triple("Tel: ${prefs.businessPhone}", bodyPaint, Layout.Alignment.ALIGN_CENTER))
        }
        lines.add(Triple("--------------------------------", bodyPaint, Layout.Alignment.ALIGN_CENTER))
        lines.add(Triple("Receipt: ${bundle.sale.receiptNo}", boldPaint, Layout.Alignment.ALIGN_NORMAL))
        lines.add(Triple("Date: $dateStr", bodyPaint, Layout.Alignment.ALIGN_NORMAL))
        bundle.sale.customerNameSnapshot?.let {
            lines.add(Triple("Customer: $it", bodyPaint, Layout.Alignment.ALIGN_NORMAL))
        }
        lines.add(Triple("--------------------------------", bodyPaint, Layout.Alignment.ALIGN_CENTER))

        bundle.items.forEach { item ->
            lines.add(Triple(item.productNameSnapshot, boldPaint, Layout.Alignment.ALIGN_NORMAL))
            val qtyStr = "${MoneyEngine.formatQty(item.qtyMilli)} ${item.unitNameSnapshot} x ${MoneyEngine.formatMoney(item.unitPriceSnapshotMinor)}"
            lines.add(Triple("$qtyStr  =  ${MoneyEngine.formatMoney(item.lineTotalMinor)}", bodyPaint, Layout.Alignment.ALIGN_OPPOSITE))
        }

        lines.add(Triple("--------------------------------", bodyPaint, Layout.Alignment.ALIGN_CENTER))
        lines.add(Triple("Subtotal: ${MoneyEngine.formatMoney(bundle.sale.subtotalMinor)}", bodyPaint, Layout.Alignment.ALIGN_OPPOSITE))
        if (bundle.sale.orderDiscountMinor > 0L) {
            lines.add(Triple("Discount: -${MoneyEngine.formatMoney(bundle.sale.orderDiscountMinor)}", bodyPaint, Layout.Alignment.ALIGN_OPPOSITE))
        }
        if (bundle.sale.taxMinor > 0L) {
            val taxLabel = if (bundle.sale.taxInclusive) "Tax (incl.)" else "Tax"
            lines.add(Triple("$taxLabel: ${MoneyEngine.formatMoney(bundle.sale.taxMinor)}", bodyPaint, Layout.Alignment.ALIGN_OPPOSITE))
        }
        lines.add(Triple("TOTAL: ${MoneyEngine.formatMoney(bundle.sale.totalMinor)}", boldPaint, Layout.Alignment.ALIGN_OPPOSITE))
        bundle.payments.forEach { p ->
            lines.add(Triple("${p.accountNameSnapshot}: ${MoneyEngine.formatMoney(p.amountMinor)}", bodyPaint, Layout.Alignment.ALIGN_OPPOSITE))
        }
        if (bundle.sale.dueMinor > 0L) {
            lines.add(Triple("Credit Due: ${MoneyEngine.formatMoney(bundle.sale.dueMinor)}", boldPaint, Layout.Alignment.ALIGN_OPPOSITE))
        }
        lines.add(Triple("--------------------------------", bodyPaint, Layout.Alignment.ALIGN_CENTER))
        if (prefs.receiptFooter.isNotBlank()) {
            lines.add(Triple(prefs.receiptFooter, bodyPaint, Layout.Alignment.ALIGN_CENTER))
        }

        val layouts = lines.map { (text, paint, align) ->
            // StaticLayout uses HarfBuzz shaping for accurate Burmese glyphs
            val layoutPaint = TextPaint(paint).apply { textAlign = Paint.Align.LEFT }
            StaticLayout.Builder.obtain(text, 0, text.length, layoutPaint, contentWidth)
                .setAlignment(align)
                .setLineSpacing(6f, 1.15f)
                .build()
        }

        val totalHeight = pad * 2 + layouts.sumOf { it.height + 6 } + 24
        val bitmap = Bitmap.createBitmap(widthPx, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        var y = pad.toFloat()
        for (layout in layouts) {
            canvas.save()
            canvas.translate(pad.toFloat(), y)
            layout.draw(canvas)
            canvas.restore()
            y += layout.height + 6f
        }
        canvas.drawLine(pad.toFloat(), y + 4f, (widthPx - pad).toFloat(), y + 4f, linePaint)
        return bitmap
    }

    suspend fun saveReceiptToGallery(bitmap: Bitmap, receiptNo: String): NexoraResult<Uri> =
        withContext(Dispatchers.IO) {
            try {
                val fileName = "NEXORA_${receiptNo.replace(Regex("[^A-Za-z0-9_-]"), "_")}.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NEXORA")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext NexoraResult.Failure(NexoraError.StorageError("Gallery insert failed"))
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                NexoraResult.Success(uri)
            } catch (e: Exception) {
                NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Save to gallery failed"))
            }
        }

    suspend fun shareReceiptImage(bitmap: Bitmap, receiptNo: String): NexoraResult<Intent> =
        withContext(Dispatchers.IO) {
            try {
                val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
                val file = File(dir, "receipt_${receiptNo.replace(Regex("[^A-Za-z0-9_-]"), "_")}.png")
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                NexoraResult.Success(Intent.createChooser(intent, receiptNo))
            } catch (e: Exception) {
                NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Share failed"))
            }
        }

    fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun listPairedPrinters(): List<PairedPrinterDevice> {
        if (!hasBluetoothPermission()) return emptyList()
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return emptyList()
        val adapter: BluetoothAdapter = manager.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices.orEmpty()
            .map { PairedPrinterDevice(name = it.name ?: it.address, address = it.address) }
            .sortedBy { it.name }
    }

    @SuppressLint("MissingPermission")
    suspend fun printBitmapBluetooth(
        address: String,
        bitmap: Bitmap,
        paperWidthMm: Int
    ): NexoraResult<Unit> = withContext(Dispatchers.IO) {
        if (address.isBlank()) {
            return@withContext NexoraResult.Failure(NexoraError.PrinterError("No printer selected"))
        }
        if (!hasBluetoothPermission()) {
            return@withContext NexoraResult.Failure(NexoraError.PrinterError("Bluetooth permission denied"))
        }
        val manager = context.getSystemService(BluetoothManager::class.java)
            ?: return@withContext NexoraResult.Failure(NexoraError.PrinterError("Bluetooth unavailable"))
        val adapter = manager.adapter
            ?: return@withContext NexoraResult.Failure(NexoraError.PrinterError("Bluetooth unavailable"))
        if (!adapter.isEnabled) {
            return@withContext NexoraResult.Failure(NexoraError.PrinterError("Bluetooth is turned off"))
        }

        val sppUuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        val widthPx = if (paperWidthMm == 80) 576 else 384
        val escPosBytes = EscPosRasterEncoder.encodeBitmap(bitmap, widthPx)

        runCatching {
            val device = adapter.getRemoteDevice(address)
            device.createRfcommSocketToServiceRecord(sppUuid).use { socket ->
                adapter.cancelDiscovery()
                socket.connect()
                socket.outputStream.use { os ->
                    // Chunk writes for stable BLE/SPP buffers
                    val chunkSize = 1024
                    var offset = 0
                    while (offset < escPosBytes.size) {
                        val end = minOf(offset + chunkSize, escPosBytes.size)
                        os.write(escPosBytes, offset, end - offset)
                        offset = end
                    }
                    os.flush()
                }
            }
            NexoraResult.Success(Unit)
        }.getOrElse {
            NexoraResult.Failure(NexoraError.PrinterError(it.message ?: "Bluetooth print failed"))
        }
    }
}
