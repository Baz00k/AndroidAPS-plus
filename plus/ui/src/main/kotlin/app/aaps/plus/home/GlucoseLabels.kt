package app.aaps.plus.home

import androidx.annotation.StringRes
import app.aaps.core.ui.R as CoreUiR

enum class GlucoseUnitLabel(@StringRes val label: Int) {

    MGDL(CoreUiR.string.mgdl), MMOL(CoreUiR.string.mmol)
}

enum class GlucoseRange { LOW, IN_RANGE, HIGH }
