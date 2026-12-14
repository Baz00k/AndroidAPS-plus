package app.aaps.pump.ypsopump.ble

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import app.aaps.core.interfaces.pump.ble.BleTransport
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoWriteStatus
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.GattStep
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.writeMessage
import app.aaps.shared.tests.ble.BleTransportContract
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.robolectric.Shadows.shadowOf
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The shared contract, run with `reportsThroughListener = false`: the generic write and notification enable have no
 * single YpsoPump characteristic to act on. The typed cases below replace the five listener cases it skips:
 * link up and down, discovery, notification enable, a notification reaching its reader, a write reaching its
 * characteristic. A fake pump sits between Robolectric's GATT and the transport's callback and answers each operation
 * when, and with what status, the test says.
 */
class YpsoBleTransportContractTest : BleTransportContract() {

    override val profile = GattProfile(
        service = UUID.fromString(YpsoCharacteristic.CONTROL_SERVICE),
        notify = uuid(YpsoCharacteristic.BOLUS_NOTIFICATION),
        write = uuid(YpsoCharacteristic.BOLUS_START_STOP)
    )
    override val advertisedName = "YpsoPump_10123456"
    override val reportsThroughListener = false

    override fun createTransport(context: Context, adapter: BluetoothAdapter): BleTransport = YpsoBleTransportImpl(context, mock())

    private val ypso get() = transport as YpsoBleTransportImpl

    // ---- Connecting -------------------------------------------------------------------------------

    @Test
    fun aBondedPumpConnectsAndEveryCharacteristicIsFound() = runTest {
        val pump = FakePump()
        val connect = connecting()
        pump.attach()
        assertEquals(GattLink.Connecting, ypso.link.value)

        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()

        assertEquals(GattConnect.Ready, connect.await())
        assertEquals(GattLink.Ready, ypso.link.value)
        assertTrue(transport.gatt.findCharacteristics())
    }

    @Test
    fun withoutABondNothingIsOpened() = runTest {
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDING)

        assertEquals(GattConnect.NotBonded, ypso.connect(ADDRESS))
        assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
        assertEquals(GattLink.Closed, ypso.link.value)
    }

    @Test
    fun withoutThePermissionTheConnectIsRefused() = runTest {
        shadowOf(context).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)

        assertEquals(GattConnect.Refused, ypso.connect(ADDRESS))
        assertEquals(GattConnect.Refused, ypso.connect("not an address"))
        assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
    }

    @Test
    fun aFailedConnectionTellsItsStatus() = runTest {
        val pump = FakePump()
        val connect = connecting()
        pump.attach()

        pump.connectionChanged(133, BluetoothProfile.STATE_DISCONNECTED)
        runCurrent()

        assertEquals(GattConnect.Status(GattStep.CONNECTION, 133), connect.await())
        assertTrue(shadowOf(pump.gatt).isClosed)
        assertEquals(GattLink.Closed, ypso.link.value)
    }

    @Test
    fun aFailedDiscoveryTellsItsStatus() = runTest {
        val pump = FakePump(answersDiscovery = false)
        val connect = connecting()
        pump.attach()
        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()

        pump.real.onServicesDiscovered(pump.gatt, 129)
        runCurrent()

        assertEquals(GattConnect.Status(GattStep.SERVICE_DISCOVERY, 129), connect.await())
        assertTrue(shadowOf(pump.gatt).isClosed)
    }

    @Test
    fun aDropDuringDiscoveryTellsItsStatusAndStep() = runTest {
        val pump = FakePump(answersDiscovery = false)
        val connect = connecting()
        pump.attach()
        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()

        pump.connectionChanged(19, BluetoothProfile.STATE_DISCONNECTED)
        runCurrent()

        assertEquals(GattConnect.Status(GattStep.SERVICE_DISCOVERY, 19), connect.await())
    }

    @Test
    fun aPumpWithoutACharacteristicIsIncomplete() = runTest {
        val pump = FakePump(absent = setOf(YpsoCharacteristic.EXTENDED_READ))
        val connect = connecting()
        pump.attach()

        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()

        assertEquals(GattConnect.Incomplete(setOf(YpsoCharacteristic.EXTENDED_READ)), connect.await())
        assertTrue(shadowOf(pump.gatt).isClosed)
        assertEquals(GattLink.Closed, ypso.link.value)
    }

    @Test
    fun aRefusedDiscoveryIsRefused() = runTest {
        val connect = connecting()
        val gatt = shadowOf(device).bluetoothGatts.single()

        shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()

        assertEquals(GattConnect.Refused, connect.await())
        assertTrue(shadowOf(gatt).isClosed)
    }

    @Test
    fun aConnectionWithoutAnswerEndsAndALateAnswerIsIgnored() = runTest {
        val pump = FakePump()
        val connect = connecting()
        pump.attach()

        advanceTimeBy(YpsoBleTransportImpl.CALLBACK_TIMEOUT_MILLIS + 1)

        assertEquals(GattConnect.NoCallback(GattStep.CONNECTION), connect.await())
        assertTrue(shadowOf(pump.gatt).isClosed)
        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()
        assertEquals(GattLink.Closed, ypso.link.value)
    }

    @Test
    fun aDiscoveryWithoutAnswerEnds() = runTest {
        val pump = FakePump(answersDiscovery = false)
        val connect = connecting()
        pump.attach()
        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()

        advanceTimeBy(YpsoBleTransportImpl.CALLBACK_TIMEOUT_MILLIS + 1)

        assertEquals(GattConnect.NoCallback(GattStep.SERVICE_DISCOVERY), connect.await())
        assertTrue(shadowOf(pump.gatt).isClosed)
    }

    // ---- The link while nothing is in flight -------------------------------------------------------

    @Test
    fun aDropWithNoOperationInFlightIsObservedWithItsStatus() = runTest {
        val pump = ready()

        pump.connectionChanged(8, BluetoothProfile.STATE_DISCONNECTED)

        assertEquals(GattLink.Dropped(8), ypso.link.value)
        assertTrue(shadowOf(pump.gatt).isClosed)
        assertTrue(pump.requests.isEmpty())
    }

    @Test
    fun closeEndsAReadyLink() = runTest {
        val pump = ready()

        transport.gatt.close()

        assertEquals(GattLink.Closed, ypso.link.value)
        assertTrue(shadowOf(pump.gatt).isClosed)
    }

    // ---- Reads ------------------------------------------------------------------------------------

    @Test
    fun aReadOfANamedCharacteristicReturnsItsBytes() = runTest {
        val pump = ready()
        val read = async { ypso.read(YpsoCharacteristic.SETTING_VALUE) }
        runCurrent()

        assertEquals(listOf(Request(Op.READ, YpsoCharacteristic.SETTING_VALUE)), pump.requests.map { it.request })
        pump.answerRead(YpsoCharacteristic.SETTING_VALUE, byteArrayOf(1, 2, 3), BluetoothGatt.GATT_SUCCESS)
        runCurrent()

        assertArrayEquals(byteArrayOf(1, 2, 3), (read.await() as GattRead.Value).bytes)
    }

    @Test
    fun aReadStatusIsReturned() = runTest {
        val pump = ready()
        val read = async { ypso.read(YpsoCharacteristic.SETTING_VALUE) }
        runCurrent()

        pump.answerRead(YpsoCharacteristic.SETTING_VALUE, ByteArray(0), 131)
        runCurrent()

        assertEquals(GattRead.Status(131), read.await())
    }

    @Test
    fun aDisconnectWhileAReadIsPendingIsNoCallback() = runTest {
        val pump = ready()
        val read = async { ypso.read(YpsoCharacteristic.SYSTEM_STATUS) }
        runCurrent()

        pump.connectionChanged(8, BluetoothProfile.STATE_DISCONNECTED)
        runCurrent()

        assertEquals(GattRead.NoCallback, read.await())
        assertEquals(GattLink.Dropped(8), ypso.link.value)
    }

    @Test
    fun aReadWithoutAnswerIsNoCallback() = runTest {
        ready()
        val read = async { ypso.read(YpsoCharacteristic.SYSTEM_STATUS) }

        advanceTimeBy(YpsoBleTransportImpl.CALLBACK_TIMEOUT_MILLIS + 1)

        assertEquals(GattRead.NoCallback, read.await())
        assertEquals(GattLink.Abandoned, ypso.link.value)
    }

    // ---- Writes -----------------------------------------------------------------------------------

    @Test
    fun aWriteGoesToItsCharacteristicAndReportsItsCallback() = runTest {
        val pump = ready()
        val write = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(5, 6, 7)) }
        runCurrent()

        val sent = pump.requests.single()
        assertEquals(Request(Op.WRITE, YpsoCharacteristic.BOLUS_START_STOP), sent.request)
        assertArrayEquals(byteArrayOf(5, 6, 7), sent.value)
        pump.answerWrite(YpsoCharacteristic.BOLUS_START_STOP, BluetoothGatt.GATT_SUCCESS)
        runCurrent()

        assertEquals(GattWrite.Success, write.await())
    }

    @Test
    fun aMultiFrameWriteReportsTheFinalFramesStatus() = runTest {
        val pump = ready()
        val message = ByteArray(45) { it.toByte() }
        val write = async { ypso.writeMessage(YpsoCharacteristic.SETTING_ID, message) }
        runCurrent()

        val statuses = listOf(BluetoothGatt.GATT_SUCCESS, BluetoothGatt.GATT_SUCCESS, 139)
        statuses.forEach { status ->
            pump.answerWrite(YpsoCharacteristic.SETTING_ID, status)
            runCurrent()
        }

        assertEquals(MessageWrite.FinalFrameStatus(YpsoWriteStatus.COUNTER_BELOW_FLOOR), write.await())
        assertEquals(3, pump.requests.size)
        assertTrue(pump.requests.all { it.request == Request(Op.WRITE, YpsoCharacteristic.SETTING_ID) })
        assertArrayEquals(message, pump.requests.flatMap { it.value.drop(1) }.toByteArray())
    }

    @Test
    fun aDisconnectWhileAWriteCallbackIsPendingIsNoCallback() = runTest {
        val pump = ready()
        val write = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)) }
        runCurrent()

        pump.connectionChanged(8, BluetoothProfile.STATE_DISCONNECTED)
        runCurrent()

        assertEquals(GattWrite.NoCallback, write.await())
        assertEquals(GattLink.Dropped(8), ypso.link.value)
        assertEquals(1, pump.requests.size)
    }

    @Test
    fun aWriteWithoutAnswerIsNoCallbackAndClosesTheLink() = runTest {
        val pump = ready()
        val write = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)) }

        advanceTimeBy(YpsoBleTransportImpl.CALLBACK_TIMEOUT_MILLIS + 1)

        assertEquals(GattWrite.NoCallback, write.await())
        assertEquals(GattLink.Abandoned, ypso.link.value)
        assertTrue(shadowOf(pump.gatt).isClosed)
        assertEquals(1, pump.requests.size)
    }

    @Test
    fun aLateCallbackAfterTheTimeoutAnswersNothing() = runTest {
        val old = ready()
        val timedOut = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)) }
        advanceTimeBy(YpsoBleTransportImpl.CALLBACK_TIMEOUT_MILLIS + 1)
        assertEquals(GattWrite.NoCallback, timedOut.await())

        val pump = ready()
        val next = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(2)) }
        runCurrent()
        old.answerWrite(YpsoCharacteristic.BOLUS_START_STOP, BluetoothGatt.GATT_SUCCESS)
        runCurrent()
        assertFalse("answered by the late callback", next.isCompleted)

        pump.answerWrite(YpsoCharacteristic.BOLUS_START_STOP, 130)
        runCurrent()

        assertEquals(GattWrite.Status(130), next.await())
        assertEquals(GattLink.Ready, ypso.link.value)
    }

    @Test
    fun aCallbackForADifferentCharacteristicAnswersNothing() = runTest {
        val pump = ready()
        val write = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)) }
        runCurrent()

        pump.answerWrite(YpsoCharacteristic.SETTING_ID, BluetoothGatt.GATT_SUCCESS)
        pump.answerRead(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(0), BluetoothGatt.GATT_SUCCESS)
        runCurrent()
        assertFalse("answered by another callback", write.isCompleted)

        pump.answerWrite(YpsoCharacteristic.BOLUS_START_STOP, 135)
        runCurrent()

        assertEquals(GattWrite.Status(135), write.await())
    }

    @Test
    fun anOperationWhileDisconnectedIsNoCallbackAndSendsNothing() = runTest {
        assertEquals(GattWrite.NoCallback, ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)))
        assertEquals(GattRead.NoCallback, ypso.read(YpsoCharacteristic.SYSTEM_STATUS))
        assertEquals(GattWrite.NoCallback, ypso.enableNotifications(YpsoCharacteristic.BOLUS_NOTIFICATION))

        val pump = ready()
        pump.connectionChanged(8, BluetoothProfile.STATE_DISCONNECTED)

        assertEquals(GattWrite.NoCallback, ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)))
        assertTrue(pump.requests.isEmpty())
        assertNull(shadowOf(pump.gatt).latestWrittenBytes)
    }

    @Test
    fun twoOperationsRequestedAtOnceGoOutOneAfterTheOther() = runTest {
        val pump = ready()
        val first = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)) }
        val second = async { ypso.write(YpsoCharacteristic.SETTING_ID, byteArrayOf(2)) }
        val third = async { ypso.read(YpsoCharacteristic.SYSTEM_STATUS) }
        runCurrent()

        assertEquals(listOf(Request(Op.WRITE, YpsoCharacteristic.BOLUS_START_STOP)), pump.requests.map { it.request })
        pump.answerWrite(YpsoCharacteristic.BOLUS_START_STOP, BluetoothGatt.GATT_SUCCESS)
        runCurrent()
        assertEquals(GattWrite.Success, first.await())
        assertEquals(Request(Op.WRITE, YpsoCharacteristic.SETTING_ID), pump.requests.last().request)
        assertEquals(2, pump.requests.size)
        pump.answerWrite(YpsoCharacteristic.SETTING_ID, 139)
        runCurrent()
        assertEquals(GattWrite.Status(139), second.await())
        assertEquals(Request(Op.READ, YpsoCharacteristic.SYSTEM_STATUS), pump.requests.last().request)
        pump.answerRead(YpsoCharacteristic.SYSTEM_STATUS, byteArrayOf(9), BluetoothGatt.GATT_SUCCESS)
        runCurrent()

        assertArrayEquals(byteArrayOf(9), (third.await() as GattRead.Value).bytes)
        assertEquals(3, pump.requests.size)
    }

    @Test
    fun aWriteAndroidRefusesToStartIsNoCallbackAndNotRepeated() = runTest {
        val pump = ready()
        shadowOf(pump.gatt).setWriteCharacteristicResult(BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY)

        assertEquals(GattWrite.NoCallback, ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)))
        assertTrue(pump.requests.isEmpty())
        assertEquals(GattLink.Ready, ypso.link.value)
    }

    @Test
    fun aCancelledCallerLeavesNoOperationForALateCallback() = runTest {
        val pump = ready()
        val write = async { ypso.write(YpsoCharacteristic.BOLUS_START_STOP, byteArrayOf(1)) }
        runCurrent()

        write.cancel()
        runCurrent()

        assertEquals(GattLink.Abandoned, ypso.link.value)
        assertTrue(shadowOf(pump.gatt).isClosed)
    }

    // ---- Notifications ----------------------------------------------------------------------------

    @Test
    fun enablingNotificationsWritesTheDescriptorAndReportsItsCallback() = runTest {
        val pump = ready()
        val enable = async { ypso.enableNotifications(YpsoCharacteristic.BOLUS_NOTIFICATION) }
        runCurrent()

        val sent = pump.requests.single()
        assertEquals(Request(Op.DESCRIPTOR, YpsoCharacteristic.BOLUS_NOTIFICATION), sent.request)
        assertArrayEquals(byteArrayOf(1, 0), sent.value)
        pump.answerDescriptor(YpsoCharacteristic.BOLUS_NOTIFICATION, 5)
        runCurrent()

        assertEquals(GattWrite.Status(5), enable.await())
    }

    @Test
    fun eachNotificationReachesOnlyItsCharacteristicsReaders() = runTest {
        val pump = ready()
        val bolus = CopyOnWriteArrayList<ByteArray>()
        val status = CopyOnWriteArrayList<ByteArray>()
        val readers = listOf(
            launch { ypso.notifications(YpsoCharacteristic.BOLUS_NOTIFICATION).collect { bolus += it } },
            launch { ypso.notifications(YpsoCharacteristic.SYSTEM_STATUS).collect { status += it } }
        )
        runCurrent()

        pump.notify(YpsoCharacteristic.BOLUS_NOTIFICATION, byteArrayOf(1, 2))
        pump.notify(YpsoCharacteristic.SYSTEM_STATUS, byteArrayOf(3))
        pump.notify(YpsoCharacteristic.BOLUS_NOTIFICATION, byteArrayOf(4))
        runCurrent()

        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(4)), bolus.map { it.toList() })
        assertEquals(listOf(listOf<Byte>(3)), status.map { it.toList() })
        readers.forEach { it.cancel() }
    }

    // ---- The fake pump ----------------------------------------------------------------------------

    private enum class Op { READ, WRITE, DESCRIPTOR }

    private data class Request(val op: Op, val characteristic: YpsoCharacteristic)

    private class Sent(val request: Request, val value: ByteArray)

    private fun TestScope.connecting(): Deferred<GattConnect> = async { ypso.connect(ADDRESS) }.also { runCurrent() }

    private suspend fun TestScope.ready(): FakePump {
        val pump = FakePump()
        val connect = connecting()
        pump.attach()
        pump.connectionChanged(BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        runCurrent()
        assertEquals(GattConnect.Ready, connect.await())
        return pump
    }

    /** Stands between Robolectric's GATT and the transport's callback; answers only when the test says. */
    private inner class FakePump(private val answersDiscovery: Boolean = true, private val absent: Set<YpsoCharacteristic> = emptySet()) {

        lateinit var gatt: BluetoothGatt
        lateinit var real: BluetoothGattCallback
        val requests = CopyOnWriteArrayList<Sent>()
        private val characteristics = mutableMapOf<YpsoCharacteristic, BluetoothGattCharacteristic>()

        fun attach() {
            gatt = shadowOf(device).bluetoothGatts.last()
            real = shadowOf(gatt).gattCallback
            shadowOf(gatt).setGattCallback(interceptor)
            services().forEach { shadowOf(gatt).addDiscoverableService(it) }
        }

        fun connectionChanged(status: Int, state: Int) = real.onConnectionStateChange(gatt, status, state)

        fun answerWrite(characteristic: YpsoCharacteristic, status: Int) = real.onCharacteristicWrite(gatt, characteristics.getValue(characteristic), status)

        fun answerRead(characteristic: YpsoCharacteristic, value: ByteArray, status: Int) =
            real.onCharacteristicRead(gatt, characteristics.getValue(characteristic), value, status)

        fun answerDescriptor(characteristic: YpsoCharacteristic, status: Int) =
            real.onDescriptorWrite(gatt, characteristics.getValue(characteristic).getDescriptor(CCCD), status)

        fun notify(characteristic: YpsoCharacteristic, value: ByteArray) = real.onCharacteristicChanged(gatt, characteristics.getValue(characteristic), value)

        private fun record(op: Op, uuid: UUID, value: ByteArray?) {
            requests += Sent(Request(op, YpsoCharacteristic.entries.single { uuid(it) == uuid }), value ?: ByteArray(0))
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        private val interceptor = object : BluetoothGattCallback() {

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (answersDiscovery) real.onServicesDiscovered(gatt, status)
            }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
                record(Op.WRITE, characteristic.uuid, shadowOf(gatt).latestWrittenBytes)

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
                record(Op.DESCRIPTOR, descriptor.characteristic.uuid, descriptor.value)

            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
                record(Op.READ, characteristic.uuid, null)

            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
                record(Op.READ, characteristic.uuid, null)
        }

        private fun services(): List<BluetoothGattService> {
            val control = BluetoothGattService(UUID.fromString(YpsoCharacteristic.CONTROL_SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val extended = BluetoothGattService(UUID.fromString(YpsoCharacteristic.EXTENDED_READ_SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val other = BluetoothGattService(UUID.fromString(OTHER_SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            (YpsoCharacteristic.entries - absent).forEach { wanted ->
                val characteristic = BluetoothGattCharacteristic(uuid(wanted), PROPERTIES, PERMISSIONS)
                characteristic.addDescriptor(BluetoothGattDescriptor(CCCD, PERMISSIONS))
                // Robolectric hands a read to the callback only when the characteristic holds a value.
                @Suppress("DEPRECATION")
                characteristic.value = ByteArray(0)
                characteristics[wanted] = characteristic
                when (wanted) {
                    YpsoCharacteristic.SYSTEM_STATUS, YpsoCharacteristic.BOLUS_STATUS, YpsoCharacteristic.CONTROL_SERVICE_VERSION -> control
                    YpsoCharacteristic.EXTENDED_READ                                                                       -> extended
                    else                                                                                                    -> other
                }.addCharacteristic(characteristic)
                shadowOf(gatt).allowCharacteristicNotification(characteristic)
            }
            return listOf(control, extended, other)
        }
    }

    private companion object {

        const val OTHER_SERVICE = "0000feda-0000-1000-8000-00805f9b34fb"
        const val PROPERTIES = BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY
        const val PERMISSIONS = BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE

        fun uuid(characteristic: YpsoCharacteristic): UUID = UUID.fromString(characteristic.uuid)
    }
}
