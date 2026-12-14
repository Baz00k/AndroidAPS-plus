package app.aaps.pump.ypsopump.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleGatt
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.core.interfaces.pump.ble.BondState
import app.aaps.core.interfaces.pump.ble.PairingState
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.core.utils.extensions.connectGattCompat
import app.aaps.core.utils.extensions.safeEnable
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.GattStep
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * The only YpsoPump code that touches `BluetoothGatt`. Each operation returns what its callback said, or `NoCallback`
 * when none came; nothing is repeated, nothing reconnects, and one operation is in flight at a time.
 */
@SuppressLint("MissingPermission")
class YpsoBleTransportImpl(
    private val context: Context,
    private val aapsLogger: AAPSLogger
) : YpsoBleTransport {

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter

    private val lock = Any()
    private val operations = Mutex()
    private val connects = Mutex()
    private var current: Connection? = null
    private var pending: Pending? = null
    private val _link = MutableStateFlow<GattLink>(GattLink.Closed)
    override val link: StateFlow<GattLink> = _link.asStateFlow()
    private val notified = YpsoCharacteristic.entries.associateWith {
        MutableSharedFlow<ByteArray>(extraBufferCapacity = NOTIFICATION_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    private sealed interface Phase {
        data class Answered(val status: Int) : Phase
        data class Dropped(val status: Int) : Phase

        /** Closed by the caller or by a newer connect before the callback came. */
        data object Closed : Phase
    }

    private class Connection(val gatt: BluetoothGatt) {

        val connected = CompletableDeferred<Phase>()
        val discovered = CompletableDeferred<Phase>()
        var ready = false
        var found: Map<YpsoCharacteristic, BluetoothGattCharacteristic> = emptyMap()
    }

    private enum class Kind { READ, WRITE, DESCRIPTOR }

    private class Answer(val status: Int, val value: ByteArray?)

    private class Pending(val gatt: BluetoothGatt, val kind: Kind, val uuid: UUID) {

        /** Null when no callback came. */
        val answer = CompletableDeferred<Answer?>()
    }

    override val adapter: BleAdapter = Adapter()
    override val scanner: BleScanner = Scanner()
    override val gatt: BleGatt = Gatt()

    private val _pairingState = MutableStateFlow(PairingState())
    override val pairingState: StateFlow<PairingState> = _pairingState

    override fun updatePairingState(state: PairingState) {
        _pairingState.value = state
    }

    /** Never called: the link is [link], data comes back from each typed operation. */
    override fun setListener(listener: BleTransportListener?) = Unit

    override suspend fun connect(address: String): GattConnect = connects.withLock {
        val connection = when (val opened = open(address)) {
            is Opened.Not -> return@withLock opened.result
            is Opened.Yes -> opened.connection
        }
        val result = establish(connection)
        synchronized(lock) {
            if (current !== connection) return@withLock result
            if (result == GattConnect.Ready) {
                connection.ready = true
                _link.value = GattLink.Ready
            } else {
                closeLocked(GattLink.Closed)
            }
        }
        if (result != GattConnect.Ready) aapsLogger.warn(LTag.PUMPBTCOMM, "YpsoPump connect ended $result")
        result
    }

    private suspend fun establish(connection: Connection): GattConnect {
        when (val phase = withTimeoutOrNull(CALLBACK_TIMEOUT_MILLIS) { connection.connected.await() }) {
            null, Phase.Closed -> return GattConnect.NoCallback(GattStep.CONNECTION)
            is Phase.Dropped   -> return GattConnect.Status(GattStep.CONNECTION, phase.status)
            is Phase.Answered  -> if (phase.status != BluetoothGatt.GATT_SUCCESS) return GattConnect.Status(GattStep.CONNECTION, phase.status)
        }
        if (!connection.gatt.discoverServices()) return GattConnect.Refused
        when (val phase = withTimeoutOrNull(CALLBACK_TIMEOUT_MILLIS) { connection.discovered.await() }) {
            null, Phase.Closed -> return GattConnect.NoCallback(GattStep.SERVICE_DISCOVERY)
            is Phase.Dropped   -> return GattConnect.Status(GattStep.SERVICE_DISCOVERY, phase.status)
            is Phase.Answered  -> if (phase.status != BluetoothGatt.GATT_SUCCESS) return GattConnect.Status(GattStep.SERVICE_DISCOVERY, phase.status)
        }
        val missing = synchronized(lock) { YpsoCharacteristic.entries.toSet() - connection.found.keys }
        return if (missing.isEmpty()) GattConnect.Ready else GattConnect.Incomplete(missing)
    }

    private sealed interface Opened {
        class Yes(val connection: Connection) : Opened
        class Not(val result: GattConnect) : Opened
    }

    private fun open(address: String): Opened {
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return Opened.Not(GattConnect.Refused)
        val device = device(address) ?: return Opened.Not(GattConnect.Refused)
        if (device.bondState != BluetoothDevice.BOND_BONDED) return Opened.Not(GattConnect.NotBonded)
        synchronized(lock) {
            closeLocked(GattLink.Connecting)
            val gatt = device.connectGattCompat(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                _link.value = GattLink.Closed
                return Opened.Not(GattConnect.Refused)
            }
            return Opened.Yes(Connection(gatt).also { current = it })
        }
    }

    override suspend fun read(characteristic: YpsoCharacteristic): GattRead {
        val answer = operate(Kind.READ, characteristic) { gatt, target -> gatt.readCharacteristic(target) } ?: return GattRead.NoCallback
        return if (answer.status == BluetoothGatt.GATT_SUCCESS) GattRead.Value(answer.value ?: ByteArray(0)) else GattRead.Status(answer.status)
    }

    override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite {
        val bytes = value.copyOf()
        return operate(Kind.WRITE, characteristic) { gatt, target -> startWrite(gatt, target, bytes) }.toGattWrite()
    }

    override suspend fun enableNotifications(characteristic: YpsoCharacteristic): GattWrite =
        operate(Kind.DESCRIPTOR, characteristic) { gatt, target ->
            val descriptor = target.getDescriptor(UUID.fromString(YpsoCharacteristic.CLIENT_CHARACTERISTIC_CONFIG))
            descriptor != null && gatt.setCharacteristicNotification(target, true) && startDescriptorWrite(gatt, descriptor)
        }.toGattWrite()

    override fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray> = notified.getValue(characteristic).asSharedFlow()

    private fun Answer?.toGattWrite(): GattWrite = when {
        this == null                         -> GattWrite.NoCallback
        status == BluetoothGatt.GATT_SUCCESS -> GattWrite.Success
        else                                 -> GattWrite.Status(status)
    }

    /** Null when no callback came: no ready link, Android refused to start, the link dropped or the time ran out. */
    private suspend fun operate(kind: Kind, characteristic: YpsoCharacteristic, start: (BluetoothGatt, BluetoothGattCharacteristic) -> Boolean): Answer? =
        operations.withLock {
            val (operation, target) = synchronized(lock) {
                val connection = current?.takeIf { it.ready } ?: return@withLock null
                val target = connection.found[characteristic] ?: return@withLock null
                Pending(connection.gatt, kind, target.uuid).also { pending = it } to target
            }
            try {
                val started = try {
                    start(operation.gatt, target)
                } catch (e: SecurityException) {
                    aapsLogger.error(LTag.PUMPBTCOMM, "YpsoPump $kind of $characteristic not permitted", e)
                    false
                }
                if (!started) {
                    aapsLogger.warn(LTag.PUMPBTCOMM, "YpsoPump $kind of $characteristic refused by Android")
                    operation.answer.complete(null)
                    return@withLock null
                }
                withTimeoutOrNull(CALLBACK_TIMEOUT_MILLIS) { operation.answer.await() } ?: run {
                    if (operation.answer.complete(null)) abandon(operation.gatt)
                    operation.answer.await()
                }
            } finally {
                if (operation.answer.complete(null)) abandon(operation.gatt)
                synchronized(lock) { if (pending === operation) pending = null }
            }
        }

    /** A callback that comes after its operation was given up must not answer a later one, so the link is closed. */
    private fun abandon(gatt: BluetoothGatt) {
        synchronized(lock) {
            if (current?.gatt === gatt) closeLocked(GattLink.Abandoned)
        }
        aapsLogger.warn(LTag.PUMPBTCOMM, "YpsoPump operation got no callback; link closed")
    }

    private fun closeLocked(next: GattLink) {
        current?.let { connection ->
            connection.gatt.close()
            connection.connected.complete(Phase.Closed)
            connection.discovered.complete(Phase.Closed)
        }
        current = null
        pending?.answer?.complete(null)
        pending = null
        _link.value = next
    }

    @Suppress("DEPRECATION")
    private fun startWrite(gatt: BluetoothGatt, target: BluetoothGattCharacteristic, value: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            gatt.writeCharacteristic(target, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        else {
            target.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            target.value = value
            gatt.writeCharacteristic(target)
        }

    @Suppress("DEPRECATION")
    private fun startDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            gatt.writeDescriptor(descriptor, YpsoCharacteristic.ENABLE_NOTIFICATION) == BluetoothStatusCodes.SUCCESS
        else {
            descriptor.value = YpsoCharacteristic.ENABLE_NOTIFICATION
            gatt.writeDescriptor(descriptor)
        }

    private fun settle(gatt: BluetoothGatt, kind: Kind, uuid: UUID, answer: Answer) {
        synchronized(lock) {
            val operation = pending ?: return
            if (operation.gatt !== gatt || operation.kind != kind || operation.uuid != uuid) return
            pending = null
            operation.answer.complete(answer)
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            synchronized(lock) {
                val connection = current
                if (connection?.gatt !== gatt) {
                    gatt.close()
                    return
                }
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    connection.connected.complete(Phase.Answered(status))
                    return
                }
                if (status == BluetoothGatt.GATT_SUCCESS && newState != BluetoothProfile.STATE_DISCONNECTED) return
                val wasReady = connection.ready
                connection.connected.complete(Phase.Dropped(status))
                connection.discovered.complete(Phase.Dropped(status))
                closeLocked(if (wasReady) GattLink.Dropped(status) else GattLink.Closed)
            }
            aapsLogger.warn(LTag.PUMPBTCOMM, "YpsoPump link down, status $status, state $newState")
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            synchronized(lock) {
                val connection = current?.takeIf { it.gatt === gatt } ?: return
                if (status == BluetoothGatt.GATT_SUCCESS) connection.found = characteristicsOf(gatt)
                connection.discovered.complete(Phase.Answered(status))
            }
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            settle(gatt, Kind.READ, characteristic.uuid, Answer(status, value.copyOf()))

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            settle(gatt, Kind.READ, characteristic.uuid, Answer(status, characteristic.value?.copyOf()))

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            settle(gatt, Kind.WRITE, characteristic.uuid, Answer(status, null))

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
            settle(gatt, Kind.DESCRIPTOR, descriptor.characteristic.uuid, Answer(status, null))

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) =
            notify(gatt, characteristic.uuid, value)

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) =
            notify(gatt, characteristic.uuid, characteristic.value ?: ByteArray(0))
    }

    private fun notify(gatt: BluetoothGatt, uuid: UUID, value: ByteArray) {
        val source = synchronized(lock) {
            current?.takeIf { it.gatt === gatt }?.found?.entries?.firstOrNull { it.value.uuid == uuid }?.key
        } ?: return
        notified.getValue(source).tryEmit(value.copyOf())
    }

    private fun characteristicsOf(gatt: BluetoothGatt): Map<YpsoCharacteristic, BluetoothGattCharacteristic> {
        val offered = gatt.services.flatMap { it.characteristics }
        return YpsoCharacteristic.entries.mapNotNull { wanted ->
            offered.firstOrNull { it.uuid == UUID.fromString(wanted.uuid) }?.let { wanted to it }
        }.toMap()
    }

    private fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun device(address: String): BluetoothDevice? =
        if (BluetoothAdapter.checkBluetoothAddress(address)) bluetoothAdapter?.getRemoteDevice(address) else null

    private inner class Adapter : BleAdapter {

        override fun enable() {
            bluetoothAdapter?.safeEnable()
        }

        override fun getDeviceName(address: String): String? =
            if (hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) device(address)?.name else null

        override fun isDeviceBonded(address: String): Boolean = bondState(address) != BondState.NONE

        override fun bondState(address: String): BondState {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return BondState.NONE
            return when (device(address)?.bondState) {
                BluetoothDevice.BOND_BONDED  -> BondState.BONDED
                BluetoothDevice.BOND_BONDING -> BondState.BONDING
                else                         -> BondState.NONE
            }
        }

        override fun createBond(address: String): Boolean =
            hasPermission(Manifest.permission.BLUETOOTH_CONNECT) && device(address)?.createBond() == true

        override fun removeBond(address: String) {
            if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return
            val device = device(address) ?: return
            try {
                device.javaClass.getMethod("removeBond").invoke(device)
            } catch (e: Exception) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Removing the YpsoPump bond failed", e)
            }
        }
    }

    private inner class Scanner : BleScanner {

        private val found = MutableSharedFlow<ScannedDevice>(extraBufferCapacity = NOTIFICATION_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        override val scannedDevices: SharedFlow<ScannedDevice> = found
        private var scanCallback: ScanCallback? = null

        override fun startScan() {
            if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN) || !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) return
            val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return
            stopScan()
            val started = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val name = result.device?.name ?: return
                    if (name.startsWith(ADVERTISED_NAME_PREFIX)) found.tryEmit(ScannedDevice(name, result.device.address, result.scanRecord?.bytes, result.rssi))
                }
            }
            scanCallback = started
            scanner.startScan(started)
        }

        override fun stopScan() {
            val started = scanCallback ?: return
            scanCallback = null
            if (hasPermission(Manifest.permission.BLUETOOTH_SCAN)) bluetoothAdapter?.bluetoothLeScanner?.stopScan(started)
        }
    }

    private inner class Gatt : BleGatt {

        /** Opens the link without waiting for it; [YpsoBleTransport.connect] also discovers and says how it ended. */
        override fun connect(address: String): Boolean = open(address) is Opened.Yes

        override fun disconnect() {
            synchronized(lock) { current?.gatt }?.disconnect()
        }

        override fun close() {
            synchronized(lock) { closeLocked(GattLink.Closed) }
        }

        override fun discoverServices() {
            synchronized(lock) { current?.gatt }?.discoverServices()
        }

        override fun findCharacteristics(): Boolean = synchronized(lock) { current?.found?.size == YpsoCharacteristic.entries.size }

        /** Does nothing: the pump has no single notifying characteristic, so use [YpsoBleTransport.enableNotifications]. */
        override fun enableNotifications() = Unit

        /** Does nothing: a write without its characteristic and status could deliver twice, so use [YpsoBleTransport.write]. */
        override fun writeCharacteristic(data: ByteArray) = Unit
    }

    companion object {

        /** Legacy's guess for each GATT callback (ble/YpsoPumpLink.kt:668-673, :418-428); it held in daily use. */
        const val CALLBACK_TIMEOUT_MILLIS = 8_000L

        /** Fact G25. */
        const val ADVERTISED_NAME_PREFIX = "YpsoPump_"

        private const val NOTIFICATION_BUFFER = 64
    }
}
