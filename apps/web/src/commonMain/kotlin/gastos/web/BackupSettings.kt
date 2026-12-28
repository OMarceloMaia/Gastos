@file:OptIn(ExperimentalLayoutApi::class)

package gastos.web

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import gastos.contracts.BackupPreview
import gastos.contracts.BackupSpacePreview
import gastos.contracts.CopiesView
import gastos.contracts.CopyInfo
import gastos.contracts.CopyPlace
import gastos.contracts.CopyReason
import gastos.model.CalendarDate

/** What was in the spaces right before a restore. It lasts until the page is closed. */
class RestoreUndo(val file: String, val spaceIds: List<String>, val names: String)

private class ChosenBackup(val title: String, val preview: BackupPreview, val restore: suspend (List<String>) -> Unit)

/** The copies that the server makes, and a file to keep. Both bring everything back. */
@Composable
fun BackupSettings(
    api: Api,
    platform: Platform,
    runner: ActionRunner,
    undo: RestoreUndo?,
    /** Called with null once the undo was used. */
    onRestored: (RestoreUndo?) -> Unit,
) {
    var chosen by remember { mutableStateOf<ChosenBackup?>(null) }
    var copies by remember { mutableStateOf<CopiesView?>(null) }
    LaunchedEffect(Unit) { runner.run { copies = api.copies() } }
    val pick = {
        platform.pickFile { file ->
            runner.run {
                chosen = null
                val text = file.text ?: throw ApiException("Não consegui ler ${file.name}. Escolha um backup gerado pelo Gastos.")
                val preview = api.previewBackup(text)
                chosen = ChosenBackup("Backup de ${preview.createdOn.longDate()}", preview) { api.restoreBackup(text, it) }
            }
        }
    }

    ErrorText(runner.error)

    val backup = chosen
    if (backup == null) {
        if (undo != null) {
            InfoBox {
                Text("Restaurado: ${undo.names}", style = MaterialTheme.typography.titleSmall)
                MutedText(
                    "Confira o app com calma. Até você fechar ou recarregar a página, dá para voltar ao que havia antes. " +
                        "Depois disso, use a cópia “Antes de restaurar”.",
                )
                TextButton(
                    enabled = !runner.running,
                    onClick = {
                        runner.run {
                            api.restoreBackup(undo.file, undo.spaceIds)
                            onRestored(null)
                        }
                    },
                ) { Text("Desfazer restauração") }
            }
        }
        copies?.let { view ->
            CopiesBox(
                view, platform.today(), runner,
                onCopyNow = { runner.run { copies = api.copyNow() } },
                onChoose = { copy ->
                    runner.run {
                        chosen = ChosenBackup("Cópia de ${copy.date.longDate()}", api.previewCopy(copy.name)) { api.restoreCopy(copy.name, it) }
                    }
                },
            )
        }
        Text("Arquivo para guardar com você", style = MaterialTheme.typography.titleSmall)
        MutedText(
            "Leva tudo dos seus espaços Pessoal e Casa, sem os logins. O que outra pessoa marcou com a tag Casa fica no " +
                "arquivo dela. Ele não tem senha, então guarde num lugar seguro.",
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { platform.download(api.backupPath(platform.today())) }) { Text("Gerar arquivo") }
            OutlinedButton(enabled = !runner.running, onClick = pick) { Text("Restaurar arquivo") }
        }
    } else {
        RestorePanel(
            backup.title, backup.preview, runner,
            onRestore = { spaces ->
                runner.run {
                    val ids = spaces.map { it.spaceId }
                    val before = api.backup(platform.today())
                    backup.restore(ids)
                    // A restore leaves a copy of what was there.
                    copies = api.copies()
                    chosen = null
                    onRestored(RestoreUndo(before, ids, spaces.joinToString(" e ") { it.name }))
                }
            },
            onCancel = {
                runner.error = null
                chosen = null
            },
        )
    }
}

@Composable
private fun RestorePanel(
    title: String,
    preview: BackupPreview,
    runner: ActionRunner,
    onRestore: (List<BackupSpacePreview>) -> Unit,
    onCancel: () -> Unit,
) {
    // Restoring an empty space only erases, so it takes a deliberate choice.
    var selected by remember(preview) { mutableStateOf(preview.spaces.filter { it.inFile.isNotEmpty() }.map { it.spaceId }.toSet()) }
    InfoBox {
        Text(title, style = MaterialTheme.typography.titleMedium)
        preview.spaces.forEach { space ->
            val isSelected = space.spaceId in selected
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .toggleable(isSelected, enabled = !runner.running, role = Role.Checkbox) {
                        selected = if (it) selected + space.spaceId else selected - space.spaceId
                    }.padding(vertical = 6.dp),
                Arrangement.spacedBy(12.dp),
            ) {
                Checkbox(isSelected, onCheckedChange = null)
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                    Text(space.name, style = MaterialTheme.typography.titleSmall)
                    MutedText("No backup: ${space.inFile.text()}")
                    MutedText("No app hoje: ${space.inApp.text()}")
                }
            }
        }
        Text("O que está marcado será apagado do app e trocado pelo que está no backup. No espaço Casa, muda para todos.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = selected.isNotEmpty() && !runner.running,
                onClick = { onRestore(preview.spaces.filter { it.spaceId in selected }) },
            ) { Text(if (runner.running) "Restaurando…" else "Restaurar") }
            TextButton(enabled = !runner.running, onClick = onCancel) { Text("Cancelar") }
        }
    }
}

/** Whether the data is safe, at a glance, and the way back to any of the copies. */
@Composable
private fun CopiesBox(
    view: CopiesView,
    today: CalendarDate,
    runner: ActionRunner,
    onCopyNow: () -> Unit,
    onChoose: (CopyInfo) -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    InfoBox {
        Text("Cópia automática", style = MaterialTheme.typography.titleMedium)
        MutedText("Todo dia às 3h, com os dados de todas as pessoas. As mais antigas são apagadas sozinhas.")
        PlaceRow("No Gastos", view.main, today)
        val extra = view.extra
        if (extra != null) {
            PlaceRow("Na pasta de backup", extra, today)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Na pasta de backup", style = MaterialTheme.typography.titleSmall)
                MutedText("Nenhuma pasta escolhida. No Umbrel, abra os ajustes do app Gastos e escolha a Pasta de backup.")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Button(enabled = !runner.running, onClick = onCopyNow) { Text("Fazer cópia agora") }
            if (view.copies.isNotEmpty()) {
                TextButton(onClick = { isOpen = !isOpen }) { Text(if (isOpen) "Fechar cópias" else "Ver cópias (${view.copies.size})") }
            }
        }
        AnimatedVisibility(isOpen) {
            Column {
                view.copies.forEach { copy ->
                    HorizontalDivider(color = chartColors.grid)
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(copy.date.longDate(), style = MaterialTheme.typography.titleSmall)
                            MutedText(copy.description)
                        }
                        LinkText("Restaurar", { onChoose(copy) }, !runner.running)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceRow(name: String, place: CopyPlace, today: CalendarDate) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, style = MaterialTheme.typography.titleSmall)
        MutedText(place.lastAt?.let { "Última cópia: ${it.whenOn(today)}" } ?: "Nenhuma cópia ainda")
        // The oldest that a healthy place can have is the one from yesterday.
        val isLate = CalendarDate.parse(place.lastAt.orEmpty().substringBefore('T'))?.let { it + 1 < today } == true
        val problem = place.error ?: "Está atrasada. Confira se o Umbrel fica ligado.".takeIf { isLate }
        if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
}

private val CopyInfo.description: String
    get() = when (reason) {
        CopyReason.DAILY -> "Automática"
        CopyReason.MANUAL -> "Feita por você às $time"
        CopyReason.BEFORE_UPDATE -> "Antes de atualizar o app, às $time"
        CopyReason.BEFORE_RESTORE -> "Antes de restaurar, às $time"
    }

private fun String.longDate(): String = CalendarDate.parse(this)?.let { "${it.dayAndMonth} de ${it.month.year}" } ?: this

private fun String.whenOn(today: CalendarDate): String {
    val day = CalendarDate.parse(substringBefore('T')) ?: return this
    val name = when (today) {
        day -> "hoje"
        day + 1 -> "ontem"
        else -> day.dayAndMonth
    }
    return "$name às ${substringAfter('T')}"
}

/** Each number stays on the same line as its word. */
private fun List<String>.text() = if (isEmpty()) "nada" else joinToString(", ") { it.replace(' ', '\u00A0') }

@Composable
private fun InfoBox(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(16.dp),
        Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun MutedText(text: String) =
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
