"""Publishing, pulling and pruning the application images, against a stub docker: no registry and no network."""
import os
import pathlib
import re
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
PREFIX = "ghcr.io/owner/app"
IMAGES = [line.split() for line in (ROOT / "scripts/ci/images.txt").read_text().splitlines()
          if line and not line.startswith("#")]
STUB = r'''#!/bin/sh
echo "$*" >> "$CALLS"
case "$1" in
  login) cat > /dev/null ;;
  pull) case "$*" in *"$MISSING"*) exit 1 ;; esac ;;
  inspect) for last; do :; done; echo "other/name@sha256:0"; echo "${last%:*}@sha256:new" ;;
  images) cat "$LISTING" ;;
esac
'''


class ImagesTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.dir = pathlib.Path(folder.name)
        (self.dir / "bin").mkdir()
        (self.dir / "bin/docker").write_text(STUB)
        (self.dir / "bin/docker").chmod(0o755)
        (self.dir / "scripts").symlink_to(ROOT / "scripts")

    def run_script(self, script, *arguments, missing="nothing"):
        environment = {"PATH": f"{self.dir}/bin:{os.environ['PATH']}", "CALLS": str(self.dir / "calls"),
                       "LISTING": str(self.dir / "listing"), "MISSING": missing, "GITHUB_REPOSITORY": "Owner/App",
                       "GITHUB_SHA": "abc", "GITHUB_ACTOR": "someone", "GITHUB_TOKEN": "secret-token"}
        result = subprocess.run(["sh", str(ROOT / script), *arguments], cwd=self.dir, env=environment, text=True,
                                capture_output=True)
        calls = self.dir / "calls"
        return result, calls.read_text().splitlines() if calls.exists() else []

    def test_every_image_compose_builds_is_published(self):
        built = re.findall(r"image: \$\{(\w+):-(\S+)\}\n    build:", (ROOT / "compose.yaml").read_text())
        self.assertEqual(sorted(built), sorted((variable, local) for _, variable, local in IMAGES))

    def test_the_candidate_is_the_local_image_and_the_token_stays_out_of_the_command_line(self):
        result, calls = self.run_script("scripts/ci/publish-images.sh", "candidate")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(f"tag genai-rag-mvp:local {PREFIX}/rag-service:ci-abc", calls)
        self.assertEqual(len(IMAGES), sum(call.startswith("push ") for call in calls))
        self.assertNotIn("secret-token", "\n".join(calls) + result.stdout + result.stderr)
        self.assertEqual("logout ghcr.io", calls[-1])

    def test_a_release_only_adds_a_tag_to_the_candidate(self):
        result, calls = self.run_script("scripts/ci/publish-images.sh", "release")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn(f"buildx imagetools create --tag {PREFIX}/keycloak:abc {PREFIX}/keycloak:ci-abc", calls)
        self.assertFalse([call for call in calls if call.startswith(("push", "build "))])

    def test_a_pull_records_every_image_by_digest(self):
        result, _ = self.run_script("scripts/ops/pull-images.sh", PREFIX, "abc")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([f"{variable}={PREFIX}/{service}@sha256:new" for service, variable, _ in IMAGES],
                         (self.dir / "images.env").read_text().splitlines())

    def test_a_missing_image_fails_and_leaves_the_file_alone(self):
        (self.dir / "images.env").write_text("before\n")
        result, _ = self.run_script("scripts/ops/pull-images.sh", PREFIX, "abc", missing="frontend")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("before\n", (self.dir / "images.env").read_text())

    def test_pruning_removes_only_this_registrys_images_that_no_release_names(self):
        (self.dir / "listing").write_text(f"{PREFIX}/frontend new sha256:new\n{PREFIX}/frontend old sha256:old\n"
                                          f"{PREFIX}/frontend <none> sha256:older\nredis 8 sha256:redis\n")
        (self.dir / "images.env").write_text(f"FRONTEND_IMAGE={PREFIX}/frontend@sha256:new\n")
        result, calls = self.run_script("scripts/ops/pull-images.sh", "--prune", PREFIX, "images.env", "missing.env")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({f"rmi {PREFIX}/frontend:old", f"rmi {PREFIX}/frontend@sha256:older"},
                         {call for call in calls if call.startswith("rmi")})

    def test_pruning_without_a_file_to_keep_removes_nothing(self):
        (self.dir / "listing").write_text(f"{PREFIX}/frontend old sha256:old\n")
        result, calls = self.run_script("scripts/ops/pull-images.sh", "--prune", PREFIX, "missing.env")
        self.assertNotEqual(0, result.returncode)
        self.assertFalse([call for call in calls if call.startswith("rmi")])


if __name__ == "__main__":
    unittest.main()
