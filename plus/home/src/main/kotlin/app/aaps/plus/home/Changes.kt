package app.aaps.plus.home

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Says that any of [flows] changed. Changes during a slow collector's work are one change after it. The step between is needed:
 * `merge` takes a [conflate] right after it over as its own and then keeps every value.
 */
internal fun changesOf(vararg flows: Flow<*>): Flow<Unit> = merge(*flows).map { }.conflate()
