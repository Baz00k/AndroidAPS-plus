# YpsoPump protocol

How the YpsoPump behaves over BLE, for the AAPS+ YpsoPump driver and its emulator (issue 6 and its stages). What only
a pump can still answer is under [Bench questions](#bench-questions).

## Evidence

Everything observed comes from one pump on firmware V05.00.52 (master and supervisor), with one Samsung phone for
legacy and one Android 15 phone for this repository's bench session of 2026-12-14 (issue 11; no delivery command,
each result seen once).

Each statement opens with its mark; a table gives the mark in its own column.

| Mark | Basis |
|---|---|
| `daily use` | Legacy's final code depends on it on a path its months of daily therapy exercised. The strongest evidence here. |
| `seen` | Seen on that pump: on legacy's bench, in legacy's use or on this repository's bench. It may rest on a single bench run. |
| `once` | Seen a single time. |
| `firmware not stated` | Its source does not give the firmware. |
| `maintainer` | The maintainer's statement, from using this pump daily. Authoritative, though not observed over BLE. |
| `legacy code` | In legacy's code or notes, never seen on the pump. |
| `reported` | Only the research repositories (static analysis of the vendor apps, never run against a pump) or the SDK (verified on V05.02.03) say it. |
| `unknown` | No source answers it. |

Reported claims lose wherever legacy disagrees; a disagreement is mentioned where a reader who met the claim elsewhere
might act on it. A legacy workaround is evidence of what the pump did, not a recommendation. Legacy issues and pull
requests are those of `Baz00k/AndroidAPS`. The sources, dates and observations behind each statement are in this
file's git history, in the last version that still has the fact tables (`git log -- docs/ypsopump-protocol.md`).

IDs in brackets, such as [E2], are cited from code comments and stay until issue 33 removes those citations.

This document names formats, never a pump: no serial number, Bluetooth address, key, access password, salt or therapy
value of the maintainer appears here.

## GATT

Every pump characteristic except the standard ones and the system history ones is `669a0c20-0008-969e-e211-` followed
by the suffix below. Version strings are unencrypted ASCII ending in one NUL; every other read and write is encrypted
unless marked.

| Characteristic | Use | Note | Mark | IDs |
|---|---|---|---|---|
| `fcbeb2147bc5` | access password | write, unencrypted | `seen` | [G1] |
| `fcbeb0147bc5`, `fcbeb1147bc5` | master, supervisor firmware | 10 bytes `Vxx.yy.zz` + NUL; both `V05.00.52` | `seen` | [G2] |
| `fcbee08b7bc5` | control service version | `1.3` | `seen` | [G3] |
| `fcbee43b7bc5` | history service version | `1.4` | `seen` | [G4] |
| `fcbee23b7bc5`, `fcbee33b7bc5` | base, settings service version | `1.1`, `1.7`; legacy read both on every connection | values `once`; reading `daily use` | [G5] |
| `fcbee48b7bc5` | system status | read | `seen` | [G6] |
| `fcbee28b7bc5` | bolus status | read | `seen` | [G7] |
| `fcbee18b7bc5` | bolus start and stop | write | `seen` | [G8] |
| `fcbee38b7bc5` | temporary basal start and stop | write | `seen` | [G9] |
| `fcbee58b7bc5` | bolus notification | notify, unencrypted; enable with `01 00` to descriptor `00002902-0000-1000-8000-00805f9b34fb` | `seen` | [G10] |
| `fcbeb3147bc5`, `fcbeb4147bc5` | setting selector, setting value | | `seen` | [G11] |
| `fcbedc3b7bc5`, `fcbedd3b7bc5` | date, time | read | `seen` | [G12] |
| `fcbecb3b7bc5`, `fcbecc3b7bc5`, `fcbecd3b7bc5` | event history count, index, value | | `seen` | [G13] |
| `fcbec83b7bc5`, `fcbec93b7bc5` | alarm history count, index | | `seen` | [G14] |
| `fcbeca3b7bc5` | alarm history value | legacy read alarm rows | `reported` | [G15] |
| `fcff000000ff` | extended read: frames 2..n of every multi-frame read | | `seen` | [G18] |
| `86a5a431-d442-2c8d-304b-19ee355571fc` | system history count | | `seen` | [G16] |
| `381ddce9-e934-b4ae-e345-eb87283db426` | system history index | | `seen` | [G16] |
| `ae3022af-2ec8-bf88-e64c-da68c9a3891a` | system history value | | `reported` | [G17] |

- `seen` System status, bolus status and control version sit in service `fb349b5f-8000-0080-0010-0000feda0000`, the
  extended read in `fb349b5f-8000-0080-0010-0000feda0002` [G19].
- `unknown` Which service holds each other characteristic.
- `firmware not stated` The pump advertises `YpsoPump_` and its 8-digit serial, as Android's Bluetooth settings show it
  [G25]. The research notes' `mylife YpsoPump XXXXXX` is wrong for this pump.
- `reported` The research notes give a scan-filter service `669a0c20-0008-969e-e211-ffffffffffff`.
- `seen` A serial is 8 decimal digits starting with `10`. The Bluetooth address is `EC:2A:F0`, then
  (serial − 10,000,000) as three octets, most significant first; the pump's own serial and address follow this rule.
- `seen` Legacy recorded the serial in Device Information (`0000180a-…`, serial `00002a25-…`) as unavailable.
- `unknown` Whether the Device Information serial is usable.
- `reported` System status and bolus status also notify. `fcff0000000a` (the pump's public key and challenge) and
  `fcff0000000b` serve the key exchange, which the driver does not do.

## Connecting: bond, password and key

Three separate checks: the Android Bluetooth bond, the access password written after connecting, and the 32-byte
session key that authenticates every encrypted message.

- `seen` The password is MD5 over the six address octets in display order followed by a fixed 10-byte protocol salt
  (in legacy's code and the SDK document); its 16 bytes are written unencrypted to the password characteristic [A1].
- `reported` The password needs no PIN.
- `daily use` With the phone bonded, connection, password and encrypted traffic work.
- `unknown` Whether the pump accepts an unbonded phone: legacy never connected unbonded. The research notes say pairing
  gives no protection, and the SDK bonds when not bonded.
- `firmware not stated` Pairing raises Android's confirmation and passkey prompt; Samsung's settings list hid the
  unpaired pump until the developer option to show unsupported LE devices was on.
- `firmware not stated` Android once dropped the bond after `HCI_ERR_KEY_MISSING`; pairing again restored everything.
- `reported` The key is 32 bytes, from an X25519 exchange with the pump's factory public key passed through
  HChaCha20, performed by the vendor app and its backend. The driver imports it.
- `once` A key exchange by another app invalidates the previous key: the pump went on sending complete responses that
  no longer authenticated under the old key.
- `legacy code` Only one device should use a key at a time, legacy's notes say; so does the research.
- `reported` The SDK waits 300 ms after the password before encrypted reads and 500 ms before writes.

Key lifetime is `unknown`, and the sources disagree:

| Source | Says | Mark |
|---|---|---|
| maintainer | Keys last at most 28 days, from a source that does not say how the figure was found. | `maintainer` |
| legacy | A key stopped working once, age not recorded. | `firmware not stated` |
| legacy | Code 140 appeared after prolonged use of one key. | `seen` |
| research | The 28-day limit is the vendor app's alone; the pump does not check a key's age. | `reported` |
| SDK | About an hour (one failed after 82 minutes), ended by time, not by another app pairing. | `reported` |
| research | The vendor app records the key's creation time (`sharedKeyDate`), which the key extractor gives as `created_at`. | `reported` |

## Framing

- `daily use` A frame is at most 20 bytes: a header byte, then up to 19 payload bytes. The header's high nibble is the
  1-based frame number, the low nibble the total. Every frame but the last is exactly 20 bytes; a 6-frame read has
  headers `0x16` to `0x66` [F1, F2].
- `unknown` A frame total of 0 has never been seen.
- `reported` The SDK reads a total of 0 as 1.
- `daily use` Reads are plain GATT reads: frame 1 from the named characteristic, frames 2..n from the extended-read
  characteristic [F3]. There is no request write and no notification; the research notes' request-and-notify flow is
  wrong for this pump.
- `once` Only one multi-frame read may run at a time: all characteristics share the extended read, so overlapping
  reads take each other's frames [F5]. Frame 1 of a status read, frame 1 of a selector read, then three extended
  reads: the selector read decrypted, the status read failed authentication, and the next uninterrupted status read
  was fine. Legacy serialises its reads for the same reason.
- `seen` Writes are framed the same way and written frame by frame, each after the previous frame's write callback
  [F6].
- `seen` An encrypted message is plaintext + 12-byte counter tail + 16-byte tag + 24-byte nonce. An 8-byte GLB
  (selector write; history count, index and setting selector reads) is 4 frames, the last of 4 bytes; system status
  4 frames; bolus status 6.
- `reported` Status 141 means a reassembly error, from the vendor app's error names.

## Checksum and GLB

- `seen` The checksum [C1]: zero-pad the input to a multiple of 4 and reverse each 4-byte block; run CRC-32 over it
  with polynomial `0x04C11DB7`, initial value `0xFFFFFFFF`, MSB first, no final XOR; append the low 16 bits
  little-endian. Captured pump bodies validate.
- `seen` It sits inside the plaintext, before the counter tail, on system status, bolus status and history values, and
  on the bolus command. It is absent from the temporary basal command, selector writes, setting values, history counts
  and date and time reads. The SDK puts one on date and time; for reads that is wrong, writes were never tried.
- `seen` In the bolus notification the last 2 bytes are the checksum of the first 11 [C5]. No source states the range:
  all four captured notifications satisfy it. Legacy treats bytes 10 to 12 as unused; the SDK names a checksum in the
  last 2 bytes.
- `seen` A GLB (safe variable) [C6] is the value as u32 little-endian, then its bitwise complement as u32
  little-endian; 8 bytes.

## Encryption and counters

- `daily use` Cipher [E1]: XChaCha20-Poly1305 (IETF), no associated data; the message is ciphertext, 16-byte tag, then
  a random 24-byte nonce. The research text agrees; its example code puts the nonce first.
- `daily use` Counter tail [E2]: the last 12 plaintext bytes are the reboot counter (u32) and a counter (u64), both
  little-endian; the research notes' big-endian is wrong. In a response the u64 is the pump's read counter, in a write
  the app's write counter. Every encrypted response carries the tail.
- `seen` Encrypted [E13]: system status, bolus status, bolus and temporary basal commands, setting selector and value,
  date, time, history count, index and value. Unencrypted: access password, version strings, bolus notification.
- `seen` The read counter rises with each encrypted response within a reboot generation, across connections and idle
  links; in one 22-minute session each printed value was one above the last.
- `unknown` Whether a new key restarts the read counter: the first response after a new key read 173 in a generation
  that had started at 1 that morning.

### Write counter

`seen` The pump accepts a write whose counter is above the last one it accepted, and returns 139 on the final frame
otherwise [X10]:

| Write counter | Result | Mark |
|---|---|---|
| below the last accepted | 139; legacy recovers by raising its counter | `daily use` |
| equal to the last accepted | 139; the event selector write read back unmoved | `once` |
| +1, +2 from a known last counter | accepted, on selector writes | `seen` |
| +1000 from a known last counter | accepted, on a selector write | `once` |
| jump to 4096, and to 16385, from an unknown floor | accepted, on selector writes | `once` each |

- `once` A write at counter 1 in reboot generation 21 returned 139.
- `unknown` Whether there is a limit on a jump: no source records one, and no larger jump from a known counter was
  tried.
- `legacy code` Legacy's final code relies on there being no limit: with no known floor, as after every new key, it
  starts at 0 and doubles its step after each 139, up to a step of 2^19.
- `seen` The floor moved past 36 between two of legacy's bench days, by a cause legacy recorded as unknown. A driver
  cannot assume it knows the floor.
- `unknown` Whether a reboot resets the floor. In reboot generation 21 the pump accepted counters 3 to 6.
- `reported` Apps reset to 0 when the reboot counter changes and must decrypt one response before the first write
  (research notes and SDK).

## Status codes

A command's result is the GATT status of the write callback for its final frame; earlier frames return 0. In every
observed rejection the pump state and event history were unchanged. Names are the vendor app's.

| Code | Meaning on this pump | Mark | IDs |
|---|---|---|---|
| 0 | Accepted at the transport. Not proof that the command took effect. | `seen` | [X1] |
| 130 `0x82` | Value invalid: a temporary basal out of range (510 %, 1–14 or 1455 minutes), with no effect; a standard bolus with its total also in the combination field. | `seen` | [X2, X3] |
| 131 `0x83` | Invalid ID: returned as an ATT error on a setting value read. | `seen` | [X4] |
| 133 `0x85` | Android's generic GATT error; connection attempts failed with it before authentication. | `seen` | |
| 134 `0x86` | Temporary basal start while one runs; not started. Research's "invalid shared key" is wrong here. | `seen` | [X6] |
| 135 `0x87` | Temporary basal start while the pump is in Stop; not started. | `seen` | [X7] |
| 136 | Key exchange blocked or busy. | `reported` | |
| 138 `0x8A` | Decryption failed: a write with one tag byte flipped. Selector and status were unchanged. | `once` | |
| 139 `0x8B` | Counter error: write counter at or below the pump's floor (see [Write counter](#write-counter)). The SDK's "busy or timeout" is wrong here. | `daily use`; at the floor `once` | [X10, X11, X12] |
| 140 `0x8C` | The key is no longer accepted; the status of a read callback. | `seen` | [X14] |
| 141 | Reassembly error. | `reported` | |
| 176 | Temporary basal command temporarily unavailable. | `reported` | |

- `unknown` A code on an earlier frame, a missing callback or an unlisted code has no measured meaning: treat it as an
  unknown outcome [X19].
- `unknown` Whether a 138 used up the write counter. Research says 138 means counter mismatch, the SDK wrong length;
  neither was tried.
- `unknown` Whether 140 also comes on the password write; legacy handles it there.
- `unknown` Whether 139 always means the write had no effect [X13]. It was seen only on selector writes; each time the
  selector did not reach the requested index, except one legacy read-back that legacy later judged confounded by the
  auto-advance and never re-tested.

## System status

`daily use` The decrypted body is 20 bytes: these 18, then the checksum. Fields are unsigned little-endian [S1].

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | mode |
| 1 | 4 | reservoir, centi-units |
| 5 | 1 | battery, bars |
| 6 | 4 | current basal rate after any temporary basal, centi-units per hour |
| 10 | 4 | temporary basal percent |
| 14 | 4 | temporary basal minutes remaining |

- `seen` Mode [S2]: 3 is Stop, 10 is running; no other value has been seen. The pump has Stop, no Pause. The SDK and
  research describe a 6-byte status with modes 0–7 and battery percent; that is wrong for V05.00.52.
- `seen` Battery [S4]: bars 0–5; 2 and 3 seen.
- `seen` Basal [S7, S9]: the scheduled rate scaled by the temporary percent, rounded to 0.01 U/h (130 % read 1.3 times
  the rate, 0 % read 0.00); 0 in Stop. With no temporary basal, percent reads 100 and remaining 0 [S8].
- `maintainer` Unknown level [S5]: the reservoir reads `0xFFFFFFFF` when the pump does not know its insulin level,
  because it has not run its detection procedure since a rewind or a hard reboot. After a reboot the reading rests on
  the maintainer and a legacy code comment.
- `once` [S5] After a rewind it read `03 ffffffff 03 00000000 64000000 00000000 76be`, which is mode Stop with basal 0.
- `maintainer` While the level is unknown the pump delivers nothing: no basal, and boluses are disabled.
- `legacy code` [S5] A legacy code comment says an empty cartridge reads the same; nothing else records that.
- `maintainer` Cartridge [S6]: the pump cannot detect whether a cartridge is in it and keeps reporting a level when one
  is taken out.
- `once` On 2026-12-14, with the cartridge out by the operator's word, the pump reported a level.
- `maintainer` [S6] A full cartridge holds about 175 U.
- `seen` [S6] A new cartridge read above 160 U, depending on the fill and the calibration after the rewind.

## Bolus status

`seen` The decrypted body is 44 bytes: these 42, then the checksum [S11].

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

- `seen` Block status [S12]: 0 idle, 1 delivering; 3 was seen in the slow block while a combination bolus delivered.
- `seen` Blocks [S14]: a standard bolus uses the fast block. Square and combination boluses use the slow block, whose
  total is the whole amount; for a combination its injected amount includes the immediate part, which offsets 26 and
  30 report alone. The fast block stays idle for both.
- `seen` The bolus sequence is that of the bolus's history row.
- `daily use` A finished block reads idle whether it completed or was cancelled, and its sequence and amounts are
  cleared, so a later read cannot name the bolus. Legacy takes the end from the notification.
- `seen` A captured 0.50 U square bolus over 15 minutes read 0.17 U injected at minute 5 [S16].

## Bolus and cancel commands

`seen` Bolus start goes to `fcbee18b7bc5`: 13 bytes, the checksum appended, then encrypted.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | total, centi-units (u32 LE) |
| 4 | 4 | duration, minutes (u32 LE); 0 for a standard bolus |
| 8 | 4 | combination immediate part, centi-units (u32 LE); 0 otherwise |
| 12 | 1 | type: 1 standard, 2 extended or combination |

What the pump delivered; the `seen` rows were on legacy's bench with no cartridge in the pump:

| Bolus | Mark | IDs |
|---|---|---|
| 3.0 U and 6.0 U standard | `seen` | [B1] |
| 0.5 U over 15 minutes, square | `seen` | [B1] |
| 1.0 U combination: 0.4 U now, 0.6 U over 15 minutes | `seen` | [B1] |
| 0.1 U and any 0.1 U step | `daily use` | [B5] |
| extended durations of 15 minutes to 12 hours in 15-minute steps | `daily use` | [B7] |

- `maintainer` Largest bolus [B9]: the vendor app lets a user enter up to 30.0 U and legacy took its limit from
  there.
- `unknown` [B9] Whether the pump enforces a maximum, and what it returns beyond it: no bolus above 10 U was ever
  sent, and 6.0 U is the largest on record as delivered. The SDK clamps the total to 0.01–25.00 U.
- `unknown` Which other amounts and durations the pump rejects, and with which code.
- `seen` Cancel [B2]: 13 zero bytes except byte 12, 1 for the fast block and 2 for the slow; checksum appended. A
  10.0 U standard bolus cancelled on the same link stopped after 0.91 U; square and combination boluses were cancelled
  after a reconnection [B3].
- `seen` A standard bolus delivers about 1 U per second.
- `seen` The acknowledgement does not report the delivered amount; the history row does.

## Temporary basal command

`daily use` `fcbee38b7bc5`: 16 bytes, no checksum, then encrypted: percent (u32 LE), its complement, minutes (u32 LE),
its complement [T1].

- `daily use` Range [T2]: 0–500 % in 1 % steps, 15–1440 minutes in 1-minute steps. Out of range returns 130. The
  pump's menu offers 0–200 % in 10 % steps and 15-minute steps, and the SDK states the narrower 0–200 % in 15-minute
  multiples.
- `reported` The SDK says a centi-percent value is rejected with 130 and a payload of another length with 138.

What a command does depends on the pump's state [T5]:

| Command | None running | One running | Pump in Stop | Mark |
|---|---|---|---|---|
| X % (X ≠ 100), N ≥ 15 minutes | starts | 134, not started | 135, not started | `seen`, legacy's bench |
| any %, 0 minutes | accepted, no effect | ends it at once | accepted, no effect | `daily use` |
| 100 %, N ≥ 15 minutes | accepted, no effect | ends it | not measured | `daily use` |

- `daily use` There is no replace: a change is a stop, then a start.
- `daily use` A started temporary basal shows in system status within one second; remaining minutes may already read
  one below the request.
- `daily use` A pump Stop ends a running temporary basal, and Run does not restore it.
- `daily use` A temporary basal and a bolus, immediate or extended, run together; stopping the temporary basal leaves
  an extended bolus running.

## Bolus notification

`seen` `fcbee58b7bc5`, notify, unencrypted, 13 bytes [N1]:

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | fast block status |
| 1 | 4 | fast block bolus sequence (u32 LE) |
| 5 | 1 | slow block status |
| 6 | 4 | slow block bolus sequence (u32 LE) |
| 10 | 1 | unknown: rose by one per notification across four captures |
| 11 | 2 | checksum of bytes 0–10 ([C5]) |

- `seen` Status 1 when a block starts delivering, for example `01edbb000000000000005f4fb3` [N2].
- `seen` Status 4 when a block stops, for completion and cancellation alike; a cancelled extended bolus gave
  `000000000004ecbb00005e543c` [N3]. That BLE cancel gave 4, not the 3 that the SDK and research give for a cancel.
- `unknown` Whether any notification carries 3, for example after a cancel on the pump's menu.
- `seen` In one capture the end notification came about one second after delivery stopped [N5].
- `seen` The sequence it names is that of the bolus's history row, so a bolus that ends before any status read can
  still be matched.
- `unknown` Whether a bolus given on the pump's menu also notifies.

## Settings and basal programs

`seen` To read a setting [P1], write an encrypted GLB of the setting ID to the setting selector (a write that uses a
counter), read the selector back for the selected ID, then read the value as an encrypted 8-byte GLB.

| Setting | Meaning | Mark | IDs |
|---|---|---|---|
| 1 | active program: 3 for A, 10 for B | `seen` | [P2] |
| 14–37 | program A's hourly rates for 00:00 to 23:00, centi-units per hour | `seen` | [P3] |
| 38–61 | program B's hourly rates, the same way | `seen` | [P3] |

- `seen` All 48 hourly rates matched the pump's screen.
- `once` Reading a value did not move the setting selector, for one setting. The event selector does move.
- `seen` Switching program on the pump's menu adds one history row per switch.
- `unknown` Writes: legacy never wrote a rate or setting 1 (Q1 to Q3).
- `reported` The SDK writes a rate as GLB(ID) to the selector, then GLB(rate in centi-units per hour) to the value, and
  switches program by writing 3 or 10 to setting 1.

A status 8 on a configuration write, mentioned once in legacy issue 14 with no setting, value, date or counter, is
not counted: the maintainer does not recall such a write.

## History

`seen` A history value decrypts to 19 bytes: this 17-byte payload, then the checksum [H2]. Fields are unsigned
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

- `seen` Counts and indexes, of event, alarm and system history alike, are encrypted 8-byte GLBs [H1].
- `seen` Select a row by writing an encrypted GLB index to the index characteristic; reading it returns the current
  index [H3].
- `seen` Index 0 is the newest row, and indexes shift as rows are appended: identify a row by its sequence, never its
  index.
- `seen` The selector is pump state. It keeps its position between reads and across reconnects (three times on
  2026-12-14), including a position left by an earlier write whose result was unknown.
- `seen` Reading a value advances the event selector by one, toward older rows [H6].
- `seen` Ring size [H7]: the event ring holds 3000 rows; the count stayed 3000 when a row was added. Alarm and system
  counts read 200 and 600.
- `unknown` The alarm and system ring sizes: no source records either count read after an alarm or a system event.
- `seen` The sequence is one counter shared by all event families, so consecutive boluses have gaps. It continued
  across reboots, and history was kept.
- `daily use` Timestamp [H11]: the pump's wall clock, not UTC: 842796136 is 2026-09-15 14:02:16, the time the pump
  showed. Research reads it as UTC since 2000, the SDK as Unix time; both are wrong here.

### Event types

`daily use` Running rows become finished rows in place, keeping sequence and timestamp: 1 → 3, 19 → 2, 17 → 18; a
finished row's delivered total can still change.

| Type | Event | Values | Mark | IDs |
|---|---|---|---|---|
| 2 | standard bolus done | v1 delivered centi-units, partial after a cancel (10.0 U cancelled read 91); no field says menu or BLE | `seen` | |
| 3 | extended bolus done | v1 delivered centi-units; v2 elapsed whole minutes, the programmed duration on completion, less when cancelled | `daily use` | |
| 18 | combination done | v1 delivered total, v2 immediate part, v3 minutes; a cancelled one read v1 = 40 | `seen` | |
| 9 | temporary basal started | v1 percent, v2 requested minutes | `seen` | |
| 10 | temporary basal ended | v1 percent kept; v2 elapsed whole minutes | `seen` | |
| 14 | Stop or Run | v1 3 on Stop, 10 on Run | `daily use` | |
| 12 | date set | v1 day, v2 month, v3 year − 2000; keeps the time of day | `firmware not stated` | [H24] |
| 13 | time set | hour, minute, second; keeps the date | `firmware not stated` | [H24] |
| 4 | priming finished | v1 primed amount, centi-units | `seen`; v1 `legacy code` | |
| 16 | rewind finished | | `seen` | |
| 101 | alarm: battery empty | v1 read 65535 or small numbers of unknown meaning | `seen` | [H27] |
| 103 | alarm: no cartridge | | `seen` | [H27] |
| 104 | alarm: cartridge empty | | `seen` | [H27] |
| 6 | basal program changed | values unknown; never read off the pump (Q15) | `unknown` | |
| 23 | daily total | values unknown (Q16) | `unknown` | |
| 29–31 | bolus aborted | values unknown | `unknown` | |
| 32 | temporary basal aborted | values unknown; never observed | `unknown` | |

- `seen` Type 3 keeps the start timestamp. An earlier legacy comment called value 2 the programmed duration, and the
  SDK a second amount; both are wrong here.
- `seen` Type 9 is written at the start, before status shows it running. When the temporary basal ends the same row
  (same sequence, start timestamp) becomes type 10, whose value 2 is the requested minutes on expiry, fewer after a
  BLE stop, a menu cancel or a pump Stop, 0 within the first minute.
- `daily use` No type 32 row was written for any temporary basal end, a menu cancel included, and a rejected command
  (130, 134, 135) adds no row.
- `daily use` A Stop during a temporary basal first rewrites its row, then appends 14.
- `firmware not stated` Types 12 and 13 are stamped with the clock they replaced.
- `seen` Types 4 and 16 appear on priming and rewind; 101, 103 and 104 matched the pump's alarm screen.
- `unknown` The layout of system history rows.
- `reported` The other numbers (5, 7, 8, 20–34; alarms 100, 102, 105–108; 150) come from the SDK's and research's
  code, which agree and may share one ancestor. The SDK's document differs again (8 temporary basal started, 14 date
  or time set, 102 occlusion), and is wrong for 8 and 14 here. Legacy acts only on 32, which ends its tracking of a
  running temporary basal.

## Pump clock

- `seen` Read [K1]: date decrypts to 4 bytes (year u16 LE, month, day) and time to 3 (hour, minute, second), with no
  checksum. Bytes `ea 07 09 10` and `17 35 1c` read 2026-09-16 23:53:28, matching the phone.
- `legacy code` Date and time are two reads, so a pair taken around midnight can straddle two days.
- `firmware not stated` The clock is local time, set by hand: no DST change and no time zone; the user sets it to the
  minute. It drifts: about 40 s off the phone in daily use, and bolus end times about 15 s behind the phone on the
  bench.
- `seen` Every set writes a change row (types 12 and 13); one time save added exactly one.
- `once` After a forward time save on the pump, BLE was unavailable for a while.
- `reported` The vendor app refuses to connect when the two clocks differ too much, as legacy issue 307 reports.
- `unknown` Writes: legacy never sent one (Q4, Q5).
- `reported` The SDK writes the same layouts with a checksum, encrypted.
- `reported` After a sequence reset the clock restarts and no change row is written; none happened in legacy's use.

## Reboot

- `once` Storage mode (Stop, battery out for five minutes, restart; user manual §7.7) reboots the pump [R1]: the
  reboot counter rose by one, the read counter restarted at 1, the same key kept working, and the pump ran its
  self-test and asked for date and time.
- `seen` Generations up to 21 followed, each keeping history and sequence; the reboot counter still read 21 on
  2026-12-14.
- `maintainer` After a reboot the reservoir reads `0xFFFFFFFF` until detection runs; a legacy code comment says the
  same (see [System status](#system-status)).
- `unknown` The write counter after a reboot (see [Write counter](#write-counter)).
- `seen` A rewind shows the boot screen and self-test but does not change the reboot counter; the read counter
  continues.
- `reported` Removing the battery for a moment does not reboot the pump: an internal rechargeable supply keeps it
  running, and restarts are near impossible in daily use, as legacy issues report.

## Timings

Bolus speed, notification delay and temporary basal appearance are in their sections.

| What | Took | Mark |
|---|---|---|
| GATT traffic | about 60 ms per frame | `firmware not stated` |
| full read of both programs: 50 selector writes, 48 hourly values, active program twice, clock | 60–85 s | `seen` |
| active-program check | 3.8 s | `seen` |
| temporary basal from idle | 5–6 s | `seen` |
| temporary basal replacement | about 9 s, with a 1–2 s gap between stop and start | `seen` |
| commands in the same runs | 22 of 24 completed in 1–8 s, mostly phone-side commits | `seen` |
| connection attempts, one day of daily use | 70 of 184 failed, each within 1–4 s, most between 00:00 and 03:00 | `firmware not stated` |

- `seen` In the full read of both programs the per-write time is dominated by phone-side keystore work. With the loop
  running it almost never completed, because legacy abandons it whenever another command is queued.
- `once` On 2026-12-14 the pump did not end an idle link within 900 s.
- `unknown` How long the pump keeps an idle link, and how it advertises after ending one: nothing longer than 900 s was
  tried.
- `once` On 2026-12-14, after the phone closed its GATT client without a disconnect call, the pump was advertising
  9075 ms later.
- `once` On 2026-12-14, with Bluetooth switched off on the phone, no disconnect reached the transport within 10 s, the
  link still read ready, and the phone reported the pump as bonded. Carrying the phone out of range was not tried.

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
