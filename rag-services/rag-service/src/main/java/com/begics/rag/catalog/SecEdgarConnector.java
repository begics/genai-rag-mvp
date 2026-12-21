package com.begics.rag.catalog;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** US company filings (10-K, 10-Q, 8-K) from the SEC EDGAR full-text search. Links to the filed document. */
final class SecEdgarConnector implements CatalogConnector {
  private final CatalogHttp http;
  private final URI base;

  SecEdgarConnector(CatalogHttp http, URI base) {
    this.http = http;
    this.base = base;
  }

  @Override
  public CatalogSource source() {
    return CatalogSource.SEC_EDGAR;
  }

  @Override
  public List<CatalogEntry> search(CatalogQuery query) {
    StringBuilder uri = new StringBuilder(base + "?q=" + CatalogHttp.encode(query.combined()) + "&forms=10-K,10-Q,8-K");
    if (query.yearFrom() != null || query.yearTo() != null) {
      uri.append("&dateRange=custom&startdt=").append(query.yearFrom() == null ? 2001 : query.yearFrom())
          .append("-01-01&enddt=").append(query.yearTo() == null ? 2999 : query.yearTo()).append("-12-31");
    }
    if (query.offset() > 0) uri.append("&from=").append(query.offset());
    List<CatalogEntry> entries = new ArrayList<>();
    for (JsonNode hit : http.json(URI.create(uri.toString())).path("hits").path("hits")) {
      if (entries.size() == query.limit()) break;
      JsonNode filing = hit.path("_source");
      String[] id = Connectors.text(hit.path("_id")).split(":", 2);
      String accession = Connectors.text(filing.path("adsh"));
      String cik = Connectors.text(filing.path("ciks")).replaceFirst("^0+", "");
      if (id.length != 2 || !accession.matches("\\d{10}-\\d{2}-\\d{6}") || !cik.matches("\\d{1,10}")
          || !id[1].matches("[A-Za-z0-9._-]{1,200}")) {
        continue;
      }
      String company = Connectors.text(filing.path("display_names")).replaceAll("\\s*\\(CIK \\d+\\)\\s*$", "").strip();
      String form = Connectors.text(filing.path("form"));
      String filed = Connectors.text(filing.path("file_date"));
      entries.add(CatalogEntry.of(source(), accession + ":" + id[1], company + " — " + form + " filed " + filed,
          List.of(), Connectors.year(filed), Connectors.text(filing.path("file_description")),
          "https://www.sec.gov/Archives/edgar/data/" + cik + "/" + accession.replace("-", "") + "/" + id[1],
          CatalogEntry.ImportKind.NONE, null));
    }
    return entries;
  }
}
