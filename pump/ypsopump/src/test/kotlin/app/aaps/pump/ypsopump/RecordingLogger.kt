package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.shared.tests.AAPSLoggerTest
import java.util.concurrent.CopyOnWriteArrayList

/** Keeps the info lines, where the technical reason behind a text goes. */
class RecordingLogger(private val printer: AAPSLogger = AAPSLoggerTest()) : AAPSLogger by printer {

    val lines = CopyOnWriteArrayList<String>()

    override fun info(tag: LTag, message: String) {
        lines += message
        printer.info(tag, message)
    }
}
