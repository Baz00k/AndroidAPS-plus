package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    var sawItRun by remember { mutableStateOf(false) }
    val ended = bolus is AutomaticBolus.Ended
    if (bolus != null && !ended) SideEffect { sawItRun = true }
    if (bolus != null && (!ended || sawItRun)) AutomaticBolusDetails(bolus, onStop)
    InsulinPartsList(parts)
}

@Composable
internal fun InsulinPartsList(parts: InsulinParts?) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = homeColors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, homeColors.cardEdge),
        modifier = Modifier.padding(top = 8.dp)
    ) {
        Column {
            Part(stringResource(R.string.home_from_boluses), parts?.bolus)
            HorizontalDivider(color = homeColors.cardEdge)
            Part(stringResource(R.string.home_from_basal), parts?.basal)
            HorizontalDivider(color = homeColors.cardEdge)
            Part(stringResource(R.string.home_total), parts?.total)
        }
    }
}

@Composable
private fun Part(label: String, units: Double?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = homeText(14.sp), modifier = Modifier.weight(1f))
        Text(
            text = units?.let { "%.2f %s".format(Locale.getDefault(), it.withoutNegativeZero(), stringResource(R.string.home_unit_insulin)) } ?: stringResource(R.string.home_unknown),
            style = homeText(14.sp, FontWeight.Medium)
        )
    }
}
