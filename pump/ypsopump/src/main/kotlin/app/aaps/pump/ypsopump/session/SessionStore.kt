package app.aaps.pump.ypsopump.session

// [rebootCounter] and [readFloor] come from the last authentic response. [writeCounter] is the highest one committed
// under this key, sent or not. [restartSeen] stays true until the restart is acknowledged. [keyCreatedAt] is what the
// key's source said, if it did.
class StoredSession(
    val address: String,
    val sealedKey: ByteArray,
    val rebootCounter: Long,
    val readFloor: Long,
    val writeCounter: Long,
    val keyRejected: Boolean,
    val restartSeen: Boolean,
    val keyCreatedAt: Long? = null
) {

    fun copy(
        rebootCounter: Long = this.rebootCounter,
        readFloor: Long = this.readFloor,
        writeCounter: Long = this.writeCounter,
        keyRejected: Boolean = this.keyRejected,
        restartSeen: Boolean = this.restartSeen
    ) = StoredSession(address, sealedKey, rebootCounter, readFloor, writeCounter, keyRejected, restartSeen, keyCreatedAt)
}

interface SessionStore {

    fun load(): StoredSession?

    /** Durable when it returns true. Null erases the session. */
    fun commit(session: StoredSession?): Boolean
}

interface KeyVault {

    fun seal(key: ByteArray): ByteArray?

    /** Null when it cannot be opened, as after a restore on another phone. */
    fun open(sealed: ByteArray): ByteArray?
}
