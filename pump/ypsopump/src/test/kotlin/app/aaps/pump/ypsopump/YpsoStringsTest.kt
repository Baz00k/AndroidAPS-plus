package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.ypsopump.basal.ProfileCheck
import app.aaps.pump.ypsopump.basal.text
import app.aaps.pump.ypsopump.protocol.BasalProgram
import com.google.common.truth.Expect
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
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

    @Test
    fun `the basal to set names each rate once for the hours in a row that need it`() {
        val resources = RuntimeEnvironment.getApplication().resources
        val rh = mock<ResourceHelper> {
            on { gs(any<Int>(), anyVararg()) } doAnswer { call -> resources.getString(call.getArgument(0), *call.arguments.drop(1).toTypedArray()) }
        }
        fun text(wanted: Map<Int, Int>) = ProfileCheck.Differs(BasalProgram.A, wanted).text(rh)

        expect.that(text(mapOf(5 to 104))).contains("in the pump's units: 05:00 (1.04 U/h). The pump takes")
        expect.that(text(mapOf(2 to 60, 5 to 104, 6 to 104, 7 to 104, 8 to 104, 9 to 210, 11 to 210, 22 to 0, 23 to 0)))
            .contains(": 02:00 (0.60 U/h), 05:00-09:00 (1.04 U/h), 09:00 (2.10 U/h), 11:00 (2.10 U/h), 22:00-24:00 (0.00 U/h). ")
        expect.that(text((0 until 24).associateWith { 1550 })).contains(": 00:00-24:00 (15.50 U/h). ")
    }

    private companion object {

        val ARGUMENT = Regex("""%(\d+)\$[0-9.]*([dsf])""")
    }
}
