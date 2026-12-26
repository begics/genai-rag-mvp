"""Containers receive only the variables compose.yaml lists, so every setting a service reads must be listed there."""
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
# Set by the overlay that turns the feature on, fixed in the image, or kept from the service.
ELSEWHERE = {"LANGFUSE_OTEL_AUTHORIZATION", "LANGSMITH_API_KEY", "LANGSMITH_PROJECT", "RAG_CACHE_REDIS_PORT",
             "S3_ACCESS_KEY", "S3_SECRET_KEY",  # each service reads its own from the volume s3-init writes
             "RAG_OTLP_TRACING_ENDPOINT", "RAG_TRACING_SAMPLING_PROBABILITY", "SERVER_PORT"}
SERVICES = {"rag-service": ["rag-service", "shared-spring-common", "shared-docling-client", "shared-libs-and-api"],
            "rag-quality-agent": ["quality-agent"], "security-service": ["security-service", "shared-spring-common"],
            "extractor-service": ["extractor-service", "shared-docling-client"]}


def service_block(name):
    text = (ROOT / "compose.yaml").read_text()
    return re.search(rf"\n  {name}:\n(.*?)(?=\n  [a-z][\w-]*:\n|\n[a-z#])", text, re.S).group(1)


class ComposeEnvironmentTest(unittest.TestCase):
    def test_every_setting_a_service_reads_is_passed_to_it(self):
        for service, modules in SERVICES.items():
            block = service_block(service)
            listed = set(re.findall(r"^      ([A-Z][A-Z0-9_]+):", block, re.M))
            read = set()
            for module in modules:
                for file in (ROOT / "rag-services" / module / "src/main/resources").glob("application*.yml"):
                    read |= set(re.findall(r"\$\{([A-Z][A-Z0-9_]+)[:}]", file.read_text()))
            with self.subTest(service=service):
                self.assertEqual([], sorted(read - listed - ELSEWHERE))

    def test_no_service_receives_a_whole_environment_file(self):
        self.assertNotIn("env_file", (ROOT / "compose.yaml").read_text())

    def test_only_the_storage_setup_receives_the_root_key(self):
        for service in SERVICES:
            with self.subTest(service=service):
                self.assertNotIn("${S3_SECRET_KEY", service_block(service))

    def test_the_virus_scanner_restarts_when_it_dies_and_reloads_within_its_memory_limit(self):
        block = service_block("clamav")
        self.assertIn("restart: unless-stopped", block)
        self.assertRegex(block, r"\n +exec clamd --foreground\n")
        self.assertIn('CLAMD_CONF_ConcurrentDatabaseReload: "no"', block)


if __name__ == "__main__":
    unittest.main()
