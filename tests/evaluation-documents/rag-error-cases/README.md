# Synthetic RAG error-case documents

These are deliberately authored test documents, not real customer records.
They exercise conflict detection, stale-version handling, abstention when a
fact is missing, and uncertainty caused by OCR ambiguity. The paired
`ragas-questions.json` defines the expected behavior and source for each case.

They are added only to the local RAGAS run alongside
`tests/evaluation-documents/hslu/`; they are
not part of the ordinary HSLU Promptfoo evaluation.
