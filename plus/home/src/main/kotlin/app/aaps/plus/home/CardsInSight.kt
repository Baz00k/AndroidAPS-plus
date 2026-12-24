package app.aaps.plus.home

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

/** Which cards can be read now, without scrolling. Scrolling moves them with every pixel, but [cards] changes only when one of them comes or goes. */
@Stable
internal class CardsInSight {

    /** Where the seen part of each card ends, null when a part of the card is cut off. */
    private val ends = mutableStateMapOf<HomeCard, Float?>()
    private var coveredFrom by mutableFloatStateOf(Float.MAX_VALUE)

    /** A card that has no place yet counts as seen, or the alert would flash up in the first frame. */
    val cards: Set<HomeCard> by derivedStateOf { HomeCard.entries.filter { it !in ends || ends[it].let { end -> end != null && end <= coveredFrom + ROUNDING } }.toSet() }

    fun track(card: HomeCard): Modifier = Modifier.onGloballyPositioned { place ->
        val seen = place.boundsInRoot()
        ends[card] = seen.bottom.takeIf { seen.height >= place.size.height - ROUNDING }
    }

    /** For what lies over the end of the cards. */
    fun trackCover(): Modifier = Modifier.onGloballyPositioned { coveredFrom = it.positionInRoot().y }

    private companion object {

        const val ROUNDING = 1f
    }
}
