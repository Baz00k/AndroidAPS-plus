package app.aaps.plus.home

internal val normalTherapy = Therapy(
    target = Target("105", TargetSource.Profile),
    loop = LoopState(LoopMode.CLOSED, minutesLeft = null, lastRun = null, suggestion = null),
    basal = Basal.Rate(1.0, change = null),
    profile = ProfileState.Active("Everyday", percent = 100, shiftHours = 0, minutesLeft = null),
    supplies = listOf(Supply(SupplyKind.RESERVOIR, "148 U", change = SupplyChange.FILL), Supply(SupplyKind.CANNULA, age = "1d2h", change = SupplyChange.CANNULA))
)

internal val unknownTherapy = Therapy(
    target = Target(null, TargetSource.Profile),
    loop = LoopState(LoopMode.UNKNOWN, minutesLeft = null, lastRun = null, suggestion = null),
    basal = Basal.Unknown,
    profile = ProfileState.Unknown,
    supplies = emptyList()
)
