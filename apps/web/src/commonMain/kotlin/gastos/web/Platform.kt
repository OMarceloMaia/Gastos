package gastos.web

import gastos.model.CalendarDate
import gastos.model.Month

/** What each device does in its own way. */
class Platform(
    val today: () -> CalendarDate,
    /** Downloads a file from a server path, such as /api/... */
    val download: (path: String) -> Unit,
    val reducesMotion: Boolean,
)

fun dateOf(year: Int, month: Int, day: Int) = CalendarDate(Month(year, month), day)
