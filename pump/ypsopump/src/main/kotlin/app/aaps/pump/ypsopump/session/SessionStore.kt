package app.aaps.pump.ypsopump.session

/**
 * What the driver keeps of its session with one pump. [sealedKey] is the key as [KeyVault.seal] returned it.
 * [rebootCounter] and [readFloor] are the last ones taken from an authentic response; [writeCounter] is the last one
 * committed for a write, sent or not. [floorUnknown]: the pump's last accepted write counter may be above
 * [writeCounter], so the next write jumps.
 */
class StoredSession(
    val address: String,
    val sealedKey: ByteArray,
    val rebootCounter: Long,
    val readFloor: Long,
    val writeCounter: Long,
    val floorUnknown: Boolean,
    val keyRejected: Boolean
) {

    fun copy(
        rebootCounter: Long = this.rebootCounter,
        readFloor: Long = this.readFloor,
        writeCounter: Long = this.writeCounter,
        floorUnknown: Boolean = this.floorUnknown,
        keyRejected: Boolean = this.keyRejected
    ) = StoredSession(address, sealedKey, rebootCounter, readFloor, writeCounter, floorUnknown, keyRejected)
}

/** Plain durable storage, kept out of settings exports. */
interface SessionStore {

    fun load(): StoredSession?

    /** Durable when it returns true. Null erases the session. */
    fun commit(session: StoredSession?): Boolean
}

interface KeyVault {

    /** Null when the key cannot be sealed. */
    fun seal(key: ByteArray): ByteArray?

    /** Null when [sealed] cannot be opened, as after a restore on another phone. */
    fun open(sealed: ByteArray): ByteArray?
}
