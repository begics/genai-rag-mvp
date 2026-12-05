import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scrape_use_cases import RESEARCH_IDS, SOURCES, SourceText, collect, collect_all, research_text


class ScrapingUseCasesTest(unittest.TestCase):
    def test_nist_extracts_text_region_without_navigation_teasers_or_scripts(self):
        parser = SourceText("regulatory-guidance")
        parser.feed("<nav>PRIVATE NAV</nav><div class='paragraph--type--text'><div><p>" +
                    "voluntary guidance " * 12 + "</p><script>SECRET</script></div></div>"
                    "<article>OTHER MATERIAL</article>")
        text = parser.text()
        self.assertIn("voluntary guidance", text)
        for excluded in ("PRIVATE NAV", "SECRET", "OTHER MATERIAL"):
            self.assertNotIn(excluded, text)

    def test_sqlite_excludes_pre_heading_navigation_and_script(self):
        parser = SourceText("product-information")
        parser.feed("<nav>NAVIGATION</nav><h1>Features</h1><p>" + "public features " * 12 +
                    "</p><script>SECRET</script></body><p>AFTER BODY</p>")
        self.assertNotIn("NAVIGATION", parser.text())
        self.assertNotIn("SECRET", parser.text())
        self.assertNotIn("AFTER BODY", parser.text())

    def record(self, **overrides):
        data = {"id": "https://openalex.org/" + RESEARCH_IDS[0], "title": "Research title",
                "publication_year": 2023, "doi": None, "is_retracted": False,
                "abstract": "MUST NOT BE EXPORTED", "author": "MUST NOT BE EXPORTED"}
        data.update(overrides)
        return json.dumps(data).encode()

    def test_research_metadata_is_not_a_paper_body_or_author_profile(self):
        text, positives = research_text(self.record())
        self.assertIn("Publication year: 2023", text)
        self.assertNotIn("MUST NOT BE EXPORTED", text)
        self.assertEqual("2023", positives[1][1])

    def test_rejects_retracted_missing_wrong_identity_and_invalid_research_year(self):
        for override in ({"is_retracted": True}, {"is_retracted": None}, {"title": ""},
                         {"publication_year": True}, {"publication_year": 9999}, {"id": "unknown"}):
            with self.subTest(override=override), self.assertRaises(ValueError):
                research_text(self.record(**override))

    def test_all_three_new_profiles_emit_balanced_candidates_and_provenance(self):
        for profile, config in SOURCES.items():
            def fetch(url, allowed, content_type):
                self.assertIn(url, allowed)
                if url.endswith("robots.txt"):
                    return b"User-agent: *\nDisallow: /admin/\n"
                if url == config["licenseUrl"]:
                    return b"<html>License terms</html>"
                if profile == "research-metadata":
                    identifier = next(identifier for identifier in RESEARCH_IDS if identifier in url)
                    return self.record(id="https://openalex.org/" + identifier)
                text = " ".join(config["markers"]) + " verified public content " * 10
                return (("<div class='paragraph--type--text'>" + text + "</div>")
                        if profile == "regulatory-guidance" else "<h1>Features</h1>" + text).encode()
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / profile
                with patch("scrape_use_cases.fetch_allowed", side_effect=fetch), patch("scrape_use_cases.time.sleep"):
                    report = collect(profile, output)
                    with self.assertRaises(ValueError):
                        collect(profile, output)
                count = len(config["urls"])
                self.assertEqual(count * 4, len(report["corpus"]["cases"]))
                self.assertEqual(count * 2, sum(case["negative"] for case in report["corpus"]["cases"]))
                self.assertEqual("REVIEW_REQUIRED", report["reviewStatus"])
                self.assertTrue((output / "license.html").is_file())
                for source in report["sources"]:
                    self.assertRegex(source["rawSha256"], "^[a-f0-9]{64}$")
                    self.assertRegex(source["fixtureSha256"], "^[a-f0-9]{64}$")
                    self.assertTrue(source["retrievedAt"])
                    self.assertIn(config["notice"],
                                  (output / (source["fixture"] + ".txt")).read_text())

    def test_robots_denial_never_fetches_content_or_persists_snapshot(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "snapshot"
            with patch("scrape_use_cases.fetch_allowed", return_value=b"User-agent: *\nDisallow: /\n") as fetch, \
                    patch("scrape_use_cases.time.sleep"):
                with self.assertRaises(ValueError):
                    collect("product-information", output)
            self.assertEqual(1, fetch.call_count)
            self.assertFalse(output.exists())

    def test_changed_markers_never_become_golden_candidates(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "snapshot"
            with patch("scrape_use_cases.fetch_allowed", side_effect=[
                    b"User-agent: *\nDisallow:\n", b"License",
                    ("<h1>Features</h1>" + "changed source " * 20).encode()]), \
                    patch("scrape_use_cases.time.sleep"):
                with self.assertRaises(ValueError):
                    collect("product-information", output)
            self.assertFalse(output.exists())

    def test_research_response_cannot_swap_two_allowed_record_identities(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "snapshot"
            with patch("scrape_use_cases.fetch_allowed", side_effect=[
                    b"User-agent: *\nAllow: /\n", b"User-agent: *\nAllow: /\n",
                    b"License", self.record(id="https://openalex.org/" + RESEARCH_IDS[1])]), \
                    patch("scrape_use_cases.time.sleep"):
                with self.assertRaises(ValueError):
                    collect("research-metadata", output)
            self.assertFalse(output.exists())


    def test_a_failed_category_publishes_no_partial_all_category_snapshot(self):
        def fake(profile, target):
            if profile == "second":
                raise ValueError("source changed")
            target.mkdir(parents=True)
            (target / "golden-candidates.json").write_text("{}")
            return {"sources": [], "corpus": {"cases": []}}
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "snapshot"
            with patch("scrape_use_cases.collect", side_effect=fake):
                with self.assertRaises(ValueError):
                    collect_all(["first", "second"], output)
                self.assertEqual([], list(Path(directory).iterdir()))
                self.assertEqual(["first"], list(collect_all(["first"], output)))
                self.assertTrue((output / "first" / "golden-candidates.json").is_file())
                with self.assertRaises(ValueError):
                    collect_all(["first"], output)


if __name__ == "__main__":
    unittest.main()
