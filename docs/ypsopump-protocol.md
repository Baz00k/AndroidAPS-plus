# YpsoPump protocol facts

What is known about the YpsoPump's BLE protocol and behaviour, for the AAPS+ YpsoPump driver and its emulator. Each
fact has a grade and a source. Where sources disagree, both positions are in
[Disagreements between sources](#disagreements-between-sources). Questions that only a pump can answer are in
[Open bench questions](#open-bench-questions); a row graded **Unknown** names its question as `Q<n>`.

## Grades

- **Seen**: observed on the legacy bench pump (not attached to a person), in daily use, or in this repository's bench
  session, with the date and firmware where the source gives them. Everything seen before 2026-12-14 comes from one
  pump on firmware V05.00.52, master and supervisor alike, and one phone (Samsung SM-S918B). **Seen 2026-12-14** is
  the bench session of that date: one pump on V05.00.52, reboot counter 21, the bench probe built from commit
  `ed5274d708`, a phone with Android 15 (API 35), 12 runs and no delivery command; each of its results was seen once. **Seen in daily use** marks what the legacy driver's final code sends to the pump or
  parses from it on a path its months of daily therapy use exercised; that use is the evidence, with a date added
  where a legacy issue or pull request records one.
- **Reported**: stated by a source but not seen on this pump: the public research notes, the public SDK, or legacy
  code and text on a path that was never exercised (the reason is given). The research notes come from static
  analysis of the vendor apps and were never run against a pump. The SDK was verified on firmware V05.02.03.
- **Unknown**: asked, never answered.

Legacy is the primary source: it is the only implementation that has run therapy with AAPS. Where a research
repository disagrees with legacy, legacy's position is this document's and the other is recorded as a disagreement.
Where the two research repositories contradict each other on something legacy never touched, both are recorded and
the question goes to the bench list. A legacy workaround is cited only as evidence of what the pump did; it is not a
recommendation.

## Sources

Line numbers refer to the commit given for each repository.

| Prefix | Repository and commit | Paths relative to |
|---|---|---|
| `legacy:` | `Baz00k/AndroidAPS` at `6e6ba632ac15` | repository root |
| `legacy main:` | same | `pump/ypsopump/src/main/kotlin/app/aaps/pump/ypsopump/` |
| `legacy test:` | same | `pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/` |
| `research:` | `SandraK82/ypsopump-research` at `de7e867241fa` | repository root |
| `sdk:` | `vicktor/ypsomed-pump` at `71ae55e372cb` | repository root |
| `sdk main:` | same | `sdk/ypso-sdk/src/main/java/com/ypsopump/sdk/` |

"Legacy issue N" and "legacy pull request N" are issues and pull requests of `Baz00k/AndroidAPS`, with the date of the
comment that holds the fact. "Bench session 2026-12-14, issue 11 of this repository" is the AAPS+ bench probe's
session of that date, with the probe step that gave the fact in backticks; its report files are summarised in that
issue. The legacy test fixtures that carry real pump bytes were re-encrypted under a public test
key by the legacy author; the decrypted bodies are the pump's own (legacy issue 6, 2026-09-08).

Identifiers in this document describe a format, never a pump: no serial number, Bluetooth address, key, access
password or salt value appears here.

## GATT services and characteristics

All pump characteristics except the standard ones share the prefix `669a0c20-0008-969e-e211-`; the table gives the
suffix.

| ID | Characteristic | Grade | Source |
|---|---|---|---|
| G1 | `fcbeb2147bc5`: access password, written unencrypted | Seen 2026-09-08, V05.00.52 | legacy main: ble/YpsoWritePolicy.kt:16, ble/YpsoPumpLink.kt:485-486; legacy issue 6 (2026-09-08) |
| G2 | `fcbeb0147bc5` master and `fcbeb1147bc5` supervisor software version: 10 bytes, ASCII `Vxx.yy.zz` and one NUL; both read `V05.00.52` | Seen 2026-09-08 and 2026-12-14, V05.00.52 | legacy main: ble/YpsoBleManager.kt:325-326, data/YpsoFirmwareVersion.kt:21-26; legacy issue 6 (2026-09-08); bench session 2026-12-14, issue 11 of this repository (`session`) |
| G3 | `fcbee08b7bc5`: control service version, reads ASCII `1.3` and NUL | Seen 2026-09-08 and 2026-12-14, V05.00.52 | legacy main: ble/YpsoGattPort.kt:89, ble/YpsoBleManager.kt:129; legacy issue 6 (2026-09-08); bench session 2026-12-14, issue 11 of this repository (`session`) |
| G4 | `fcbee43b7bc5`: history service version, reads `1.4` and NUL | Seen 2026-09-15 and 2026-12-14, V05.00.52 | legacy main: ble/YpsoBleManager.kt:329; legacy issue 13 (2026-09-15); bench session 2026-12-14, issue 11 of this repository (`session`) |
| G5 | `fcbee23b7bc5` base and `fcbee33b7bc5` settings service version exist and are read on each connection. Base read ASCII `1.1` and NUL, settings `1.7` and NUL | Seen in daily use, V05.00.52; values seen 2026-12-14, V05.00.52 | legacy main: ble/YpsoBleManager.kt:321-330, 341-345; bench session 2026-12-14, issue 11 of this repository (`session`) |
| G6 | `fcbee48b7bc5`: system status, encrypted read | Seen 2026-09-08, V05.00.52 | legacy main: ble/YpsoGattPort.kt:81, ble/YpsoBleManager.kt:1369-1371; legacy test: CapturedStatusProtocolTest.kt:12, 24 |
| G7 | `fcbee28b7bc5`: bolus status, encrypted read | Seen 2026-09-18, V05.00.52 | legacy main: ble/YpsoGattPort.kt:88, ble/YpsoBleManager.kt:1215-1221; legacy issue 7 (2026-09-18) |
| G8 | `fcbee18b7bc5`: bolus start and stop, encrypted write | Seen 2026-09-18, V05.00.52 | legacy main: ble/YpsoWritePolicy.kt:25, comm/commands/BolusCommand.kt:10-11, crypto/PumpSession.kt:813; legacy issue 7 (2026-09-18) |
| G9 | `fcbee38b7bc5`: temporary basal start and stop, encrypted write | Seen 2026-09-23, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:29 |
| G10 | `fcbee58b7bc5`: bolus notification, notify, unencrypted; enabled by writing `01 00` to descriptor `00002902-0000-1000-8000-00805f9b34fb` | Seen, date not recorded, V05.00.52 | legacy main: ble/YpsoWritePolicy.kt:24, 27, ble/YpsoPumpLink.kt:615, ble/YpsoBleManager.kt:194-195; legacy test: YpsoBolusNotificationTest.kt:11 |
| G11 | `fcbeb3147bc5` setting ID (selector) and `fcbeb4147bc5` setting value | Seen 2026-09-16, V05.00.52 | legacy main: ble/YpsoGattPort.kt:83, ble/YpsoWritePolicy.kt:23; legacy issue 14 (2026-09-16) |
| G12 | `fcbedc3b7bc5` system date and `fcbedd3b7bc5` system time, encrypted reads | Seen 2026-09-16, V05.00.52 | legacy main: ble/YpsoGattPort.kt:84-85; legacy issue 14 (2026-09-16) |
| G13 | Event history: `fcbecb3b7bc5` count, `fcbecc3b7bc5` index, `fcbecd3b7bc5` value | Seen 2026-09-15, V05.00.52 | legacy main: ble/YpsoGattPort.kt:86-87, ble/YpsoWritePolicy.kt:17; legacy issue 13 (2026-09-15) |
| G14 | Alarm history: `fcbec83b7bc5` count, `fcbec93b7bc5` index; legacy read alarm rows | Seen 2026-09-14 and 2026-09-16, V05.00.52 | legacy main: ble/YpsoWritePolicy.kt:18-19; legacy issue 12 (2026-09-14); legacy issue 13 (2026-09-16) |
| G15 | Alarm history value: `fcbeca3b7bc5` | Reported | sdk: YpsoPump_Technical_Documentation_EN:104; research: ypsopump-test/app/src/main/java/com/ypsopump/test/ble/YpsoPumpUuids.kt:61 |
| G16 | System history: count `86a5a431-d442-2c8d-304b-19ee355571fc`, index `381ddce9-e934-b4ae-e345-eb87283db426` | Seen 2026-09-14, V05.00.52 | legacy main: ble/YpsoWritePolicy.kt:20-21; legacy issue 12 (2026-09-14) |
| G17 | System history value: `ae3022af-2ec8-bf88-e64c-da68c9a3891a` | Reported | research: ypsopump-test/app/src/main/java/com/ypsopump/test/ble/YpsoPumpUuids.kt:67 |
| G18 | `fcff000000ff`: extended read, frames 2..n of every multi-frame read | Seen 2026-09-08, V05.00.52 | legacy main: ble/YpsoGattPort.kt:82, ble/YpsoPumpLink.kt:818 |
| G19 | Status, bolus status and control version sit in service `fb349b5f-8000-0080-0010-0000feda0000`; extended read in `fb349b5f-8000-0080-0010-0000feda0002` | Seen 2026-09-08, V05.00.52 | legacy main: ble/YpsoGattPort.kt:78-79, 92-96; legacy issue 6 (2026-09-08) |
| G20 | Which service holds each of the other characteristics | Unknown | legacy issue 12 (2026-09-12): no trustworthy per-selector service map; legacy main: ble/YpsoGattPort.kt:91 |
| G21 | The SDK names `feda0000` "Security" and `feda0002` "Write", and names `fcbee08b7bc5` "Security Status" | Reported | sdk: YpsoPump_Technical_Documentation_EN:73-74, 92 |
| G22 | `fcff0000000a` (pump public key and challenge, 64 bytes) and `fcff0000000b` (key exchange write) serve the key exchange, which the driver does not do | Reported | sdk: YpsoPump_Technical_Documentation_EN:96-97; research: docs/02-ble-protocol.md:17-18 |
| G23 | System status and bolus status also notify | Reported | sdk: YpsoPump_Technical_Documentation_EN:88, 90 |
| G24 | Device Information service `0000180a-…` with serial `00002a25-…`; whether this pump exposes a usable serial there (legacy recorded the serial as unavailable) | Unknown (Q19) | legacy main: ble/YpsoBleManager.kt:322; legacy issue 6 (2026-09-08); legacy issue 8 (2026-09-10) |
| G25 | Advertised name `YpsoPump_` followed by the 8-digit serial, as shown in Android's Bluetooth settings | Seen, date not recorded, firmware not stated | legacy pull request 281; legacy main: ble/YpsoPumpScanner.kt:146 |
| G26 | Advertised name `mylife YpsoPump XXXXXX`, six characters derived from the serial | Reported | research: docs/02-ble-protocol.md:9 |
| G27 | Advertised scan-filter service `669a0c20-0008-969e-e211-ffffffffffff` | Reported | research: docs/02-ble-protocol.md:15 |
| G28 | Serial: 8 decimal digits starting with `10`. Bluetooth address: fixed prefix `EC:2A:F0`, then (serial − 10,000,000) as three octets, most significant first. The legacy pump's serial and address follow this rule | Seen 2026-09-17, V05.00.52 | legacy main: provisioning/YpsoSessionDocument.kt:224, 229-238; legacy issue 14 (2026-09-17, hardware evidence); sdk: YpsoPump_Technical_Documentation_EN:392-399 |

## Access password, bonding and session key

These are three separate checks: the Android Bluetooth bond, the access password written after connecting, and the
32-byte session key that authenticates every encrypted message.

| ID | Fact | Grade | Source |
|---|---|---|---|
| A1 | The access password is MD5 over the 6 address octets in display order followed by a fixed 10-byte protocol salt; its 16 bytes are written unencrypted to `fcbeb2147bc5` | Seen 2026-09-08, V05.00.52 | legacy main: ble/YpsoAuthentication.kt:21-28 (salt at :7-20), ble/YpsoPumpLink.kt:485-486; sdk: YpsoPump_Technical_Documentation_EN:122-131 |
| A2 | The password needs no PIN or passkey | Reported | sdk: YpsoPump_Technical_Documentation_EN:156 |
| A3 | After another vendor-app instance replaced the key, the pump still sent a complete response, which neither AAPS nor an independent decryption could authenticate under the old key | Seen 2026-09-09, V05.00.52 | legacy issue 8 (2026-09-10, resolution) |
| A4 | With the phone bonded, connection, password and encrypted reads and writes work. Legacy never connected without a bond (its own rule), so this says nothing about an unbonded phone | Seen in daily use, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:5, 17; legacy issue 228 |
| A5 | Whether the pump accepts connection, password and encrypted reads from a phone that is not bonded | Unknown (Q18) | legacy issue 228; research: docs/01-hardware.md:48 |
| A6 | Android dropped the bond after `HCI_ERR_KEY_MISSING`; pairing again restored Bluetooth encryption, password authentication, encrypted status and commands | Seen 2026-10-11, firmware not stated | legacy issue 228; legacy issue 229 |
| A7 | Pairing raises Android's confirmation and passkey prompt; Samsung's settings list hid the unpaired pump until the developer option to show unsupported LE devices was on | Seen 2026-10-11, firmware not stated | legacy issue 229; legacy pull request 281 |
| A8 | The session key is 32 bytes, the result of an X25519 exchange with the pump's factory public key passed through HChaCha20; the vendor app and its backend perform the exchange | Reported | research: docs/03-encryption.md:79-88, 95-96; sdk: YpsoPump_Technical_Documentation_EN:181-186, 320-345 |
| A9 | A key exchange by another app on the same pump invalidates the previous key | Seen 2026-09-09, V05.00.52 | legacy issue 8 (2026-09-10, resolution) |
| A10 | Only one device should use a key for encrypted traffic at a time | Reported | legacy: pump/ypsopump/docs/provisioning.md:12; research: docs/19-key-lifecycle-pump-rotation.md:165 |
| A11 | The SDK waits 300 ms after the password before encrypted reads and 500 ms before writes | Reported | sdk main: YpsoPumpManagerImpl.kt:414, 783 |

## Framing and the shared extended-read characteristic

| ID | Fact | Grade | Source |
|---|---|---|---|
| F1 | A frame is at most 20 bytes: one header byte and up to 19 payload bytes. Header high nibble is the 1-based frame number, low nibble the total frame count | Seen in daily use, V05.00.52 | legacy main: comm/YpsoFraming.kt:6-12; legacy test: YpsoFramingTest.kt:12-27 |
| F2 | Every frame but the last is exactly 20 bytes; a captured 6-frame read has headers `0x16` to `0x66` and a 2-byte last frame | Seen in daily use, V05.00.52 | legacy test: YpsoFramingTest.kt:15-22 |
| F3 | A multi-frame read takes frame 1 from the named characteristic and frames 2..n from `fcff000000ff` | Seen 2026-09-08, V05.00.52 | legacy main: ble/YpsoPumpLink.kt:818; sdk: YpsoPump_Technical_Documentation_EN:633-636 |
| F4 | Reads are plain GATT reads of the characteristic; no request write and no notification are involved | Seen 2026-09-08, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:58; legacy main: ble/YpsoBleManager.kt:384-390 |
| F5 | The extended-read characteristic is shared by all characteristics, so two overlapping multi-frame reads corrupt each other. Seen once: frame 1 of a system status read, then frame 1 of a setting selector read, then three extended reads. The three extended frames completed the selector read, whose last frame was 4 bytes as a selector read's is, and it decrypted; the status read reassembled from the same frames did not authenticate. The next status read, made without interruption, decrypted. Legacy states the shared cursor in a code comment and allows one multi-frame read at a time | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository (`extended-read-interleave`); legacy main: ble/YpsoPumpLink.kt:750-753 |
| F6 | A write is split the same way and written frame by frame to the command characteristic, each frame after the previous write callback | Seen 2026-09-14, V05.00.52 | legacy issue 12 (2026-09-14); sdk: YpsoPump_Technical_Documentation_EN:656-674 |
| F7 | An encrypted message is plaintext + 12-byte counter tail + 16-byte tag + 24-byte nonce. A selector write (8-byte GLB) is 4 frames; a status read 4 frames; a bolus status read 6 frames. Reads of the event, alarm and system history counts and indexes and of the setting selector are 4 frames, the last of 4 bytes | Seen 2026-09-14 and 2026-12-14, V05.00.52 | legacy main: crypto/SessionCrypto.kt:20-46, comm/YpsoGlb.kt:10; legacy issue 12 (2026-09-14): "four fragment callbacks"; legacy test: CapturedStatusProtocolTest.kt:17-20, 39-43; bench session 2026-12-14, issue 11 of this repository (`history-counts`, `setting-selector-advance`) |
| F8 | A header whose total nibble is 0 has never been seen | Unknown | legacy test: YpsoFramingTest.kt:62-65; legacy issue 6 (2026-09-08) |
| F9 | The SDK reads a total of 0 as 1 frame | Reported | sdk: YpsoPump_Technical_Documentation_EN:627-629 |
| F10 | Status 141 means a fragmentation (reassembly) error | Reported | research: docs/02-ble-protocol.md:169; legacy issue 14 (2026-09-16), quoting the vendor app's error enum |

## Checksum and safe variables

| ID | Fact | Grade | Source |
|---|---|---|---|
| C1 | Checksum: the input is zero-padded to a multiple of 4 and each 4-byte block reversed; CRC-32 with polynomial `0x04C11DB7`, initial value `0xFFFFFFFF`, MSB first, no final XOR, runs over that; the low 16 bits are appended little-endian | Seen 2026-09-08, V05.00.52 | legacy main: comm/YpsoCrc.kt:6-9, 16-52; legacy test: CapturedStatusProtocolTest.kt:25-26 (real bodies validate) |
| C2 | The checksum sits inside the plaintext, before the counter tail, on: system status, bolus status and history values (responses), and the bolus command (request) | Seen 2026-09-18, V05.00.52 | legacy test: CapturedStatusProtocolTest.kt:25, 63; legacy: pump/ypsopump/docs/history.md:5; legacy main: ble/YpsoBleManager.kt:1301; legacy issue 7 (2026-09-18) |
| C3 | No checksum on: the temporary basal command, selector writes, setting values, history counts, and date and time reads | Seen 2026-09-16, V05.00.52 | legacy main: comm/commands/TbrCommand.kt:9, data/YpsoProfileReadback.kt:18-19, ble/YpsoBleManager.kt:558-561, 590, 601, 828 |
| C4 | Date and time carry a checksum. For reads this contradicts C3; writes were never tried | Reported | sdk: YpsoPump_Technical_Documentation_EN:85-86, 753 |
| C5 | The bolus notification's last 2 bytes are the checksum of its first 11 bytes. Shown by this document's own computation of C1 over the four captured notifications cited; no source states the 11-byte range | Seen, date not recorded, V05.00.52 | legacy test: YpsoBolusNotificationTest.kt:19-20, 33-34; sdk main: internal/protocol/YpsoProtocolConstants.kt:153-155 |
| C6 | GLB safe variable: value as u32 little-endian, then its bitwise complement as u32 little-endian, 8 bytes | Seen 2026-09-16, V05.00.52 | legacy main: comm/YpsoGlb.kt:6; legacy issue 14 (2026-09-16): "exact 8-byte GLB" |

## Encrypted envelope and counters

| ID | Fact | Grade | Source |
|---|---|---|---|
| E1 | Cipher: XChaCha20-Poly1305 (IETF), no associated data, 16-byte tag, random 24-byte nonce appended after ciphertext and tag | Seen 2026-09-08, V05.00.52 | legacy main: crypto/SessionCrypto.kt:20-46; legacy test: CapturedStatusProtocolTest.kt:24 |
| E2 | The last 12 plaintext bytes are the counter tail: reboot counter u32 then counter u64, both little-endian. In a response the u64 is the pump's read counter, in a write the app's write counter | Seen 2026-09-08, V05.00.52 | legacy main: crypto/SessionCrypto.kt:22-23, 44-45, crypto/PumpSession.kt:813; legacy: pump/ypsopump/docs/protocol.md:7; legacy issue 8 (2026-09-04, reference note): "Target captures established little-endian counters" |
| E3 | Every encrypted response carries the counter tail | Seen 2026-09-08, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:7 |
| E4 | The read counter rises with each encrypted response within one reboot generation (for example 1220, 1227, 1233 over minutes). On 2026-12-14 it ran from 55472 to 55526 across 12 connections over 22 minutes, one of them held idle for 900 s; each printed read counter was one above the one before, except 55480 to 55483, which spans the two interleaved reads of `extended-read-interleave`, whose counters were not printed | Seen 2026-09-08 and 2026-12-14, V05.00.52 | legacy issue 8 (2026-09-08); bench session 2026-12-14, issue 11 of this repository |
| E5 | Whether a new key restarts the read counter | Unknown (Q11) | legacy issue 8 (2026-09-10): after a new key the first response read 173 in reboot 17, which started at 1 that morning |
| E6 | The pump accepted the next write counter (floor + 1) and one skipped counter (floor + 2) on selector writes. On 2026-12-14 the next counter was accepted and applied three times: 16386 after 16385, 17387 after 17386, 17388 after 17387 | Seen 2026-09-14 and 2026-12-14, V05.00.52 | legacy issue 12 (2026-09-14); legacy pull request 31; bench session 2026-12-14, issue 11 of this repository (`counter-jump`, `counter-reuse`, `setting-selector-advance`) |
| E7 | The pump accepted a jump of the write counter to 4096 from an unknown floor of at least 36 | Seen 2026-09-16, V05.00.52 | legacy issue 14 (2026-09-16) |
| E8 | The pump accepts a write counter far above the last accepted one. Legacy's final code relies on it: with no known floor, as with every new key, it starts at 0 and doubles its step after each 139, so the counter it lands on can be up to the floor's own value above the last accepted one. Daily use took this path with each new key, and keys were replaced in it (L2). On 2026-12-14 an event selector write at 17386, 1000 above the last accepted counter 16386, returned 0 on every frame, and the selector read back at the requested index. No source records a limit on the jump | Seen in daily use, V05.00.52; Seen 2026-12-14, V05.00.52 | legacy main: crypto/PumpSession.kt:333-344 (a new key starts with no write floor), 621-623, 647-650, 758-776, 932-935; legacy issue 211 (2026-10-09): a key stopped working on 2026-10-08; bench session 2026-12-14, issue 11 of this repository (`counter-jump`); legacy issue 14 (2026-09-16): "this does not prove acceptance of every possible gap" |
| E9 | After legacy established write floor 6 (2026-09-14), a selector write with counter 36 returned 139 (2026-09-16), so the floor had passed 36. Legacy records that "the exact prior pump counter and cause of its advancement remain unknown". This document's inference: the floor moved by more than 30 between those dates; the sources do not say what moved it | Seen 2026-09-14 and 2026-09-16, V05.00.52 | legacy issue 12 (2026-09-14): "floor established at 6"; legacy issue 14 (2026-09-16): "counter 36 still returned peripheral `139`" |
| E10 | An event selector write at 17387, accepted and applied moments before, was sent again to an index 137 away: frames 1 to 3 returned 0, the final frame 139, and the selector read back where it was. The index was read twice before and once after, with no value read in between (H6). Earlier, legacy saw a reused counter's selector read back as requested, with 139 on the final frame, then found that read-back confounded by the auto-advance | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository (`counter-reuse`); legacy issue 12 (2026-09-14); legacy issue 14 (2026-09-16) |
| E11 | Whether a reboot resets the write counter floor. In reboot generation 21 the pump accepted write counters 3 to 6 | Unknown (Q6) | legacy issue 8 (2026-09-10): "Write reset semantics remain unmeasured"; legacy issue 12 (2026-09-14) |
| E12 | Apps reset their write counter to 0 when the reboot counter changes, and must decrypt one response before the first write | Reported | research: docs/19-key-lifecycle-pump-rotation.md:90-111; sdk: YpsoPump_Technical_Documentation_EN:285-297 |
| E13 | Encrypted: system status, bolus status, bolus and temporary basal commands, setting ID and value, date, time, history count, index and value. Unencrypted: access password, version strings, bolus notification | Seen 2026-09-16, V05.00.52 | legacy main: ble/YpsoBleManager.kt:341-365, 550-561, 590, 601, 828, 920-923, 1215-1221, 1369-1371, 195, crypto/PumpSession.kt:813, ble/YpsoPumpLink.kt:485-486 |
| E14 | In reboot generation 21, an event selector write at counter 1 returned 139 on its final frame and the selector read back where it was; a write at 16385 that followed returned 0 on every frame and the selector read back at the requested index. The last counter accepted before them is not known | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository (`counter-floor`) |

## Final-frame status codes

The pump reports a command's result as the GATT status of the write callback for the final frame of an encrypted
write. Frames before it return 0. In every observed rejection the pump state and the event history were unchanged
(legacy: pump/ypsopump/docs/protocol.md:17, bench of 2026-09-23 on V05.00.52, Seen).

| ID | Code | Fact | Grade | Source |
|---|---|---|---|---|
| X1 | 0 | Accepted at the transport. It does not prove the command took effect | Seen 2026-09-14, V05.00.52 | legacy issue 12 (2026-09-14) |
| X2 | 130 `0x82` | Temporary basal out of range: percent 510, duration 1–14 or 1455 minutes; no effect | Seen 2026-09-23, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:21 |
| X3 | 130 `0x82` | A standard bolus with its total also written into the combination field; the vendor app names it `APPERR_VALUE_INVALID` | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18) |
| X4 | 131 `0x83` | Returned as an ATT error on a setting value read; the vendor app names it `APPERR_INVALID_ID` | Seen 2026-09-16, V05.00.52 | legacy issue 14 (2026-09-16) |
| X5 | 133 `0x85` | Connection attempts failed with 133 before authentication; Android's generic GATT error | Seen 2026-09-16, V05.00.52 | legacy issue 14 (2026-09-16); sdk: YpsoPump_Technical_Documentation_EN:1393 |
| X6 | 134 `0x86` | Temporary basal start while one is running; the new one does not start | Seen 2026-09-23, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:22 |
| X7 | 135 `0x87` | Temporary basal start while the pump is in Stop; it does not start | Seen 2026-09-23, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:23 |
| X8 | 136 | Key exchange blocked or busy | Reported | research: docs/04-key-exchange.md:240 |
| X9 | 138 `0x8A` | An event selector write at counter 17389, the next after the last accepted one, with byte 0 of its tag flipped and its length unchanged, returned 138 on its final frame and 0 on frames 1 to 3. The selector read back where it was and the system status read after it was unchanged. Whether the pump counted 17389 as used is not known. The vendor app names 138 `APPERR_DECRYPT_ERROR`; the research notes call it a counter mismatch; the SDK an unrecognised format or length | Seen 2026-12-14, V05.00.52; names Reported | bench session 2026-12-14, issue 11 of this repository (`tag-flip`); legacy issue 14 (2026-09-16); research: docs/19-key-lifecycle-pump-rotation.md:117; sdk: YpsoPump_Technical_Documentation_EN:978, 1394 |
| X10 | 139 `0x8B` | The write counter is below the pump's floor; the write is rejected. The vendor app names it `APPERR_COUNTER_ERROR`. Legacy recovers by raising its counter (legacy: pump/ypsopump/docs/protocol.md:11). On 2026-12-14 it was also returned for a write reusing the last accepted counter (E10) | Seen in daily use, V05.00.52; Seen 2026-12-14, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:24; legacy issue 14 (2026-09-16); bench session 2026-12-14, issue 11 of this repository (`counter-reuse`) |
| X11 | 139 `0x8B` | A setting selector write at counter 4281 returned 139 on its 4th and final frame; the selector stayed at 1 | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18) |
| X12 | 139 `0x8B` | An event selector write at counter 36 returned 139; the cursor moved 3 → 4, the auto-advance of a read, not to the requested 17 | Seen 2026-09-16, V05.00.52 | legacy issue 14 (2026-09-16) |
| X13 | 139 `0x8B` | Whether 139 always means the write had no effect. One legacy bench write with 139 read back as applied; legacy later judged that read-back confounded by auto-advance and never re-tested it. On 2026-12-14 two event selector writes with 139, at counter 1 (E14) and at a reused counter (E10), each left the selector where it was; no other kind of write was tried | Unknown | legacy issue 12 (2026-09-14); legacy issue 14 (2026-09-16): "Audit earlier history-selector acceptance claims that followed 139"; bench session 2026-12-14, issue 11 of this repository (`counter-floor`, `counter-reuse`) |
| X14 | 140 `0x8C` | The key is no longer accepted. Returned as the status of a read callback; seen after prolonged use of one key | Seen, date not recorded, V05.00.52 | legacy main: ble/YpsoPumpLink.kt:796-806, 883-884; legacy: pump/ypsopump/docs/protocol.md:25 |
| X15 | 140 `0x8C` | Whether the pump also returns 140 on the password write. Legacy handles it there, but no source records it on that write | Unknown | legacy main: ble/YpsoPumpLink.kt:536-540 |
| X16 | 141 | See F10 | Reported | research: docs/02-ble-protocol.md:169 |
| X17 | 176 | Temporary basal command temporarily unavailable | Reported | research: guides/building-a-driver-app.md:425 |
| X19 | — | A code on a frame before the last, a missing callback or an unlisted code has no measured meaning and is an unknown outcome | Unknown | legacy: pump/ypsopump/docs/protocol.md:17 |

## System status and bolus status

System status, `fcbee48b7bc5`. The decrypted body is 20 bytes: 18 bytes and the checksum. Multi-byte fields are
unsigned little-endian.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | mode |
| 1 | 4 | reservoir, centi-units |
| 5 | 1 | battery, bars |
| 6 | 4 | current basal rate after any temporary basal, centi-units per hour |
| 10 | 4 | temporary basal percent |
| 14 | 4 | temporary basal minutes remaining |

| ID | Fact | Grade | Source |
|---|---|---|---|
| S1 | The 18-byte layout above, with checksum | Seen 2026-09-08, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:45-54; legacy test: CapturedStatusProtocolTest.kt:25, 95 |
| S2 | Mode 3 is Stop, mode 10 is running; no other mode has been seen | Seen 2026-09-08, V05.00.52 | legacy main: comm/commands/StatusCommand.kt:37-38, 45; legacy test: StatusCommandTest.kt:11-14 |
| S3 | This pump offers Stop, not Pause | Seen 2026-09-08, V05.00.52 | legacy issue 6 (2026-09-08) |
| S4 | Battery is bars 0–5; values 2 and 3 seen | Seen 2026-09-08, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:51; legacy test: StatusCommandTest.kt:17, CapturedStatusProtocolTest.kt:102 |
| S5 | Reservoir reads `0xFFFFFFFF` with no cartridge and with an empty cartridge, including after a rewind; body `03 ffffffff 03 00000000 64000000 00000000 76be`. What the reading tracks is in S18 to S20 | Seen 2026-09-09, V05.00.52 | legacy issue 8 (2026-09-10); legacy test: CapturedStatusProtocolTest.kt:117; legacy main: comm/commands/StatusCommand.kt:39-41 (empty cartridge) |
| S6 | A newly inserted cartridge, which legacy's note calls a 160 U cartridge, read 171.29 U. A full cartridge holds about 175 U: the reading depends on how far the user fills it and on the calibration after the rewind | Seen, date not recorded, V05.00.52 | legacy test: StatusCommandTest.kt:33-36; maintainer, on issue 6 of this repository (2026-12-14) |
| S7 | In Stop the basal field is 0 | Seen 2026-09-08, V05.00.52 | legacy test: CapturedStatusProtocolTest.kt:25, 34 |
| S8 | With no temporary basal, percent reads 100 and remaining 0 | Seen 2026-09-08, V05.00.52 | legacy test: StatusCommandTest.kt:13, 24 |
| S9 | The basal field is the scheduled rate scaled by the temporary percent, rounded to 0.01 U/h: 130 % of 0.60 read 0.78; 0 % read 0.00 | Seen 2026-09-08, V05.00.52 | legacy test: StatusCommandTest.kt:12-13, 20-23, CapturedStatusProtocolTest.kt:95-100; legacy: pump/ypsopump/docs/protocol.md:37 |
| S10 | A 6-byte status: mode 0–7 (0 stopped, 1 basal, 2 temporary basal, 3 fast bolus, 4 extended bolus, 5 bolus and basal, 6 priming, 7 paused), reservoir, battery percent | Reported | sdk: YpsoPump_Technical_Documentation_EN:874-893; research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:9-17 |
| S18 | The pump goes on reporting a reservoir level whether or not a cartridge is physically in it. It reads no level (`0xFFFFFFFF`, S5) only after a rewind, until the next cartridge is in | Reported | maintainer, 2026-12-15 |
| S19 | While the reservoir reads no level, the pump rejects all insulin commands | Reported | maintainer, 2026-12-15 |
| S20 | With the cartridge out of the pump, by the operator's word, system status reported a reservoir level, not `0xFFFFFFFF` | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository |

Bolus status, `fcbee28b7bc5`. The decrypted body is 44 bytes: 42 bytes and the checksum.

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

| ID | Fact | Grade | Source |
|---|---|---|---|
| S11 | The 42-byte layout above, with checksum | Seen 2026-09-18, V05.00.52 | legacy main: comm/commands/BolusCommand.kt:80-96; legacy test: CapturedStatusProtocolTest.kt:63; sdk main: internal/ble/YpsoBleManager.kt:828-832 |
| S12 | Status 0 is idle and 1 delivering; status 3 was seen in the slow block while a combination bolus delivered | Seen, date not recorded, V05.00.52 | legacy main: comm/commands/BolusCommand.kt:49-50, 113-116; legacy test: CapturedStatusProtocolTest.kt:63, 69 |
| S13 | Bolus status does not tell completion from cancellation: a finished block reads idle either way | Seen in daily use, V05.00.52 | legacy main: comm/commands/BolusCommand.kt:49-55 |
| S14 | A standard bolus uses the fast block. Square and combination boluses use the slow block, whose total is the whole amount; for a combination the slow injected amount includes the immediate part, and offsets 26 and 30 report the immediate part. The fast block stays idle for both | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18) |
| S15 | The bolus sequence in bolus status is the sequence of that bolus's history row | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18): run table |
| S16 | Captured square bolus 0.50 U over 15 min: 0.17 U injected at minute 5 | Seen, date not recorded, V05.00.52 | legacy test: CapturedStatusProtocolTest.kt:48-51 |
| S17 | Bolus status clears its sequence and amount when the bolus ends, so a status read after the end cannot name the bolus. Legacy takes the end from the notification instead (N3) | Seen in daily use, V05.00.52 | legacy main: comm/YpsoBolusNotification.kt:8-10 |

## Bolus, cancel and temporary basal commands

Bolus start, `fcbee18b7bc5`. Plaintext of 13 bytes, checksum appended, then encrypted:

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | total, centi-units (u32 LE) |
| 4 | 4 | duration, minutes (u32 LE); 0 for a standard bolus |
| 8 | 4 | combination immediate part, centi-units (u32 LE); 0 otherwise |
| 12 | 1 | type: 1 standard, 2 extended or combination |

| ID | Fact | Grade | Source |
|---|---|---|---|
| B1 | The pump accepted and delivered this layout: 3.0 U and 6.0 U standard, 0.5 U over 15 min square, 1.0 U combination of 0.4 U now and 0.6 U over 15 min | Seen 2026-09-18, V05.00.52, no cartridge | legacy issue 7 (2026-09-18) |
| B2 | Cancel: 13 zero bytes except byte 12, which is 1 for the fast block and 2 for the slow block; checksum appended | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18); legacy main: comm/commands/BolusCommand.kt:11, 119-120 |
| B3 | A 10.0 U standard bolus cancelled on the same link stopped after 0.91 U; square and combination boluses were cancelled after a reconnection | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18) |
| B4 | A standard bolus delivers at about 1 U per second | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18) |
| B5 | Boluses of 0.1 U and in 0.1 U steps are accepted and delivered (0.1, 0.2 and 0.4 U in the bench loop runs) | Seen in daily use, V05.00.52; 2026-09-24 to 2026-09-28 | legacy: pump/ypsopump/docs/driver.md:37; legacy pull request 74 |
| B6 | The SDK clamps the total to 0.01–25.00 U | Reported | sdk main: internal/ble/YpsoBleManager.kt:706; sdk: YpsoPump_Technical_Documentation_EN:927 |
| B7 | Extended boluses of 15 minutes to 12 hours in 15-minute steps are accepted | Seen in daily use, V05.00.52 | legacy: pump/ypsopump/docs/driver.md:38 |
| B8 | A bolus command's acknowledgement does not report the delivered amount; the history row does (H13) | Seen 2026-09-18, V05.00.52 | legacy issue 7 (2026-09-18) |
| B9 | 30.0 U is the largest bolus the vendor app lets a user enter, and legacy took its limit from there. Whether the pump itself enforces a maximum was never tested: no source records a bolus above 10 U being sent or one being rejected, and the largest on record as delivered is 6.0 U (B1) | Reported | legacy issue 7 (2026-09-18); maintainer, on issue 6 of this repository (2026-12-14) |
| B10 | The amounts and durations beyond those the pump rejects, and the code it returns | Unknown (Q23, Q24) | legacy main: comm/commands/BolusCommand.kt:106-109 (legacy's own limits) |

Temporary basal, `fcbee38b7bc5`. Plaintext of 16 bytes, no checksum, then encrypted: percent (u32 LE), its complement,
minutes (u32 LE), its complement.

| ID | Fact | Grade | Source |
|---|---|---|---|
| T1 | The 16-byte layout above | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:29 ; legacy issue 15 (2026-09-28) |
| T2 | Accepted over BLE: percent 0–500 in 1 % steps, 15–1440 minutes in 1-minute steps; the pump's own menu offers 0–200 % in 10 % steps and 15-minute steps | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:29 ; legacy issue 15 (2026-09-28) |
| T3 | Percent 0–200, duration 15–1440 minutes in multiples of 15 | Reported | sdk: YpsoPump_Technical_Documentation_EN:1009-1011 |
| T4 | Start X % (X ≠ 100) for N ≥ 15 minutes: rejected 134 while one runs, starts when none runs, rejected 135 when stopped | Seen 2026-09-23, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:31-33 |
| T5 | Any percent for 0 minutes ends a running temporary basal at once, and is accepted without effect when none runs or the pump is stopped | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:34 ; legacy issue 15 (2026-09-28) |
| T6 | 100 % for N ≥ 15 minutes ends a running one, and is accepted without effect when none runs; with the pump stopped it was not measured | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:35 ; legacy issue 15 (2026-09-28) |
| T7 | There is no replace: a change is a stop and then a start | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:37 ; legacy issue 15 (2026-09-28) |
| T8 | A started temporary basal shows in system status within one second; remaining minutes may already read one below the request | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:37 ; legacy issue 15 (2026-09-28) |
| T9 | A pump Stop ends a running temporary basal; Run does not restore it | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:39 ; legacy issue 15 (2026-09-28) |
| T10 | A temporary basal can start while an immediate or extended bolus delivers; neither interrupts the other, and stopping the temporary basal leaves an extended bolus running | Seen in daily use, V05.00.52; bench by 2026-09-28 | legacy: pump/ypsopump/docs/protocol.md:39 ; legacy issue 15 (2026-09-28) |
| T11 | A centi-percent value is rejected with 130; a payload of another length with 138 | Reported | sdk: YpsoPump_Technical_Documentation_EN:976-978 |

## Bolus notification

`fcbee58b7bc5`, notify, unencrypted, 13 bytes:

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | fast block status |
| 1 | 4 | fast block bolus sequence (u32 LE) |
| 5 | 1 | slow block status |
| 6 | 4 | slow block bolus sequence (u32 LE) |
| 10 | 1 | not known (N6) |
| 11 | 2 | checksum of bytes 0–10 (C5) |

| ID | Fact | Grade | Source |
|---|---|---|---|
| N1 | The 13-byte body above, unencrypted | Seen, date not recorded, V05.00.52 | legacy main: comm/YpsoBolusNotification.kt:12-15, ble/YpsoBleManager.kt:194-195; legacy test: YpsoBolusNotificationTest.kt:11 |
| N2 | Status 1 when a block starts delivering, for example `01edbb000000000000005f4fb3` | Seen, date not recorded, V05.00.52 | legacy test: YpsoBolusNotificationTest.kt:33 |
| N3 | Status 4 when a block stops, for completion and for cancellation alike; a cancelled extended bolus gave `000000000004ecbb00005e543c` | Seen, date not recorded, V05.00.52 | legacy main: comm/YpsoBolusNotification.kt:46-50; legacy test: YpsoBolusNotificationTest.kt:18-20 |
| N4 | Status 3 means cancelled | Reported | sdk main: internal/protocol/YpsoProtocolConstants.kt:164-168; research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:144-148 |
| N5 | The end notification arrives about one second after delivery stops (cancel sent 13:51:28, end announced 13:51:29) | Seen, date not recorded, V05.00.52 | legacy test: YpsoBolusNotificationTest.kt:18; legacy main: bolus/YpsoImmediateBolusController.kt:135-136 |
| N6 | Byte 10 rose by one per notification across the four captures (`0x5d` to `0x60`); its meaning | Unknown (Q21) | legacy test: YpsoBolusNotificationTest.kt:19-20, 33-34 |
| N7 | The sequence a notification names is the sequence of the bolus's history row, which lets a bolus that ends before any status read be matched | Seen 2026-09-24 to 2026-09-28, V05.00.52 | legacy pull request 74 |
| N8 | Whether a bolus given on the pump's own menu also notifies | Unknown (Q22) | no source |

## Settings and basal programs A and B

| ID | Fact | Grade | Source |
|---|---|---|---|
| P1 | Read a setting: write an encrypted GLB of the setting ID to `fcbeb3147bc5` (a counter-bearing write), read `fcbeb3147bc5` back for the selected ID as GLB, then read `fcbeb4147bc5` for the value as an encrypted 8-byte GLB | Seen 2026-09-16, V05.00.52 | legacy: pump/ypsopump/docs/protocol.md:43; legacy main: ble/YpsoWritePolicy.kt:23, ble/YpsoGattPort.kt:83, ble/YpsoBleManager.kt:601-618; legacy issue 14 (2026-09-16, 2026-09-17) |
| P2 | Setting 1 is the active program: 3 for A, 10 for B | Seen 2026-09-16, V05.00.52 | legacy issue 14 (2026-09-16) |
| P3 | Settings 14–37 are program A's hourly rates for 00:00 to 23:00, 38–61 program B's, in centi-units per hour; all 48 matched the pump's screen | Seen 2026-09-16, V05.00.52 | legacy issue 14 (2026-09-16) |
| P4 | Switching program by hand on the pump adds one history entry per switch | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16); legacy issue 14 (2026-09-16) |
| P5 | Writing an hourly rate or setting 1 over BLE was never tried by legacy. Legacy issue 14 has one parenthetical about a status 8 on a configuration write, with no setting, value, date or counter; the maintainer does not recall such a write, so it is not counted as a fact here | Unknown (Q1, Q2, Q3) | legacy issue 14 (2026-09-17, resolution); maintainer, on issue 6 of this repository (2026-12-14) |
| P6 | Write a rate: GLB(ID) to `fcbeb3147bc5`, then GLB(rate in centi-units per hour) to `fcbeb4147bc5`; switch program by writing 3 or 10 to setting 1 | Reported | sdk: YpsoPump_Technical_Documentation_EN:93-95, 1038-1089 |
| P7 | The setting selector was written to 14 and read back as 14 twice; one read of the setting value followed, and the selector then read 14. One setting, one value read. The event selector does advance on a value read (H6) | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository (`setting-selector-advance`); legacy issue 14 (2026-09-17, resolution): a changed-identity witness is used when the selector already holds the requested ID |

## Event history

A history value, `fcbecd3b7bc5`, decrypts to 19 bytes: a 17-byte payload and the checksum. Fields are unsigned
little-endian.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | pump wall-clock seconds since 2000-01-01 00:00:00 |
| 4 | 1 | event type |
| 5 | 2 | value 1 |
| 7 | 2 | value 2 |
| 9 | 2 | value 3 |
| 11 | 4 | event sequence |
| 15 | 2 | ring index at the time of the read |

| ID | Fact | Grade | Source |
|---|---|---|---|
| H1 | The event count is one encrypted 8-byte GLB. The event index and the alarm and system history counts and indexes read as 8-byte GLBs too | Seen 2026-09-15 and 2026-12-14, V05.00.52 | legacy: pump/ypsopump/docs/history.md:5; bench session 2026-12-14, issue 11 of this repository (`history-counts`) |
| H2 | The 17-byte payload layout above, with checksum | Seen 2026-09-15, V05.00.52 | legacy: pump/ypsopump/docs/history.md:5-13; legacy issue 13 (2026-09-15) |
| H3 | A row is selected by writing an encrypted GLB index to `fcbecc3b7bc5`; reading `fcbecc3b7bc5` returns the current index | Seen 2026-09-14, V05.00.52 | legacy main: ble/YpsoWritePolicy.kt:17; legacy issue 12 (2026-09-14) |
| H4 | Index 0 is the newest row; an index moves as new events are appended, so the index is never identity | Seen 2026-09-16, V05.00.52 | legacy: pump/ypsopump/docs/history.md:15; legacy issue 13 (2026-09-16): a new row shifted an older row from index 8 to 10 |
| H5 | The selector is pump state: it keeps its position between reads, and a position left by an earlier, unresolved selector write was still in effect when legacy next tried to read rows. On 2026-12-14 the event selector kept its position across a reconnect three times: 238, 512 and 649, each set by a write in one run, were read back at the start of the next run on a new connection | Seen 2026-09-16 and 2026-12-14, V05.00.52 | legacy issue 13 (2026-09-16): "advances a persistent selector"; legacy issue 14 (2026-09-16): "remained displaced behind an unresolved earlier selector write"; bench session 2026-12-14, issue 11 of this repository (`counter-floor`, `counter-jump`, `counter-reuse`, `tag-flip`) |
| H6 | Reading a value advances the event selector by one, toward older rows | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16); legacy issue 14 (2026-09-16): "cursor 3 became 4" |
| H7 | The event ring holds 3000 rows: the count stayed 3000 when a row was added | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-15, 2026-09-16) |
| H8 | The alarm count read 200 and the system count 600, each with its selector at 0, on 2026-09-14 and again on 2026-12-14 (the event count read 3000 with its selector at 1); whether these are the rings' capacities | Unknown (Q13, Q14) | legacy issue 12 (2026-09-14); bench session 2026-12-14, issue 11 of this repository (`history-counts`) |
| H9 | The sequence is one counter shared by all event families, so consecutive boluses have gaps in their sequences (for example 47873, 47875, 47876 with a Stop at 47877) | Seen 2026-09-15, V05.00.52 | legacy issue 13 (2026-09-15) |
| H10 | The sequence continued across pump reboots (reboot generations 18 to 21) and history was kept | Seen, dates not recorded, V05.00.52 | legacy issue 13 (2026-09-16, resolution) |
| H11 | The timestamp is the pump's wall clock, not UTC: seconds 842796136 are 2026-09-15 14:02:16, the time the pump showed | Seen 2026-09-15, V05.00.52 | legacy test: YpsoPumpLocalTimeTest.kt:35-36; legacy issue 13 (2026-09-15) |
| H12 | The timestamp is seconds since 2000-01-01 UTC, or Unix time | Reported | research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:208-214; sdk: YpsoPump_Technical_Documentation_EN:1173 |
| H13 | Type 2, standard bolus done: value 1 is the delivered amount in centi-units, including a partial amount after a cancel (10.0 U cancelled read 91) | Seen 2026-09-18, V05.00.52 | legacy main: history/YpsoHistoryContract.kt:105-110; legacy issue 7 (2026-09-18) |
| H14 | Type 2 does not say whether the bolus was given on the pump or over BLE | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16) |
| H15 | Type 3, extended bolus done: value 1 delivered centi-units, value 2 elapsed whole minutes, which is the programmed duration when it completes (15) and less when cancelled (0 and 2 for two 0.5 U/15 min cancels, each 0.08 U). The row keeps the start timestamp of the running row it replaced | Seen 2026-09-22, V05.00.52; in daily use | legacy pull request 48; legacy test: YpsoHistoryEntryTest.kt:20; legacy main: history/YpsoHistoryContract.kt:111-116, history/YpsoHistoryIngestion.kt:154-155, 180-183 |
| H16 | Type 18, combination done: value 1 delivered total, value 2 immediate part, value 3 minutes; a cancelled run read value 1 = 40 | Seen 2026-09-18, V05.00.52 | legacy main: history/YpsoHistoryContract.kt:148-152; legacy issue 7 (2026-09-18) |
| H17 | Type 9, temporary basal started: value 1 percent, value 2 requested minutes. The row is written at the start, before status shows it running | Seen 2026-09-15, V05.00.52 | legacy: pump/ypsopump/docs/history.md:35; legacy pull request 314 |
| H18 | When a temporary basal ends, the same row (same sequence, same timestamp, the start time) is rewritten as type 10: value 1 keeps the percent, value 2 becomes the elapsed whole minutes. Expiry leaves the requested minutes; a BLE stop, a menu cancel or a pump Stop leaves fewer, 0 within the first minute | Seen 2026-09-16, V05.00.52 | legacy: pump/ypsopump/docs/history.md:36; legacy issue 13 (2026-09-16): sequence 47881 `150/15` → `150/1` |
| H19 | No type 32 abort row was written for any temporary basal end. Legacy code handles a type 32 row (H28), but none was observed | Seen in daily use, V05.00.52; date not recorded | legacy: pump/ypsopump/docs/history.md:36; legacy main: history/YpsoHistoryContract.kt:433-439 |
| H20 | A pump Stop during a temporary basal first rewrites the temporary basal row, then appends type 14 with value 1 = 3; Run appends type 14 with value 1 = 10 | Seen in daily use, V05.00.52; date not recorded | legacy: pump/ypsopump/docs/history.md:37 |
| H21 | Rejected temporary basal commands (130, 134, 135) add no row | Seen in daily use, V05.00.52; date not recorded | legacy: pump/ypsopump/docs/history.md:38 |
| H22 | A running square bolus row is rewritten in place when the bolus ends | Seen 2026-09-22, V05.00.52 | legacy pull request 48 |
| H23 | Running bolus rows become their finished type in place, keeping sequence and timestamp: 1 → 3, 19 → 2, 17 → 18; a finished row's delivered total can still change | Seen in daily use, V05.00.52 | legacy main: history/YpsoHistoryEntry.kt:61-75 |
| H24 | Types 12 and 13, date and time set, are stamped with the clock they replaced and carry the new setting: type 12 value 1 day, value 2 month, value 3 year − 2000, time of day kept; type 13 values hour, minute, second, date kept | Seen 2026-10-25, firmware not stated | legacy pull request 315; legacy test: YpsoHistoryClockSegmentTest.kt:173-195 |
| H25 | Type 4 priming finished and type 16 rewind finished appear on priming and rewind | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16, resolution) |
| H26 | Type 4 value 1 is the primed amount in centi-units. Legacy classifies it, and its ingestion drops the row without using the amount | Reported | legacy main: history/YpsoHistoryContract.kt:117, history/YpsoHistoryIngestion.kt:207, tbr/YpsoTbrHistoryAccounting.kt:73-76 |
| H27 | Alarm rows use the same 19-byte layout; types 101 battery empty, 103 no cartridge and 104 cartridge empty matched the pump's alarm screen. Type 101 value 1 read 65535 or small numbers of unknown meaning | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16) |
| H28 | The other type numbers: 5, 6, 7, 8, 20–34, alarms 100, 102, 105–108, and 150. Both public implementations agree on them; they may share one Python ancestor. Of these, legacy code acts only on 32, which ends its tracking of a running temporary basal; no type 32 row was ever observed (H19). The running bolus types 1, 17 and 19 are not in this list: they are graded in H23 | Reported | legacy main: history/YpsoHistoryContract.kt:7-17, 104-178, 433-439, 522; sdk main: internal/protocol/YpsoProtocolConstants.kt:51-100 |
| H29 | Type 6, basal program changed: legacy lists it among types paired on the pump, but its rows were never read off the pump; whether its values name A or B | Unknown (Q15) | legacy issue 13 (2026-09-16); legacy test: YpsoHistoryEntryTest.kt:27-30 |
| H30 | Meaning of the values of types 23 (daily total), 29–31 (bolus aborted) and 32 (temporary basal aborted). Legacy code handles type 32 (H28), but no type 32 row was observed (H19) | Unknown (Q16) | legacy issue 13 (2026-09-16); legacy main: history/YpsoHistoryContract.kt:166 |
| H31 | System history rows: their layout | Unknown (Q20) | no source has read one |

## Pump clock, its change rows and DST

| ID | Fact | Grade | Source |
|---|---|---|---|
| K1 | Date, `fcbedc3b7bc5`: decrypts to 4 bytes, year u16 LE, month, day. Time, `fcbedd3b7bc5`: 3 bytes, hour, minute, second. No checksum. Bytes `ea 07 09 10` and `17 35 1c` read 2026-09-16 23:53:28, which matched the phone | Seen 2026-09-16, V05.00.52 | legacy test: YpsoProfileReadbackTest.kt:27-29; legacy main: data/YpsoProfileReadback.kt:18-25; legacy issue 14 (2026-09-16) |
| K2 | Date and time are two reads, so a pair taken around midnight can straddle two days | Reported | legacy main: ble/YpsoBleManager.kt:927 |
| K3 | The pump does not change its clock for DST and follows no time zone; the user sets it by hand. On 2026-10-25 the pump clock stepped back by about 1 h 38 s overnight, the user's manual set | Seen 2026-10-25, firmware not stated | legacy issue 307 (2026-10-27) |
| K4 | Each set writes a date or time change row (H24); one time save added exactly one row | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16); legacy pull request 315 |
| K5 | The clock is set by hand to the minute and drifts: about 40 s off the phone in daily use, and bolus end times about 15 s behind the phone on the bench | Seen 2026-10-28 and 2026-09-18, firmware stated only for the bench | legacy pull request 324; legacy issue 7 (2026-09-18) |
| K6 | The vendor app refuses to connect when the pump and phone clocks differ too much | Reported | legacy issue 307 (2026-10-27) |
| K7 | BLE was unavailable for a while after a forward time save on the pump | Seen 2026-09-16, V05.00.52 | legacy issue 13 (2026-09-16) |
| K8 | Whether the pump accepts a date or time write over BLE; legacy never sent one | Unknown (Q4, Q5) | legacy main: data/YpsoProfileReadback.kt:18-25 (reads only) |
| K9 | Set the clock: date as year u16 LE, month, day, and time as hour, minute, second, each with checksum, encrypted, to the date and time characteristics | Reported | sdk: YpsoPump_Technical_Documentation_EN:1105-1153 |
| K10 | After a sequence reset the pump clock restarts and writes no change row. No sequence reset ever happened in legacy's use | Reported | legacy pull request 315; legacy: pump/ypsopump/docs/history.md:23 |

## Pump reboot and storage mode

| ID | Fact | Grade | Source |
|---|---|---|---|
| R1 | Storage mode (Stop, battery out for five minutes, restart, as the user manual's §7.7 describes) rebooted the pump: the reboot counter went 16 → 17, the read counter restarted at 1, the same key kept working, the pump ran its self-test and asked for date and time | Seen 2026-09-09, V05.00.52 | legacy issue 8 (2026-09-10, three comments) |
| R2 | A cartridge rewind shows the boot screen and self-test but does not change the reboot counter; the read counter continues | Seen 2026-09-09, V05.00.52 | legacy issue 8 (2026-09-10) |
| R3 | Removing the battery for a moment does not reboot the pump: an internal rechargeable supply keeps it running | Reported | legacy issue 8 (2026-09-10): operator's explanation |
| R4 | Reboot generations 18, 19, 20 and 21 followed, each keeping history and sequence continuity | Seen, dates not recorded, V05.00.52 | legacy issue 13 (2026-09-16) |
| R5 | After a reboot the reservoir reads `0xFFFFFFFF` until a cartridge is in (S5). The maintainer ties the reading to a rewind, not to whether a cartridge is in (S18) | Seen 2026-09-09, V05.00.52 | legacy main: comm/commands/StatusCommand.kt:39-41; legacy issue 8 (2026-09-10) |
| R6 | The shared key survives a reboot; the reboot counter only resynchronises counters | Reported | research: docs/02-ble-protocol.md:181-189 |
| R7 | Restarts are near impossible in daily use: internal battery, running all the time | Reported | legacy issue 318 (2026-10-28) |
| R8 | The write counter after a reboot | Unknown (Q6) | see E11 |
| R9 | The reboot counter read 21 in every encrypted response on 2026-12-14, the generation legacy had reached by 2026-09-16 (R4) | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository; legacy issue 13 (2026-09-16) |

## Key lifetime

| ID | Fact | Grade | Source |
|---|---|---|---|
| L1 | Keys last at most 28 days. The maintainer confirms it; the source does not say how the figure was found | Reported | legacy issue 211 (2026-10-09) |
| L2 | A key stopped working in AAPS on 2026-10-08; its age is not recorded | Seen 2026-10-08, firmware not stated | legacy issue 211 (2026-10-09) |
| L3 | Code 140 appeared after prolonged use of one key | Seen, date not recorded, V05.00.52 | legacy main: ble/YpsoPumpLink.kt:883-884 |
| L4 | The 28-day expiry is enforced by the vendor app only; the pump does not check a key's age | Reported | research: docs/03-encryption.md:99-105; research: docs/19-key-lifecycle-pump-rotation.md:38-43 |
| L5 | A key lasts about one hour (82 minutes observed); the pump invalidates it by time, not by pairing with another app | Reported | sdk: YpsoPump_Technical_Documentation_EN:531-542, 1418-1420 |
| L6 | The vendor app records the key's creation time (`sharedKeyDate`); the key extractor's `created_at` holds it | Reported | research: docs/19-key-lifecycle-pump-rotation.md:145; legacy: pump/ypsopump/docs/provisioning.md:38 |
| L7 | How long the pump accepts a key, and what ends it | Unknown (Q10) | the disagreement below |

## Observed timings

Bolus delivery speed is B4, the end notification's delay N5, a temporary basal's appearance in status T8, and
the SDK's waits after the password A11.

| ID | Fact | Grade | Source |
|---|---|---|---|
| O1 | GATT traffic takes about 60 ms per frame | Seen 2026-09-24, firmware not stated | legacy issue 49 (2026-09-24) |
| O2 | A full read of both programs (50 selector writes, 48 hourly values, active program before and after, clock) took about 60–78 s. With the loop disabled, two full reads took 85 s each; while the loop runs, such a read almost never completed, because legacy abandons it whenever another command is queued. Legacy found the per-write time dominated by phone-side keystore work, not the radio. An active-program check took 3.8 s | Seen 2026-09-17 on V05.00.52; 2026-09-24 and 2026-09-27, firmware not stated | legacy issue 14 (2026-09-17); legacy issue 73 (2026-09-27); legacy issue 49 (2026-09-24) |
| O3 | Temporary basal from idle took 5–6 s, a replacement about 9 s with a 1–2 s gap between stop and start; 22 of 24 commands completed in 1–8 s. Most of that time was phone-side commits | Seen 2026-09-24 to 2026-09-28, V05.00.52 | legacy issue 15 (2026-09-28); legacy pull request 74 |
| O4 | In daily use on 2026-10-25, 70 of 184 connection attempts failed, each within 1–4 s, most of them between 00:00 and 03:00 | Seen 2026-10-25, firmware not stated | legacy issue 310 |
| O5 | The pump did not end an idle link within 900 s: after a status read, with no reads or writes for 900 s, the link still read ready. Nothing longer was tried, so how long the pump keeps an idle link, and how it advertises after ending one, are not known (Q9) | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository (`idle-link`) |
| O6 | After the phone closed its GATT client without a disconnect call, the pump was seen advertising 9075 ms later | Seen 2026-12-14, V05.00.52 | bench session 2026-12-14, issue 11 of this repository (`close-without-disconnect`) |
| O7 | With a link ready, Bluetooth was switched off on the phone: no disconnect reached the probe's transport within 10 s, its link state still read ready, and the phone reported the pump's bond as bonded while Bluetooth was off. Carrying the phone out of range was not tried | Seen 2026-12-14, V05.00.52, Android 15 | bench session 2026-12-14, issue 11 of this repository (`drop-watch`) |

## Disagreements between sources

Legacy's position is this document's position. The last column says what a pump has confirmed.

| Topic | Legacy (this document) | Other sources | Confirmed on a pump |
|---|---|---|---|
| Counter byte order | Little-endian u32 + u64 (legacy main: crypto/SessionCrypto.kt:22-23); the SDK agrees (sdk: YpsoPump_Technical_Documentation_EN:193-196) | Big-endian (research: docs/02-ble-protocol.md:48-50; research: docs/03-encryption.md:35-36, 73-74) | Little-endian, 2026-09-08 on V05.00.52 (legacy issue 8), and in daily use |
| Status modes and layout | 18 bytes; mode 3 Stop, 10 running; battery in bars (legacy: pump/ypsopump/docs/protocol.md:45-54) | 6 bytes; mode 0–7; battery in percent (sdk: YpsoPump_Technical_Documentation_EN:874-893; research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:9-17) | Legacy's, 2026-09-08 on V05.00.52, and in daily use. Not checked on V05.02.03 |
| Whether bonding is needed | The phone bonds before connecting (legacy: pump/ypsopump/docs/protocol.md:5); the SDK also bonds when not bonded (sdk main: YpsoPumpManagerImpl.kt:329-342) | Pairing gives no protection and the password needs no passkey (research: docs/01-hardware.md:48; sdk: YpsoPump_Technical_Documentation_EN:156) | Bonded works (A4). Unbonded never tried. Q18 |
| Second value of a finished extended bolus (type 3) | Elapsed whole minutes: the programmed duration on completion, less on a cancel (legacy pull request 48; legacy main: history/YpsoHistoryIngestion.kt:154-155). An earlier legacy comment said "programmed duration" (legacy issue 13, 2026-09-16) | A second amount in centi-units (sdk main: internal/parsing/PumpEventProcessor.kt:187-188; sdk: YpsoPump_Technical_Documentation_EN:1187) | Minutes: 0 and 2 after cancels, 2026-09-22 on V05.00.52 (legacy pull request 48), and in daily use |
| Key lifetime | 28 days at most (legacy issue 211) | No pump limit; the 28 days are a vendor-app limit (research: docs/03-encryption.md:99-105). About one hour, invalidated by the pump (sdk: YpsoPump_Technical_Documentation_EN:531-542) | No rule confirmed. A key stopped on 2026-10-08, age not recorded (legacy issue 211); the SDK author saw a key fail after 82 minutes (sdk: YpsoPump_Technical_Documentation_EN:534). Q10 |
| Meaning of 134 | Temporary basal already running (legacy: pump/ypsopump/docs/protocol.md:22) | Invalid shared key (research: guides/building-a-driver-app.md:420) | Legacy's, 2026-09-23 on V05.00.52 |
| Meaning of 138 | No position. Legacy quotes the vendor app's enum, decrypt error (legacy issue 14, 2026-09-16) | Counter mismatch (research: docs/19-key-lifecycle-pump-rotation.md:117) against unrecognised format or length (sdk: YpsoPump_Technical_Documentation_EN:1394) | Once, 2026-12-14 on V05.00.52: a write with a damaged tag, the next counter and the usual length returned 138 and was not applied (X9). That case fits the vendor app's name; whether a counter mismatch or a wrong length also returns 138 was not tried |
| Meaning of 139 | Write counter below the pump's floor (legacy: pump/ypsopump/docs/protocol.md:24); research agrees (research: docs/03-encryption.md:216) | Resource busy or write timeout (sdk: YpsoPump_Technical_Documentation_EN:1395) | Legacy's, in daily use. On 2026-12-14 a write at counter 1 and a write reusing the last accepted counter each returned 139 and were not applied (E14, E10). Whether 139 always means no effect is open (X13) |
| Temporary basal range | 0–500 % in 1 % steps, 15–1440 min in 1-min steps (legacy: pump/ypsopump/docs/protocol.md:29) | 0–200 %, multiples of 15 min (sdk: YpsoPump_Technical_Documentation_EN:1009-1011) | Legacy's, 2026-09-23 on V05.00.52 |
| Bolus maximum | 30 U, the vendor app's input limit, which legacy adopted (legacy issue 7, 2026-09-18) | 25 U (sdk main: internal/ble/YpsoBleManager.kt:706) | Neither: the pump's own limit was never tested. Q24 |
| Notification status for a cancel | 4, the same as completion (legacy main: comm/YpsoBolusNotification.kt:46-50) | 3 (sdk main: internal/protocol/YpsoProtocolConstants.kt:167; research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:147) | 4 after a cancel on V05.00.52, date not recorded. Q21 |
| Notification trailer | Bytes 10–12 not used (legacy main: comm/YpsoBolusNotification.kt:15) | Checksum in the last 2 bytes (sdk main: internal/protocol/YpsoProtocolConstants.kt:153-155) | Checksum, by computation over captured bytes (C5) |
| History timestamp | Pump wall clock since 2000-01-01 (legacy: pump/ypsopump/docs/history.md:9) | UTC since 2000-01-01 (research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:208-214); Unix time (sdk: YpsoPump_Technical_Documentation_EN:1173) | Legacy's, 2026-09-15 on V05.00.52, and in daily use |
| History type table | Legacy's types (H13–H28), which match the SDK code (sdk main: internal/protocol/YpsoProtocolConstants.kt:51-100) | The SDK's own document: 8 = temporary basal started, 14 = date/time set, 102 = occlusion (sdk: YpsoPump_Technical_Documentation_EN:1181-1198) | Legacy's: 9 starts a temporary basal and 14 marks Stop and Run, on V05.00.52 |
| Date and time checksum | Reads carry none (legacy main: data/YpsoProfileReadback.kt:18-19) | 4 or 3 bytes plus checksum (sdk: YpsoPump_Technical_Documentation_EN:85-86) | Legacy's for reads, 2026-09-16 on V05.00.52. Writes never tried. Q4 |
| Read flow | Plain characteristic read, frames 2..n from extended read (legacy: pump/ypsopump/docs/protocol.md:58) | Write a request, answer by notification (research: docs/02-ble-protocol.md:133-147) | Legacy's, in daily use |
| Advertised name | `YpsoPump_` + 8-digit serial (legacy pull request 281) | `mylife YpsoPump XXXXXX` (research: docs/02-ble-protocol.md:9) | Legacy's, in Android's settings, date not recorded |
| Nonce position | Appended (legacy main: crypto/SessionCrypto.kt:30); research's text agrees (research: docs/03-encryption.md:24-30) | Prepended, in research's own example code (research: docs/03-encryption.md:197-200) | Appended, in daily use |
| Reused write counter | No position. Legacy's bench first recorded it as accepted (legacy issue 12, 2026-09-14), then judged that result confounded (legacy issue 14, 2026-09-16) | Research and SDK: the counter must increase with every write (research: docs/19-key-lifecycle-pump-rotation.md:163) | Research's and the SDK's, once: on 2026-12-14 on V05.00.52 a reuse of the counter accepted just before returned 139 and was not applied (E10) |

## Open bench questions

Each question is answered by one observation on a bench pump connected to no one. Record the date, firmware and
counter values with each answer. An answered question keeps its number and names the fact that holds its answer; a
question that is not asked keeps its number and says why. A question is asked only if its answer changes what the
plan (issue 6 of this repository) builds.

- **To ask on a bench:** 1, 2 and 3 (issue 19), 4 and 5 (issue 20), and 15 (issue 15). The probe's `program-switch`
  step reads the newest history rows after its switch over BLE, so one run can answer 3 and show the row a switch
  writes; question 15 asks about a switch on the pump's menu.
- **Waiting for a later stage:** 16 (issue 21), 26 (issue 14).
- Every other question is answered or not asked.

1. Only on a bench pump connected to no one, because the pump delivers if it accepts this: does a write of one hourly rate to the inactive program (setting 38 while A is active) return 0 on its final frame,
   and which code does it return if not?
2. After that write returns 0, does reading setting 38 back return the written value?
3. Only on a bench pump connected to no one, because the pump delivers if it accepts this: does writing 10 to setting 1 while A is active make the pump's screen show program B?
4. Does a date write to `fcbedc3b7bc5` change the date on the pump's screen, and which type 12 row does it add?
5. Does a time write to `fcbedd3b7bc5` change the time on the pump's screen, and which type 13 row does it add?
6. Right after a storage-mode reboot, is a selector write with write counter 1 accepted (read-back equals the request,
   and differs from where the selector's auto-advance would put it)?
   Not asked: after a reboot the driver re-establishes the floor with a non-therapy write (issue 6, rule 3; issue 13),
   and a search from 0 finds it whether or not the reboot reset it (E8), as legacy's did (legacy main:
   crypto/PumpSession.kt:588-596, 647-650). This narrows question 3 of issue 11.
7. Is a selector write whose counter is 1000 above the last accepted one accepted?
   Answered 2026-12-14, V05.00.52, reboot 21, write counters 16386 and 17386: yes, once. Known before the bench from
   legacy's daily use, which relies on it. See E8.
8. Does a selector write that reuses the last accepted counter, to an index at least 10 away from the current one,
   return 139 and leave the selector where it was?
   Answered 2026-12-14, V05.00.52, reboot 21, write counter 17387: yes, once. See E10; X13 stays open.
9. With the link idle and no reads, how many seconds pass before the pump disconnects, and does it advertise again
   within 10 s of the disconnect?
   Partly answered 2026-12-14, V05.00.52, reboot 21: no disconnect within 900 s, nothing longer tried, so the
   advertising half was not observed. See O5.
   Not asked further: no stage uses the number; the driver handles a dropped link whenever it comes (issue 13).
10. On a key made fresh by the vendor app, how many hours pass before the first 140?
    Not asked: the driver handles 140 whenever it comes (issue 13), and the expiry reminder of issue 21 never changes
    dosing. One key's life does not fit a bench session.
11. After a new key exchange, is the read counter of the first response under the new key lower than the last one under
    the old key?
    Not asked: no stage depends on it. A new key can start with no read floor and take it from its first
    authenticated response, as legacy's did (legacy main: crypto/PumpSession.kt:333-344, 560-567), which works either
    way.
12. After reading setting 14's value once, does a read of `fcbeb3147bc5` still return 14?
    Answered 2026-12-14, V05.00.52, reboot 21, write counter 17388: yes, once. See P7.
13. After an alarm while the alarm count reads 200, does the count still read 200?
    On 2026-12-14 the count read 200; no count was read after an alarm. See H8.
    Not asked: no stage uses the alarm ring's capacity. Issue 21's alarms are low and empty reservoir, low battery and
    Stop, which system status reports (S1, S2), and occlusion only if its report has been seen; H27 holds the alarm
    row layout.
14. After an event that writes a system row while the system count reads 600, does the count still read 600?
    On 2026-12-14 the count read 600; no count was read after a system event. See H8.
    Not asked: no stage reads system history.
15. Only on a bench pump connected to no one, because the pump delivers if it accepts this: after switching from A to B on the pump, what are the type and values of the newest event row?
16. On a day whose total the pump shows, what are the values of that day's type 23 row?
    Waits for issue 21, which builds daily totals only if this is answered; otherwise the driver reports none, as
    legacy's did (legacy main: YpsoPumpPlugin.kt:444).
17. Only on a bench pump connected to no one, because the pump delivers if it accepts this: after a temporary basal is cancelled from the pump's menu, is a type 32 row added?
    Answered 2026-09-16, V05.00.52, by legacy: no; the cancel rewrites the temporary basal row as type 10. See
    H18 and H19.
18. With the phone's bond to the pump removed, does a password write followed by an encrypted status read succeed?
    Not asked: the driver bonds before it connects (issue 13), as legacy did (A4).
19. Does a read of `00002a25-0000-1000-8000-00805f9b34fb` succeed, and what does it return?
    Not asked: the serial comes from the advertised name and the address rule (G25, G28); no stage reads the Device
    Information service.
20. What length are the decrypted bodies of the system history value, and does a checksum validate them?
    Not asked: no stage reads system history.
21. Only on a bench pump connected to no one, because the pump delivers if it accepts this: does any notification carry status 3, for example after a bolus is cancelled from the pump's menu, and what does
    byte 10 of each notification hold?
    Not asked: the driver takes a bolus's delivered amount from its history row whatever the notification says (issue
    17); legacy treated 3 and 4 alike as an end and ignored byte 10 (legacy main: comm/YpsoBolusNotification.kt:12-15,
    46-51).
22. Only on a bench pump connected to no one, because the pump delivers if it accepts this: does a bolus started from the pump's menu send a bolus notification?
    Not asked: a bolus given on the pump is imported from history (issue 14), and issue 17 binds an attempt to a
    sequence shown with the requested amount, which a notification does not carry (N1), and allows for a bolus given
    on the pump in the same seconds.
23. Only on a bench pump connected to no one, because the pump delivers if it accepts this: what code does a square bolus of 0.5 U over 14 minutes return, and what does one over 1441 minutes return?
    Not asked: the driver sends only 15 minutes to 12 hours in 15-minute steps (issue 18), which are accepted (B7).
24. Only on a bench pump connected to no one, because the pump delivers if it accepts this: what code does a 30.1 U standard bolus return?
    Not asked: the driver never sends more than 30 U (issue 17), the vendor app's limit, which legacy adopted
    (B9).
25. If a read of `fcbeb3147bc5` is made between frame 1 and frame 2 of a multi-frame status read, does the status
    read's reassembled message still decrypt?
    Answered 2026-12-14, V05.00.52, reboot 21, read counters 55480 to 55483: no, once. See F5.
26. After a storage-mode reboot, what date and time does the pump show before the user sets it, and does setting it
    add a type 12 or 13 row?
    Waits for issue 14: if setting the clock after a reboot adds no change row, rows written before the reboot and not
    yet read cannot be placed in time. It needs a storage-mode reboot, which daily use almost never brings (R7).
27. What code does an encrypted selector write with one byte of its tag flipped return on its final frame?
    Answered 2026-12-14, V05.00.52, reboot 21, write counter 17389: 138, once. See X9.
