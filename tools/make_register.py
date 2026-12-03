#!/usr/bin/env python3
"""Writes docs/CLINICAL_REGISTER.md from shared/clinic_defaults.json so the documentation cannot drift from the code."""
import json, os
root = os.path.join(os.path.dirname(__file__), "..")
cfg = json.load(open(os.path.join(root, "shared", "clinic_defaults.json")))
groups = {}
for k, v in cfg["items"].items(): groups.setdefault(k.split(".")[0] + "." + k.split(".")[1].split("_")[0] if k.startswith(("cycle", "preg", "pd", "fit", "bbt", "post")) else k, []).append((k, v))
out = ["# Clinical content register", "", "Generated from `shared/clinic_defaults.json` by `tools/make_register.py`. Every item is a **placeholder or published value to be confirmed by the clinic** until a signed bundle changes its status.",
       "The clinic changes a value by issuing a signed config bundle (`tools/kipimo_sign.js`), never by editing the app. The same table is shown in the app under About, Clinical content register.", "",
       "| Item | Value | Status | Source or note |", "|---|---|---|---|"]
for k, v in cfg["items"].items():
    val = v["text"] if "text" in v else (("%g" % v["value"]) + ("" if "min" not in v else "  (allowed %g to %g)" % (v["min"], v["max"])))
    out.append("| `%s` | %s | %s | %s |" % (k, val.replace("|", "/"), v["status"], v.get("source", "").replace("|", "/")))
open(os.path.join(root, "docs", "CLINICAL_REGISTER.md"), "w").write("\n".join(out) + "\n")
print(len(cfg["items"]), "items")
