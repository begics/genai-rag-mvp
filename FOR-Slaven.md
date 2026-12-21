# Local MLX Qwen server

## What was added

`scripts/local-models/run-mlx-qwen.sh` starts the installed
`mlx-community/Qwen2.5-Coder-14B-Instruct-4bit` model through MLX-LM's
OpenAI-compatible HTTP server.

Run it from the repository root:

```bash
./scripts/local-models/run-mlx-qwen.sh
```

The default IntelliJ endpoint is:

```text
http://127.0.0.1:8080/v1
```

By default, the server listens only on `127.0.0.1` (loopback), so only the local Mac
can reach it directly. Setting `MLX_LM_HOST=0.0.0.0` makes it listen on all IPv4
interfaces and may expose the API to other machines.

## Configuration

Defaults can be overridden without editing the script:

```bash
MLX_LM_PORT=8081 ./scripts/local-models/run-mlx-qwen.sh
MLX_LM_MODEL=another/mlx-model ./scripts/local-models/run-mlx-qwen.sh
MLX_LM_VENV=/path/to/venv ./scripts/local-models/run-mlx-qwen.sh
```

`MLX_LM_HOST` is also configurable, but should normally remain `127.0.0.1`.
The default virtual environment is `$HOME/.mlx`, because that is where the
existing MLX-LM installation lives on this Mac.

## Why this approach

The existing `python3 -m mlx_lm.chat ...` command only opens an interactive
terminal chat. IntelliJ AI Assistant needs a persistent HTTP server, so the
script uses `python3 -m mlx_lm.server` instead. The server must remain running
while IntelliJ uses the model; stop it with `Ctrl+C`.

The script uses `exec`, allowing the Python server to receive terminal signals
directly and avoiding an extra shell process. It fails with a clear message
when the environment is missing or the machine is not Apple Silicon macOS.

## Verification

The script's shell syntax was checked with `sh -n`. It was also started on an
alternate local port to confirm that MLX-LM loads and listens successfully.
The running process was then stopped explicitly.

To verify a server yourself, use its configured port (default `8080`):

```bash
curl -fsS http://127.0.0.1:8080/v1/models
```

Confirm the returned model list includes the ID printed by the launcher at startup
(`mlx-community/Qwen2.5-Coder-14B-Instruct-4bit` by default).

## Pitfalls

- Port `8080` must not already be used by another process. Choose another port
  with `MLX_LM_PORT` when necessary and use the same port in IntelliJ.
- The terminal session must stay open while the server is in use.
- MLX-LM's server is intended for local development, not production exposure.
- A downloaded model checkpoint is not the same as a running API: the server
  command must run after each reboot.
