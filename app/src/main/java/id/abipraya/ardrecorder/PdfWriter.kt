package id.abipraya.ardrecorder

import java.io.OutputStream
import java.util.Locale

/** Penulis PDF minimal: tiap halaman = satu gambar JPEG (kualitas/ukuran dikendalikan penuh). */
object PdfWriter {

    class Page(val jpeg: ByteArray, val width: Int, val height: Int)

    private class Counter(val out: OutputStream) {
        var pos = 0L
        fun w(s: String) = w(s.toByteArray(Charsets.ISO_8859_1))
        fun w(b: ByteArray) { out.write(b); pos += b.size }
    }

    fun write(pages: List<Page>, out: OutputStream) {
        val c = Counter(out)
        val n = pages.size
        val offsets = LongArray(3 + 3 * n)   // indeks = nomor objek
        fun f(v: Double) = String.format(Locale.US, "%.2f", v)

        c.w("%PDF-1.4\n")
        offsets[1] = c.pos
        c.w("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        offsets[2] = c.pos
        val kids = (0 until n).joinToString(" ") { "${5 + 3 * it} 0 R" }
        c.w("2 0 obj\n<< /Type /Pages /Count $n /Kids [$kids] >>\nendobj\n")

        pages.forEachIndexed { i, p ->
            val img = 3 + 3 * i
            val cont = 4 + 3 * i
            val pg = 5 + 3 * i
            val pw = if (p.width >= p.height) 841.89 else 595.28
            val ph = pw * p.height / p.width

            offsets[img] = c.pos
            c.w("$img 0 obj\n<< /Type /XObject /Subtype /Image /Width ${p.width} /Height ${p.height} " +
                    "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${p.jpeg.size} >>\nstream\n")
            c.w(p.jpeg)
            c.w("\nendstream\nendobj\n")

            val content = "q ${f(pw)} 0 0 ${f(ph)} 0 0 cm /Im0 Do Q"
            offsets[cont] = c.pos
            c.w("$cont 0 obj\n<< /Length ${content.length} >>\nstream\n$content\nendstream\nendobj\n")

            offsets[pg] = c.pos
            c.w("$pg 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${f(pw)} ${f(ph)}] " +
                    "/Resources << /XObject << /Im0 $img 0 R >> >> /Contents $cont 0 R >>\nendobj\n")
        }

        val xref = c.pos
        val total = 3 + 3 * n
        c.w("xref\n0 $total\n0000000000 65535 f \n")
        for (i in 1 until total) c.w(String.format(Locale.US, "%010d 00000 n \n", offsets[i]))
        c.w("trailer\n<< /Size $total /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }
}
