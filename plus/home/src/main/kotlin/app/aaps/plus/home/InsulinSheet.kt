package app.aaps.plus.home

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import java.util.Locale

/** In units. Basal counts against the profile, so less basal than the profile gives is negative. */
data class InsulinParts(val bolus: Double, val basal: Double) {

    val total: Double get() = bolus + basal
}

/** Null [parts] are not known. */
@Composable
internal fun InsulinSheet(parts: InsulinParts?, bolus: AutomaticBolus?, onStop: () -> Unit, onDismiss: () -> Unit) {
    SheetFrame(stringResource(R.string.home_entry_insulin_on_board), onDismiss) { InsulinDetails(parts, bolus, onStop) }
}

/** The end of [bolus] is told only to someone who saw it run here. */
@Composable
internal fun InsulinDetails(parts: InsulinParts?, bolus: AutomaticBolus?, onStop: () -> Unit) {
    var sawItRun by rememberSaveable { mutableStateOf(false) }
    val ended = bolus is AutomaticBolus.Ended
    if (bolus != null && !ended) SideEffect { sawItRun = true }
    if (bolus != null && (!ended || sawItRun)) {
        AutomaticBolusDetails(bolus, onStop)
        Spacer(Modifier.height(HomeGrid.margin))
    }
    InsulinPartsList(parts)
}

@Composable
internal fun InsulinPartsList(parts: InsulinParts?) = SheetGroup {
    Part(stringResource(R.string.home_from_boluses), parts?.bolus, FontWeight.Normal)
    Part(stringResource(R.string.home_from_basal), parts?.basal, FontWeight.Normal)
    Part(stringResource(R.string.home_total), parts?.total, FontWeight.Medium)
}

@Composable
private fun Part(label: String, units: Double?, weight: FontWeight) = SheetItem {
    ItemRow(Modifier.semantics(mergeDescendants = true) {}) {
        val style = nameStyle.copy(fontWeight = weight)
        Text(label, style = style, modifier = Modifier.weight(1f))
        Text(
            text = units?.let { "%.2f %s".format(Locale.getDefault(), it.withoutNegativeZero(), stringResource(R.string.home_unit_insulin)) } ?: stringResource(R.string.home_unknown),
            style = style
        )
    }
}
