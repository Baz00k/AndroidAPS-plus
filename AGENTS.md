# AAPS+

AAPS+ is upstream [AndroidAPS](https://github.com/nightscout/AndroidAPS) plus a short stack of AAPS+ commits on
`main`, rebased onto each upstream release tag. Issue #2 records its direction and the reason for each decision. Read
it before working on an addition (the YpsoPump driver, the overview screen) or changing scope or how AAPS+ follows
upstream, and record decisions there.

## Upstream

- Put each addition in its own module. Change an upstream file only to wire in an addition or to add a seam the
  addition cannot work without, written so upstream could accept it. Every upstream edit conflicts on every rebase,
  so keep each one minimal.
- Upstream's `CLAUDE.md` and `.claude/` are deleted on purpose. Each rebase keeps them deleted, including files
  upstream added since the last release.
- Rebasing `main` needs a force-push, which the `main` ruleset blocks. The maintainer lifts it for that push.
- Bring a bug found in upstream code to the maintainer with its evidence. The maintainer decides whether it is
  reported upstream.

## Therapy safety

This app commands insulin delivery; an overdose can cause severe injury or death. Therapy safety overrides every
other goal.

- For a change that affects therapy, trace the path from inputs through dosing decisions, constraints and pump
  commands to delivery records, accounting for units, time, stale or missing data, and retries.
- Treat delivery as uncertain until confirmed: distinguish requested, acknowledged and confirmed delivery, and make
  retries unable to duplicate insulin. When inputs or delivery state cannot be trusted, use the established safe
  fallback.
- Keep upstream's safety constraints and confirmations in every addition and seam.
- Keep the UI minimal, with therapy state, dose units and consequential actions unambiguous.

## Verification

- Choose coverage by behavioural risk. For therapy logic, cover dosing boundaries, invalid inputs and failure paths.
- Test observable behaviour against independently justified expectations. For external libraries, test our
  integration.
- A bug fix carries a regression test when the failure can be reproduced in a test. Every new test fails without the
  change it covers.
- Changed dosing behaviour is ready once it and its failure paths have run in simulation or replay. Passing tests or
  simulations is not clinical validation.
- Exercise changes autonomously on emulators. Use real devices over ADB for hardware-dependent behaviour (pumps, BLE,
  sensors); no personal device is the baseline. For a UI change, drive the affected flow and inspect the rendered
  result.
- Keep manual testing isolated from live therapy: send delivery actions only to simulated pumps or a verified setup
  connected to no patient, and preserve therapy settings and records on real devices.
- Report what was verified, what remains uncertain, and the gaps, including devices or simulations that were
  unavailable.

## Commits, issues and pull requests

- Use Conventional Commits: `type: brief summary`, with an optional scope.
- Keep each pull request to one concern, with a type that matches its content. Production changes found during test,
  CI or build work go in a separate pull request.
- Commit only durable tests and maintained tooling.
- Agents may narrow, defer or split an issue's scope, and say so. Adding requirements or blocking dependencies to an
  issue needs the maintainer's agreement; record other follow-ups as separate, non-blocking issues.
- When the plan or the issue turns out to be wrong, stop and report with a proposed correction.
- A pull request describes what changed, why, how it was verified, and known gaps. CI is the record of builds and
  test results, so keep command logs, test counts, hashes and toolchain inventories out of issues and pull requests.
- Resolve an issue by linking its pull request, with one line on anything decided or deferred.

## Documentation

Keep each fact in one authoritative place, and leave what source and build configuration already say to them. Add a
local document only for durable information with no existing home.
