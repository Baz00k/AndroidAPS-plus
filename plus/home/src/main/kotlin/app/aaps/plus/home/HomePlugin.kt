package app.aaps.plus.home

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.interfaces.Preferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** A settings export skips keys nobody registered, and it can run before home was ever opened. Plugins are made at every start. */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(900)
@SingleIn(AppScope::class)
@Inject
class HomePlugin(aapsLogger: AAPSLogger, rh: TextResolver, preferences: Preferences, notificationManager: NotificationManager) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.GENERAL)
        .enforce(EnforcedState.Enabled)
        .showInList { false },
    ownPreferences = HomeStringKey.entries + HomeIntKey.entries + HomeBooleanKey.entries,
    aapsLogger, rh, preferences, notificationManager
)
