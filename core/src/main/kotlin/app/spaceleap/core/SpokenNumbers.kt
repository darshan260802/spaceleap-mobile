package app.spaceleap.core

import java.util.Currency
import java.util.Locale

/**
 * Writes amounts and larger numbers out for a voice. The natural voices read "$128" as if it were "$20", and a wrong amount is worse than none.
 * Years, times, short numbers and long ones such as phone numbers are read well as they are.
 */
object SpokenNumbers {
    /** The words for a language, and what comes after a hundred: thousands, or thousands, lakhs and crores. */
    private class Words(val small: (Int) -> String, val hundred: String, val point: String, val percent: String, val money: Map<String, String>)

    private val ones = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ")
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ")
    private val hindi = ("शून्य एक दो तीन चार पाँच छह सात आठ नौ दस ग्यारह बारह तेरह चौदह पंद्रह सोलह सत्रह अठारह उन्नीस बीस इक्कीस बाईस तेईस चौबीस पच्चीस छब्बीस सत्ताईस अट्ठाईस उनतीस तीस इकतीस बत्तीस तैंतीस चौंतीस पैंतीस छत्तीस सैंतीस अड़तीस उनतालीस " +
        "चालीस इकतालीस बयालीस तैंतालीस चौवालीस पैंतालीस छियालीस सैंतालीस अड़तालीस उनचास पचास इक्यावन बावन तिरेपन चौवन पचपन छप्पन सत्तावन अट्ठावन उनसठ साठ इकसठ बासठ तिरेसठ चौंसठ पैंसठ छियासठ सड़सठ अड़सठ उनहत्तर " +
        "सत्तर इकहत्तर बहत्तर तिहत्तर चौहत्तर पचहत्तर छिहत्तर सतहत्तर अठहत्तर उनासी अस्सी इक्यासी बयासी तिरासी चौरासी पचासी छियासी सत्तासी अट्ठासी नवासी नब्बे इक्यानवे बानवे तिरानवे चौरानवे पचानवे छियानवे सत्तानवे अट्ठानवे निन्यानवे").split(" ")

    private val words = mapOf(
        "en" to Words({ if (it < 20) ones[it] else tens[it / 10 - 2] + if (it % 10 > 0) "-" + ones[it % 10] else "" }, "hundred", "point", "percent",
            mapOf("$" to "dollars", "€" to "euros", "£" to "pounds", "₹" to "rupees", "¥" to "yen")),
        "hi" to Words(hindi::get, "सौ", "दशमलव", "प्रतिशत", mapOf("$" to "डॉलर", "€" to "यूरो", "£" to "पाउंड", "₹" to "रुपये", "¥" to "येन")),
    )
    private val western = listOf(1_000_000_000L to "billion", 1_000_000L to "million", 1000L to "thousand")
    private val indian = mapOf("en" to listOf(10_000_000L to "crore", 100_000L to "lakh", 1000L to "thousand"), "hi" to listOf(10_000_000L to "करोड़", 100_000L to "लाख", 1000L to "हज़ार"))
    private val codes = mapOf("$" to "USD", "€" to "EUR", "£" to "GBP", "₹" to "INR", "¥" to "JPY")

    private const val WHOLE = "(\\d{1,3}(?:,\\d{2,3})+|\\d{1,12})"
    private const val NUMBER = "$WHOLE(?:\\.(\\d{1,2}))?(?![\\d.,]*\\d)"
    private val money = Regex("([$€£₹¥])\\s?$NUMBER")
    private val share = Regex("(?<![\\d.,])$NUMBER\\s?%")
    private val large = Regex("(?<![\\d.,:/\\-\\p{L}])(\\d{1,3}(?:,\\d{2,3})+|\\d{3,6})(?![\\d:/\\-\\p{L}]|[.,]\\d)")
    /** Commas as in 1,24,000. */
    private val indianCommas = Regex("\\d{1,2}(,\\d{2})+,\\d{3}")

    fun written(text: String, language: String): String {
        val own = words[language] ?: return text.replace(money) { found ->
            // Digits are read well enough when the currency stands behind them as a word.
            val (sign, whole, part) = found.destructured
            "${whole.replace(",", "")}${if (part.isEmpty()) "" else ".$part"} ${Currency.getInstance(codes.getValue(sign)).getDisplayName(Locale.forLanguageTag(language))}"
        }
        fun say(whole: String, part: String = "", isIndian: Boolean = false): String {
            val scales = if (language != "en" || isIndian || indianCommas.matches(whole)) indian.getValue(language) else western
            val decimals = part.trimEnd('0').map { own.small(it - '0') }
            return spell(whole.replace(",", "").toLong(), own, scales) + if (decimals.isEmpty()) "" else " ${own.point} ${decimals.joinToString(" ")}"
        }
        return text.replace(money) { found ->
            val (sign, whole, part) = found.destructured
            val name = own.money.getValue(sign).let { if (language == "en" && whole == "1" && sign != "¥") it.dropLast(1) else it }
            // "Nine dollars fifty", rather than "nine point five".
            if (language == "en" && part.length == 2 && part != "00") "${say(whole, isIndian = sign == "₹")} $name ${say(part)}" else "${say(whole, part, sign == "₹")} $name"
        }.replace(share) { "${say(it.groupValues[1], it.groupValues[2])} ${own.percent}" }
            .replace(large) { found -> found.value.takeIf { (it.length == 4 && it.toInt() in 1100..2099) || it.startsWith("0") } ?: say(found.value) }
    }

    private fun spell(number: Long, words: Words, scales: List<Pair<Long, String>>): String {
        if (number < 100) return words.small(number.toInt())
        val parts = mutableListOf<String>()
        var left = number
        for ((size, name) in scales) if (left >= size) { parts += "${spell(left / size, words, scales)} $name"; left %= size }
        if (left >= 100) { parts += "${words.small((left / 100).toInt())} ${words.hundred}"; left %= 100 }
        if (left > 0) parts += words.small(left.toInt())
        return parts.joinToString(" ")
    }
}
