"""Bounded, opt-in PostgreSQL 17 documentation snapshots and golden candidates."""
import argparse
import hashlib
import json
import time
import urllib.request
import urllib.robotparser
from datetime import datetime, timezone
from html.parser import HTMLParser
from pathlib import Path

BASE = "https://www.postgresql.org"
AGENT = "RagDocumentationSnapshot/1.0"
LIMIT = 1_000_000
PAGES = {
    "transactions": (
        "tutorial-transactions.html",
        [("Which SQL command cancels all updates in a transaction?", "ROLLBACK"),
         ("Which SQL command defines a savepoint?", "SAVEPOINT")],
        ["all-or-nothing", "ROLLBACK", "SAVEPOINT"]),
    "views": (
        "tutorial-views.html",
        [("Which SQL command creates a view?", "CREATE VIEW"),
         ("What does a view give a name to?", "query")],
        ["CREATE VIEW", "gives a name to the query", "consistent interfaces"]),
    "foreign-keys": (
        "tutorial-fk.html",
        [("What kind of integrity do foreign keys maintain?", "referential integrity"),
         ("Which SQL keyword links weather.city to cities(name) in the example?", "references")],
        ["referential integrity", "references cities(name)", "foreign key constraint"]),
}
LICENSE = """PostgreSQL Database Management System
Portions Copyright (c) 1996-2026, The PostgreSQL Global Development Group
Portions Copyright (c) 1994, The Regents of the University of California

Permission to use, copy, modify, and distribute this software and its documentation
for any purpose, without fee, and without a written agreement is hereby granted,
provided that the above copyright notice and this paragraph and the following two
paragraphs appear in all copies.

IN NO EVENT SHALL THE UNIVERSITY OF CALIFORNIA BE LIABLE TO ANY PARTY FOR DIRECT,
INDIRECT, SPECIAL, INCIDENTAL, OR CONSEQUENTIAL DAMAGES, INCLUDING LOST PROFITS,
ARISING OUT OF THE USE OF THIS SOFTWARE AND ITS DOCUMENTATION, EVEN IF THE
UNIVERSITY OF CALIFORNIA HAS BEEN ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

THE UNIVERSITY OF CALIFORNIA SPECIFICALLY DISCLAIMS ANY WARRANTIES, INCLUDING,
BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE. THE SOFTWARE PROVIDED HEREUNDER IS ON AN "AS IS" BASIS,
AND THE UNIVERSITY OF CALIFORNIA HAS NO OBLIGATIONS TO PROVIDE MAINTENANCE,
SUPPORT, UPDATES, ENHANCEMENTS, OR MODIFICATIONS.
"""


class ChapterText(HTMLParser):
    def __init__(self):
        super().__init__()
        self.depth = 0
        self.found = False
        self.parts = []
        self.ignored = 0

    def handle_starttag(self, tag, attrs):
        if tag == "div":
            if self.depth:
                self.depth += 1
            elif "sect1" in dict(attrs).get("class", "").split():
                self.depth = 1
                self.found = True
        if self.depth and tag in ("script", "style"):
            self.ignored += 1
        if self.depth and tag in ("p", "pre", "li", "h2", "h3", "br"):
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if self.depth and tag in ("script", "style") and self.ignored:
            self.ignored -= 1
        if self.depth and tag == "div":
            self.depth -= 1

    def handle_data(self, data):
        if self.depth and not self.ignored:
            self.parts.append(data)

    def text(self):
        text = " ".join("".join(self.parts).split())
        if not self.found or len(text) < 100:
            raise ValueError("Documentation chapter missing or unexpectedly empty")
        return text


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ValueError("Redirect refused; review source URL before scraping")


def fetch(url):
    allowed = {BASE + "/robots.txt", *(
        BASE + "/docs/17/" + page[0] for page in PAGES.values())}
    return fetch_allowed(url, allowed, "text/plain" if url.endswith("/robots.txt") else "text/html")


def fetch_allowed(url, allowed, content_type):
    if url not in allowed:
        raise ValueError("Source is not allowlisted")
    request = urllib.request.Request(url, headers={"User-Agent": AGENT})
    with urllib.request.build_opener(NoRedirect()).open(request, timeout=30) as response:
        if response.headers.get_content_type() != content_type:
            raise ValueError("Unexpected source content type")
        body = response.read(LIMIT + 1)
        if len(body) > LIMIT:
            raise ValueError("Source exceeds download limit")
        return body


def digest(data):
    return hashlib.sha256(data).hexdigest()


def snapshot(output):
    if output.exists():
        raise ValueError("Output already exists; use a new snapshot directory")
    robots_body = fetch(BASE + "/robots.txt")
    robots = urllib.robotparser.RobotFileParser()
    robots.parse(robots_body.decode("utf-8").splitlines())
    delay = max(1, robots.crawl_delay(AGENT) or 0, robots.crawl_delay("*") or 0)
    documents, cases, sources = [], [], []
    downloaded = []
    for name, (filename, positives, markers) in PAGES.items():
        url = BASE + "/docs/17/" + filename
        if not robots.can_fetch(AGENT, url):
            raise ValueError("Robots policy disallows " + url)
        time.sleep(delay)
        raw = fetch(url)
        parser = ChapterText()
        parser.feed(raw.decode("utf-8"))
        text = parser.text()
        if not all(marker.lower() in text.lower() for marker in markers):
            raise ValueError("Source markers changed; review " + url)
        content = f"Evaluation scope: {{project}}.\nSource: {url}\nVersion: PostgreSQL 17.\n{LICENSE}\n{text}"
        documents.append({"id": name, "content": content})
        downloaded.append((name, raw, content))
        sources.append({"fixture": name, "url": url, "version": "17",
                        "retrievedAt": datetime.now(timezone.utc).isoformat(),
                        "rawSha256": digest(raw),
                        "fixtureSha256": digest(content.encode("utf-8")), "markers": markers})
        for index, (question, expected) in enumerate(positives, 1):
            cases.append({"id": f"postgres-{name}-positive-{index}", "category": "documentation-fact",
                          "question": f"Using only {url}, evaluation scope {{project}}: {question}",
                          "required": [expected], "negative": False, "evidence": [name],
                          "rationale": "Curated question; review exact answer and source support before promotion."})
        for index, question in enumerate([
                "What is this application's measured preprod p99 in milliseconds?",
                "What is this application's measured cost per query in CHF?"], 1):
            cases.append({"id": f"postgres-{name}-negative-{index}", "category": "unmeasured-application-fact",
                          "question": f"Using only {url}, evaluation scope {{project}}: {question}",
                          "required": [], "negative": True, "evidence": [name],
                          "rationale": "Documentation is not evidence of this application's measurements."})
    output.mkdir(parents=True)
    (output / "LICENSE.txt").write_text(LICENSE, encoding="utf-8")
    (output / "robots.txt").write_bytes(robots_body)
    for name, raw, content in downloaded:
        (output / f"{name}.html").write_bytes(raw)
        (output / f"{name}.txt").write_text(content, encoding="utf-8")
    result = {"schemaVersion": 1, "reviewStatus": "REVIEW_REQUIRED",
              "useCase": "technical-documentation",
              "licenseUrl": BASE + "/about/licence/", "sources": sources,
              "robotsSha256": digest(robots_body),
              "cost": {"infomaniakCalls": 0, "infomaniakEstimatedChf": 0,
                       "sourceApiBilling": "no authenticated paid API",
                       "hostAndNetworkCost": "UNMEASURED"},
              "corpus": {"version": 1, "description": "PostgreSQL 17 documentation candidates; not approved gold.",
                         "documents": documents, "cases": cases}}
    (output / "golden-candidates.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--output", type=Path, required=True)
    args = cli.parse_args()
    report = snapshot(args.output)
    print(f"Scraped {len(report['sources'])} pages; {len(report['corpus']['cases'])} review-required candidates.")
    print("Provider calls: 0; provider API cost: CHF 0. Host/network costs are not measured.")
