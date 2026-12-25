package dev.opencoms.phone

import java.math.BigDecimal
import java.text.Normalizer

/**
 * The pronunciation list: "word<TAB>sounds" lines sorted by UTF-8 bytes (scripts/kokoro-dictionary.py).
 * Searched where it lies, because 180,000 strings in a map would cost ten times the memory.
 */
class SoundList(private val data: ByteArray) {
    fun find(word: String): String? {
        val key = (word + "\t").toByteArray()
        var lo = 0
        var hi = data.size
        while (lo < hi) {
            var start = (lo + hi) ushr 1
            while (start > lo && data[start - 1] != NEWLINE) start--
            var end = start
            while (end < data.size && data[end] != NEWLINE) end++
            val order = compare(start, end, key)
            when {
                order == 0 -> return String(data, start + key.size, end - start - key.size)
                order < 0 -> lo = end + 1
                else -> hi = start
            }
        }
        return null
    }

    /** 0 when the line starts with [key]. */
    private fun compare(start: Int, end: Int, key: ByteArray): Int {
        for (i in key.indices) {
            if (start + i >= end) return -1
            val d = (data[start + i].toInt() and 0xff) - (key[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return 0
    }

    private companion object { const val NEWLINE = '\n'.code.toByte() }
}

/**
 * English text to the sounds Kokoro knows. Follows the word rules of hexgrad/misaki (Apache-2.0), the
 * converter Kokoro was trained with, without its language model: words that sound different by meaning
 * get their usual reading, and unknown words are spelled out by rule.
 */
class KokoroText(private val list: SoundList) {

    /** One string of sounds per piece of audio, short ones first so that speech starts soon. */
    fun pieces(text: String): List<String> =
        cut(clean(text)).map(::sounds).flatMap(::fit).filter { s -> s.any { it.isLetter() } }

    fun sounds(text: String): String {
        val words = TOKEN.findAll(spellOut(text)).map { it.value }.toList()
        val out = arrayOfNulls<String>(words.size)
        // Backwards, because "the" and "to" depend on the sound that follows.
        var next: String? = null
        for (i in words.indices.reversed()) {
            val w = words[i]
            if (w[0] in MARKS) {
                out[i] = w.substring(0, 1)
                next = null
                continue
            }
            val s = inContext(w, words.getOrNull(i - 1)?.lowercase(), words.getOrNull(i + 1)?.lowercase(), next) ?: word(w)
            out[i] = s
            if (s.isNotEmpty()) next = s
        }
        val result = StringBuilder()
        for (i in words.indices) {
            val s = out[i].orEmpty()
            if (s.isEmpty()) continue
            if (result.isNotEmpty() && s[0] !in CLOSING && result.last() != '(') result.append(' ')
            result.append(s)
        }
        return result.toString()
    }

    private fun inContext(w: String, before: String?, after: String?, next: String?): String? {
        val vowelNext = next?.firstOrNull { it !in STRESS }?.let { it in VOWELS }
        return when (w.lowercase()) {
            "a" -> if (w == "A" && before != null) null else "ɐ"
            "an" -> "ɐn"
            "i" -> "ˌI"
            "the" -> if (vowelNext == true) "ði" else "ðə"
            "to" -> when (vowelNext) { null -> "tu"; true -> "tʊ"; false -> "tə" }
            "used" -> if (after == "to") "jˈust" else null
            "use" -> if (before in ARTICLES) "jˈus" else null
            "live" -> if (before in BEFORE_VERB) "lˈɪv" else null
            "read" -> if (before in HELPERS) "ɹˈɛd" else null
            "close" -> if (before in BEFORE_VERB || before == null) "klˈOz" else null
            "record" -> if (before in BEFORE_VERB) "ɹəkˈɔɹd" else null
            else -> null
        }
    }

    internal fun word(raw: String): String {
        val w = raw.trim('\'')
        if (w.isEmpty()) return ""
        // Unlike "us" and "it".
        if (w == "US" || w == "IT") return letters(w)
        OWN[w.lowercase()]?.let { return it }
        if (w.length == 1) return list.find(w.uppercase()) ?: ""
        list.find(w)?.let { return it }
        val lower = w.lowercase()
        val caps = w.count { it.isUpperCase() }
        if (caps < w.length && w.drop(1).any { it.isUpperCase() }) {
            // ChatGPT, GitHub, PDFs: every part by itself.
            val parts = PART.findAll(w).map { it.value }.toList()
            if (parts.size > 1) return joined(parts.map { if (it == "s") "z" else word(it) })
        }
        if (caps == w.length && w.length <= 5 && (w.length <= 3 || known(lower) == null)) return letters(w)
        known(lower)?.let { return it }
        return compound(lower) ?: byRule(lower)
    }

    private fun known(w: String): String? = look(w) ?: withS(w) ?: withEd(w) ?: withIng(w)

    private fun look(w: String): String? = OWN[w] ?: list.find(w) ?: list.find(w.replaceFirstChar { it.uppercase() })

    private fun withS(w: String): String? {
        if (w.length < 3 || !w.endsWith("s")) return null
        val stem = (if (!w.endsWith("ss")) look(w.dropLast(1).trimEnd('\'')) else null)
            ?: (if (w.length > 4 && w.endsWith("ies")) look(w.dropLast(3) + "y") else null)
            ?: (if (w.length > 4 && w.endsWith("es")) look(w.dropLast(2)) else null)
            ?: return null
        return stem + when (stem.last()) { in "ptkfθ" -> "s"; in "szʃʒʧʤ" -> "ᵻz"; else -> "z" }
    }

    private fun withEd(w: String): String? {
        if (w.length < 4 || !w.endsWith("d") || w.endsWith("dd")) return null
        val stem = look(w.dropLast(1))
            ?: (if (w.length > 4 && w.endsWith("ed") && !w.endsWith("eed")) look(w.dropLast(2)) ?: undoubled(w.dropLast(2)) else null)
            ?: (if (w.length > 4 && w.endsWith("ied")) look(w.dropLast(3) + "y") else null)
            ?: return null
        return when {
            stem.last() in "pkfθʃsʧ" -> stem + "t"
            stem.last() == 'd' -> stem + "ᵻd"
            stem.last() != 't' -> stem + "d"
            stem.length > 1 && stem[stem.length - 2] in FLAPS -> stem.dropLast(1) + "ɾᵻd"
            else -> stem + "ᵻd"
        }
    }

    private fun withIng(w: String): String? {
        if (w.length < 5 || !w.endsWith("ing")) return null
        val base = w.dropLast(3)
        val stem = look(base).takeIf { w.length > 5 } ?: look(base + "e") ?: undoubled(base) ?: return null
        return if (stem.length > 1 && stem.last() == 't' && stem[stem.length - 2] in FLAPS) stem.dropLast(1) + "ɾɪŋ" else stem + "ɪŋ"
    }

    private fun undoubled(w: String): String? =
        if (w.length > 3 && w[w.length - 1] == w[w.length - 2]) look(w.dropLast(1)) else null

    /** "voicemail" is two known words. The longest first half wins; short scraps would match anything. */
    private fun compound(w: String): String? {
        for (at in w.length - 3 downTo 3) {
            val a = look(w.take(at)) ?: continue
            val b = known(w.drop(at)) ?: continue
            return joined(listOf(a, b))
        }
        return null
    }

    private fun joined(parts: List<String>): String =
        parts.filter { it.isNotEmpty() }.mapIndexed { i, p -> if (i == 0) p else p.replace('ˈ', 'ˌ') }.joinToString("")

    /** U S B, with the weight on the last letter. */
    private fun letters(w: String): String {
        val each = w.uppercase().mapNotNull { list.find(it.toString()) }
        return each.mapIndexed { i, s -> if (i == each.lastIndex) s else s.replace('ˈ', 'ˌ') }.joinToString("")
    }

    /** Last resort for names and made-up words. */
    internal fun byRule(w: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < w.length) {
            val rest = w.substring(i)
            val rule = RULES.first { (from, _, where) ->
                rest.startsWith(from) && when (where) {
                    START -> i == 0
                    END -> rest.length == from.length
                    // "make": a vowel, one consonant, and a silent e.
                    LONG -> rest.length == from.length + 2 && rest[from.length] !in "aeiouwxy" && rest.endsWith("e")
                    INNER -> i > 0
                    else -> true
                }
            }
            out.append(rule.second)
            i += rule.first.length
            // The second of two equal consonants is silent.
            if (rule.first.length == 1 && i < w.length && w[i] == w[i - 1] && w[i] !in "aeiou") i++
        }
        val s = out.toString()
        val vowel = s.indexOfFirst { it in VOWELS }
        return if (vowel < 0) letters(w) else s.substring(0, vowel) + "ˈ" + s.substring(vowel)
    }

    companion object {
        /** Kokoro takes 510 sounds at once. */
        const val MOST = 500

        const val VOWELS = "AIOQWYaiuæɑɒɔəɛɜɪʊʌᵻɐ"
        private const val STRESS = "ˈˌ"
        private const val FLAPS = "AIOWYiuæɑəɛɪɹʊʌ"
        private const val MARKS = ";:,.!?—…()"
        private const val CLOSING = ";:,.!?…)"
        private const val START = 1
        private const val END = 2
        private const val LONG = 3
        private const val INNER = 4

        private val TOKEN = Regex("[A-Za-z]+(?:'[A-Za-z]+)*'?|[;:,.!?—…()]+")
        private val PART = Regex("[A-Z]{2,}(?=[A-Z][a-z]{2})|[A-Z]{2,}|[A-Z]?[a-z]+|[A-Z]")

        private val ARTICLES = setOf("the", "a", "no", "of", "in", "its", "their", "any", "much")
        private val BEFORE_VERB = setOf("to", "i", "we", "you", "they", "will", "can", "would", "could", "should", "who", "don't", "can't", "please", "and")
        private val HELPERS = setOf("have", "has", "had", "was", "were", "is", "are", "be", "been", "i've", "you've", "we've", "already", "just")

        /** Names this app says a lot, and that the list lacks or gets wrong. */
        private val OWN = mapOf(
            "ai" to "ˌAˈI", "opencoms" to "ˈOpᵊnkˌɑmz", "openclaw" to "ˈOpᵊnklˌɔ", "kokoro" to "kəkˈɔɹO", "wifi" to "wˈIfˌI",
            "github" to "ɡˈɪthˌʌb", "vs" to "vˈɜɹsəs", "app" to "ˈæp", "apps" to "ˈæps", "ok" to "ˌOkˈA", "gemini" to "ʤˈɛmənˌI",
            "grok" to "ɡɹˈɑk", "copilot" to "kˈOpˌIlət", "codex" to "kˈOdˌɛks", "todo" to "tədˈu", "json" to "ʤˈAsᵊn", "readme" to "ɹˈidmi", "nguyen" to "wˈɪn", "kubernetes" to "kˌubəɹnˈɛɾiz",
            "url" to "jˌuˌɑɹˈɛl", "urls" to "jˌuˌɑɹˈɛlz",
        )

        private val RULES: List<Triple<String, String, Int>> = listOf(
            Triple("kn", "n", START), Triple("wr", "ɹ", START), Triple("ps", "s", START), Triple("x", "z", START), Triple("mc", "mək", START),
            Triple("tion", "ʃən", 0), Triple("sion", "ʒən", 0), Triple("cious", "ʃəs", 0), Triple("ture", "ʧəɹ", END), Triple("ight", "It", 0),
            Triple("ough", "O", 0), Triple("augh", "ɔ", 0), Triple("eigh", "A", 0), Triple("igh", "I", 0),
            Triple("tch", "ʧ", 0), Triple("sch", "sk", 0), Triple("dge", "ʤ", 0), Triple("que", "k", END),
            Triple("ear", "ɪɹ", 0), Triple("air", "ɛɹ", 0), Triple("are", "ɛɹ", END), Triple("ire", "Iəɹ", END), Triple("ore", "ɔɹ", END),
            Triple("ers", "əɹz", END), Triple("er", "əɹ", 0), Triple("ir", "ɜɹ", 0), Triple("ur", "ɜɹ", 0), Triple("ar", "ɑɹ", 0), Triple("or", "ɔɹ", 0),
            Triple("ch", "ʧ", 0), Triple("sh", "ʃ", 0), Triple("th", "θ", 0), Triple("ph", "f", 0), Triple("wh", "w", 0), Triple("ck", "k", 0),
            Triple("ng", "ŋ", END), Triple("nk", "ŋk", 0), Triple("qu", "kw", 0), Triple("gh", "ɡ", 0), Triple("mb", "m", END),
            Triple("ee", "i", 0), Triple("ea", "i", 0), Triple("oo", "u", 0), Triple("ou", "W", 0), Triple("ow", "O", END), Triple("ow", "W", 0),
            Triple("oa", "O", 0), Triple("oi", "Y", 0), Triple("oy", "Y", 0), Triple("ai", "A", 0), Triple("ay", "A", 0), Triple("ei", "A", 0),
            Triple("ey", "i", END), Triple("au", "ɔ", 0), Triple("aw", "ɔ", 0), Triple("ew", "u", 0), Triple("eu", "ju", 0), Triple("ue", "u", END),
            Triple("ie", "i", 0), Triple("ia", "iə", 0), Triple("io", "iO", 0),
            Triple("le", "ᵊl", END), Triple("es", "z", END), Triple("e", "", END),
            Triple("a", "A", LONG), Triple("e", "i", LONG), Triple("i", "I", LONG), Triple("o", "O", LONG), Triple("u", "u", LONG),
            Triple("a", "ə", END), Triple("i", "i", END), Triple("o", "O", END), Triple("u", "u", END), Triple("y", "i", END),
            Triple("ce", "s", END), Triple("ce", "sɛ", 0), Triple("ci", "sɪ", 0), Triple("cy", "si", 0), Triple("ge", "ʤ", END), Triple("ge", "ʤɛ", 0),
            Triple("a", "æ", 0), Triple("e", "ɛ", 0), Triple("i", "ɪ", 0), Triple("o", "ɑ", 0), Triple("u", "ʌ", 0),
            Triple("y", "ɪ", INNER), Triple("y", "j", 0), Triple("b", "b", 0), Triple("c", "k", 0), Triple("d", "d", 0), Triple("f", "f", 0),
            Triple("g", "ɡ", 0), Triple("h", "h", 0), Triple("j", "ʤ", 0), Triple("k", "k", 0), Triple("l", "l", 0), Triple("m", "m", 0),
            Triple("n", "n", 0), Triple("p", "p", 0), Triple("q", "k", 0), Triple("r", "ɹ", 0), Triple("s", "s", 0), Triple("t", "t", 0),
            Triple("v", "v", 0), Triple("w", "w", 0), Triple("x", "ks", 0), Triple("z", "z", 0), Triple("'", "", 0),
        )

        /** Kokoro's numbers for the sounds used here (config.json of hexgrad/Kokoro-82M). */
        private val IDS: Map<Char, Long> = mapOf(
            ';' to 1, ':' to 2, ',' to 3, '.' to 4, '!' to 5, '?' to 6, '—' to 9, '…' to 10, '(' to 12, ')' to 13, ' ' to 16,
            'A' to 24, 'I' to 25, 'O' to 31, 'Q' to 33, 'W' to 39, 'Y' to 41, 'ᵊ' to 42, 'a' to 43, 'b' to 44, 'd' to 46, 'e' to 47,
            'f' to 48, 'h' to 50, 'i' to 51, 'j' to 52, 'k' to 53, 'l' to 54, 'm' to 55, 'n' to 56, 'o' to 57, 'p' to 58, 's' to 61,
            't' to 62, 'u' to 63, 'v' to 64, 'w' to 65, 'z' to 68, 'ɑ' to 69, 'ɐ' to 70, 'ɒ' to 71, 'æ' to 72, 'ɔ' to 76, 'ð' to 81,
            'ʤ' to 82, 'ə' to 83, 'ɛ' to 86, 'ɜ' to 87, 'ɡ' to 92, 'ɪ' to 102, 'ŋ' to 112, 'θ' to 119, 'ɹ' to 123, 'ɾ' to 125,
            'ʃ' to 131, 'ʧ' to 133, 'ʊ' to 135, 'ʌ' to 138, 'ʒ' to 147, 'ʔ' to 148, 'ˈ' to 156, 'ˌ' to 157, 'ː' to 158, 'ᵻ' to 177,
        ).mapValues { it.value.toLong() }

        /** Numbers for the model, without the zero it wants at both ends. */
        fun ids(sounds: String): LongArray = sounds.mapNotNull { IDS[it] }.toLongArray()

        /** Kokoro reads English here. Better the phone's own voice than another language read as if it were English. */
        fun canRead(text: String): Boolean {
            val letters = text.filter { it.isLetter() }
            val latin = letters.count { it.code < 0x250 }
            if (latin < letters.length * 0.8) return false
            // One café doesn't make it French.
            if (letters.count { it.code in 0xC0..0x24F } > maxOf(2.0, letters.length * 0.04)) return false
            // Plenty of German or Spanish has no accents at all, but no language gets by without its small words.
            val words = Regex("\\p{L}+").findAll(text.lowercase()).map { it.value }.toList()
            val foreign = words.count { it in FOREIGN }
            return foreign < 2 || foreign <= words.count { it in ENGLISH }
        }

        private val ENGLISH = "the a an and or of to in is it you your i for on that this with was are be have has not at by from we they he she".split(' ').toSet()

        /** Small words of German, French, Spanish, Italian, Portuguese and Dutch. Left out: English words, and parts of names like Los Angeles. */
        private val FOREIGN = (
            "der das und ich nicht ist ein eine zu mit auf wir sie dein deine dem " +
                "les des une je vous nous que qui dans votre ce pas " +
                "es una para su sus pero yo muy " +
                "il che di sono della gli ho hai non " +
                "em uma isso você não seu sua foi " +
                "het een niet ik dat voor zijn naar maar"
            ).split(' ').toSet()

        // ------------------------------------------------ writing to words

        internal fun clean(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('‘', '\'').replace('’', '\'')
            .replace(Regex("(?:https?://|www\\.)\\S+"), " link ")
            .replace(Regex("(?m)^\\s*[-*•]\\s+"), "\n")
            .replace(Regex("\\s[-–—]+\\s|—|--+"), " — ")
            .replace("...", "…")
            .replace(Regex("[ \\t]*\\n+[ \\t]*"), "\n")
            .replace(Regex("[ \\t]+"), " ")
            .trim()

        private val UNITS = mapOf(
            "km" to "kilometers", "kg" to "kilograms", "cm" to "centimeters", "mm" to "millimeters", "ms" to "milliseconds", "kb" to "kilobytes",
            "mb" to "megabytes", "gb" to "gigabytes", "tb" to "terabytes", "mph" to "miles per hour", "lbs" to "pounds", "ft" to "feet", "min" to "minutes",
            "hrs" to "hours",
        )
        private const val NUM = "(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?"

        /** Numbers, money, times and signs as words. */
        internal fun spellOut(text: String): String = text
            .replace(Regex("\\b(Mr|Mrs|Ms|Dr|St|Prof)\\.")) { TITLES.getValue(it.groupValues[1]) }
            .replace(Regex("\\b(Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sept?|Oct|Nov|Dec)\\b\\.?(?=\\s\\d)")) { MONTHS.getValue(it.groupValues[1].take(3)) }
            .replace(Regex("\\be\\.g\\.,?", RegexOption.IGNORE_CASE), "for example,").replace(Regex("\\bi\\.e\\.,?", RegexOption.IGNORE_CASE), "that is,")
            .replace(Regex("\\betc\\."), "et cetera.")
            .replace(Regex("\\b((?:[A-Za-z]\\.){2,})")) { it.value.replace(".", "").uppercase() + " " }
            .replace(Regex("(?<=\\d)\\s?([AaPp])\\.?[Mm]\\b")) { " ${it.groupValues[1].uppercase()} M" }
            .replace(Regex("([$£€])\\s?($NUM)(?:\\s?(thousand|million|billion|trillion|[kKMB])\\b)?")) { money(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
            .replace(Regex("\\b(\\d{1,2}):(\\d{2})(?::\\d{2})?\\b(\\s[AP] M\\b)?")) { m ->
                val (h, min) = m.groupValues[1].toInt() to m.groupValues[2].toInt()
                " " + number(h.toLong()) + " " + when { min == 0 && m.groupValues[3].isNotEmpty() -> ""; min == 0 && h in 1..12 -> "o'clock"; min == 0 -> "hundred"; min < 10 -> "oh " + number(min.toLong()); else -> number(min.toLong()) } + m.groupValues[3] + " "
            }
            .replace(Regex("(\\d+)(st|nd|rd|th)\\b")) { m -> m.groupValues[1].toLongOrNull()?.let(::ordinal) ?: m.value }
            .replace(Regex("(\\d)\\s?°\\s?([FC])\\b")) { "${it.groupValues[1]} degrees ${if (it.groupValues[2] == "F") "Fahrenheit" else "Celsius"}" }
            .replace("°", " degrees ")
            .replace(Regex("(\\d)\\s?(${UNITS.keys.joinToString("|")})\\b", RegexOption.IGNORE_CASE)) { "${it.groupValues[1]} ${UNITS[it.groupValues[2].lowercase()]}" }
            .replace(Regex("(\\d)\\s?[–-]\\s?(?=\\d)"), "$1 to ")
            .replace(Regex("(?<![\\w.])-(?=\\d)"), " minus ")
            .replace(Regex("\\d+(?:\\.\\d+){2,}")) { m -> m.value.split('.').joinToString(" point ", " ", " ") { number(it.toLongOrNull() ?: 0) } }
            .replace(Regex(NUM)) { " " + plain(it.value) + " " }
            .replace("%", " percent ").replace("&", " and ").replace("+", " plus ").replace("=", " equals ").replace("@", " at ").replace("#", " number ")
            .replace(Regex("(?<=\\w)/(?=\\w)"), " slash ")
            .replace(Regex("(?<=[A-Za-z])\\.(?=[A-Za-z])"), " dot ")

        private val MONTHS = ("January February March April May June July August September October November December").split(' ').associateBy { it.take(3) }
        private val TITLES = mapOf("Mr" to "mister", "Mrs" to "missus", "Ms" to "miz", "Dr" to "doctor", "St" to "saint", "Prof" to "professor")

        private fun money(sign: String, amount: String, scale: String): String {
            val (one, many, cent) = when (sign) { "$" -> Triple("dollar", "dollars", "cent"); "£" -> Triple("pound", "pounds", "penny"); else -> Triple("euro", "euros", "cent") }
            val big = when (scale) { "" -> null; "k", "K" -> "thousand"; "M" -> "million"; "B" -> "billion"; else -> scale }
            if (big != null) return " ${plain(amount)} $big $many "
            val whole = amount.substringBefore('.').replace(",", "").toLongOrNull() ?: return " ${plain(amount)} $many "
            val cents = amount.substringAfter('.', "")
            val c = if (cents.length in 1..2) cents.padEnd(2, '0').toLong() else if (cents.isEmpty()) 0 else return " ${plain(amount)} $many "
            val dollars = "${number(whole)} ${if (whole == 1L) one else many}"
            val rest = "${number(c)} ${if (c == 1L) cent else if (cent == "penny") "pence" else cent + "s"}"
            return " " + when { c == 0L -> dollars; whole == 0L -> rest; else -> "$dollars and $rest" } + " "
        }

        private fun plain(s: String): String {
            val digits = s.replace(",", "")
            val whole = digits.substringBefore('.')
            val part = digits.substringAfter('.', "")
            val n = whole.toLongOrNull()
            val said = when {
                // Phone numbers, codes, and anything with a zero in front.
                n == null || (',' !in s && part.isEmpty() && whole.length > 1 && (whole[0] == '0' || whole.length > 6)) -> whole.map { number((it - '0').toLong()) }.joinToString(" ")
                ',' !in s && part.isEmpty() && whole.length == 4 && n in 1100..2099 -> year(n)
                else -> number(n)
            }
            return if (part.isEmpty()) said else said + " point " + part.map { number((it - '0').toLong()) }.joinToString(" ")
        }

        private fun year(n: Long): String {
            val (a, b) = n / 100 to n % 100
            return when {
                n in 2000..2009 -> number(n)
                b == 0L -> number(a) + " hundred"
                b < 10 -> number(a) + " oh " + number(b)
                else -> number(a) + " " + number(b)
            }
        }

        private val SMALL = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen " +
            "eighteen nineteen").split(' ')
        private val TENS = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(' ')

        internal fun number(n: Long): String = when {
            n < 20 -> SMALL[n.toInt()]
            n < 100 -> TENS[(n / 10).toInt()] + if (n % 10 > 0) " " + SMALL[(n % 10).toInt()] else ""
            n < 1_000 -> SMALL[(n / 100).toInt()] + " hundred" + rest(n % 100)
            n < 1_000_000 -> number(n / 1_000) + " thousand" + rest(n % 1_000)
            n < 1_000_000_000 -> number(n / 1_000_000) + " million" + rest(n % 1_000_000)
            n < 1_000_000_000_000 -> number(n / 1_000_000_000) + " billion" + rest(n % 1_000_000_000)
            else -> BigDecimal(n).toPlainString().map { SMALL[it - '0'] }.joinToString(" ")
        }

        private fun rest(n: Long) = if (n > 0) " " + number(n) else ""

        private val ORDINALS = mapOf(
            "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth",
        )

        internal fun ordinal(n: Long): String {
            val words = number(n)
            val last = words.substringAfterLast(' ')
            return words.dropLast(last.length) + (ORDINALS[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th")
        }

        // ------------------------------------------------ cutting into pieces

        /** Growing, so that a piece is ready before the one in front of it has been heard. */
        private val SIZES = listOf(60, 100, 160, 240)
        private val SENTENCE = Regex("(?<![A-Z]|Mr|Mrs|Ms|Dr|St|e\\.g|i\\.e|etc)(?<=[.!?…])['\")\\]]*\\s+|\\n")

        internal fun cut(text: String): List<String> {
            val pieces = mutableListOf<String>()
            fun size() = SIZES[minOf(pieces.size, SIZES.lastIndex)]
            var held = ""
            for (sentence in text.split(SENTENCE).map { it.trim() }.filter { it.isNotEmpty() }) {
                // Without a stop at the end, the voice runs headings and list items together.
                var s = if (sentence.last().isLetterOrDigit()) "$sentence." else sentence
                if (held.isNotEmpty() && held.length + s.length >= size()) { pieces += held; held = "" }
                s = if (held.isEmpty()) s else "$held $s"
                while (s.length > size()) {
                    val most = size()
                    val at = s.lastIndexOfAny(charArrayOf(',', ';', ':', '—'), most - 1).takeIf { it >= most / 3 && it + 1 < s.length && s[it + 1] == ' ' }?.plus(1)
                        ?: s.lastIndexOf(' ', most).takeIf { it > 0 } ?: most
                    pieces += s.take(at).trim()
                    s = s.drop(at).trim()
                }
                held = s
                // The first words shouldn't wait for more of them.
                if (pieces.isEmpty() && held.length >= 20) { pieces += held; held = "" }
            }
            if (held.isNotEmpty()) pieces += held
            return pieces
        }

        /** Long numbers can turn a short text into many sounds. */
        private fun fit(sounds: String): List<String> {
            if (sounds.length <= MOST) return listOf(sounds)
            val at = sounds.lastIndexOf(' ', sounds.length / 2).takeIf { it > 0 } ?: (sounds.length / 2)
            return fit(sounds.take(at)) + fit(sounds.drop(at).trim())
        }
    }
}
