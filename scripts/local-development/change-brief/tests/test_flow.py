import json
import unittest
from threading import Barrier

from flow import Brief, Contract, Design, DesignFlow, Needs


class DesignFlowTest(unittest.TestCase):
    def test_no_impact(self):
        def role(name, prompt, schema):
            return json.dumps({"criteria": {"1": "Document behavior"}} if name == "po" else
                              {"detail": "No service impact", "impacts": {"1": []}})

        result = DesignFlow("Fixture", run_role=role).kickoff()
        self.assertEqual(result.active, ())
        self.assertEqual(len(result.skipped), 4)

    def test_parallel_discovery_and_contract_gate(self):
        for disposition in ("supported", "change", "unresolved"):
            with self.subTest(disposition=disposition):
                barrier = Barrier(2, timeout=3)

                def role(name, prompt, schema):
                    inputs = json.loads(prompt[1]["content"])
                    if schema is Brief:
                        output = {"criteria": {"1": "Show upload status"}}
                    elif schema is Design:
                        output = {"detail": "Files page", "impacts": {"1": ["gui"]}}
                    elif schema is Needs:
                        self.assertEqual(inputs["gui"]["detail"], "gui")
                        output = {"interfaces": {"upload": "Return status"}}
                    elif schema is Contract:
                        self.assertEqual(inputs["inventory"]["detail"], "backend")
                        output = {"detail": "Status contract", "dispositions": {"upload": disposition}}
                    else:
                        barrier.wait()
                        output = {"detail": name}
                    return json.dumps(output)

                flow = DesignFlow("Fixture", run_role=role)
                if disposition == "unresolved":
                    with self.assertRaisesRegex(ValueError, "Unresolved API contract"):
                        flow.kickoff()
                else:
                    result = flow.kickoff()
                    self.assertEqual("backend" in result.active, disposition == "change")
                    self.assertIn("e2e", result.active)