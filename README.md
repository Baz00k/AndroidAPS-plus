# AAPS+

AAPS+ is [AAPS](https://github.com/nightscout/AndroidAPS) with a few extras. It follows every AAPS release, and
everything not listed below works exactly as in AAPS.

<p>
<img src="https://github.com/user-attachments/assets/ca661373-72c8-427f-b01d-c5d93e5f2bef" width="260" alt="The home screen: glucose, forecast, six tiles, graph and the Calculator button">
<img src="https://github.com/user-attachments/assets/4205bd49-0344-465c-ac06-5c280009b2df" width="260" alt="The bolus calculator with 60 g of carbs entered and the dose on its button">
</p>

## What's extra

- **A new home screen.** Glucose, forecast, insulin and carbs on board, target, loop and supplies at a glance. Insulin,
  carbs and the calculator are one tap away, and you choose the graphs and buttons.
- **A new bolus calculator.** Every option of the AAPS calculator, with what each value adds or takes away and the dose
  on its button. Unlike in AAPS, turning insulin on board or glucose off and on again also turns carbs on board or the
  target back on, so the same taps can give a different dose.
- **YpsoPump support (in development).** Don't use it for therapy yet. See the [guide](docs/ypsopump.md).

The home screen and the calculator are for phones. Tablets and AAPSClient keep those of AAPS.

## Installing

There is no APK to download: [build AAPS+ yourself](docs/building.md), as you do AAPS. Signed with the same keystore as
your AAPS, it installs over it and keeps your settings and history.

Export your settings first, and always update in place: uninstalling, or going back to an older version, can erase your
settings and history.

For everything else, see the [AAPS documentation](https://wiki.aaps.app) and the AAPS community on
[Discord](https://discord.gg/4fQUWHZ4Mw).

## Found a problem?

If it also happens in AAPS, [report it to AAPS](https://github.com/nightscout/AndroidAPS/issues). If it only happens in
AAPS+, [open an issue here](https://github.com/Baz00k/AndroidAPS-plus/issues).

## Supporting AAPS

AAPS+ wouldn't exist without the AAPS developers. If you'd like to donate, please support them, in Bitcoin:
`3KawK8aQe48478s6fxJ8Ms6VTWkwjgr9f2`
