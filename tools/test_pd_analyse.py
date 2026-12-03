import csv, json, os, random, subprocess, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(__file__))
import pd_analyse as P

def make_csv(path, n=600, a=0.98, b=1.2, seed=7, bad_group=None):
    rnd = random.Random(seed)
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["subject_id", "device", "distance_mm", "lighting", "iris_colour", "skin_tone", "age_band", "eyewear", "far_pd_uncorrected", "unc", "ref_pd", "source", "seal_ok"])
        for i in range(n):
            ref = rnd.uniform(54, 72); dev = rnd.choice(["PixelA", "GalaxyB", "TecnoC"])
            app = (ref - b) / a + rnd.gauss(0, 0.35)                           # known systematic bias: ref = a*app + b
            if bad_group and dev == bad_group: app += 1.2                       # one device reads high
            w.writerow(["S%d" % i, dev, rnd.uniform(320, 430), rnd.uniform(0.55, 0.95), rnd.choice(["brown", "hazel", "blue"]), rnd.choice(["1-2", "3-4", "5-6"]), rnd.choice(["18-40", "40-60"]), "none", "%.3f" % app, "1.6", "%.3f" % ref, "live", "1"])
        for i in range(20): w.writerow(["D%d" % i, "PixelA", 350, 0.9, "brown", "3-4", "18-40", "none", "60", "1.6", "62", "demo", "1"])          # demo rows must never count
        for i in range(10): w.writerow(["X%d" % i, "PixelA", 350, 0.9, "brown", "3-4", "18-40", "none", "60", "1.6", "62", "live", "0"])         # failed seals must never count

def make_app_csv(path, n=120, seed=3):
    """The column names the Android app actually exports."""
    rnd = random.Random(seed)
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["id", "timestamp", "person_code", "age_group", "skin_fitzpatrick", "test", "app_value", "unit", "result_label", "reference_value", "signal_quality_pct", "phone_tier", "sample_rate_hz", "symptoms", "source", "engine_version", "config_version", "lighting_score", "flags", "seal_ok", "scale_source", "uncertainty_mm", "distance_mm", "far_pd_uncorrected", "plane_offset", "device"])
        for i in range(n):
            ref = rnd.uniform(54, 72); app = ref + rnd.gauss(0, 0.3)
            w.writerow([i, "2026-11-21T10:00:00Z", "P%d" % i, "Adult", 3, "Pupillary distance", "%.1f" % app, "mm", "Recorded", "%.1f" % ref, 80, "high", "", "", "live", "kipimo-pd-1.0.0", "1", 0.85, "", 1, "card", 1.9, 360, "%.3f" % app, 10, "Pixel"])
        w.writerow(["x", "t", "P999", "Adult", 3, "Capillary refill", "2.1", "s", "Normal", "2.0", 80, "high", "", "", "live", "", "", "", "", 1, "", "", "", "", "", ""])   # other tests must be ignored

class T(unittest.TestCase):
    def test_reads_the_real_app_export(self):
        d = tempfile.mkdtemp(); p = os.path.join(d, "app.csv"); make_app_csv(p)
        rows, sk = P.load(p, "far_pd_uncorrected", "ref_pd"); self.assertEqual(len(rows), 120)
        rep = P.analyse(rows, sk, "far_pd_uncorrected", "ref_pd", 30, "T1"); self.assertEqual(rep["rows_used"], 120); self.assertIn("coverage", rep["overall"]); self.assertEqual(rep["groups"]["device"]["Pixel"]["n"], 120)

    def setUp(self): self.d = tempfile.mkdtemp(); self.p = os.path.join(self.d, "s.csv")
    def run_it(self, **kw):
        make_csv(self.p, **kw); rows, sk = P.load(self.p, "far_pd_uncorrected", "ref_pd"); return P.analyse(rows, sk, "far_pd_uncorrected", "ref_pd", 30, "T1"), sk
    def test_demo_and_unsealed_rows_are_excluded(self):
        rep, sk = self.run_it(); self.assertEqual(sk["not_live"], 20); self.assertEqual(sk["seal_failed"], 10); self.assertEqual(rep["rows_used"], 600)
    def test_recovers_known_bias_and_improves_held_out_error(self):
        rep, _ = self.run_it(); fit = rep["fit"]
        self.assertAlmostEqual(fit["a"], 0.98, delta=0.03); self.assertAlmostEqual(fit["b"], 1.2, delta=1.5)
        self.assertTrue(fit["improves_held_out"]); self.assertLess(fit["held_out_after"]["mae"], fit["held_out_before"]["mae"])
        self.assertLess(abs(fit["held_out_after"]["bias"]), abs(fit["held_out_before"]["bias"]) + 1e-9)
    def test_shares_and_agreement_limits(self):
        rep, _ = self.run_it(); o = rep["overall"]
        self.assertGreater(o["within_2"], o["within_1"]); self.assertGreater(o["within_1"], o["within_0.5"]); self.assertLess(o["loa_low"], o["bias"]); self.assertGreater(o["loa_high"], o["bias"]); self.assertIn("within_1_ci95", o)
    def test_coverage_is_reported_and_flags_the_action(self):
        rep, _ = self.run_it(); self.assertIn("coverage", rep["overall"]); self.assertIn("coverage", rep["coverage_action"])
        self.assertTrue(rep["coverage_action"].startswith("coverage below") or rep["coverage_action"] == "coverage meets 95%")
    def test_small_groups_are_never_summarised(self):
        rep, _ = self.run_it(n=60)
        for g in rep["groups"].values():
            for s in g.values():
                if s["n"] < 30: self.assertTrue(s.get("insufficient"))
                else: self.assertIn("bias", s)
    def test_fairness_flag_when_one_device_reads_high(self):
        rep, _ = self.run_it(bad_group="TecnoC"); self.assertTrue(any(f["split"] == "device" for f in rep["fairness_flags"]))
        clean, _ = self.run_it(); self.assertFalse(any(f["split"] == "device" for f in clean["fairness_flags"]))
    def test_items_are_only_ever_proposed_never_approved(self):
        rep, _ = self.run_it(); it = P.items(rep, "T1")
        self.assertEqual(set(it), {"pd.fit_a", "pd.fit_b"})
        for v in it.values(): self.assertEqual(v["status"], "fitted-by-study"); self.assertIn("study T1", v["source"])
    def test_no_fit_with_too_little_data(self):
        rep, _ = self.run_it(n=25); self.assertTrue(rep["fit"].get("insufficient")); self.assertEqual(P.items(rep, "T1"), {})
    def test_split_is_deterministic_and_disjoint(self):
        rows, _ = P.load(self.p if os.path.exists(self.p) else (make_csv(self.p) or self.p), "far_pd_uncorrected", "ref_pd"); a1, b1 = P.split(rows); a2, b2 = P.split(rows)
        self.assertEqual([r["subject"] for r in a1], [r["subject"] for r in a2]); self.assertFalse({r["subject"] for r in a1} & {r["subject"] for r in b1})
    def test_cli_runs_and_writes_files(self):
        make_csv(self.p); out = os.path.join(self.d, "r.json"); it = os.path.join(self.d, "i.json")
        self.assertEqual(P.main([self.p, "--study-id", "T1", "--out", out, "--items", it]), 0); self.assertIn("overall", json.load(open(out))); self.assertTrue(os.path.exists(it))

if __name__ == "__main__": unittest.main()
