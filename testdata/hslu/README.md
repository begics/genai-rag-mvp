# HSLU evaluation corpus

These are local evaluation fixtures copied from the `begics/hslu-cas-llm-ai`
repository with the repository owner's authorization. The manifest limits the
live evaluation to five files and four upload formats: Markdown, CSV, PDF, and
PNG. The full M2 study guide is retained as a reference copy; live evaluation
and RAGAS use the compact `m2-rag-study-guide-eval.md` retrieval excerpt so
local screening remains practical. Keep the corpus synthetic/public and do not
add credentials, private documents, or unrelated course material.

The AgentDojo CSV retains its upstream attribution: Debenedetti et al.,
“AgentDojo,” NeurIPS 2024 Datasets & Benchmarks,
<https://arxiv.org/abs/2406.13352>. The remaining files are course learning
materials and a course architecture graphic. The guardrails PDF is by Max
Buckley; the other corpus documents and graphic are from the repository's
course notes.

`ragas-questions.json` contains one grounded reference question per fixture.
The local RAGAS command uses these to capture actual app answers and retrieved
passages before scoring them with the local MLX evaluator.
