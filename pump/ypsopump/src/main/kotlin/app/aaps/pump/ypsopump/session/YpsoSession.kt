package app.aaps.pump.ypsopump.session

import app.aaps.pump.ypsopump.protocol.CounterTail
import app.aaps.pump.ypsopump.protocol.YpsoDecoding
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.YpsoEnvelope

sealed interface Opened {

    /** [rebooted]: the response carried a higher reboot counter, which the session adopted. */
    class Body(val body: ByteArray, val tail: CounterTail, val rebooted: Boolean) : Opened

    data object NoKey : Opened

    /** The response does not authenticate under the key: the pump no longer takes it. */
    data object NotAuthentic : Opened

    /** Authentic but older than a response already taken: a replay. */
    data class Stale(val tail: CounterTail) : Opened

    data class Malformed(val reason: String) : Opened

    /** The new floor could not be stored, so the response is not used. */
    data object NotStored : Opened
}

sealed interface Sealed {

    class Message(val envelope: ByteArray, val counter: Long) : Sealed

    data object NoKey : Sealed

    /** The counter could not be stored, so nothing may be sent. */
    data object NotStored : Sealed

    data class Refused(val reason: String) : Sealed
}

/**
 * The key and the counters of the session with one pump. Every change of a counter is committed to [store] before
 * it is used: a read floor before the response is trusted, a write counter before the write goes out. The write
 * counter only rises while the key stays the same, across reboots too.
 */
class YpsoSession(private val store: SessionStore, private val vault: KeyVault) {

    private val lock = Any()
    private var stored: StoredSession? = null
    private var key: ByteArray? = null

    /**
     * Loads the session of the pump at [address]; any other pump's session is not used. True when a key is usable. A
     * rejected key is not loaded, but its session is, so [keyRejected] and the counters still read.
     */
    fun load(address: String): Boolean = synchronized(lock) {
        forget()
        val loaded = store.load()?.takeIf { it.address == address } ?: return false
        if (loaded.keyRejected) {
            stored = loaded
            return false
        }
        val opened = vault.open(loaded.sealedKey) ?: return false
        stored = loaded
        key = opened
        true
    }

    /** Drops everything from memory, leaving storage as it is. */
    fun forget() = synchronized(lock) {
        key?.fill(0)
        key = null
        stored = null
    }

    /** Forgets and erases storage. True when storage was erased. */
    fun erase(): Boolean = synchronized(lock) {
        forget()
        store.commit(null)
    }

    val hasKey: Boolean get() = synchronized(lock) { key != null }

    val keyRejected: Boolean get() = synchronized(lock) { stored?.keyRejected == true }

    val address: String? get() = synchronized(lock) { stored?.address }

    fun isKey(candidate: ByteArray): Boolean = synchronized(lock) { key?.contentEquals(candidate) == true }

    /** Was the stored key rejected, and is [candidate] that key. Read from storage, so it holds after a restart. */
    fun isRejectedKey(address: String, candidate: ByteArray): Boolean = synchronized(lock) {
        val previous = store.load()?.takeIf { it.address == address && it.keyRejected } ?: return false
        vault.open(previous.sealedKey)?.let { old -> old.contentEquals(candidate).also { old.fill(0) } } == true
    }

    val writeCounter: Long? get() = synchronized(lock) { stored?.writeCounter }

    /** The pump's reboot counter as last taken from an authentic response. */
    val rebootCounter: Long? get() = synchronized(lock) { stored?.rebootCounter }

    /**
     * Installs [candidate] for [address] after the pump answered under it with [tail]. The write counter continues when
     * the stored session is of the same pump and key; otherwise the first write carries 1.
     */
    fun install(address: String, candidate: ByteArray, tail: CounterTail): Boolean = synchronized(lock) {
        val sealed = vault.seal(candidate) ?: return false
        val previous = store.load()?.takeIf { it.address == address }
        val sameKey = previous?.let { vault.open(it.sealedKey) }?.let { old -> old.contentEquals(candidate).also { old.fill(0) } } == true
        val next = StoredSession(
            address = address,
            sealedKey = sealed,
            rebootCounter = tail.reboot,
            readFloor = tail.counter,
            writeCounter = previous?.takeIf { sameKey }?.writeCounter ?: 0L,
            keyRejected = false
        )
        if (!store.commit(next)) return false
        key?.fill(0)
        key = candidate.copyOf()
        stored = next
        true
    }

    fun open(envelope: ByteArray): Opened = synchronized(lock) {
        val current = stored
        val usable = key
        if (current == null || usable == null) return Opened.NoKey
        val message = when (val opened = YpsoEnvelope.open(usable, envelope)) {
            is YpsoDecoding.Ok           -> opened.value
            YpsoDecoding.NotAuthentic    -> return Opened.NotAuthentic
            is YpsoDecoding.Malformed    -> return Opened.Malformed(opened.reason)
            is YpsoDecoding.NotUnderstood -> return Opened.Malformed(opened.reason)
        }
        val tail = message.tail
        val rebooted = tail.reboot > current.rebootCounter
        val next = when {
            tail.reboot < current.rebootCounter -> return Opened.Stale(tail)
            rebooted                            -> current.copy(rebootCounter = tail.reboot, readFloor = tail.counter)
            tail.counter <= current.readFloor   -> return Opened.Stale(tail)
            else                                -> current.copy(readFloor = tail.counter)
        }
        if (!store.commit(next)) return Opened.NotStored
        stored = next
        Opened.Body(message.body, tail, rebooted)
    }

    /** Commits the write counter [step] above the last one committed, then seals [body] under it. */
    fun seal(body: ByteArray, step: Long = 1L): Sealed = synchronized(lock) {
        require(step > 0) { "step $step" }
        val current = stored
        val usable = key
        if (current == null || usable == null) return Sealed.NoKey
        if (current.writeCounter > Long.MAX_VALUE - step) return Sealed.Refused("write counter exhausted")
        val counter = current.writeCounter + step
        val next = current.copy(writeCounter = counter)
        if (!store.commit(next)) return Sealed.NotStored
        stored = next
        when (val sealed = YpsoEnvelope.seal(usable, body, CounterTail(current.rebootCounter, counter))) {
            is YpsoEncoding.Ok      -> Sealed.Message(sealed.value, counter)
            is YpsoEncoding.Refused -> Sealed.Refused(sealed.reason)
        }
    }

    /** Drops the key from memory whether or not the rejection is stored. True when it was stored. */
    fun rejectKey(): Boolean = synchronized(lock) {
        key?.fill(0)
        key = null
        val current = stored ?: return false
        val next = current.copy(keyRejected = true)
        stored = next
        store.commit(next)
    }
}
