package dev.deepal.toolbox.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

fun logResult(module: String, stage: String, action: String, result: Result<*>) {
    result.fold(
        onSuccess = { value ->
            ToolboxDiagnostics.event(
                module, stage, DiagnosticResult.SUCCESS,
                "$action 成功${value?.let { "：$it" }.orEmpty()}".take(512)
            )
        },
        onFailure = { error -> ToolboxDiagnostics.eventChain(module, stage, "$action 失败", error) }
    )
}

fun logAction(module: String, stage: String, detail: String, result: DiagnosticResult = DiagnosticResult.START) {
    ToolboxDiagnostics.event(module, stage, result, detail)
}

fun diagnosticMessage(result: Result<*>, successPrefix: String): String = result.fold(
    onSuccess = { value -> "$successPrefix${value?.let { "：$it" }.orEmpty()}" },
    onFailure = { error -> error.message ?: error.javaClass.simpleName }
)

@Composable
fun ToolScaffold(
    title: String,
    description: String,
    status: String,
    busy: Boolean = false,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (busy) CircularProgressIndicator()
                Text(status, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
        content()
    }
}

@Composable
fun SettingSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
fun ActionRow(
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    primaryEnabled: Boolean = true
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = onPrimary, enabled = primaryEnabled, modifier = Modifier.weight(1f)) {
            Text(primaryLabel)
        }
        if (secondaryLabel != null && onSecondary != null) {
            OutlinedButton(onClick = onSecondary, modifier = Modifier.weight(1f)) {
                Text(secondaryLabel)
            }
        }
    }
}

fun Context.toolPrefs(name: String) = getSharedPreferences(name, Context.MODE_PRIVATE)
