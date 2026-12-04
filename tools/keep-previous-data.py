#!/usr/bin/env python3
"""Deploy: a country whose data build failed keeps the data deployed before.

    python3 -I tools/keep-previous-data.py DATA_DIR SITE_URL
    python3 -I tools/keep-previous-data.py --self-test

The site is published whole, so a country missing from DATA_DIR disappears
from it. Each country's build step may fail (an outside download, a bad
feed) and the deploy goes on without it: before this, the site then lost
that country until the next good build (the UK on 3 December 2026, when
Geofabrik was out of reach).

For every country that is switched on (VARS: the repository variables as
JSON; `XX_ENABLED`, or any `XX_…_ENABLED` but `…_LIVE_ENABLED`) and has no
DATA_DIR/<code>/manifest.json:
- downloads SITE_URL/data/<code>/files.txt (written by the deploy before)
  and every file it lists, into DATA_DIR/<code>/, checking each size;
- all or nothing: one file missing and the country is left out, as before.
A country switched off is never brought back.

Then writes DATA_DIR/<code>/files.txt for every country there (its files'
paths and sizes), for the next deploy.

Prints what it did; with GITHUB_OUTPUT set, also `kept=` and `lost=` (the
codes, space-separated) for the workflow's alert.
"""

import json
import os
import shutil
import sys
import tempfile
import urllib.error
import urllib.request

LIST = "files.txt"
UA = "TrainRadar-deploy"
# Not countries: Spain's own data sits in DATA_DIR itself.
NOT_COUNTRIES = {"plan"}


def enabled(code, variables):
    """Whether the deploy builds this country (see the workflow's `if:`s)."""
    up = code.upper().replace("-", "_")
    if f"{up}_ENABLED" in variables:
        return variables[f"{up}_ENABLED"] == "true"
    return any(k.startswith(up + "_") and k.endswith("_ENABLED") and not k.endswith("_LIVE_ENABLED") and v == "true" for k, v in variables.items())


def countries(variables):
    """Country codes the variables switch on: aa or aa-bb, lower case."""
    out = set()
    for k, v in variables.items():
        if k.endswith("_ENABLED") and not k.endswith("_LIVE_ENABLED") and v == "true":
            code = k[: -len("_ENABLED")].split("_")[0].lower()
            if len(code) == 2 and code.isalpha():
                out.add(code)
    return sorted(out)


def safe(path):
    parts = path.split("/")
    return bool(path) and not path.startswith("/") and "\\" not in path and all(p not in ("", ".", "..") for p in parts)


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def keep(data_dir, site, code, fetch_fn=fetch):
    """Download the country's deployed files; True when all of them came."""
    base = f"{site.rstrip('/')}/data/{code}/"
    try:
        listing = fetch_fn(base + LIST).decode()
    except (urllib.error.URLError, OSError, ValueError) as e:
        print(f"{code}: no list of the deployed files ({e}): left out")
        return False
    rows = [l.split("\t") for l in listing.splitlines() if l.strip()]
    if not rows or any(len(r) != 2 or not safe(r[0]) or not r[1].isdigit() for r in rows):
        print(f"{code}: the deployed list isn't one: left out")
        return False
    if "manifest.json" not in {r[0] for r in rows}:
        print(f"{code}: the deployed list has no manifest: left out")
        return False
    # Into a folder of its own first: all of the files, or none.
    tmp = tempfile.mkdtemp(prefix=".keep-", dir=data_dir)
    try:
        for path, size in rows:
            body = fetch_fn(base + path)
            if len(body) != int(size):
                print(f"{code}: {path} is {len(body)} bytes, {size} listed: left out")
                return False
            dest = os.path.join(tmp, *path.split("/"))
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            with open(dest, "wb") as f:
                f.write(body)
        target = os.path.join(data_dir, code)
        shutil.rmtree(target, ignore_errors=True)
        os.replace(tmp, target)
        return True
    except (urllib.error.URLError, OSError, ValueError) as e:
        print(f"{code}: a deployed file didn't come ({e}): left out")
        return False
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def write_lists(data_dir):
    n = 0
    for code in sorted(os.listdir(data_dir)):
        d = os.path.join(data_dir, code)
        if code in NOT_COUNTRIES or not os.path.isfile(os.path.join(d, "manifest.json")):
            continue
        rows = []
        for root, _, files in os.walk(d):
            for name in files:
                full = os.path.join(root, name)
                rel = os.path.relpath(full, d).replace(os.sep, "/")
                if rel != LIST:
                    rows.append(f"{rel}\t{os.path.getsize(full)}")
        with open(os.path.join(d, LIST), "w", encoding="utf-8") as f:
            f.write("\n".join(sorted(rows)) + "\n")
        n += 1
    return n


def run(data_dir, site, variables, fetch_fn=fetch):
    kept, lost = [], []
    for code in countries(variables):
        if not enabled(code, variables) or os.path.isfile(os.path.join(data_dir, code, "manifest.json")):
            continue
        ok = keep(data_dir, site, code, fetch_fn)
        (kept if ok else lost).append(code)
        if ok:
            print(f"{code}: this build failed: the data deployed before is kept")
    n = write_lists(data_dir)
    print(f"keep-previous-data: {n} countries listed; kept {' '.join(kept) or 'none'}; lost {' '.join(lost) or 'none'}")
    return kept, lost


def self_test():
    v = {"UK_ENABLED": "true", "SE_ENABLED": "false", "SE_LIVE_ENABLED": "true", "AU_NSW_ENABLED": "true", "AU_VIC_ENABLED": "false", "BUS_ENABLED": "true", "PT_ENABLED": "true", "IE_ENABLED": "true", "FR_ENABLED": "true"}
    assert enabled("uk", v) and not enabled("se", v) and enabled("au", v) and not enabled("nz", v)
    assert countries(v) == ["au", "fr", "ie", "pt", "uk"], countries(v)  # BUS isn't a country code (3 letters)
    assert safe("plan/tt-uk.bin.gz") and not safe("../x") and not safe("/etc/passwd") and not safe("a//b") and not safe("a\\b")
    site = {
        "data/uk/files.txt": b"manifest.json\t2\nplan/manifest.json\t3\ntt-uk.1.bin.gz\t4\n",
        "data/uk/manifest.json": b"{}",
        "data/uk/plan/manifest.json": b"{ }",
        "data/uk/tt-uk.1.bin.gz": b"abcd",
        # Portugal: a file shorter than listed.
        "data/pt/files.txt": b"manifest.json\t2\ntt.bin\t9\n",
        "data/pt/manifest.json": b"{}",
        "data/pt/tt.bin": b"short",
        # France: a list that tries to leave its folder.
        "data/fr/files.txt": b"manifest.json\t2\n../../x\t1\n",
    }

    def fake(url):
        key = url.split("https://site.test/", 1)[1]
        if key not in site:
            raise urllib.error.URLError("404")
        return site[key]

    with tempfile.TemporaryDirectory() as d:
        os.makedirs(os.path.join(d, "ie"))
        open(os.path.join(d, "ie", "manifest.json"), "w").write("{}")
        open(os.path.join(d, "ie", "tt.bin"), "w").write("xyz")
        os.makedirs(os.path.join(d, "plan"))
        open(os.path.join(d, "plan", "manifest.json"), "w").write("{}")
        kept, lost = run(d, "https://site.test/", v, fake)
        assert kept == ["uk"] and lost == ["au", "fr", "pt"], (kept, lost)
        assert open(os.path.join(d, "uk", "tt-uk.1.bin.gz"), "rb").read() == b"abcd"
        assert open(os.path.join(d, "uk", "plan", "manifest.json")).read() == "{ }"
        assert sorted(os.listdir(d)) == ["ie", "plan", "uk"], os.listdir(d)  # nothing half-kept; Sweden (off) not brought back
        assert open(os.path.join(d, "ie", LIST)).read() == "manifest.json\t2\ntt.bin\t3\n"
        assert open(os.path.join(d, "uk", LIST)).read() == site["data/uk/files.txt"].decode()
        assert not os.path.exists(os.path.join(d, "plan", LIST)), "Spain's plan/ isn't a country"
    print("keep-previous-data: self-test ok")


def main():
    args = sys.argv[1:]
    if args == ["--self-test"]:
        return self_test()
    if len(args) != 2:
        sys.exit(__doc__)
    variables = json.loads(os.environ.get("VARS") or "{}")
    kept, lost = run(args[0], args[1], variables)
    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a", encoding="utf-8") as f:
            f.write(f"kept={' '.join(kept)}\nlost={' '.join(lost)}\n")


if __name__ == "__main__":
    main()
