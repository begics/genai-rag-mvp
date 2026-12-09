"""Consent-gated, tool-free Copilot transport for role handoffs."""

import asyncio
import json
from tempfile import TemporaryDirectory

from crewai import BaseLLM
from pydantic import PrivateAttr

from probe import MODELS


ROLE_MODELS = dict.fromkeys(("po", "gui", "frontend", "backend", "e2e"), MODELS[0])
ROLE_MODELS.update(dict.fromkeys(("architect", "reviewer"), MODELS[1]))


class CopilotLLM(BaseLLM):
    _factory = PrivateAttr()

    def __init__(self, role, *, authorized=False, client_factory=None):
        if authorized is not True:
            raise ValueError("Explicit per-run Copilot consent is required.")
        super().__init__(model=ROLE_MODELS[role])
        if client_factory is None:
            from copilot import CopilotClient

            client_factory = CopilotClient
        self._factory = client_factory

    def supports_function_calling(self):
        return False

    def call(self, messages, tools=None, callbacks=None, available_functions=None,
             from_task=None, from_agent=None, response_model=None):
        if tools or available_functions:
            raise ValueError("Copilot role sessions do not accept tools.")
        prompt = json.dumps(messages, ensure_ascii=False)
        if len(prompt.encode("utf-8")) > 32_768:
            raise ValueError("Copilot role input exceeds 32 KiB.")
        return asyncio.run(self._send(prompt, response_model))

    async def _send(self, prompt, response_model):
        with TemporaryDirectory(prefix="change-brief-role-") as directory:
            client = self._factory(working_directory=directory)
            await asyncio.wait_for(client.start(), timeout=25)
            try:
                auth = await asyncio.wait_for(client.get_auth_status(), timeout=25)
                if not auth.isAuthenticated:
                    raise RuntimeError("Sign in to GitHub Copilot before starting a role.")
                catalog = await asyncio.wait_for(client.list_models(), timeout=25)
                missing = set(MODELS) - {entry.id for entry in catalog}
                if missing:
                    raise RuntimeError(f"Missing exact Copilot models: {', '.join(sorted(missing))}")
                events = []
                session = await asyncio.wait_for(client.create_session(
                    model=self.model, available_tools=[], included_builtin_agents=[],
                    enable_config_discovery=False, skip_custom_instructions=True,
                    enable_skills=False, enable_file_hooks=False,
                    enable_host_git_operations=False, enable_session_store=False,
                    enable_session_telemetry=False, request_extensions=False,
                    on_event=events.append,
                ), timeout=25)
                response = await session.send_and_wait(
                    prompt, timeout=25,
                    response_schema=response_model.model_json_schema() if response_model else None,
                )
                if any("tool.execution" in event.type.value for event in events):
                    raise RuntimeError("Unexpected Copilot tool execution.")
                if response is None or not response.data.content:
                    raise RuntimeError("Copilot returned no role response.")
                content = response.data.content
                if response_model:
                    response_model.model_validate_json(content)
                return content
            finally:
                await asyncio.wait_for(client.stop(), timeout=25)