# YpsoPump protocol facts

What is known about the YpsoPump's BLE protocol and behaviour, for the AAPS+ YpsoPump driver and its emulator. Each
fact has an ID, a grade and its sources. What only a pump can still answer is under
[Bench questions](#bench-questions).

## Reading a fact

Each fact is a statement, then a line with its grade in italics and its sources.

- **Seen**: observed on the pump. Everything seen comes from one pump on firmware V05.00.52, master and supervisor
  alike, unless the fact says *firmware not stated*. Legacy used one phone, a Samsung SM-S918B.
    - **Seen** with a date: on legacy's bench, the pump connected to no one, or in legacy's daily use, on that date.
    - **Seen in daily use**: legacy's final code sends it to the pump or parses it from the pump on a path that its
      months of daily therapy exercised. That use is the evidence.
    - **Seen 2026-12-14**: this repository's bench session (issue 11): reboot counter 21, the bench probe built from
      `ed5274d708`, a phone on Android 15 (API 35), 12 runs, no delivery command. Each of its results was seen once.
- **Reported**: stated by a source, never seen on this pump: the maintainer, the research notes, the SDK, or legacy
  code on a path never exercised.
- **Unknown**: no source answers it. Only the unknowns that have a bench question are planned to be measured.

Weight of sources: legacy ran the maintainer's therapy for months and is the most reliable. The maintainer's
statements about how the pump behaves are authoritative. The research notes come from static analysis of the vendor
apps and never ran against a pump; the SDK was verified on firmware V05.02.03. Both lose where they disagree with
legacy, and the disagreement is recorded in the fact it concerns. A legacy workaround is evidence of what the pump did,
not a recommendation.

Identifiers here describe a format, never a pump: no serial number, Bluetooth address, key, access password, salt
value or therapy value of the maintainer appears in this document.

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

- "Legacy issue N" and "legacy pull request N" are those of `Baz00k/AndroidAPS`, with the date of the comment that
  holds the fact.
- "bench (`step`)" is the session of 2026-12-14 in issue 11 of this repository, with the probe step that gave the
  fact.
- "SDK doc" is `sdk: YpsoPump_Technical_Documentation_EN`.
- Legacy's test fixtures that carry real pump bytes were re-encrypted under a public test key by the legacy author;
  the decrypted bodies are the pump's own (legacy issue 6, 2026-09-08).

## GATT services and characteristics

All pump characteristics except the standard ones share the prefix `669a0c20-0008-969e-e211-`; the facts give the
suffix.

- **G1** `fcbeb2147bc5`: access password, written unencrypted.
  *Seen 2026-09-08.* legacy main: ble/YpsoWritePolicy.kt:16, ble/YpsoPumpLink.kt:485-486; legacy issue 6 (2026-09-08)
- **G2** `fcbeb0147bc5` master and `fcbeb1147bc5` supervisor software version: 10 bytes, ASCII `Vxx.yy.zz` and one
  NUL; both read `V05.00.52`.
  *Seen 2026-09-08 and 2026-12-14.* legacy main: ble/YpsoBleManager.kt:325-326, data/YpsoFirmwareVersion.kt:21-26;
  legacy issue 6 (2026-09-08); bench (`session`)
- **G3** `fcbee08b7bc5`: control service version, reads ASCII `1.3` and NUL.
  *Seen 2026-09-08 and 2026-12-14.* legacy main: ble/YpsoGattPort.kt:89, ble/YpsoBleManager.kt:129; legacy issue 6
  (2026-09-08); bench (`session`)
- **G4** `fcbee43b7bc5`: history service version, reads `1.4` and NUL.
  *Seen 2026-09-15 and 2026-12-14.* legacy main: ble/YpsoBleManager.kt:329; legacy issue 13 (2026-09-15); bench
  (`session`)
- **G5** `fcbee23b7bc5` base and `fcbee33b7bc5` settings service version, read on each connection: base `1.1` and
  NUL, settings `1.7` and NUL.
  *Seen in daily use; values seen 2026-12-14.* legacy main: ble/YpsoBleManager.kt:321-330, 341-345; bench (`session`)
- **G6** `fcbee48b7bc5`: system status, encrypted read.
  *Seen 2026-09-08.* legacy main: ble/YpsoGattPort.kt:81, ble/YpsoBleManager.kt:1369-1371; legacy test:
  CapturedStatusProtocolTest.kt:12, 24
- **G7** `fcbee28b7bc5`: bolus status, encrypted read.
  *Seen 2026-09-18.* legacy main: ble/YpsoGattPort.kt:88, ble/YpsoBleManager.kt:1215-1221; legacy issue 7
  (2026-09-18)
- **G8** `fcbee18b7bc5`: bolus start and stop, encrypted write.
  *Seen 2026-09-18.* legacy main: ble/YpsoWritePolicy.kt:25, comm/commands/BolusCommand.kt:10-11,
  crypto/PumpSession.kt:813; legacy issue 7 (2026-09-18)
- **G9** `fcbee38b7bc5`: temporary basal start and stop, encrypted write.
  *Seen 2026-09-23.* legacy: pump/ypsopump/docs/protocol.md:29
- **G10** `fcbee58b7bc5`: bolus notification; notify, unencrypted. Enabled by writing `01 00` to descriptor
  `00002902-0000-1000-8000-00805f9b34fb`.
  *Seen, date not recorded.* legacy main: ble/YpsoWritePolicy.kt:24, 27, ble/YpsoPumpLink.kt:615,
  ble/YpsoBleManager.kt:194-195; legacy test: YpsoBolusNotificationTest.kt:11
- **G11** `fcbeb3147bc5` setting ID (selector) and `fcbeb4147bc5` setting value.
  *Seen 2026-09-16.* legacy main: ble/YpsoGattPort.kt:83, ble/YpsoWritePolicy.kt:23; legacy issue 14 (2026-09-16)
- **G12** `fcbedc3b7bc5` system date and `fcbedd3b7bc5` system time, encrypted reads.
  *Seen 2026-09-16.* legacy main: ble/YpsoGattPort.kt:84-85; legacy issue 14 (2026-09-16)
- **G13** Event history: `fcbecb3b7bc5` count, `fcbecc3b7bc5` index, `fcbecd3b7bc5` value.
  *Seen 2026-09-15.* legacy main: ble/YpsoGattPort.kt:86-87, ble/YpsoWritePolicy.kt:17; legacy issue 13 (2026-09-15)
- **G14** Alarm history: `fcbec83b7bc5` count, `fcbec93b7bc5` index; legacy read alarm rows.
  *Seen 2026-09-14 and 2026-09-16.* legacy main: ble/YpsoWritePolicy.kt:18-19; legacy issue 12 (2026-09-14); legacy
  issue 13 (2026-09-16)
- **G15** Alarm history value: `fcbeca3b7bc5`.
  *Reported.* SDK doc:104; research: ypsopump-test/app/src/main/java/com/ypsopump/test/ble/YpsoPumpUuids.kt:61
- **G16** System history: count `86a5a431-d442-2c8d-304b-19ee355571fc`, index `381ddce9-e934-b4ae-e345-eb87283db426`.
  *Seen 2026-09-14.* legacy main: ble/YpsoWritePolicy.kt:20-21; legacy issue 12 (2026-09-14)
- **G17** System history value: `ae3022af-2ec8-bf88-e64c-da68c9a3891a`.
  *Reported.* research: ypsopump-test/app/src/main/java/com/ypsopump/test/ble/YpsoPumpUuids.kt:67
- **G18** `fcff000000ff`: extended read, frames 2..n of every multi-frame read (F3).
  *Seen 2026-09-08.* legacy main: ble/YpsoGattPort.kt:82, ble/YpsoPumpLink.kt:818
- **G19** System status, bolus status and control version sit in service `fb349b5f-8000-0080-0010-0000feda0000`;
  extended read in `fb349b5f-8000-0080-0010-0000feda0002`.
  *Seen 2026-09-08.* legacy main: ble/YpsoGattPort.kt:78-79, 92-96; legacy issue 6 (2026-09-08)
- **G20** Which service holds each of the other characteristics.
  *Unknown.* legacy issue 12 (2026-09-12): no trustworthy per-selector service map; legacy main: ble/YpsoGattPort.kt:91
- **G21** The SDK names `feda0000` "Security", `feda0002` "Write" and `fcbee08b7bc5` "Security Status".
  *Reported.* SDK doc:73-74, 92
- **G22** `fcff0000000a` (the pump's public key and challenge, 64 bytes) and `fcff0000000b` (key exchange write)
  serve the key exchange, which the driver does not do.
  *Reported.* SDK doc:96-97; research: docs/02-ble-protocol.md:17-18
- **G23** System status and bolus status also notify.
  *Reported.* SDK doc:88, 90
- **G24** Device Information service `0000180a-…` with serial `00002a25-…`: whether this pump exposes a usable serial
  there. Legacy recorded the serial as unavailable.
  *Unknown.* legacy main: ble/YpsoBleManager.kt:322; legacy issue 6 (2026-09-08); legacy issue 8 (2026-09-10)
- **G25** Advertised name: `YpsoPump_` followed by the 8-digit serial, as Android's Bluetooth settings show it. The
  research notes give `mylife YpsoPump XXXXXX` instead (G26).
  *Seen, date not recorded, firmware not stated.* legacy pull request 281; legacy main: ble/YpsoPumpScanner.kt:146
- **G26** Advertised name `mylife YpsoPump XXXXXX`, six characters derived from the serial. Contradicted by G25.
  *Reported.* research: docs/02-ble-protocol.md:9
- **G27** Advertised scan-filter service `669a0c20-0008-969e-e211-ffffffffffff`.
  *Reported.* research: docs/02-ble-protocol.md:15
- **G28** Serial: 8 decimal digits starting with `10`. Bluetooth address: fixed prefix `EC:2A:F0`, then
  (serial − 10,000,000) as three octets, most significant first. The legacy pump's serial and address follow this
  rule.
  *Seen 2026-09-17.* legacy main: provisioning/YpsoSessionDocument.kt:224, 229-238; legacy issue 14 (2026-09-17,
  hardware evidence); SDK doc:392-399

## Access password, bonding and session key

Three separate checks: the Android Bluetooth bond, the access password written after connecting, and the 32-byte
session key that authenticates every encrypted message.

- **A1** The access password is MD5 over the 6 address octets in display order followed by a fixed 10-byte protocol
  salt; its 16 bytes are written unencrypted to `fcbeb2147bc5`.
  *Seen 2026-09-08.* legacy main: ble/YpsoAuthentication.kt:21-28 (salt at :7-20), ble/YpsoPumpLink.kt:485-486; SDK
  doc:122-131
- **A2** The password needs no PIN or passkey.
  *Reported.* SDK doc:156
- **A3** After another vendor-app instance replaced the key, the pump still sent complete responses, which neither
  AAPS nor an independent decryption could authenticate under the old key.
  *Seen 2026-09-09.* legacy issue 8 (2026-09-10, resolution)
- **A4** With the phone bonded, connection, password and encrypted reads and writes work. Legacy never connected
  without a bond (its own rule), so this says nothing about an unbonded phone. The SDK also bonds when not bonded.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:5, 17; legacy issue 228; sdk main:
  YpsoPumpManagerImpl.kt:329-342
- **A5** Whether the pump accepts connection, password and encrypted reads from a phone that is not bonded. The
  research notes say pairing gives no protection.
  *Unknown.* legacy issue 228; research: docs/01-hardware.md:48
- **A6** Android dropped the bond after `HCI_ERR_KEY_MISSING`; pairing again restored Bluetooth encryption, password
  authentication, encrypted status and commands.
  *Seen 2026-10-11, firmware not stated.* legacy issue 228; legacy issue 229
- **A7** Pairing raises Android's confirmation and passkey prompt. Samsung's settings list hid the unpaired pump until
  the developer option to show unsupported LE devices was on.
  *Seen 2026-10-11, firmware not stated.* legacy issue 229; legacy pull request 281
- **A8** The session key is 32 bytes: an X25519 exchange with the pump's factory public key, passed through
  HChaCha20. The vendor app and its backend perform the exchange.
  *Reported.* research: docs/03-encryption.md:79-88, 95-96; SDK doc:181-186, 320-345
- **A9** A key exchange by another app on the same pump invalidates the previous key.
  *Seen 2026-09-09.* legacy issue 8 (2026-09-10, resolution)
- **A10** Only one device should use a key for encrypted traffic at a time.
  *Reported.* legacy: pump/ypsopump/docs/provisioning.md:12; research: docs/19-key-lifecycle-pump-rotation.md:165
- **A11** The SDK waits 300 ms after the password before encrypted reads and 500 ms before writes.
  *Reported.* sdk main: YpsoPumpManagerImpl.kt:414, 783

## Framing and the shared extended-read characteristic

- **F1** A frame is at most 20 bytes: one header byte and up to 19 payload bytes. The header's high nibble is the
  1-based frame number, the low nibble the total frame count.
  *Seen in daily use.* legacy main: comm/YpsoFraming.kt:6-12; legacy test: YpsoFramingTest.kt:12-27
- **F2** Every frame but the last is exactly 20 bytes; a captured 6-frame read has headers `0x16` to `0x66` and a
  2-byte last frame.
  *Seen in daily use.* legacy test: YpsoFramingTest.kt:15-22
- **F3** A multi-frame read takes frame 1 from the named characteristic and frames 2..n from `fcff000000ff`.
  *Seen 2026-09-08.* legacy main: ble/YpsoPumpLink.kt:818; SDK doc:633-636
- **F4** Reads are plain GATT reads of the characteristic, with no request write and no notification. The research
  notes describe a request write answered by notification instead.
  *Seen 2026-09-08, and in daily use.* legacy: pump/ypsopump/docs/protocol.md:58; legacy main:
  ble/YpsoBleManager.kt:384-390; research: docs/02-ble-protocol.md:133-147
- **F5** All characteristics share the extended-read characteristic, so two overlapping multi-frame reads corrupt
  each other. Seen once: frame 1 of a system status read, then frame 1 of a setting selector read, then three
  extended reads. Those frames completed the selector read, which decrypted; the status read reassembled from the
  same frames did not authenticate. The next status read, uninterrupted, decrypted. Legacy states the shared cursor
  in a code comment and allows one multi-frame read at a time.
  *Seen 2026-12-14.* bench (`extended-read-interleave`); legacy main: ble/YpsoPumpLink.kt:750-753
- **F6** A write is split into frames the same way and written frame by frame to the command characteristic, each
  frame after the previous write callback.
  *Seen 2026-09-14.* legacy issue 12 (2026-09-14); SDK doc:656-674
- **F7** An encrypted message is plaintext + 12-byte counter tail + 16-byte tag + 24-byte nonce. A selector write
  (8-byte GLB) is 4 frames, a status read 4, a bolus status read 6. Reads of the event, alarm and system history
  counts and indexes and of the setting selector are 4 frames, the last of 4 bytes.
  *Seen 2026-09-14 and 2026-12-14.* legacy main: crypto/SessionCrypto.kt:20-46, comm/YpsoGlb.kt:10; legacy issue 12
  (2026-09-14): "four fragment callbacks"; legacy test: CapturedStatusProtocolTest.kt:17-20, 39-43; bench
  (`history-counts`, `setting-selector-advance`)
- **F8** A header whose total nibble is 0 has never been seen.
  *Unknown.* legacy test: YpsoFramingTest.kt:62-65; legacy issue 6 (2026-09-08)
- **F9** The SDK reads a total of 0 as 1 frame.
  *Reported.* SDK doc:627-629
- **F10** Status 141 means a fragmentation (reassembly) error.
  *Reported.* research: docs/02-ble-protocol.md:169; legacy issue 14 (2026-09-16), quoting the vendor app's error
  enum

## Checksum and safe variables

- **C1** Checksum: zero-pad the input to a multiple of 4 and reverse each 4-byte block; run CRC-32 over that with
  polynomial `0x04C11DB7`, initial value `0xFFFFFFFF`, MSB first, no final XOR; append the low 16 bits
  little-endian.
  *Seen 2026-09-08.* legacy main: comm/YpsoCrc.kt:6-9, 16-52; legacy test: CapturedStatusProtocolTest.kt:25-26 (real
  bodies validate)
- **C2** The checksum sits inside the plaintext, before the counter tail, on system status, bolus status and history
  values (responses) and on the bolus command (request).
  *Seen 2026-09-18.* legacy test: CapturedStatusProtocolTest.kt:25, 63; legacy: pump/ypsopump/docs/history.md:5;
  legacy main: ble/YpsoBleManager.kt:1301; legacy issue 7 (2026-09-18)
- **C3** No checksum on the temporary basal command, selector writes, setting values, history counts, or date and
  time reads.
  *Seen 2026-09-16.* legacy main: comm/commands/TbrCommand.kt:9, data/YpsoProfileReadback.kt:18-19,
  ble/YpsoBleManager.kt:558-561, 590, 601, 828
- **C4** Date and time carry a checksum. For reads this contradicts C3; writes were never tried.
  *Reported.* SDK doc:85-86, 753
- **C5** The bolus notification's last 2 bytes are the checksum (C1) of its first 11 bytes. Legacy's code treats
  bytes 10 to 12 as unused; the SDK names a checksum in the last 2 bytes. No source states the 11-byte range: it
  comes from this document's computation of C1 over the four captured notifications cited.
  *Seen, date not recorded.* legacy test: YpsoBolusNotificationTest.kt:19-20, 33-34; legacy main:
  comm/YpsoBolusNotification.kt:15; sdk main: internal/protocol/YpsoProtocolConstants.kt:153-155
- **C6** GLB safe variable: the value as u32 little-endian, then its bitwise complement as u32 little-endian, 8
  bytes.
  *Seen 2026-09-16.* legacy main: comm/YpsoGlb.kt:6; legacy issue 14 (2026-09-16): "exact 8-byte GLB"

## Encrypted envelope and counters

- **E1** Cipher: XChaCha20-Poly1305 (IETF), no associated data, 16-byte tag, random 24-byte nonce appended after
  ciphertext and tag. Research's text agrees on the nonce position; its example code prepends it.
  *Seen 2026-09-08, and in daily use.* legacy main: crypto/SessionCrypto.kt:20-46, 30; legacy test:
  CapturedStatusProtocolTest.kt:24; research: docs/03-encryption.md:24-30, 197-200
- **E2** The last 12 plaintext bytes are the counter tail: reboot counter u32, then counter u64, both little-endian.
  In a response the u64 is the pump's read counter, in a write the app's write counter. The SDK agrees; the research
  notes say big-endian.
  *Seen 2026-09-08, and in daily use.* legacy main: crypto/SessionCrypto.kt:22-23, 44-45, crypto/PumpSession.kt:813;
  legacy: pump/ypsopump/docs/protocol.md:7; legacy issue 8 (2026-09-04, reference note): "Target captures
  established little-endian counters"; SDK doc:193-196; research: docs/02-ble-protocol.md:48-50,
  docs/03-encryption.md:35-36, 73-74
- **E3** Every encrypted response carries the counter tail.
  *Seen 2026-09-08.* legacy: pump/ypsopump/docs/protocol.md:7
- **E4** The read counter rises with each encrypted response within one reboot generation, across connections. On
  2026-12-14 each printed read counter was one above the one before, over 12 connections in 22 minutes, one of them
  held idle for 900 s; two interleaved reads went unprinted.
  *Seen 2026-09-08 and 2026-12-14.* legacy issue 8 (2026-09-08); bench
- **E5** Whether a new key restarts the read counter. After a new key the first response read 173 in reboot
  generation 17, which had started at 1 that morning.
  *Unknown.* legacy issue 8 (2026-09-10)
- **E6** The pump accepted the next write counter (last accepted + 1) and one skipped counter (+ 2) on selector
  writes. On 2026-12-14 the next counter was accepted and applied three times.
  *Seen 2026-09-14 and 2026-12-14.* legacy issue 12 (2026-09-14); legacy pull request 31; bench (`counter-jump`,
  `counter-reuse`, `setting-selector-advance`)
- **E7** The pump accepted a jump of the write counter to 4096 from an unknown floor of at least 36.
  *Seen 2026-09-16.* legacy issue 14 (2026-09-16)
- **E8** The pump accepts a write counter far above the last accepted one. Legacy's final code relies on it: the
  pump "accepts any counter above its last accepted value". With no known floor, as with every new key, it starts
  at 0 and doubles its step after each 139, so it can land as far above the last accepted counter as the floor's own
  value. On 2026-12-14 an event selector write 1000 above the last accepted counter returned 0 on every frame and
  the selector read back at the requested index. No source records a limit on the jump, and no larger jump from a
  known last accepted counter was tried.
  *Seen 2026-12-14; legacy's daily-use code depends on it.* legacy main: crypto/PumpSession.kt:333-344 (a new key
  starts with no write floor), 621-623, 647-650, 758-776, 932-935; bench (`counter-jump`); legacy issue 14
  (2026-09-16): "this does not prove acceptance of every possible gap"
- **E9** After legacy established write floor 6 (2026-09-14), a selector write with counter 36 returned 139
  (2026-09-16): the floor had moved past 36 between those dates. Legacy records that "the exact prior pump counter
  and cause of its advancement remain unknown".
  *Seen 2026-09-14 and 2026-09-16.* legacy issue 12 (2026-09-14): "floor established at 6"; legacy issue 14
  (2026-09-16): "counter 36 still returned peripheral `139`"
- **E10** A reused write counter was rejected, once. An event selector write at a counter accepted and applied moments
  before was sent again to an index 137 away: frames 1 to 3 returned 0, the final frame 139, and the selector read
  back where it was, read twice before and once after with no value read in between (H6). Earlier, legacy saw a
  reused counter's selector read back as requested with 139 on the final frame, then judged that read-back
  confounded by the auto-advance. The research notes and the SDK say the counter must rise with every write.
  *Seen 2026-12-14.* bench (`counter-reuse`); legacy issue 12 (2026-09-14); legacy issue 14 (2026-09-16); research:
  docs/19-key-lifecycle-pump-rotation.md:163
- **E11** Whether a reboot resets the write counter floor. In reboot generation 21 the pump accepted write counters 3
  to 6.
  *Unknown.* legacy issue 8 (2026-09-10): "Write reset semantics remain unmeasured"; legacy issue 12 (2026-09-14)
- **E12** Apps reset their write counter to 0 when the reboot counter changes, and must decrypt one response before
  the first write.
  *Reported.* research: docs/19-key-lifecycle-pump-rotation.md:90-111; SDK doc:285-297
- **E13** Encrypted: system status, bolus status, bolus and temporary basal commands, setting ID and value, date,
  time, history count, index and value. Unencrypted: access password, version strings, bolus notification.
  *Seen 2026-09-16.* legacy main: ble/YpsoBleManager.kt:341-365, 550-561, 590, 601, 828, 920-923, 1215-1221,
  1369-1371, 195, crypto/PumpSession.kt:813, ble/YpsoPumpLink.kt:485-486
- **E14** In reboot generation 21 an event selector write at counter 1 returned 139 on its final frame and the
  selector read back where it was; a write at 16385 that followed returned 0 on every frame and the selector read
  back at the requested index. The last counter accepted before them is not known.
  *Seen 2026-12-14.* bench (`counter-floor`)

## Status codes

The pump reports a command's result as the GATT status of the write callback for the final frame of an encrypted
write; frames before it return 0. In every observed rejection the pump state and the event history were unchanged
(*Seen 2026-09-23*, legacy: pump/ypsopump/docs/protocol.md:17).

- **X1** 0: accepted at the transport. It does not prove the command took effect.
  *Seen 2026-09-14.* legacy issue 12 (2026-09-14)
- **X2** 130 `0x82`: temporary basal out of range (percent 510, duration 1–14 or 1455 minutes); no effect.
  *Seen 2026-09-23.* legacy: pump/ypsopump/docs/protocol.md:21
- **X3** 130 `0x82`: a standard bolus with its total also written into the combination field. The vendor app names
  130 `APPERR_VALUE_INVALID`.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18)
- **X4** 131 `0x83`: returned as an ATT error on a setting value read. The vendor app names it `APPERR_INVALID_ID`.
  *Seen 2026-09-16.* legacy issue 14 (2026-09-16)
- **X5** 133 `0x85`: connection attempts failed with it before authentication; Android's generic GATT error.
  *Seen 2026-09-16.* legacy issue 14 (2026-09-16); SDK doc:1393
- **X6** 134 `0x86`: temporary basal start while one is running; the new one does not start. The research notes call
  134 an invalid shared key.
  *Seen 2026-09-23.* legacy: pump/ypsopump/docs/protocol.md:22; research: guides/building-a-driver-app.md:420
- **X7** 135 `0x87`: temporary basal start while the pump is in Stop; it does not start.
  *Seen 2026-09-23.* legacy: pump/ypsopump/docs/protocol.md:23
- **X8** 136: key exchange blocked or busy.
  *Reported.* research: docs/04-key-exchange.md:240
- **X9** 138 `0x8A`: an event selector write at the next counter, with byte 0 of its tag flipped and its length
  unchanged, returned 138 on its final frame and 0 on frames 1 to 3. The selector read back where it was and the
  system status read after it was unchanged. Whether the pump counted that counter as used is not known. The vendor
  app names 138 `APPERR_DECRYPT_ERROR`, which fits this case; the research notes call it a counter mismatch, the SDK
  an unrecognised format or length. Whether a counter mismatch or a wrong length also returns 138 was not tried.
  *Seen 2026-12-14; names Reported.* bench (`tag-flip`); legacy issue 14 (2026-09-16); research:
  docs/19-key-lifecycle-pump-rotation.md:117; SDK doc:978, 1394
- **X10** 139 `0x8B`: the write counter is below the pump's floor and the write is rejected. The vendor app names it
  `APPERR_COUNTER_ERROR` and the research notes agree; the SDK calls it resource busy or write timeout. Legacy
  recovers by raising its counter (legacy: pump/ypsopump/docs/protocol.md:11). It is also returned for a write that
  reuses the last accepted counter (E10).
  *Seen in daily use; Seen 2026-12-14.* legacy: pump/ypsopump/docs/protocol.md:24; legacy issue 14 (2026-09-16);
  research: docs/03-encryption.md:216; SDK doc:1395; bench (`counter-reuse`)
- **X11** 139 `0x8B`: a setting selector write at counter 4281 returned 139 on its 4th and final frame; the selector
  stayed at 1.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18)
- **X12** 139 `0x8B`: an event selector write at counter 36 returned 139; the cursor moved 3 → 4, the auto-advance
  of a read, not to the requested 17.
  *Seen 2026-09-16.* legacy issue 14 (2026-09-16)
- **X13** Whether 139 always means the write had no effect. One legacy bench write with 139 read back as applied;
  legacy later judged that read-back confounded by the auto-advance and never re-tested it. On 2026-12-14 two event
  selector writes with 139, at counter 1 (E14) and at a reused counter (E10), each left the selector where it was; no
  other kind of write was tried.
  *Unknown.* legacy issue 12 (2026-09-14); legacy issue 14 (2026-09-16): "Audit earlier history-selector acceptance
  claims that followed 139"; bench (`counter-floor`, `counter-reuse`)
- **X14** 140 `0x8C`: the key is no longer accepted. Returned as the status of a read callback; seen after prolonged
  use of one key.
  *Seen, date not recorded.* legacy main: ble/YpsoPumpLink.kt:796-806, 883-884; legacy:
  pump/ypsopump/docs/protocol.md:25
- **X15** Whether the pump also returns 140 on the password write. Legacy handles it there, but no source records it.
  *Unknown.* legacy main: ble/YpsoPumpLink.kt:536-540
- **X17** 176: temporary basal command temporarily unavailable.
  *Reported.* research: guides/building-a-driver-app.md:425
- **X19** A code on a frame before the last, a missing callback or an unlisted code has no measured meaning and is an
  unknown outcome.
  *Unknown.* legacy: pump/ypsopump/docs/protocol.md:17

141 is F10.

## System status

`fcbee48b7bc5`. The decrypted body is 20 bytes: 18 bytes and the checksum. Multi-byte fields are unsigned
little-endian.

| Offset | Size | Field |
|---:|---:|---|
| 0 | 1 | mode |
| 1 | 4 | reservoir, centi-units |
| 5 | 1 | battery, bars |
| 6 | 4 | current basal rate after any temporary basal, centi-units per hour |
| 10 | 4 | temporary basal percent |
| 14 | 4 | temporary basal minutes remaining |

- **S1** The 18-byte layout above, with checksum.
  *Seen 2026-09-08, and in daily use.* legacy: pump/ypsopump/docs/protocol.md:45-54; legacy test:
  CapturedStatusProtocolTest.kt:25, 95
- **S2** Mode 3 is Stop, mode 10 is running; no other mode has been seen.
  *Seen 2026-09-08.* legacy main: comm/commands/StatusCommand.kt:37-38, 45; legacy test: StatusCommandTest.kt:11-14
- **S3** This pump offers Stop, not Pause.
  *Seen 2026-09-08.* legacy issue 6 (2026-09-08)
- **S4** Battery is bars 0–5; values 2 and 3 seen.
  *Seen 2026-09-08.* legacy: pump/ypsopump/docs/protocol.md:51; legacy test: StatusCommandTest.kt:17,
  CapturedStatusProtocolTest.kt:102
- **S5** Reservoir reads `0xFFFFFFFF` when the pump does not know its insulin level: it has not run its detection
  procedure since a rewind or a hard reboot. Body after a rewind: `03 ffffffff 03 00000000 64000000 00000000 76be`.
  Legacy's code comment says an empty cartridge reads the same; nothing else records that.
  *The reading after a rewind Seen 2026-09-09; its meaning Reported by the maintainer.* legacy issue 8 (2026-09-10);
  legacy test: CapturedStatusProtocolTest.kt:117; legacy main: comm/commands/StatusCommand.kt:39-41 (empty
  cartridge); maintainer, 2026-12-15
- **S6** A newly inserted cartridge, which legacy's note calls a 160 U cartridge, read above 160 U. A full cartridge
  holds about 175 U: the reading depends on how far the user fills it and on the calibration after the rewind.
  *Seen, date not recorded; capacity Reported by the maintainer.* legacy test: StatusCommandTest.kt:33-36;
  maintainer, on issue 6 of this repository (2026-12-14)
- **S7** In Stop the basal field is 0.
  *Seen 2026-09-08.* legacy test: CapturedStatusProtocolTest.kt:25, 34
- **S8** With no temporary basal, percent reads 100 and remaining 0.
  *Seen 2026-09-08.* legacy test: StatusCommandTest.kt:13, 24
- **S9** The basal field is the scheduled rate scaled by the temporary percent, rounded to 0.01 U/h: a 130 %
  temporary basal read 1.3 times the scheduled rate, and 0 % read 0.00.
  *Seen 2026-09-08.* legacy test: StatusCommandTest.kt:12-13, 20-23, CapturedStatusProtocolTest.kt:95-100; legacy:
  pump/ypsopump/docs/protocol.md:37
- **S10** A 6-byte status: mode 0–7 (0 stopped, 1 basal, 2 temporary basal, 3 fast bolus, 4 extended bolus, 5 bolus
  and basal, 6 priming, 7 paused), reservoir, battery percent. Contradicted on V05.00.52 by S1, S2 and S4; not
  checked on V05.02.03.
  *Reported.* SDK doc:874-893; research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:9-17
- **S18** The pump cannot detect whether a cartridge is physically in it. One can be taken out at any time, and the
  pump goes on reporting a level.
  *Reported by the maintainer.* maintainer, 2026-12-15
- **S19** While the level is unknown (S5) the pump delivers no insulin: no basal, and boluses are disabled.
  *Reported by the maintainer.* maintainer, 2026-12-15
- **S20** With the cartridge out of the pump, by the operator's word, system status reported a reservoir level, not
  `0xFFFFFFFF`.
  *Seen 2026-12-14.* bench

## Bolus status

`fcbee28b7bc5`. The decrypted body is 44 bytes: 42 bytes and the checksum.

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

- **S11** The 42-byte layout above, with checksum.
  *Seen 2026-09-18.* legacy main: comm/commands/BolusCommand.kt:80-96; legacy test: CapturedStatusProtocolTest.kt:63;
  sdk main: internal/ble/YpsoBleManager.kt:828-832
- **S12** Block status 0 is idle and 1 delivering; status 3 was seen in the slow block while a combination bolus
  delivered.
  *Seen, date not recorded.* legacy main: comm/commands/BolusCommand.kt:49-50, 113-116; legacy test:
  CapturedStatusProtocolTest.kt:63, 69
- **S13** Bolus status does not tell completion from cancellation: a finished block reads idle either way.
  *Seen in daily use.* legacy main: comm/commands/BolusCommand.kt:49-55
- **S14** A standard bolus uses the fast block. Square and combination boluses use the slow block, whose total is the
  whole amount; for a combination the slow injected amount includes the immediate part, and offsets 26 and 30 report
  the immediate part. The fast block stays idle for both.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18)
- **S15** The bolus sequence in bolus status is the sequence of that bolus's history row.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18): run table
- **S16** Captured square bolus of 0.50 U over 15 min: 0.17 U injected at minute 5.
  *Seen, date not recorded.* legacy test: CapturedStatusProtocolTest.kt:48-51
- **S17** Bolus status clears its sequence and amount when the bolus ends, so a status read after the end cannot name
  the bolus. Legacy takes the end from the notification instead (N3).
  *Seen in daily use.* legacy main: comm/YpsoBolusNotification.kt:8-10

## Bolus and cancel commands

Bolus start, `fcbee18b7bc5`. Plaintext of 13 bytes, checksum appended, then encrypted:

| Offset | Size | Field |
|---:|---:|---|
| 0 | 4 | total, centi-units (u32 LE) |
| 4 | 4 | duration, minutes (u32 LE); 0 for a standard bolus |
| 8 | 4 | combination immediate part, centi-units (u32 LE); 0 otherwise |
| 12 | 1 | type: 1 standard, 2 extended or combination |

- **B1** The pump accepted and delivered this layout: 3.0 U and 6.0 U standard, 0.5 U over 15 min square, and a 1.0 U
  combination of 0.4 U now and 0.6 U over 15 min.
  *Seen 2026-09-18, no cartridge in the pump.* legacy issue 7 (2026-09-18)
- **B2** Cancel: 13 zero bytes except byte 12, which is 1 for the fast block and 2 for the slow block; checksum
  appended.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18); legacy main: comm/commands/BolusCommand.kt:11, 119-120
- **B3** A 10.0 U standard bolus cancelled on the same link stopped after 0.91 U; square and combination boluses were
  cancelled after a reconnection.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18)
- **B4** A standard bolus delivers at about 1 U per second.
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18)
- **B5** Boluses of 0.1 U and in 0.1 U steps are accepted and delivered (0.1, 0.2 and 0.4 U in the bench loop runs).
  *Seen in daily use; on the bench 2026-09-24 to 2026-09-28.* legacy: pump/ypsopump/docs/driver.md:37; legacy pull
  request 74
- **B6** The SDK clamps the total to 0.01–25.00 U.
  *Reported.* sdk main: internal/ble/YpsoBleManager.kt:706; SDK doc:927
- **B7** Extended boluses of 15 minutes to 12 hours in 15-minute steps are accepted.
  *Seen in daily use.* legacy: pump/ypsopump/docs/driver.md:38
- **B8** A bolus command's acknowledgement does not report the delivered amount; the history row does (H13).
  *Seen 2026-09-18.* legacy issue 7 (2026-09-18)
- **B9** 30.0 U is the largest bolus the vendor app lets a user enter, and legacy took its limit from there. Whether
  the pump itself enforces a maximum was never tested: no source records a bolus above 10 U being sent or one being
  rejected, and the largest on record as delivered is 6.0 U (B1). The SDK clamps at 25 U (B6).
  *Reported by the maintainer.* legacy issue 7 (2026-09-18); maintainer, on issue 6 of this repository (2026-12-14)
- **B10** The amounts and durations beyond which the pump rejects a bolus, and the code it returns.
  *Unknown.* legacy main: comm/commands/BolusCommand.kt:106-109 (legacy's own limits)

## Temporary basal command

`fcbee38b7bc5`. Plaintext of 16 bytes, no checksum, then encrypted: percent (u32 LE), its complement, minutes (u32
LE), its complement. Rows T1, T2 and T5 to T10 were seen on legacy's bench by 2026-09-28 (legacy issue 15) and in
daily use.

- **T1** The 16-byte layout above.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:29; legacy issue 15 (2026-09-28)
- **T2** Accepted over BLE: percent 0–500 in 1 % steps, 15–1440 minutes in 1-minute steps. The pump's own menu
  offers 0–200 % in 10 % steps and 15-minute steps.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:29; legacy issue 15 (2026-09-28)
- **T3** Percent 0–200, duration 15–1440 minutes in multiples of 15. Narrower than what the pump accepted (T2).
  *Reported.* SDK doc:1009-1011
- **T4** Start X % (X ≠ 100) for N ≥ 15 minutes: rejected 134 while one runs, starts when none runs, rejected 135
  when the pump is stopped.
  *Seen 2026-09-23.* legacy: pump/ypsopump/docs/protocol.md:31-33
- **T5** Any percent for 0 minutes ends a running temporary basal at once, and is accepted without effect when none
  runs or the pump is stopped.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:34; legacy issue 15 (2026-09-28)
- **T6** 100 % for N ≥ 15 minutes ends a running one, and is accepted without effect when none runs; with the pump
  stopped it was not measured.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:35; legacy issue 15 (2026-09-28)
- **T7** There is no replace: a change is a stop and then a start.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:37; legacy issue 15 (2026-09-28)
- **T8** A started temporary basal shows in system status within one second; remaining minutes may already read one
  below the request.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:37; legacy issue 15 (2026-09-28)
- **T9** A pump Stop ends a running temporary basal; Run does not restore it.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:39; legacy issue 15 (2026-09-28)
- **T10** A temporary basal can start while an immediate or extended bolus delivers; neither interrupts the other,
  and stopping the temporary basal leaves an extended bolus running.
  *Seen in daily use.* legacy: pump/ypsopump/docs/protocol.md:39; legacy issue 15 (2026-09-28)
- **T11** A centi-percent value is rejected with 130; a payload of another length with 138.
  *Reported.* SDK doc:976-978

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

- **N1** The 13-byte body above, unencrypted.
  *Seen, date not recorded.* legacy main: comm/YpsoBolusNotification.kt:12-15, ble/YpsoBleManager.kt:194-195; legacy
  test: YpsoBolusNotificationTest.kt:11
- **N2** Status 1 when a block starts delivering, for example `01edbb000000000000005f4fb3`.
  *Seen, date not recorded.* legacy test: YpsoBolusNotificationTest.kt:33
- **N3** Status 4 when a block stops, for completion and cancellation alike; a cancelled extended bolus gave
  `000000000004ecbb00005e543c`.
  *Seen, date not recorded.* legacy main: comm/YpsoBolusNotification.kt:46-50; legacy test:
  YpsoBolusNotificationTest.kt:18-20
- **N4** Status 3 means cancelled. Contradicted on V05.00.52 by N3.
  *Reported.* sdk main: internal/protocol/YpsoProtocolConstants.kt:164-168; research:
  ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:144-148
- **N5** The end notification arrives about one second after delivery stops (cancel sent 13:51:28, end announced
  13:51:29).
  *Seen, date not recorded.* legacy test: YpsoBolusNotificationTest.kt:18; legacy main:
  bolus/YpsoImmediateBolusController.kt:135-136
- **N6** Byte 10 rose by one per notification across the four captures (`0x5d` to `0x60`); its meaning is not known.
  *Unknown.* legacy test: YpsoBolusNotificationTest.kt:19-20, 33-34
- **N7** The sequence a notification names is the sequence of the bolus's history row, which lets a bolus that ends
  before any status read be matched.
  *Seen 2026-09-24 to 2026-09-28.* legacy pull request 74
- **N8** Whether a bolus given on the pump's own menu also notifies.
  *Unknown.* no source

## Settings and basal programs A and B

- **P1** Read a setting: write an encrypted GLB of the setting ID to `fcbeb3147bc5` (a counter-bearing write), read
  `fcbeb3147bc5` back for the selected ID as GLB, then read `fcbeb4147bc5` for the value as an encrypted 8-byte GLB.
  *Seen 2026-09-16.* legacy: pump/ypsopump/docs/protocol.md:43; legacy main: ble/YpsoWritePolicy.kt:23,
  ble/YpsoGattPort.kt:83, ble/YpsoBleManager.kt:601-618; legacy issue 14 (2026-09-16, 2026-09-17)
- **P2** Setting 1 is the active program: 3 for A, 10 for B.
  *Seen 2026-09-16.* legacy issue 14 (2026-09-16)
- **P3** Settings 14–37 are program A's hourly rates for 00:00 to 23:00, 38–61 program B's, in centi-units per hour;
  all 48 matched the pump's screen.
  *Seen 2026-09-16.* legacy issue 14 (2026-09-16)
- **P4** Switching program by hand on the pump adds one history entry per switch.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16); legacy issue 14 (2026-09-16)
- **P5** Whether the pump accepts a write of an hourly rate or of setting 1 over BLE; legacy never tried one (Q1, Q2,
  Q3). A status 8 on a configuration write, mentioned once in legacy issue 14 without setting, value, date or
  counter, is not counted: the maintainer does not recall such a write.
  *Unknown.* legacy issue 14 (2026-09-17, resolution); maintainer, on issue 6 of this repository (2026-12-14)
- **P6** Write a rate: GLB(ID) to `fcbeb3147bc5`, then GLB(rate in centi-units per hour) to `fcbeb4147bc5`. Switch
  program by writing 3 or 10 to setting 1.
  *Reported.* SDK doc:93-95, 1038-1089
- **P7** Reading a setting value does not move the setting selector, seen for one setting and one read: the selector
  was written to 14 and read back as 14 twice, one value read followed, and the selector then read 14. The event
  selector does advance on a value read (H6).
  *Seen 2026-12-14.* bench (`setting-selector-advance`); legacy issue 14 (2026-09-17, resolution): a
  changed-identity witness is used when the selector already holds the requested ID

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

### Reading rows

- **H1** The event count is one encrypted 8-byte GLB. The event index and the alarm and system history counts and
  indexes read as 8-byte GLBs too.
  *Seen 2026-09-15 and 2026-12-14.* legacy: pump/ypsopump/docs/history.md:5; bench (`history-counts`)
- **H2** The 17-byte payload layout above, with checksum.
  *Seen 2026-09-15.* legacy: pump/ypsopump/docs/history.md:5-13; legacy issue 13 (2026-09-15)
- **H3** A row is selected by writing an encrypted GLB index to `fcbecc3b7bc5`; reading `fcbecc3b7bc5` returns the
  current index.
  *Seen 2026-09-14.* legacy main: ble/YpsoWritePolicy.kt:17; legacy issue 12 (2026-09-14)
- **H4** Index 0 is the newest row; an index moves as new events are appended, so the index is never identity.
  *Seen 2026-09-16.* legacy: pump/ypsopump/docs/history.md:15; legacy issue 13 (2026-09-16): a new row shifted an
  older row from index 8 to 10
- **H5** The selector is pump state and keeps its position between reads: a position left by an earlier, unresolved
  selector write was still in effect when legacy next read rows. On 2026-12-14 the event selector kept its position
  across a reconnect three times, each set by a write in one run and read back at the start of the next.
  *Seen 2026-09-16 and 2026-12-14.* legacy issue 13 (2026-09-16): "advances a persistent selector"; legacy issue 14
  (2026-09-16): "remained displaced behind an unresolved earlier selector write"; bench (`counter-floor`,
  `counter-jump`, `counter-reuse`, `tag-flip`)
- **H6** Reading a value advances the event selector by one, toward older rows.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16); legacy issue 14 (2026-09-16): "cursor 3 became 4"
- **H7** The event ring holds 3000 rows: the count stayed 3000 when a row was added.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-15, 2026-09-16)
- **H8** Whether the alarm and system rings hold 200 and 600 rows. Their counts read 200 and 600, each with its
  selector at 0, on 2026-09-14 and again on 2026-12-14 (the event count read 3000 with its selector at 1); no count
  was read after an alarm or a system event.
  *Unknown.* legacy issue 12 (2026-09-14); bench (`history-counts`)
- **H9** The sequence is one counter shared by all event families, so consecutive boluses have gaps in their
  sequences (for example 47873, 47875, 47876 with a Stop at 47877).
  *Seen 2026-09-15.* legacy issue 13 (2026-09-15)
- **H10** The sequence continued across pump reboots (reboot generations 18 to 21) and history was kept.
  *Seen, dates not recorded.* legacy issue 13 (2026-09-16, resolution)
- **H11** The timestamp is the pump's wall clock, not UTC: seconds 842796136 are 2026-09-15 14:02:16, the time the
  pump showed.
  *Seen 2026-09-15, and in daily use.* legacy test: YpsoPumpLocalTimeTest.kt:35-36; legacy issue 13 (2026-09-15);
  legacy: pump/ypsopump/docs/history.md:9
- **H12** The timestamp is seconds since 2000-01-01 UTC (research), or Unix time (SDK doc). Contradicted by H11.
  *Reported.* research: ypsopump-test/app/src/main/java/com/ypsopump/test/data/PumpDataModels.kt:208-214; SDK
  doc:1173

### Event types

- **H13** Type 2, standard bolus done: value 1 is the delivered amount in centi-units, including a partial amount
  after a cancel (10.0 U cancelled read 91).
  *Seen 2026-09-18.* legacy main: history/YpsoHistoryContract.kt:105-110; legacy issue 7 (2026-09-18)
- **H14** Type 2 does not say whether the bolus was given on the pump or over BLE.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16)
- **H15** Type 3, extended bolus done: value 1 delivered centi-units, value 2 elapsed whole minutes, which is the
  programmed duration when it completes (15) and less when cancelled (0 and 2 for two 0.5 U/15 min cancels, each
  0.08 U). The row keeps the start timestamp of the running row it replaced. An earlier legacy comment called value
  2 the programmed duration; the SDK reads it as a second amount in centi-units.
  *Seen 2026-09-22, and in daily use.* legacy pull request 48; legacy test: YpsoHistoryEntryTest.kt:20; legacy main:
  history/YpsoHistoryContract.kt:111-116, history/YpsoHistoryIngestion.kt:154-155, 180-183; legacy issue 13
  (2026-09-16); sdk main: internal/parsing/PumpEventProcessor.kt:187-188; SDK doc:1187
- **H16** Type 18, combination done: value 1 delivered total, value 2 immediate part, value 3 minutes; a cancelled
  run read value 1 = 40.
  *Seen 2026-09-18.* legacy main: history/YpsoHistoryContract.kt:148-152; legacy issue 7 (2026-09-18)
- **H17** Type 9, temporary basal started: value 1 percent, value 2 requested minutes. The row is written at the
  start, before status shows it running.
  *Seen 2026-09-15.* legacy: pump/ypsopump/docs/history.md:35; legacy pull request 314
- **H18** When a temporary basal ends, the same row (same sequence, same timestamp, the start time) is rewritten as
  type 10: value 1 keeps the percent, value 2 becomes the elapsed whole minutes. Expiry leaves the requested
  minutes; a BLE stop, a cancel from the pump's menu or a pump Stop leaves fewer, 0 within the first minute.
  *Seen 2026-09-16.* legacy: pump/ypsopump/docs/history.md:33, 36; legacy issue 13 (2026-09-16): sequence 47881
  `150/15` → `150/1`
- **H19** No type 32 abort row was written for any temporary basal end, a cancel from the pump's menu included.
  Legacy code handles a type 32 row (H28), but none was observed.
  *Seen in daily use, date not recorded.* legacy: pump/ypsopump/docs/history.md:36; legacy main:
  history/YpsoHistoryContract.kt:433-439
- **H20** A pump Stop during a temporary basal first rewrites the temporary basal row, then appends type 14 with value
  1 = 3; Run appends type 14 with value 1 = 10.
  *Seen in daily use, date not recorded.* legacy: pump/ypsopump/docs/history.md:37
- **H21** Rejected temporary basal commands (130, 134, 135) add no row.
  *Seen in daily use, date not recorded.* legacy: pump/ypsopump/docs/history.md:38
- **H22** A running square bolus row is rewritten in place when the bolus ends.
  *Seen 2026-09-22.* legacy pull request 48
- **H23** Running bolus rows become their finished type in place, keeping sequence and timestamp: 1 → 3, 19 → 2,
  17 → 18; a finished row's delivered total can still change.
  *Seen in daily use.* legacy main: history/YpsoHistoryEntry.kt:61-75
- **H24** Types 12 and 13, date and time set, are stamped with the clock they replaced and carry the new setting: type
  12 has value 1 day, value 2 month, value 3 year − 2000 and keeps the time of day; type 13 has hour, minute, second
  and keeps the date.
  *Seen 2026-10-25, firmware not stated.* legacy pull request 315; legacy test: YpsoHistoryClockSegmentTest.kt:173-195
- **H25** Type 4 priming finished and type 16 rewind finished appear on priming and rewind.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16, resolution)
- **H26** Type 4 value 1 is the primed amount in centi-units. Legacy classifies the row and its ingestion drops it
  without using the amount.
  *Reported.* legacy main: history/YpsoHistoryContract.kt:117, history/YpsoHistoryIngestion.kt:207,
  tbr/YpsoTbrHistoryAccounting.kt:73-76
- **H27** Alarm rows use the same 19-byte layout; types 101 battery empty, 103 no cartridge and 104 cartridge empty
  matched the pump's alarm screen. Type 101 value 1 read 65535 or small numbers of unknown meaning.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16)
- **H28** The other type numbers: 5, 6, 7, 8, 20–34, alarms 100, 102, 105–108, and 150. Both public implementations'
  code agrees on them; they may share one Python ancestor. The SDK's own document differs: 8 temporary basal
  started, 14 date or time set, 102 occlusion; on V05.00.52 type 9 starts a temporary basal and 14 marks Stop and Run
  (H17, H20). Of these types legacy code acts only on 32, which ends its tracking of a running temporary basal; no
  type 32 row was ever observed (H19). The running bolus types 1, 17 and 19 are graded in H23.
  *Reported.* legacy main: history/YpsoHistoryContract.kt:7-17, 104-178, 433-439, 522; sdk main:
  internal/protocol/YpsoProtocolConstants.kt:51-100; SDK doc:1181-1198
- **H29** Type 6, basal program changed: legacy lists it among types paired on the pump, but its rows were never read
  off the pump; whether its values name A or B (Q15).
  *Unknown.* legacy issue 13 (2026-09-16); legacy test: YpsoHistoryEntryTest.kt:27-30
- **H30** The meaning of the values of types 23 (daily total, Q16), 29–31 (bolus aborted) and 32 (temporary basal
  aborted, never observed: H19).
  *Unknown.* legacy issue 13 (2026-09-16); legacy main: history/YpsoHistoryContract.kt:166
- **H31** The layout of system history rows.
  *Unknown.* no source has read one

## Pump clock

- **K1** Date, `fcbedc3b7bc5`, decrypts to 4 bytes: year u16 LE, month, day. Time, `fcbedd3b7bc5`, to 3 bytes: hour,
  minute, second. No checksum. Bytes `ea 07 09 10` and `17 35 1c` read 2026-09-16 23:53:28, which matched the phone.
  *Seen 2026-09-16.* legacy test: YpsoProfileReadbackTest.kt:27-29; legacy main: data/YpsoProfileReadback.kt:18-25;
  legacy issue 14 (2026-09-16)
- **K2** Date and time are two reads, so a pair taken around midnight can straddle two days.
  *Reported.* legacy main: ble/YpsoBleManager.kt:927
- **K3** The pump does not change its clock for DST and follows no time zone; the user sets it by hand. On 2026-10-25
  the pump clock stepped back by about 1 h 38 s overnight, the user's manual set.
  *Seen 2026-10-25, firmware not stated.* legacy issue 307 (2026-10-27)
- **K4** Each set writes a date or time change row (H24); one time save added exactly one row.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16); legacy pull request 315
- **K5** The clock is set by hand to the minute and drifts: about 40 s off the phone in daily use, and bolus end times
  about 15 s behind the phone on the bench.
  *Seen 2026-10-28 in daily use, firmware not stated; 2026-09-18 on the bench.* legacy pull request 324; legacy issue
  7 (2026-09-18)
- **K6** The vendor app refuses to connect when the pump and phone clocks differ too much.
  *Reported.* legacy issue 307 (2026-10-27)
- **K7** BLE was unavailable for a while after a forward time save on the pump.
  *Seen 2026-09-16.* legacy issue 13 (2026-09-16)
- **K8** Whether the pump accepts a date or time write over BLE; legacy never sent one (Q4, Q5).
  *Unknown.* legacy main: data/YpsoProfileReadback.kt:18-25 (reads only)
- **K9** Set the clock: date as year u16 LE, month, day, and time as hour, minute, second, each with checksum,
  encrypted, to the date and time characteristics.
  *Reported.* SDK doc:1105-1153
- **K10** After a sequence reset the pump clock restarts and writes no change row. No sequence reset ever happened in
  legacy's use.
  *Reported.* legacy pull request 315; legacy: pump/ypsopump/docs/history.md:23

## Pump reboot and storage mode

- **R1** Storage mode (Stop, battery out for five minutes, restart, as the user manual's §7.7 describes) rebooted the
  pump: the reboot counter went 16 → 17, the read counter restarted at 1, the same key kept working, and the pump ran
  its self-test and asked for date and time. The write counter after a reboot is E11.
  *Seen 2026-09-09.* legacy issue 8 (2026-09-10, three comments)
- **R2** A cartridge rewind shows the boot screen and self-test but does not change the reboot counter; the read
  counter continues.
  *Seen 2026-09-09.* legacy issue 8 (2026-09-10)
- **R3** Removing the battery for a moment does not reboot the pump: an internal rechargeable supply keeps it running.
  *Reported.* legacy issue 8 (2026-09-10): the operator's explanation
- **R4** Reboot generations 18, 19, 20 and 21 followed, each keeping history and sequence continuity.
  *Seen, dates not recorded.* legacy issue 13 (2026-09-16)
- **R5** After a reboot the reservoir reads `0xFFFFFFFF` until the pump has run its detection procedure (S5).
  *Reported by the maintainer and in a legacy code comment; the reading was seen after a rewind (S5), not recorded
  after a reboot.* legacy main: comm/commands/StatusCommand.kt:39-41; legacy issue 8 (2026-09-10); maintainer,
  2026-12-15
- **R6** The shared key survives a reboot; the reboot counter only resynchronises counters.
  *Reported.* research: docs/02-ble-protocol.md:181-189
- **R7** Restarts are near impossible in daily use: internal battery, running all the time.
  *Reported.* legacy issue 318 (2026-10-28)
- **R9** The reboot counter read 21 in every encrypted response on 2026-12-14, the generation legacy had reached by
  2026-09-16 (R4).
  *Seen 2026-12-14.* bench; legacy issue 13 (2026-09-16)

## Key lifetime

How long the pump accepts a key, and what ends it, is not settled (L7): legacy, the research notes and the SDK
disagree, and no rule has been confirmed on a pump.

- **L1** Keys last at most 28 days. The maintainer confirms it; the source does not say how the figure was found.
  *Reported by the maintainer.* legacy issue 211 (2026-10-09)
- **L2** A key stopped working in AAPS on 2026-10-08; its age is not recorded.
  *Seen 2026-10-08, firmware not stated.* legacy issue 211 (2026-10-09)
- **L3** Code 140 appeared after prolonged use of one key.
  *Seen, date not recorded.* legacy main: ble/YpsoPumpLink.kt:883-884
- **L4** The 28-day expiry is enforced by the vendor app only; the pump does not check a key's age.
  *Reported.* research: docs/03-encryption.md:99-105; research: docs/19-key-lifecycle-pump-rotation.md:38-43
- **L5** A key lasts about one hour (the SDK author saw one fail after 82 minutes); the pump invalidates it by time,
  not by pairing with another app.
  *Reported.* SDK doc:531-542, 1418-1420
- **L6** The vendor app records the key's creation time (`sharedKeyDate`); the key extractor's `created_at` holds it.
  *Reported.* research: docs/19-key-lifecycle-pump-rotation.md:145; legacy: pump/ypsopump/docs/provisioning.md:38
- **L7** How long the pump accepts a key, and what ends it.
  *Unknown.* L1 to L6

## Observed timings

Bolus delivery speed is B4, the end notification's delay N5, a temporary basal's appearance in status T8, and the
SDK's waits after the password A11.

- **O1** GATT traffic takes about 60 ms per frame.
  *Seen 2026-09-24, firmware not stated.* legacy issue 49 (2026-09-24)
- **O2** A full read of both programs (50 selector writes, 48 hourly values, active program before and after, clock)
  took about 60–78 s. With the loop disabled, two full reads took 85 s each; with the loop running such a read almost
  never completed, because legacy abandons it whenever another command is queued. Legacy found the per-write time
  dominated by phone-side keystore work, not the radio. An active-program check took 3.8 s.
  *Seen 2026-09-17; 2026-09-24 and 2026-09-27, firmware not stated.* legacy issue 14 (2026-09-17); legacy issue 73
  (2026-09-27); legacy issue 49 (2026-09-24)
- **O3** A temporary basal from idle took 5–6 s, a replacement about 9 s with a 1–2 s gap between stop and start;
  22 of 24 commands completed in 1–8 s. Most of that time was phone-side commits.
  *Seen 2026-09-24 to 2026-09-28.* legacy issue 15 (2026-09-28); legacy pull request 74
- **O4** In daily use on 2026-10-25, 70 of 184 connection attempts failed, each within 1–4 s, most of them between
  00:00 and 03:00.
  *Seen 2026-10-25, firmware not stated.* legacy issue 310
- **O5** The pump did not end an idle link within 900 s: after a status read and no reads or writes for 900 s, the
  link still read ready. Nothing longer was tried, so how long the pump keeps an idle link, and how it advertises
  after ending one, are not known.
  *Seen 2026-12-14.* bench (`idle-link`)
- **O6** After the phone closed its GATT client without a disconnect call, the pump was seen advertising 9075 ms
  later.
  *Seen 2026-12-14.* bench (`close-without-disconnect`)
- **O7** With a link ready, Bluetooth was switched off on the phone: no disconnect reached the probe's transport
  within 10 s, its link state still read ready, and the phone reported the pump's bond as bonded while Bluetooth was
  off. Carrying the phone out of range was not tried.
  *Seen 2026-12-14, Android 15.* bench (`drop-watch`)

## Bench questions

Each is answered by one observation on a bench pump connected to no one; record the date, firmware and counter
values. When one is answered, put the answer in the fact it concerns and delete the question. Questions 1, 3 and 15
change what the pump delivers if the pump accepts them.

To ask on the bench:

- **Q1** Does a write of one hourly rate to the inactive program (setting 38 while A is active) return 0 on its
  final frame, and which code does it return if not? For issue 19 (P5).
- **Q2** After that write returns 0, does reading setting 38 back return the written value? For issue 19 (P5).
- **Q3** Does writing 10 to setting 1 while A is active make the pump's screen show program B? For issue 19 (P5).
  The probe's `program-switch` step reads the newest history rows after its switch over BLE, so the same run shows
  the row a BLE switch writes.
- **Q15** After switching from A to B on the pump's menu, what are the type and values of the newest event row? For
  issue 15 (H29).
- **Q4** Does a date write to `fcbedc3b7bc5` change the date on the pump's screen, and which type 12 row does it add?
  For issue 20 (K8).
- **Q5** Does a time write to `fcbedd3b7bc5` change the time on the pump's screen, and which type 13 row does it add?
  For issue 20 (K8).

Waiting for a later stage:

- **Q16** On a day whose total the pump shows, what are the values of that day's type 23 row? Waits for issue 21,
  which builds daily totals only if this is answered (H30).
- **Q26** After a storage-mode reboot, what date and time does the pump show before the user sets it, and does
  setting it add a type 12 or 13 row? Waits for issue 14: if setting the clock after a reboot adds no change row,
  rows written before the reboot and not yet read cannot be placed in time.
