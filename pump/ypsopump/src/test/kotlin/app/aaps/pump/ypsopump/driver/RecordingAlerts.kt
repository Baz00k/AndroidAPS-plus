package app.aaps.pump.ypsopump.driver

import app.aaps.pump.ypsopump.link.KeyCheck

class RecordingAlerts : YpsoAlerts {

    val raised = mutableListOf<String>()

    override fun keyRejected() {
        raised += "key rejected"
    }

    override fun bondLost() {
        raised += "bond lost"
    }

    override fun unsupported() {
        raised += "unsupported"
    }

    override fun notReachedOnRemoval() {
        raised += "not reached"
    }

    override fun cartridgeEmpty() {
        raised += "cartridge empty"
    }

    override fun keyEndingSoon(createdAt: Long, endsAt: Long) {
        raised += "key ending soon $createdAt $endsAt"
    }

    override fun keyReminderDayCame() {
        raised += "key reminder day came"
    }

    override fun keyEndingSoonWithdrawn() {
        raised += "key ending soon withdrawn"
    }
}

/** The check the command queue would run for the key offered now. */
internal suspend fun YpsoPumpDriver.checkOfferedKey(): KeyCheck = verifyKey(offered ?: -1L)
