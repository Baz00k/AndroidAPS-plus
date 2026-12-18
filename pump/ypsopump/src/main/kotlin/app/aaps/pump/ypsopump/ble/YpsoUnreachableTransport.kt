package app.aaps.pump.ypsopump.ble

import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleGatt
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.core.interfaces.pump.ble.PairingState
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** The transport outside the emulator until the real one is wired in: it finds no pump and never connects. */
class YpsoUnreachableTransport : YpsoBleTransport {

    override val link: StateFlow<GattLink> = MutableStateFlow(GattLink.Closed)

    override suspend fun connect(address: String): GattConnect = GattConnect.Refused
    override suspend fun read(characteristic: YpsoCharacteristic): GattRead = GattRead.NoCallback
    override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite = GattWrite.NoCallback
    override suspend fun enableNotifications(characteristic: YpsoCharacteristic): GattWrite = GattWrite.NoCallback
    override fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray> = emptyFlow()
    override fun bondedDevices(): List<ScannedDevice> = emptyList()

    override val adapter: BleAdapter = object : BleAdapter {
        override fun enable() = Unit
        override fun getDeviceName(address: String): String? = null
        override fun isDeviceBonded(address: String): Boolean = false
        override fun createBond(address: String): Boolean = false
        override fun removeBond(address: String) = Unit
    }

    override val scanner: BleScanner = object : BleScanner {
        override val scannedDevices: SharedFlow<ScannedDevice> = MutableSharedFlow()
        override fun startScan() = Unit
        override fun stopScan() = Unit
    }

    override val gatt: BleGatt = object : BleGatt {
        override fun connect(address: String): Boolean = false
        override fun disconnect() = Unit
        override fun close() = Unit
        override fun discoverServices() = Unit
        override fun findCharacteristics(): Boolean = false
        override fun enableNotifications() = Unit
        override fun writeCharacteristic(data: ByteArray) = Unit
    }

    override val pairingState: StateFlow<PairingState> = MutableStateFlow(PairingState())
    override fun updatePairingState(state: PairingState) = Unit
    override fun setListener(listener: BleTransportListener?) = Unit
}
