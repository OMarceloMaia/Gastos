package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import gastos.contracts.AccountInput
import gastos.contracts.CategoryInput
import gastos.contracts.EntryKind
import gastos.contracts.Invitation
import gastos.contracts.LedgerOptions
import gastos.contracts.Space
import gastos.contracts.User

@Composable
fun SettingsPage(
    api: Api,
    platform: Platform,
    user: User,
    spaceName: String,
    spaceId: String,
    options: LedgerOptions,
    /** The one on the screen, which may be another one. */
    exported: Space,
    restoreUndo: RestoreUndo?,
    onRestored: (RestoreUndo?) -> Unit,
    onChanged: () -> Unit,
    onBack: () -> Unit,
    onLoggedOut: () -> Unit,
) {
    val runner = rememberActionRunner(onLoggedOut)
    var invitation by remember { mutableStateOf<Invitation?>(null) }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title("Ajustes")
        TextButton(onClick = onBack) { Text("Voltar") }
    }
    Text("Você entrou como ${user.name}.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    ErrorText(runner.error)

    Section("Contas do espaço $spaceName")
    EditableNames(
        items = options.accounts.filter { it.card == null }.map { it.id to it.name },
        addLabel = "Nova conta",
        runner = runner,
        save = { id, name -> api.saveAccount(spaceId, id, AccountInput(name)); onChanged() },
        archive = { id -> api.archiveAccount(spaceId, id); onChanged() },
    )

    Section("Cartões do espaço $spaceName")
    CardSettings(
        cards = options.accounts.filter { it.card != null },
        runner = rememberActionRunner(onLoggedOut),
        save = { id, card -> api.saveAccount(spaceId, id, card); onChanged() },
        archive = { id -> api.archiveAccount(spaceId, id); onChanged() },
    )

    listOf(EntryKind.EXPENSE to "Categorias de gasto", EntryKind.INCOME to "Categorias de receita").forEach { (kind, title) ->
        Section(title)
        EditableNames(
            items = options.categories.filter { it.kind == kind }.map { it.id to it.name },
            addLabel = "Nova categoria",
            runner = runner,
            save = { id, name -> api.saveCategory(spaceId, id, CategoryInput(kind, name)); onChanged() },
            archive = { id -> api.archiveCategory(spaceId, id); onChanged() },
        )
    }

    Section("Convidar alguém de casa")
    Text("A pessoa cria o próprio login e passa a ver o espaço Casa. Do seu espaço Pessoal, ela só vê os gastos com a tag Casa, sem o nome da conta nem do cartão.")
    val current = invitation
    if (current == null) {
        OutlinedButton(enabled = !runner.running, onClick = { runner.run { invitation = api.invite() } }) { Text("Gerar convite") }
    } else {
        SelectionContainer { Text(current.code, style = MaterialTheme.typography.headlineMedium) }
        Text("Vale por ${current.validDays} dias e para uma pessoa. Na tela de entrada, ela escolhe Tenho um convite.")
    }

    Section("Backup")
    BackupSettings(api, platform, rememberActionRunner(onLoggedOut), restoreUndo, onRestored)

    Section("Planilha")
    Text("Só os lançamentos e as transferências do espaço ${exported.name}, para abrir no Excel.")
    OutlinedButton(onClick = { platform.download("/api/ledger/${exported.id}/export.csv") }) { Text("Exportar ${exported.name} em CSV") }

    HorizontalDivider(Modifier.padding(top = 12.dp))
    TextButton(
        enabled = !runner.running,
        onClick = {
            runner.run {
                api.logOut()
                onLoggedOut()
            }
        },
    ) { Text("Sair") }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 12.dp))
    Text(title, style = MaterialTheme.typography.titleMedium)
}

/** Lists names that can be renamed or archived, with a field to add another one. */
@Composable
private fun EditableNames(
    items: List<Pair<String, String>>,
    addLabel: String,
    runner: ActionRunner,
    save: suspend (id: String, name: String) -> Unit,
    archive: suspend (id: String) -> Unit,
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    val submit = {
        val id = editing
        if (id != null && text.isNotBlank()) {
            runner.run {
                save(id, text)
                editing = null
            }
        }
    }

    items.forEach { (id, name) ->
        if (id == editing) {
            NameEditor("Nome", text, runner, { text = it }, submit) { editing = null }
        } else {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                TextButton(enabled = !runner.running, onClick = { editing = id; text = name }) { Text("Renomear") }
                TextButton(enabled = !runner.running, onClick = { runner.run { archive(id) } }) { Text("Arquivar") }
            }
        }
    }
    if (editing != null && items.none { it.first == editing }) {
        NameEditor(addLabel, text, runner, { text = it }, submit) { editing = null }
    } else {
        TextButton(enabled = !runner.running, onClick = { editing = newId(); text = "" }) { Text(addLabel) }
    }
}

@Composable
private fun NameEditor(
    label: String,
    text: String,
    runner: ActionRunner,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    Field(label, text, onSubmit = onSubmit) { onChange(it.take(40)) }
    Row {
        TextButton(enabled = !runner.running, onClick = onSubmit) { Text("Salvar") }
        TextButton(onClick = onCancel) { Text("Cancelar") }
    }
}
