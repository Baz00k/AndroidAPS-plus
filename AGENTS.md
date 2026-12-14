# AAPS+

AAPS+ is [AndroidAPS](https://github.com/nightscout/AndroidAPS), an app that commands insulin delivery, plus a short
stack of commits on `main` that is rebased onto each upstream release. The stack adds what upstream will not take: a
YpsoPump driver and a replacement overview screen.

## Therapy safety

Therapy safety overrides every other goal: an overdose can cause severe injury or death.

- For a change that can alter dosing, trace it through every stage it touches, from inputs to the delivery record:
  dosing decision (`APS`, `Loop` or a user dialog) → `ConstraintsChecker` → `CommandQueue` → `Pump` driver →
  `PumpSync`. Account for units, time, stale or missing data, and retries.
- Treat delivery as uncertain until the pump confirms it, and make a retry unable to deliver twice. When inputs or
  delivery state cannot be trusted, use the established safe fallback.
- Keep upstream's safety constraints and confirmations on every path that reaches the pump.

## Three ways to do harm

1. **Delivering insulin.** Send delivery commands only to the virtual pump, a pump emulator, or a bench pump verified
   to be connected to no one.
2. **Erasing therapy data.** AAPS+ keeps stock AAPS's application id, so a build installs over the app that runs
   someone's loop. Install builds and run instrumented tests on an emulator you started; the tests clear the app's
   settings. Use a physical device only for hardware-dependent behaviour, and update it only with `adb install -r` of
   a build whose `DATABASE_VERSION` is at least the installed one: an uninstall erases its therapy settings and
   records, and so does a downgrade, because Room then drops the whole database.
3. **Posting upstream.** Issues, comments and pull requests go to this fork; pass `-R` to `gh`, because the checkout
   also has an `upstream` remote. Nothing goes to `nightscout/AndroidAPS`, which rejects AI-written contributions.
   Bring a bug in upstream code to the maintainer with its evidence, and leave the code as it is until they decide.

## Upstream is the base

Every edit to an upstream file conflicts on every rebase. Put new work in its own module, and edit an upstream file
only to wire that work in, or to add a seam it cannot work without, written so upstream could accept it.

## Verifying

- `main` carries a release version, so Gradle stops with "There are uncommitted changes" while a tracked file is
  modified. Commit before you run it; the pull request is squashed on merge.
- The unit-test task depends on the module type, and a root-level task skips every module that lacks it:
  `testFullDebugUnitTest` for `:app` and `:wear`, `testDebugUnitTest` for an Android library, and for a multiplatform
  module `testAndroidHostTest` (`androidHostTest`) and `jvmTest` (`commonTest`). CI runs all of them on a pull request.
- Test observable behaviour against expectations justified independently of the code. A new test goes red without the
  change it covers, and a bug fix carries one whenever the failure reproduces in a test. For therapy logic, cover
  dosing boundaries, invalid inputs and failure paths.
- Run changed dosing behaviour in simulation or replay. For a UI change, drive the affected flow on an emulator and
  inspect the rendered screen.

## Pull requests and issues

- Titles follow Conventional Commits; the squash merge makes the title the commit message.
- One concern per pull request. A production change found during test, CI or build work gets its own.
- A pull request states what changed, why, what was verified and what remains uncertain. CI is the record of build
  and test results.
- Narrow, defer or split an issue's scope and say so. New requirements or blocking dependencies need the maintainer's
  agreement.
- When the plan or the issue turns out to be wrong, stop and propose a correction.
- Commit durable tests and maintained tooling only.

## Where code lives

- `core/interfaces` holds the contracts. Their implementations are in `implementation` (command queue, pump sync),
  `plugins/*` (the loop and algorithms in `plugins/aps`, limits in `plugins/constraints`) and `pump/*` (one driver per
  module; `pump/virtual` is the simulated pump).
- A module that applies `kmp-android-library` is Kotlin Multiplatform, shared with the iOS and desktop shells: its
  `commonMain` compiles without Android or `java.*` imports. Most pump drivers are plain Android libraries.
- Dependency injection is Metro: a class joins the graph through its own annotations (`@ContributesTo`,
  `@ContributesIntoMap`), so wiring a new module in is its dependency line.

## Read first

| Before you                                 | Read                                          |
| ------------------------------------------ | --------------------------------------------- |
| rebase `main` onto a new upstream release  | [rebasing.md](docs/rebasing.md)               |
| work on a pump driver or its emulator      | [ypsopump-driver.md](docs/ypsopump-driver.md) |
| work on the overview screen                | [overview.md](docs/overview.md)               |

## Documentation

`docs/` holds AAPS+'s own documents; `_docs/` holds upstream's design notes. Add a document only for durable
information that source, configuration and existing documents do not already hold.
