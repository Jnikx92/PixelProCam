"""Scarica i risultati finiti di una o più prove e li riassume. Uso: esiti.py id [id...]"""
import glob, json, os, subprocess, sys
R = "Jnikx92/PixelProCam"
def gh(*a): return subprocess.run(["gh", *a], capture_output=True, text=True)
for run in sys.argv[1:]:
    arts = json.loads(gh("api", f"repos/{R}/actions/runs/{run}/artifacts?per_page=60").stdout or '{"artifacts":[]}')["artifacts"]
    for a in sorted(arts, key=lambda a: a["name"]):
        if not a["name"].startswith("risultati"): continue
        d = f"/tmp/ris/{run}/{a['name']}"
        if not os.path.isdir(d):
            os.makedirs(d)
            r = gh("run", "download", run, "-R", R, "-n", a["name"], "-D", d)
            if r.returncode: print(r.stderr[-200:]); os.rmdir(d); continue
        rows = []
        for f in glob.glob(d + "/**/risultati.json", recursive=True):
            j = json.load(open(f)); rows += j if isinstance(j, list) else j.get("prove", [])
        ok = [r for r in rows if r.get("esito") == "OK"]
        print(f"== {run} {a['name']}: {len(ok)} OK su {len(rows)}")
        for r in rows:
            if r.get("esito") != "OK": print("   ", r.get("esito"), "|", r.get("prova"), "|", str(r.get("nota"))[:420])
