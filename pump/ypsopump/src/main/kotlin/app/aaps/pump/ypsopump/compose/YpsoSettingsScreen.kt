package app.aaps.pump.ypsopump.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.dialogs.OkDialog
import app.aaps.core.ui.compose.preference.Preference
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme
import app.aaps.pump.ypsopump.R
import java.time.LocalDate
import java.time.ZoneOffset
import app.aaps.core.ui.R as CoreUiR

@Composable
fun YpsoSettingsScreen(viewModel: YpsoSettingsViewModel) {
    val reminder by viewModel.keyReminder.collectAsStateWithLifecycle()
    var choosing by rememberSaveable { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel) { viewModel.failures.collect { failure = it } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        AapsCard(modifier = Modifier.fillMaxWidth()) {
            ProvidePreferenceTheme {
                Preference(
                    title = { Text(stringResource(R.string.ypsopump_key_reminder)) },
                    summary = { Text(reminder.text) },
                    enabled = reminder.canSet,
                    onClick = { choosing = true }
                )
            }
            reminder.clear?.let { text ->
                TextButton(onClick = { viewModel.setKeyReminder(null) }, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)) { Text(text) }
            }
        }
    }
    if (choosing && reminder.canSet) DayPicker(
        today = remember { viewModel.today() },
        shown = reminder.day,
        onPicked = {
            viewModel.setKeyReminder(it)
            choosing = false
        },
        onDismiss = { choosing = false }
    )
    failure?.let { OkDialog(title = stringResource(R.string.ypsopump_key_reminder), message = it, onDismiss = { failure = null }) }
}

/** Core's date picker dialog cannot be told which days to offer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayPicker(today: LocalDate, shown: LocalDate?, onPicked: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = shown?.takeIf { it >= today }?.toPickerMillis(),
        initialDisplayedMonthMillis = maxOf(shown ?: today, today).toPickerMillis(),
        yearRange = today.year..DatePickerDefaults.YearRange.last,
        selectableDates = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis >= today.toPickerMillis()
            }
        }
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { state.selectedDateMillis?.let { onPicked(LocalDate.ofEpochDay(Math.floorDiv(it, DAY_MILLIS))) } }, enabled = state.selectedDateMillis != null) {
                Text(stringResource(CoreUiR.string.ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CoreUiR.string.cancel)) } }
    ) {
        DatePicker(state = state, modifier = Modifier.verticalScroll(rememberScrollState()))
    }
}

private const val DAY_MILLIS = 24 * 60 * 60_000L

private fun LocalDate.toPickerMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
