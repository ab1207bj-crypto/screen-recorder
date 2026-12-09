package id.abipraya.ardrecorder

import java.util.Locale

/**
 * Pemberi tanda baca sederhana untuk hasil pengenalan suara.
 * - Bila pengenal suara sudah memberi tanda baca, dipertahankan (hanya dirapikan).
 * - Bila belum, ditambahkan lewat aturan: perintah suara, kata tanya, kata sambung, huruf kapital.
 * Ini heuristik, bukan pemahaman bahasa: hasilnya bagus untuk kalimat umum, bukan jaminan 100%.
 */
object Punctuator {

    private val idQuestionStart = setOf(
        "apa", "apakah", "siapa", "siapakah", "kapan", "kapankah", "dimana", "mengapa", "kenapa",
        "bagaimana", "gimana", "berapa", "mana", "bisakah", "bolehkah", "adakah", "haruskah",
        "maukah", "bukankah", "kok", "darimana", "kemana", "yang mana"
    )
    private val enQuestionStart = setOf(
        "what", "who", "whom", "whose", "when", "where", "why", "how", "which", "is", "are", "was",
        "were", "do", "does", "did", "can", "could", "will", "would", "should", "shall", "may", "have", "has"
    )
    private val idCommaBefore = listOf("tetapi", "tapi", "namun", "sedangkan", "melainkan", "padahal")
    private val idCommaAfterStart = listOf(
        "namun", "selain itu", "oleh karena itu", "oleh sebab itu", "dengan demikian", "jadi", "kemudian",
        "akhirnya", "sebaliknya", "misalnya", "contohnya", "pertama", "kedua", "ketiga", "selanjutnya",
        "sementara itu", "meskipun demikian", "terima kasih", "halo", "hai", "oke"
    )
    private val enCommaBefore = listOf("but", "however", "although", "whereas")
    private val enCommaAfterStart = listOf(
        "however", "therefore", "moreover", "finally", "first", "second", "third", "also", "so", "well",
        "yes", "no", "thanks", "hello", "hi", "okay"
    )

    // Perintah suara -> tanda. Frasa panjang dicek lebih dulu.
    private val commands = listOf(
        "tanda tanya" to "?", "tanda seru" to "!", "titik dua" to ":", "titik koma" to ";",
        "buka kurung" to "(", "tutup kurung" to ")", "buka kutip" to "\"", "tutup kutip" to "\"",
        "baris baru" to "\n", "paragraf baru" to "\n\n",
        "question mark" to "?", "exclamation mark" to "!", "exclamation point" to "!",
        "semicolon" to ";", "colon" to ":", "new line" to "\n", "new paragraph" to "\n\n"
    )

    fun format(raw: String, lang: String): String {
        var t = raw.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return t
        val en = lang.lowercase(Locale.ROOT).startsWith("en")
        val id = lang.lowercase(Locale.ROOT).let { it.startsWith("id") || it.startsWith("in") || it.startsWith("ms") }

        t = applyCommands(t, id)

        val hasPunct = t.any { it in ".,?!;:" }
        if (!hasPunct) {
            if (id) t = addCommas(t, idCommaBefore, idCommaAfterStart)
            else if (en) t = addCommas(t, enCommaBefore, enCommaAfterStart)
        }
        t = tidy(t)
        // Tanda akhir kalimat
        if (t.isNotEmpty() && t.last() !in ".?!\n\"):") {
            val q = when {
                id -> isQuestionId(t)
                en -> isQuestionEn(t)
                else -> false
            }
            t += if (q) "?" else "."
        }
        t = capitalize(t)
        if (en) t = t.replace(Regex("\\bi\\b"), "I")
        return t
    }

    private fun applyCommands(text: String, id: Boolean): String {
        var t = " $text "
        for ((phrase, sym) in commands) {
            t = Regex("\\s$phrase(?=\\s|$)", RegexOption.IGNORE_CASE).replace(t) { sym.let { s -> if (s == "(" || s == "\"") " $s" else s } }
        }
        // "koma" di tengah kalimat -> koma; "titik" hanya di akhir -> titik
        if (id) {
            t = Regex("\\skoma(?=\\s)", RegexOption.IGNORE_CASE).replace(t, ",")
            t = Regex("\\stitik\\s*$", RegexOption.IGNORE_CASE).replace(t, ".")
        } else {
            t = Regex("\\scomma(?=\\s)", RegexOption.IGNORE_CASE).replace(t, ",")
            t = Regex("\\s(period|full stop)\\s*$", RegexOption.IGNORE_CASE).replace(t, ".")
        }
        return t.trim()
    }

    private fun addCommas(text: String, before: List<String>, afterStart: List<String>): String {
        var t = text
        val words = t.split(" ")
        if (words.size >= 6) {
            for (w in before) {
                t = Regex("(?<=\\S) (?=$w\\b)", RegexOption.IGNORE_CASE).replace(t, ", ")
            }
        }
        val lower = t.lowercase(Locale.ROOT)
        for (p in afterStart.sortedByDescending { it.length }) {
            if (lower.startsWith("$p ") && t.length > p.length + 2 && t.split(" ").size >= 4) {
                t = t.substring(0, p.length) + "," + t.substring(p.length)
                break
            }
        }
        return t
    }

    /** Rapikan spasi di sekitar tanda baca. */
    private fun tidy(text: String): String {
        var t = text
        t = t.replace(Regex("\\s+([,.;:?!)])"), "$1")
        t = t.replace(Regex("([,;:?!.])(?=[\\p{L}\\d])"), "$1 ")
        t = t.replace(Regex("\\( +"), "(")
        t = t.replace(Regex(" *\n *"), "\n")
        t = t.replace(Regex(" {2,}"), " ")
        return t.trim()
    }

    private fun isQuestionId(t: String): Boolean {
        val words = t.lowercase(Locale.ROOT).replace(Regex("[,.;:]"), "").split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        if (words[0] in idQuestionStart) return true
        if (words.size >= 2 && "${words[0]} ${words[1]}" in idQuestionStart) return true
        if (words.last().endsWith("kah")) return true
        if (words.size <= 6 && words.last() in setOf("apa", "siapa", "mana", "kapan", "berapa", "bukan", "kan")) return true
        return false
    }

    private fun isQuestionEn(t: String): Boolean {
        val w = t.lowercase(Locale.ROOT).replace(Regex("[,.;:]"), "").split(" ").firstOrNull().orEmpty()
        return w in enQuestionStart
    }

    private fun capitalize(text: String): String {
        val sb = StringBuilder(text.length)
        var cap = true
        for (ch in text) {
            if (cap && ch.isLetter()) { sb.append(ch.uppercaseChar()); cap = false }
            else {
                sb.append(ch)
                if (ch == '.' || ch == '?' || ch == '!' || ch == '\n') cap = true
                else if (ch.isLetterOrDigit()) cap = false
            }
        }
        return sb.toString()
    }
}
