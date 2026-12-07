# Business use cases

The application helps a workspace owner turn approved documents into a
searchable knowledge collection and use the resulting evidence in day-to-day
work. The capabilities below describe the current source, not a guarantee
that a particular deployment has been updated. See the [handoff](../HANDOFF.md)
for the latest recorded deployment state.

The How it works landing introduces invoice review and answers from company
documents with visual examples. Separate explanatory
walkthroughs are available to signed-in users; limited accounts cannot use
the restricted application tools. The examples describe potential benefits,
not measured time savings or guaranteed accuracy.

| Use case | Business outcome | User workflow and boundaries |
|---|---|---|
| Answer questions from documents | Find information across a private collection with supporting passages. | Ask the Assistant; it retrieves indexed evidence and returns an answer with sources when available. Check important claims against the original. |
| Research a complex question | Explore a question that may need more than one search. | Use the agent to plan up to three workspace-scoped, read-only searches and produce a sourced response. It does not browse the web. |
| Build a reviewed knowledge collection | Control which material becomes searchable. | Upload files, review AI-screening results, and explicitly approve or reject each document before indexing. Malware scanning precedes extraction, and screening provides indicators, not a safety or fraud verdict. |
| Manage documents | Keep a collection organized and resolve processing failures. | Search and filter files, review job status, retry eligible failed jobs, and delete files; bulk screening and approval are available. |
| Extract invoice fields | Reduce manual collection of invoice details. | Extract supplier, invoice number, dates, currency, and total with supporting quotations from stored text, Markdown, CSV, or readable PDF files. Review values before use; this is not accounting advice or an approval workflow. |
| Search spoken content | Find information in meetings or other recorded material. | Upload supported audio or video, review its transcript and screening results, and approve indexing. Video processing transcribes audio rather than interpreting frames. |
| Separate knowledge collections | Keep projects or personal information in distinct private workspaces. | Create and select a workspace; its owner controls its documents and queries. |
| Monitor and improve the service | Identify operational problems and collect feedback. | Review workspace metrics, feedback, diagnostics, and incident notes; use the recorded improvement settings and events to inform follow-up. |

Typical collections could contain technical documentation, internal policies,
product information, or research metadata. These are examples rather than
built-in data integrations: content must be collected and submitted through
the document workflow; there is no automatic ingestion or scheduled crawling.

## Important limitations

- AI screening, generated answers, citations, transcripts, and invoice fields
  can be incomplete or incorrect. A grounding check is not a factuality
  guarantee, and missing evidence is not proof that a fact is absent.
- Local document conversion does not mean all processing is local: configured
  Infomaniak models receive text for screening and other model tasks, and
  supported media is sent for transcription. Text masking is pattern-based;
  original media is not redacted.
- Metrics reflect recorded requests, not system uptime or a complete quality
  assessment. The Operations page's eligible per-query cost estimates are
  not invoices and may omit calls with unknown prices.
- The UI can be installed as a PWA, but its offline cache is limited to the
  static shell; files, answers, and protected APIs require connectivity.

See the [current architecture](architecture.md) and
[operations guide](operations.md) for technical details and recovery limits.
