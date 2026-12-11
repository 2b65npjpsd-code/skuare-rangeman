# Skuare Rangeman fork: changelog and test guide

Branch `rangeman-gpr-h1000`, based on Skuare commit `a6b205b` (DinoLeung/skuare, GPLv3).
This build has **not been run on a real watch yet**. Your first test is the first test.

## What changed

1. **Rangeman model.** The watch advertising as `GPR-H1000` is now recognised as its own model:
   home time plus one world city, 4 alarms with an hourly signal, no reminders.
   The alarms screen hides the fifth slot on 4-alarm watches.
2. **Health import.** A new "Health data" card in Settings (Rangeman only) reads the watch's
   LifeLog and writes it to Android Health Connect:
   - steps in 5-minute blocks, plus whole-day totals for older days no block covers;
   - heart rate (2-minute samples, one record per hour);
   - sleep sessions with light, deep, REM and awake stages;
   - blood oxygen (SpO2).
   Energy (kcal) is decoded but not written. Workouts are not read.
3. **Raw log of every import.** Each import saves the whole Bluetooth exchange to
   `Download/Skuare-Rangeman/lifelog-<time>.txt`, whether it worked or not.
4. **Installs beside Skuare.** The debug build is `xyz.d1n0.rangeman`, named "Skuare Rangeman",
   so an installed copy of Skuare stays installed. Pair the watch again in this app.
5. Re-importing is safe: each record has a stable id, so Health Connect updates it rather than
   adding a duplicate.

## Confirmed vs guessed

Confirmed:
- The watch's features (4 alarms, one world city, steps, heart rate, SpO2, sleep) are from
  Casio's manual for module 3554.
- The health transfer and decoding are ported from GShockAPI (MIT licence, credited in
  `THIRD_PARTY_NOTICES.md`), where they work for the DW-H5600 family.
- Health Connect calls were checked against Android's developer docs
  (developer.android.com/health-and-fitness/guides/health-connect/develop/metadata).
- 30 logic tests pass on a plain JVM: the new decoder and transfer tests, and Skuare's existing
  model and alarm tests.

Guessed (each is listed in `research/rangeman-gpr-h1000.md`):
- That the GPR-H1000 speaks the same health protocol as the DW-H5600 / GBD-H2000.
  The two watches are reported to share a platform, which is the main reason to hope so.
- That alarm B is 13 bytes on this watch.
- That SpO2 times are UTC, and which edge of a 5-minute step block the watch's time marks.

Not compiled here: the Android app as a whole, because this build machine can't reach Google's
Android servers. The first run of `build-rangeman.sh` is the first full compile, so it may
need a small fix.

## Build

```sh
./rangeman/build-rangeman.sh            # uses your Android SDK if ANDROID_HOME is set, else Docker
./rangeman/build-rangeman.sh --docker   # always Docker, e.g. a TrueNAS SCALE shell
adb install -r rangeman/out/skuare-rangeman-debug.apk
```

Docker needs about 6 GB of disk for the SDK and Gradle cache. If the Android tools download in the
Dockerfile fails, check for a newer `commandlinetools-linux-*` file name on developer.android.com
and pass it with `--build-arg CMDLINE_TOOLS=...`.

## Test checklist

1. Install, open Skuare Rangeman, pair the watch. The watch should show as Rangeman / GPR-H1000.
2. Time: sync and check the watch time and the world city.
3. Alarms: open Alarms. You should see 4 alarms and the hourly signal, no fifth slot.
   Change one, save, and check it on the watch.
4. Settings: the "Health data" card appears. Tap Grant and allow all four types in Health Connect.
5. Tap Import, with the watch connected and nearby. It can take up to 3 minutes.
6. Compare with the CASIO WATCHES app (or the watch): today's steps, last night's sleep, a few
   heart rate readings, the latest SpO2.
7. Open Health Connect > Data and access and check the entries show "Skuare Rangeman" as source.
8. Import again: the numbers should not double.
9. Whatever happens, keep the `lifelog-*.txt` file from step 5. It tells me exactly what the
   watch sent.

## If the import fails or the numbers look wrong: HCI snoop log

This records what the official app sends, so the protocol can be matched to it.

1. Settings > About phone > tap Build number 7 times to turn on Developer options.
2. Settings > System > Developer options > turn on **Enable Bluetooth HCI snoop log**
   (if it offers "Enabled" or "Filtered", pick **Enabled**).
3. Turn Bluetooth off and on again so logging starts.
4. Close Skuare Rangeman. Open the CASIO WATCHES app, connect the watch and let it sync health data.
5. Turn the snoop log off again.
6. Get the log, with the phone on USB debugging:
   `adb bugreport rangeman-bugreport.zip`
   The log is inside it at `FS/data/misc/bluetooth/logs/btsnoop_hci.log`.
7. Send me that file and the `lifelog-*.txt` file. The log can contain your watch's and phone's
   Bluetooth addresses, so keep it out of public issue trackers.

## Licence

Skuare is GPLv3, so this fork is GPLv3 too. You may build it, use it and share it, as long as
anyone you give the app to can also get this source. The GShockAPI code it borrows is MIT
and is credited in `THIRD_PARTY_NOTICES.md`.
