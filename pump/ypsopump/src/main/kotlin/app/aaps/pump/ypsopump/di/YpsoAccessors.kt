package app.aaps.pump.ypsopump.di

import app.aaps.pump.ypsopump.YpsoPumpPlugin
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo

/**
 * For instrumented tests. Declared here and not in `:app`, so that removing `:pump:ypsopump` from `settings.gradle`
 * takes the accessors with it.
 */
@ContributesTo(AppScope::class)
interface YpsoAccessors {

    @YpsoBle val ypsoBleTransport: YpsoBleTransport

    val ypsoPumpPlugin: YpsoPumpPlugin
}
