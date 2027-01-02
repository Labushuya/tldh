package dev.bitsbots.tldh.analysis

import java.text.Normalizer
import java.util.Locale

/**
 * One or more words of a transcript as they were spoken, without everything that is only a matter of writing:
 * "15.00 Uhr", "15:00" and "fünfzehn Uhr" are the same.
 */
internal class SpokenToken(
    val key: String,
    /** What the same digits can stand for, too: "3." for the third, "12.30" for half past twelve. */
    val readings: List<String>,
    val digits: Boolean,
    /** A number, a time, a date, an amount or a negation: getting it wrong changes what was agreed. */
    val critical: Boolean,
    val firstWord: Int,
    val lastWord: Int,
    /** The same for "hab" and "habe", see [WordVariants]. Not in [key], which also says what is written together: "habich". */
    private val variant: String = key
) {
    /** Two words with different endings ("dritte", "dritten") are not the same, but "3." stands for both. */
    fun sameAs(other: SpokenToken): Boolean = key == other.key || variant == other.variant ||
        ((digits || other.digits) && (readings.isNotEmpty() || other.readings.isNotEmpty()) && (readings + key).any { it in other.readings || it == other.key })
}

/** Turns written German into [SpokenToken]s. Pure rules, nothing is guessed: what they do not know stays a word. */
internal object SpokenForm {
    private val fillers = setOf("äh", "ähm", "hm", "hmm", "öh", "öhm", "ehm")
    private val months = listOf(
        "januar", "februar", "märz", "april", "mai", "juni", "juli", "august", "september", "oktober", "november", "dezember"
    )
    private val criticalCategories = setOf(CriticalCategory.VERNEINUNG, CriticalCategory.ZAHL, CriticalCategory.ZEIT)

    private val event = Regex("""\[[^\]]*]""")
    private val apostrophe = Regex("[’'`‘ʼ]")
    private val hyphenInWord = Regex("""(?<=\p{L})[-‐‑](?=\p{L})""")
    private val part = Regex(
        """(?<date>\d{1,2}\.\d{1,2}\.(?:\d{4}|\d{2})?(?![\d]))|(?<time>\d{1,2}:\d{2}(?!\d))|(?<grouped>\d{1,3}(?:\.\d{3})+(?:,\d+)?(?!\d))""" +
            """|(?<decimal>\d+[.,]\d+)|(?<dotted>\d+\.(?!\p{L}))|(?<word>[\p{L}\p{N}]+)"""
    )

    private class Part(
        val key: String,
        val word: Int,
        val readings: List<String> = emptyList(),
        val digits: Boolean = false,
        /** Counts something; only these become times and amounts. */
        val number: Boolean = false,
        val time: Boolean = false,
        val lastWord: Int = word
    ) {
        val whole: Int? get() = if (number) key.toIntOrNull() else null
        val day: Int? get() = readings.firstNotNullOfOrNull { reading -> ordinal.matchEntire(reading)?.groupValues?.get(1)?.toInt() }

        private companion object {
            val ordinal = Regex("""(\d{1,2})\.""")
        }
    }

    /** Both say the same, no matter how it is written. */
    fun same(a: String, b: String): Boolean = a == b || (tokens(a.split(' ')) to tokens(b.split(' '))).let { (first, second) ->
        first.size == second.size && first.indices.all { first[it].sameAs(second[it]) }
    }

    /** Nothing that counts as a word, such as "ähm". */
    fun isEmpty(text: String): Boolean = text.isEmpty() || tokens(text.split(' ')).isEmpty()

    fun tokens(words: List<String>): List<SpokenToken> = combine(numberWords(words.flatMapIndexed { index, word -> parts(word, index) }))

    private fun parts(word: String, index: Int): List<Part> {
        val text = Normalizer.normalize(word, Normalizer.Form.NFC).lowercase(Locale.GERMAN)
            .replace(event, " ")
            .replace(apostrophe, "")
            .replace(hyphenInWord, "")
            .replace("ß", "ss")
            .replace("€", " euro ")
            .replace("%", " prozent ")
        return part.findAll(text).flatMap { match ->
            val value = match.value
            val groups = match.groups
            when {
                groups["date"] != null -> date(value, index) ?: value.split('.').filter { it.isNotEmpty() }.let { numbers ->
                    // "Das macht 40.50." ends with a full stop.
                    if (numbers.size == 2) listOf(decimal(value.dropLast(1), index)) else numbers.map { number(it, index) }
                }
                groups["time"] != null -> listOf(time(value, ':', index))
                groups["grouped"] != null -> listOf(number(value.replace(".", ""), index))
                groups["decimal"] != null -> listOf(decimal(value, index))
                groups["dotted"] != null -> value.dropLast(1).let { listOf(number(it, index, listOf("${it.trimStart('0')}."))) }
                value in fillers -> emptyList()
                value.all { it.isDigit() } -> listOf(number(value, index))
                else -> listOf(Part(value, index))
            }
        }.toList()
    }

    private fun number(digits: String, word: Int, readings: List<String> = emptyList()): Part {
        val whole = digits.substringBefore(',').trimStart('0').ifEmpty { "0" }
        // 12,50 and 12,5 are the same amount.
        val rest = digits.substringAfter(',', "").trimEnd('0')
        return Part(if (rest.isEmpty()) whole else "$whole,$rest", word, readings, digits = true, number = true)
    }

    private fun time(text: String, separator: Char, word: Int): Part {
        val (hour, minute) = text.split(separator)
        return Part("${hour.toInt()}:$minute", word, digits = true, time = true)
    }

    /** "3.5" is three and a half or the third of May, "12.30" also a time. What stands next to it decides. */
    private fun decimal(text: String, word: Int): Part {
        val (left, right) = text.split('.', ',')
        val readings = if (',' in text || left.length > 2) {
            emptyList()
        } else {
            listOfNotNull(
                "${left.toInt()}:$right".takeIf { right.length == 2 && left.toInt() <= 24 && right.toInt() < 60 },
                "${left.toInt()}.${right.toIntOrNull()}.".takeIf { right.length <= 2 && isDate(left.toInt(), right.toInt()) }
            )
        }
        return number("$left,$right", word, readings)
    }

    private fun isDate(day: Int, month: Int) = day in 1..31 && month in 1..12

    /** "3.5." or "3.5.2027"; the year is a number of its own. At the end of a sentence "12.10." can also be a time or an amount. */
    private fun date(text: String, word: Int): List<Part>? {
        val (day, month, year) = text.split('.')
        if (!isDate(day.toInt(), month.toInt())) return null
        val key = "${day.toInt()}.${month.toInt()}."
        if (year.isNotEmpty()) return listOf(Part(key, word, digits = true), number(if (year.length == 2) "20$year" else year, word))
        return listOf(Part(key, word, decimal("$day.$month", word).let { it.readings + it.key } - key, digits = true))
    }

    /** "dreiundzwanzig" and "drei und zwanzig" become 23, "dritten" can be read as "3.". */
    private fun numberWords(parts: List<Part>): List<Part> {
        val result = ArrayList<Part>(parts.size)
        var i = 0
        while (i < parts.size) {
            val joined = (MAX_NUMBER_PARTS downTo 2).firstNotNullOfOrNull { count ->
                val window = parts.subList(i, minOf(i + count, parts.size))
                if (window.size < count || window.any { it.digits }) return@firstNotNullOfOrNull null
                GermanNumbers.valueOf(window.joinToString("") { it.key })?.let { count to it }
            }
            if (joined != null) {
                val (count, value) = joined
                result += Part(value.toString(), parts[i].word, number = true, lastWord = parts[i + count - 1].word)
                i += count
                continue
            }
            val current = parts[i]
            val next = parts.getOrNull(i + 1)?.key
            val value = when {
                current.digits -> null
                current.key == "ein" && next == "uhr" -> 1
                current.key in setOf("ein", "einen", "einem") && next == "euro" -> 1
                else -> GermanNumbers.valueOf(current.key)
            }
            result += when {
                value != null -> Part(value.toString(), current.word, number = true)
                current.digits && current.readings.isEmpty() && next in months && current.key.length <= 2 ->
                    Part(current.key, current.word, listOf("${current.key}."), digits = true, number = true)
                current.digits -> current
                else -> GermanNumbers.ordinalOf(current.key)?.let { Part(current.key, current.word, listOf("$it.")) } ?: current
            }
            i++
        }
        return result
    }

    /** Puts together what says one thing with several words: "15 Uhr 30", "3. Mai", "12 Euro 50". */
    private fun combine(parts: List<Part>): List<SpokenToken> {
        val tokens = ArrayList<SpokenToken>(parts.size)
        var i = 0

        fun add(key: String, count: Int, critical: Boolean, digits: Boolean = true, readings: List<String> = emptyList(), variant: String = key) {
            tokens += SpokenToken(key, readings, digits, critical, parts[i].word, parts[i + count - 1].lastWord, variant)
            i += count
        }

        while (i < parts.size) {
            val current = parts[i]
            val next = parts.getOrNull(i + 1)
            val after = parts.getOrNull(i + 2)
            val day = current.day
            val month = next?.let { months.indexOf(it.key) + 1 }?.takeIf { it > 0 } ?: next?.day
            when {
                current.time -> add(current.key, if (next?.key == "uhr") 2 else 1, critical = true)
                next?.key == "uhr" && (current.whole ?: 99) <= 24 -> {
                    // "um 15 Uhr 3. Mai": there the number belongs to what follows.
                    val minute = after?.whole?.takeIf { it < 60 && parts.getOrNull(i + 3)?.key !in months }
                    add("${current.whole}:${"%02d".format(Locale.ROOT, minute ?: 0)}", if (minute == null) 2 else 3, critical = true)
                }
                next?.key == "uhr" && current.readings.any { ':' in it } -> add(current.readings.first { ':' in it }, 2, critical = true)
                day != null && month != null && isDate(day, month) -> add("$day.$month.", 2, critical = true)
                current.number && next?.key == "euro" -> {
                    val cents = after?.whole?.takeIf { it in 10..99 && current.whole != null && parts.getOrNull(i + 3)?.key !in months }
                    val count = if (cents == null) 2 else if (parts.getOrNull(i + 3)?.key == "cent") 4 else 3
                    add("${current.key}${cents?.let { ",${it.toString().trimEnd('0')}" }.orEmpty()} euro", count, critical = true)
                }
                else -> {
                    val critical = current.digits || current.number || CriticalWordDetector.categoryOf(current.key) in criticalCategories
                    // "20 Grad" is a temperature, not "20 gerade".
                    val degrees = current.key == "grad" && parts.getOrNull(i - 1)?.number == true
                    val variant = if (degrees) current.key else WordVariants.of(current.key)
                    add(current.key, 1, critical, current.digits, current.readings, variant)
                }
            }
        }
        return tokens
    }

    /** "zwei und zwanzig", "ein tausend fünf hundert": more parts are not worth looking for. */
    private const val MAX_NUMBER_PARTS = 4
}

/**
 * Words that are spoken or written in more than one way and still are the same word: "hab" and "habe". A list and no
 * rule such as "without the e at the end", because that would also join what means something else. Left out on purpose:
 * - negations, numbers and times ("nix", "nich", "heut"): there even a small difference is worth a look,
 * - what can be another word ("ne", "was", "mal", "mein", "krieg"),
 * - what can be another person or tense ("könnt", "müsst"), or a request instead of a statement ("komm", "mach", "sag").
 */
internal object WordVariants {
    val groups: List<List<String>> = listOf(
        listOf("habe", "hab"),
        listOf("hätte", "hätt"),
        listOf("wäre", "wär"),
        listOf("würde", "würd"),
        listOf("werde", "werd"),
        listOf("möchte", "möcht"),
        listOf("brauche", "brauch"),
        listOf("finde", "find"),
        listOf("glaube", "glaub"),
        listOf("hoffe", "hoff"),
        listOf("kenne", "kenn"),
        listOf("freue", "freu"),
        listOf("sehe", "seh"),
        listOf("nehme", "nehm"),
        listOf("gebe", "geb"),
        listOf("ist", "is"),
        listOf("gerade", "grade", "grad"),
        listOf("gerne", "gern"),
        listOf("alleine", "allein"),
        listOf("okay", "ok")
    )
    private val first = groups.flatMap { group -> group.map { it to group.first() } }.toMap()

    fun of(word: String): String = first[word] ?: word
}

/** German number words up to 999,999. */
internal object GermanNumbers {
    private val units = mapOf(
        "null" to 0, "eins" to 1, "zwei" to 2, "zwo" to 2, "drei" to 3, "vier" to 4, "fünf" to 5, "sechs" to 6, "sieben" to 7, "acht" to 8, "neun" to 9
    )
    private val teens = mapOf(
        "zehn" to 10, "elf" to 11, "zwölf" to 12, "dreizehn" to 13, "vierzehn" to 14, "fünfzehn" to 15, "sechzehn" to 16,
        "siebzehn" to 17, "achtzehn" to 18, "neunzehn" to 19
    )
    private val tens = mapOf(
        "zwanzig" to 20, "dreissig" to 30, "vierzig" to 40, "fünfzig" to 50, "sechzig" to 60, "siebzig" to 70, "achtzig" to 80, "neunzig" to 90
    )
    private val irregularOrdinals = mapOf("ers" to 1, "drit" to 3, "sieb" to 7, "ach" to 8)
    private val ordinal = Regex("^(.+?)te[nrsm]?$")

    /** "ein" alone is an article; only inside a number it counts ("einundzwanzig"). ß is written ss. */
    fun valueOf(word: String): Int? = if (word == "ein") null else below1000000(word)

    fun ordinalOf(word: String): Int? = ordinal.matchEntire(word)?.groupValues?.get(1)?.let { stem ->
        // The ending is -te up to the nineteenth and -ste from there on.
        irregularOrdinals[stem] ?: valueOf(stem)?.takeIf { it in 2..19 } ?: stem.removeSuffix("s").takeIf { it != stem }?.let { valueOf(it) }?.takeIf { it >= 20 }
    }

    private fun below1000000(word: String): Int? = split(word, "tausend", 1000) { below1000(it) }

    private fun below1000(word: String): Int? = split(word, "hundert", 100) { below100(it) }

    private fun below100(word: String): Int? {
        (if (word == "ein") 1 else units[word] ?: teens[word] ?: tens[word])?.let { return it }
        val und = word.indexOf("und")
        if (und <= 0) return null
        val unit = (if (word.substring(0, und) == "ein") 1 else units[word.substring(0, und)])?.takeIf { it > 0 } ?: return null
        return tens[word.substring(und + 3)]?.plus(unit)
    }

    private fun split(word: String, name: String, factor: Int, smaller: (String) -> Int?): Int? {
        val at = word.indexOf(name)
        if (at < 0) return smaller(word)
        val before = word.substring(0, at)
        val end = word.substring(at + name.length)
        if (end == "und") return null
        val after = end.removePrefix("und")
        val times = if (before.isEmpty()) 1 else smaller(before)?.takeIf { it > 0 } ?: return null
        val rest = if (after.isEmpty()) 0 else smaller(after) ?: return null
        return times * factor + rest
    }
}
