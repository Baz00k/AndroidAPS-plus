package app.aaps.plus.home

import android.content.Context
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.source.DexcomBoyda
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Upstream opens a CGM app by its package and does nothing, without a word, when the app is not on the phone. */
@SingleIn(AppScope::class)
@Inject
class CgmApps(private val context: Context, private val dexcom: DexcomBoyda) {

    fun missing(): Set<ElementType> = buildSet {
        if (!canOpen(XDRIP)) add(ElementType.CGM_XDRIP)
        if (dexcom.dexcomPackages().none(::canOpen)) add(ElementType.CGM_DEX)
    }

    private fun canOpen(packageName: String) = context.packageManager.getLaunchIntentForPackage(packageName) != null

    companion object {

        /** Until it is known which are there, none is offered. */
        val ALL = setOf(ElementType.CGM_XDRIP, ElementType.CGM_DEX)

        /** As in upstream's ElementNavigator. */
        private const val XDRIP = "com.eveningoutpost.dexdrip"
    }
}
