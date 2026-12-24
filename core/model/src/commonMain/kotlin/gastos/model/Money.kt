package gastos.model

import kotlin.jvm.JvmInline
import kotlin.math.abs

/** An amount in Brazilian reais, stored in cents. It never goes through Double. */
@JvmInline
value class Money(val cents: Long) : Comparable<Money> {

    operator fun plus(other: Money) = Money(cents + other.cents)
    operator fun minus(other: Money) = Money(cents - other.cents)
    operator fun unaryMinus() = Money(-cents)
    override fun compareTo(other: Money) = cents.compareTo(other.cents)

    /** Splits without losing cents: the first parts take the remainder. */
    fun split(parts: Int): List<Money> {
        require(parts > 0) { "The number of parts must be greater than zero" }
        val base = cents / parts
        val remainder = cents % parts
        val step = if (remainder < 0) -1 else 1
        return List(parts) { i -> Money(base + if (i < abs(remainder)) step else 0) }
    }

    /** Example: R$ 1.234,56 */
    fun format(): String = (if (cents < 0) "-" else "") + "R$ " + Money(abs(cents)).formatPlain()

    /** Example: 1.234,56 */
    fun formatPlain(): String {
        val absolute = abs(cents)
        return (if (cents < 0) "-" else "") + grouped(absolute / 100) + "," + (absolute % 100).toString().padStart(2, '0')
    }

    /** Rounded to the nearest real, without the symbol. Example: 1.235 */
    fun formatWhole(): String {
        val whole = (abs(cents) + 50) / 100
        return (if (cents < 0 && whole > 0) "-" else "") + grouped(whole)
    }

    private fun grouped(whole: Long) = whole.toString().reversed().chunked(3).joinToString(".").reversed()

    companion object {
        val ZERO = Money(0)

        private val WITH_COMMA = Regex("""(\d+|\d{1,3}(?:\.\d{3})+),(\d{1,2})""")
        private val THOUSANDS = Regex("""\d{1,3}(?:\.\d{3})+""")
        private val WITH_DOT = Regex("""(\d+)\.(\d{1,2})""")
        private val WHOLE = Regex("""\d+""")

        /** Reads what a person types: "12", "12,5", "1.234,56" or "12.50". Returns null when it is unclear. */
        fun parse(text: String): Money? {
            val clean = text.replace("R$", "").replace("\u00A0", " ").trim()
            val negative = clean.startsWith("-")
            val value = clean.removePrefix("-").trim()
            val (whole, fraction) = when {
                WITH_COMMA.matches(value) -> WITH_COMMA.matchEntire(value)!!.destructured.toList()
                THOUSANDS.matches(value) -> listOf(value, "")
                WITH_DOT.matches(value) -> WITH_DOT.matchEntire(value)!!.destructured.toList()
                WHOLE.matches(value) -> listOf(value, "")
                else -> return null
            }
            val digits = whole.replace(".", "")
            if (digits.length > 12) return null
            val total = digits.toLong() * 100 + fraction.padEnd(2, '0').toLong()
            return Money(if (negative) -total else total)
        }
    }
}

fun Iterable<Money>.total(): Money = fold(Money.ZERO) { sum, money -> sum + money }
