package gastos.model

/** A calendar month, such as 2026-12. */
data class Month(val year: Int, val number: Int) : Comparable<Month> {
    init {
        require(number in 1..12) { "Invalid month: $number" }
    }

    val iso: String get() = "${year.toString().padStart(4, '0')}-${number.toString().padStart(2, '0')}"

    /** Example: dezembro de 2026 */
    val label: String get() = "${NAMES[number - 1]} de $year"

    val length: Int
        get() = when (number) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

    fun next() = if (number == 12) Month(year + 1, 1) else Month(year, number + 1)
    fun previous() = if (number == 1) Month(year - 1, 12) else Month(year, number - 1)

    operator fun plus(months: Int): Month {
        val index = year * 12 + number - 1 + months
        return Month(index / 12, index % 12 + 1)
    }

    /** Months from this one to the other. Negative when the other comes first. */
    fun monthsUntil(other: Month): Int = (other.year - year) * 12 + other.number - number

    /** The given day, or the last one when the month is shorter: day 31 becomes 28 in February. */
    fun day(day: Int) = CalendarDate(this, minOf(day, length))

    override fun compareTo(other: Month) = compareValuesBy(this, other, Month::year, Month::number)

    companion object {
        private val ISO = Regex("""(\d{4})-(\d{2})""")
        private val NAMES = listOf(
            "janeiro", "fevereiro", "março", "abril", "maio", "junho",
            "julho", "agosto", "setembro", "outubro", "novembro", "dezembro",
        )

        fun parse(iso: String): Month? {
            val (year, number) = ISO.matchEntire(iso)?.destructured ?: return null
            return if (number.toInt() in 1..12) Month(year.toInt(), number.toInt()) else null
        }
    }
}

/** A calendar date with no time and no time zone. */
data class CalendarDate(val month: Month, val day: Int) : Comparable<CalendarDate> {
    init {
        require(day in 1..month.length) { "Invalid day: $day" }
    }

    val iso: String get() = "${month.iso}-${day.toString().padStart(2, '0')}"

    /** Example: 24/12/2026 */
    fun format(): String =
        "${day.toString().padStart(2, '0')}/${month.number.toString().padStart(2, '0')}/${month.year}"

    override fun compareTo(other: CalendarDate) = compareValuesBy(this, other, CalendarDate::month, CalendarDate::day)

    fun previousDay(): CalendarDate =
        if (day > 1) copy(day = day - 1) else month.previous().let { CalendarDate(it, it.length) }

    companion object {
        private val ISO = Regex("""(\d{4})-(\d{2})-(\d{2})""")
        private val TYPED = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")

        fun parse(iso: String): CalendarDate? {
            val (year, month, day) = ISO.matchEntire(iso)?.destructured ?: return null
            return of(year, month, day)
        }

        /** Reads what a person types: 24/12/2026 */
        fun parseTyped(text: String): CalendarDate? {
            val (day, month, year) = TYPED.matchEntire(text.trim())?.destructured ?: return null
            return of(year, month, day)
        }

        private fun of(year: String, month: String, day: String): CalendarDate? {
            if (month.toInt() !in 1..12) return null
            val parsed = Month(year.toInt(), month.toInt())
            return if (day.toInt() in 1..parsed.length) CalendarDate(parsed, day.toInt()) else null
        }
    }
}
