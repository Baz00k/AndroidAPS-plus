package app.aaps.plus.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.source.DexcomBoyda
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class CgmAppsTest {

    private fun missing(vararg installed: String): Set<ElementType> {
        val packages = mock<PackageManager> { on { getLaunchIntentForPackage(any()) } doAnswer { call -> mock<Intent>().takeIf { call.getArgument<String>(0) in installed } } }
        val context = mock<Context> { on { packageManager } doReturn packages }
        val dexcom = mock<DexcomBoyda> { on { dexcomPackages() } doReturn listOf("com.dexcom.g6", "com.dexcom.g7") }
        return CgmApps(context, dexcom).missing()
    }

    @Test
    fun `an app that cannot be opened is missing`() {
        assertThat(missing()).containsExactly(ElementType.CGM_XDRIP, ElementType.CGM_DEX)
        assertThat(missing("com.eveningoutpost.dexdrip")).containsExactly(ElementType.CGM_DEX)
    }

    @Test
    fun `one of the Dexcom apps is enough`() {
        assertThat(missing("com.dexcom.g7")).containsExactly(ElementType.CGM_XDRIP)
    }
}
