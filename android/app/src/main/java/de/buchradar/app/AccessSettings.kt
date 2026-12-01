package de.buchradar.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import de.buchradar.app.access.Access
import de.buchradar.app.access.AccessCheck
import de.buchradar.app.access.AccessCheckResult
import de.buchradar.app.access.AccessKeys
import de.buchradar.app.access.AccessOrigin
import de.buchradar.app.access.buildValueSet
import de.buchradar.app.domain.catchingOperation
import de.buchradar.app.ui.ActionButtonHeight
import kotlinx.coroutines.launch

/** State of the "Zugänge" page; values themselves are never held here. */
class AccessPageState {
    var revision by mutableIntStateOf(0)
    var editing by mutableStateOf<Access?>(null)
    var removing by mutableStateOf<Access?>(null)
    val results = mutableStateMapOf<Access, AccessCheckResult>()
    val running = mutableStateListOf<Access>()
}

private fun Access.testGroup(): List<Access> = when (this) {
    Access.EBAY_APP_ID, Access.EBAY_CERT_ID -> listOf(Access.EBAY_APP_ID, Access.EBAY_CERT_ID)
    else -> listOf(this)
}

@OptIn(ExperimentalLayoutApi::class)
fun LazyListScope.accessPage(state: AccessPageState, onTest: (Access) -> Unit) {
    item {
        Text("Schlüssel für Preis- und Katalogquellen. Sie werden nur auf diesem Handy verschlüsselt gespeichert, " +
            "nicht angezeigt und nicht gesichert, exportiert oder protokolliert. Ein hier eingetragener Wert gilt vor einem in der App enthaltenen.")
    }
    Access.entries.sortedBy { it.label.lowercase() }.forEach { access ->
        item(key = "access_${access.name}") {
            state.revision
            val origin = AccessKeys.origin(access)
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HorizontalDivider()
                Text(access.label, style = MaterialTheme.typography.titleMedium)
                Text(when (origin) {
                    AccessOrigin.DEVICE -> "eingerichtet"
                    AccessOrigin.BUILD -> "eingerichtet (in der App enthalten)"
                    AccessOrigin.NONE -> "nicht eingerichtet"
                }, style = MaterialTheme.typography.bodyLarge)
                val result = state.results[access]
                when {
                    access in state.running -> Text("Test läuft…", style = MaterialTheme.typography.bodyMedium)
                    result != null -> Text("Test: ${result.text}", style = MaterialTheme.typography.bodyMedium,
                        color = if (result == AccessCheckResult.WORKS) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(modifier = Modifier.heightIn(min = ActionButtonHeight), onClick = { state.editing = access }) {
                        Text(if (origin == AccessOrigin.DEVICE) "Ändern" else "Eintragen")
                    }
                    if (origin != AccessOrigin.NONE) TextButton(modifier = Modifier.heightIn(min = ActionButtonHeight),
                        enabled = access !in state.running, onClick = { onTest(access) }) { Text("Testen") }
                    if (origin == AccessOrigin.DEVICE) TextButton(modifier = Modifier.heightIn(min = ActionButtonHeight),
                        onClick = { state.removing = access }) { Text("Entfernen") }
                }
            }
        }
    }
}

/** Dialogs and the test runner of the "Zugänge" page. */
@Composable
fun rememberAccessDialogs(state: AccessPageState): (Access) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val test: (Access) -> Unit = { access ->
        val group = access.testGroup()
        if (group.none { it in state.running }) scope.launch {
            state.running.addAll(group)
            group.forEach(state.results::remove)
            val result = catchingOperation { AccessCheck.run(access) }.getOrDefault(AccessCheckResult.UNCLEAR)
            group.forEach { state.results[it] = result }
            state.running.removeAll(group)
            AppLog.add(context, "Zugang ${access.label}: Test ${result.text}")
            if (access == Access.MOMOX && result == AccessCheckResult.WORKS) {
                catchingOperation { MomoxCheckCoordinator.resumeIfAccessArrived(context) }
            }
            if (access == Access.BOOKLOOKER && result == AccessCheckResult.WORKS) {
                context.getSharedPreferences("buchradar_diagnostics", android.content.Context.MODE_PRIVATE).edit().apply(); de.buchradar.app.network.SourceGuard.resume(context, "booklooker")
                BooklookerRefresh.schedule(context)
            }
        }
    }
    state.editing?.let { access ->
        var value by remember(access) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { state.editing = null }, title = { Text(access.label) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Wert einfügen. Er wird verschlüsselt auf diesem Handy gespeichert und danach nicht mehr angezeigt.")
                OutlinedTextField(value = value, onValueChange = { value = it.take(4_000) }, singleLine = true,
                    label = { Text("Neuer Wert") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth())
            }
        }, confirmButton = {
            TextButton(enabled = value.isNotBlank(), onClick = {
                AccessKeys.save(context, access, value)
                value = ""
                state.editing = null
                state.revision++
                AppLog.add(context, "Zugang ${access.label}: gespeichert")
                if (access.testGroup().all { AccessKeys.get(it).isNotBlank() }) test(access)
            }) { Text("Speichern") }
        }, dismissButton = { TextButton(onClick = { state.editing = null }) { Text("Abbrechen") } })
    }
    state.removing?.let { access ->
        AlertDialog(onDismissRequest = { state.removing = null }, title = { Text("${access.label} entfernen?") }, text = {
            Text(if (AccessKeys.origin(access) == AccessOrigin.DEVICE && access.buildValueSet()) "Danach gilt wieder der in der App enthaltene Wert."
                else "Danach ist diese Quelle nicht mehr eingerichtet.")
        }, confirmButton = {
            TextButton(onClick = {
                AccessKeys.save(context, access, null)
                access.testGroup().forEach(state.results::remove)
                state.removing = null
                state.revision++
                AppLog.add(context, "Zugang ${access.label}: entfernt")
            }) { Text("Entfernen") }
        }, dismissButton = { TextButton(onClick = { state.removing = null }) { Text("Abbrechen") } })
    }
    return test
}
