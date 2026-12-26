package gastos.web

import gastos.model.CalendarDate
import gastos.model.Month

/** What each device does in its own way. */
class Platform(
    val today: () -> CalendarDate,
    /** Downloads a file from a server path, such as /api/... */
    val download: (path: String) -> Unit,
    /** Lets the person choose a text file. Nothing is called when they give up. */
    val pickFile: (onPicked: (PickedFile) -> Unit) -> Unit,
    val reducesMotion: Boolean,
)

/** The [text] is null when the file is too large or could not be read. */
class PickedFile(val name: String, val text: String?)

fun dateOf(year: Int, month: Int, day: Int) = CalendarDate(Month(year, month), day)
