# YpsoPump protocol

How the YpsoPump behaves over BLE, for the AAPS+ YpsoPump driver and its emulator (issue 6 and its stages). What only
a pump can still answer is under [Bench questions](#bench-questions).

## Evidence

Everything observed comes from one pump on firmware V05.00.52 (master and supervisor), with one Samsung phone for
legacy and one Android 15 phone for this repository's bench session of 2026-12-14 (issue 11; no delivery command,
each result seen once).

In every table the mark is the first column and the IDs the last, and each row carries its own mark. A byte-layout
table has no Mark column: the marked sentence that introduces it gives its mark.

| Mark | Basis |
|---|---|
| `daily use` | Legacy's final code depends on it on a path its months of daily therapy exercised. The strongest evidence here. |
| `seen` | Seen on that pump: on legacy's bench, in legacy's use or on this repository's bench. It may rest on a single bench run. |
| `once` | Seen a single time. |
| `firmware not stated` | Its source does not give the firmware. |
| `maintainer` | The maintainer's statement, from using this pump daily. Authoritative, though not observed over BLE. |
| `legacy code` | In legacy's code, never seen on the pump. |
| `reported` | Stated by a source, never seen on this pump: the research repositories (static analysis of the vendor apps, never run against a pump), the SDK (verified on V05.02.03), or a legacy issue or note. |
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

| Mark | Characteristic | Use | Note | IDs |
|---|---|---|---|---|
| `seen` | `fcbeb2147bc5` | access password | write, unencrypted | [G1] |
| `seen` | `fcbeb0147bc5`, `fcbeb1147bc5` | master, supervisor firmware | 10 bytes `Vxx.yy.zz` + NUL; both `V05.00.52` | [G2] |
| `seen` | `fcbee08b7bc5` | control service version | `1.3` | [G3] |
| `seen` | `fcbee43b7bc5` | history service version | `1.4` | [G4] |
| `daily use` | `fcbee23b7bc5`, `fcbee33b7bc5` | base, settings service version | legacy read both on every connection | [G5] |
| `once` | `fcbee23b7bc5`, `fcbee33b7bc5` | their values | `1.1`, `1.7` | [G5] |
| `seen` | `fcbee48b7bc5` | system status | read | [G6] |
| `seen` | `fcbee28b7bc5` | bolus status | read | [G7] |
| `seen` | `fcbee18b7bc5` | bolus start and stop | write | [G8] |
| `seen` | `fcbee38b7bc5` | temporary basal start and stop | write | [G9] |
| `seen` | `fcbee58b7bc5` | bolus notification | notify, unencrypted; enable with `01 00` to descriptor `00002902-0000-1000-8000-00805f9b34fb` | [G10] |
| `seen` | `fcbeb3147bc5`, `fcbeb4147bc5` | setting selector, setting value | | [G11] |
| `seen` | `fcbedc3b7bc5`, `fcbedd3b7bc5` | date, time | read | [G12] |
| `seen` | `fcbecb3b7bc5`, `fcbecc3b7bc5`, `fcbecd3b7bc5` | event history count, index, value | | [G13] |
| `seen` | `fcbec83b7bc5`, `fcbec93b7bc5` | alarm history count, index | legacy read alarm rows | [G14] |
| `reported` | `fcbeca3b7bc5` | alarm history value | | [G15] |
| `seen` | `fcff000000ff` | extended read: frames 2..n of every multi-frame read | | [G18] |
| `seen` | `86a5a431-d442-2c8d-304b-19ee355571fc` | system history count | | [G16] |
| `seen` | `381ddce9-e934-b4ae-e345-eb87283db426` | system history index | | [G16] |
| `reported` | `ae3022af-2ec8-bf88-e64c-da68c9a3891a` | system history value | | [G17] |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Status service | System status, bolus status and control version sit in service `fb349b5f-8000-0080-0010-0000feda0000`. | [G19] |
| `seen` | Extended-read service | The extended read sits in service `fb349b5f-8000-0080-0010-0000feda0002`. | [G19] |
| `unknown` | Other services | Which service holds each other characteristic. | |
| `firmware not stated` | Advertised name | `YpsoPump_` and its 8-digit serial, as Android's Bluetooth settings show it. The research notes' `mylife YpsoPump XXXXXX` is wrong for this pump. | [G25] |
| `reported` | Scan filter | The research notes give a scan-filter service `669a0c20-0008-969e-e211-ffffffffffff`. | |
| `seen` | Serial | 8 decimal digits starting with `10`. | |
| `seen` | Bluetooth address | `EC:2A:F0`, then (serial − 10,000,000) as three octets, most significant first; the pump's own serial and address follow this rule. | |
| `legacy code` | Device Information serial | Legacy recorded it (`0000180a-…`, serial `00002a25-…`) as unavailable. | |
| `unknown` | Device Information serial | Whether it is usable. | |
| `reported` | Status notifications | System status and bolus status also notify. | |
| `reported` | Key exchange | `fcff0000000a` (the pump's public key and challenge, 64 bytes) and `fcff0000000b` (key exchange write) serve it; the driver does not do it. | |

## Connecting: bond, password and key

Three separate checks: the Android Bluetooth bond, the access password written after connecting, and the 32-byte
session key that authenticates every encrypted message, which the driver imports.

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Password | MD5 over the six address octets in display order, then a fixed 10-byte protocol salt (in legacy's code and the SDK document). | [A1] |
| `seen` | Password write | Its 16 bytes go unencrypted to the password characteristic. | [A1] |
| `reported` | PIN | The password needs no PIN or passkey. | |
| `daily use` | Bonded phone | Connection, password and encrypted traffic work. | |
| `unknown` | Unbonded phone | Whether the pump accepts one: legacy never connected unbonded. The research notes say pairing gives no protection; the SDK bonds when not bonded. | |
| `firmware not stated` | Pairing prompt | Pairing raises Android's confirmation and passkey prompt. | |
| `firmware not stated` | Pairing on Samsung | The settings list hid the unpaired pump until the developer option to show unsupported LE devices was on. | |
| `firmware not stated` | Lost bond | Android once dropped the bond after `HCI_ERR_KEY_MISSING`; pairing again restored everything. | |
| `reported` | Key | 32 bytes, from an X25519 exchange with the pump's factory public key passed through HChaCha20. | |
| `reported` | Key source | The vendor app and its backend perform the exchange. | |
| `once` | New key | A key exchange by another app invalidates the previous key: the pump went on sending complete responses that no longer authenticated under the old key. | |
| `legacy code` | One device per key | Only one device should use a key at a time, legacy's notes say; so does the research. | |
| `reported` | Delay after password | The SDK waits 300 ms before encrypted reads and 500 ms before writes. | |

Key lifetime is `unknown`, and the sources disagree:

| Mark | Source | Says | IDs |
|---|---|---|---|
| `reported` | legacy issue 211; the maintainer confirms it | Keys last at most 28 days. The source does not say how the figure was found. | |
| `firmware not stated` | legacy | A key stopped working once, age not recorded. | |
| `seen` | legacy | Code 140 appeared after prolonged use of one key. | |
| `reported` | research | The 28-day limit is the vendor app's alone; the pump does not check a key's age. | |
| `reported` | SDK | About an hour (one failed after 82 minutes), ended by time, not by another app pairing. | |
| `reported` | research | The vendor app records the key's creation time (`sharedKeyDate`), which the key extractor gives as `created_at`. | |

## Framing

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `daily use` | Frame | At most 20 bytes: a header byte, then up to 19 payload bytes. Every frame but the last is exactly 20 bytes. | [F1, F2] |
| `daily use` | Header | High nibble the 1-based frame number, low nibble the total; a 6-frame read has headers `0x16` to `0x66`. | [F1, F2] |
| `unknown` | Frame total 0 | Never seen. | |
| `reported` | Frame total 0 | The SDK reads it as 1. | |
| `daily use` | Reads | Plain GATT reads: frame 1 from the named characteristic, frames 2..n from the extended-read characteristic. | [F3] |
| `daily use` | Reads | No request write and no notification; the research notes' request-and-notify flow is wrong for this pump. | |
| `once` | One read at a time | Only one multi-frame read may run at a time: all characteristics share the extended read, so overlapping reads take each other's frames. | [F5] |
| `legacy code` | Legacy's reads | Legacy serialises its reads for this reason. | |
| `once` | Overlap test | Frame 1 of a status read, frame 1 of a selector read, then three extended reads. | |
| `once` | Overlap result | The selector read decrypted, the status read failed authentication, and the next uninterrupted status read was fine. | |
| `seen` | Writes | Framed the same way and written frame by frame, each after the previous frame's write callback. | [F6] |
| `seen` | Encrypted message | Plaintext + 12-byte counter tail + 16-byte tag + 24-byte nonce. | |
| `seen` | Frame counts | An 8-byte GLB (selector write; history count, index and setting selector reads) is 4 frames, the last of 4 bytes; system status 4 frames; bolus status 6. | |
| `reported` | Status 141 | A reassembly error, from the vendor app's error names. | |

## Checksum and GLB

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Checksum input | Zero-pad the input to a multiple of 4 and reverse each 4-byte block. | [C1] |
| `seen` | Checksum CRC | CRC-32 over it with polynomial `0x04C11DB7`, initial value `0xFFFFFFFF`, MSB first, no final XOR. | [C1] |
| `seen` | Checksum output | Append the low 16 bits little-endian. Captured pump bodies validate. | [C1] |
| `seen` | Checksum present | Inside the plaintext, before the counter tail, on system status, bolus status and history values, and on the bolus command. | |
| `seen` | Checksum absent | Temporary basal command, selector writes, setting values, history counts, and date and time reads. | |
| `reported` | Checksum on date and time | The SDK puts one on date and time. For reads that is wrong (the row above); writes were never tried. | |
| `seen` | Notification checksum | The last 2 bytes are the checksum of the first 11. | [C5] |
| `seen` | Notification checksum range | No source states it: all four captured notifications satisfy it. Legacy treats bytes 10 to 12 as unused; the SDK names a checksum in the last 2 bytes. | |
| `seen` | GLB (safe variable) | The value as u32 little-endian, then its bitwise complement as u32 little-endian; 8 bytes. | [C6] |

## Encryption and counters

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `daily use` | Cipher | XChaCha20-Poly1305 (IETF), no associated data. | [E1] |
| `daily use` | Message order | Ciphertext, 16-byte tag, then a random 24-byte nonce. The research text agrees; its example code puts the nonce first. | [E1] |
| `daily use` | Counter tail | The last 12 plaintext bytes: the reboot counter (u32) and a counter (u64), both little-endian; the research notes' big-endian is wrong. | [E2] |
| `daily use` | Counter tail | In a response the u64 is the pump's read counter, in a write the app's write counter. Every encrypted response carries the tail. | [E2] |
| `seen` | Encrypted | System status, bolus status, bolus and temporary basal commands, setting selector and value, date, time, history count, index and value. | [E13] |
| `seen` | Unencrypted | Access password, version strings, bolus notification. | [E13] |
| `seen` | Read counter | Rises with each encrypted response within a reboot generation, across connections and idle links. | |
| `seen` | Read counter | In one 22-minute session each printed value was one above the last. | |
| `once` | Read counter | The exception: a step of 3 across the two overlapping reads of the overlap test, whose counters were not printed. | |
| `unknown` | Read counter after a new key | Whether a new key restarts it: the first response after a new key read 173 in a generation that had started at 1 that morning. | |

### Write counter

Every write whose counter was above the last one the pump accepted was accepted; otherwise the final frame returned
139 [X10]. Whether a jump can be too large is `unknown`. Each case has its own mark:

| Mark | Write counter | Result | IDs |
|---|---|---|---|
| `daily use` | below the last accepted | 139; legacy recovers by raising its counter | |
| `once` | equal to the last accepted | 139; the event selector read back unmoved (read twice before and once after, no value read in between) | |
| `seen` | +1, +2 from a known last counter | accepted, on selector writes | |
| `once` | +1000 from a known last counter | accepted, on a selector write | |
| `once` | jump to 4096 from an unknown floor | accepted, on a selector write | |
| `once` | jump to 16385 from an unknown floor | accepted, on a selector write | |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `once` | Generation 21 | A write at counter 1 in reboot generation 21 returned 139. | |
| `unknown` | Jump limit | Whether there is one: no source records one, and no larger jump from a known counter was tried. | |
| `legacy code` | Jump limit | Legacy's final code relies on there being none. | |
| `legacy code` | No known floor | As after every new key, legacy starts at 0 and, as 139s repeat, doubles its step up to 2^19. | |
| `seen` | Floor | Moved past 36 between two of legacy's bench days, by a cause legacy recorded as unknown. A driver cannot assume it knows the floor. | |
| `unknown` | Floor after a reboot | Whether a reboot resets it. In reboot generation 21 the pump accepted counters 3 to 6. | |
| `reported` | Reboot counter change | Apps reset to 0 and must decrypt one response before the first write (research notes and SDK). | |

## Status codes

A command's result is the GATT status of the write callback for its final frame; earlier frames return 0. In every
observed rejection the pump state and event history were unchanged. Names are the vendor app's.

| Mark | Code | Meaning on this pump | IDs |
|---|---|---|---|
| `seen` | 0 | Accepted at the transport. Not proof that the command took effect. | [X1] |
| `seen` | 130 `0x82` | Value invalid: a temporary basal out of range (510 %, 1–14 or 1455 minutes), with no effect; a standard bolus with its total also in the combination field. | [X2, X3] |
| `seen` | 131 `0x83` | Invalid ID: returned as an ATT error on a setting value read. | [X4] |
| `seen` | 133 `0x85` | Android's generic GATT error; connection attempts failed with it before authentication. | |
| `seen` | 134 `0x86` | Temporary basal start while one runs; not started. Research's "invalid shared key" is wrong here. | [X6] |
| `seen` | 135 `0x87` | Temporary basal start while the pump is in Stop; not started. | [X7] |
| `reported` | 136 | Key exchange blocked or busy. | |
| `once` | 138 `0x8A` | Decryption failed: a write with one tag byte flipped. Selector and status were unchanged. | |
| `daily use` | 139 `0x8B` | Counter error: write counter below the pump's floor; at the floor it was seen once (see [Write counter](#write-counter)). The SDK's "busy or timeout" is wrong here. | [X10, X11, X12] |
| `seen` | 140 `0x8C` | The key is no longer accepted; the status of a read callback. | [X14] |
| `reported` | 141 | Reassembly error. | |
| `reported` | 176 | Temporary basal command temporarily unavailable. | |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `unknown` | Other results | A code on an earlier frame, a missing callback or an unlisted code has no measured meaning: treat it as an unknown outcome. | [X19] |
| `unknown` | 138 | Whether a 138 used up the write counter. Research says 138 means counter mismatch, the SDK wrong length; neither was tried. | |
| `unknown` | 140 on the password write | Whether 140 also comes there; legacy handles it there. | |
| `unknown` | 139 | Whether 139 always means the write had no effect. Its effect was checked only on selector writes. | [X13] |
| `daily use` | 139 | It comes on any encrypted write, as legacy's notes record. | |
| `seen` | 139 on selector writes | Each time the selector did not reach the requested index, except one legacy read-back that legacy later judged confounded by the auto-advance and never re-tested. | |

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

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Mode | 3 is Stop, 10 is running; no other value has been seen. The pump has Stop, no Pause. | [S2] |
| `seen` | Mode | The SDK and research describe a 6-byte status with modes 0–7 and battery percent; that is wrong for V05.00.52. | [S2] |
| `seen` | Battery | Bars 0–5; 2 and 3 seen. | [S4] |
| `seen` | Basal | The scheduled rate scaled by the temporary percent, rounded to 0.01 U/h (130 % read 1.3 times the rate, 0 % read 0.00); 0 in Stop. | [S7, S9] |
| `seen` | No temporary basal | Percent reads 100 and remaining 0. | [S8] |
| `maintainer` | Unknown level | The reservoir reads `0xFFFFFFFF` when the pump does not know its insulin level, because it has not run its detection procedure since a rewind or a hard reboot. | [S5] |
| `maintainer` | Unknown level after a reboot | The reading rests on the maintainer and a legacy code comment. | [S5] |
| `once` | Unknown level after a rewind | Read `03 ffffffff 03 00000000 64000000 00000000 76be`, which is mode Stop with basal 0. | [S5] |
| `maintainer` | Delivery at unknown level | The pump delivers nothing: no basal, and boluses are disabled. | |
| `legacy code` | Empty cartridge | A legacy code comment says an empty cartridge reads the same; nothing else records that. | [S5] |
| `maintainer` | Cartridge | The pump cannot detect whether a cartridge is in it and keeps reporting a level when one is taken out. | |
| `once` | Cartridge out | On 2026-12-14, with the cartridge out by the operator's word, the pump reported a level. | |
| `maintainer` | Full cartridge | Holds about 175 U. | [S6] |
| `once` | New cartridge | One newly inserted cartridge, which legacy's note calls a 160 U cartridge, read about 171 U. | [S6] |
| `maintainer` | Reading | Depends on how far the user fills the cartridge and on the calibration after the rewind. | [S6] |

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

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Block status | 0 idle, 1 delivering; 3 was seen in the slow block while a combination bolus delivered. | [S12] |
| `seen` | Blocks | A standard bolus uses the fast block. Square and combination boluses use the slow block; the fast block stays idle for both. | [S14] |
| `seen` | Slow block | Its total is the whole amount; for a combination its injected amount includes the immediate part, which offsets 26 and 30 report alone. | [S14] |
| `seen` | Sequence | That of the bolus's history row. | |
| `daily use` | Finished block | Reads idle whether it completed or was cancelled, and its sequence and amounts are cleared, so a later read cannot name the bolus. | |
| `daily use` | Bolus end | Legacy takes it from the notification. | |
| `seen` | Progress | A captured 0.50 U square bolus over 15 minutes read 0.17 U injected at minute 5. | [S16] |

## Bolus and cancel commands

`seen` Bolus start goes to `fcbee18b7bc5`: 13 bytes, the checksum appended, then encrypted.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | total, centi-units (u32 LE) |
| 4 | 4 | duration, minutes (u32 LE); 0 for a standard bolus |
| 8 | 4 | combination immediate part, centi-units (u32 LE); 0 otherwise |
| 12 | 1 | type: 1 standard, 2 extended or combination |

What the pump delivered; the `seen` rows were on legacy's bench with no cartridge in the pump:

| Mark | Bolus | IDs |
|---|---|---|
| `seen` | 3.0 U and 6.0 U standard | [B1] |
| `seen` | 0.5 U over 15 minutes, square | [B1] |
| `seen` | 1.0 U combination: 0.4 U now, 0.6 U over 15 minutes | [B1] |
| `daily use` | 0.1 U and 0.1 U steps (0.1, 0.2 and 0.4 U on the bench); the largest is under Pump maximum | [B5] |
| `daily use` | extended durations of 15 minutes to 12 hours in 15-minute steps | [B7] |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `maintainer` | Largest bolus | The vendor app lets a user enter up to 30.0 U and legacy took its limit from there. | [B9] |
| `unknown` | Pump maximum | Whether the pump enforces one, and what it returns beyond it (Q24). | [B9] |
| `seen` | Largest on record | No source records a bolus above 10 U being sent, or one being rejected; 6.0 U is the largest recorded as delivered. | [B9] |
| `reported` | SDK limit | The SDK clamps the total to 0.01–25.00 U. | [B9] |
| `unknown` | Other rejections | Which other amounts and durations the pump rejects, and with which code. | |
| `seen` | Cancel | 13 zero bytes except byte 12, 1 for the fast block and 2 for the slow; checksum appended. | [B2] |
| `seen` | Cancel | A 10.0 U standard bolus cancelled on the same link stopped after 0.91 U; square and combination boluses were cancelled after a reconnection. | [B3] |
| `seen` | Speed | A standard bolus delivers about 1 U per second. | |
| `seen` | Acknowledgement | It does not report the delivered amount; the history row does. | |

## Temporary basal command

`daily use` `fcbee38b7bc5`: 16 bytes, no checksum, then encrypted: percent (u32 LE), its complement, minutes (u32 LE),
its complement [T1].

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `daily use` | Range | 0–500 % in 1 % steps, 15–1440 minutes in 1-minute steps. The pump's menu offers 0–200 % in 10 % steps and 15-minute steps. | [T2] |
| `seen` | Out of range | 510 %, and durations of 1–14 or 1455 minutes, returned 130 with no effect. Other values were not tried. 0 minutes is a stop (the table below). | |
| `reported` | SDK's range | 0–200 %, in multiples of 15 minutes. | |
| `reported` | Other rejections | The SDK says a centi-percent value is rejected with 130 and a payload of another length with 138. | |

What a command does depends on the pump's state [T5]; the first row was seen on legacy's bench:

| Mark | Command | None running | One running | Pump in Stop | IDs |
|---|---|---|---|---|---|
| `seen` | X % (X ≠ 100), N ≥ 15 minutes | starts | 134, not started | 135, not started | |
| `daily use` | any %, 0 minutes | accepted, no effect | ends it at once | accepted, no effect | |
| `daily use` | 100 %, N ≥ 15 minutes | accepted, no effect | ends it | not measured | |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `daily use` | Change | There is no replace: a change is a stop, then a start. | |
| `daily use` | Status | A started temporary basal shows in system status within one second; remaining minutes may already read one below the request. | |
| `daily use` | Pump Stop | A pump Stop ends a running temporary basal, and Run does not restore it. | |
| `daily use` | With a bolus | A temporary basal and a bolus, immediate or extended, run together; stopping the temporary basal leaves an extended bolus running. | |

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

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Status 1 | When a block starts delivering, for example `01edbb000000000000005f4fb3`. | [N2] |
| `seen` | Status 4 | When a block stops, for completion and cancellation alike; a cancelled extended bolus gave `000000000004ecbb00005e543c`. | [N3] |
| `seen` | Status on a BLE cancel | That BLE cancel gave 4, not the 3 that the SDK and research give for a cancel. | |
| `unknown` | Status 3 | Whether any notification carries 3, for example after a cancel on the pump's menu. | |
| `seen` | Delay | In one capture the end notification came about one second after delivery stopped. | [N5] |
| `seen` | Sequence | That of the bolus's history row, so a bolus that ends before any status read can still be matched. | |
| `unknown` | Menu bolus | Whether a bolus given on the pump's menu also notifies. | |

## Settings and basal programs

`seen` To read a setting [P1], write an encrypted GLB of the setting ID to the setting selector (a write that uses a
counter), read the selector back for the selected ID, then read the value as an encrypted 8-byte GLB.

| Mark | Setting | Meaning | IDs |
|---|---|---|---|
| `seen` | 1 | active program: 3 for A, 10 for B | [P2] |
| `seen` | 14–37 | program A's hourly rates for 00:00 to 23:00, centi-units per hour | [P3] |
| `seen` | 38–61 | program B's hourly rates, the same way | [P3] |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Rates | All 48 hourly rates matched the pump's screen. | |
| `once` | Setting selector | Reading a value did not move it, for one setting. | |
| `seen` | Event selector | Reading a value does move it (see [Reading rows](#reading-rows)). | |
| `seen` | Menu program switch | Adds one history row per switch. | |
| `unknown` | Writes | Legacy never wrote a rate or setting 1 (Q1 to Q3). | |
| `reported` | SDK rate write | GLB(ID) to the selector, then GLB(rate in centi-units per hour) to the value. | |
| `reported` | SDK program switch | Writes 3 or 10 to setting 1. | |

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

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Counts and indexes | Of event, alarm and system history alike, encrypted 8-byte GLBs. | [H1] |
| `seen` | Row selection | Write an encrypted GLB index to the index characteristic; reading it returns the current index. | [H3] |
| `seen` | Index | 0 is the newest row, and indexes shift as rows are appended: identify a row by its sequence, never its index. | |
| `seen` | Selector | Pump state: it keeps its position between reads and across reconnects (three times on 2026-12-14). | |
| `seen` | Selector | It keeps a position left by an earlier write whose result was unknown. | |
| `seen` | Event selector | Reading a value advances it by one, toward older rows. | [H6] |
| `seen` | Ring size | The event ring holds 3000 rows; the count stayed 3000 when a row was added. Alarm and system counts read 200 and 600. | [H7] |
| `unknown` | Alarm and system ring sizes | No source records either count read after an alarm or a system event. | |
| `seen` | Sequence | One counter shared by all event families, so consecutive boluses have gaps. It continued across reboots, and history was kept. | |
| `daily use` | Timestamp | The pump's wall clock, not UTC: 842796136 is 2026-09-15 14:02:16, the time the pump showed. | [H11] |
| `daily use` | Timestamp | Research reads it as UTC since 2000, the SDK as Unix time; both are wrong here. | [H11] |

### Event types

`daily use` Running rows become finished rows in place, keeping sequence and timestamp: 1 → 3, 19 → 2, 17 → 18; a
finished row's delivered total can still change.

| Mark | Type | Event | Values | IDs |
|---|---|---|---|---|
| `seen` | 2 | standard bolus done | v1 delivered centi-units, partial after a cancel (10.0 U cancelled read 91); no field says menu or BLE | |
| `daily use` | 3 | extended bolus done | v1 delivered centi-units; v2 elapsed whole minutes, the programmed duration on completion, less when cancelled | |
| `seen` | 18 | combination done | v1 delivered total, v2 immediate part, v3 minutes; a cancelled one read v1 = 40 | |
| `seen` | 9 | temporary basal started | v1 percent, v2 requested minutes | |
| `seen` | 10 | temporary basal ended | v1 percent kept; v2 elapsed whole minutes | |
| `daily use` | 14 | Stop or Run | v1 3 on Stop, 10 on Run | |
| `firmware not stated` | 12 | date set | v1 day, v2 month, v3 year − 2000; keeps the time of day | [H24] |
| `firmware not stated` | 13 | time set | hour, minute, second; keeps the date | [H24] |
| `seen` | 4 | priming finished | | |
| `legacy code` | 4 | priming finished | v1 primed amount, centi-units | |
| `seen` | 16 | rewind finished | | |
| `seen` | 101 | alarm: battery empty | v1 read 65535 or small numbers of unknown meaning | [H27] |
| `seen` | 103 | alarm: no cartridge | | [H27] |
| `seen` | 104 | alarm: cartridge empty | | [H27] |
| `unknown` | 6 | basal program changed | values unknown; never read off the pump (Q15) | |
| `unknown` | 23 | daily total | values unknown (Q16) | |
| `unknown` | 29–31 | bolus aborted | values unknown | |
| `unknown` | 32 | temporary basal aborted | values unknown; never observed | |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Type 3 | Keeps the start timestamp. An earlier legacy comment called value 2 the programmed duration, and the SDK a second amount; both are wrong here. | |
| `seen` | Type 9 | Written at the start, before status shows it running. When the temporary basal ends the same row (same sequence, start timestamp) becomes type 10. | |
| `seen` | Type 10 value 2 | The requested minutes on expiry; fewer after a BLE stop, a menu cancel or a pump Stop; 0 within the first minute. | |
| `daily use` | Type 32 | No type 32 row was written for any temporary basal end, a menu cancel included. | |
| `daily use` | Rejected command | A rejected temporary basal command (130, 134, 135) adds no row. Rejected boluses were not checked. | |
| `daily use` | Stop during a temporary basal | First rewrites its row, then appends 14. | |
| `firmware not stated` | Types 12 and 13 | Stamped with the clock they replaced. | |
| `seen` | Types 4 and 16 | Appear on priming and rewind. | |
| `seen` | Types 101, 103, 104 | Matched the pump's alarm screen. | |
| `unknown` | System history rows | Their layout. | |
| `reported` | Other types | 5, 7, 8, 20–34; alarms 100, 102, 105–108; 150: from the SDK's and research's code, which agree and may share one ancestor. | |
| `reported` | SDK document | Differs again (8 temporary basal started, 14 date or time set, 102 occlusion), and is wrong for 8 and 14 here. | |
| `legacy code` | Legacy's use | Legacy acts only on 32, which ends its tracking of a running temporary basal. | |

## Pump clock

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Read | Date decrypts to 4 bytes (year u16 LE, month, day) and time to 3 (hour, minute, second), with no checksum. | [K1] |
| `seen` | Read | Bytes `ea 07 09 10` and `17 35 1c` read 2026-09-16 23:53:28, matching the phone. | [K1] |
| `legacy code` | Midnight | Date and time are two reads, so a pair taken around midnight can straddle two days. | |
| `firmware not stated` | Local time | Set by hand: no DST change and no time zone; the user sets it to the minute. | |
| `firmware not stated` | Drift | About 40 s off the phone in daily use, and bolus end times about 15 s behind the phone on the bench. | |
| `seen` | Set | Every set writes a change row (types 12 and 13); one time save added exactly one. | |
| `once` | Forward time save | After one on the pump, BLE was unavailable for a while. | |
| `reported` | Vendor app | Refuses to connect when the two clocks differ too much, as legacy issue 307 reports. | |
| `unknown` | Writes | Legacy never sent one (Q4, Q5). | |
| `reported` | SDK writes | The same layouts with a checksum, encrypted. | |
| `reported` | Sequence reset | The clock restarts and no change row is written; none happened in legacy's use. | |

## Reboot

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `once` | Storage mode | Stop, battery out for five minutes, restart (user manual §7.7): reboots the pump. | [R1] |
| `once` | Storage mode | The reboot counter rose by one, the read counter restarted at 1, the same key kept working, and the pump ran its self-test and asked for date and time. | [R1] |
| `seen` | Later generations | Up to 21 followed, each keeping history and sequence; the reboot counter still read 21 on 2026-12-14. | |
| `maintainer` | Reservoir | Reads `0xFFFFFFFF` until detection runs; a legacy code comment says the same (see [System status](#system-status)). | |
| `unknown` | Write counter | After a reboot (see [Write counter](#write-counter)). | |
| `seen` | Rewind | Shows the boot screen and self-test but does not change the reboot counter; the read counter continues. | |
| `reported` | Battery removal | Removing the battery for a moment does not reboot the pump: an internal rechargeable supply keeps it running. | |
| `reported` | Restarts | Near impossible in daily use, as legacy issues report. | |

## Timings

Bolus speed, notification delay and temporary basal appearance are in their sections.

| Mark | What | Took | IDs |
|---|---|---|---|
| `firmware not stated` | GATT traffic | about 60 ms per frame | |
| `seen` | full read of both programs: 50 selector writes, 48 hourly values, active program twice, clock | 60–78 s | |
| `firmware not stated` | the same read with the loop disabled, twice | 85 s each | |
| `seen` | active-program check | 3.8 s | |
| `seen` | temporary basal from idle | 5–6 s | |
| `seen` | temporary basal replacement | about 9 s, with a 1–2 s gap between stop and start | |
| `seen` | commands in the same runs | 22 of 24 completed in 1–8 s, mostly phone-side commits | |
| `firmware not stated` | connection attempts, one day of daily use | 70 of 184 failed, each within 1–4 s, most between 00:00 and 03:00 | |

| Mark | Subject | Statement | IDs |
|---|---|---|---|
| `seen` | Full read of both programs | The per-write time is dominated by phone-side keystore work. | |
| `seen` | Full read of both programs | With the loop running it almost never completed, because legacy abandons it whenever another command is queued. | |
| `once` | Idle link | On 2026-12-14 the pump did not end an idle link within 900 s. | |
| `unknown` | Idle link | How long the pump keeps one, and how it advertises after ending one: nothing longer than 900 s was tried. | |
| `once` | GATT client closed | On 2026-12-14, after the phone closed its GATT client without a disconnect call, the pump was advertising 9075 ms later. | |
| `once` | Phone Bluetooth off | On 2026-12-14 no disconnect reached the transport within 10 s, the link still read ready, and the phone reported the pump as bonded. | |
| `once` | Phone out of range | Carrying the phone out of range was not tried. | |

## Bench questions

Each is answered by one observation on a bench pump connected to no one; record the date, firmware and counter
values. When one is answered, write the answer into the section it concerns and delete the question. Questions 1, 3,
15 and 24 change what the pump delivers if the pump accepts them.

To ask on the bench:

| Q | Question | Issue | Note |
|---|---|---|---|
| Q1 | Does a write of one hourly rate to the inactive program (setting 38 while A is active) return 0 on its final frame, and which code does it return if not? | 19 | |
| Q2 | After that write returns 0, does reading setting 38 back return the written value? | 19 | |
| Q3 | Does writing 10 to setting 1 while A is active make the pump's screen show program B? | 19 | The probe's `program-switch` step reads the newest history rows after its switch over BLE, so the same run shows the row a BLE switch writes. |
| Q15 | After switching from A to B on the pump's menu, what are the type and values of the newest event row? | 15 | |
| Q4 | Does a date write to `fcbedc3b7bc5` change the date on the pump's screen, and which type 12 row does it add? | 20 | |
| Q5 | Does a time write to `fcbedd3b7bc5` change the time on the pump's screen, and which type 13 row does it add? | 20 | |

Waiting for a later stage:

| Q | Question | Issue | Note |
|---|---|---|---|
| Q16 | On a day whose total the pump shows, what are the values of that day's type 23 row? | 21 | Issue 21 builds daily totals only if this is answered. |
| Q24 | On a bench pump connected to no one, what code does a 30.1 U standard bolus return? | 17 | Issue 17 is the bolus stage. |
| Q26 | After a storage-mode reboot, what date and time does the pump show before the user sets it, and does setting it add a type 12 or 13 row? | 14 | If setting the clock after a reboot adds no change row, rows written before the reboot and not yet read cannot be placed in time. |
