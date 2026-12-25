# Calculator

`:plus:calculator` is the AAPS+ bolus calculator for phones. Tablets and AAPSClient keep upstream's screen.

- **One seam.** `appNavGraph` takes a `calculator` slot, and `ComposeMainActivity` fills it with `CalculatorScreen`,
  which decides whose screen shows.
- **Upstream calculates.** Its `WizardDialogViewModel` holds the entries, `BolusWizard` works out the preview and
  `WizardExecutor` works out, limits and gives the dose. `PartsReader` runs `BolusWizard` again only for what upstream
  does not publish: the lines that are off, and the dose without the correction. No dose is worked out here.
- **One tap, one dose.** `DoseFlow` holds the phase. Each step moves it on with a compare-and-set from the very phase
  it belongs to, so a second tap, a late answer and an old confirmation find another phase and do nothing. Leaving,
  turning or stopping the screen drops the prepared dose: upstream's dialog host drops the open confirmation without a
  word.
- **It calls the executor itself.** Upstream's `deliverManualWizard()` ignores what `commit` answers, so a refusal
  after the confirmation would look like a given dose. The rest of that function is repeated in `DoseFlow`.
- **After OK a failure is never "not given".** When `commit` breaks off or has no certain answer, the user is told that
  AAPS cannot tell and to look at the pump.
- **The confirmation waits 0.7 s after the tap.** With the keyboard open its OK appears under the finger, and the
  second tap of a double tap would give the dose unread. For the same time the button ignores taps after the dose
  changed by itself.
- **What the user saw counts.** Everything is read again at the tap. When glucose no longer counts, or the dose would
  only be recorded, or the other way round, nothing is prepared and the screen shows the new state first.
- **A reading is old from 9 minutes by the clock.** It does not count then, is struck, and its field asks for a value.
  A typed value counts until it is cleared; a new reading does not replace it.
- **So is a reading more than 5 minutes ahead of the clock,** as in upstream's loop: after the clock was set back it
  would stay the newest and seem new however old it gets. Its trend does not count either.
- **An unknown value is "--", never 0.** It cannot be switched on, and is sent to the executor as not counted.
- **A number over a limit gives no dose.** It stays in its field in red and the button names the limit. Only a
  calculated dose is cut, and "Cut from" says so. A refused point never joins the digits around it: "4.5" g stays 4,
  not 45.
- **"Total dose" is a way to type the correction.** While its field is open the total stays and the correction
  follows.
- **One state, one mapper.** `calculatorState()` makes `CalculatorState`, and `CalculatorContent` draws only that.
  Nothing may change the dose without standing there: the percentage of the settings has its own line when it is not
  100.
