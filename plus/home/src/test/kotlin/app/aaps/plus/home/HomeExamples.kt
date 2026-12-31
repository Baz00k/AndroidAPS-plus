package app.aaps.plus.home

import app.aaps.core.data.model.RM

internal val quietMoment = ActionMoment(
    simpleMode = false, quickWizards = emptyList(), scenes = emptyList(), runningScene = null, tempBasalRuns = false, extendedBolusRuns = false, glucoseIsCurrent = true,
    pumpActions = emptyList()
)

/** Every screen of upstream's, and only the Calculator in the bar. */
internal val exampleActions = HomeActions(homeEntries(ActionCatalog(supported = homeElements.toSet()), quietMoment), listOf("bolus_wizard"))

internal val exampleHome = HomeState(
    glucose = Glucose.Current("62", GlucoseUnitLabel.MGDL, ageMinutes = 4, GlucoseRange.LOW, Trend.FALLING, change = "−8"),
    forecast = Forecast("<40", minutesAhead = 180),
    insulinOnBoard = 1.42,
    carbs = Carbs(onBoard = 8.0, required = null),
    scene = null,
    therapy = normalTherapy,
    alerts = Alerts(emptyList(), toFix = 0),
    conditions = ActionConditions(profileActive = true, runningMode = RM.Mode.CLOSED_LOOP, pumpInitialized = true, pumpSuspended = false),
    actions = exampleActions
)
