package app.aaps.plus.calculator

import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel

/** A meal of 45 g with nothing unusual. */
internal val exampleState = CalculatorState(
    unit = GlucoseUnitLabel.MGDL, carbs = 45, maxCarbs = 100, addButtons = listOf(5, 10, -10), correction = 0.0, total = null, decimals = 2, maxBolus = 10.0, mostUnits = 10.0, typing = emptyMap(),
    glucose = CalculatorGlucose.Current("142", ageMinutes = 2, GlucoseRange.IN_RANGE), glucoseLine = CountedLine(0.6, on = true), trend = CountedLine(0.2, on = true),
    target = null, carbsOnBoard = CountedLine(0.0, on = true), insulinOnBoard = CountedLine(-1.2, on = true), unusual = emptySet(), percentage = 100, usualPercentage = 100, carbsNow = 45, carbsLater = null, carbTime = 0, reminder = false, meal = CarbsType.BREAD,
    profile = ProfileOption(0, "Everyday"), profiles = listOf(ProfileOption(0, "Everyday"), ProfileOption(2, "Weekend")), note = "", receipt = null, dose = 4.1, suggested = 4.1, suggestedUncut = 4.1,
    noResult = null, recordOnly = false, notices = emptyList(), canGive = true, preparing = false, isLocked = false, highlighted = false, suggestedHighlighted = false
)
