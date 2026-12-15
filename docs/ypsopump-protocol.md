# YpsoPump protocol

How the YpsoPump behaves over BLE, for the AAPS+ YpsoPump driver and its emulator (issue 6 and its stages). What only
a pump can still answer is under [Bench questions](#bench-questions).

## Evidence

Everything observed comes from one pump on firmware V05.00.52 (master and supervisor), with one Samsung phone for
legacy and one Android 15 phone for this repository's bench session of 2026-12-14 (issue 11; no delivery command,
each result seen once). A statement with no mark was seen on that pump: on legacy's bench, in legacy's use or on
this repository's bench. Without *daily use* it may rest on a single bench run. Marks:

- *daily use*: legacy's final code depends on it on a path its months of daily therapy exercised. The strongest
  evidence here.
- *once*: seen a single time.
- *firmware not stated*: its source does not give the firmware.
- *maintainer*: the maintainer's statement, from using this pump daily. Authoritative, though not observed over BLE.
- *legacy code*: in legacy's code or notes, never seen on the pump.
- *reported*: only the research repositories (static analysis of the vendor apps, never run against a pump) or the
  SDK (verified on V05.02.03) say it. They lose wherever legacy disagrees; a disagreement is mentioned where a reader
  who met the claim elsewhere might act on it.
- *unknown*: no source answers it.

A legacy workaround is evidence of what the pump did, not a recommendation. Legacy issues and pull requests are those
of `Baz00k/AndroidAPS`. The sources, dates and observations behind each statement are in this file's git history, in
the last version that still has the fact tables (`git log -- docs/ypsopump-protocol.md`).

IDs in brackets, such as [E2], are cited from code comments and stay until issue 33 removes those citations.

This document names formats, never a pump: no serial number, Bluetooth address, key, access password, salt or therapy
value of the maintainer appears here.

## GATT

Every pump characteristic except the standard ones is `669a0c20-0008-969e-e211-` followed by the suffix below. Version
strings are unencrypted ASCII ending in one NUL; every other read and write is encrypted unless marked.

| Suffix | Use | Note | IDs |
|---|---|---|---|
| `fcbeb2147bc5` | access password | write, unencrypted | [G1] |
| `fcbeb0147bc5`, `fcbeb1147bc5` | master, supervisor firmware | 10 bytes `Vxx.yy.zz` + NUL; both `V05.00.52` | [G2] |
| `fcbee08b7bc5` | control service version | `1.3` | [G3] |
| `fcbee43b7bc5` | history service version | `1.4` | [G4] |
| `fcbee23b7bc5`, `fcbee33b7bc5` | base, settings service version | `1.1`, `1.7` (*once*); legacy read both on every connection, *daily use* | [G5] |
| `fcbee48b7bc5` | system status | read | [G6] |
| `fcbee28b7bc5` | bolus status | read | [G7] |
| `fcbee18b7bc5` | bolus start and stop | write | [G8] |
| `fcbee38b7bc5` | temporary basal start and stop | write | [G9] |
| `fcbee58b7bc5` | bolus notification | notify, unencrypted; enable with `01 00` to descriptor `00002902-0000-1000-8000-00805f9b34fb` | [G10] |
| `fcbeb3147bc5`, `fcbeb4147bc5` | setting selector, setting value | | [G11] |
| `fcbedc3b7bc5`, `fcbedd3b7bc5` | date, time | read | [G12] |
| `fcbecb3b7bc5`, `fcbecc3b7bc5`, `fcbecd3b7bc5` | event history count, index, value | | [G13] |
| `fcbec83b7bc5`, `fcbec93b7bc5` | alarm history count, index | | [G14] |
| `fcbeca3b7bc5` | alarm history value | *reported*, though legacy read alarm rows | [G15] |
| `fcff000000ff` | extended read: frames 2..n of every multi-frame read | | [G18] |

System history uses full UUIDs: count `86a5a431-d442-2c8d-304b-19ee355571fc` and index
`381ddce9-e934-b4ae-e345-eb87283db426` [G16]; value `ae3022af-2ec8-bf88-e64c-da68c9a3891a` *reported* [G17].

System status, bolus status and control version sit in service `fb349b5f-8000-0080-0010-0000feda0000`, the extended
read in `fb349b5f-8000-0080-0010-0000feda0002` [G19]. Which service holds each other characteristic is *unknown*.

- **Name.** The pump advertises `YpsoPump_` and its 8-digit serial, as Android's Bluetooth settings show it [G25]
  (*firmware not stated*). The research notes' `mylife YpsoPump XXXXXX` is wrong for this pump. They also give a
  scan-filter service `669a0c20-0008-969e-e211-ffffffffffff` (*reported*).
- **Serial and address.** A serial is 8 decimal digits starting with `10`. The Bluetooth address is `EC:2A:F0`, then
  (serial − 10,000,000) as three octets, most significant first; the pump's own serial and address follow this rule.
- **Device Information** (`0000180a-…`, serial `00002a25-…`): legacy recorded the serial there as unavailable; whether
  it is usable is *unknown*.
- *Reported:* system status and bolus status also notify; `fcff0000000a` (the pump's public key and challenge) and
  `fcff0000000b` serve the key exchange, which the driver does not do.

## Connecting: bond, password and key

Three separate checks: the Android Bluetooth bond, the access password written after connecting, and the 32-byte
session key that authenticates every encrypted message.

- **Password.** MD5 over the six address octets in display order followed by a fixed 10-byte protocol salt (in
  legacy's code and the SDK document); its 16 bytes are written unencrypted to the password characteristic [A1]. The
  password needs no PIN (*reported*).
- **Bond.** With the phone bonded, connection, password and encrypted traffic work (*daily use*). Legacy never
  connected unbonded, so whether the pump accepts an unbonded phone is *unknown*; the research notes say pairing gives
  no protection, and the SDK bonds when not bonded. Pairing raises Android's confirmation and passkey prompt; Samsung's
  settings list hid the unpaired pump until the developer option to show unsupported LE devices was on. Android once
  dropped the bond after `HCI_ERR_KEY_MISSING`; pairing again restored everything (*firmware not stated*).
- **Key.** 32 bytes, from an X25519 exchange with the pump's factory public key passed through HChaCha20, performed
  by the vendor app and its backend (*reported*); the driver imports it. A key exchange by another app invalidates the
  previous key (*once*): the pump went on sending complete responses that no longer authenticated under the old key.
  Only one device should use a key at a time (legacy notes, research).
- **Key lifetime** is *unknown*, and the sources disagree. The maintainer: keys last at most 28 days, from a source
  that does not say how the figure was found. A key stopped working in AAPS once, age not recorded; code 140 appeared
  after prolonged use of one key. Research: the 28-day limit is the vendor app's alone and the pump does not check a
  key's age. SDK: about an hour (one failed after 82 minutes), ended by time, not by another app pairing. The vendor
  app records the key's creation time (`sharedKeyDate`), which the key extractor gives as `created_at`.
- The SDK waits 300 ms after the password before encrypted reads and 500 ms before writes (*reported*).

## Framing

- **Frames.** At most 20 bytes: a header byte, then up to 19 payload bytes. The header's high nibble is the 1-based
  frame number, the low nibble the total. Every frame but the last is exactly 20 bytes; a 6-frame read has headers
  `0x16` to `0x66` (*daily use*) [F1, F2]. A total of 0 has never been seen; the SDK reads it as 1.
- **Reads** are plain GATT reads: frame 1 from the named characteristic, frames 2..n from the extended-read
  characteristic (*daily use*) [F3]. There is no request write and no notification; the research notes'
  request-and-notify flow is wrong for this pump.
- **One multi-frame read at a time.** All characteristics share the extended read, so overlapping reads take each
  other's frames [F5]. Seen *once*: frame 1 of a status read, frame 1 of a selector read, then three extended reads;
  the selector read decrypted, the status read failed authentication, and the next uninterrupted status read was fine.
  Legacy serialises its reads for the same reason.
- **Writes** are framed the same way and written frame by frame, each after the previous frame's write callback [F6].
- **Sizes.** An encrypted message is plaintext + 12-byte counter tail + 16-byte tag + 24-byte nonce. An 8-byte GLB
  (selector write; history count, index and setting selector reads) is 4 frames, the last of 4 bytes; system status
  4 frames; bolus status 6.
- Status 141 means a reassembly error (*reported*, from the vendor app's error names).

## Checksum and GLB

- **Checksum** [C1]: zero-pad the input to a multiple of 4 and reverse each 4-byte block; run CRC-32 over it with
  polynomial `0x04C11DB7`, initial value `0xFFFFFFFF`, MSB first, no final XOR; append the low 16 bits little-endian.
  Captured pump bodies validate.
- **Where.** Inside the plaintext, before the counter tail, on system status, bolus status and history values, and on
  the bolus command. Not on the temporary basal command, selector writes, setting values, history counts or date and
  time reads. The SDK puts one on date and time; for reads that is wrong, writes were never tried.
- **Bolus notification:** the last 2 bytes are the checksum of the first 11 [C5]. No source states the range: all
  four captured notifications satisfy it. Legacy treats bytes 10 to 12 as unused; the SDK names a checksum in the
  last 2 bytes.
- **GLB** (safe variable) [C6]: the value as u32 little-endian, then its bitwise complement as u32 little-endian; 8
  bytes.

## Encryption and counters

- **Cipher** [E1]: XChaCha20-Poly1305 (IETF), no associated data; the message is ciphertext, 16-byte tag, then a
  random 24-byte nonce (*daily use*). The research text agrees; its example code puts the nonce first.
- **Counter tail** [E2]: the last 12 plaintext bytes are the reboot counter (u32) and a counter (u64), both
  little-endian (*daily use*; the research notes' big-endian is wrong). In a response the u64 is the pump's read
  counter, in a write the app's write counter. Every encrypted response carries the tail.
- **Encrypted** [E13]: system status, bolus status, bolus and temporary basal commands, setting selector and value,
  date, time, history count, index and value. Unencrypted: access password, version strings, bolus notification.
- **Read counter** rises with each encrypted response within a reboot generation, across connections and idle
  links; in one 22-minute session each printed value was one above the last. Whether a new key restarts it is
  *unknown*: the first response after a new key read 173 in a generation that had started at 1 that morning.
- **Write counter.** The pump accepts a write whose counter is above the last one it accepted. Below it, the final
  frame returns 139 (*daily use*: legacy recovers by raising its counter); equal to it, the same (*once*) [X10]. The
  edges of that evidence:
    - Accepted gaps, all on selector writes: +1, +2, +1000 from a known last counter (*once*), and jumps to 4096 and
      16385 from unknown floors (each *once*). No source records a limit, and no larger jump from a known counter
      was tried. Legacy's final code relies on there being none (*legacy code*): with no known floor, as after every
      new key, it starts at 0 and doubles its step after each 139, up to a step of 2^19.
    - A reused counter returned 139, seen *once* on an event selector write that read back unmoved. So did a write
      at counter 1 in reboot generation 21 (*once*).
    - The floor moved past 36 between two of legacy's bench days, by a cause legacy recorded as unknown. A driver
      cannot assume it knows the floor.
    - Whether a reboot resets the floor is *unknown*; in reboot generation 21 the pump accepted counters 3 to 6. The
      research notes and the SDK say apps reset to 0 when the reboot counter changes and must decrypt one response
      before the first write (*reported*).

## Status codes

A command's result is the GATT status of the write callback for its final frame; earlier frames return 0. In every
observed rejection the pump state and event history were unchanged. A code on an earlier frame, a missing callback or
an unlisted code has no measured meaning: treat it as an unknown outcome [X19]. Names in the table are the vendor
app's; codes marked *reported* were never seen.

| Code | Meaning on this pump | IDs |
|---|---|---|
| 0 | Accepted at the transport. Not proof that the command took effect. | [X1] |
| 130 `0x82` | Value invalid: a temporary basal out of range (510 %, 1–14 or 1455 minutes), with no effect; a standard bolus with its total also in the combination field. | [X2, X3] |
| 131 `0x83` | Invalid ID: returned as an ATT error on a setting value read. | [X4] |
| 133 `0x85` | Android's generic GATT error; connection attempts failed with it before authentication. | |
| 134 `0x86` | Temporary basal start while one runs; not started. Research's "invalid shared key" is wrong here. | [X6] |
| 135 `0x87` | Temporary basal start while the pump is in Stop; not started. | [X7] |
| 136 | Key exchange blocked or busy (*reported*). | |
| 138 `0x8A` | Decryption failed: a write with one tag byte flipped (*once*). Selector and status were unchanged; whether the counter was used up is *unknown*. Research says counter mismatch, the SDK wrong length; neither was tried. | |
| 139 `0x8B` | Counter error: write counter at or below the pump's floor (see [Encryption and counters](#encryption-and-counters)). The SDK's "busy or timeout" is wrong here. | [X10, X11, X12] |
| 140 `0x8C` | The key is no longer accepted; the status of a read callback. Whether it also comes on the password write is *unknown*; legacy handles it there. | [X14] |
| 141 | Reassembly error (*reported*). | |
| 176 | Temporary basal command temporarily unavailable (*reported*). | |

Whether 139 always means the write had no effect is *unknown* [X13]. It was seen only on selector writes; each time
the selector did not reach the requested index, except one legacy read-back that legacy later judged confounded by
the auto-advance and never re-tested.

## System status

The decrypted body is 20 bytes: these 18, then the checksum. Fields are unsigned little-endian (*daily use*) [S1].

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | mode |
| 1 | 4 | reservoir, centi-units |
| 5 | 1 | battery, bars |
| 6 | 4 | current basal rate after any temporary basal, centi-units per hour |
| 10 | 4 | temporary basal percent |
| 14 | 4 | temporary basal minutes remaining |

- **Mode** [S2]: 3 is Stop, 10 is running; no other value has been seen. The pump has Stop, no Pause. The SDK and
  research describe a 6-byte status with modes 0–7 and battery percent; that is wrong for V05.00.52.
- **Battery** [S4]: bars 0–5; 2 and 3 seen.
- **Basal** [S7, S9]: the scheduled rate scaled by the temporary percent, rounded to 0.01 U/h (130 % read 1.3 times
  the rate, 0 % read 0.00); 0 in Stop. With no temporary basal, percent reads 100 and remaining 0 [S8].
- **Unknown level** [S5]: the reservoir reads `0xFFFFFFFF` when the pump does not know its insulin level, because it has
  not run its detection procedure since a rewind or a hard reboot (*maintainer*). Seen *once*, after a rewind:
  `03 ffffffff 03 00000000 64000000 00000000 76be`, which is mode Stop with basal 0. After a reboot it rests on the
  maintainer and a legacy code comment. While the level is unknown the pump delivers nothing: no basal, and boluses are
  disabled (*maintainer*). A legacy code comment says an empty cartridge reads the same; nothing else records that.
- **Cartridge** [S6]: the pump cannot detect whether a cartridge is in it and keeps reporting a level when one is taken
  out (*maintainer*; *once*, on 2026-12-14, with the cartridge out by the operator's word, it reported a level). A full
  cartridge holds about 175 U (*maintainer*); a new one read above 160 U, depending on the fill and the calibration
  after the rewind.

## Bolus status

The decrypted body is 44 bytes: these 42, then the checksum [S11].

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | fast block status |
| 1 | 4 | fast block bolus sequence |
| 5 | 4 | fast injected, centi-units |
| 9 | 4 | fast programmed total, centi-units |
| 13 | 1 | slow block status |
| 14 | 4 | slow block bolus sequence |
| 18 | 4 | slow injected, centi-units |
| 22 | 4 | slow programmed total, centi-units |
| 26 | 4 | combination immediate part injected, centi-units |
| 30 | 4 | combination immediate part total, centi-units |
| 34 | 4 | minutes elapsed |
| 38 | 4 | minutes programmed |

- **Block status** [S12]: 0 idle, 1 delivering; 3 was seen in the slow block while a combination bolus delivered.
- **Blocks** [S14]: a standard bolus uses the fast block. Square and combination boluses use the slow block, whose
  total is the whole amount; for a combination its injected amount includes the immediate part, which offsets 26 and
  30 report alone. The fast block stays idle for both.
- **Sequence**: the bolus sequence is that of the bolus's history row.
- **After the end** (*daily use*): a finished block reads idle whether it completed or was cancelled, and its sequence
  and amounts are cleared, so a later read cannot name the bolus. Legacy takes the end from the notification.
- A captured 0.50 U square bolus over 15 minutes read 0.17 U injected at minute 5 [S16].

## Bolus and cancel commands

Bolus start goes to `fcbee18b7bc5`: 13 bytes, the checksum appended, then encrypted.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | total, centi-units (u32 LE) |
| 4 | 4 | duration, minutes (u32 LE); 0 for a standard bolus |
| 8 | 4 | combination immediate part, centi-units (u32 LE); 0 otherwise |
| 12 | 1 | type: 1 standard, 2 extended or combination |

- **Delivered** [B1]: 3.0 U and 6.0 U standard, 0.5 U over 15 minutes square, and 1.0 U combination (0.4 U now, 0.6 U
  over 15 minutes), on legacy's bench with no cartridge in the pump. 0.1 U and any 0.1 U step [B5] and extended
  durations of 15 minutes to 12 hours in 15-minute steps [B7] (*daily use*).
- **Largest bolus** [B9]: the vendor app lets a user enter up to 30.0 U and legacy took its limit from there
  (*maintainer*). Whether the pump enforces a maximum, and what it returns beyond it, is *unknown*: no bolus above
  10 U was ever sent, and 6.0 U is the largest on record as delivered. The SDK clamps the total to 0.01–25.00 U.
  Which other amounts and durations the pump rejects, and with which code, is *unknown* too.
- **Cancel** [B2]: 13 zero bytes except byte 12, 1 for the fast block and 2 for the slow; checksum appended. A 10.0 U
  standard bolus cancelled on the same link stopped after 0.91 U; square and combination boluses were cancelled after
  a reconnection [B3].
- A standard bolus delivers about 1 U per second.
- The acknowledgement does not report the delivered amount; the history row does.

## Temporary basal command

`fcbee38b7bc5`: 16 bytes, no checksum, then encrypted: percent (u32 LE), its complement, minutes (u32 LE), its
complement [T1]. Everything below is *daily use* unless marked.

- **Range** [T2]: 0–500 % in 1 % steps, 15–1440 minutes in 1-minute steps. The pump's menu offers 0–200 % in 10 %
  steps and 15-minute steps, and the SDK states the narrower 0–200 % in 15-minute multiples. Out of range returns 130.
  The SDK says a centi-percent value is rejected with 130 and a payload of another length with 138 (*reported*).

What a command does depends on the pump's state [T5]; the first row was seen on legacy's bench:

| Command | None running | One running | Pump in Stop |
|---|---|---|---|
| X % (X ≠ 100), N ≥ 15 minutes | starts | 134, not started | 135, not started |
| any %, 0 minutes | accepted, no effect | ends it at once | accepted, no effect |
| 100 %, N ≥ 15 minutes | accepted, no effect | ends it | not measured |

- **No replace**: a change is a stop, then a start.
- A started temporary basal shows in system status within one second; remaining minutes may already read one below
  the request.
- A pump Stop ends a running temporary basal, and Run does not restore it.
- A temporary basal and a bolus, immediate or extended, run together; stopping the temporary basal leaves an extended
  bolus running.

## Bolus notification

`fcbee58b7bc5`, notify, unencrypted, 13 bytes [N1]:

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | fast block status |
| 1 | 4 | fast block bolus sequence (u32 LE) |
| 5 | 1 | slow block status |
| 6 | 4 | slow block bolus sequence (u32 LE) |
| 10 | 1 | unknown: rose by one per notification across four captures |
| 11 | 2 | checksum of bytes 0–10 ([C5]) |

- Status 1 when a block starts delivering, for example `01edbb000000000000005f4fb3` [N2].
- Status 4 when a block stops, for completion and cancellation alike; a cancelled extended bolus gave
  `000000000004ecbb00005e543c` [N3]. That BLE cancel gave 4, not the 3 that the SDK and research give for a cancel.
  Whether any notification carries 3, for example after a cancel on the pump's menu, is *unknown*.
- The end notification came about one second after delivery stopped, in one capture [N5].
- The sequence it names is that of the bolus's history row, so a bolus that ends before any status read can still be
  matched.
- Whether a bolus given on the pump's menu also notifies is *unknown*.

## Settings and basal programs

- **Read** [P1]: write an encrypted GLB of the setting ID to the setting selector (a write that uses a counter), read
  the selector back for the selected ID, then read the value as an encrypted 8-byte GLB.
- **Setting 1** is the active program: 3 for A, 10 for B [P2].
- **Settings 14–37** are program A's hourly rates for 00:00 to 23:00, 38–61 program B's, in centi-units per hour; all
  48 matched the pump's screen [P3].
- Reading a value did not move the setting selector, seen *once* for one setting. The event selector does move.
- Switching program on the pump's menu adds one history row per switch.
- **Writes** are *unknown*: legacy never wrote a rate or setting 1 (Q1 to Q3). The SDK describes them: GLB(ID) to the
  selector, then GLB(rate in centi-units per hour) to the value, and a switch as 3 or 10 written to setting 1
  (*reported*). A status 8 on a configuration write, mentioned once in legacy issue 14 with no setting, value, date or
  counter, is not counted: the maintainer does not recall such a write.

## History

A history value decrypts to 19 bytes: this 17-byte payload, then the checksum [H2]. Fields are unsigned
little-endian; alarm rows share the layout.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | pump wall-clock seconds since 2000-01-01 00:00:00 |
| 4 | 1 | event type |
| 5 | 2 | value 1 |
| 7 | 2 | value 2 |
| 9 | 2 | value 3 |
| 11 | 4 | event sequence |
| 15 | 2 | ring index at the time of the read |

### Reading rows

- Counts and indexes, of event, alarm and system history alike, are encrypted 8-byte GLBs [H1].
- **Select** a row by writing an encrypted GLB index to the index characteristic; reading it returns the current
  index [H3].
- **Index 0 is the newest row**, and indexes shift as rows are appended: identify a row by its sequence, never its
  index.
- **The selector is pump state.** It keeps its position between reads and across reconnects (three times on
  2026-12-14), including a position left by an earlier write whose result was unknown.
- **Reading a value advances the event selector** by one, toward older rows [H6].
- **Ring size** [H7]: the event ring holds 3000 rows; the count stayed 3000 when a row was added. Alarm and system
  counts read 200 and 600; no source records either read after an alarm or a system event, so their ring sizes are
  *unknown*.
- **Sequence** is one counter shared by all event families, so consecutive boluses have gaps. It continued across
  reboots, and history was kept.
- **Timestamp** [H11]: the pump's wall clock, not UTC (*daily use*): 842796136 is 2026-09-15 14:02:16, the time the
  pump showed. Research reads it as UTC since 2000, the SDK as Unix time; both are wrong here.

### Event types

- **Running rows become finished rows in place**, keeping sequence and timestamp: 1 → 3, 19 → 2, 17 → 18; a finished
  row's delivered total can still change (*daily use*).
- **2, standard bolus done**: value 1 is the delivered amount in centi-units, a partial one after a cancel (10.0 U
  cancelled read 91). It does not say whether the bolus came from the pump's menu or BLE.
- **3, extended bolus done**: value 1 delivered centi-units, value 2 elapsed whole minutes, which equals the
  programmed duration on completion and is less when cancelled (*daily use*). The row keeps the start timestamp. An
  earlier legacy comment called value 2 the programmed duration, and the SDK a second amount; both are wrong here.
- **18, combination done**: value 1 delivered total, value 2 immediate part, value 3 minutes; a cancelled one read
  value 1 = 40.
- **9, temporary basal started**: value 1 percent, value 2 requested minutes, written at the start, before status shows
  it running. When it ends the same row (same sequence, start timestamp) becomes **10**: value 1 keeps the percent and
  value 2 becomes the elapsed whole minutes: the requested minutes on expiry, fewer after a BLE stop, a menu cancel or a
  pump Stop, 0 within the first minute. No type 32 row was written for any end, a menu cancel included, and a rejected
  command (130, 134, 135) adds no row (*daily use*).
- **14**: value 1 = 3 on Stop, 10 on Run. A Stop during a temporary basal first rewrites its row, then appends 14
  (*daily use*).
- **12 and 13, date and time set** [H24], *firmware not stated*: stamped with the clock they replaced. Type 12 carries
  day, month and year − 2000 and keeps the time of day; type 13 carries hour, minute and second and keeps the date.
- **4, priming finished, and 16, rewind finished** appear on priming and rewind. Type 4's value 1 is the primed
  amount in centi-units (*legacy code*).
- **Alarms** [H27]: 101 battery empty, 103 no cartridge and 104 cartridge empty matched the pump's alarm screen; 101's
  value 1 read 65535 or small numbers of unknown meaning.
- *Unknown*: the values of 6, basal program changed (never read off the pump; Q15), 23, daily total (Q16), 29–31, bolus
  aborted, and 32, temporary basal aborted, which was never observed; and the layout of system history rows.
- The other numbers (5, 7, 8, 20–34; alarms 100, 102, 105–108; 150) come from the SDK's and research's code, which
  agree and may share one ancestor (*reported*). The SDK's document differs again (8 temporary basal started, 14 date
  or time set, 102 occlusion), and is wrong for 8 and 14 here. Legacy acts only on 32, which ends its tracking of a
  running temporary basal.

## Pump clock

- **Read** [K1]: date decrypts to 4 bytes (year u16 LE, month, day) and time to 3 (hour, minute, second), with no
  checksum. Bytes `ea 07 09 10` and `17 35 1c` read 2026-09-16 23:53:28, matching the phone. Date and time are two
  reads, so a pair taken around midnight can straddle two days (*legacy code*).
- **Local time, set by hand** (*firmware not stated*): no DST change and no time zone; the user sets it to the minute.
  It drifts: about 40 s off the phone in daily use, and bolus end times about 15 s behind the phone on the bench.
- Every set writes a change row (types 12 and 13); one time save added exactly one. After a forward time save on
  the pump, BLE was unavailable for a while (*once*). The vendor app refuses to connect when the two clocks differ
  too much (*reported* in legacy issue 307).
- **Writes** are *unknown*: legacy never sent one (Q4, Q5). The SDK writes the same layouts with a checksum, encrypted
  (*reported*).
- After a sequence reset the clock restarts and no change row is written (*reported*); none happened in legacy's use.

## Reboot

- **Storage mode** (Stop, battery out for five minutes, restart; user manual §7.7) reboots the pump, seen *once* [R1]:
  the reboot counter rose by one, the read counter restarted at 1, the same key kept working, and the pump ran its
  self-test and asked for date and time. Generations up to 21 followed, each keeping history and sequence; the reboot
  counter still read 21 on 2026-12-14.
- After a reboot the reservoir reads `0xFFFFFFFF` until detection runs (*maintainer*, legacy code comment; see
  [System status](#system-status)). The write counter after a reboot is open (see
  [Encryption and counters](#encryption-and-counters)).
- **A rewind** shows the boot screen and self-test but does not change the reboot counter; the read counter continues.
- Removing the battery for a moment does not reboot the pump: an internal rechargeable supply keeps it running, and
  restarts are near impossible in daily use (*reported* in legacy issues).

## Timings

Bolus speed, notification delay and temporary basal appearance are in their sections.

- GATT traffic takes about 60 ms per frame (*firmware not stated*).
- A full read of both programs (50 selector writes, 48 hourly values, active program twice, clock) took 60–85 s, the
  per-write time dominated by phone-side keystore work. With the loop running it almost never completed, because legacy
  abandons it whenever another command is queued. An active-program check took 3.8 s.
- A temporary basal from idle took 5–6 s, a replacement about 9 s with a 1–2 s gap between stop and start; 22 of 24
  commands completed in 1–8 s, mostly phone-side commits.
- On one day of daily use, 70 of 184 connection attempts failed, each within 1–4 s, most between 00:00 and 03:00
  (*firmware not stated*).
- Seen *once* on 2026-12-14:
    - The pump did not end an idle link within 900 s. Nothing longer was tried, so how long it keeps one, and how it
      advertises after ending one, are *unknown*.
    - After the phone closed its GATT client without a disconnect call, the pump was advertising 9075 ms later.
    - With Bluetooth switched off on the phone, no disconnect reached the transport within 10 s, the link still read
      ready, and the phone reported the pump as bonded. Carrying the phone out of range was not tried.

## Bench questions

Each is answered by one observation on a bench pump connected to no one; record the date, firmware and counter
values. When one is answered, write the answer into the section it concerns and delete the question. Questions 1, 3
and 15 change what the pump delivers if the pump accepts them.

To ask on the bench:

- **Q1** Does a write of one hourly rate to the inactive program (setting 38 while A is active) return 0 on its final
  frame, and which code does it return if not? For issue 19.
- **Q2** After that write returns 0, does reading setting 38 back return the written value? For issue 19.
- **Q3** Does writing 10 to setting 1 while A is active make the pump's screen show program B? For issue 19. The
  probe's `program-switch` step reads the newest history rows after its switch over BLE, so the same run shows the row
  a BLE switch writes.
- **Q15** After switching from A to B on the pump's menu, what are the type and values of the newest event row? For
  issue 15.
- **Q4** Does a date write to `fcbedc3b7bc5` change the date on the pump's screen, and which type 12 row does it add?
  For issue 20.
- **Q5** Does a time write to `fcbedd3b7bc5` change the time on the pump's screen, and which type 13 row does it add?
  For issue 20.

Waiting for a later stage:

- **Q16** On a day whose total the pump shows, what are the values of that day's type 23 row? Waits for issue 21,
  which builds daily totals only if this is answered.
- **Q26** After a storage-mode reboot, what date and time does the pump show before the user sets it, and does setting
  it add a type 12 or 13 row? Waits for issue 14: if setting the clock after a reboot adds no change row, rows written
  before the reboot and not yet read cannot be placed in time.
