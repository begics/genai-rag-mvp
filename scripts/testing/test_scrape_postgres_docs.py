import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from scrape_postgres_docs import BASE, PAGES, ChapterText, fetch, snapshot


class DocumentationScraperTest(unittest.TestCase):
    def test_extracts_chapter_without_navigation_or_scripts(self):
        parser = ChapterText()
        parser.feed("<nav>PRIVATE NAV</nav><div class='sect1'><h2>Title</h2><div>"
                    "<p>" + "evidence &amp; facts " * 12 + "</p>"
                    "<script>DO NOT INCLUDE</script></div></div><footer>FOOTER</footer>")
        text = parser.text()
        self.assertIn("evidence & facts", text)
        for excluded in ("PRIVATE NAV", "DO NOT INCLUDE", "FOOTER"):
            self.assertNotIn(excluded, text)

    def test_missing_chapter_and_non_allowlisted_url_fail(self):
        parser = ChapterText()
        parser.feed("<p>not a chapter</p>")
        with self.assertRaises(ValueError):
            parser.text()
        with self.assertRaises(ValueError):
            fetch("http://127.0.0.1/private")

    def test_snapshot_has_balanced_candidates_hashes_license_and_no_overwrite(self):
        def fixture(url):
            if url.endswith("robots.txt"):
                return b"User-agent: *\nDisallow: /admin/\n"
            markers = next(page[2] for page in PAGES.values() if url.endswith(page[0]))
            return ("<div class='sect1'><p>" + " ".join(markers) +
                    " verified documentation " * 10 + "</p></div>").encode()
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "snapshot"
            with patch("scrape_postgres_docs.fetch", side_effect=fixture), patch("scrape_postgres_docs.time.sleep"):
                report = snapshot(output)
                with self.assertRaises(ValueError):
                    snapshot(output)
            self.assertEqual("REVIEW_REQUIRED", report["reviewStatus"])
            self.assertEqual(3, len(report["sources"]))
            self.assertEqual(12, len(report["corpus"]["cases"]))
            self.assertEqual(6, sum(case["negative"] for case in report["corpus"]["cases"]))
            self.assertIn("Permission to use", (output / "LICENSE.txt").read_text())
            for source in report["sources"]:
                self.assertRegex(source["fixtureSha256"], "^[a-f0-9]{64}$")
                self.assertTrue(source["url"].startswith(BASE + "/docs/17/"))
                self.assertIn((output / "LICENSE.txt").read_text(),
                              (output / (source["fixture"] + ".txt")).read_text())
            self.assertEqual(0, report["cost"]["infomaniakCalls"])

    def test_denied_robots_and_changed_markers_write_no_snapshot(self):
        with tempfile.TemporaryDirectory() as directory:
            for robots in (b"User-agent: *\nDisallow: /\n", b"User-agent: *\nDisallow:\n"):
                output = Path(directory) / "snapshot"
                with patch("scrape_postgres_docs.fetch", side_effect=[
                        robots, b"<div class='sect1'>" + b"changed text " * 30 + b"</div>"]), \
                        patch("scrape_postgres_docs.time.sleep"):
                    with self.assertRaises(ValueError):
                        snapshot(output)
                self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
