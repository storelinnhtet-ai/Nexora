package com.nexora.pos.core.printer

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin ESC/POS thermal command encoder.
 *
 * Burmese Unicode note:
 * Most low-cost Bluetooth Classic ESC/POS printers lack built-in Myanmar Unicode shaping/font ROMs.
 * Sending raw UTF-8 Myanmar bytes in TEXT mode silently corrupts glyphs on unsupported hardware.
 * Use [containsBurmese] to automatically select [encodeBitmapRaster] (GS v 0) so Android's
 * native HarfBuzz text shaper renders accurate Burmese glyphs onto a 1-bit thermal bitmap.
 */
object EscPosEncoder {

    val INIT = byteArrayOf(0x1B, 0x40)
    val ALIGN_LEFT = byteArrayOf(0x1B, 0x61, 0x00)
    val ALIGN_CENTER = byteArrayOf(0x1B, 0x61, 0x01)
    val ALIGN_RIGHT = byteArrayOf(0x1B, 0x61, 0x02)
    val BOLD_ON = byteArrayOf(0x1B, 0x45, 0x01)
    val BOLD_OFF = byteArrayOf(0x1B, 0x45, 0x00)
    val FEED_3_LINES = byteArrayOf(0x1B, 0x64, 0x03)
    val PARTIAL_CUT = byteArrayOf(0x1D, 0x56, 0x42, 0x00)

    /** Thermal printable dot width: 384 dots for 58mm, 576 dots for 80mm at 203 dpi. */
    fun dotWidthForPaper(paperWidthMm: Int): Int = if (paperWidthMm == 80) 576 else 384

    fun containsBurmese(text: String): Boolean = text.any { ch ->
        ch in '\u1000'..'\u109F' || ch in '\uAA60'..'\uAA7F' || ch in '\uA9E0'..'\uA9FF'
    }

    /** Encodes a plain ASCII-safe receipt string with optional bold title and paper cut. */
    fun encodePlainText(text: String, cutPaper: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(INIT)
        out.write(ALIGN_LEFT)
        out.write(text.toByteArray(StandardCharsets.UTF_8))
        out.write('\n'.code)
        out.write(FEED_3_LINES)
        if (cutPaper) out.write(PARTIAL_CUT)
        return out.toByteArray()
    }

    /**
     * Encodes an Android [Bitmap] into ESC/POS GS v 0 monochrome raster bands.
     * Chunked into [maxBandHeight] pixel bands to prevent buffer overflow on low-RAM printers.
     */
    fun encodeBitmapRaster(
        bitmap: Bitmap,
        density: Int = 3,
        maxBandHeight: Int = 128,
        cutPaper: Boolean = false
    ): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        require(width > 0 && height > 0) { "Bitmap dimensions must be positive" }

        // Threshold adjusted conservatively by user density setting (1 = lighter, 5 = darker)
        val threshold = when (density.coerceIn(1, 5)) {
            1 -> 110
            2 -> 135
            3 -> 160
            4 -> 185
            else -> 210
        }

        val widthBytes = (width + 7) / 8
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val out = ByteArrayOutputStream()
        out.write(INIT)
        out.write(ALIGN_CENTER)

        var yStart = 0
        while (yStart < height) {
            val bandHeight = minOf(maxBandHeight, height - yStart)
            out.write(
                byteArrayOf(
                    0x1D, 0x76, 0x30, 0x00,
                    (widthBytes and 0xFF).toByte(),
                    ((widthBytes shr 8) and 0xFF).toByte(),
                    (bandHeight and 0xFF).toByte(),
                    ((bandHeight shr 8) and 0xFF).toByte()
                )
            )
            for (y in yStart until (yStart + bandHeight)) {
                val rowOffset = y * width
                for (xb in 0 until widthBytes) {
                    var b = 0
                    for (bit in 0..7) {
                        val x = xb * 8 + bit
                        if (x < width) {
                            val color = pixels[rowOffset + x]
                            val alpha = Color.alpha(color)
                            val lum = if (alpha < 128) {
                                255
                            } else {
                                (299 * Color.red(color) + 587 * Color.green(color) + 114 * Color.blue(color)) / 1000
                            }
                            if (lum < threshold) {
                                b = b or (1 shl (7 - bit))
                            }
                        }
                    }
                    out.write(b)
                }
            }
            yStart += bandHeight
        }

        out.write(FEED_3_LINES)
        if (cutPaper) out.write(PARTIAL_CUT)
        return out.toByteArray()
    }
}
