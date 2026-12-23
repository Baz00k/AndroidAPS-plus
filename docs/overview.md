# Overview screen

`:plus:home` is the AAPS+ home for phones held upright. Tablets, landscape and AAPSClient keep upstream's home.

- **One seam.** `ComposeMainActivity` imports `HomeScreen` under the name of upstream's `OverviewScreen`, whose
  parameters it takes. `HomeScreen` decides which of the two homes shows. Upstream's overview code stays intact.
- **It hosts what upstream's home hosts.** Scenes and automations run only from the confirmation dialog in the home;
  the drawer, search, alerts, permissions, maintenance dialogs and Stop for an automatic bolus live there too.
  [rebasing.md](rebasing.md) says what to compare when upstream changes.
- **One state, one mapper.** `homeState()` turns upstream's flows into `HomeState`, and `HomeContent` draws that and
  nothing else. Put a display rule in the mapper, where a plain unit test reaches it.
- **An unknown value is "--", never 0.** Upstream's COB chip gives 0 for an unknown COB, so the home reads COB itself.
- **A reading is old from 9 minutes,** or when upstream calls it outdated. `Glucose.Old` cannot carry a range, a trend
  or a change, so an old reading cannot look current.
- **A late loop run asks for nothing.** Upstream keeps the last run until the next one. Read it through
  `Loop.currentRun()`, or compare with `isLate()`, so that carbs required, the suggestion and the "late" mark go by one
  boundary.
- **Insulin on board does not wait for the graph.** `HomeViewModel.insulin` is upstream's sum, read again when a bolus,
  a temporary basal or an extended bolus is recorded.
- **One availability function.** Ask `availabilityOf(action, conditions)` whether an action is on, only records, or is
  off with a reason and a remedy. "Log insulin" must follow the same gate as upstream's insulin dialog, or the label
  would promise a delivery the dialog does not make.
- **Pass a local function on as `{ use(it) }`, not `::use`.** References to a local function are equal whatever state
  they captured, so Compose kept the first one and judged taps by the state home started with.
- **A bolus has ended only when the queue says so.** Upstream drops the progress of an automatic bolus as soon as Stop
  is tapped, whether or not the pump stops. `AutomaticBolus` therefore follows `smbBeingDelivered` too, and what was
  given comes from AAPS's record: one with a higher id than the newest from before the bolus, because a pump may date
  it by its own clock. Without one, or when the start was not seen, home says that AAPS cannot tell, never that
  nothing was given: someone could give the dose again. Only while it runs is the insulin card two buttons, the amount
  for the details and Stop, and the foot for Insulin; otherwise the whole card opens Insulin. A bolus the user started
  and a priming keep upstream's dialog.
- **Other pump activity is not on home.** Connecting and history reads need nothing from the user; a failure raises an
  alert.
- **An unknown loop mode is never drawn as a running one.** It has its own name and is marked like a stopped loop.
- **A pump that is not ready stops the loop on its card.** The mode keeps its name, is marked like a stopped loop, and
  "Pump not ready" stands and is read in place of the basal, which nobody knows then. A suggestion is not offered. Many
  drivers are not ready after an app start until they have read the pump, so this is a mark, not an alert. A suspended
  pump keeps its own state.
- **Basal is what the pump gives.** It is 0 while the pump is suspended, on the card and in the graph, although AAPS's
  records keep the profile's rate then. The graph goes by the recorded running mode `BASAL_STOPS_IN`.
- **An empty reservoir is not an unknown one,** but upstream's status shows both alike. `PumpFacts.reservoirEmpty` asks
  the pump, and trusts its 0 only once the pump is ready and was read since the app started: many drivers start at 0.
- **A record ends on time.** Upstream's cache looks again when the database changes, not when a mode, target or profile
  ends, so `TherapyViewModel` asks it to.
- **One set of actions.** `homeEntries()` makes the entries of More and of the bar, so both open an action the same way
  and with the same gate. Something the pump cannot do has no entry; something off for now has one with its reason.
  After a rebase, `HomeEntriesTest` names a screen upstream added to its sheets that has no entry yet.
- **The bar is stored as entry keys,** in `home_bar_actions`. A key without an entry is skipped but stays stored
  when the bar is edited, because simple mode or another pump hides entries only for a time. Keep keys stable.
  Upstream's own toolbar preference cannot serve: its default does not read back as the Calculator.
- **`HomePlugin` registers the home's settings.** An export skips keys nobody registered, and it can run in the
  background before home was opened. List a new key enum there.
- **What comes and goes moves nothing.** It goes in the overlay above the bottom bar, not between the values.
- **An urgent alert is written out unless a card says the same now.** `cardShowing()` decides by the notification's id and
  the card's state, and an id it does not list is written out. List one only when a card names that very fact.
- **An alert that has actions has no Dismiss,** as in upstream's sheet: some confirm the alarm to the pump.
- **Alerts never replace an open sheet.** Coming back to the app opens them only over the bare home; the bell and the
  urgent text show them otherwise. The sheet closes by itself once neither an alert nor something to fix is left.
- **What waits to be fixed is not an alert.** The pump, permissions and glucose quality stand in the alerts sheet until
  solved and put a dot on the bell, uncounted. Unfinished objectives stop nothing and stay in More, without a mark.
- **The graph is ours.** `graphData()` gathers the series in mg/dL, `GraphGeometry.kt` places them in plain Kotlin, and
  `GraphScene` is the finished picture of the whole day, made off the main thread; dragging only shifts it. Anything
  drawn on the same time axis shares its `GraphWindow` and `TimeScale`.
- **A gap in the readings is a gap in the line.** Upstream's buckets fill gaps with made-up values, so the raw readings
  decide where the line breaks. Its forecast flow leaves out values below 40 mg/dL, so the forecast comes from the loop.
- **A lane is one `LaneKind`.** The entry holds its name, meaning and scale; `HomeGraphViewModel.readLane` gives its
  values the sign and unit a user reads. What is worked out from readings stops where they do: upstream calculates on
  through a gap and repeats its last result after the last reading. Upstream's graph configuration is not touched.
- **No insulin is drawn twice.** A pump that fakes temporary basals with extended boluses has them in upstream's basal,
  and upstream leaves them out of the treatments.
- **Minimal,** with therapy state, dose units and consequential actions unambiguous.
- **The dosing and action screens the home opens are upstream's.** Ask the maintainer before redesigning one.
