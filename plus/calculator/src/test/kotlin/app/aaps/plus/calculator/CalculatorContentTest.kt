package app.aaps.plus.calculator

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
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
    private var state by mutableStateOf(exampleState)

    private var laidOut = 0

    /** What the view model has already, while the screen may still be behind. */
    private var now: Map<TypedField, Typing> = emptyMap()
    private var slow: ((CalculatorState) -> Unit)? = null

    /** Keeps what is typed, as the view model does. */
    private val callbacks = CalculatorCallbacks(
        onType = { field, text ->
            typed += field to text
            now = (if (slow != null) now else state.typing) + (field to Typing(text))
            val next = state.copy(typing = now)
            slow?.invoke(next) ?: run { state = next }
        },
        typed = { (if (slow != null) now else state.typing)[it] },
        onLeave = left::add,
        onTypeTotal = { state = state.copy(typing = mapOf(TypedField.DOSE to Typing("4.10", edited = false)), dose = 4.1, noResult = null) },
        onDose = given::add,
        onCarbTime = { state = state.copy(carbTime = it, reminder = it > 0) },
        onPercentage = { state = state.copy(percentage = it) },
        onMeal = { state = state.copy(meal = it) },
        onProfile = { state = state.copy(profile = it) },
        onNote = { state = state.copy(note = it) },
        onLaidOut = { laidOut++ }
    )

    private fun show(fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme {
                CalculatorContent(state, callbacks)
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
    fun `a digit after a quick button starts anew`() {
        show()
        typeInto("Carbs", "45")
        state = state.copy(carbs = 55, typing = emptyMap())
        compose.waitForIdle()
        field("Carbs").performTextInput("6")
        assertThat(typed.last()).isEqualTo(TypedField.CARBS to "6")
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
    fun `one gram is spoken as one`() {
        state = state.copy(carbs = 1, carbsNow = 1, addButtons = listOf(1, -1))
        show()
        for (spoken in listOf("Carbs, 1 gram", "Add 1 gram", "Take off 1 gram", "Give 4.10 units, record 1 gram")) compose.onNodeWithContentDescription(spoken).assertExists()
        state = state.copy(recordOnly = true)
        compose.onNodeWithContentDescription("Record only, not delivered, 4.10 units and 1 gram").assertExists()
        state = state.copy(recordOnly = false, dose = 0.0)
        compose.onNodeWithContentDescription("Record 1 gram").assertExists()
    }

    @Test
    fun `while the dose is on its way no sheet opens`() {
        state = state.copy(isLocked = true, receipt = Receipt(emptyList(), "100", false, "10", "50", null))
        show()
        for (locked in listOf(true, false)) {
            state = state.copy(isLocked = locked)
            compose.waitForIdle()
            for (button in listOf("Show the sum", "Settings")) compose.onNodeWithContentDescription(button).run { if (locked) assertIsNotEnabled() else assertIsEnabled() }
        }
    }

    @Test
    fun `while the dose is on its way the second tap of a double tap changes nothing`() {
        var added = 0
        state = state.copy(isLocked = true)
        compose.setContent { CalculatorContent(state, CalculatorCallbacks(onAddCarbs = { added += it })) }
        compose.onNodeWithContentDescription("Add 10 grams").performTouchInput { click() }
        compose.waitForIdle()
        assertThat(added).isEqualTo(0)
        state = state.copy(isLocked = false)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Add 10 grams").performTouchInput { click() }
        compose.waitForIdle()
        assertThat(added).isEqualTo(10)
    }

    @Test
    fun `an emptied field says what counts instead`() {
        show()
        typeInto("lucose, ", "9")
        field("lucose, ").performTextClearance()
        compose.waitForIdle()
        assertThat(typed.last()).isEqualTo(TypedField.GLUCOSE to "")
        field("Glucose, 142").assertExists()

        state = state.copy(typing = mapOf(TypedField.DOSE to Typing("")), suggested = 7.25, dose = 7.25)
        compose.waitForIdle()
        // The field and the button.
        compose.onAllNodesWithText("7.25", useUnmergedTree = true).assertCountEquals(2)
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

    @Test
    fun `the button gives what is eaten now, and the notice says the rest`() {
        state = state.copy(meal = CarbsType.PIZZA, carbsNow = 36, carbsLater = CarbsLater(15, 60, 240), notices = listOf(Notice.MoreLater(CarbsLater(15, 60, 240))))
        show()
        compose.onNodeWithContentDescription("Give 4.10 units, record 36 grams").assertIsDisplayed()
        compose.onNodeWithText("15 g later, in 1 to 4 h".replace(' ', '\u00a0')).assertIsDisplayed()
    }

    @Test
    fun `carbs that do not start on the hour say the minutes`() {
        state = state.copy(notices = listOf(Notice.MoreLater(CarbsLater(15, 80, 260))))
        show()
        compose.onNodeWithText("15 g later, in 1:20 to 4:20 h".replace(' ', '\u00a0')).assertIsDisplayed()
        state = state.copy(notices = listOf(Notice.MoreLater(CarbsLater(15, 0, 180))))
        compose.onNodeWithText("15 g later, within 3 h".replace(' ', '\u00a0')).assertIsDisplayed()
    }

    @Test
    fun `the time to eat is said in words and typed in minutes with a sign`() {
        show()
        compose.onNodeWithText("Now").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remind me to eat").assertDoesNotExist()
        typeInto("Eat", "20")
        assertThat(typed.last()).isEqualTo(TypedField.CARB_TIME to "20")

        state = state.copy(typing = emptyMap(), carbTime = 30, reminder = true)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Remind me to eat").assertIsOn()
        typed.clear()
        for (character in "-15") field("Eat").performTextInput("$character")
        compose.waitForIdle()
        assertThat(typed.last()).isEqualTo(TypedField.CARB_TIME to "${MINUS}15")
    }

    @Test
    fun `the percentage is chosen in its sheet, which leaves the field when it closes`() {
        show()
        compose.onNodeWithContentDescription("Percentage, 100 %").performClick()
        compose.onNodeWithContentDescription("80 percent").performClick()
        compose.waitForIdle()
        assertThat(state.percentage).isEqualTo(80)
        assertThat(left).contains(TypedField.PERCENTAGE)
        compose.onNodeWithContentDescription("Percentage, 80 %").assertIsDisplayed()
    }

    @Test
    fun `the meal type says what becomes of the entered carbs`() {
        show()
        compose.onNodeWithContentDescription("Meal type, Bread").performClick()
        compose.onNodeWithText("36 g now, 15 g in 1 to 4 h", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Pizza").performClick()
        assertThat(state.meal).isEqualTo(CarbsType.PIZZA)
    }

    @Test
    fun `the running profile is told from a stored one`() {
        show()
        compose.onNodeWithContentDescription("Profile, Everyday").performClick()
        compose.onNodeWithText("Running now", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Weekend").performClick()
        assertThat(state.profile).isEqualTo(ProfileOption(2, "Weekend"))
    }

    @Test
    fun `a note is typed in its sheet`() {
        show()
        compose.onNodeWithContentDescription("Add a note").performClick()
        compose.onNode(hasSetTextAction() and hasContentDescription("Note")).performTextInput("Soup")
        compose.waitForIdle()
        assertThat(state.note).isEqualTo("Soup")
    }

    @Test
    fun `simple mode and notes switched off leave no empty options`() {
        state = state.copy(profiles = null, note = null)
        show()
        compose.onNodeWithContentDescription("Meal type, Bread").assertIsDisplayed()
        compose.onNodeWithContentDescription("Profile", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("note", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun `the sum opens only when there is one`() {
        show()
        compose.onNodeWithContentDescription("Show the sum").assertIsNotEnabled()
        state = state.copy(
            receipt = Receipt(
                listOf(ReceiptLine(ReceiptPart.CARBS, ReceiptAmount.Counted(450), "45"), ReceiptLine(ReceiptPart.TREND, ReceiptAmount.Off), ReceiptLine(ReceiptPart.DOSE, ReceiptAmount.Counted(410))),
                target = "140", targetIsTemporary = true, covers = "10", lowers = "50", carbsLater = null
            )
        )
        compose.onNodeWithContentDescription("Show the sum").performClick()
        compose.onNodeWithText("Temporary target", substring = true).assertIsDisplayed()
        compose.onNodeWithText("+4.50", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Off", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `only the suggestion lights up when only it has changed`() {
        state = state.copy(total = 3.0, dose = 3.0, notices = listOf(Notice.InsulinNotCounted, Notice.Suggested(4.1)), suggestedHighlighted = true)
        show()
        val shown = { compose.onNodeWithText("Suggested\u00a04.10\u00a0U", substring = true).fetchSemanticsNode().config[SemanticsProperties.Text].single() }
        val lit = shown().spanStyles.single()
        assertThat(shown().substring(lit.start, lit.end)).isEqualTo("Suggested\u00a04.10\u00a0U")
        state = state.copy(suggestedHighlighted = false)
        compose.waitForIdle()
        assertThat(shown().spanStyles).isEmpty()
    }

    @Test
    fun `a percentage that is no whole one says so in its sheet`() {
        show()
        compose.onNodeWithContentDescription("Percentage, 100 %").performClick()
        state = state.copy(typing = mapOf(TypedField.PERCENTAGE to Typing("80.5", Limit("", LimitUnit.PERCENT, Limit.Kind.WHOLE))))
        compose.waitForIdle()
        compose.onNodeWithText("Whole % only").assertIsDisplayed()
    }

    @Test
    fun `a refused number can be stepped back also when what counts instead is at the other end`() {
        for ((field, name) in listOf(TypedField.CARBS to "Carbs", TypedField.CARB_TIME to "Eat")) {
            val limit = Limit("60", LimitUnit.GRAMS)
            state = state.copy(carbs = 0, carbTime = -60, typing = mapOf(field to Typing("650", limit)), dose = null, noResult = NoResult.OutOfReach(limit), canGive = false)
            if (field == TypedField.CARBS) show()
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Less, $name").assertIsEnabled()
            compose.onNodeWithContentDescription("More, $name").assertIsNotEnabled()
        }
        state = state.copy(typing = emptyMap(), percentage = 10)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Percentage, 10 %").performClick()
        state = state.copy(typing = mapOf(TypedField.PERCENTAGE to Typing("250", Limit("200", LimitUnit.PERCENT))))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Less, Percentage").assertIsEnabled()
        compose.onNodeWithContentDescription("More, Percentage").assertIsNotEnabled()
    }

    @Test
    fun `beside a refused number nothing adds to what is behind it`() {
        val limit = Limit("48", LimitUnit.GRAMS)
        state = state.copy(carbs = 6, maxCarbs = 48, typing = mapOf(TypedField.CARBS to Typing("60", limit)), dose = null, noResult = NoResult.OutOfReach(limit), canGive = false)
        show()
        for (help in listOf("Add 5 grams", "Add 10 grams", "Take off 10 grams", "More, Carbs")) compose.onNodeWithContentDescription(help).assertIsNotEnabled()
        compose.onNodeWithContentDescription("Less, Carbs").assertIsEnabled()
        state = state.copy(typing = mapOf(TypedField.CARBS to Typing("4.5", Limit("", LimitUnit.GRAMS, Limit.Kind.WHOLE)), TypedField.CARB_TIME to Typing("200", Limit("60", LimitUnit.MINUTES))))
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Less, Carbs").assertIsNotEnabled()
        field("Eat, 200").assertExists()
    }

    @Test
    fun `the percentage sheet says the dose of the button`() {
        show()
        compose.onNodeWithContentDescription("Percentage, 100 %").performClick()
        compose.waitForIdle()
        val title = { text: String, spoken: String -> compose.onNode(hasText(text) and hasContentDescription(spoken)).assertIsDisplayed() }
        title("4.10 U", "Give 4.10 units, record 45 grams")
        state = state.copy(percentage = 105, dose = 4.3)
        compose.waitForIdle()
        title("4.30 U", "Give 4.30 units, record 45 grams")
        state = state.copy(typing = mapOf(TypedField.PERCENTAGE to Typing("250", Limit("200", LimitUnit.PERCENT))))
        compose.waitForIdle()
        compose.onNode(hasContentDescription("Give 4.30 units, record 45 grams") and hasText("4.30 U")).assertDoesNotExist()
        compose.onNodeWithText("--").assertIsDisplayed()
    }

    @Test
    fun `no dose is written as every other`() {
        state = state.copy(dose = 0.0, carbs = 0, carbsNow = 0, carbsOnBoard = CountedLine(0.4, on = true), canGive = false)
        show()
        compose.onNodeWithText("0.00", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `without any profile its tile opens nothing`() {
        state = state.copy(profile = null, profiles = emptyList(), dose = null, noResult = NoResult.NoProfile, canGive = false)
        show()
        compose.onNodeWithContentDescription("Profile, No profile").assertIsNotEnabled().performClick()
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
    }

    @Test
    fun `what is typed comes back as it stood, with its cursor, and nobody has left it`() {
        val turning = StateRestorationTester(compose)
        turning.setContent { MaterialTheme { CalculatorContent(state, callbacks) } }
        typeInto("Correction", "125")
        field("Correction").performTextInputSelection(TextRange(1))
        compose.waitForIdle()
        left.clear()
        turning.emulateSavedInstanceStateRestore()
        compose.mainClock.advanceTimeBy(200)
        field("Correction").assertIsFocused().assertTextEquals("+125").performTextInput(".")
        assertThat(typed.last()).isEqualTo(TypedField.CORRECTION to "+.125")
        assertThat(left).doesNotContain(TypedField.CORRECTION)
    }

    @Test
    fun `a sheet whose contents are gone closes and stays closed`() {
        val turning = StateRestorationTester(compose)
        turning.setContent { MaterialTheme { CalculatorContent(state, callbacks) } }
        val full = state
        for ((tile, gone) in listOf("Profile, Everyday" to full.copy(profiles = emptyList()), "Add a note" to full.copy(note = null))) {
            compose.onNodeWithContentDescription(tile).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onAllNodes(isRoot()).assertCountEquals(2)
            state = gone
            turning.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            compose.onAllNodes(isRoot()).assertCountEquals(1)
            state = full
            compose.waitForIdle()
            compose.onAllNodes(isRoot()).assertCountEquals(1)
        }
    }

    @Test
    fun `a total that was not edited yet and an open sheet are still there after turning`() {
        val turning = StateRestorationTester(compose)
        turning.setContent { MaterialTheme { CalculatorContent(state, callbacks) } }
        field("Correction").performClick()
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithContentDescription("Total dose").performClick()
        compose.mainClock.advanceTimeBy(200)
        left.clear()
        turning.emulateSavedInstanceStateRestore()
        compose.mainClock.advanceTimeBy(200)
        field("Total dose").assertIsFocused()
        assertThat(left).doesNotContain(TypedField.DOSE)

        compose.onNodeWithContentDescription("Percentage, 100 %").performScrollTo().performClick()
        typeInto("Percentage", "8")
        left.clear()
        turning.emulateSavedInstanceStateRestore()
        compose.mainClock.advanceTimeBy(200)
        field("Percentage").assertIsFocused().assertTextEquals("8")
        assertThat(left).doesNotContain(TypedField.PERCENTAGE)
    }

    @Test
    fun `the button is told to wait once everything stands`() {
        show()
        compose.waitForIdle()
        assertThat(laidOut).isEqualTo(1)
    }

    @Test
    fun `a field never falls behind what was typed, however late the screen follows`() {
        val screen = mutableListOf<CalculatorState>()
        slow = screen::add
        show()
        field("Carbs").performClick()
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        for (digit in listOf("6", "0")) field("Carbs").performTextInput(digit)
        assertThat(typed.last().second).isEqualTo("60")
        for (late in screen.toList()) {
            state = late
            compose.waitForIdle()
            field("Carbs").assertTextEquals("60")
        }
        field("Carbs").performTextInput("5")
        assertThat(typed.last().second).isEqualTo("605")
    }

    @Test
    fun `digits typed at once after the tap are not selected and replaced`() {
        show()
        compose.mainClock.autoAdvance = false
        field("Carbs").performClick()
        compose.mainClock.advanceTimeByFrame()
        field("Carbs").performTextReplacement("6")
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        field("Carbs").performTextInput("0")
        assertThat(typed.last().second).isEqualTo("60")
    }

    @Test
    fun `the number is selected for the next digit without handles that hide what stands below`() {
        val handles = SemanticsMatcher("a handle") { node -> node.config.any { it.key.name == "SelectionHandleInfo" } }
        // The edge of the field runs through the picture in the same color.
        fun drawn() = compose.onAllNodes(handles)[0].captureToImage().toPixelMap().let { map -> (0 until map.width).sumOf { x -> (0 until map.height).count { y -> map[x, y] == lightColorScheme().primary } } } > 200
        show()
        field("Carbs").performClick()
        compose.mainClock.advanceTimeBy(200)
        assertThat(field("Carbs").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]).isEqualTo(TextRange(0, 2))
        assertThat(drawn()).isFalse()

        field("Carbs").performTextInputSelection(TextRange(1))
        compose.waitForIdle()
        field("Carbs").performTextInputSelection(TextRange(0, 2))
        compose.waitForIdle()
        assertThat(drawn()).isTrue()
    }
}
