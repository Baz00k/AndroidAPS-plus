package app.aaps.plus.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InFrontTest {

    @get:Rule val compose = createComposeRule()

    @Test
    fun `the second tap of a double tap does not open the calculator again`() {
        val home = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        home.lifecycle.currentState = Lifecycle.State.RESUMED
        val opened = mutableListOf<String>()
        lateinit var go: (String) -> Unit
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides home) { go = onlyInFront({ it == "calculator" }, opened::add) } }
        compose.runOnIdle {
            go("calculator")
            home.lifecycle.currentState = Lifecycle.State.STARTED
            go("calculator")
            go("alarm")
        }
        assertThat(opened).containsExactly("calculator", "alarm").inOrder()
    }
}
