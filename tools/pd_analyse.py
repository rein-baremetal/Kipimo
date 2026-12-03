#!/usr/bin/env python3
"""Offline study analysis for the PD and frame-fitting tools. Standard library only.

usage: python3 pd_analyse.py study.csv --study-id S1 [--out report.json] [--items fitted_items.json] [--min-n 30] [--col-app far_pd_uncorrected] [--col-ref ref_pd]

Reads a study CSV (see docs/STUDY_PROTOCOL.md for every column). Only rows with source=live and seal_ok=1 count.
Reports bias, SD, 95% limits of agreement, the share within 0.5, 1 and 2 mm, and how often the stated uncertainty contained the truth,
overall and split by device, distance band, lighting band, iris colour, skin tone, age band and eyewear. Groups with fewer than --min-n
rows are marked insufficient and never summarised as a result. It fits ref = a * app + b on a TRAINING split chosen by a hash of the subject
id, reports the error on the HELD-OUT split, and writes the fitted values with status "fitted-by-study". The app applies a fitted value only
when a clinic has approved it in a signed config bundle, so running this script never changes what a phone shows."""
import argparse, csv, hashlib, json, math, statistics, sys, datetime

def band(v, edges, labels):
    for e, l in zip(edges, labels):
        if v < e: return l
    return labels[-1]

def stats(rows, app, ref):
    n = len(rows)
    if n == 0: return {"n": 0}
    err = [r[app] - r[ref] for r in rows]
    bias = sum(err) / n
    sd = statistics.stdev(err) if n > 1 else 0.0
    out = {"n": n, "bias": bias, "sd": sd, "loa_low": bias - 1.96 * sd, "loa_high": bias + 1.96 * sd, "mae": sum(abs(e) for e in err) / n}
    for t in (0.5, 1.0, 2.0): out["within_%g" % t] = sum(1 for e in err if abs(e) <= t) / n
    unc = [r for r in rows if r.get("unc") is not None]
    if unc: out["coverage"] = sum(1 for r in unc if abs(r[app] - r[ref]) <= r["unc"]) / len(unc)
    return out

def wilson(k, n, z=1.96):
    if n == 0: return (0.0, 1.0)
    p = k / n; d = 1 + z * z / n
    c = (p + z * z / (2 * n)) / d; h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / d
    return (max(0.0, c - h), min(1.0, c + h))

def pick(r, *names, default=None):
    for n in names:
        if n in r and r[n] not in (None, ""): return r[n]
    return default

def load(path, app, ref):
    """Accepts the study CSV written by the app (person_code, app_value, reference_value, lighting_score, ...) and the short names used in tests."""
    rows = []; skipped = {"not_live": 0, "seal_failed": 0, "bad_row": 0}
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r.get("test") not in (None, "", "Pupillary distance"): continue          # an app export holds every test: keep only PD rows
            if r.get("person_code") is not None and r.get("subject_id") is None: r["subject_id"] = r["person_code"]
            try:
                if app not in r or r[app] in (None, ""): r[app] = pick(r, "far_pd_uncorrected", "app_value", default=r.get(app))
                if ref not in r or r[ref] in (None, ""): r[ref] = pick(r, "ref_pd", "reference_value", default=r.get(ref))
                if r[ref] in (None, ""): skipped["bad_row"] += 1; continue
                r["device"] = pick(r, "device", "camera", default="?"); r["lighting"] = pick(r, "lighting", "lighting_score"); r["unc"] = pick(r, "unc", "uncertainty_mm"); r["skin_tone"] = pick(r, "skin_tone", "skin_fitzpatrick")
                if r.get("source", "live") != "live": skipped["not_live"] += 1; continue
                if r.get("seal_ok", "1") not in ("1", "true", "True"): skipped["seal_failed"] += 1; continue
                x = {"subject": r["subject_id"], "device": r.get("device", "?"), app: float(r[app]), ref: float(r[ref]),
                     "unc": float(r["unc"]) if r.get("unc") not in (None, "") else None,
                     "distance": float(r["distance_mm"]) if r.get("distance_mm") else None, "light": float(r["lighting"]) if r.get("lighting") else None,
                     "iris": r.get("iris_colour") or "unknown", "skin": r.get("skin_tone") or "unknown", "age": r.get("age_band") or "unknown", "eyewear": r.get("eyewear") or "unknown"}
                rows.append(x)
            except (KeyError, ValueError):
                skipped["bad_row"] += 1
    return rows, skipped

def split(rows):
    train, test = [], []
    for r in rows:
        h = int(hashlib.sha256(r["subject"].encode()).hexdigest(), 16) % 100
        (train if h < 70 else test).append(r)
    return train, test

def fit_line(rows, app, ref):
    n = len(rows)
    if n < 3: return None
    mx = sum(r[app] for r in rows) / n; my = sum(r[ref] for r in rows) / n
    sxx = sum((r[app] - mx) ** 2 for r in rows)
    if sxx < 1e-9: return None
    a = sum((r[app] - mx) * (r[ref] - my) for r in rows) / sxx
    return a, my - a * mx

def analyse(rows, skipped, app, ref, min_n, study_id):
    rep = {"study_id": study_id, "date": datetime.date.today().isoformat(), "rows_used": len(rows), "rows_skipped": skipped, "min_n": min_n}
    rep["overall"] = stats(rows, app, ref)
    if rep["overall"]["n"]:
        k = round(rep["overall"]["within_1"] * rep["overall"]["n"]); lo, hi = wilson(k, rep["overall"]["n"]); rep["overall"]["within_1_ci95"] = [lo, hi]
    groups = {"device": lambda r: r["device"], "distance_band": lambda r: band(r["distance"], [330, 380, 430], ["<330", "330-380", "380-430", ">=430"]) if r["distance"] else "unknown",
              "lighting_band": lambda r: band(r["light"], [0.6, 0.8], ["low", "medium", "high"]) if r["light"] is not None else "unknown",
              "iris_colour": lambda r: r["iris"], "skin_tone": lambda r: r["skin"], "age_band": lambda r: r["age"], "eyewear": lambda r: r["eyewear"]}
    rep["groups"] = {}; rep["fairness_flags"] = []
    for g, fn in groups.items():
        d = {}
        for r in rows: d.setdefault(fn(r), []).append(r)
        out = {}
        for k, v in sorted(d.items()):
            s = stats(v, app, ref)
            out[k] = s if len(v) >= min_n else {"n": len(v), "insufficient": True}
        rep["groups"][g] = out
        ok = [(k, s) for k, s in out.items() if not s.get("insufficient")]
        if len(ok) >= 2:
            biases = [s["bias"] for _, s in ok]; maes = [s["mae"] for _, s in ok]
            if max(biases) - min(biases) > 0.5: rep["fairness_flags"].append({"split": g, "issue": "bias differs by more than 0.5 mm between groups", "range": [min(biases), max(biases)]})
            if min(maes) > 0 and max(maes) / min(maes) > 1.5: rep["fairness_flags"].append({"split": g, "issue": "error differs by more than 1.5x between groups", "range": [min(maes), max(maes)]})
    train, test = split(rows)
    rep["split"] = {"train": len(train), "held_out": len(test)}
    fitted = fit_line(train, app, ref)
    if fitted and len(test) >= min_n:
        a, b = fitted
        before = stats(test, app, ref)
        corrected = [dict(r, **{app: a * r[app] + b}) for r in test]
        after = stats(corrected, app, ref)
        rep["fit"] = {"a": a, "b": b, "held_out_before": before, "held_out_after": after, "improves_held_out": after["mae"] < before["mae"]}
    else:
        rep["fit"] = {"insufficient": True, "reason": "need at least %d held-out rows" % min_n}
    cov = rep["overall"].get("coverage")
    rep["coverage_action"] = None if cov is None else ("coverage below 95%: raise pd.coverage_inflation" if cov < 0.95 else "coverage meets 95%")
    return rep

def items(rep, study_id):
    fit = rep.get("fit", {})
    if "a" not in fit or not fit.get("improves_held_out"): return {}
    src = "study %s, n=%d training rows, %s" % (study_id, rep["split"]["train"], rep["date"])
    return {"pd.fit_a": {"value": round(fit["a"], 5), "status": "fitted-by-study", "source": src}, "pd.fit_b": {"value": round(fit["b"], 5), "status": "fitted-by-study", "source": src}}

def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("csv"); ap.add_argument("--study-id", required=True); ap.add_argument("--out"); ap.add_argument("--items")
    ap.add_argument("--min-n", type=int, default=30); ap.add_argument("--col-app", default="far_pd_uncorrected"); ap.add_argument("--col-ref", default="ref_pd")
    a = ap.parse_args(argv)
    rows, skipped = load(a.csv, a.col_app, a.col_ref)
    rep = analyse(rows, skipped, a.col_app, a.col_ref, a.min_n, a.study_id)
    text = json.dumps(rep, indent=1)
    if a.out: open(a.out, "w").write(text)
    else: print(text)
    if a.items: json.dump(items(rep, a.study_id), open(a.items, "w"), indent=1)
    o = rep["overall"]
    if o["n"]: print("n=%d bias=%.2f sd=%.2f within1=%.0f%% coverage=%s | fit %s" % (o["n"], o["bias"], o["sd"], 100 * o["within_1"], "%.0f%%" % (100 * o["coverage"]) if "coverage" in o else "n/a", "improves held-out" if rep["fit"].get("improves_held_out") else "not applied"), file=sys.stderr)
    return 0

if __name__ == "__main__": sys.exit(main())
