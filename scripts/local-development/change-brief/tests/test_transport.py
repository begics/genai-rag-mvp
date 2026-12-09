import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock

from pydantic import BaseModel

from probe import MODELS
from transport import CopilotLLM


class Result(BaseModel):
    detail: str


class TransportTest(unittest.TestCase):
    def setUp(self):
        self.session = SimpleNamespace(send_and_wait=AsyncMock(return_value=SimpleNamespace(
            data=SimpleNamespace(content='{"detail":"fixture"}'),
        )))
        self.client = SimpleNamespace(
            start=AsyncMock(), stop=AsyncMock(),
            get_auth_status=AsyncMock(return_value=SimpleNamespace(isAuthenticated=True)),
            list_models=AsyncMock(return_value=[SimpleNamespace(id=model) for model in MODELS]),
            create_session=AsyncMock(return_value=self.session),
        )
        self.factory = Mock(return_value=self.client)

    def test_routing_and_structured_response(self):
        for role, model in [(role, MODELS[0]) for role in
                            ("po", "gui", "frontend", "backend", "e2e")] + [
                                ("architect", MODELS[1]), ("reviewer", MODELS[1])]:
            transport = CopilotLLM(role, authorized=True, client_factory=self.factory)
            self.assertEqual(transport.call("fixture", response_model=Result), '{"detail":"fixture"}')
            options = self.client.create_session.call_args.kwargs
            self.assertEqual(options["model"], model)
            self.assertEqual(options["available_tools"], [])
            self.assertFalse(options["enable_config_discovery"])
            self.assertEqual(self.session.send_and_wait.call_args.kwargs["response_schema"],
                             Result.model_json_schema())
        self.assertEqual(self.client.create_session.await_count, 7)

    def test_no_consent_or_tools(self):
        with self.assertRaisesRegex(ValueError, "consent"):
            CopilotLLM("po", client_factory=self.factory)
        transport = CopilotLLM("po", authorized=True, client_factory=self.factory)
        with self.assertRaisesRegex(ValueError, "tools"):
            transport.call("fixture", tools=[{}])
        self.factory.assert_not_called()

    def test_missing_model_blocks_sending(self):
        self.client.list_models.return_value.pop()
        transport = CopilotLLM("po", authorized=True, client_factory=self.factory)
        with self.assertRaisesRegex(RuntimeError, "Missing exact"):
            transport.call("fixture")
        self.session.send_and_wait.assert_not_awaited()
        self.client.stop.assert_awaited_once()

    def test_provider_error_does_not_retry(self):
        self.session.send_and_wait.side_effect = RuntimeError("fixture failure")
        transport = CopilotLLM("po", authorized=True, client_factory=self.factory)
        with self.assertRaisesRegex(RuntimeError, "fixture failure"):
            transport.call("fixture")
        self.session.send_and_wait.assert_awaited_once()
        self.client.stop.assert_awaited_once()