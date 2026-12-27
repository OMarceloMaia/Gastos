package gastos.web

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.Entry
import gastos.contracts.PendingEntry
import gastos.contracts.Space
import gastos.model.CalendarDate

// An expense belongs to a personal space. The tag also shows it in the space that everyone shares.

/** Who is looking at a list, and at which space. */
class Viewer(
    /** The space only gathers what each person shares, so it has no accounts, cards or income. */
    val isShared: Boolean = false,
    /** Names by user id. Empty when only one person sees the space. */
    private val names: Map<String, String> = emptyMap(),
    /** The spaces of this person, whose items can be opened. */
    private val spaceIds: Set<String> = emptySet(),
    /** What the tag says, by the id of the shared space. Empty inside that space, where everything would have it. */
    private val tags: Map<String, String> = emptyMap(),
) {
    fun canOpen(spaceId: String): Boolean = spaceId in spaceIds

    fun name(userId: String?): String? = userId?.let(names::get)

    fun tag(sharedWith: String?): String? = sharedWith?.let(tags::get)
}

val LocalViewer = staticCompositionLocalOf { Viewer() }

/** The title of an item, followed by its tag when it is shared. */
@Composable
fun TaggedTitle(title: String, sharedWith: String?, modifier: Modifier = Modifier) {
    val tag = LocalViewer.current.tag(sharedWith)
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(
            title, Modifier.weight(1f, fill = false),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
        )
        if (tag != null) {
            Text(
                tag,
                Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
fun TagChoice(home: Space, isOn: Boolean, onChange: (Boolean) -> Unit) {
    Text("Tag", style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        FilterChip(selected = isOn, onClick = { onChange(!isOn) }, label = { Text(home.name) })
        Text(
            if (isOn) "Conta aqui e também em ${home.name}, sem mostrar a conta." else "Marque para aparecer também em ${home.name}.",
            Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** A shared space does not say which account an item uses, so whoever owns it needs to ask for it again before changing it. */
suspend fun Api.complete(entry: Entry): Entry = if (entry.accountId.isEmpty()) entry(entry.spaceId, entry.id) else entry

suspend fun Api.complete(pending: PendingEntry): PendingEntry {
    if (pending.entry.accountId.isNotEmpty()) return pending
    val month = checkNotNull(CalendarDate.parse(pending.entry.date)).month
    val found = if (pending.repeats) {
        recurringRules(pending.spaceId).find { it.id == pending.id }?.let {
            // The amount of this month may not be the one of the rule.
            val entry = it.entry.copy(date = pending.entry.date, amountCents = pending.entry.amountCents)
            pending.copy(entry = entry, accountName = it.accountName, categoryName = it.categoryName)
        }
    } else {
        month(pending.spaceId, month).pending.find { it.id == pending.id }
    }
    return found ?: error("Esta conta não está mais pendente")
}
