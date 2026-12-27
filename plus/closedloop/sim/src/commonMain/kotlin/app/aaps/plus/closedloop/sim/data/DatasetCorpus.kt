package app.aaps.plus.closedloop.sim.data

/** Many people's histories in one local place. [load] reads one and keeps nothing, so a sweep needs memory for one. */
interface DatasetCorpus {

    val label: String

    /** In a stable order, so that a limited sweep takes the same people every time. */
    val subjectIds: List<String>

    /** Throws [Exception] when this subject cannot be read; the others still can. */
    fun load(subjectId: String): HistoricalDataset
}
