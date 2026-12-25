package app.aaps.plus.calculator

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class CalculatorContentTest {

    @get:Rule val compose = createComposeRule()

    private val typed = mutableListOf<Pair<TypedField, String>>()
    private val left = mutableListOf<TypedField>()
    private val given = mutableListOf<CalculatorState>()
    private var state by mutableStateOf(
        CalculatorState(
            unit = GlucoseUnitLabel.MGDL, carbs = 45, maxCarbs = 100, addButtons = listOf(5, 10, -10), correction = 0.0, total = null, decimals = 2, maxBolus = 10.0, typing = emptyMap(),
            glucose = CalculatorGlucose.Current("142", ageMinutes = 2, GlucoseRange.IN_RANGE), glucoseLine = CountedLine(0.6, on = true), trend = CountedLine(0.2, on = true),
            target = null, carbsOnBoard = CountedLine(0.0, on = true), insulinOnBoard = CountedLine(-1.2, on = true), percentage = 100, dose = 4.1, carbsNow = 45, suggested = 4.1,
            noResult = null, recordOnly = false, notices = emptyList(), canGive = true, preparing = false, highlighted = false
        )
    )

    /** Keeps what is typed, as the view model does. */
    private fun show(fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme {
                CalculatorContent(
                    state,
                    CalculatorCallbacks(
                        onType = { field, text ->
                            typed += field to text
                            state = state.copy(typing = state.typing + (field to Typing(text)))
                        },
                        onLeave = left::add,
                        onTypeTotal = { state = state.copy(typing = mapOf(TypedField.DOSE to Typing("4.10", edited = false)), dose = 4.1, noResult = null) },
                        onDose = given::add
                    )
                )
            }
        }
    }

    private fun field(name: String) = compose.onNode(hasSetTextAction() and hasContentDescription(name, substring = true))

    private fun typeInto(name: String, text: String) {
        field(name).performClick()
        compose.mainClock.advanceTimeBy(200)
        for (character in text) field(name).performTextInput("$character")
        compose.waitForIdle()
    }

    @Test
    fun `typed digits replace the value and are told one by one`() {
        show()
        typeInto("Carbs", "60")
        assertThat(typed).containsExactly(TypedField.CARBS to "6", TypedField.CARBS to "60").inOrder()
    }

    @Test
    fun `a point typed for carbs stays in sight`() {
        show()
        typeInto("Carbs", "4.5")
        assertThat(typed.last()).isEqualTo(TypedField.CARBS to "4.5")
        field("Carbs").assertTextEquals("4.5")
    }

    @Test
    fun `a correction is typed with its point`() {
        show()
        typeInto("Correction", "1.5")
        assertThat(numberOf(typed.last().second)).isEqualTo(1.5)
    }

    @Test
    fun `a new value from elsewhere replaces what a field shows`() {
        show()
        field("Carbs").assertTextEquals("45")
        state = state.copy(carbs = 55)
        compose.waitForIdle()
        field("Carbs").assertTextEquals("55")
    }

    @Test
    fun `the button says what it gives and hands over what was shown`() {
        show()
        compose.onNodeWithContentDescription("Give 4.10 units, record 45 grams").assertIsEnabled().performClick()
        assertThat(given).containsExactly(state)
    }

    @Test
    fun `a dose that is only recorded is never called given`() {
        state = state.copy(recordOnly = true, notices = listOf(Notice.NotDelivered))
        show()
        compose.onNodeWithContentDescription("Record only, not delivered, 4.10 units and 45 grams").assertIsEnabled()
        compose.onNodeWithText("Not\u00a0delivered").assertIsDisplayed()
    }

    @Test
    fun `over the limit the button names the limit and gives nothing`() {
        val limit = Limit("48", LimitUnit.GRAMS)
        state = state.copy(typing = mapOf(TypedField.CARBS to Typing("60", limit)), dose = null, noResult = NoResult.OutOfReach(limit), canGive = false)
        show()
        compose.onNodeWithContentDescription("At most 48 g").assertIsNotEnabled().performClick()
        assertThat(given).isEmpty()
    }

    @Test
    fun `what is not known cannot be switched on`() {
        state = state.copy(trend = CountedLine.Unknown)
        show()
        compose.onNodeWithContentDescription("Trend unknown").assertIsOff().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Insulin on board, −1.20 units").assertIsOn().assertIsEnabled()
    }

    @Test
    fun `an old glucose is struck and its field asks for a new one`() {
        state = state.copy(glucose = CalculatorGlucose.Old("142", ageMinutes = 23), glucoseLine = CountedLine.Unknown)
        show()
        compose.onNodeWithContentDescription("Old value 142").assertIsDisplayed()
        compose.onNodeWithText("23 min ago").assertIsDisplayed()
        typeInto("lucose, ", "98")
        assertThat(typed.last()).isEqualTo(TypedField.GLUCOSE to "98")
    }

    @Test
    fun `an emptied field says what counts instead`() {
        show()
        typeInto("lucose, ", "9")
        field("lucose, ").performTextClearance()
        compose.waitForIdle()
        assertThat(typed.last()).isEqualTo(TypedField.GLUCOSE to "")
        field("Glucose, 142").assertExists()

        state = state.copy(typing = mapOf(TypedField.DOSE to Typing("")), suggested = 7.25)
        compose.waitForIdle()
        compose.onNodeWithText("7.25", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `a glucose being typed keeps its field when the reading turns old and when one comes`() {
        show()
        typeInto("lucose, ", "1")
        for (glucose in listOf(CalculatorGlucose.Old("142", ageMinutes = 9), CalculatorGlucose.Current("150", ageMinutes = 0, GlucoseRange.IN_RANGE))) {
            state = state.copy(glucose = glucose)
            compose.waitForIdle()
            field("lucose, ").assertIsFocused().assertTextContains("1")
        }
        state = state.copy(glucose = CalculatorGlucose.Old("142", ageMinutes = 9), typing = emptyMap())
        compose.waitForIdle()
        field("lucose, ").assertIsFocused()
    }

    @Test
    fun `a total not edited yet follows the dose, and the next digit replaces it`() {
        state = state.copy(typing = mapOf(TypedField.DOSE to Typing("4.10", edited = false)))
        show()
        field("Total dose").performClick()
        compose.mainClock.advanceTimeBy(200)
        state = state.copy(typing = mapOf(TypedField.DOSE to Typing("6.10", edited = false)))
        compose.waitForIdle()
        field("Total dose").assertTextEquals("6.10")
        field("Total dose").performTextInput("3")
        compose.waitForIdle()
        assertThat(typed.last()).isEqualTo(TypedField.DOSE to "3")
    }

    @Test
    fun `an unknown suggestion is not 0, and a total too low names the least`() {
        val limit = Limit("5.00", LimitUnit.INSULIN, Limit.Kind.AT_LEAST)
        state = state.copy(typing = mapOf(TypedField.DOSE to Typing("3", limit)), dose = null, suggested = null, noResult = NoResult.OutOfReach(limit), canGive = false)
        show()
        compose.onNodeWithContentDescription("At least 5.00 U").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Back to the suggested -- units").assertIsNotEnabled()
    }

    @Test
    fun `at 200 percent text every line can be reached and the button stays in sight`() {
        show(fontScale = 2f)
        compose.onNodeWithContentDescription("Insulin on board, −1.20 units").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Give 4.10 units, record 45 grams").assertIsDisplayed()
    }

    @Test
    fun `a total that is left keeps its name and number, and has its way back when it is tapped`() {
        state = state.copy(total = 3.0, dose = 3.0, notices = listOf(Notice.Suggested(4.1)))
        show()
        field("Total dose, 3.00").assertTextEquals("3.00")
        compose.onNodeWithText("Suggested\u00a04.10\u00a0U").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to the suggested 4.10 units").assertDoesNotExist()
        field("Total dose, 3.00").performClick()
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithContentDescription("Back to the suggested 4.10 units").assertIsEnabled()
    }

    @Test
    fun `the total can take the place of a refused correction nobody is in`() {
        val limit = Limit("10", LimitUnit.INSULIN)
        state = state.copy(typing = mapOf(TypedField.CORRECTION to Typing("+15", limit)), dose = null, noResult = NoResult.OutOfReach(limit), canGive = false)
        show()
        compose.onNodeWithContentDescription("Total dose").performClick()
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertThat(left).doesNotContain(TypedField.DOSE)
        field("Total dose").assertIsFocused()
    }

    @Test
    fun `a step leads back from the limit but not further`() {
        for ((kind, less, more) in listOf(Triple(Limit.Kind.AT_MOST, true, false), Triple(Limit.Kind.AT_LEAST, false, true), Triple(Limit.Kind.NEAREST, true, true))) {
            val limit = Limit("5.00", LimitUnit.INSULIN, kind)
            state = state.copy(total = 3.0, typing = mapOf(TypedField.DOSE to Typing("3", limit)), dose = null, noResult = NoResult.OutOfReach(limit), canGive = false)
            if (kind == Limit.Kind.AT_MOST) show()
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Less, Total dose").run { if (less) assertIsEnabled() else assertIsNotEnabled() }
            compose.onNodeWithContentDescription("More, Total dose").run { if (more) assertIsEnabled() else assertIsNotEnabled() }
        }
    }

    @Test
    fun `more than two notices take a second line`() {
        state = state.copy(notices = listOf(Notice.AutomaticBolus, Notice.InsulinNotCounted, Notice.CutFrom(11.0)))
        show()
        compose.onNodeWithText("Automatic\u00a0bolus\u00a0running · Insulin\u00a0on\u00a0board\u00a0not\u00a0counted\nCut\u00a0from\u00a011.00\u00a0U").assertIsDisplayed()
    }

    @Test
    fun `the button says why a number is refused, and shows all its digits`() {
        val limit = Limit("", LimitUnit.GRAMS, Limit.Kind.WHOLE)
        state = state.copy(typing = mapOf(TypedField.CARBS to Typing("4.5", limit)), dose = null, noResult = NoResult.OutOfReach(limit), canGive = false)
        show()
        compose.onNodeWithContentDescription("Whole grams only").assertIsNotEnabled()
        state = state.copy(typing = emptyMap(), noResult = NoResult.OutOfReach(limit.copy(unit = LimitUnit.MGDL)))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Whole mg/dL only").assertIsNotEnabled()
        state = state.copy(noResult = null, dose = 1.025, decimals = 3, canGive = true)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Give 1.025 units, record 45 grams").assertIsEnabled()
    }
}
