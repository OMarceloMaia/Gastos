@file:OptIn(ExperimentalLayoutApi::class)

package gastos.web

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import gastos.model.CalendarDate

/** What was in the spaces right before a restore. It lasts until the page is closed. */
class RestoreUndo(val file: String, val spaceIds: List<String>, val names: String)

private class ChosenBackup(val text: String, val preview: BackupPreview)

/** Saves everything to a file, and brings everything back from one. */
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
    val pick = {
        platform.pickFile { file ->
            runner.run {
                chosen = null
                val text = file.text ?: throw ApiException("Não consegui ler ${file.name}. Escolha um backup gerado pelo Gastos.")
                chosen = ChosenBackup(text, api.previewBackup(text))
            }
        }
    }

    Text("O arquivo leva tudo dos espaços Pessoal e Casa: lançamentos, transferências, contas, cartões, categorias, recorrentes e limites.")
    MutedText("O que outra pessoa marcou com a tag Casa fica no backup dela. O arquivo não tem senha, então guarde num lugar seguro. Os logins não vão junto.")
    ErrorText(runner.error)

    val backup = chosen
    if (backup == null) {
        if (undo != null) {
            InfoBox {
                Text("Restaurado: ${undo.names}", style = MaterialTheme.typography.titleSmall)
                MutedText("Confira o app com calma. Até você fechar ou recarregar a página, dá para voltar ao que havia antes.")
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { platform.download(api.backupPath(platform.today())) }) { Text("Gerar backup") }
            OutlinedButton(enabled = !runner.running, onClick = pick) { Text("Restaurar backup") }
        }
    } else {
        RestorePanel(
            backup.preview, runner,
            onRestore = { spaces ->
                runner.run {
                    val ids = spaces.map { it.spaceId }
                    val before = api.backup(platform.today())
                    api.restoreBackup(backup.text, ids)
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
    preview: BackupPreview,
    runner: ActionRunner,
    onRestore: (List<BackupSpacePreview>) -> Unit,
    onCancel: () -> Unit,
) {
    // Restoring an empty space only erases, so it takes a deliberate choice.
    var selected by remember(preview) { mutableStateOf(preview.spaces.filter { it.inFile.isNotEmpty() }.map { it.spaceId }.toSet()) }
    InfoBox {
        val date = CalendarDate.parse(preview.createdOn)?.let { "${it.dayAndMonth} de ${it.month.year}" } ?: preview.createdOn
        Text("Backup de $date", style = MaterialTheme.typography.titleMedium)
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
                    MutedText("No arquivo: ${space.inFile.text()}")
                    MutedText("No app hoje: ${space.inApp.text()}")
                }
            }
        }
        Text("O que está marcado será apagado do app e trocado pelo que está no arquivo. No espaço Casa, muda para todos.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = selected.isNotEmpty() && !runner.running,
                onClick = { onRestore(preview.spaces.filter { it.spaceId in selected }) },
            ) { Text(if (runner.running) "Restaurando…" else "Restaurar") }
            TextButton(enabled = !runner.running, onClick = onCancel) { Text("Cancelar") }
        }
    }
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
