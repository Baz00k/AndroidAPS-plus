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
- **One tap, one dose.** `DoseFlow` holds the phase. Each step moves it on with a compare-and-set from the very phase
  it belongs to, so a second tap, a late answer and an old confirmation find another phase and do nothing. Leaving,
  turning or stopping the screen drops the prepared dose: upstream's dialog host drops the open confirmation without a
  word.
- **It calls the executor itself.** Upstream's `deliverManualWizard()` ignores what `commit` answers, so a refusal
  after the confirmation would look like a given dose. The rest of that function is repeated in `DoseFlow`.
- **After OK a failure is never "not given".** When `commit` breaks off or has no certain answer, the user is told
  that AAPS cannot tell and to look at the pump.
- **The confirmation waits 0.7 s after the tap.** With the keyboard open its OK appears under the finger, and the
  second tap of a double tap would give the dose unread. For the same time the button ignores taps after the dose
  changed by itself.
- **What the user saw counts.** The tap waits for the preview of that moment. When it has another dose, other carbs or
  other counted lines than the screen had, nothing is prepared and the new state is shown first. The master's answer
  is then held against the button: one that is a pump step or more away is dropped and everything is read again. The
  same difference a second time in a row, in dose and carbs, is confirmed with its true amounts, or there would be no
  way on. Only a difference that was shown counts for that, and leaving the screen forgets it.
- **The record is checked the same way** at its OK, by then up to two minutes later.
- **A reading is old from 9 minutes by the clock.** It does not count then, is struck, and its field asks for a value.
  A typed value counts until it is cleared; a new reading does not replace it.
- **So is a reading more than 5 minutes ahead of the clock,** as in upstream's loop: after the clock was set back it
  would stay the newest and seem new however old it gets. Its trend does not count either.
- **An unknown value is "--", never 0.** It cannot be switched on, and is sent to the executor as not counted.
- **An empty field counts its placeholder:** no carbs, no correction, the current reading, the suggested dose.
- **A number that cannot be used gives no dose.** It stays in its field in red and the button says why. No key is
  dropped in silence, because the digits around it would join: 4.5 g is "Whole grams only", not 45. "−", "." and more
  decimals than the field shows are no numbers and never become 0. Only a calculated dose is cut.
- **"Total dose" gives exactly the number in the field, or nothing.** It stays the dose until the user changes or clears
  it or goes back, whatever carbs, readings and insulin on board do then. "Suggested" shows what they would make of it.
  Each preview works out the correction it takes from the unrounded dose without one. A total of 0 never takes a
  correction above 0: that would cancel insulin on board and give insulin with the next carbs.
- **Under a total the suggestion is part of what the user saw.** When it moves by a pump step by itself, as after a
  bolus from elsewhere, "Suggested" is highlighted and a tap waits as for a changed dose.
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
- **The receipt adds up as printed.** It rounds every line to the decimals of the pump's step, and "Rounding" takes what
  that and the step leave. `ReceiptTest` adds the column up in some 1,600 states.
