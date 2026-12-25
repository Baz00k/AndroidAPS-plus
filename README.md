# AAPS+

AAPS+ is [AAPS](https://github.com/nightscout/AndroidAPS) with a few extras. It follows every AAPS release, and
everything not listed below works exactly as in AAPS.

<p>
<img src="https://github.com/user-attachments/assets/ca661373-72c8-427f-b01d-c5d93e5f2bef" width="260" alt="The home screen: glucose, forecast, six tiles, graph and the Calculator button">
<img src="https://github.com/user-attachments/assets/4205bd49-0344-465c-ac06-5c280009b2df" width="260" alt="The bolus calculator with 60 g of carbs entered and the dose on its button">
</p>

## What's extra

- **A new home screen.** It shows glucose, the loop's forecast, insulin and carbs on board, target, loop, profile and
  supplies at a glance, with the graph below, or beside them when you turn the phone. Insulin, carbs and the calculator
  are one tap away. You choose the graphs and the buttons.
- **A new bolus calculator.** It has every option of the AAPS calculator, shows how many units each value adds or
  takes away, and has the dose on its button. What it does differently:
  - OK in the confirmation only works after a moment, so a double tap can't confirm a dose you haven't read.
  - When you confirm, it checks again. If the dose would now be smaller, for example because insulin was given
    elsewhere, nothing is given and you see the new dose.
  - Turning insulin on board off and on again also brings carbs on board back, and glucose brings back the target. AAPS
    leaves them off, so the same taps can give a different dose.
- **YpsoPump support (in development).** It can connect to the pump, read its status and history, set temporary basals,
  and give standard and extended boluses. Don't use it for therapy yet. See the [guide](docs/ypsopump.md).

The home screen and the calculator are for phones. Tablets and AAPSClient keep those of AAPS. Both are new and have only
been tested on an emulator with a virtual pump, so check each dose before you confirm it.

## Installing

There is no APK to download: [build AAPS+ yourself](docs/building.md), as you do AAPS. Signed with the same keystore as
your AAPS, it installs over it and keeps your settings and history.

- Export your settings before you install it.
- Always update in place. Uninstalling, or going back to an older version, can erase your settings and history.

For setup and everyday use, follow the [AAPS documentation](https://wiki.aaps.app). The AAPS community is on
[Discord](https://discord.gg/4fQUWHZ4Mw).

## Found a problem?

If it also happens in AAPS, [report it to AAPS](https://github.com/nightscout/AndroidAPS/issues). If it only happens in AAPS+,
[open an issue here](https://github.com/Baz00k/AndroidAPS-plus/issues).

## Supporting AAPS

AAPS+ wouldn't exist without the AAPS developers. If you'd like to donate, please support them:

<img src="https://cdn.iconscout.com/icon/free/png-256/bitcoin-384-920569.png" srcset="https://cdn.iconscout.com/icon/free/png-512/bitcoin-384-920569.png 2x" alt="Bitcoin Icon" width="100">

3KawK8aQe48478s6fxJ8Ms6VTWkwjgr9f2
