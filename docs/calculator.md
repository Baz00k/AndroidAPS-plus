# Calculator

`:plus:calculator` is the AAPS+ bolus calculator for phones. Tablets and AAPSClient keep upstream's screen.

- **One seam.** `appNavGraph` takes a `calculator` slot, and `ComposeMainActivity` fills it with `CalculatorScreen`,
  which decides whose screen shows.
- **Upstream calculates.** `Previewer` runs upstream's `BolusWizard` on the very `WizardInputs` that would be sent, as
  the master does. `WizardDialogViewModel` starts with the settings and holds the entries that stand for themselves;
  `Entry` holds the others. Its preview is not read: it comes later than the entries and does not say which of them it
  belongs to.
- **One preview.** A `Preview` keeps a question (entries and facts) and its answer together. The button, the lines, a
  tap and a record go by one and the same. Every 5 seconds, after each change of the records and at the tap the facts
  are read and the dose is calculated again, also when the facts are equal: upstream goes by more than they hold, like
  the sensitivity of the hour.
- **One tap, one dose.** `DoseFlow` holds the phase. Each step moves it on with a compare-and-set from the very phase it
  belongs to, so a second tap, a late answer and an old confirmation find another phase and do nothing. Leaving, turning
  or stopping the screen drops the prepared dose and its question. The calculator then says "Not confirmed, nothing
  given" until the next entry or tap, and so it does when a question ran out. ✕ and Back drop it when they are pressed,
  as the screen stays for a moment in which a confirmation would come up over home.
- **`DoseFlow` runs on the main thread,** as the screen does, so between a step and its dialog nobody can leave. Only
  the executor and what writes a record run in the app's own scope, which the closed screen does not end. The tests
  give that scope a dispatcher of its own.
- **It calls the executor itself.** Upstream's `deliverManualWizard()` ignores what `commit` answers, so a refusal
  after the confirmation would look like a given dose.
- **`CalculatorScreen` shows every question itself,** as the phase says. Upstream's own way is an event for
  `GlobalDialogHost`. That one shows one dialog after the other, and its bus drops the oldest event: behind an alarm the
  confirmation could come late or never, and the calculator would wait for it. The advisor's question is upstream's
  dialog; a "Yes" by accident only leads to the confirmation.
- **OK of a confirmation counts only after 0.7 s to read it.** An alarm or another dialog can stand over it, and the
  second tap of a double tap on that one would give the dose unread. So `Confirmation` looks like upstream's dialogs but
  takes OK only when its own window has had the focus for 0.7 s without a break; until then OK does nothing and the
  dialog stays. Cancel counts at once. `Told`, which says what became of a dose, is guarded the same way.
  In split screen, with the focus in the other app, a click of TalkBack is ignored once: Android moves the focus with it,
  and the next one counts (tried on Android 17).
- **What a dialog says scrolls beside its buttons,** so that at any text size OK and Cancel stay in sight and it can be
  seen that there is more to read.
- **At OK everything is read again,** for the entries of the tap, by then up to two minutes later. The dose is dropped
  when it, or under a total the suggestion, is smaller by a pump step or more, and when it cannot be read or given any
  more, also when it would now only be recorded. When it would be more, what was confirmed is given.
- **An OK ends in one dose or record, or one refusal.** Both go the same way, `end()`: from OK on the phase is `Giving`,
  which only that one coroutine ends. A second OK, turning, leaving, ✕ and Back do nothing in it, and no entry or sheet
  can be opened. A look that takes 10 s or outlasts the confirmation is a refusal.
- **A refusal says first that nothing was given and nothing recorded,** where that is certain: before the commit, and
  when the prepared dose had expired or a dose with insulin was refused in the very words of `RunningModeGuard`, which
  stands before the queue; later carbs go with the insulin and are refused with it. After any other answer, also one
  nobody thought of, the user is told that AAPS cannot tell and to look at the pump.
- **What `DoseFlow` tells waits for the screen.** Upstream's bus loses a dialog that is sent while the phone is turned,
  locked or on its home screen, so the calculator shows its messages itself and closes after the last one. Only when
  the screen is gone for good do they go to the bus.
- **The confirmation waits 0.7 s after the tap.** With the keyboard open its OK appears under the finger, and the
  second tap of a double tap would give the dose unread. It waits as long after the bolus advisor's question, whose
  "Yes" lies there too, and meanwhile the entries take no touch. A refusal waits after OK.
  For the same time the button ignores taps after the dose changed by itself, and after the keyboard moved the button:
  its ✓ lies where the button lands.
- **What the user saw counts.** The tap waits for the preview of that moment. When it has another dose, other carbs or
  other counted lines than the screen had, nothing is prepared and the new state is shown first. The master's answer
  is then held against the button: one that is a pump step or more away is dropped and everything is read again. The
  same difference a second time in a row, in dose and carbs, is confirmed with its true amounts, or there would be no
  way on. Only a difference that was shown counts for that, and leaving the screen forgets it.
- **The record is checked at its OK** against all that the user saw, and no entry may have changed. The exception is a
  suggestion that moved under a typed total: what was injected stays true, so it is written, with the calculation that
  was confirmed.
- **A reading is old from 9 minutes by the clock.** It does not count then, is struck, and its field asks for a value.
  A typed value counts until it is cleared; a new reading does not replace it.
- **So is a reading more than 5 minutes ahead of the clock,** as in upstream's loop: after the clock was set back it
  would stay the newest and seem new however old it gets. Its trend does not count either.
- **An unknown value is "--", never 0.** It cannot be switched on, and is sent to the executor as not counted.
- **A field shows what counts.** The state on the screen comes later than the keys, so a field asks the view model for
  what is typed at that moment before it writes anything into itself. An older text would replace a newer one.
- **An empty field counts its placeholder:** no carbs, no correction, the current reading, the suggested dose.
- **A number that cannot be used gives no dose.** It stays in its field in red and the button says why. No key is
  dropped in silence, because the digits around it would join: 4.5 g is "Whole grams only", not 45. "−", "." and more
  decimals than the field shows are no numbers and never become 0. Only a calculated dose is cut.
- **Nothing is left behind a refused text.** The last good number can be a digit on the way, as the 6 of a 60 over the
  limit, so carbs and eating time count as 0 while their text is refused, nothing adds to them, and no suggestion is
  shown. − and + go on from the refused number and only towards the range, and are off where there is no number. A
  refused percentage gives back the one from before the typing.
- **A tap waits for the settings** that were just closed. `refreshAfterSettings()` hands back its job for that.
- **− and + go to the next step of the pump.** From a typed 5.12 they go to 5.10 and 5.15 with a step of 0.05.
- **"Total dose" gives exactly the number in the field, or nothing.** It stays the dose until the user changes or clears
  it or goes back, whatever carbs, readings and insulin on board do then. "Suggested" shows what they would make of it.
  Each preview works out the correction it takes from the unrounded dose without one. A total of 0 never takes a
  correction above 0: that would cancel insulin on board and give insulin with the next carbs.
- **"Suggested" is the dose before the limit cuts it,** or it would hide by how much.
- **Under a total the suggestion is part of what the user saw.** When it moves by a pump step by itself, as after a
  bolus from elsewhere, "Suggested" is highlighted and a tap waits as for a changed dose. That goes by the suggestion
  below 0 too, where only the missing carbs show it.
- **The limits are facts too.** One lowered from elsewhere counts at once, in the fields, the dose and the receipt. So
  does a raised one for insulin. More carbs wait for the next opening, as upstream's view model keeps to its limit. −
  and + end at the last step of the pump within the limit.
- **Numbers have the decimals of the pump's step,** three for 0.025 U. The step is a fact like the others, as it can
  come late and change with the insulin. A total beside the step is refused, not rounded.
- **No notice hides a warning.** More than two take a second line. "Carbs needed" goes by the dose without the
  correction or total: more insulin than suggested does not need fewer carbs.
- **One state, one mapper.** `calculatorState()` makes `CalculatorState`, and `CalculatorContent` draws only that.
  Nothing may change the dose or the record without standing there: percentage, meal type, profile and note have tiles
  that change color when they are not at their usual value. Simple mode hides the profile, and the notes setting hides
  the note unless one came with a food.
- **The meal type splits the carbs.** Only what is eaten now counts for the dose and stands on the button. What comes
  later is in the notice, the receipt and the confirmation, and belongs to what a tap compares.
- **Profiles are upstream's:** the running one with its percentage and time shift, the others as stored. The running
  one is offered a second time only when it runs otherwise than it is stored.
- **Units are written by one function,** `unitsText()`, in the button, the limits, the notices and the receipt. Only a
  correction field at rest says "0".
- **The receipt adds up as printed.** It rounds every line to the decimals of the pump's step, and "Rounding" takes what
  that and the step leave. `ReceiptTest` adds the column up in some 1,600 states.
- **Sideways it stands in two columns,** by the size of the window as home does (`isTwoColumns` in `:plus:ui`): left
  what is entered, right what is counted and what comes of it. One `Layout` in `Sideways.kt` measures the dose first,
  then the notice, and gives the rest what is left. Typing glucose moves its whole pane to the left and no field out
  of its place in the tree, or it would lose the focus. The pane that has no place meanwhile is not composed: Compose
  crashes when something in it changed before it is placed again.
- **A keyboard sideways leaves 84 dp in the smallest window** (Gboard with the gesture bar, 800x360; its height varies
  by 13 dp, and 122 dp are left at 915x412). So in windows lower than 480 dp the status bar is hidden, and nothing is
  laid out by it, because a sheet, a dialog or a swipe can bring it back for a moment. The dose is 48 dp high in
  windows lower than 400 dp.
- **What changes the dose and is out of sight is said in brief** above the notice (`toTell()`), but only what is not at
  its usual value, which for trend and carbs on board is what the settings say. A glucose that is switched off is said
  also while it is typed in, as its field looks the same. Beside the keyboard the brief takes the place of the help
  buttons when it does not fit there, and stays there until another field is typed in. Room is given up in this order:
  help buttons, brief, typed field. Never the notice or the dose.
- **Upright the brief comes only when something would be out of sight without it.** It takes room itself and would
  otherwise stay for a line that only it hides (`Lines.told()`). `Lines` in `CalculatorContent.kt` measures the dose
  first, then the notice, and leaves the typed field its height before the brief gets any. A user who scrolls beside
  the keyboard is not taken back to the typed field when the brief changes, or the two would push each other without
  end. In windows lower than 840 dp the notice grows less with the text while something is typed.
- **No value is cut.** What does not fit beside its neighbour stands under it, and − and + go before the longest value
  of their field would be cut (`widestField()`). In windows narrower than 320 dp the text grows less.
- **Turning makes the activity anew,** and a moved navigation bar can change the arrangement without that. Entries and
  typed text are in the view models; `FieldInUse` keeps the field, its cursor and whether the keyboard was open. A focus
  that goes while the screen is not resumed is no leaving of the field. The button waits 0.7 s after the first frame in
  the new arrangement.
- **The window does not move for the keyboard.** The activity asks for no mode, and Android then pushes the window up,
  warnings first. `NoPushingUp` turns that off while the calculator is open and back on after it. Two calculators can
  overlap, so what is asked of a window is counted: the first asks, the last gives back.
- **A calculator that outlived its process closes itself.** Android restores the screen after it killed AAPS, but the
  PIN is asked for only on the way in. The saved state holds a token of the process; turning keeps it.
- **A double tap on home opens one calculator.** `onlyInFront()` lets the button open it only while home is in front.
