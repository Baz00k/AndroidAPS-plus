# Using the YpsoPump with AAPS+

> YpsoPump support is still in development. Do not use it for therapy while the [README](../README.md) says so.

## Before you start

- The pump must have firmware V05.00.52. AAPS works with no other version.
- The phone must be paired with the pump over Bluetooth, and AAPS needs the pump key: the code that lets AAPS talk to
  your pump. The mylife App makes it. [ypso-keys](https://github.com/Baz00k/ypso-keys) copies it from the mylife App on
  a rooted Android phone and puts it on the AAPS phone as a pump key file, which also holds the date the pump key was
  made. Its README explains the steps. You can also paste the pump key itself, which is 64 characters long.
- When another app, such as the mylife App, makes a new pump key, the old one stops working. AAPS then needs the new
  one. Use a pump key on one device only.

## Pair the pump and enter the pump key

1. Select YpsoPump in **Configuration**, open its screen and tap **Pair**.
2. Tap your pump in the list. Its name is `YpsoPump_` followed by its serial number.
3. Confirm the Bluetooth pairing request on the phone.
4. Tap **Open pump key file** and choose the file. Or paste the pump key under **Pump key** and tap **Check pump key**.
5. Wait for "The YpsoPump is paired." If you leave before that, the pairing is not kept.

A Samsung phone's Bluetooth settings may not list the pump until you turn on the developer option that shows
unsupported Bluetooth LE devices.

To replace the pump key later, tap **Import pump key**. If the phone loses its Bluetooth pairing, tap **Pair Bluetooth
again**. AAPS keeps the pump key. **Pair** is something else: it adds a pump to AAPS.

## Your basal profile

AAPS cannot change the basal rates on this pump. On the pump, program the rates of your AAPS profile for each hour and
make that program the active one. Then tap **Read basal program** on the YpsoPump screen. This assumes U100 insulin:
with another concentration, the pump's rates are not the numbers in your profile.

The profile must start at 00:00, change only on the full hour and stay within 0 to 40 U/h. If the pump's menu does not
take a rate exactly, set the nearest one it takes, or the lower of two that are equally near: AAPS accepts that, and
calculates with the pump's rate.

**When the two differ,** AAPS sounds an alert that names the hours. The pump keeps giving its own rates. A new
profile does not take effect, and AAPS keeps calculating with the last one that did. It starts no temporary basal above
100 %, but still starts lower ones and boluses. Correct the pump's rates, or switch AAPS to a profile that has them.

**Percentages and time shifts** work only when the pump's active program has the resulting rates, or the nearest ones
the pump takes. You can keep a second set in the pump's other program, A or B, and switch both the pump and AAPS. The
pump does not switch programs during a temporary basal, so cancel that first.

## When the pump key gets old

The pump is expected to accept a pump key for about 28 days. This is an estimate. The **Key** row on the YpsoPump screen
shows when it was made and when the 28 days end, and AAPS reminds you from three days before. If the row says
"date not known", no reminder comes: note the date yourself.

If the pump no longer accepts the pump key, AAPS shows an urgent message:

- **What keeps going:** the pump gives its own basal and finishes a temporary basal or bolus that is already running.
- **What stops:** AAPS starts no bolus or temporary basal, cannot stop a running one, and does not see what the pump
  gives.

Until you import a new pump key, give and stop boluses on the pump. Use the pump at least once a day: after 24 hours
with no operation and no Bluetooth connection, it raises an alarm and stops all insulin.

## Alarms and warnings

- **Empty cartridge.** AAPS sounds an alarm when it next reads the pump. All insulin has stopped. Change the cartridge
  and put the pump back in Run. A bolus or temporary basal that was running does not resume.
- **Low cartridge or battery.** AAPS sounds no alarm by itself. Watch the colours of the status lights, whose
  thresholds you set in AAPS. Each of the pump's five battery bars counts as 20 %.
- **Other pump alarms, such as an occlusion.** AAPS does not show them. Every pump alarm stops all insulin, so look at
  the pump when it sounds.
- **AAPS does not know what the pump gave.** This happens when the connection is lost at the wrong moment. AAPS counts
  the whole bolus, but not a temporary basal, until it has read what the pump did. Do not give the bolus again. Check on
  the pump what it gave or is giving before you give more.

## The pump's clock

The pump gives its basal by its own clock. When daylight saving starts or ends, AAPS sets the pump's time by itself
within a day and tells you. It waits while a bolus runs. It does not do this when you travel to another time zone.

If the clocks differ by more than 5 minutes, AAPS warns you and starts no temporary basal above 100 %. Correct the pump
from the YpsoPump screen when no bolus is running: **Set pump time** changes only the time, and **Set pump date** only
the date.

## The pump's own history

**Pump history** on the YpsoPump screen lists what the pump recorded, such as boluses, stops, cartridge changes and
daily totals. **Refresh** reads new records from the pump. Records from before you paired the pump may be missing.

## What AAPS cannot do with this pump

- **Change basal programs or settings, stop or start the pump, or prime it.** Use the pump's menu. Stop ends a
  temporary basal or bolus for good, and the loop pauses until the pump runs again.
- **Start a combination bolus.** Start it on the pump; AAPS reads it from the pump's history.
- **Give a bolus above 30 U or above the insulin left.** Your own maximum in AAPS can be lower. The step is 0.1 U.
- **Run the closed loop during an extended bolus,** including the extended part of a combination bolus.
- **Count with the pump's daily totals.** AAPS adds up its own. The pump's are under **Pump history**.

## Remove the pump

1. Cancel a running temporary basal or extended bolus. Unpairing does not stop it, but AAPS stops counting it.
2. Tap **Unpair** on the YpsoPump screen and confirm. This deletes the pump key from AAPS.
3. If you take the pump off, stop it on its menu. **Unpairing does not stop the pump:** it keeps giving its own
   basal.

If AAPS says it could not connect to the pump while unpairing it, check on the pump what it is still giving.
