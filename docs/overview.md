# Overview screen

`:plus:home` is the AAPS+ home for phones held upright. Tablets, landscape and AAPSClient keep upstream's home.

- **One seam.** `ComposeMainActivity` imports `HomeScreen` under the name of upstream's `OverviewScreen`, whose
  parameters it takes. `HomeScreen` decides which of the two homes shows. Upstream's overview code stays intact.
- **It hosts what upstream's home hosts.** Scenes and automations run only from the confirmation dialog in the home;
  the drawer, search, alerts, permissions, maintenance dialogs and the pump's activity with Stop live there too. After
  a rebase, compare upstream's `OverviewScreen` for something new to host.
- **One state, one mapper.** `homeState()` turns upstream's flows into `HomeState`, and `HomeContent` draws that and
  nothing else. Put a display rule in the mapper, where a plain unit test reaches it.
- **An unknown value is "--", never 0.** Upstream's COB chip gives 0 for an unknown COB, so the home reads COB itself.
- **A reading is old from 9 minutes,** or when upstream calls it outdated. `Glucose.Old` cannot carry a range, a trend
  or a change, so an old reading cannot look current.
- **One availability function.** Ask `availabilityOf(action, conditions)` whether an action is on, only records, or is
  off with a reason and a remedy. "Log insulin" must follow the same gate as upstream's insulin dialog, or the label
  would promise a delivery the dialog does not make.
- **What comes and goes moves nothing.** It goes in the overlay above the bottom bar, not between the values.
- **Minimal,** with therapy state, dose units and consequential actions unambiguous.
- **The dosing and action screens the home opens are upstream's.** Ask the maintainer before redesigning one.
