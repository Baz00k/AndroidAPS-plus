# AAPS+

AAPS+ is upstream [AndroidAPS](https://github.com/nightscout/AndroidAPS) plus a short stack of commits rebased onto
each upstream release. It adds a YpsoPump driver and a replacement overview screen.

## Upstream

- Put each addition in its own module. Edit an upstream file only to wire in an addition or to add a seam the
  addition cannot work without, written so upstream could accept it. Every upstream edit conflicts on every rebase.
- Keep upstream's `CLAUDE.md` and `.claude/` deleted through each rebase, including files upstream adds later.
- Bring a bug found in upstream code to the maintainer with its evidence. The maintainer decides whether it is
  reported upstream.

## Therapy safety

This app commands insulin delivery; an overdose can cause severe injury or death. Therapy safety overrides every
other goal.

- For a change that affects therapy, trace the path from inputs through dosing decisions, constraints and pump
  commands to delivery records, accounting for units, time, stale or missing data, and retries.
- Treat delivery as uncertain until the pump confirms it, and make retries unable to duplicate insulin. When inputs or
  delivery state cannot be trusted, use the established safe fallback.
- Keep upstream's safety constraints and confirmations intact.
- Keep the UI minimal, with therapy state, dose units and consequential actions unambiguous.
- Send delivery commands only to simulated pumps or a verified setup connected to no patient, and leave therapy
  settings and records on real devices untouched.

## Verification

- Test observable behaviour against independently justified expectations. For therapy logic, cover dosing boundaries,
  invalid inputs and failure paths.
- Every new test goes red without the change it covers. A bug fix carries one whenever the failure reproduces in a
  test.
- Run changed dosing behaviour and its failure paths in simulation or replay before calling it ready. Passing tests
  and simulations are not clinical validation.
- Exercise changed behaviour on an emulator; for a UI change, drive the affected flow and inspect the rendered screen.
  Use real devices over ADB only for hardware-dependent behaviour.

## Commits, issues and pull requests

- Commit messages and pull request titles follow Conventional Commits.
- One concern per pull request, with a type that matches its content. Production changes found during test, CI or
  build work go in their own pull request.
- Commit only durable tests and maintained tooling.
- Narrow, defer or split an issue's scope and say so. Adding requirements or blocking dependencies needs the
  maintainer's agreement; record other follow-ups as separate, non-blocking issues.
- When the plan or the issue turns out to be wrong, stop and report with a proposed correction.
- A pull request states what changed, why, what was verified and what remains uncertain. CI is the record of builds
  and tests, so leave command logs, test counts, hashes and toolchain inventories out of issues and pull requests.
- Resolve an issue by linking its pull request, with one line on anything decided or deferred.

## Documentation

Keep each fact in one authoritative place, and leave what source and build configuration say to them. Add a local
document only for durable information with no existing home.
