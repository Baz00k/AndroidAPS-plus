package app.aaps.pump.ypsopump

import com.google.common.truth.Expect
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The driver's tests stand in for the resource helper, so no other test formats a text as the app does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoStringsTest {

    @get:Rule val expect: Expect = Expect.create()

    @Test
    fun `every text with an argument formats`() {
        val resources = RuntimeEnvironment.getApplication().resources
        for (field in R.string::class.java.fields.filter { it.name.startsWith("ypsopump_") }) {
            val text = resources.getString(field.getInt(null))
            val arguments = ARGUMENT.findAll(text).associate { it.groupValues[1].toInt() to it.groupValues[2] }
            if (arguments.isEmpty()) continue
            val values: List<Any> = (1..arguments.keys.max()).map { index ->
                when (arguments[index]) {
                    "d"  -> 1
                    "f"  -> 1.0
                    else -> "x"
                }
            }
            val formatted = runCatching { text.format(*values.toTypedArray()) }
            expect.withMessage("${field.name}: ${formatted.exceptionOrNull()}").that(formatted.isSuccess).isTrue()
        }
    }

    private companion object {

        val ARGUMENT = Regex("""%(\d+)\$[0-9.]*([dsf])""")
    }
}
