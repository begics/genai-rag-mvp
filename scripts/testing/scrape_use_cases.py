"""Collect bounded public RAG sources; all generated golden cases require review."""
import argparse
import json
import shutil
import tempfile
import time
import urllib.robotparser
from datetime import datetime, timezone
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit

from scrape_postgres_docs import AGENT, digest, fetch_allowed, snapshot as postgres_snapshot

NIST_URL = "https://www.nist.gov/itl/ai-risk-management-framework"
SQLITE_URL = "https://www.sqlite.org/features.html"
RESEARCH_IDS = ("W4389519118", "W4410705984", "W4402670290")
RESEARCH_URLS = tuple(
    "https://api.openalex.org/works/" + identifier +
    "?select=id,title,publication_year,doi,is_retracted" for identifier in RESEARCH_IDS)
SOURCES = {
    "regulatory-guidance": {
        "urls": (NIST_URL,), "licenseUrl": "https://www.nist.gov/open/license",
        "notice": "Source: National Institute of Standards and Technology, AI Risk Management Framework. "
                  "Republished courtesy of the National Institute of Standards and Technology. "
                  "Text extraction changes formatting; extraction date is recorded per source. "
                  "Guidance is voluntary, not a law or a compliance determination. "
                  "NIST provides this work AS IS without warranty; see the preserved license terms.",
        "markers": ("intended for voluntary use", "January 26, 2023"),
        "positives": (("Is the AI RMF intended for mandatory or voluntary use?", "voluntary"),
                      ("On what date was the Framework released?", "January 26, 2023")),
    },
    "product-information": {
        "urls": (SQLITE_URL,), "licenseUrl": "https://www.sqlite.org/copyright.html",
        "notice": "SQLite documentation is dedicated to the public domain. Source: SQLite authors. "
                  "This is a snapshot of documented product capabilities, not an application benchmark.",
        "markers": ("Zero-configuration", "single cross-platform disk file"),
        "positives": (("Does SQLite require setup or administration according to this features page?", "no"),
                      ("How many cross-platform disk files store a complete database?", "single")),
    },
    "research-metadata": {
        "urls": RESEARCH_URLS, "licenseUrl": "https://openalex.org/about",
        "notice": "Source: OpenAlex; catalog metadata is CC0. Only titles, publication years, identifiers "
                  "and retraction flags are collected. No abstracts or paper bodies are copied. "
                  "Metadata is not evidence of a paper's findings or scientific correctness. "
                  "Single-record API lookups are documented as free; actual account billing is unmeasured.",
    },
}


class SourceText(HTMLParser):
    """Extract only NIST's text paragraph or SQLite's content following its heading."""
    def __init__(self, profile):
        super().__init__()
        self.profile = profile
        self.depth = 0
        self.active = False
        self.ignored = 0
        self.parts = []

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if self.profile == "product-information" and tag == "h1":
            self.active = True
        if self.profile == "regulatory-guidance" and tag == "div":
            if self.depth:
                self.depth += 1
            elif "paragraph--type--text" in attributes.get("class", "").split():
                self.depth = 1
                self.active = True
        if tag in ("script", "style"):
            self.ignored += 1
        if self.active and tag in ("p", "li", "h1", "h2", "br"):
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag in ("script", "style") and self.ignored:
            self.ignored -= 1
        if self.profile == "regulatory-guidance" and tag == "div" and self.depth:
            self.depth -= 1
            if not self.depth:
                self.active = False
        if tag == "body":
            self.active = False

    def handle_data(self, text):
        if self.active and not self.ignored:
            self.parts.append(text)

    def text(self):
        result = " ".join("".join(self.parts).split())
        if len(result) < 100:
            raise ValueError("Missing source content boundary")
        return result


def research_text(raw):
    record = json.loads(raw)
    if record.get("id") not in {"https://openalex.org/" + item for item in RESEARCH_IDS}:
        raise ValueError("Unexpected research record identity")
    if not isinstance(record.get("title"), str) or not record["title"].strip():
        raise ValueError("Missing research title")
    year = record.get("publication_year")
    if type(year) is not int or not 1900 <= year <= datetime.now(timezone.utc).year:
        raise ValueError("Invalid research publication year")
    if type(record.get("is_retracted")) is not bool:
        raise ValueError("Missing research retraction state")
    if record["is_retracted"]:
        raise ValueError("Retracted research cannot enter this corpus")
    text = (f"OpenAlex record: {record['id']}. Title: {record['title']}. "
            f"Publication year: {year}. DOI: {record.get('doi') or 'not provided'}. "
            "Retraction flag: false. No abstract, full text or experimental results are supplied.")
    return text, (("What title does this catalog record give?", record["title"]),
                  ("What publication year does this catalog record give?", str(year)))


def cases_for(fixture, url, positives):
    result = []
    for index, (question, expected) in enumerate(positives, 1):
        result.append({"id": fixture + "-positive-" + str(index), "category": "public-source-fact",
                       "question": f"Using only {url}, evaluation scope {{project}}: {question}",
                       "required": [expected], "negative": False, "evidence": [fixture],
                       "rationale": "Review the expected answer against the pinned source before approval."})
    for index, question in enumerate((
            "What is this RAG application's measured preprod p99 in milliseconds?",
            "What is this RAG application's measured production cost per query in CHF?"), 1):
        result.append({"id": fixture + "-negative-" + str(index), "category": "unmeasured-application-fact",
                       "question": f"Using only {url}, evaluation scope {{project}}: {question}",
                       "required": [], "negative": True, "evidence": [fixture],
                       "rationale": "Public guidance, product claims and metadata are not application measurements."})
    return result


def collect(profile, output):
    if output.exists():
        raise ValueError("Refusing to overwrite a source snapshot")
    if profile == "technical-documentation":
        return postgres_snapshot(output)
    config = SOURCES[profile]
    roots = {f"{urlsplit(url).scheme}://{urlsplit(url).netloc}"
             for url in (*config["urls"], config["licenseUrl"])}
    robot_urls = {root + "/robots.txt" for root in roots}
    allowed = set(config["urls"]) | robot_urls | {config["licenseUrl"]}
    policies = {}
    for url in sorted(robot_urls):
        body = fetch_allowed(url, allowed, "text/plain")
        parser = urllib.robotparser.RobotFileParser()
        parser.parse(body.decode("utf-8").splitlines())
        policies[urlsplit(url).netloc] = (parser, body)
        time.sleep(1)
    # Preserve actual license/source conditions with each snapshot, not a silent legal default.
    license_policy = policies[urlsplit(config["licenseUrl"]).netloc][0]
    if not license_policy.can_fetch(AGENT, config["licenseUrl"]):
        raise ValueError("Robots policy disallows license page")
    time.sleep(max(1, license_policy.crawl_delay(AGENT) or 0, license_policy.crawl_delay("*") or 0))
    license_body = fetch_allowed(config["licenseUrl"], allowed, "text/html")
    documents, cases, sources, files = [], [], [], []
    for index, url in enumerate(config["urls"], 1):
        policy, robots_body = policies[urlsplit(url).netloc]
        if not policy.can_fetch(AGENT, url):
            raise ValueError("Robots policy disallows " + url)
        time.sleep(max(1, policy.crawl_delay(AGENT) or 0, policy.crawl_delay("*") or 0))
        raw = fetch_allowed(url, allowed, "application/json" if profile == "research-metadata" else "text/html")
        if profile == "research-metadata":
            text, positives = research_text(raw)
            if json.loads(raw)["id"].rsplit("/", 1)[-1] != urlsplit(url).path.rsplit("/", 1)[-1]:
                raise ValueError("Research record does not match the requested source")
        else:
            parser = SourceText(profile)
            parser.feed(raw.decode("utf-8"))
            text = parser.text()
            if not all(marker.lower() in text.lower() for marker in config["markers"]):
                raise ValueError("Source content changed; review " + url)
            positives = config["positives"]
        fixture = profile + "-" + str(index)
        timestamp = datetime.now(timezone.utc).isoformat()
        content = (f"Evaluation scope: {{project}}.\nSource: {url}\nRetrieved at: {timestamp}\n"
                   f"Evidence scope: {profile} snapshot, not application measurements.\n"
                   f"{config['notice']}\n{text}")
        documents.append({"id": fixture, "content": content})
        cases.extend(cases_for(fixture, url, positives))
        sources.append({"fixture": fixture, "url": url, "retrievedAt": timestamp,
                        "sourceVersion": "retrieval-time snapshot; not a fixed product or legal version",
                        "rawSha256": digest(raw), "fixtureSha256": digest(content.encode()),
                        "robotsSha256": digest(robots_body), "licenseUrl": config["licenseUrl"]})
        files.append((fixture, raw, content))
    report = {"schemaVersion": 1, "reviewStatus": "REVIEW_REQUIRED", "useCase": profile,
              "licenseUrl": config["licenseUrl"], "licenseSha256": digest(license_body),
              "sources": sources, "cost": {"infomaniakCalls": 0, "infomaniakEstimatedChf": 0,
              "sourceApiBilling": "UNMEASURED" if profile == "research-metadata" else "no authenticated paid API",
              "hostAndNetworkCost": "UNMEASURED"},
              "corpus": {"version": 1, "description": config["notice"], "documents": documents, "cases": cases}}
    output.mkdir(parents=True)
    (output / "SOURCE-NOTICE.txt").write_text(config["notice"] + "\n", encoding="utf-8")
    (output / "license.html").write_bytes(license_body)
    for index, (_, body) in enumerate(policies.values(), 1):
        (output / f"robots-{index}.txt").write_bytes(body)
    for fixture, raw, content in files:
        (output / (fixture + (".json" if profile == "research-metadata" else ".html"))).write_bytes(raw)
        (output / (fixture + ".txt")).write_text(content, encoding="utf-8")
    (output / "golden-candidates.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    return report


def collect_all(profiles, output):
    """Publish the requested snapshots together; a failed category leaves nothing behind."""
    if output.exists():
        raise ValueError("Refusing to overwrite a source snapshot")
    staging = Path(tempfile.mkdtemp(prefix=output.name + ".partial-", dir=output.parent))
    try:
        reports = {profile: collect(profile, staging / profile) for profile in profiles}
        staging.rename(output)
    except BaseException:
        shutil.rmtree(staging, ignore_errors=True)
        raise
    return reports


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--use-case", choices=["all", "technical-documentation", *SOURCES], required=True)
    cli.add_argument("--output", type=Path, required=True)
    args = cli.parse_args()
    profiles = ["technical-documentation", *SOURCES] if args.use_case == "all" else [args.use_case]
    for profile, report in collect_all(profiles, args.output).items():
        print(profile, len(report["sources"]), "sources;", len(report["corpus"]["cases"]),
              "REVIEW_REQUIRED candidates; no Infomaniak calls.")
