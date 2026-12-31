# Overview screen

`:plus:home` is the AAPS+ home for phones, upright and on their side. Tablets and AAPSClient keep upstream's home.

- **One seam.** `ComposeMainActivity` imports `HomeScreen` under the name of upstream's `OverviewScreen`, whose
  parameters it takes. `HomeScreen` decides which of the two homes shows. Upstream's overview code stays intact.
- **It hosts what upstream's home hosts.** Scenes and automations run only from the confirmation dialog in the home;
  the drawer, search, alerts, permissions, maintenance dialogs and Stop for an automatic bolus live there too.
  [rebasing.md](rebasing.md) says what to compare when upstream changes.
- **One state, one mapper.** `homeState()` turns upstream's flows into `HomeState`, and `HomeContent` draws that and
  nothing else. Put a display rule in the mapper, where a plain unit test reaches it.
- **The window's size chooses the arrangement, not the way the phone is held.** `isTwoColumns()` puts the values beside
  the graph in a low or very wide window. There the plot takes the height, and the first lane shares it only while the
  plot keeps 150 dp: people turn a phone to read the glucose curve.
- **What a tile that is out of sight would warn of is said at the top.** Beside the graph that also holds for a loop that
  does not run as it should, because fewer tiles are in sight there than upright.
- **Turning the phone makes the activity anew.** What is open on home therefore lives in `HomeStayViewModel` and not in a
  `remember`, and "the user left" means a stop without `isChangingConfigurations`. Upstream asks to open the alerts on
  every resume, so also after a turn: `cameBack` keeps them closed then.
- **Home asks its own question to cancel a temporary basal or an extended bolus.** Upstream's `ManageSheetHost` forgets
  it on a turn, with the alarm of a cancel that fails meanwhile. Questions from upstream's `GlobalDialogHost`, such as
  the start of a scene, still close on a turn, without doing anything.
- **While a scene runs, home leads to the scene.** Upstream refuses every other change of the target and the profile then,
  except a Hypo target, so their tiles and the chip open upstream's `ScenesBottomSheet` with only its card, and More
  lists Temporary target and Profile. A tile that shows a Hypo target, or no profile, keeps its own screen. Without a
  profile upstream has no card, and the chip asks whether to end the scene.
- **The scene sheet is for the scene it was opened for.** `SceneSheet` closes when that scene ends or another one follows:
  upstream's card would turn into the next scene, or into the start of an Ongoing one, under the user's finger. After a
  turn it is open again without the steps that were not applied.
  Upstream's question whether to end a scene is not tied to one: it names the scene that ran when it was asked, and a yes
  ends whichever runs by then.
- **An unknown value is "--", never 0.** Upstream's COB chip gives 0 for an unknown COB, so the home reads COB itself.
- **A reading is old from 9 minutes,** or when upstream calls it outdated, or more than 5 minutes ahead of the clock:
  then it says "Wrong time". `Glucose.Old` cannot carry a range, a trend or a change, so an old reading cannot look
  current.
- **The forecast over the tiles is one fixed figure:** the last value of the loop's forecast at most 3 h ahead,
  whatever the graph shows. It says for when, from its own time, and goes by the same points as the graph. Without a
  loop run that is current, or beside an old reading, it is "--". Below 40 mg/dL it only says "<40".
- **A low on the way is told beside that figure,** with the time of the first forecast point below the user's low mark
  within the same 3 h, whether or not glucose recovers by the end. A figure alone could look safe. It says nothing while
  the reading itself is low. Without room for the time it is only "Low", and a screen reader always reads the time.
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
  nothing was given: someone could give the dose again. Only while it runs is the insulin tile two buttons: the ring at
  its end opens the details and Stop, the rest opens Insulin as always. The ring is no Stop button itself, and is not
  drawn while the progress is not known. A bolus the user started and a priming keep upstream's dialog.
- **Other pump activity is not on home.** Connecting and history reads need nothing from the user; a failure raises an
  alert.
- **An unknown loop mode is never drawn as a running one.** It has its own name and is marked like a stopped loop.
- **A pump that is not ready stops the loop on its tile.** The mode keeps its name, is marked like a stopped loop, and
  "Pump not ready" stands and is read in place of the basal, which nobody knows then. A suggestion is not offered. Many
  drivers are not ready after an app start until they have read the pump, so this is a mark, not an alert. A suspended
  pump keeps its own state.
- **Basal is what the pump gives.** It is 0 while the pump is suspended, on the tile and in the graph, although AAPS's
  records keep the profile's rate then. The graph goes by the recorded running mode `BASAL_STOPS_IN`.
- **An empty reservoir is not an unknown one,** but upstream's status shows both alike. `PumpFacts.reservoirEmpty` asks
  the pump, and trusts its 0 only once the pump is ready and was read since the app started: many drivers start at 0.
- **A record ends on time.** Upstream's cache looks again when the database changes, not when a mode, target or profile
  ends, so `TherapyViewModel` asks it to, at once for a record that ended while home was away.
- **One set of actions.** `homeEntries()` makes the entries of More and of the bar, so both open an action the same way
  and with the same gate. Something the pump cannot do has no entry; something off for now has one with its reason.
  After a rebase, `HomeEntriesTest` names a screen upstream added to its sheets that has no entry yet.
- **The bar is stored as entry keys,** in `home_bar_actions`. A key without an entry is skipped but stays stored
  when the bar is edited, because simple mode or another pump hides entries only for a time. Keep keys stable.
  Upstream's own toolbar preference cannot serve: its default does not read back as the Calculator.
- **`HomePlugin` registers the home's settings.** An export skips keys nobody registered, and it can run in the
  background before home was opened. List a new key enum there.
- **Six equal tiles.** All have the height and the parts of `Tile`: name and time over value and unit. A long text gets
  smaller, then takes the next of its shorter texts; only the name of a profile, a scene or an alert may be cut. Only
  what waits for the user is filled.
- **An icon before a name means that something is not as usual.** A closed loop that runs on time with the pump ready has
  none. Every other mode has one, an unknown one too. A temporary target has the user's own cause, so only its name
  gets stronger.
- **The triangle after the loop's name is upstream's SMB sign.** Filled, the last loop run allowed SMB; an outline, it did
  not. `MainUiState.smbState` decides, not home. Only a closed loop with nothing unusual has it: upstream's outline also
  stands for a loop that did not run lately, where the icon before the name and the words already say what matters. So
  the name never has an icon on both sides. It may shorten "Closed loop" to "Closed".
- **The value goes by the name over it.** With carbs required the tile is called so, because the grams under "Carbs on
  board" would read as eaten already. What is on board stands beside the value while it fits, and is always read out.
  Only carbs dated between the loop run and now answer the request. Upstream's overview and its loop notification go by
  the entry made last, so carbs entered for later hide the request there.
- **Carbs entered for later stand beside those on board,** which do not count them yet. They give way before the value gets
  small, and are always read out. With carbs required they are only read out.
- **Page, tiles, text and buttons take the roles of the theme,** so that another color scheme needs no change here.
  `HomeColors` holds what must not follow it: low, high, warnings, and the solid red of what must be done now.
- **All sheets are built from `SheetParts.kt`:** a title, groups, and items in them without outlines. They are one tone
  stronger than the page and its tiles, because in the dark theme a sheet in the color of the page would have no edge.
- **What comes and goes moves nothing.** It goes in the overlay above the bottom bar, not between the values.
- **An urgent alert is written out unless a tile in sight says the same now.** `cardShowing()` decides by the
  notification's id and the tile's state, and an id it does not list is written out. List one only when a tile names
  that very fact. `CardsInSight` knows which tiles are wholly on the screen, so the text comes back when its tile
  scrolls away.
- **No profile is written out the same way in one column,** at large text, where its tile lies far down. It is a state
  and not an alert, so the bell stays beside it uncounted, and an urgent alert goes first.
- **An alert that has actions has no Dismiss,** as in upstream's sheet: some confirm the alarm to the pump.
- **Alerts never replace an open sheet.** Coming back to the app opens them only over the bare home; the bell and the
  urgent text show them otherwise. The sheet closes by itself once neither an alert nor something to fix is left.
- **What waits to be fixed is not an alert.** The pump, permissions and glucose quality stand in the alerts sheet until
  solved and put a dot on the bell, uncounted. Unfinished objectives stop nothing and stay in More, without a mark.
- **Glucose is read where upstream keeps it in mg/dL,** not from its overview cache. The cache is in the unit the user
  had when it was filled, and `convertToMgdlDetect` takes a low of 35 mg/dL for mmol/L. Its flows only say when to read,
  joined by `changesOf()`: `merge(…).conflate()` does not conflate, and home read everything once per flow.
- **The graph is ours.** `graphData()` gathers the series in mg/dL, `GraphGeometry.kt` places them in plain Kotlin, and
  `GraphScene` is the finished picture of the whole day, made off the main thread; dragging only shifts it. Anything
  drawn on the same time axis shares its `GraphWindow` and `TimeScale`.
- **Dots are drawn as points,** not as a dashed line with round caps. That one is worked out anew in each frame outside
  the UI thread, where only the whole frame time shows it.
- **The target is one line,** a range at its middle, which is what the loop aims at; the tile gives the range, and so
  does the panel for a held moment, from the same spans. It steps to a temporary target and back, and breaks only where
  no target is known. It is solid, the limits are dotted and the forecast is dashed, so that none is taken for another.
- **An amount stands nearer to its own marker than to any other,** 3 dp against 6 dp, or it is left out: holding the graph
  reads it out.
- **A gap in the readings is a gap in the line.** Upstream's buckets fill gaps with made-up values, so the raw readings
  decide where the line breaks. Its forecast flow leaves out values below 40 mg/dL, so the forecast comes from the loop.
- **A lane is one `LaneKind`.** The entry holds its name, meaning and scale; `HomeGraphViewModel.readLane` gives its
  values the sign and unit a user reads. What is worked out from readings stops where they do: upstream calculates on
  through a gap and repeats its last result after the last reading. Upstream's graph configuration is not touched.
- **No insulin is drawn twice.** A pump that fakes temporary basals with extended boluses has them in upstream's basal,
  and upstream leaves them out of the treatments.
- **Minimal,** with therapy state, dose units and consequential actions unambiguous.
- **The dosing and action screens the home opens are upstream's,** except the [calculator](calculator.md). Ask the
  maintainer before redesigning one.
