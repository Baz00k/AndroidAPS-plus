# Rebasing onto an upstream release

`main` is an upstream release tag plus one squashed commit per merged pull request.

1. **Find both bases.** Fetch `upstream` with its tags. The new base is the tag the maintainer named, otherwise
   upstream's latest release; the old base is `git describe --tags --abbrev=0 --exclude='*-plus.*' main`, which skips
   AAPS+'s own release tags. Done when both resolve locally.
2. **Rebase on a branch.** From `main`, create `rebase/<new-tag>` and run `git rebase --onto <new-tag> <old-tag>`.
   Resolve each conflict so the AAPS+ change survives with the smallest upstream edit. Drop a stack commit only when
   the new release contains its change. Done when `git range-diff <old-tag>..main <new-tag>..HEAD` shows every stack
   commit kept with its intent or dropped for that reason.
3. **Keep upstream's agent setup out.** Resolve modify/delete conflicts on `CLAUDE.md` and `.claude/` as deletions,
   and delete what upstream added there since the old tag, in the stack commit that removed the rest. Done when
   `git ls-files CLAUDE.md .claude` prints nothing.
4. **Check the documents.** Done when every upstream path, Gradle task and symbol that `AGENTS.md` and `docs/` name
   still exists, or is corrected in the stack commit that owns the document.
5. **Check the home.** `:plus:home` leans on upstream behaviour that can change without a compile error or a red test.
   Go through upstream's diff between the two tags. Done when each point below holds or its code is corrected in the
   stack commit that owns it:
   - `OverviewScreen` and `MainScreen` host nothing that `HomeScreen` lacks: a dialog, a sheet, an effect, a request.
   - `MasterActionExecutorImpl.prepareBatch` still refuses the target and the profile while a scene runs, except a Hypo
     target, and `ScenesViewModel` still makes the card of the running scene also while the loop is held.
   - `SmbState` still means what `RunningModeRing` draws: `ON` filled, `BLOCKED` an outline, `OFF` nothing.
   - `CancelQuestion` still does what `ManageSheetHost` does with each side effect of `ManageViewModel`.
   - The insulin dialog and the calculator force "record only" in exactly the cases of `manualDose()` in
     `HomeAvailability.kt`. A wrong "Log insulin" can double a dose. The reasons in `runningLoop()` and `refusal()` still
     match what upstream refuses.
   - `CommandQueue.cancelAllBoluses` still clears the progress of an automatic bolus before it returns:
     `AutomaticBolusViewModel.stop()` tells an old bolus from a new one by that.
   - Upstream still marks what it does not know as the mappers expect: `"-"` for an age (`StatusViewModel`), an empty
     target text and `" - "` inside one, a deviation slope of 999.
   - `QuickWizardMode.CARBS` is still 2, as `QUICK_WIZARD_CARBS` says.
   - The graph flows keep their unit and sign: sensitivity as percent above or below 100, insulin effect
     (`bgi`) above zero for a fall, activity per minute (`HomeGraphViewModel.readLane`).
   Then open the home on an emulator with the virtual pump and tap through More.

   `:plus:calculator` leans on upstream in the same way:
   - `DoseFlow` still does all that `WizardDialogViewModel.deliverManualWizard()` does, and `toInputs()` sends the same
     inputs.
   - `Previewer` still calls `BolusWizard.doCalc()` as `MasterActionExecutorImpl.prepareWizard()` does.
   - The host of `EventShowDialog` still drops an open dialog without `onCancel` when the screen is turned, and still
     calls it at `closeAt`.
   - `WizardDialogViewModel` still forces "record only" in the cases of `FactsReader`, and `recordOnly()` is still
     only `BolusWizard.executeRecordOnly()`.
   - `bgRange`, the steps and what a switch turns off with it are unchanged.
   Then give a dose to the virtual pump from it.
6. **Run CI on the branch.** Push it and run `gh workflow run "AAPS+ CI" --ref rebase/<new-tag>`. Fix a failure in the
   stack commit that caused it. Done when the run is green.
7. **Replace `main`.** Its ruleset blocks force-pushes: ask the maintainer to switch it off, run
   `git push --force-with-lease origin rebase/<new-tag>:main`, and ask them to switch it back on. Done when
   `origin/main` is the rebased head, the ruleset is active and the branch is deleted.
8. **Disable upstream's new workflows.** Done when `gh workflow list --all` shows `AAPS+ CI` as the only active one.
