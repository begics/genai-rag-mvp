#!/usr/bin/env bash
# Asks the local Ollama chat model who it is and prints both the model's own
# answer and the model name reported in the API response metadata.
# The metadata is the reliable source; the self-reported answer can be wrong.
#
# Usage: ./scripts/local-development/ask-model-identity.sh [model] [base-url]
set -euo pipefail

MODEL="${1:-${RAG_OLLAMA_CHAT_MODEL:-gemma4:12b-mlx}}"
BASE_URL="${2:-${RAG_OLLAMA_BASE_URL:-http://localhost:11434}}"
# Containers use host.docker.internal; from the host that is localhost.
BASE_URL="${BASE_URL/host.docker.internal/localhost}"

payload=$(python3 - "$MODEL" <<'PY'
import json, sys
print(json.dumps({
    "model": sys.argv[1],
    "stream": False,
    "messages": [{"role": "user", "content": "Which model are you? Answer in one short sentence."}],
}))
PY
)

response=$(curl -sS --max-time 120 -H 'Content-Type: application/json' \
  -d "$payload" "${BASE_URL}/api/chat")

python3 - "$response" <<'PY'
import json, sys
data = json.loads(sys.argv[1])
if "error" in data:
    sys.exit(f"Ollama error: {data['error']}")
print(f"Model (response metadata): {data.get('model')}")
print(f"Model says: {data.get('message', {}).get('content', '').strip()}")
PY
