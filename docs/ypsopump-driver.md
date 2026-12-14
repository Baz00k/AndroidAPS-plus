# YpsoPump driver

The driver is the reason AAPS+ exists. It is written from scratch against the pump APIs of the upstream release
`main` sits on.

- **Acceptance** is upstream's [PUMP_DRIVER_ACCEPTANCE.md](../_docs/PUMP_DRIVER_ACCEPTANCE.md). The driver passes each
  requirement, or marks it as not possible for this pump with the reason.
- **How to build the emulator and its scenario tests** is in upstream's `pump-emulator-scenarios` skill. That file
  names it, and AAPS+ removed it with the rest of upstream's agent setup. Read it from the base release:
  `git show "$(git describe --tags --abbrev=0)":.claude/skills/pump-emulator-scenarios/SKILL.md`.
- **Order of proof:** the emulator, then the scenario tests through the real command queue, then a bench pump
  connected to no one. Hardware waits until the scenarios pass.
- **Module:** its own module under `pump/` with its emulator beside it, as `pump/diaconn` and
  `pump/diaconn/emulator` are. The plugin class registers itself by annotation, so the upstream edits are the
  `include` lines in `settings.gradle` and the `pumpTestSources` entry in `app/build.gradle.kts`. A change to core is
  the seam of last resort.
- **Facts come from the legacy fork,** [Baz00k/AndroidAPS](https://github.com/Baz00k/AndroidAPS): the Ypso protocol
  in its `pump/ypsopump`, and hardware behaviour seen on real pumps in its closed issues, such as #310 (GATT
  connection failures), #275 (history clock reads) and #278 (bolus records). Its code targets pump APIs that upstream
  has replaced: take the facts and write the code new.
