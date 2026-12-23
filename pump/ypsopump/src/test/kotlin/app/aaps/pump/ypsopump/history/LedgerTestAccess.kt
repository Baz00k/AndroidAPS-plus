package app.aaps.pump.ypsopump.history

internal fun YpsoHistoryDatabase.rowCount(serial: String): Int = ledgerDao().count(serial)

internal fun YpsoHistoryDatabase.pumpState(serial: String): LedgerPumpEntity? = ledgerDao().pump(serial)

internal fun YpsoHistoryDatabase.storedRow(key: RowKey): LedgerRowEntity? =
    ledgerDao().row(key.serial, key.generation, key.sequence)
