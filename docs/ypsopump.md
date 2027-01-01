# Using the YpsoPump with AAPS+

> YpsoPump support is still in development. Do not use it for therapy while the [README](../README.md) says so.

## Before you start

- The pump needs firmware V05.00.52 or newer. Newer versions should work, but only V05.00.52 has been tested.
- AAPS needs the pump key, which the mylife App makes with the pump. [ypso-keys](https://github.com/Baz00k/ypso-keys)
  copies it from the mylife App on a rooted Android phone into a pump key file. Its README explains the steps.
- Do not use AAPS and an official app for the pump at the same time. Official apps make a new key on their own, and
  the key in AAPS then stops working.
- **Only one phone may control the pump at a time.** To switch phones, turn Bluetooth off on the old one first. Even
  with its loop disabled, AAPS can cancel a running temporary basal when it starts.

## Pair the pump

1. In AAPS, select YpsoPump in **Configuration**, open its screen and tap **Pair**.
2. On the pump, turn on Bluetooth, then open **Settings > Bluetooth pairing**. The pump waits 2 minutes for the phone.
3. In AAPS, tap your pump. Its name is `YpsoPump_` followed by its serial number.
4. Confirm the pairing request on the phone. If it asks for a code, type the one on the pump within 30 seconds.
5. Tap **Open pump key file** and choose the file. Or paste the key and tap **Check pump key**.
6. Wait for "The YpsoPump is paired." If you leave before that, the pairing is not kept.

If the phone is already paired with the pump over Bluetooth, the pump is listed at once and you can skip steps 2 and 4.

To replace the key later, tap **Import pump key**. If the Bluetooth pairing is lost, open **Settings > Bluetooth
pairing** on the pump and tap **Pair Bluetooth again** in AAPS. The key is kept.

## Your basal profile

AAPS cannot write a basal program to this pump. On the pump, set the rates of your AAPS profile for each hour, make
that program the active one, then tap **Read basal program** in AAPS. This assumes U100 insulin: with another
concentration, the pump's rates are not the numbers in your profile.

The profile must start at 00:00, change only on the full hour and stay within 0 to 40 U/h. If the pump's menu does not
take a rate exactly, set the nearest one, or the lower of two that are equally near. AAPS then calculates with the
pump's rate.

**If the two differ,** AAPS sounds an alert that names the hours. The pump keeps its own rates, and a new profile does
not take effect. AAPS starts no temporary basal above 100 %, but still sends lower ones and boluses. When the loop asks
for more than 100 %, the pump goes back to its own basal. AAPS counts the profile's basal, not the pump's, so insulin on
board is wrong until the two match, and AAPS does not correct it afterwards. Correct the pump's rates, or switch AAPS to
a matching profile.

**If AAPS cannot read the pump's rates,** it goes on with the ones it read last. After about 15 minutes AAPS sounds an
alert, and repeats it until a read succeeds. If you changed the basal on the pump, tap **Read basal program**: until
that works, insulin on board can be wrong. If AAPS sees that the rates changed, it starts no temporary basal above
100 % until it has read them. After AAPS restarts, the loop waits for the first read.

**Percentages and time shifts** need the resulting rates on the pump too. You can keep a second set in the pump's other
program, A or B, and switch both the pump and AAPS. Cancel a temporary basal first: the pump does not switch programs
during one.

**Scenes** that set a profile or a percentage follow the same rule. If the resulting rates are not on the pump, AAPS
sounds the alert above and keeps the profile from before. The scene still shows its percentage, and the home screen
shows the profile from before with the time the scene has left. While a scene runs, AAPS takes no other profile
switch: change the scene or end it first. A scene that leaves the profile out works as usual.

## When the key gets old

The pump is expected to accept a key for about 28 days. The **Key** row shows when that ends, and AAPS reminds you from
three days before. To choose the day yourself, tap the gear on the YpsoPump screen, then **Key reminder**. The reminder
comes when AAPS first reads the pump after 09:00 that day. A new key starts without the day you set. If the row says
"date not known", no reminder comes unless you set a day.

If the pump stops accepting the key, AAPS shows an urgent message. AAPS then cannot give, stop or see any insulin. The
pump carries on with its basal and anything already running. Give and cancel boluses on the pump until you import a new
key. Use the pump at least once a day: after 24 hours with no operation and no Bluetooth connection, it raises an alarm
and stops all insulin.

## Alarms and warnings

- **Empty cartridge.** AAPS sounds an alarm when it next reads the pump. All insulin has stopped. Change the cartridge
  and put the pump back in Run. A bolus or temporary basal that was running does not resume.
- **Low cartridge or battery.** AAPS sounds no alarm. Watch the status lights. Each of the pump's five battery bars
  counts as 20 %.
- **Other pump alarms, such as an occlusion.** AAPS does not show them. Every pump alarm stops all insulin, so look at
  the pump when it sounds.
- **A delivery whose outcome is not known.** Until AAPS has read what the pump did, it counts the whole bolus and a
  temporary basal above 100 %. For a lower temporary basal it counts the normal basal. Check the pump before you give
  more.

## The pump's clock

The pump gives its basal by its own clock. When daylight saving starts or ends, AAPS sets that clock within a day and
tells you. It does not do this when you travel to another time zone.

If the clocks differ by more than 5 minutes, AAPS warns you and starts no temporary basal above 100 %. The loop stays at
100 % where it would go higher. Use **Set pump time** and **Set pump date** when no bolus is running. Each sets only its
own part.

## The pump's history

**Pump history** lists what the pump recorded, such as boluses, stops, cartridge changes and daily totals. **Refresh**
reads new records. Records from before you paired the pump may be missing.

## What AAPS cannot do with this pump

- **Change basal programs or settings, stop or start the pump, or prime it.** Use the pump's menu. Stop ends a
  temporary basal or bolus for good, and the loop pauses until the pump runs again.
- **Start a combination bolus.** Start it on the pump; AAPS reads it from the pump's history.
- **Give a bolus above 30 U or above the insulin left.** The step is 0.1 U.

## Remove the pump

1. Cancel a running temporary basal or extended bolus. Unpairing does not stop it, but AAPS stops counting it.
2. Tap **Unpair** and confirm. This deletes the key from AAPS.
3. If you take the pump off, stop it on its menu. **Unpairing does not stop the pump:** it goes on giving its basal.

If AAPS says it could not reach the pump while unpairing, check on the pump what it is still giving.
