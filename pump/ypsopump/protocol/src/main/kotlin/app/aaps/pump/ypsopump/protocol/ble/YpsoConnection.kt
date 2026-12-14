package app.aaps.pump.ypsopump.protocol.ble

import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic

/** How [YpsoBleTransport.connect] ended. Every case but [Ready] leaves no link open. */
sealed interface GattConnect {

    /** Connected, services discovered and every [YpsoCharacteristic] found. */
    data object Ready : GattConnect

    /** The phone holds no completed Bluetooth bond with the pump; nothing was sent. */
    data object NotBonded : GattConnect

    /** Nothing reached the pump, or Android refused to start a step: no permission, no adapter, an invalid address. */
    data object Refused : GattConnect

    /** A callback of [step] carried [code], or the link dropped during [step] with [code] as its status (0 included). */
    data class Status(val step: GattStep, val code: Int) : GattConnect

    /** Discovery succeeded but these characteristics are absent. */
    data class Incomplete(val missing: Set<YpsoCharacteristic>) : GattConnect

    /** No callback came for [step] in time. */
    data class NoCallback(val step: GattStep) : GattConnect
}

enum class GattStep { CONNECTION, SERVICE_DISCOVERY }

/** The state of the link, observable while no operation is in flight. */
sealed interface GattLink {

    /** No link: never opened, closed by the caller, or a connect that did not end [GattConnect.Ready]. */
    data object Closed : GattLink

    data object Connecting : GattLink

    data object Ready : GattLink

    /** A ready link dropped; [status] is the GATT status of the disconnect. */
    data class Dropped(val status: Int) : GattLink

    /** The transport closed a ready link because an operation got no callback, so a late one cannot answer another. */
    data object Abandoned : GattLink
}
