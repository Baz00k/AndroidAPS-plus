# AAPS+

AAPS+ is upstream [AndroidAPS](https://github.com/nightscout/AndroidAPS) plus a short stack of commits rebased onto
each upstream release.

- Put new work in its own module. Edit an upstream file only to wire that work in, or to add a seam it cannot work
  without, written so upstream could accept it: every upstream edit conflicts on every rebase.
- Bring a bug in upstream code to the maintainer with its evidence; the maintainer decides what happens to it.

## Therapy safety

This app commands insulin delivery; an overdose can cause severe injury or death. Therapy safety overrides every
other goal.

- For a change that affects therapy, trace the path from inputs through dosing decisions, constraints and pump
  commands to delivery records, accounting for units, time, stale or missing data, and retries.
- Treat delivery as uncertain until the pump confirms it, and make retries unable to duplicate insulin. When inputs or
  delivery state cannot be trusted, use the established safe fallback.
- Keep upstream's safety constraints and confirmations intact.
- Send delivery commands only to simulated pumps or a verified setup connected to no patient, and leave therapy
  settings and records on real devices untouched.

## Verification

- Test observable behaviour against independently justified expectations. Every new test goes red without the change
  it covers, and a bug fix carries one whenever the failure reproduces in a test. For therapy logic, cover dosing
  boundaries, invalid inputs and failure paths.
- Run changed dosing behaviour in simulation or replay. For a UI change, drive the affected flow on an emulator and
  inspect the rendered screen. Use a real device only for hardware-dependent behaviour.

## Issues and pull requests

- Pull request titles follow Conventional Commits; the squash merge makes the title the commit message.
- One concern per pull request. Production changes found during test, CI or build work get their own.
- Narrow, defer or split an issue's scope and say so. New requirements or blocking dependencies need the maintainer's
  agreement.
- When the plan or the issue turns out to be wrong, stop and propose a correction.
- A pull request states what changed, why, what was verified and what remains uncertain, and leaves build and test
  output to CI.
- Commit durable tests and maintained tooling only. Add a document only for durable information that source,
  configuration and existing documents do not already hold.
