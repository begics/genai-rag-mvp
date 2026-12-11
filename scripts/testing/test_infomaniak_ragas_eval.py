import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest


MODULE_PATH = (
    Path(__file__).resolve().parents[1]
    / "local-models"
    / "infomaniak_ragas_eval.py"
)
SPEC = importlib.util.spec_from_file_location("infomaniak_ragas_eval", MODULE_PATH)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
SPEC.loader.exec_module(MODULE)


class InfomaniakRagasEvalTest(unittest.TestCase):
    def setUp(self):
        self.environment = os.environ.copy()

    def tearDown(self):
        os.environ.clear()
        os.environ.update(self.environment)

    def test_builds_infomaniak_configuration_without_exposing_key(self):
        os.environ.update(
            {
                "INFOMANIAK_AI_API_KEY": "test-key",
                "INFOMANIAK_AI_PRODUCT_ID": "123",
                "INFOMANIAK_AI_RAGAS_MODEL": "judge-model",
                "INFOMANIAK_AI_REQUEST_TIMEOUT_MS": "120000",
            }
        )
        key, model, endpoint, timeout = MODULE.evaluator_configuration()
        self.assertEqual("test-key", key)
        self.assertEqual("judge-model", model)
        self.assertEqual("https://api.infomaniak.com/2/ai/123/openai/v1", endpoint)
        self.assertEqual(120.0, timeout)

    def test_rejects_invalid_product_and_missing_judge(self):
        os.environ["INFOMANIAK_AI_API_KEY"] = "test-key"
        os.environ["INFOMANIAK_AI_PRODUCT_ID"] = "0"
        os.environ["INFOMANIAK_AI_RAGAS_MODEL"] = "judge-model"
        with self.assertRaises(SystemExit):
            MODULE.evaluator_configuration()

        os.environ.pop("INFOMANIAK_AI_RAGAS_MODEL")
        os.environ.pop("INFOMANIAK_AI_CHAT_MODEL", None)
        os.environ["INFOMANIAK_AI_PRODUCT_ID"] = "123"
        with self.assertRaises(SystemExit):
            MODULE.evaluator_configuration()

    def test_loads_only_exact_ragas_record_shape(self):
        records = [
            {
                "user_input": "Question?",
                "response": "Answer.",
                "retrieved_contexts": ["Evidence."],
                "reference": "Reference.",
            }
        ]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "records.json"
            path.write_text(json.dumps(records), encoding="utf-8")
            self.assertEqual(records, MODULE.load_records(path))
            records[0]["extra"] = "not allowed"
            path.write_text(json.dumps(records), encoding="utf-8")
            with self.assertRaises(SystemExit):
                MODULE.load_records(path)


if __name__ == "__main__":
    unittest.main()
