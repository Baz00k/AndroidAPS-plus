package app.aaps.plus.calculator

import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Gboard's number keyboard is up to 248 dp high in the smaller window and 261 dp in the larger, with the gesture bar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xhdpi")
class SidewaysTest {

    @get:Rule val compose = createComposeRule()

    private var state by mutableStateOf(exampleState)
    private lateinit var view: View
    private lateinit var shown: WindowInsetsCompat

    private val left = mutableListOf<TypedField>()
    private var laidOut = 0
    private val callbacks = CalculatorCallbacks(
        onLaidOut = { laidOut++ },
        onType = { field, text -> state = state.copy(typing = state.typing + (field to Typing(text))) },
        onLeave = { left += it }
    )

    private fun show(fontScale: Float = 1f) = compose.setContent {
        view = LocalView.current
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme { CalculatorContent(state, callbacks) }
        }
    }

    private fun insets(left: Int = 0, right: Int = 0, bars: Insets = Insets.of(0, 0, 0, 24), keyboard: Int = 0) {
        fun Insets.px() = view.resources.displayMetrics.density.let { Insets.of((this.left * it).toInt(), (top * it).toInt(), (this.right * it).toInt(), (bottom * it).toInt()) }
        compose.runOnUiThread {
            shown = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(left, 0, right, 0).px())
                .setInsets(WindowInsetsCompat.Type.navigationBars(), bars.px())
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 28, 0, 0).px())
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard).px())
                .build()
            // Robolectric sends its own after every change of the focus.
            val parent = view.parent as View
            ViewCompat.setOnApplyWindowInsetsListener(parent) { _, _ -> shown }
            ViewCompat.dispatchApplyWindowInsets(parent, shown)
        }
        compose.waitForIdle()
    }

    private fun field(name: String) = compose.onNode(hasSetTextAction() and hasContentDescription(name, substring = true))
    private val dose get() = compose.onNode(hasContentDescription("Give", substring = true) or hasContentDescription("Record only", substring = true))
    private fun notice(text: String) = compose.onNodeWithText(text.replace(' ', '\u00a0'), substring = true)

    private fun type(name: String, keyboard: Int = 248, cutout: Int = 0, bars: Insets = Insets.of(0, 0, 0, 24)) {
        field(name).performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(200)
        insets(left = cutout, bars = bars, keyboard = keyboard)
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertWhole(what: String, bottom: Dp) = getUnclippedBoundsInRoot().let {
        assertWithMessage("$what, top").that(it.top).isAtLeast(0.dp)
        assertWithMessage("$what, bottom").that(it.bottom).isAtMost(bottom)
    }

    /** Everything unusual at once, and as many warnings as there can be. */
    private val crowded = exampleState.copy(
        glucose = CalculatorGlucose.Current("61", ageMinutes = 1, GlucoseRange.LOW), glucoseLine = CountedLine(-0.78, on = true), trend = CountedLine(-0.75, on = true), unusual = setOf(CountSwitch.TREND, CountSwitch.CARBS_ON_BOARD),
        carbsOnBoard = CountedLine(0.89, on = false), insulinOnBoard = CountedLine(-2.3, on = false), target = TargetLine("144", CountedLine(-0.88, on = true)), percentage = 80, meal = CarbsType.PIZZA,
        profile = ProfileOption(2, "Weekend"), correction = 0.5, notices = listOf(Notice.AutomaticBolus, Notice.InsulinNotCounted, Notice.CutFrom(11.0), Notice.CarbsNeeded(19, alone = false))
    )
    private val told = listOf("Glucose 61 mg/dL", "Trend", "Target 144", "Carbs on board", "Dose 80 %", "Pizza", "Weekend", "Correction +0.50 U")

    /** Not the line or tile of the same name. */
    private fun told(text: String) = compose.onNode(hasText(text) and SemanticsMatcher("no control") { SemanticsActions.OnClick !in it.config && it.config.isMergingSemanticsOfDescendants })

    private val briefly = SemanticsMatcher("told") { SemanticsActions.OnClick !in it.config && it.config.isMergingSemanticsOfDescendants }

    @Test
    fun `entries stand left, what is counted and the dose right`() {
        show()
        insets()
        for (entry in listOf("Carbs, 45", "Correction, 0", "Eat, ")) assertThat(field(entry).getUnclippedBoundsInRoot().right).isLessThan(MIDDLE)
        val counted = compose.onNodeWithContentDescription("Insulin on board, −1.20 units").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertThat(counted.left).isGreaterThan(MIDDLE)
        dose.assertIsDisplayed()
        assertThat(dose.getUnclippedBoundsInRoot().left).isGreaterThan(MIDDLE)
        for (option in listOf("Percentage, 100 %", "Meal type, Bread", "Profile, Everyday", "Add a note")) compose.onNodeWithContentDescription(option).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun `upright everything stands under each other`() {
        show()
        assertThat(field("Carbs").getUnclippedBoundsInRoot().bottom).isLessThan(compose.onNodeWithContentDescription("Trend, +0.20 units").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun `beside the keyboard the typed field, the warnings, the causes and the dose are whole`() {
        state = crowded
        show()
        for ((name, own) in listOf("Carbs" to "", "Correction" to "Correction +0.50 U", "Eat" to "", "Glucose" to "Glucose 61 mg/dL")) {
            insets()
            type(name)
            val room = (360 - 248).dp
            field(name).assertIsFocused().assertWhole(name, room)
            dose.assertWhole("$name: dose", room)
            for (warning in listOf("Automatic bolus running", "Insulin on board not counted", "Cut from 11.00 U", "19 g more carbs")) notice(warning).assertWhole("$name: $warning", room)
            for (cause in told - own) told(cause).assertWhole("$name: $cause", room)
        }
    }

    @Test
    fun `at 130 percent text nothing but the help buttons gives way`() = crowdedAt(1.3f)

    @Test
    fun `at 200 percent text the most urgent causes are in sight too`() = crowdedAt(2f, 3)

    private fun crowdedAt(scale: Float, causes: Int = told.size) {
        state = crowded
        show(scale)
        insets()
        type("Carbs")
        val room = (360 - 248).dp
        field("Carbs").assertWhole("field", room)
        dose.assertWhole("dose", room)
        notice("19 g more carbs").assertWhole("warning", room)
        assertThat(notice("19 g more carbs").getUnclippedBoundsInRoot().bottom).isAtMost(dose.getUnclippedBoundsInRoot().top)
        for (cause in told.take(causes)) told(cause).assertWhole(cause, room)
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-xhdpi")
    fun `what is usual is not said, and the help buttons stay`() {
        show()
        insets()
        type("Carbs", keyboard = 261)
        for (usual in listOf("Glucose 142 mg/dL", "Dose 100 %", "Bread", "Everyday")) told(usual).assertDoesNotExist()
        compose.onNodeWithContentDescription("Add 10 grams").assertIsDisplayed()

        state = state.copy(percentage = 80)
        compose.waitForIdle()
        assertThat(told("Dose 80 %").getUnclippedBoundsInRoot().left).isGreaterThan(450.dp)
        compose.onNodeWithContentDescription("Add 10 grams").assertIsDisplayed()
    }

    @Test
    fun `the causes do not jump back while a number is typed`() {
        state = crowded
        show()
        insets()
        type("Carbs")
        assertThat(told("Dose 80 %").getUnclippedBoundsInRoot().right).isLessThan(MIDDLE)
        state = crowded.copy(notices = emptyList(), glucose = exampleState.glucose, target = null, unusual = emptySet(), profile = exampleState.profile, meal = CarbsType.BREAD)
        compose.waitForIdle()
        assertThat(told("Dose 80 %").getUnclippedBoundsInRoot().right).isLessThan(MIDDLE)
    }

    @Test
    fun `without the keyboard only what a scroll hides is said`() {
        state = crowded
        show()
        insets()
        told("Dose 80 %").assertDoesNotExist()
        compose.onNodeWithContentDescription("Percentage, 80 %").assertIsDisplayed()

        field("Carbs").performScrollTo()
        state = crowded.copy(insulinOnBoard = CountedLine(-2.3, on = false), notices = listOf(Notice.InsulinNotCounted))
        compose.onNodeWithContentDescription("Insulin on board, not counted").performScrollTo()
        compose.waitForIdle()
        told("Glucose 61 mg/dL").run { if (compose.onNodeWithContentDescription("Glucose, −0.78 units").getUnclippedBoundsInRoot().top < 0.dp) assertIsDisplayed() else assertDoesNotExist() }
    }

    @Test
    fun `the camera and the buttons of Android lie over nothing, on either side`() {
        show()
        insets(left = 45, bars = Insets.of(0, 0, 48, 0))
        assertThat(compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot().left).isAtLeast(45.dp)
        assertThat(dose.getUnclippedBoundsInRoot().right).isAtMost((800 - 48).dp)
        insets(right = 45, bars = Insets.of(48, 0, 0, 0))
        assertThat(compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot().left).isAtLeast(48.dp)
        assertThat(dose.getUnclippedBoundsInRoot().right).isAtMost((800 - 45).dp)
    }

    @Test
    fun `nothing moves when the status bar shows for a moment`() {
        show()
        insets()
        assertThat(compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot().top).isLessThan(10.dp)
    }

    @Test
    fun `beside the keyboard an old glucose is typed next to its name`() {
        state = state.copy(glucose = CalculatorGlucose.Old("142", ageMinutes = 23), glucoseLine = CountedLine.Unknown)
        show()
        insets()
        type("lucose, ")
        field("lucose, ").assertIsFocused().assertWhole("glucose", 112.dp)
        assertThat(field("lucose, ").getUnclippedBoundsInRoot().right).isLessThan(MIDDLE)
        assertThat(compose.onNodeWithText("Glucose").assertIsDisplayed().getUnclippedBoundsInRoot().right).isLessThan(field("lucose, ").getUnclippedBoundsInRoot().left)
        insets()
        field("lucose, ").assertIsFocused()
        assertThat(field("lucose, ").getUnclippedBoundsInRoot().left).isGreaterThan(MIDDLE)
    }

    @Test
    fun `a typed glucose that is switched off is told beside the keyboard too`() {
        for (glucose in listOf(CalculatorGlucose.Typed("210", GlucoseRange.HIGH, hasCurrentReading = false), CalculatorGlucose.Current("210", ageMinutes = 1, GlucoseRange.HIGH))) {
            state = exampleState.copy(glucose = glucose, glucoseLine = CountedLine(2.0, on = false))
            if (glucose is CalculatorGlucose.Typed) show()
            insets()
            type("lucose, ")
            field("lucose, ").assertIsFocused()
            told("Glucose 210 mg/dL").assertWhole("glucose", 112.dp)
            state = state.copy(glucoseLine = CountedLine(2.0, on = true))
            compose.waitForIdle()
            told("Glucose 210 mg/dL").assertDoesNotExist()
        }
    }

    /** Beside a camera and the three buttons of Android, the narrowest that still stands in two columns. */
    @Test
    @Config(qualifiers = "w674dp-h360dp-land-xhdpi")
    fun `glucose has the room its text needs, whatever stands beside it`() {
        state = state.copy(unit = GlucoseUnitLabel.MMOL, glucose = CalculatorGlucose.Current("18.5", ageMinutes = 12, GlucoseRange.HIGH), glucoseLine = CountedLine(-10.0125, on = true), decimals = 4)
        var scale by mutableStateOf(1f)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { MaterialTheme { CalculatorContent(state, callbacks) } }
        }
        for (next in listOf(1f, 1.3f, 1.55f, 2f, 2.3f)) {
            scale = next
            insets(left = 45, bars = NARROW)
            val field = field("Glucose").performScrollTo().getUnclippedBoundsInRoot()
            assertWithMessage("$next").that(field.right - field.left).isAtLeast(minOf(95.dp * next, 200.dp))
            assertThat(compose.onNodeWithContentDescription("Glucose, −10.0125 units").getUnclippedBoundsInRoot().right).isAtMost((674 - 48).dp)
        }
    }

    @Test
    fun `what changes out of sight while a number is typed is there afterwards`() {
        val before = exampleState.copy(carbTime = -20)
        val after = before.copy(carbTime = 20, recordOnly = true, glucose = CalculatorGlucose.Old("142", ageMinutes = 23), glucoseLine = CountedLine.Unknown, target = TargetLine("144", CountedLine(-0.88, on = true)))
        state = before
        show()
        for (name in listOf("lucose, ", "Carbs, ")) for (now in listOf(after, before)) {
            insets()
            type(name)
            state = now
            insets()
            field(if (now.carbTime > 0) "Eat, in 20" else "Eat, 20").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Trend, +0.20 units").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "w220dp-h600dp")
    fun `the narrowest window cuts no text, however large`() {
        state = crowded.copy(profile = exampleState.profile, notices = emptyList())
        show(2f)
        assertNothingCut()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun `upright a value that does not fit beside its name goes under it, and only that one`() {
        state = exampleState.copy(carbTime = 20, glucose = CalculatorGlucose.Typed("210", GlucoseRange.HIGH, hasCurrentReading = false))
        show(1.3f)
        assertNothingCut()
        fun gap(name: String) = field(name).getUnclippedBoundsInRoot().top - compose.onNodeWithText(name).getUnclippedBoundsInRoot().bottom
        assertThat(gap("Eat")).isAtLeast(0.dp)
        assertThat(gap("Correction")).isLessThan(0.dp)
    }

    private fun assertNothingCut() {
        insets()
        val cut = compose.onAllNodes(hasText("", substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().filter { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            results.any { !it.layoutInput.softWrap && it.multiParagraph.maxIntrinsicWidth > it.size.width + 1 }
        }.map { it.config.getOrNull(SemanticsProperties.Text) }
        assertThat(cut).isEmpty()
    }

    private fun showScaled(scale: () -> Float) = compose.setContent {
        view = LocalView.current
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale())) { MaterialTheme { CalculatorContent(state, callbacks) } }
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun `upright beside the keyboard what is out of sight is said, and nothing moves the dose`() {
        show()
        insets()
        type("Carbs", keyboard = 330)
        val before = dose.getUnclippedBoundsInRoot()
        compose.onAllNodes(briefly).assertCountEquals(0)

        state = state.copy(percentage = 200, meal = CarbsType.PIZZA, target = TargetLine("144", CountedLine(-0.88, on = true)))
        compose.waitForIdle()
        for (cause in listOf("Dose 200 %", "Pizza")) {
            told(cause).assertIsDisplayed()
            assertThat(told(cause).getUnclippedBoundsInRoot().bottom).isAtMost(before.top)
        }
        assertThat(dose.getUnclippedBoundsInRoot()).isEqualTo(before)

        insets()
        compose.onAllNodes(briefly).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun `upright what is told does not stay for a line that it hides alone`() {
        state = exampleState.copy(percentage = 200, meal = CarbsType.PIZZA, profile = ProfileOption(2, "Weekend"), target = TargetLine("144", CountedLine(-0.88, on = true)))
        var scale by mutableStateOf(1f)
        compose.setContent {
            view = LocalView.current
            key(scale) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { MaterialTheme { CalculatorContent(state, callbacks) } } }
        }
        fun told() = compose.onAllNodes(briefly).fetchSemanticsNodes().size
        val before = mutableListOf<Int>()
        for (step in 0..12) {
            scale = 1f + step * 0.05f
            insets()
            before += told()
            type("Carbs", keyboard = 330)
            assertWithMessage("$scale, beside the keyboard").that(told()).isAtLeast(1)
            insets()
            assertWithMessage("$scale, after it").that(told()).isEqualTo(before.last())
        }
        assertThat(before.first()).isEqualTo(0)
        assertThat(before.last()).isGreaterThan(0)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun `upright nothing of the crowd is out of sight in silence, and field, warnings and dose are whole`() = crowdedUpright(411, 914, 330)

    @Test
    @Config(qualifiers = "w360dp-h640dp-port")
    fun `upright on a small phone too`() = crowdedUpright(360, 640, 260)

    private fun crowdedUpright(width: Int, height: Int, keyboard: Int) {
        var scale by mutableStateOf(1f)
        showScaled { scale }
        for (warnings in listOf(crowded.notices, crowded.notices.take(1))) for (next in listOf(1f, 1.3f, 2f)) for (ime in listOf(0, keyboard)) {
            val case = "$width x $height, ${warnings.size} warnings, text $next, keyboard $ime"
            state = crowded.copy(notices = warnings, percentage = 200)
            scale = next
            insets()
            if (ime > 0) type("Carbs", keyboard = ime)
            compose.mainClock.advanceTimeBy(1000)
            compose.waitForIdle()
            val end = (height - maxOf(ime, 24)).dp
            dose.assertWhole("$case: dose", end)
            if (ime > 0) {
                val field = field("Carbs").getUnclippedBoundsInRoot()
                assertWithMessage("$case: field").that(field.top).isAtLeast(56.dp)
                val below = compose.onAllNodes(briefly).fetchSemanticsNodes().minOf { it.positionInRoot.y }.let { with(compose.density) { it.toDp() } }
                assertWithMessage("$case: field").that(field.bottom).isAtMost(below)
            }
            val lowest = compose.onAllNodes(hasText("Automatic\u00a0bolus", substring = true) or hasText("Automatic bolus", substring = true)).fetchSemanticsNodes()
            assertWithMessage("$case: warnings").that(lowest).isNotEmpty()
            val shown = compose.onAllNodes(briefly).fetchSemanticsNodes().size
            if (ime > 0 && next < 2f) assertWithMessage(case).that(shown).isAtLeast(3)
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-port")
    fun `upright a scroll beside the keyboard is not taken back when what is told changes`() {
        state = crowded.copy(notices = emptyList())
        show()
        insets()
        type("Carbs", keyboard = 330)
        compose.onNodeWithContentDescription("Meal type, Pizza").performScrollTo()
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Meal type, Pizza").assertIsDisplayed()
        told("Pizza").assertDoesNotExist()
        told("Correction +0.50 U").assertIsDisplayed()
    }

    /** It can uncover the very line that it tells of. */
    @Test
    fun `what is told comes to rest wherever the lines are scrolled`() {
        state = crowded.copy(profile = exampleState.profile, notices = emptyList(), recordOnly = true)
        var scale by mutableStateOf(1f)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { MaterialTheme { CalculatorContent(state, callbacks) } }
        }
        compose.mainClock.autoAdvance = false
        for (next in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) for (keyboard in listOf(240, 0)) {
            scale = next
            if (keyboard > 0) field("Carbs").performSemanticsAction(SemanticsActions.RequestFocus)
            insets(left = 45, keyboard = keyboard)
            repeat(20) { compose.mainClock.advanceTimeByFrame() }
            val seen = List(4) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodes(SemanticsMatcher("told") { SemanticsActions.OnClick !in it.config && it.config.isMergingSemanticsOfDescendants }).fetchSemanticsNodes().size
            }
            assertWithMessage("$next $keyboard").that(seen.toSet()).hasSize(1)
        }
    }

    @Test
    fun `beside the keyboard the buttons go before the value is cut`() {
        state = state.copy(correction = 9.75)
        show(fontScale = 1.55f)
        insets(left = 45, bars = NARROW)
        type("Correction", 235, 45, NARROW)
        val field = field("Correction").getUnclippedBoundsInRoot()
        assertThat(field.right - field.left).isAtLeast(105.dp)
        compose.onNodeWithContentDescription("More, Correction").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w620dp-h360dp-land-xhdpi")
    fun `a bar that moves beside the calculator leaves the user in the field`() {
        show()
        insets()
        type("Correction", keyboard = 235)
        left.clear()
        for (bars in listOf(NARROW, Insets.of(0, 0, 0, 24))) {
            insets(bars = bars, keyboard = 235)
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            field("Correction").assertIsFocused()
            assertWithMessage("$bars").that(left).doesNotContain(TypedField.CORRECTION)
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h360dp")
    fun `in half a divided screen the dose and the warning stay whole above the keyboard`() {
        state = state.copy(notices = listOf(Notice.InsulinNotCounted, Notice.CutFrom(11.0), Notice.CarbsNeeded(19, alone = false)))
        show()
        insets()
        type("Carbs", keyboard = 248)
        compose.onNodeWithContentDescription("Show the sum").assertDoesNotExist()
        dose.assertWhole("dose", 112.dp)
        assertThat(dose.getUnclippedBoundsInRoot().let { it.bottom - it.top }).isAtLeast(48.dp)
        notice("19 g more carbs").assertWhole("warning", 112.dp)
    }

    @Test
    @Config(qualifiers = "w400dp-h360dp")
    fun `in half a divided screen large text leaves the field and every warning in sight`() {
        val warnings = listOf(Notice.NotDelivered, Notice.WhyNotDelivered(RecordOnly("Pump disconnected")), Notice.InsulinNotCounted, Notice.CutFrom(11.0))
        state = exampleState.copy(recordOnly = true, notices = warnings)
        show(2f)
        insets()
        type("Carbs", keyboard = 235)
        field("Carbs").assertIsFocused()
        dose.assertWhole("dose", 125.dp)
        val warning = notice("Cut from 11.00 U").getUnclippedBoundsInRoot()
        assertThat(warning.bottom).isAtMost(dose.getUnclippedBoundsInRoot().top)
        // Less than its edge, but all of the number.
        val middle = field("Carbs").getUnclippedBoundsInRoot().let { (it.top + it.bottom) / 2 }
        assertThat(middle).isAtLeast(12.dp)
        assertThat(middle).isAtMost(warning.top - 12.dp)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp")
    fun `upright the typed line comes into view with its help, clear of the fade`() {
        state = exampleState.copy(glucose = CalculatorGlucose.Old("118", ageMinutes = 23), glucoseLine = CountedLine.Unknown, notices = listOf(Notice.CarbsNeeded(37, alone = true)))
        var scale by mutableStateOf(1f)
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { MaterialTheme { CalculatorContent(state, callbacks) } }
        }
        for ((next, name, last) in listOf(Triple(1f, "lucose, ", null), Triple(2f, "Correction", "Total dose"))) {
            scale = next
            insets()
            type(name, keyboard = 420)
            val end = compose.onNode(hasText("carbs", substring = true) and hasText("needed", substring = true)).getUnclippedBoundsInRoot().top - 12.dp
            assertWithMessage(name).that(field(name).getUnclippedBoundsInRoot().bottom).isAtMost(end)
            if (last != null) assertThat(compose.onNodeWithContentDescription(last).getUnclippedBoundsInRoot().bottom).isAtMost(end)
        }
    }

    @Test
    fun `the button waits after the keyboard has moved it, and not for a digit`() {
        show()
        insets()
        laidOut = 0
        type("Carbs")
        assertThat(laidOut).isAtLeast(1)
        laidOut = 0
        state = state.copy(typing = mapOf(TypedField.CARBS to Typing("60")))
        compose.waitForIdle()
        assertThat(laidOut).isEqualTo(0)
        insets()
        assertThat(laidOut).isAtLeast(1)
    }

    @Test
    fun `the sum stands in two columns, the dose in sight`() {
        val counted = ReceiptAmount.Counted(100)
        state = state.copy(receipt = Receipt(ReceiptPart.entries.filter { it != ReceiptPart.BELOW_ZERO }.map { ReceiptLine(it, counted) }, target = "100", targetIsTemporary = false, covers = "10", lowers = "50", carbsLater = null))
        show()
        insets()
        compose.onNodeWithContentDescription("Show the sum").performClick()
        compose.waitForIdle()
        val text = { it: String -> compose.onNodeWithText(it, substring = true) }
        text("Subtotal").assertIsDisplayed()
        val total = compose.onNode(hasText("Dose", substring = true) and SemanticsMatcher("line") { it.config.isMergingSemanticsOfDescendants } and hasText("1.00", substring = true)).assertIsDisplayed()
        assertThat(total.getUnclippedBoundsInRoot().left).isGreaterThan(text("Subtotal").getUnclippedBoundsInRoot().right - 1.dp)
    }

    private companion object {

        /** Without a camera hole. */
        val MIDDLE = 420.dp

        /** The three buttons of Android stand beside it. */
        val NARROW: Insets = Insets.of(0, 0, 48, 0)
    }
}
