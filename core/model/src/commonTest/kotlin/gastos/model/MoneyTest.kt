package gastos.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MoneyTest {

    @Test
    fun partsAddUpToTheExactTotal() {
        assertEquals(listOf(3334L, 3333L, 3333L), Money(10000).split(3).map { it.cents })
        for (total in -500L..500L) for (parts in 1..13) {
            val split = Money(total).split(parts)
            assertEquals(parts, split.size)
            assertEquals(Money(total), split.total())
            assertEquals(true, split.maxOf { it.cents } - split.minOf { it.cents } <= 1)
        }
    }

    @Test
    fun rejectsSplittingIntoZeroParts() {
        assertFailsWith<IllegalArgumentException> { Money(100).split(0) }
    }

    @Test
    fun formatsAsReais() {
        assertEquals("R$ 0,05", Money(5).format())
        assertEquals("R$ 999,00", Money(99900).format())
        assertEquals("R$ 1.234.567,89", Money(123456789).format())
        assertEquals("-R$ 1.000,00", Money(-100000).format())
        assertEquals("-1.000,05", Money(-100005).formatPlain())
        assertEquals("3.285", Money(328460).formatWhole())
        assertEquals("-1", Money(-50).formatWhole())
        assertEquals("0", Money(-49).formatWhole())
    }

    @Test
    fun parsesWhatPeopleType() {
        val cases = mapOf(
            "12" to 1200L, "12,5" to 1250L, "12,50" to 1250L, "12.50" to 1250L,
            "1.234" to 123400L, "1.234,56" to 123456L, "1234,56" to 123456L,
            "R$ 7,90" to 790L, "-3,00" to -300L, "0,05" to 5L,
        )
        cases.forEach { (text, cents) -> assertEquals(Money(cents), Money.parse(text), text) }
    }

    @Test
    fun rejectsAmbiguousOrInvalidText() {
        listOf("", "abc", "1,234", "1.23,4", "12,", ",50", "1.2.3", "12,345").forEach {
            assertNull(Money.parse(it), it)
        }
    }
}
