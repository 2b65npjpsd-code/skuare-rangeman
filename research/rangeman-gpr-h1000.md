# Rangeman GPR-H1000 (module 3554): fork notes

Status: UNTESTED on a real watch. Everything below is either from Casio's manual or carried over
from GShockAPI's work on the DW-H5600 family. Each claim says which.

## Sources

- Casio manual for module 3554 (support.casio.com, 3554_en): feature list below.
- GShockAPI (MIT, github.com/izivkov/GShockAPI, commit 5fb5c45 of 2026-12-09):
  - maps the advertised name `GPR-H1000` to its `GPR` model (auto light, no reminders, no weekday
    language setting);
  - maps the GBD-H2000 to the DW-H5600 protocol, which has the LifeLog health transfer.
- The GPR-H1000 is reported to share its platform with the GBD-H2000 (not confirmed here).
- Gadgetbridge's public docs list the GBD-H1000 without heart rate, GPS or workouts, and don't list
  the GPR-H1000. Its source wasn't read.

## From the manual (confirmed for the watch, not for the protocol)

- Home time and one World Time city.
- 4 alarms, each with snooze, and an hourly signal. No separate snooze alarm.
- No radio time sync: phone, GPS or manual.
- Steps, heart rate, SpO2, sleep (Nightly Recharge), cardio load, life log, tide.

## Assumed (GUESSES until a capture confirms them)

- Alarm B is 13 bytes (alarms 2 to 4, no fifth slot), as GShockAPI writes for 4-alarm models. A
  17-byte reply is still accepted as it is.
- The watch sends the DW-H5600 keepalive: `49 00` (answer `49 01`), `47 01` (its setup is done),
  `47 02` (answer `00 01`). Handled only when `hasLifeLog`.
- The LifeLog transfer is the DW-H5600 one: START `00 2E FF FF FF FF FF` on 26eb0023, polls
  `00 00 00` on 26eb0024, three setup writes, then bulk data on 26eb0024 with index announcements
  and END on 26eb0023. Details in `LifeLogSync.kt`.
- The stream layout and the sections 0x50 (5-minute steps), 0x52 (2-minute heart rate), 0x53 and
  0x5A (sleep), 0x59 (SpO2), 0x63 (closed days), 0x65 (today's stats) are the DW-H5600 ones.
- SpO2 record times are UTC like the rest of the LifeLog. GShockAPI doesn't confirm this either.
- A 5-minute step slot starts at the header time rounded down to 5 minutes, minus 5 minutes per slot.

## How to confirm

Each import saves the whole exchange to `Download/Skuare-Rangeman/lifelog-*.txt`. A read that
decodes to sensible numbers matching the CASIO WATCHES app confirms the format. For anything else,
an Android HCI snoop log of the official app reading the watch shows the real sequence.
