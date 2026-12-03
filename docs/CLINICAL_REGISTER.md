# Clinical content register

Generated from `shared/clinic_defaults.json` by `tools/make_register.py`. Every item is a **placeholder or published value to be confirmed by the clinic** until a signed bundle changes its status.
The clinic changes a value by issuing a signed config bundle (`tools/kipimo_sign.js`), never by editing the app. The same table is shown in the app under About, Clinical content register.

| Item | Value | Status | Source or note |
|---|---|---|---|
| `cycle.history_n` | 6  (allowed 3 to 12) | placeholder | Number of recent cycles used. Clinic to confirm |
| `cycle.min_cycles_predict` | 2  (allowed 2 to 6) | placeholder | Completed cycles needed for any prediction |
| `cycle.min_cycles_fertile` | 3  (allowed 3 to 12) | placeholder | Completed cycles needed before a fertile window is shown |
| `cycle.z` | 1.96  (allowed 1 to 3) | placeholder | Width of the next-period range in standard deviations |
| `cycle.range_min_half` | 1  (allowed 0 to 5) | placeholder | Minimum days each side of the next-period estimate |
| `cycle.luteal` | 14  (allowed 10 to 18) | published | Typical luteal phase, plausible 12 to 16 days. To be confirmed by the clinic |
| `cycle.luteal_half` | 2  (allowed 0 to 4) | published | Plausible spread of the luteal phase in days |
| `cycle.fertile_before` | 5  (allowed 0 to 10) | published | Fertile window starts this many days before estimated ovulation. To be confirmed |
| `cycle.fertile_after` | 1  (allowed 0 to 5) | published | Fertile window ends this many days after estimated ovulation. To be confirmed |
| `cycle.irregular_sd` | 4  (allowed 1 to 10) | placeholder | Cycle spread above this many days counts as irregular |
| `cycle.typical_min` | 21  (allowed 15 to 30) | placeholder | Typical cycle length lower bound |
| `cycle.typical_max` | 35  (allowed 28 to 50) | placeholder | Typical cycle length upper bound |
| `cycle.outlier_days` | 10  (allowed 4 to 30) | placeholder | A cycle this far from the median is treated as an outlier |
| `cycle.late_days` | 7  (allowed 1 to 30) | placeholder | Days beyond the range before a late-period prompt |
| `cycle.flag_bleed_days` | 7  (allowed 3 to 14) | placeholder | Bleeding longer than this is worth mentioning at a clinic |
| `cycle.flag_short` | 21  (allowed 15 to 28) | placeholder | Repeated cycles shorter than this are worth mentioning |
| `cycle.flag_long` | 38  (allowed 30 to 60) | placeholder | Repeated cycles longer than this are worth mentioning |
| `cycle.flag_amenorrhea` | 90  (allowed 45 to 180) | placeholder | No period for this many days (not pregnant, not breastfeeding) |
| `cycle.backdate_days` | 60  (allowed 7 to 365) | placeholder | Entries older than this many days are flagged as back-dated |
| `cycle.good_n` | 6  (allowed 3 to 12) | placeholder | Cycles needed for Good confidence |
| `cycle.good_sd` | 2.5  (allowed 0.5 to 6) | placeholder | Maximum spread for Good confidence |
| `cycle.coverage_floor` | 0.8  (allowed 0.5 to 1) | placeholder | Simulation test fails below this coverage of the stated range |
| `cycle.remind_lead_days` | 2  (allowed 0 to 7) | placeholder | Reminder this many days before the expected period range. Clinic to confirm |
| `bbt.rise` | 0.2  (allowed 0.1 to 0.6) | published | Rise in degrees C above the previous days. To be confirmed |
| `bbt.days_high` | 3  (allowed 2 to 5) | published | Consecutive high days needed to mark ovulation as confirmed in hindsight |
| `bbt.days_base` | 6  (allowed 3 to 10) | published | Previous days used as the baseline |
| `bbt.min_c` | 35  (allowed 33 to 36) | placeholder | Lowest plausible basal temperature |
| `bbt.max_c` | 38.5  (allowed 37 to 41) | placeholder | Highest plausible basal temperature |
| `preg.term_days` | 280  (allowed 250 to 300) | published | Due date is LMP plus this many days |
| `preg.redate_a` | 5  (allowed 1 to 30) | placeholder | Re-date from scan if dating differs by more than this up to 8w6d. Clinician to confirm |
| `preg.redate_b` | 7  (allowed 1 to 30) | placeholder | Threshold 9w0d to 15w6d. Clinician to confirm |
| `preg.redate_c` | 10  (allowed 1 to 30) | placeholder | Threshold 16w0d to 21w6d. Clinician to confirm |
| `preg.redate_d` | 14  (allowed 1 to 30) | placeholder | Threshold 22w0d to 27w6d. Clinician to confirm |
| `preg.redate_e` | 21  (allowed 1 to 40) | placeholder | Threshold from 28w0d. Clinician to confirm |
| `preg.tri2_days` | 98  (allowed 90 to 110) | published | Second trimester starts at 14w0d |
| `preg.tri3_days` | 196  (allowed 185 to 210) | published | Third trimester starts at 28w0d |
| `preg.anc1` | 12  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc2` | 20  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc3` | 26  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc4` | 30  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc5` | 34  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc6` | 36  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc7` | 38  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.anc8` | 40  (allowed 4 to 42) | published | WHO 8-contact model, to be confirmed against the Kenya MoH schedule |
| `preg.danger_signs` | bleeding,severe_headache,blurred_vision,fits,severe_abdominal_pain,fever,leaking_fluid,face_hand_swelling,baby_moving_less,fainting,one_sided_pain,severe_vomiting,breathing_difficulty | placeholder | Clinician to confirm the list |
| `post.danger_signs` | heavy_bleeding,fever,severe_headache,foul_discharge,low_mood,breathing_difficulty | placeholder | Clinician to confirm the list |
| `cycle.suppress_contexts` | hormonal_contraception,postpartum,breastfeeding,recently_stopped_hormonal,perimenopause,early_years_after_first_period | placeholder | Clinician to confirm the list |
| `fit.vertex` | 13  (allowed 8 to 20) | placeholder | Vertex distance (lens plane to pupil plane) in mm. Optician or clinic to fit |
| `fit.vertex_unc` | 2.5  (allowed 0 to 8) | placeholder | Uncertainty of the vertex distance in mm |
| `fit.default_d` | 350  (allowed 250 to 500) | placeholder | Camera to lens distance used when no distance is known, in mm |
| `fit.agree_pd` | 0.7  (allowed 0.2 to 3) | placeholder | Photos must agree within this many mm for PD |
| `fit.agree_other` | 1  (allowed 0.2 to 4) | placeholder | Photos must agree within this many mm for other measurements |
| `fit.scale_conflict` | 0.03  (allowed 0.01 to 0.2) | placeholder | Two calibration sources may differ by this fraction |
| `fit.tilt_max` | 3  (allowed 1 to 10) | placeholder | Largest accepted camera or frame tilt in degrees |
| `fit.mbs_margin` | 2  (allowed 0 to 6) | placeholder | Safety margin added to the minimum blank size in mm. Optician to confirm |
| `fit.near_dist` | 400  (allowed 250 to 600) | placeholder | Reading distance used for near PD in mm. Optician to confirm |
| `fit.pin_sigma_px` | 1.5  (allowed 0.3 to 6) | placeholder | Pin placement spread in pixels |
| `fit.min_lens_px` | 150  (allowed 60 to 600) | placeholder | A lens narrower than this many pixels is refused |
| `fit.a_min` | 40  (allowed 30 to 50) | placeholder | Plausible eye size A, lowest, mm |
| `fit.a_max` | 62  (allowed 55 to 75) | placeholder | Plausible eye size A, highest, mm |
| `fit.dbl_min` | 8  (allowed 2 to 14) | placeholder | Plausible bridge width, lowest, mm |
| `fit.dbl_max` | 30  (allowed 20 to 40) | placeholder | Plausible bridge width, highest, mm |
| `fit.b_min` | 20  (allowed 10 to 30) | placeholder | Plausible lens height B, lowest, mm |
| `fit.b_max` | 55  (allowed 40 to 70) | placeholder | Plausible lens height B, highest, mm |
| `fit.single_widen` | 1.5  (allowed 1 to 3) | placeholder | A single photo widens the uncertainty by this factor |
| `fit.unknown_intrinsics_widen` | 1.5  (allowed 1 to 3) | placeholder | Unknown camera intrinsics widen the uncertainty by this factor |
| `fit.index_1_5` | 1.5  (allowed 1.4 to 1.9) | published | Lens material index |
| `fit.min_edge` | 1.5  (allowed 0.8 to 3) | placeholder | Minimum edge thickness for plus lenses, mm |
| `fit.min_centre` | 1.5  (allowed 0.8 to 3) | placeholder | Minimum centre thickness for minus lenses, mm |
| `fit.daily_check_hours` | 30  (allowed 6 to 168) | placeholder | Daily accuracy check is overdue after this many hours |
| `fit.overdue_widen` | 1.3  (allowed 1 to 3) | placeholder | An overdue or failed daily check widens uncertainty by this factor |
| `pd.far_min` | 40  (allowed 30 to 60) | placeholder | Far PD below this is refused |
| `pd.far_max` | 80  (allowed 60 to 100) | placeholder | Far PD above this is refused |
| `pd.asym_max` | 3  (allowed 1 to 6) | placeholder | Left and right half-PD may differ by at most this many mm |
| `pd.trial_agree` | 0.5  (allowed 0.1 to 2) | placeholder | Trials must agree within this many mm |
| `pd.repeat_diff` | 2  (allowed 0.5 to 5) | placeholder | A repeat in the same session may differ by at most this many mm |
| `pd.dist_min` | 300  (allowed 200 to 400) | placeholder | Nearest allowed face distance in mm |
| `pd.dist_max` | 450  (allowed 350 to 700) | placeholder | Farthest allowed face distance in mm |
| `pd.plane_offset` | 10  (allowed 0 to 25) | placeholder | Card on the forehead sits this many mm in front of the eye plane. Clinic to fit |
| `pd.plane_unc` | 4  (allowed 0 to 15) | placeholder | Uncertainty of the plane offset in mm (the spec range for card-plane error is 3 to 6 mm). Clinic to fit |
| `pd.eyeball_r` | 13.5  (allowed 10 to 16) | placeholder | Eye rotation radius in mm used by the convergence model. Clinic to fit |
| `pd.conv_unc_frac` | 0.25  (allowed 0 to 1) | placeholder | Share of the convergence correction treated as uncertain |
| `pd.tilt_max` | 3  (allowed 1 to 10) | placeholder | Largest accepted yaw, pitch or roll in degrees |
| `pd.min_frames` | 20  (allowed 5 to 200) | placeholder | Good frames needed per trial |
| `pd.min_trial_s` | 2  (allowed 0.5 to 10) | placeholder | Shortest accepted trial in seconds |
| `pd.frame_spread_max` | 1  (allowed 0.2 to 5) | placeholder | Largest frame-to-frame spread (robust SD) in mm |
| `pd.trials` | 3  (allowed 3 to 6) | placeholder | Independent trials per measurement |
| `pd.scale_conflict` | 0.1  (allowed 0.03 to 0.3) | placeholder | Card scale and iris scale may differ by this fraction |
| `pd.iris_mm` | 11.7  (allowed 10.5 to 13) | published | Population-typical visible iris diameter, used for estimate mode |
| `pd.iris_sd_frac` | 0.045  (allowed 0.01 to 0.15) | published | Spread of iris diameter in people |
| `pd.calib_resid_frac` | 0.005  (allowed 0 to 0.05) | placeholder | Camera calibration residual as a fraction of PD |
| `pd.calib_untrusted_mult` | 3  (allowed 1 to 10) | placeholder | Calibration residual multiplier when intrinsics are not trusted |
| `pd.edge_sigma_px` | 0.6  (allowed 0.1 to 3) | placeholder | Card edge localisation error in pixels |
| `pd.px_mm_max` | 0.32  (allowed 0.05 to 1) | placeholder | Largest accepted millimetres per pixel at the eye plane. Target is about 0.25, so use 1080p or better |
| `pd.light_min` | 0.5  (allowed 0.1 to 1) | placeholder | Lighting score below this pauses the run |
| `pd.light_good_ms` | 700  (allowed 100 to 5000) | placeholder | A lighting condition must be good this long before the run resumes |
| `pd.sqi_floor` | 0.5  (allowed 0.1 to 1) | placeholder | Below this quality no number is shown |
| `pd.unc_max_estimate` | 9  (allowed 2 to 14) | placeholder | Estimate mode (no card) is refused above this uncertainty in mm |
| `pd.unc_max` | 3.5  (allowed 1 to 10) | placeholder | Above this uncertainty in mm no number is shown |
| `pd.liveness_min_motion_px` | 0.04  (allowed 0 to 1) | placeholder | Smallest natural micro-motion of the eyes in pixels |
| `pd.liveness_max_motion_px` | 6  (allowed 1 to 50) | placeholder | Largest accepted motion in pixels |
| `pd.screen_score_max` | 0.6  (allowed 0.1 to 1) | placeholder | Above this the picture looks like a screen |
| `pd.coverage_inflation` | 2  (allowed 1 to 4) | placeholder | Expanded-uncertainty factor (about 2 for a 95% interval). Raise it if the study shows coverage under 95% |
| `pd.min_age_years` | 10  (allowed 0 to 18) | placeholder | Below this age show a note instead of a number |
| `pd.fit_a` | 1  (allowed 0.5 to 1.5) | placeholder | Study-fitted slope. Applied only when its status is clinic-approved |
| `pd.fit_b` | 0  (allowed -5 to 5) | placeholder | Study-fitted offset in mm. Applied only when its status is clinic-approved |
