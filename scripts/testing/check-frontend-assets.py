#!/usr/bin/env python3
"""Check the frontend asset set.

Every service-worker shell entry must exist, every local script or stylesheet referenced by an HTML page must
exist and be precached by the service worker, and theme-dark.css must match the light stylesheets it is made from.
"""
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parents[2]
base = root / "frontend-service" / "public"

problems = []
sw = (base / "sw.js").read_text()
shell_block = re.search(r"const SHELL = \[(.*?)\];", sw, re.S).group(1)
shell = set(re.findall(r"'/([^']+)'", shell_block))
for asset in sorted(shell):
    if not (base / asset).is_file():
        problems.append(f"sw.js precaches missing asset /{asset}")
for page in sorted(base.glob("*.html")):
    # The offline page is the precached fallback; access-denied is a transient error page that is
    # only shown to signed-in users who lack access and is never served from the cache.
    if page.name in ("offline.html", "access-denied.html"):
        continue
    html = page.read_text()
    refs = re.findall(r'<script[^>]+src="/([^"?#]+)', html) + re.findall(r'<link[^>]+href="/([^"?#]+\.css)', html)
    for ref in refs:
        if not (base / ref).is_file():
            problems.append(f"{page.name} references missing /{ref}")
        elif ref not in shell:
            problems.append(f"{page.name} references /{ref}, which sw.js does not precache")
# The dark theme is generated from the light stylesheets; a changed stylesheet needs a regenerated theme-dark.css.
import subprocess
generator = root / "scripts" / "frontend" / "generate-dark-theme.py"
check = subprocess.run([sys.executable, str(generator), "--check"], capture_output=True, text=True)
if check.returncode != 0:
    problems.append(check.stdout.strip() or "theme-dark.css could not be checked")
for line in problems:
    print(line)
sys.exit(1 if problems else 0)
