# Catalog search design

**Status:** decided 2026-12-19: all 18 sources from `agent-rag-mvp`, full-access accounts only. Plan:
`docs/superpowers/plans/2026-12-19-catalog-search.md`.

## Why

Full-access users want to find open documents in public catalogs and bring them into the Library, as the
`agent-rag-mvp` "Search Catalog" panel does, without leaving the application.

## What it does

- A **Search catalogs** panel in the Library's "Add documents" area: topic, optional author, year range, a source
  choice (a group or one source), results per source, and "Load more".
- Results arrive per source as they come in (server-sent events), then one ranked list: duplicates across catalogs are
  merged (DOI, arXiv id, or normalised title and year) and ordered by reciprocal rank fusion. Filter chips per source,
  sort by best match or newest, and "Searchable full text only".
- Each result shows its source, title, authors, year, a short snippet, "Also in …", and an action:
  **Import** where a licence-checked importer exists (arXiv ids and DOIs, through the existing paper import, which
  checks the licence and sends the file through screening and approval), otherwise **Open** (a link to the source).

## Sources (18)

| Group | Sources | Import |
|---|---|---|
| Scientific papers | arXiv, OpenAlex (open access), Crossref, DOAJ, Europe PMC, Semantic Scholar, Hugging Face Papers | arXiv id or DOI |
| Theses | OpenAlex dissertations, HAL theses | DOI when present |
| Books and reference | Project Gutenberg, Internet Archive, Open Library, LibriVox, Wikipedia, Wikisource | Open only |
| Code and Q&A | GitHub, Stack Overflow | Open only |
| One webpage | An https page the user names; links on it that match the topic | Open only |

Importers for Gutenberg and Internet Archive (public domain or open licences, with an OCR quality check) are a later
step; until then those results link out.

## Rules

- Only full-access accounts: the API is not in `ApiAccessPolicy`'s signed-in lists, the panel shows only when
  `/api/limits` reports `catalogSearch` and the account has full access.
- Off unless the operator enables it (`rag.catalog.enabled`, Compose default true like the paper import). Each search
  sends the topic, author and years to the chosen catalogs; the panel says so.
- Every request goes through the hardened `SafeHttpFetcher` (https only, public addresses only, size caps). The
  webpage source fetches only the page the user typed and only lists https links.
- Each source has a time budget; a slow or failing source is reported and the others continue.
- Responses are parsed with Jackson or the hardened XML parser; all text is rendered as text in the browser.
- Rate limit: 10 searches per minute per account. arXiv requests stay spaced.

## Calls I made

- Results per source: 4 (6 or 10 selectable); "Load more" asks every source for its next page.
- Default choice: Scientific papers, not all 18, to keep each search fast and light on the catalogs.
- No "Index & Ask": imports go through screening and approval, so a question can only follow once approved.
