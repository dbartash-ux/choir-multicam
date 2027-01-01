# Operator checklist (session day)

Draft — grows as phases land. Written for the person holding the phones, not
the developer.

## Before the session

- [ ] Every phone has the **same build** installed (open the `debug-latest`
      release page → download the APK → allow install from unknown apps).
- [ ] Every phone: Settings → Apps → Choir Multicam → **Battery: Unrestricted**.
      On One UI also check Settings → Battery → **Background usage limits** and
      make sure the app is not in *Sleeping apps* / *Deep sleeping apps*.
- [ ] Every phone: at least **4 GB free** (a 30-minute take is ~2 GB; the app
      refuses to arm below 1 GB free and flags `low-storage` below 4 GB).
- [ ] Every phone: **Do Not Disturb ON**, and **do not receive phone calls** on
      the recording phones (a call can kill the audio track). Airplane mode +
      Wi-Fi is the safest combination.
- [ ] Every phone: **≥ 50 % battery** and **≥ 2× the expected recording size**
      free (1080p30 ≈ **4.5 GB per hour**). Do not charge while recording —
      heat is the enemy.
- [ ] All phones on the **same Wi-Fi network** (venue router or travel router;
      a hotspot works too, but the clients get no internet — irrelevant for the
      MVP, uploads are deferred).
- [ ] Host phone: **media volume at maximum**. Place it centre-front, close to
      the choir — it plays the calibration chirps.
- [ ] Each camera position agreed and labelled (e.g. `centre-front`,
      `loft-left`, `front-right`, `side-wide`).
- [ ] Phones on tripods/pews, screen **on and dimmed** for the session
      (showing the recording UI).

## Running the session

1. Host: open the app → **Host session** → name the session (`YYYY-MM-DD_HHMM_label`).
2. Clients: open the app → **Join session** → wait for the host in the device
   list (UDP beacon; ~1 s) → **Arm**. Every phone must show **READY**.
3. Host: **Start**. Everyone records **one continuous take** for the whole
   session — no stopping between songs.
4. During the session, the host taps **Song start / Song end** at each song
   boundary (this gives the editor cut hints and chapters).
5. Host: **Stop**. Wait for every phone to show **Saved** (the phone writes
   `take.json` after finalising the MP4).
6. Verify on each phone: the take list shows one clip with the expected
   duration/size.

## After the session

- [ ] Collect the phones — or connect over Wireless debugging and run
      `tools/pull-sessions.sh <sessionId>` (needs `adb`).
- [ ] Phones: Settings → Developer options → Wireless debugging → **Pair with
      device** gives a code for `adb pair host:port`; then
      `adb connect <phone-ip>:5555`.
- [ ] `tools/pull-sessions.sh <sessionId>` prints whether the pulled folder
      matches `manifest.json` (expected clips found / missing / size mismatch).
- [ ] Pull `session.log` from each phone as well
      (`Download/ChoirMulticam/<sessionId>/<deviceDir>/session.log`). It is the
      only log there is when no adb is set up, and it says what the camera and
      the encoder did during the take (screen on/off, byte rate, stalls).
- [ ] Do **not** delete takes from the phones until the editor has produced the
      final video.
- [ ] Keep the phones' `Movies/ChoirMulticam/<sessionId>/` and
      `Download/ChoirMulticam/<sessionId>/` intact until archived.

## Consent / privacy

Tell the choir that they are being recorded on multiple cameras and where the
footage will be stored. Get consent per your organisation's policy before
publishing.
