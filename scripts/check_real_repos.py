#!/usr/bin/env python3
"""
Scans the real repos listed in docs/real-repos.json and checks the facts that must stay true.

    python3 scripts/check_real_repos.py                       # against http://localhost:8080
    python3 scripts/check_real_repos.py https://api.example   # against a deployed backend
    python3 scripts/check_real_repos.py --only mall,halo      # a few repos

Needs only the Python standard library. Exit code 1 when any check fails.
Counts are checked as ranges, so ordinary commits to those repos don't break the run.
"""
import json
import sys
import urllib.error
import urllib.request
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
args = [a for a in sys.argv[1:] if not a.startswith("--")]
base = (args[0] if args else "http://localhost:8080").rstrip("/")
only = None
if "--only" in sys.argv:
    only = set(sys.argv[sys.argv.index("--only") + 1].split(","))


def analyze(repo):
    req = urllib.request.Request(base + "/api/analyze", data=json.dumps({"repoUrl": repo}).encode(),
                                 headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=180) as r:
            return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        return e.code, json.load(e)


def check(repo, c, status, d):
    problems = []
    if "status" in c:
        if status != c["status"]:
            problems.append(f"expected HTTP {c['status']}, got {status}")
        return problems
    if status != 200:
        return [f"HTTP {status}: {d.get('detail')}"]
    eps = d["endpoints"]
    routes = {f"{e['httpMethod']} {e['path']}": e for e in eps}
    o = d.get("overview") or {}
    if "endpoints" in c:
        lo, hi = c["endpoints"]
        if not lo <= len(eps) <= hi:
            problems.append(f"{len(eps)} endpoints, expected {lo}-{hi}")
    for route, level in c.get("route_access", {}).items():
        e = routes.get(route)
        if e is None:
            problems.append(f"missing route {route}")
        elif e["access"]["level"] != level:
            problems.append(f"{route} is {e['access']['level']}, expected {level} ({e['access']['source']})")
    if "access_only" in c:
        levels = {e["access"]["level"] for e in eps}
        if not levels <= set(c["access_only"]):
            problems.append(f"access levels {sorted(levels)}, expected only {c['access_only']}")
    for module, level in c.get("route_module_access", {}).items():
        levels = Counter(e["access"]["level"] for e in eps if e["file"].startswith(module + "/"))
        if not levels or levels.most_common(1)[0][0] != level:
            problems.append(f"{module} endpoints are {dict(levels)}, expected mostly {level}")
    for kind, n in c.get("min_kind", {}).items():
        if d["graph"]["kindCounts"].get(kind, 0) < n:
            problems.append(f"{d['graph']['kindCounts'].get(kind, 0)} {kind}, expected at least {n}")
    for rule, n in c.get("max_smell", {}).items():
        got = sum(1 for s in d["smells"] if s["rule"] == rule)
        if got > n:
            problems.append(f"{got} {rule} findings, expected at most {n}")
    if "apps" in c and len(o.get("apps") or []) != c["apps"]:
        problems.append(f"{len(o.get('apps') or [])} apps, expected {c['apps']}")
    if c.get("no_secret_in_java"):
        bad = [f for f in d["security"]["findings"] if f["rule"] == "HARDCODED_SECRET" and (f.get("file") or "").endswith(".java")]
        if bad:
            problems.append(f"{len(bad)} secrets reported in Java code, first {bad[0]['file']}:{bad[0]['line']}")
    if "no_env_finding_for" in c:
        if any((f.get("file") or "").startswith(c["no_env_finding_for"]) for f in d["security"]["findings"]):
            problems.append(f"a finding for the frontend env files under {c['no_env_finding_for']}")
    if "no_route_method" in c and c["no_route_method"] in routes:
        problems.append(f"{c['no_route_method']} should not be an endpoint")
    if "overview_store" in c and not any(s["kind"].startswith(c["overview_store"]) for s in o.get("dataStores", [])):
        problems.append(f"no {c['overview_store']} data store in the overview")
    if "auth_contains" in c and not any(c["auth_contains"] in s for s in o.get("auth", {}).get("styles", [])):
        problems.append(f"auth styles don't mention {c['auth_contains']}")
    if o.get("functionalRoutes", 0) < c.get("functional_routes_min", 0):
        problems.append(f"{o.get('functionalRoutes')} functional routes, expected at least {c['functional_routes_min']}")
    if len(o.get("generatedApis") or []) < c.get("generated_apis_min", 0):
        problems.append(f"{len(o.get('generatedApis') or [])} generated APIs noted, expected at least {c['generated_apis_min']}")
    return problems


def main():
    spec = json.loads((ROOT / "docs" / "real-repos.json").read_text())
    failed = 0
    for r in spec["repos"]:
        name = r["repo"]
        if only and name.split("/")[1] not in only:
            continue
        status, d = analyze(name)
        problems = check(name, r.get("checks", {}), status, d)
        summary = (f"{len(d['endpoints'])} endpoints, grade {d['health']['grade']} {d['health']['score']}"
                   if status == 200 else f"HTTP {status}")
        print(("FAIL " if problems else "ok   ") + f"{name:58} {summary}")
        for p in problems:
            print("       - " + p)
        failed += bool(problems)
    print(f"\n{failed} repo(s) with problems" if failed else "\nAll checks passed")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
