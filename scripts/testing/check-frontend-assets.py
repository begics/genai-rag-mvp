#!/usr/bin/env python3
"""Check that both frontends ship a consistent asset set.

For each frontend (the next one also inherits the approved legacy assets listed in
shared-assets.txt) every service-worker shell entry must exist, and every local script or
stylesheet referenced by an HTML page must exist and be precached by the service worker.
"""
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parents[2]
legacy = root / "frontend-service" / "public"
nxt = root / "frontend-next-service" / "public"
shared = [line.strip() for line in (root / "frontend-next-service" / "shared-assets.txt").read_text().splitlines()
          if line.strip() and not line.startswith("#")]

def exists(base, extra, path):
    return (base / path).is_file() or (extra is not None and path in extra and (legacy / path).is_file())

problems = []
for name, base, extra in (("frontend-service", legacy, None), ("frontend-next-service", nxt, set(shared))):
    sw = (base / "sw.js").read_text()
    shell_block = re.search(r"const SHELL = \[(.*?)\];", sw, re.S).group(1)
    shell = set(re.findall(r"'/([^']+)'", shell_block))
    for asset in sorted(shell):
        if not exists(base, extra, asset):
            problems.append(f"{name}: sw.js precaches missing asset /{asset}")
    for page in sorted(base.glob("*.html")):
        # The offline page is the precached fallback; access-denied is a transient error page that is
        # only shown to signed-in users who lack access and is never served from the cache.
        if page.name in ("offline.html", "access-denied.html"):
            continue
        html = page.read_text()
        refs = re.findall(r'<script[^>]+src="/([^"?#]+)', html) + re.findall(r'<link[^>]+href="/([^"?#]+\.css)', html)
        for ref in refs:
            if not exists(base, extra, ref):
                problems.append(f"{name}: {page.name} references missing /{ref}")
            elif ref not in shell:
                problems.append(f"{name}: {page.name} references /{ref}, which sw.js does not precache")
for line in problems:
    print(line)
sys.exit(1 if problems else 0)
