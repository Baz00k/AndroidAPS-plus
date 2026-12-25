package app.aaps.plus.calculator

import app.aaps.core.data.model.CA
import app.aaps.core.data.model.CarbsType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.bolus.MasterActionExecutor
import app.aaps.core.interfaces.clientcontrol.ActionProgress
import app.aaps.core.interfaces.profile.ProfileStore
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntKey
import app.aaps.core.objects.profile.ProfileSealed
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

/** The options that change the dose, the carbs or what is recorded. The stored profile has other ratios than the running one. */
internal class OptionsTest : CalculatorTestBase() {

    private val stored get() = state.profiles!!.single { !it.isRunning }

    @Test
    fun `every option is sent as upstream's own screen sends it`() {
        val options = mapOf<String, () -> Unit>(
            "percentage" to { sut.onPercentage(80) },
            "cake" to { sut.onMeal(CarbsType.CAKE) },
            "pizza" to { sut.onMeal(CarbsType.PIZZA) },
            "profile" to { sut.onProfile(stored) },
            "later" to { sut.onCarbTime(20) },
            "later without the reminder" to { sut.onReminder(false) },
            "earlier" to { sut.onType(TypedField.CARB_TIME, "${MINUS}15") },
            "note" to { sut.onNote("Pizza at the lake") }
        )
        reading(200.0)
        trend(5.0)
        onBoard(bolus = 1.2, carbs = 12.0)
        open()
        sut.onAddCarbs(60)
        for ((name, option) in options) {
            option()
            settle()
            upstream.deliverManualWizard()
            pass(0)
            val theirs = executor.asked.last()
            settle()
            tap()
            settle()
            assertWithMessage(name).that(executor.asked.last()).isEqualTo(theirs)
            assertWithMessage(name).that(state.dose).isEqualTo(upstream.uiState.value.insulinAfterConstraints)
            answer { confirmations.last().onCancel!!() }
            settle()
        }
        val last = executor.asked.last()
        assertThat(last.percentage).isEqualTo(80)
        assertThat(last.carbs).isEqualTo(48)
        assertThat(last.eCarbsGrams).isEqualTo(21)
        assertThat(last.eCarbsDurationHours).isEqualTo(3)
        assertThat(last.eCarbsDelayMinutes).isEqualTo(45)
        assertThat(last.carbTime).isEqualTo(-15)
        assertThat(last.profileName).isEqualTo(TESTPROFILENAME)
        assertThat(last.alarm).isFalse()
        assertThat(last.notes).isEqualTo("Pizza at the lake")
    }

    private fun sent(): MasterActionExecutor.WizardInputs {
        tap()
        return executor.asked.last()
    }

    @Test
    fun `pizza counts what is eaten now and says what comes later`() {
        open()
        sut.onAddCarbs(60)
        sut.onMeal(CarbsType.PIZZA)
        settle()

        // 80 % now and 35 % from 1 h on for 3 h, by 10 g for a unit.
        assertThat(state.carbsNow).isEqualTo(48)
        assertThat(state.dose!!).isWithin(0.001).of(4.8)
        assertThat(state.carbsLater).isEqualTo(CarbsLater(21, from = 60, to = 240))
        assertThat(state.notices).containsExactly(Notice.MoreLater(CarbsLater(21, from = 60, to = 240)))

        sut.onCarbTime(20)
        settle()
        assertThat(state.carbsLater).isEqualTo(CarbsLater(21, from = 80, to = 260))
        assertThat(sent().eCarbsDelayMinutes).isEqualTo(80)
    }

    @Test
    fun `the percentage scales what is suggested, but neither insulin on board nor the correction`() {
        reading(210.0)
        onBoard(bolus = 1.0, carbs = 0.0)
        open()
        sut.onAddCarbs(60)
        sut.onType(TypedField.CORRECTION, "+0.5")
        sut.onPercentage(80)
        settle()

        // (100 / 50 + 6) x 80 % - 1 + 0.5
        assertThat(state.dose!!).isWithin(0.001).of(5.9)
        assertThat(state.suggested!!).isWithin(0.001).of(5.4)
    }

    @Test
    fun `a percentage that is refused gives back the one from before the typing, not one of its digits`() {
        open()
        sut.onPercentage(120)
        for (text in listOf("2", "25", "250")) sut.onType(TypedField.PERCENTAGE, text)
        settle()
        assertThat(state.typing[TypedField.PERCENTAGE]?.limit).isNotNull()
        sut.onLeave(TypedField.PERCENTAGE)
        settle()
        assertThat(state.percentage).isEqualTo(120)
        assertThat(state.typing).isEmpty()

        for (text in listOf("1", "15", "")) sut.onType(TypedField.PERCENTAGE, text)
        sut.onLeave(TypedField.PERCENTAGE)
        assertThat(state.percentage).isEqualTo(120)

        for (text in listOf("8", "85")) sut.onType(TypedField.PERCENTAGE, text)
        sut.onLeave(TypedField.PERCENTAGE)
        settle()
        assertThat(state.percentage).isEqualTo(85)
        sut.onStep(TypedField.PERCENTAGE, 1)
        settle()
        assertThat(state.percentage).isEqualTo(90)
        for (limit in listOf(1 to 200, -1 to 10)) {
            repeat(50) { sut.onStep(TypedField.PERCENTAGE, limit.first) }
            settle()
            assertThat(state.percentage).isEqualTo(limit.second)
        }
    }

    @Test
    fun `the percentage of the settings is the usual one, also when the settings change it`() {
        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(80)
        open()
        assertThat(state.percentage).isEqualTo(80)
        assertThat(state.usualPercentage).isEqualTo(80)
        sut.onPercentage(100)
        settle()
        assertThat(state.usualPercentage).isEqualTo(80)

        sut.onSettingsClosed()
        settle()
        assertThat(state.percentage).isEqualTo(100)

        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(70)
        sut.onSettingsClosed()
        settle()
        assertThat(state.percentage).isEqualTo(70)
        assertThat(state.usualPercentage).isEqualTo(70)
    }

    @Test
    fun `a stored profile gives its own lines and dose, and is said to be another one`() {
        reading(210.0)
        open()
        sut.onAddCarbs(60)
        settle()
        val running = state.dose!!
        assertThat(state.profile!!.isRunning).isTrue()
        assertThat(state.profiles!!.map { it.name }).containsExactly("Everyday", TESTPROFILENAME).inOrder()

        sut.onProfile(stored)
        settle()
        assertThat(state.profile).isEqualTo(stored)
        assertThat(state.dose!!).isNotWithin(0.1).of(running)
        assertThat(state.dose!!).isWithin(0.001).of(upstream.uiState.value.insulinAfterConstraints)
        assertThat(state.glucoseLine.units!!).isWithin(0.001).of(upstream.uiState.value.insulinFromBG)
        assertThat(state.receipt!!.covers).isEqualTo(plainText(upstream.uiState.value.ic))
        assertThat(sent().profileName).isEqualTo(TESTPROFILENAME)
    }

    @Test
    fun `a stored profile that runs as it is stored is not offered twice`() {
        val running = ProfileSealed.EPS((effectiveProfile as ProfileSealed.EPS).value.copy(originalProfileName = TESTPROFILENAME), activePlugin)
        runBlocking {
            whenever(profileFunction.getProfile()).thenReturn(running)
            whenever(profileFunction.getOriginalProfileName()).thenReturn(TESTPROFILENAME)
            whenever(profileFunction.getProfileName()).thenReturn(TESTPROFILENAME)
        }
        open()
        assertThat(state.profiles).containsExactly(ProfileOption(0, TESTPROFILENAME))
    }

    @Test
    fun `the time to eat is typed, stepped and limited`() {
        open()
        sut.onAddCarbs(60)
        sut.onType(TypedField.CARB_TIME, "17")
        settle()
        assertThat(state.carbTime).isEqualTo(17)
        assertThat(state.reminder).isTrue()
        sut.onStep(TypedField.CARB_TIME, 1)
        assertThat(upstream.uiState.value.carbTime).isEqualTo(20)
        sut.onType(TypedField.CARB_TIME, "17")
        sut.onStep(TypedField.CARB_TIME, -1)
        assertThat(upstream.uiState.value.carbTime).isEqualTo(15)
        sut.onType(TypedField.CARB_TIME, "${MINUS}17")
        sut.onStep(TypedField.CARB_TIME, 1)
        assertThat(upstream.uiState.value.carbTime).isEqualTo(-15)

        for ((text, limit) in listOf("61" to Limit("60", LimitUnit.MINUTES), "${MINUS}61" to Limit("${MINUS}60", LimitUnit.MINUTES, Limit.Kind.AT_LEAST), "1.5" to Limit("", LimitUnit.MINUTES, Limit.Kind.WHOLE))) {
            sut.onType(TypedField.CARB_TIME, text)
            settle()
            assertThat(state.noResult).isEqualTo(NoResult.OutOfReach(limit))
            assertThat(state.canGive).isFalse()
        }
        sut.onCarbTime(0)
        settle()
        assertThat(state.canGive).isTrue()
        assertThat(state.carbTime).isEqualTo(0)
    }

    @Test
    fun `the reminder comes with a later time, and stays off once the user switched it off`() {
        open()
        sut.onAddCarbs(60)
        sut.onCarbTime(15)
        settle()
        assertThat(state.reminder).isTrue()
        sut.onReminder(false)
        sut.onCarbTime(0)
        sut.onCarbTime(30)
        settle()
        assertThat(state.reminder).isFalse()
        assertThat(sent().alarm).isFalse()
    }

    @Test
    fun `carbs and note of a food arrive, and the note shows although notes are switched off`() {
        whenever(preferences.get(BooleanKey.OverviewShowNotesInDialogs)).thenReturn(false)
        open(mapOf("carbs" to "35", "notes" to "Soup"))
        assertThat(state.carbs).isEqualTo(35)
        assertThat(state.note).isEqualTo("Soup")
        assertThat(sent().notes).isEqualTo("Soup")
    }

    @Test
    fun `notes that are switched off and simple mode leave their options out`() {
        whenever(preferences.get(BooleanKey.OverviewShowNotesInDialogs)).thenReturn(false)
        whenever(preferences.simpleMode).thenReturn(true)
        open()
        assertThat(state.note).isNull()
        assertThat(state.profiles).isNull()
        assertThat(state.profile!!.name).isEqualTo("Everyday")
    }

    @Test
    fun `an option changed and tapped before the screen shows it gives nothing yet`() {
        open()
        sut.onAddCarbs(60)
        settle()
        for (change in listOf<() -> Unit>({ sut.onMeal(CarbsType.CAKE) }, { sut.onCarbTime(20) }, { sut.onPercentage(50) }, { sut.onProfile(stored) })) {
            val seen = state
            change()
            sut.onDose(seen)
            pass(0)
            assertThat(executor.asked).isEmpty()
            settle()
        }
    }

    @Test
    fun `other later carbs from the master are not confirmed unseen`() {
        open()
        sut.onAddCarbs(60)
        sut.onMeal(CarbsType.PIZZA)
        settle()
        val asMaster = executor.onPrepare
        executor.onPrepare = { id -> (asMaster(id) as ActionProgress.Prepared).let { it.copy(wizardDetail = it.wizardDetail!!.copy(eCarbsGrams = 0)) } }
        tap()
        settle()
        assertThat(confirmations).isEmpty()
        assertThat(executor.discarded).hasSize(1)
    }

    @Test
    fun `a stored profile that is gone at the tap gives nothing`() {
        open()
        sut.onAddCarbs(60)
        sut.onProfile(stored)
        settle()
        assertThat(state.canGive).isTrue()
        val without = mock<ProfileStore>()
        whenever(without.getProfileList()).thenReturn(arrayListOf())
        whenever(profileRepository.profile).thenReturn(MutableStateFlow(without))
        tap()
        assertThat(executor.asked).isEmpty()
        assertThat(state.noResult).isEqualTo(NoResult.NoProfile)
        assertThat(state.profiles!!.map { it.name }).containsExactly("Everyday")
    }

    @Test
    fun `a record keeps the carbs of now and those of later, with their times and the note`() {
        pumpRefuses("Pump disconnected")
        open()
        sut.onAddCarbs(60)
        sut.onMeal(CarbsType.PIZZA)
        sut.onCarbTime(20)
        sut.onNote("Pizza at the lake")
        settle()
        tap()
        settle()
        sut.onRecordConfirmed(sut.phase.value as DoseFlow.Phase.ConfirmingRecord)
        settle()

        val carbs = argumentCaptor<CA>()
        runBlocking { verify(persistenceLayer, times(2)).insertOrUpdateCarbs(carbs.capture(), any(), any(), anyOrNull()) }
        assertThat(carbs.allValues.map { Triple(it.amount, T.msecs(it.timestamp - now).mins(), T.msecs(it.duration).hours()) })
            .containsExactly(Triple(48.0, 20L, 0L), Triple(21.0, 80L, 3L))
        assertThat(carbs.allValues.map { it.notes }.toSet()).containsExactly("Pizza at the lake")
        verify(eatReminder).start(T.mins(20).msecs())
    }

    @Test
    fun `the suggestion gives way last`() {
        pumpRefuses("Pump disconnected")
        open()
        sut.onAddCarbs(60)
        sut.onMeal(CarbsType.PIZZA)
        sut.onSwitch(CountSwitch.INSULIN_ON_BOARD, false)
        sut.onType(TypedField.DOSE, "3")
        settle()
        assertThat(state.notices.map { it::class }).containsExactly(Notice.NotDelivered::class, Notice.WhyNotDelivered::class, Notice.InsulinNotCounted::class, Notice.Suggested::class).inOrder()
    }

    /** The 6 of a 60 that is over the limit must never count for the meal. */
    @Test
    fun `nothing is left behind a refused text`() {
        pumpRefuses("Pump disconnected")
        open()
        sut.onMeal(CarbsType.PIZZA)
        for (refused in listOf("250", "4.5", "2.")) {
            sut.onAddCarbs(60)
            for (length in 1..refused.length) sut.onType(TypedField.CARBS, refused.take(length))
            for (way in listOf<() -> Unit>({ sut.onAddCarbs(10) }, { sut.onLeave(TypedField.CARBS) }, { sut.onHidden(); sut.onShown() }, { sut.onPercentage(80) }, { sut.onSettingsClosed() }, { sut.onStep(TypedField.CARBS, 1) })) {
                way()
                settle()
                assertWithMessage(refused).that(state.carbs).isEqualTo(0)
                assertThat(state.typing.getValue(TypedField.CARBS).text).isEqualTo(refused)
                assertThat(state.suggested).isNull()
                assertThat(state.carbsLater).isNull()
                assertThat(state.receipt).isNull()
                assertThat(state.dose).isNull()
                assertThat(state.canGive).isFalse()
            }
            sut.onType(TypedField.CARBS, "")
            settle()
            assertThat(state.carbs).isEqualTo(0)
        }
        for (refused in listOf("200", "15.5", "\u2212200")) {
            for (length in 1..refused.length) sut.onType(TypedField.CARB_TIME, refused.take(length))
            settle()
            assertWithMessage(refused).that(state.carbTime).isEqualTo(0)
            assertThat(state.canGive).isFalse()
        }
    }

    @Test
    fun `a refused number is stepped only towards the range, and one that is none not at all`() {
        open()
        for ((text, less, more) in listOf(Triple("250", 100, null), Triple("4.5", null, null), Triple("4\u22125", null, null))) for ((steps, wanted) in listOf(1 to more, -1 to less)) {
            sut.onType(TypedField.CARBS, "3")
            sut.onType(TypedField.CARBS, text)
            sut.onStep(TypedField.CARBS, steps)
            settle()
            assertWithMessage("$text $steps").that(state.typing[TypedField.CARBS]?.text).isEqualTo(if (wanted == null) text else null)
            assertWithMessage("$text $steps").that(state.carbs).isEqualTo(wanted ?: 0)
        }
        for ((text, less, more) in listOf(Triple("\u221245", null, -10.0), Triple("+", null, null), Triple("+123.456", 10.0, null))) for ((steps, wanted) in listOf(1 to more, -1 to less)) {
            sut.onType(TypedField.CORRECTION, "+2")
            sut.onType(TypedField.CORRECTION, text)
            sut.onStep(TypedField.CORRECTION, steps)
            settle()
            assertWithMessage("$text $steps").that(state.correction).isEqualTo(wanted ?: 0.0)
        }
    }

    @Test
    fun `the usual percentage is the setting as it is now`() {
        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(80)
        open()
        for ((own, setting) in listOf(70 to 70, 80 to 60, null to 80)) {
            own?.let(sut::onPercentage)
            settle()
            whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(setting)
            sut.onSettingsClosed()
            settle()
            assertThat(state.percentage).isEqualTo(setting)
            assertThat(state.usualPercentage).isEqualTo(setting)
        }
        sut.onPercentage(50)
        sut.onSettingsClosed()
        settle()
        assertThat(state.percentage).isEqualTo(50)
        assertThat(state.usualPercentage).isEqualTo(80)
    }

    @Test
    fun `a tap waits for the settings that were just closed`() {
        open()
        sut.onAddCarbs(60)
        settle()
        val slow = CompletableDeferred<Unit>()
        atOpening = { slow.await() }
        whenever(preferences.get(IntKey.OverviewBolusPercentage)).thenReturn(50)
        sut.onSettingsClosed()
        pass(0)
        tap()
        pass(100)
        slow.complete(Unit)
        settle()

        assertThat(state.dose!!).isWithin(1e-9).of(3.0)
        assertThat(executor.asked).isEmpty()
        tap()
        assertThat(executor.asked.single().percentage).isEqualTo(50)
    }

    @Test
    fun `closing the settings drops a dose on its way`() {
        open()
        sut.onAddCarbs(60)
        settle()
        tap()
        sut.onSettingsClosed()
        settle()
        assertThat(confirmations).isEmpty()
        assertThat(sut.phase.value).isEqualTo(DoseFlow.Phase.Open)
    }

    @Test
    fun `the user is told when a turned phone or another app closed the confirmation`() {
        open()
        sut.onAddCarbs(60)
        settle()
        sut.onHidden()
        sut.onShown()
        settle()
        assertThat(state.notices).isEmpty()

        for (untilConfirmed in listOf(false, true)) {
            tap()
            if (untilConfirmed) settle()
            sut.onHidden()
            sut.onHidden()
            sut.onShown()
            settle()
            assertThat(state.notices).containsExactly(Notice.Dropped(record = false))
            assertThat(state.canGive).isTrue()
        }
        sut.onAddCarbs(5)
        settle()
        assertThat(state.notices).isEmpty()

        pumpRefuses("Pump disconnected")
        pass(6_000)
        tap()
        settle()
        sut.onHidden()
        sut.onShown()
        settle()
        assertThat(state.notices).contains(Notice.Dropped(record = true))
        tap()
        settle()
        assertThat(state.notices).doesNotContain(Notice.Dropped(record = true))
    }

    @Test
    fun `a record on its way was not recorded when the phone is turned`() {
        pumpRefuses("Pump disconnected")
        open()
        sut.onAddCarbs(60)
        settle()
        tap()
        pass(DoseFlow.DOUBLE_TAP_MS - 100)
        assertThat(sut.phase.value).isInstanceOf(DoseFlow.Phase.Preparing::class.java)
        sut.onHidden()
        sut.onShown()
        settle()
        assertThat(state.notices).contains(Notice.Dropped(record = true))
        assertThat(state.notices).doesNotContain(Notice.Dropped(record = false))
    }

    @Test
    fun `a dose that changed by itself stays marked when everything stands elsewhere`() {
        open()
        sut.onAddCarbs(60)
        settle()
        sut.onHidden()
        pass(0)
        onBoard(bolus = 2.0, carbs = 0.0)
        sut.onShown()
        for (move in listOf(sut::onLaidOut, sut::onShown)) {
            pass(100)
            assertThat(state.highlighted).isTrue()
            move()
            pass(0)
            assertThat(state.highlighted).isTrue()
        }
        pass(DoseFlow.DOUBLE_TAP_MS)
        assertThat(state.highlighted).isFalse()
    }

    @Test
    fun `what the settings count is the usual, not what the switches stored`() {
        val stored = mutableMapOf(BooleanNonKey.WizardIncludeTrend to true, BooleanNonKey.WizardIncludeCob to true)
        for (key in stored.keys) {
            whenever(preferences.get(key)).thenAnswer { stored[key] }
            whenever(preferences.put(eq(key), any())).thenAnswer { stored[key] = it.getArgument(1) }
        }
        open()
        sut.onSwitch(CountSwitch.TREND, false)
        settle()
        sut.onSettingsClosed()
        settle()
        assertThat(state.unusual).containsExactly(CountSwitch.TREND)

        stored[BooleanNonKey.WizardIncludeTrend] = true
        sut.onSettingsClosed()
        settle()
        assertThat(state.unusual).isEmpty()

        stored.keys.forEach { stored[it] = false }
        sut.onSettingsClosed()
        settle()
        assertThat(state.trend.on).isFalse()
        assertThat(state.unusual).isEmpty()
        sut.onSwitch(CountSwitch.CARBS_ON_BOARD, true)
        settle()
        assertThat(state.unusual).containsExactly(CountSwitch.CARBS_ON_BOARD)
    }

    @Test
    fun `what counts otherwise than at opening is known`() {
        whenever(preferences.get(BooleanNonKey.WizardIncludeCob)).thenReturn(false)
        open()
        assertThat(state.unusual).isEmpty()
        sut.onSwitch(CountSwitch.CARBS_ON_BOARD, true)
        settle()
        assertThat(state.unusual).containsExactly(CountSwitch.CARBS_ON_BOARD)
        trend(null)
        pass(6_000)
        assertThat(state.unusual).containsExactly(CountSwitch.CARBS_ON_BOARD, CountSwitch.TREND)
    }

    @Test
    fun `the button waits once more when everything stands in its new place`() {
        open()
        sut.onAddCarbs(60)
        settle()
        sut.onLaidOut()
        pass(CalculatorViewModel.SETTLE_MS - 1)
        tap()
        assertThat(executor.asked).isEmpty()
        pass(1)
        tap()
        assertThat(executor.asked).hasSize(1)
    }
}
