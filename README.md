# AAPS+

AAPS+ is [AAPS](https://github.com/nightscout/AndroidAPS) plus a short stack of commits, rebased onto each upstream
release. Its version names end in `-plus`.

What the stack adds:

- **YpsoPump driver, in development.** It pairs, reads status and history, checks the AAPS profile against the pump's
  basal schedule, and sets temporary basals. It cannot bolus. It has not passed upstream's pump driver acceptance
  criteria. Do not use it for therapy.

Everything else is upstream AAPS. For setup, usage and help, use AAPS's documentation and community:

* Wiki: https://wiki.aaps.app
* Discord: https://discord.gg/4fQUWHZ4Mw

## Installing over AAPS

AAPS+ has the same application id as AAPS, so it installs over AAPS and keeps its settings and records.

- Export your settings first.
- Update in place. Uninstalling, or going back to a build of an older AAPS version, can erase your therapy settings
  and records.
- On the phone it is labelled **AAPS+**, and its icon has a plus badge.

## Reporting problems

- If the problem also happens on stock AAPS, report it to upstream as usual.
- If it happens only on AAPS+, open an issue here: https://github.com/Baz00k/AndroidAPS-plus/issues

## Supporting AAPS

AAPS+ is built on the work of the AAPS developers. Donations go to them:

<img src="https://cdn.iconscout.com/icon/free/png-256/bitcoin-384-920569.png" srcset="https://cdn.iconscout.com/icon/free/png-512/bitcoin-384-920569.png 2x" alt="Bitcoin Icon" width="100">

3KawK8aQe48478s6fxJ8Ms6VTWkwjgr9f2
