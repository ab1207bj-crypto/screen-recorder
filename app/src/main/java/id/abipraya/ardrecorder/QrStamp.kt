package id.abipraya.ardrecorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Menempelkan QR code (Nama + Instansi) dan keterangan kecil di pojok kanan bawah halaman. */
object QrStamp {

    fun draw(bmp: Bitmap, name: String, org: String) {
        val lines = listOf(name, org).filter { it.isNotBlank() }
        if (lines.isEmpty() || !bmp.isMutable) return
        val payload = buildString {
            if (name.isNotBlank()) append("Nama: ").append(name)
            if (org.isNotBlank()) { if (isNotEmpty()) append('\n'); append("Instansi: ").append(org) }
        }
        val matrix = QRCodeWriter().encode(
            payload, BarcodeFormat.QR_CODE, 1, 1,
            mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 0,
                EncodeHintType.ERROR_CORRECTION_LEVEL to ErrorCorrectionLevel.M
            )
        )
        val canvas = Canvas(bmp)
        val shortSide = minOf(bmp.width, bmp.height).toFloat()
        val qr = (shortSide * 0.15f).coerceIn(96f, 420f)
        val pad = qr * 0.08f
        val margin = shortSide * 0.025f
        val box = qr + 2 * pad
        val right = bmp.width - margin
        val bottom = bmp.height - margin
        val left = right - box
        val top = bottom - box

        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(240, 255, 255, 255) }
        canvas.drawRoundRect(RectF(left, top, right, bottom), pad, pad, white)

        val black = Paint().apply { color = Color.BLACK; isAntiAlias = false }
        val n = matrix.width
        val cell = qr / n
        for (y in 0 until n) for (x in 0 until n) {
            if (matrix.get(x, y)) {
                canvas.drawRect(
                    left + pad + x * cell, top + pad + y * cell,
                    left + pad + (x + 1) * cell + 0.5f, top + pad + (y + 1) * cell + 0.5f, black
                )
            }
        }

        // Keterangan teks di kiri QR
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = qr * 0.14f }
        val maxW = bmp.width * 0.42f
        val fitted = lines.map { fit(it, text, maxW) }
        val lineH = text.textSize * 1.25f
        val tpad = text.textSize * 0.5f
        val w = fitted.maxOf { text.measureText(it) } + 2 * tpad
        val h = lineH * fitted.size + tpad
        val cr = left - margin * 0.5f
        val cl = cr - w
        val cb = bottom
        val ct = cb - h
        canvas.drawRoundRect(RectF(cl, ct, cr, cb), tpad, tpad, white)
        fitted.forEachIndexed { i, t ->
            canvas.drawText(t, cl + tpad, ct + tpad * 0.6f + lineH * (i + 1) - text.textSize * 0.25f, text)
        }
    }

    private fun fit(t: String, p: Paint, maxW: Float): String {
        if (p.measureText(t) <= maxW) return t
        var s = t
        while (s.length > 1 && p.measureText("$s…") > maxW) s = s.dropLast(1)
        return "$s…"
    }
}
