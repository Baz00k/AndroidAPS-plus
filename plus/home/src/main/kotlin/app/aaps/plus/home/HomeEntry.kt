package app.aaps.plus.home

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.aaps.core.interfaces.pump.actions.CustomActionType
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** One thing the user can do. More and the bar show the same entries and open them the same way. */
@Immutable
data class HomeEntry(
    /** Stays the same while the entry exists, also when [opens] changes. It is stored. */
    val key: String,
    val group: EntryGroup,
    val name: EntryName,
    val icon: ImageVector,
    val opens: EntryTarget,
    val detail: String? = null,
    /** What decides whether it is on, null for a screen that is always open. */
    val needs: HomeAction? = null,
    /** Why it is off although its [needs] are met. */
    val refusal: Availability? = null,
    /** False while the user's own settings hide it. More leaves it out then, the bar keeps its place. */
    val offeredNow: Boolean = true,
    /** Home shows it on a card, so More does not repeat it. */
    val onCard: Boolean = false,
    val canBeInBar: Boolean = true
)

enum class EntryGroup(@StringRes val label: Int) {

    QUICK(R.string.home_group_quick),
    INSULIN(R.string.home_insulin),
    CHANGES(R.string.home_group_changes),
    GLUCOSE(R.string.home_group_glucose),
    LOG(R.string.home_group_log),
    PUMP(R.string.home_group_pump),
    APP(R.string.home_group_app),
    SET_UP(R.string.home_group_set_up)
}

@Immutable
sealed interface EntryName {

    /** [short] is for the bar, where a long name has no room. */
    data class Fixed(@StringRes val id: Int, @StringRes val short: Int = id) : EntryName

    /** Given by the user or the pump. */
    data class Given(val text: String) : EntryName
}

@Immutable
sealed interface EntryTarget {

    /** Upstream opens it, and asks for its protection and confirmation. */
    data class Launch(val action: QuickLaunchAction) : EntryTarget
    data object CancelTempBasal : EntryTarget
    data object CancelExtendedBolus : EntryTarget
    data object InsulinOnBoard : EntryTarget

    /** Upstream's card of the running scene, or of the Ongoing one to start. */
    data object Scene : EntryTarget
    data object Search : EntryTarget
    data class PumpAction(val type: CustomActionType) : EntryTarget
}

/** [stored] are the keys the user chose for the bar. A key without an entry, as of a deleted scene, shows nothing. */
@Immutable
data class HomeActions(val entries: List<HomeEntry>, private val stored: List<String>) {

    private val keys = stored.distinct()

    val bar: List<HomeEntry> = keys.mapNotNull { key -> entries.find { it.key == key && it.canBeInBar } }.take(MAX_BAR_ACTIONS)

    private val barKeys = bar.map { it.key }

    val more: Map<EntryGroup, List<HomeEntry>> = entries
        .filter { it.offeredNow && !it.onCard && !(it.key == CALCULATOR_KEY && it in bar) }
        .groupBy { it.group }
        .toSortedMap()

    val notInBar: Map<EntryGroup, List<HomeEntry>> = entries.filter { it.canBeInBar && it !in bar }.groupBy { it.group }.toSortedMap()

    val barIsFull: Boolean get() = bar.size >= MAX_BAR_ACTIONS

    // These change what is stored, not what the bar shows: a key without an entry may get it back, as after simple mode.
    fun with(key: String): List<String> = if (barIsFull || key in barKeys) keys else keys - key + key

    fun without(key: String): List<String> = keys - key

    fun moved(key: String, by: Int): List<String> {
        val neighbour = barKeys.getOrNull(barKeys.indexOf(key) + by)
        if (key !in barKeys || neighbour == null) return keys
        val to = keys.indexOf(neighbour)
        return keys.toMutableList().apply {
            remove(key)
            add(to, key)
        }
    }
}

internal const val MAX_BAR_ACTIONS = 4

internal val CALCULATOR_KEY = QuickLaunchAction.Wizard.homeKey

internal val QuickLaunchAction.homeKey: String get() = dynamicId?.let { "$typeId:$it" } ?: typeId

internal fun barToJson(keys: List<String>): String = JsonArray(keys.map(::JsonPrimitive)).toString()

/** An unreadable value gives the Calculator, not an empty bar. */
internal fun barFromJson(json: String): List<String> =
    runCatching { (Json.parseToJsonElement(json) as JsonArray).map { (it as JsonPrimitive).content } }.getOrDefault(listOf(CALCULATOR_KEY))

internal fun HomeEntry.plainName(resources: Resources): String = when (name) {
    is EntryName.Fixed -> resources.getString(name.id)
    is EntryName.Given -> name.text
}

@Composable
internal fun HomeEntry.label(availability: Availability, short: Boolean = false): String = when {
    needs == HomeAction.INSULIN && availability == Availability.RecordOnly -> stringResource(R.string.home_log_insulin)
    name is EntryName.Fixed                                                -> stringResource(if (short) name.short else name.id)
    else                                                                   -> (name as EntryName.Given).text
}
