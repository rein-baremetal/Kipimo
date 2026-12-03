# Kipimo

Phone-based screening tools (capillary refill, child breathing rate, pupil light reflex, tremor, balance, cough, blow test, **pupillary distance**), **frame fitting** (engine), **cycle and pregnancy** tracking, medicine reminders, and an About and support screen.

* `android/`  Kotlin + Jetpack Compose app. Offline first. Health data lives in Keystore-encrypted files on the phone. Cycle and pregnancy data has its own file encrypted under the PIN.
* `backend/`  C++17 server and **engine library**, POSIX only, **zero third-party dependencies**. Accounts, end-to-end-encrypted sync, de-identified study statistics, signed clinic-config distribution, and the analysis engines (signals, PD, frame fitting) the phone also runs.
* `shared/`   `clinical_strings.json` (exact disclaimer lines, banned phrases, every new string with Kiswahili marked for review) and `clinic_defaults.json` (every clinical number with a status). Both sides read the same files.
* `tools/`    `kipimo_sign.js` (offline signing, Node built-ins only), `pd_analyse.py` (study analysis, standard library only), `make_release_log.js`, `make_register.py`.
* `config/changelog.json`  hash-chained approval log. `docs/` study protocol and the generated clinical register.

## Build and test in GitHub Actions

Push the folder. `.github/workflows/ci.yml` runs on every push and pull request.

| Job | What it does |
|---|---|
| `backend` | Shared files current; strict C++ build; ~3,300 server checks and ~3,000 engine, governance and fitting checks; signed-bundle fixtures made with the real signing tool; study-analysis tests; AddressSanitizer + UBSan on both suites; ThreadSanitizer; smoke test of the real binary; static release binary |
| `android` | JVM unit tests (DSP parity with the prototype, pupil parity, health/PD/governance parity with the C++ engine, support and redaction tests), `assembleDebug`, uploads the APK |
| `release` | Tag `v1.0.0`: signed APK + backend binary on a GitHub release |

**Google Play release (manual):** Actions > *Release (Play Store bundle)* > Run workflow, type the version. Artifacts: `Kipimo-release` (`.aab` + `.apk`) and, on the first run only, `upload-keystore` (`upload-keystore.jks`, `KEYSTORE_BASE64.txt`, `SECRETS.txt`). Then save the four secrets `KEYSTORE_PASSWORD`, `KEY_PASSWORD`, `KEY_ALIAS`, `KEYSTORE_BASE64`. Store text, privacy policy, icon and feature graphic are in `store/`. The app targets Android 16 (API 36), which Google Play requires for new apps and updates since 31 August 2026.

Repository variable `KIPIMO_API` sets the server address. `-PkipimoConfigPubkey=<130 hex>` embeds the clinic's config public key (from `node tools/kipimo_sign.js keygen clinic`); **without it every config bundle counts as unsigned**. Signing secrets for releases: `KIPIMO_KEYSTORE_BASE64`, `KIPIMO_KEYSTORE_PASSWORD`, `KIPIMO_KEY_ALIAS`, `KIPIMO_KEY_PASSWORD`. Run `gradle wrapper` once locally if you want `./gradlew`.

## What was verified, and what was not

**Verified by running here:** the whole C++ side (engines, governance, API, server) and the Python tool. The engines are tested against independent simulators (a ray-traced pinhole camera with distortion, card in another depth plane, exact eye-rotation convergence; a face behind a lens plane for fitting), hand-calculated values, the prototype's own JavaScript DSP, fuzzing and sanitizers.
**Not verified here:** the **Android app has never been compiled** (no Kotlin or Android toolchain in the build environment). It was written conservatively and statically cross-checked, and its logic is covered by JVM tests that compare it with the C++ results. Expect a first CI run that needs compile fixes. **Nothing has run on a real phone, real face, real card, real mail app or real clinic data.**

### Honest results from the simulators
* PD error with the true card plane: mean 0.02 mm, worst 0.08 mm. The stated uncertainty (expanded, about 95%) covered the truth in 100% of 373 randomised scenes. It is deliberately conservative with placeholder terms (about ±2 mm); a clinic fit tightens it.
* A card held 25 mm ahead of the assumed plane gives an error of about 2.5 mm with a ±1.9 mm interval: **a known uncovered case**. The iris cross-check cannot see a 4% scale error because natural iris size varies by 4.5%. Gross misplacement (card under the chin, 40 mm and more) is refused. Estimate mode (no card) is about ±6 mm.
* Cycle estimates: over 4,000 synthetic people the next-period range contained the truth 95.0% of the time and the ovulation range 94.6%.

## Added in this version

* **Languages:** English (default), Kiswahili, Français, Português, हिन्दी. Choose in Settings > Language. Strings are keyed by the English text and looked up in `shared/translations.json` (and `clinical_strings.json` for disclaimers and safety lines); anything missing stays English. **All non-English text is a machine-assisted first draft. It needs review by native speakers and a clinician before use.** The three safety lines (PD, fit, emergency) were hand-written but are also unreviewed. Hindi and the other packs have not been checked on small screens (longer words may wrap).
* **Referral note:** a one-page text note (latest reading per test, flagged first, symptoms from the last 3 days, medicines, reason and who prepared it) shared through the phone's share sheet, for example WhatsApp. Kipimo sends nothing itself. Cycle and pregnancy data are never included.
* **Cycle and pregnancy data in the encrypted backup:** optional toggle (on by default when the cycle store is unlocked). Same password encryption as the rest of the backup. Restoring replaces what is on the phone and needs a PIN. It is never part of a person transfer, a research export or the referral note. Older backups still open.
* **Per-phone camera calibration:** Open PD and choose "Calibrate this phone's camera". Hold a 85.6 mm card at 30, 35, 40, 45 cm from the lens; the focal length and a distortion term are fitted (same maths as the C++ `pd::calibrate`, cross-checked). A result with more than 2% residual is rejected. A good one is valid for 90 days and only for the same camera mode. **The maths is tested; the capture screen has not been tried on a real phone, and the real size of camera errors is still unknown.**

* **App lock:** Settings > App lock. Fingerprint or face (uses the phone's own prompt, Android 10+, no library) opens the app where the phone supports it; otherwise, and always as the backup, a 4 to 6 digit PIN. A **recovery word** (6+ characters, stored only as a salted hash) resets a forgotten PIN. The app locks at start and after being away 0 s / 30 s / 1 min / 5 min. Wrong PINs and wrong recovery words share one escalating delay (3 free tries, then 30 s up to 1 h). While the lock is on, screenshots and the app-switcher preview are blocked. **Honest limit:** cycle and pregnancy data is encrypted under the PIN, so a PIN reset by recovery word deletes it from the phone (it can be restored from an encrypted backup that included it). Biometrics only open the screen; they do not hold a key. Not a defence against a rooted phone.
* **Colour and font:** Settings > Colour and font. A colour wheel sets the accent; it is adjusted automatically so text and buttons keep at least 4.5:1 contrast in light and dark mode (tested for all 360 hues). Warning and danger colours never change. Fonts are the phone's built-in Standard, Serif and Compact, so nothing is downloaded; Hindi uses the phone's own font.

## Status against the master prompt

| Area | Status |
|---|---|
| 2.1 Signed config bundles, statuses, rollback, diff, audit, key rotation | **Built and tested** (C++ and Kotlin, same fixtures). App has import, preview, apply, roll back, unsigned banner. No clinic key is embedded: you generate it. |
| 2.2 Disclaimers, exact lines, approval chain | **Built.** Shown pinned on PD results, cycle and pregnancy screens, in summaries, share text and CSV. Tests prove the text, the approval chain and CI fails on an unapproved wording change. UI placement is not covered by instrumented tests (not built). |
| 2.3 Kill switch per tool, protected features, min app version | **Built and tested.** Applied in the app and on the server (503 with message). |
| 2.3 Language packs | Gating logic built and tested. No in-app pack installer. New Kiswahili is a first draft **needing native-speaker and clinician review**. |
| 2.4 Accessibility | Partial: content descriptions on calendar, live regions on PD gates, 44 dp targets on new controls. No TalkBack audit. |
| 2.5, 2.12 Lighting gates, distance engine, guidance, calibration maths | **Engine built and tested.** Live detection (limbus fit, card finder, lighting measures) is written but **not validated on real images**. The per-phone calibration *wizard* is not built; the app uses factory intrinsics or EXIF and marks the camera low accuracy. |
| 4 Pupillary distance | **Engine built and tested.** Live front-camera tool built, experimental. **No demo-signal fallback** (it refuses instead). Study mode additions (iris colour entry, raw-trace export) are not built. |
| 5 Frame fitting | **Engine and API built and tested.** **No app screens** (photo capture, calibration, pin editor, tile pyramid, auto-place) and no referral/fit PDF. |
| 6 Cycle and pregnancy | **Engines built and tested.** App screens for log, calendar, wheel, chart, pregnancy, danger signs, postnatal check, kick counter, reminders. Cycle data is **not** included in the encrypted backup or transfer (not built). |
| 2.6 Privacy of this data | Built: separate encrypted store, PIN-derived key, escalating lockout, quick exit, screen-capture block, discreet mode (alias "Calendar", neutral notifications), consent-gated health worker view, delete-all. |
| 2.7, 2.8 Sealed records, error model | Built for PD (HMAC-SHA-256, per-install key in the Android Keystore); failed or missing seals are excluded from trends, summaries and CSV. |
| 2.9 Study and fairness analysis | Script, protocol and tests built. |
| 2.10 Change log | Hash chain built and tested. A truncated tail is only caught by the head hash in the signed bundle (documented, tested). |
| 2.11 Exports | CSV with the new columns built. **PDF and QR verification not built.** |
| 7 About and support | Built: top-right button in Settings, header, copy address, mail intent, four feedback types, private custom feature, diagnostics off by default with exact preview, allow-list and ring buffer, crash banner, no-email fallback. |
| 8.1 to 8.5, 8.7 | Referral report, device matrix tooling, What's new, notices manifest, build-status screen: **not built**. |

## Where a clinic edits things

Every placeholder and limit is in `docs/CLINICAL_REGISTER.md` (generated) and in the app under About. They are changed only through a **signed bundle**: write a small JSON of the items to change, append approvals with `kipimo_sign.js log-add`, then `kipimo_sign.js sign`. Support address: `AppCfg.SUPPORT_EMAIL` in `core/Support.kt` (not clinical content).

## Backend

```
cd backend && make test                         # build, fixtures, golden files, every suite, smoke test
./build/kipimod --port 8080 --data ./data       # KIPIMO_CONFIG_PUBKEY, KIPIMO_ADMIN_TOKEN as needed
```
Terminate TLS in a reverse proxy (`deploy/Caddyfile`, `deploy/kipimod.service`, `Dockerfile`). API (JSON): `/v1/auth/*`, `/v1/account`, `/v1/sync/*`, `/v1/analyse/{rr,tremor,gait,cough,blow,crt,pupil,pd,fit}`, `/v1/config` (verified bundle in force), `PUT /v1/admin/config` (admin token, signature required), `/v1/study/*`, `/healthz`, `/readyz`, `/metrics`. **Cycle and pregnancy data are never sent to the server**: there is no endpoint for them by design.

Storage is a CRC journal with crash recovery (a corrupt middle refuses to start; `--repair-journal` keeps the good prefix). Passwords use PBKDF2-HMAC-SHA256, 600,000 iterations. Signed bundles are re-verified at every start; the file on disk is not trusted.

## Privacy

Sync is opt-in and end-to-end encrypted. Study upload is separate, de-identified, opt-in. **Health data is sensitive personal data under Kenya's Data Protection Act, 2019. The app keeps it on the device. Legal review is the clinic's responsibility; compliance is not claimed.** Cycle reminders store only the reminder kind and time, not cycle dates. Discreet mode must be disclosed in the store listing.

## Honest limits

* Calendar-based cycle estimates are unreliable, especially for irregular cycles. They are not contraception and not a diagnosis.
* The seal and the anti-spoofing checks stop casual edits and accidental fake data. They cannot stop a rooted phone or a determined attacker, and are not a security or medical-device claim.
* The app trusts the public key built into it; whoever builds the app controls it.
* PD accuracy has not been measured on people. The target (95% within 1.0 mm, all within 2.0 mm) is a placeholder hypothesis, never stated to users.
* Clinical cut-offs other than the WHO IMCI breathing rates are placeholders and are labelled so in the app.
* Nothing here is a medical device.

## Diagnostic info in support emails

Contains only: app, engine and config versions, Android version, device model, screen size, language, theme and mode flags, tool ids with reason codes for recent failures, and (crash reports) the exception class name, location and stack frames. It never contains names, readings, history, cycle or pregnancy data, notes, PIN, keys, medicines, phone numbers, facility details, images, traces, or any exception message. It is off by default, previewed exactly, and sent only by the person's own email app.
