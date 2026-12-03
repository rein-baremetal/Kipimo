# PD and frame-fitting validation study: protocol (written BEFORE data collection)

Status: **draft for the university clinic to review and sign off.** Nothing in the app may claim that PD or fitting values are validated until this study supports it.

## Questions
1. How close is the app's far PD to a clinic reference (pupillometer or PD ruler)? Bias, SD, 95% limits of agreement, share within 0.5, 1 and 2 mm.
2. Does the stated uncertainty contain the reference at least 95% of the time?
3. Is the error the same across phones, distances, lighting, iris colour, skin tone, age band and eyewear? (fairness)
4. Can a simple correction (`ref = a * app + b`) fitted on a training split reduce the error on a held-out split?

## Reference measurement
* Who: a trained clinician, blind to the app value. The app value is not shown to the clinician until the reference is recorded.
* How: pupillometer, or a PD ruler with the participant fixating a distant target (far PD). Two readings, mean recorded, to 0.5 mm.
* The reference is entered in study mode in the app (reference value field) at the time of the measurement, never afterwards.

## Sample and stratification
Minimum **30 participants per cell** for any subgroup that will be reported, otherwise the subgroup is reported as "insufficient". Plan at least 300 participants overall. Stratify recruitment across:
* **Devices**: at least 4 phone models spanning entry, mid and high tier, front camera 1080p or better.
* **Distances**: three bands within the allowed window (30 to 35, 35 to 40, 40 to 45 cm).
* **Lighting**: low, medium, high (lighting score from the app).
* **Iris colour** (clinic-entered): brown, hazel, blue or green.
* **Skin tone** (Fitzpatrick groups): 1 to 2, 3 to 4, 5 to 6.
* **Age band**: 18 to 40, 41 to 60, over 60. Children are excluded unless the clinic enables them.
* **Eyewear**: none (glasses are refused by the tool, so this records contact lenses and others).

## Analysis plan (fixed now)
Run `python3 tools/pd_analyse.py study.csv --study-id <ID> --out report.json --items fitted_items.json`.
* Only rows with `source = live` and a valid seal count. Demo and failed-seal rows are excluded and counted.
* Split by a hash of the participant code: 70% training, 30% held out. The split is deterministic.
* Fit `ref = a * app + b` on the training split using the **uncorrected** app value.
* Report held-out bias, SD, mean absolute error and shares within 0.5, 1 and 2 mm, before and after the correction.
* Report coverage of the stated uncertainty. If it is under 95%, raise `pd.coverage_inflation` through a signed bundle.
* Report every subgroup with at least 30 rows. Flag a bias difference over 0.5 mm, or an error ratio over 1.5, between groups.
* The script writes **proposed** values with status `fitted-by-study`. A clinician decides whether to issue them as `clinic-approved` in a signed bundle. The app never applies an unapproved correction.
* Refusals are part of the result: report the refusal rate overall and by subgroup. A tool that refuses one group more often has a fairness problem even if the numbers it does give are good.

## Target (placeholder, never shown to users)
95% of card-mode far-PD readings within 1.0 mm of the reference and all within 2.0 mm. This is a hypothesis to test, not a claim.

## Data dictionary (study CSV exported by the app)
| Column | Meaning |
|---|---|
| `id`, `timestamp` | Reading number and UTC time |
| `person_code` | P1, P2 ... Names are never exported |
| `age_group`, `skin_fitzpatrick` | Entered on the person's profile |
| `test` | Tool name. The analysis keeps only "Pupillary distance" |
| `app_value`, `unit` | Far PD shown to the user (after any approved correction) |
| `far_pd_uncorrected` | Far PD before any correction. **Use this to fit a correction** |
| `uncertainty_mm` | Stated uncertainty (expanded, about 95%) |
| `reference_value` | Clinic reference PD in mm |
| `signal_quality_pct`, `lighting_score` | Quality and lighting scores |
| `phone_tier`, `device` | Tier and camera/device model |
| `distance_mm` | Eye-plane distance |
| `plane_offset` | Card-to-eye-plane offset used, mm |
| `scale_source` | `card` or `iris estimate` |
| `source` | `live` or `demo` |
| `engine_version`, `config_version` | Software and clinic-config versions used |
| `flags` | Warnings recorded with the reading |
| `seal_ok` | 1 when the engine's seal is present |
| `result_label` | Recorded or Estimate |

Estimate-mode readings (`scale_source = iris estimate`) are never mixed with card readings in trends or in the fit.

## Raw-trace export (separate consent)
Per-frame numbers only (time, eye centres in pixels, scale, distance, quality parts) plus a digest. **No images are ever stored or exported.**

## Honest limits
The seal stops casual edits and accidental fake data. It cannot stop a rooted phone or someone who edits the app's own storage and key. It is not a security or medical-device claim.
