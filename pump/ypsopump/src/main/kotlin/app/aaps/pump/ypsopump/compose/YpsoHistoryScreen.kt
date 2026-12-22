package app.aaps.pump.ypsopump.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.pump.PumpHistoryScreen

@Composable
fun YpsoHistoryScreen(viewModel: YpsoHistoryViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.open() }

    // The shared list keeps its scroll position by row, so rows newer than the one at its top would stay above the screen.
    key(state.records.firstOrNull()?.key) {
        PumpHistoryScreen(
            state = state,
            onSelectType = viewModel::selectType,
            onReload = viewModel::reload,
            itemKey = { "${it.key.generation}:${it.key.sequence}" },
            historyItem = { record, _ ->
                AapsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(text = record.time, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(text = record.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        )
    }
}
