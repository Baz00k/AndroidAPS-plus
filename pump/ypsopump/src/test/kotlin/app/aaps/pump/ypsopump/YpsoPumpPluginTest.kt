package app.aaps.pump.ypsopump

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.pump.ypsopump.driver.KeyOffer
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.driver.checkOfferedKey
import app.aaps.pump.ypsopump.keys.YpsoStringNonKey
import app.aaps.pump.ypsopump.link.KeyCheck
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import app.aaps.pump.ypsopump.compose.PluginFixture
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest

/** The command queue is a stand-in: a history or schedule read succeeds unread, and [reach] and [keyCheck] run the rest. */
class YpsoPumpPluginTest {

    private val fixture = PluginFixture()

    /** What the queue's CommandCustomCommand does when this plugin is the active pump. */
    private val runByThisPump: suspend (CustomCommand) -> PumpEnactResult = { fixture.plugin.executeCustomCommand(it) ?: FakeResult().success(true) }

    /** What it does when another pump is active: that pump answers null, and the queue makes it a success. */
    private val runByAnotherPump: suspend (CustomCommand) -> PumpEnactResult = { FakeResult().success(true).enacted(false) }
    private var reach: suspend (CustomCommand) -> PumpEnactResult = runByThisPump
    private var keyCheck: suspend (CustomCommand) -> PumpEnactResult = runByThisPump
    @Volatile private var keyCheckQueued = false

    @Volatile private var deselected = false

    init {
        fixture.customCommand = { command ->
            when (command) {
                is YpsoReadHistory, is YpsoReadSchedule -> FakeResult().success(true)
                is YpsoReachForRemoval                  -> reach(command)
                else                                    -> keyCheck(command)
            }
        }
        whenever(fixture.commandQueue.isCustomCommandInQueue(anyOrNull())).doAnswer { keyCheckQueued }
        fixture.plugin.pluginDescription.enforce(EnforcedState.Disabled) { deselected }
    }

    /** Another pump was selected and this plugin's stop has not run yet, as between the switch and its scheduled onStop. */
    private fun deselectBeforeStop() {
        deselected = true
    }

    @AfterEach
    fun tearDown() = fixture.scope.cancel()

    private fun connect() = runBlocking { fixture.connect() }

    private fun pair() = runBlocking {
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        fixture.pairWithKey()
        clearInvocations(fixture.pumpSync)
    }

    private suspend fun pairWithKeyOffered(key: ByteArray = fixture.pump.key) {
        fixture.emulator.adapter.createBond(fixture.pump.address)
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        fixture.plugin.offerKey(key)
    }

    /** A removal that is trying to reach the pump until [answer]. */
    private suspend fun removalWaitingFor(answer: CompletableDeferred<PumpEnactResult>): Job {
        val reaching = CompletableDeferred<Unit>()
        reach = {
            reaching.complete(Unit)
            answer.await()
        }
        return fixture.plugin.removePump().also { withTimeout(HANG_MILLIS) { reaching.await() } }
    }

    @Test
    fun `the status read reaches the pump state AAPS shows`() = runBlocking {
        pair()
        fixture.plugin.getPumpStatus("test")
        assertThat(fixture.plugin.isInitialized()).isTrue()
        assertThat(fixture.plugin.isSuspended()).isFalse()
        assertThat(fixture.plugin.reservoirLevel.value!!.cU).isWithin(1.0).of(160.0)
        assertThat(fixture.plugin.batteryLevel.value).isEqualTo(60)
        assertThat(fixture.plugin.serialNumber()).isEqualTo(fixture.pump.serial)

        fixture.pump.suspendOnPump(true)
        fixture.plugin.getPumpStatus("test")
        assertThat(fixture.plugin.isSuspended()).isTrue()

        fixture.emulator.reboot()
        connect()
        fixture.plugin.getPumpStatus("test")
        assertThat(fixture.plugin.reservoirLevel.value).isNull()
        assertThat(fixture.plugin.isSuspended()).isTrue()
    }

    @Test
    fun `code 140 raises an urgent alert, again after an app start`() = runBlocking<Unit> {
        pair()
        fixture.pump.expireKey()

        fixture.plugin.getPumpStatus("test")

        verify(fixture.notificationManager).post(eq(NotificationId.PUMP_ERROR), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), anyOrNull(), any(), anyOrNull())
        assertThat(fixture.plugin.isConfigured()).isFalse()
        clearInvocations(fixture.notificationManager)

        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)

        verify(fixture.notificationManager).post(eq(NotificationId.PUMP_ERROR), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), eq(AlarmSound.ALARM), any(), anyOrNull())
    }

    @Test
    fun `a lost Bluetooth pairing rings`() = runBlocking {
        pair()
        fixture.plugin.disconnect("test")
        fixture.emulator.adapter.removeBond(fixture.pump.address)

        fixture.attempts.ended { fixture.plugin.connect("test") }

        verify(fixture.notificationManager).post(eq(NotificationId.DEVICE_NOT_PAIRED), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), eq(AlarmSound.ALARM), any(), anyOrNull())
        Unit
    }

    @Test
    fun `a removal that reaches the pump ends what AAPS counted and erases the pump`() = runBlocking {
        pair()

        fixture.plugin.removePump().join()

        verify(fixture.pumpSync).connectNewPump(true)
        verify(fixture.notificationManager, never()).post(eq(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED), any<String>(), any(), any<Int>(), anyOrNull(), any(), anyOrNull())
        assertThat(fixture.store.session).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.plugin.isConfigured()).isFalse()
    }

    @Test
    fun `a removal that does not reach the pump removes it anyway and says so`() = runBlocking {
        pair()
        fixture.emulator.setOutOfRange(true)

        fixture.plugin.removePump().join()

        verify(fixture.pumpSync).connectNewPump(true)
        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), anyOrNull(), any(), anyOrNull())
        assertThat(fixture.store.session).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
    }

    @Test
    fun `a removal is shown as running until it ends, once however often it is asked for, and goes on when the screen that started it is gone`() = runBlocking {
        pair()
        val answer = CompletableDeferred<PumpEnactResult>()
        val reaches = Channel<Unit>(Channel.UNLIMITED)
        reach = {
            reaches.send(Unit)
            answer.await()
        }
        val screen = CoroutineScope(Job())
        val started = CompletableDeferred<Job>()
        screen.launch { started.complete(fixture.plugin.removePump()) }
        val removal = started.await()
        assertThat(fixture.plugin.removing.value).isTrue()
        withTimeout(HANG_MILLIS) { reaches.receive() }

        screen.cancel()
        assertThat(fixture.plugin.removePump()).isSameInstanceAs(removal)
        assertThat(fixture.plugin.removing.value).isTrue()
        answer.complete(FakeResult().success(false))
        removal.join()

        assertThat(fixture.plugin.removing.value).isFalse()
        assertThat(reaches.tryReceive().isSuccess).isFalse()
        verify(fixture.pumpSync, times(1)).connectNewPump(true)
        assertThat(fixture.store.session).isNull()
    }

    @Test
    fun `pairing a pump, or another one, ends what AAPS counted from the one before, and another one drops its key`() = runBlocking {
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        verify(fixture.pumpSync).connectNewPump(true)
        pair()
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        verify(fixture.pumpSync, never()).connectNewPump(any())
        assertThat(fixture.store.session).isNotNull()

        fixture.plugin.pairPump(YpsoIdentity("10000001", "EC:2A:F0:00:00:01"), "YpsoPump_10000001")

        verify(fixture.pumpSync).connectNewPump(true)
        assertThat(fixture.store.session).isNull()
        assertThat(fixture.plugin.isConfigured()).isFalse()
    }

    @Test
    fun `a pump with a key is not initialized, nor suspended, until a status was read`() = runBlocking {
        pair()
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        assertThat(fixture.plugin.isConfigured()).isTrue()

        assertThat(fixture.plugin.isInitialized()).isFalse()
        assertThat(fixture.plugin.isSuspended()).isFalse()

        connect()
        fixture.plugin.getPumpStatus("test")
        assertThat(fixture.plugin.isInitialized()).isTrue()
    }

    @Test
    fun `a key check the queue ends without running drops the offered key`() = runBlocking {
        pairWithKeyOffered()
        whenever(fixture.rh.gs(R.string.ypsopump_key_not_checked)).thenReturn("not checked")
        keyCheck = { FakeResult().success(false).comment("timed out") }

        val result = fixture.plugin.verifyOfferedKey()

        assertThat(result.success).isFalse()
        assertThat(result.comment).isEqualTo("not checked")
        assertThat(fixture.logger.lines.single { "key check" in it }).contains("timed out")

        assertThat(fixture.plugin.isConfigured()).isFalse()
        assertThat(fixture.plugin.driver.checkOfferedKey()).isEqualTo(KeyCheck.NotChecked("no key offered"))
    }

    @Test
    fun `a key check whose caller is cancelled before it runs drops the offered key`() = runBlocking {
        pairWithKeyOffered()
        val queued = CompletableDeferred<Unit>()
        keyCheck = {
            queued.complete(Unit)
            awaitCancellation()
        }
        val check = launch(Dispatchers.Default) { fixture.plugin.verifyOfferedKey() }
        queued.await()

        check.cancelAndJoin()

        assertThat(fixture.plugin.isConfigured()).isFalse()
    }

    @Test
    fun `a key check answered by another pump is not taken as verified, and a removal not as reached`() = runBlocking {
        pairWithKeyOffered()
        keyCheck = runByAnotherPump

        assertThat(fixture.plugin.verifyOfferedKey().success).isFalse()

        assertThat(fixture.store.session).isNull()
        assertThat(fixture.plugin.driver.hasKey).isFalse()

        keyCheck = runByThisPump
        pair()
        reach = runByAnotherPump

        fixture.plugin.removePump().join()

        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), anyOrNull(), any(), anyOrNull())
        assertThat(fixture.store.session).isNull()
    }

    @Test
    fun `a removal that ends after the user switched to another pump leaves that pump's records alone`() = runBlocking {
        pair()
        val answer = CompletableDeferred<PumpEnactResult>()
        reach = { answer.await() }
        val removal = fixture.plugin.removePump()

        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        answer.complete(FakeResult().success(true).enacted(false))
        removal.join()

        verify(fixture.pumpSync, never()).connectNewPump(any())
        assertThat(fixture.store.session).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
    }

    @Test
    fun `a pump paired while a removal runs is kept when the removal ends`() = runBlocking {
        pair()
        val answer = CompletableDeferred<PumpEnactResult>()
        val removal = removalWaitingFor(answer)
        val other = YpsoIdentity("10000001", "EC:2A:F0:00:00:01")
        val pairing = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { fixture.plugin.pairPump(other, "YpsoPump_10000001") }
        assertThat(pairing.isActive).isTrue()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isEqualTo(fixture.pump.address)

        answer.complete(FakeResult().success(true))
        removal.join()
        pairing.join()

        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isEqualTo(other.address)
        assertThat(fixture.plugin.driver.address).isEqualTo(other.address)
    }

    @Test
    fun `a pairing that waited for a removal pairs nothing once YpsoPump is no longer the selected pump`() = runBlocking {
        pair()
        val answer = CompletableDeferred<PumpEnactResult>()
        val removal = removalWaitingFor(answer)
        val other = YpsoIdentity("10000001", "EC:2A:F0:00:00:01")
        val pairing = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { fixture.plugin.pairPump(other, "YpsoPump_10000001") }
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isEqualTo(fixture.pump.address)

        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        answer.complete(FakeResult().success(true))
        removal.join()

        assertThat(pairing.await()).isFalse()
        verify(fixture.pumpSync, never()).connectNewPump(any())
        assertThat(fixture.plugin.driver.address).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
    }

    @Test
    fun `a key check left queued by a cancelled caller neither checks nor drops a key offered after it`() = runBlocking {
        pairWithKeyOffered(ByteArray(32) { 1 })
        val queued = CompletableDeferred<CustomCommand>()
        keyCheck = {
            queued.complete(it)
            awaitCancellation()
        }
        val caller = launch(Dispatchers.Default) { fixture.plugin.verifyOfferedKey() }
        val stale = queued.await()
        caller.cancelAndJoin()
        assertThat(fixture.plugin.offerKey(fixture.pump.key)).isEqualTo(KeyOffer.Pending)
        connect()

        assertThat(fixture.plugin.executeCustomCommand(stale)!!.success).isFalse()

        assertThat(fixture.store.session).isNull()
        assertThat(fixture.plugin.isConfigured()).isTrue()
    }

    @Test
    fun `a key check asked for while another is queued waits for it, then checks its own key`() = runTest {
        pairWithKeyOffered(ByteArray(32) { 1 })
        val queued = CompletableDeferred<Unit>()
        val release = CompletableDeferred<PumpEnactResult>()
        var calls = 0
        keyCheck = { command ->
            when {
                keyCheckQueued -> FakeResult().success(false).comment("executing right now")
                synchronized(this@YpsoPumpPluginTest) { calls++ } == 0 -> {
                    keyCheckQueued = true
                    queued.complete(Unit)
                    release.await().also { keyCheckQueued = false }
                }

                else -> runByThisPump(command)
            }
        }
        val first = launch(Dispatchers.Default) { fixture.plugin.verifyOfferedKey() }
        queued.await()
        fixture.plugin.offerKey(fixture.pump.key)
        connect()

        val second = async(start = CoroutineStart.UNDISPATCHED) { fixture.plugin.verifyOfferedKey() }
        assertThat(second.isActive).isTrue()
        release.complete(FakeResult().success(false))
        first.join()

        assertThat(second.await().success).isTrue()
        assertThat(fixture.store.session).isNotNull()
    }

    @Test
    fun `a removal while the phone has no bond with the pump removes it at once and says it was not reached`() = runBlocking {
        pair()
        var reaches = 0
        reach = {
            reaches++
            runByThisPump(it)
        }
        fixture.emulator.adapter.removeBond(fixture.pump.address)

        fixture.plugin.removePump().join()

        assertThat(reaches).isEqualTo(0)
        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), anyOrNull(), any(), anyOrNull())
        verify(fixture.pumpSync).connectNewPump(true)
        assertThat(fixture.store.session).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
    }

    @Test
    fun `a removal while YpsoPump is not the selected pump erases the stored key without trying the pump`() = runBlocking {
        pair()
        var reaches = 0
        reach = {
            reaches++
            runByAnotherPump(it)
        }
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        assertThat(fixture.store.session).isNotNull()

        fixture.plugin.removePump().join()

        assertThat(reaches).isEqualTo(0)
        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), anyOrNull(), any(), anyOrNull())
        verify(fixture.pumpSync, never()).connectNewPump(any())
        assertThat(fixture.store.session).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
    }

    @Test
    fun `a pairing left before its key was verified is undone without trying the pump or raising an alarm`() = runBlocking {
        pairWithKeyOffered()
        clearInvocations(fixture.commandQueue)

        fixture.plugin.abandonPairing(fixture.identity)

        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.stored[YpsoStringNonKey.Name.key]).isNull()
        assertThat(fixture.plugin.driver.address).isNull()
        assertThat(fixture.plugin.isConfigured()).isFalse()
        verify(fixture.commandQueue, never()).customCommand(any())
        verify(fixture.notificationManager, never()).post(any<NotificationId>(), any<String>(), any(), any<Int>(), anyOrNull(), any(), anyOrNull())
        verifyNoInteractions(fixture.uel)
    }

    @Test
    fun `undoing a pairing leaves a pump with a stored key, or one paired since, alone`() = runBlocking {
        pair()

        for (undone in listOf(fixture.identity, YpsoIdentity("10000001", "EC:2A:F0:00:00:01"))) {
            fixture.plugin.abandonPairing(undone)

            assertWithMessage(undone.serial).that(fixture.stored[YpsoStringNonKey.Address.key]).isEqualTo(fixture.pump.address)
            assertWithMessage(undone.serial).that(fixture.store.session).isNotNull()
            assertWithMessage(undone.serial).that(fixture.plugin.driver.hasKey).isTrue()
        }
    }

    @Test
    fun `undoing a pairing while a removal runs leaves the removal to finish`() = runBlocking {
        fixture.emulator.adapter.createBond(fixture.pump.address)
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        val answer = CompletableDeferred<PumpEnactResult>()
        val removal = removalWaitingFor(answer)

        fixture.plugin.abandonPairing(fixture.identity)

        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isEqualTo(fixture.pump.address)
        answer.complete(FakeResult().success(false))
        removal.join()
        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
    }

    @Test
    fun `a key check while YpsoPump is not the selected pump drops the offered key, queues nothing and waits for no earlier one`() = runTest {
        pairWithKeyOffered()
        keyCheckQueued = true
        deselectBeforeStop()
        clearInvocations(fixture.commandQueue)

        val result = withTimeout(2_000) { fixture.plugin.verifyOfferedKey() }

        assertThat(result.success).isFalse()
        verify(fixture.commandQueue, never()).customCommand(any())
        assertThat(fixture.plugin.isConfigured()).isFalse()
        assertThat(fixture.plugin.driver.offered).isNull()
    }

    @Test
    fun `stopping the plugin lets go of the paired pump but not of its stored key, and starting it loads the pump`() = runBlocking {
        assertThat(fixture.plugin.storesKey()).isFalse()
        pairWithKeyOffered()
        assertThat(fixture.plugin.storesKey()).isFalse()
        pair()
        assertThat(fixture.plugin.storesKey()).isTrue()

        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        assertThat(fixture.plugin.driver.address).isNull()
        assertThat(fixture.plugin.isConfigured()).isFalse()
        assertThat(fixture.plugin.storesKey()).isTrue()

        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        assertThat(fixture.plugin.driver.address).isEqualTo(fixture.pump.address)
        assertThat(fixture.plugin.driver.hasKey).isTrue()
    }

    @Test
    fun `a removal asked for after another pump was selected, before this one stopped, does not try the pump`() = runBlocking {
        pair()
        var reaches = 0
        reach = {
            reaches++
            runByAnotherPump(it)
        }
        deselectBeforeStop()

        fixture.plugin.removePump().join()

        assertThat(reaches).isEqualTo(0)
        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED), any<String>(), eq(NotificationLevel.URGENT), any<Int>(), anyOrNull(), any(), anyOrNull())
        assertThat(fixture.store.session).isNull()
    }

    @Test
    fun `a start that comes while a removal erases the pump does not bring the pump back`() = runBlocking {
        pair()
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        var starter: Thread? = null
        fixture.store.onCommit = { session ->
            if (session == null && starter == null) {
                starter = Thread { fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, true) }.also { it.start() }
                awaitAThreadBlockedOnALockHeldHere()
            }
        }

        fixture.plugin.removePump().join()
        starter!!.join()

        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.plugin.driver.address).isNull()
    }

    @Test
    fun `a key check that waited for an earlier one queues nothing once YpsoPump is no longer the selected pump`() = runTest {
        pairWithKeyOffered()
        keyCheckQueued = true
        val check = async(start = CoroutineStart.UNDISPATCHED) { fixture.plugin.verifyOfferedKey() }

        deselectBeforeStop()
        keyCheckQueued = false
        val result = check.await()

        verify(fixture.commandQueue, never()).customCommand(any())
        assertThat(result.success).isFalse()
    }

    @Test
    fun `a key check that waited for an earlier one queues nothing once its key was dropped`() = runTest {
        whenever(fixture.rh.gs(R.string.ypsopump_key_none_offered)).thenReturn("no key waiting")
        pairWithKeyOffered()
        keyCheckQueued = true
        val check = async(start = CoroutineStart.UNDISPATCHED) { fixture.plugin.verifyOfferedKey() }

        fixture.plugin.abandonPairing(fixture.identity)
        keyCheckQueued = false
        val result = check.await()

        verify(fixture.commandQueue, never()).customCommand(any())
        assertThat(result.comment).isEqualTo("no key waiting")
    }

    @Test
    fun `a key check whose caller is cancelled while it waits for an earlier one drops its key`() = runTest {
        pairWithKeyOffered()
        keyCheckQueued = true
        val check = launch(start = CoroutineStart.UNDISPATCHED) { fixture.plugin.verifyOfferedKey() }

        check.cancelAndJoin()
        keyCheckQueued = false

        verify(fixture.commandQueue, never()).customCommand(any())
        assertThat(fixture.plugin.isConfigured()).isFalse()
    }

    @Test
    fun `a pairing whose caller is cancelled while it waits for a removal pairs nothing`() = runBlocking {
        pair()
        val answer = CompletableDeferred<PumpEnactResult>()
        val removal = removalWaitingFor(answer)
        val other = YpsoIdentity("10000001", "EC:2A:F0:00:00:01")
        val pairing = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { fixture.plugin.pairPump(other, "YpsoPump_10000001") }

        pairing.cancelAndJoin()
        answer.complete(FakeResult().success(true))
        removal.join()

        assertThat(fixture.stored[YpsoStringNonKey.Address.key]).isNull()
        assertThat(fixture.plugin.driver.address).isNull()
    }
}
