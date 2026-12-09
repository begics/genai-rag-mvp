"""Verify the Copilot prerequisite without sending issue or repository data."""

import argparse
import asyncio
import json
from tempfile import TemporaryDirectory


MODELS = ("claude-sonnet-5.5", "claude-opus-5.5")
SCHEMA = {
    "type": "object",
    "properties": {"ok": {"type": "boolean"}},
    "required": ["ok"],
    "additionalProperties": False,
}


async def verify(client):
    await client.start()
    try:
        if not (await client.get_auth_status()).isAuthenticated:
            raise RuntimeError("Sign in to GitHub Copilot before running the probe.")
        available = {model.id for model in await client.list_models()}
        missing = set(MODELS) - available
        if missing:
            raise RuntimeError(f"Missing exact Copilot models: {', '.join(sorted(missing))}")
        sessions = set()
        for model in MODELS:
            events = []
            session = await client.create_session(
                model=model, available_tools=[], included_builtin_agents=[],
                enable_config_discovery=False, skip_custom_instructions=True,
                enable_skills=False, enable_file_hooks=False,
                enable_host_git_operations=False, enable_session_store=False,
                enable_session_telemetry=False, request_extensions=False,
                on_event=events.append,
            )
            if session.session_id in sessions:
                raise RuntimeError("Copilot reused a probe session.")
            sessions.add(session.session_id)
            result = await session.send_and_wait(
                "Return JSON with ok set to true.", response_schema=SCHEMA, timeout=25,
            )
            if result is None or json.loads(result.data.content) != {"ok": True}:
                raise RuntimeError(f"Invalid structured response from {model}.")
            if any("tool.execution" in event.type.value for event in events):
                raise RuntimeError(f"Unexpected tool execution by {model}.")
    finally:
        await client.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--authorize-copilot", action="store_true",
                        help="Allow synthetic hosted requests that may consume Copilot usage.")
    if not parser.parse_args().authorize_copilot:
        parser.error("Explicit consent is required: --authorize-copilot")
    from copilot import CopilotClient

    with TemporaryDirectory(prefix="change-brief-probe-") as directory:
        asyncio.run(verify(CopilotClient(working_directory=directory)))
    print("Copilot probe passed for " + " and ".join(MODELS))


if __name__ == "__main__":
    main()