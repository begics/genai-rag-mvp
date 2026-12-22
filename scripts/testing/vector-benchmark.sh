#!/bin/sh
# Runs the opt-in P7 vector search benchmark (ANN ef_search sweep, Matryoshka truncation, and permission-filter
# recall/leak check) via MultiWorkspaceVectorSearchIT against a Testcontainers pgvector database.
# Makes no LLM or paid provider calls. Writes rag-services/rag-service/target/vector-search-benchmark-report.json.
# Pass --dry-run to print the configuration and Maven command without starting Docker.
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)
cd "$root"

dry_run=0
if [ "${1:-}" = "--dry-run" ]; then
  dry_run=1
fi

export RAG_MULTI_WORKSPACE=1
export RAG_MULTI_WORKSPACE_COUNT="${RAG_MULTI_WORKSPACE_COUNT:-30}"
export RAG_MULTI_WORKSPACE_CHUNKS="${RAG_MULTI_WORKSPACE_CHUNKS:-600}"
export RAG_VECTOR_BENCH_DIMENSIONS="${RAG_VECTOR_BENCH_DIMENSIONS:-800}"
export RAG_VECTOR_BENCH_EF_SEARCH="${RAG_VECTOR_BENCH_EF_SEARCH:-10,40,100,200}"
export RAG_VECTOR_BENCH_TRUNCATIONS="${RAG_VECTOR_BENCH_TRUNCATIONS:-256,512,800}"

echo "Vector search benchmark configuration:"
echo "  RAG_MULTI_WORKSPACE_COUNT=${RAG_MULTI_WORKSPACE_COUNT}"
echo "  RAG_MULTI_WORKSPACE_CHUNKS=${RAG_MULTI_WORKSPACE_CHUNKS}"
echo "  RAG_VECTOR_BENCH_DIMENSIONS=${RAG_VECTOR_BENCH_DIMENSIONS}"
echo "  RAG_VECTOR_BENCH_EF_SEARCH=${RAG_VECTOR_BENCH_EF_SEARCH}"
echo "  RAG_VECTOR_BENCH_TRUNCATIONS=${RAG_VECTOR_BENCH_TRUNCATIONS}"
echo "  report=${root}/rag-services/rag-service/target/vector-search-benchmark-report.json"

maven_flags="-Dit.test=MultiWorkspaceVectorSearchIT -Dfailsafe.failIfNoSpecifiedTests=false -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Djacoco.skip=true"

if [ "$dry_run" -eq 1 ]; then
  echo "DRY RUN: ./mvnw -B -pl rag-services/rag-service -am verify $maven_flags"
  exit 0
fi

# Build the sibling modules (-am) and run only this IT; unit tests and the coverage gate are skipped because a
# single-IT run cannot meet it.
# shellcheck disable=SC2086
./mvnw -B -pl rag-services/rag-service -am verify $maven_flags
