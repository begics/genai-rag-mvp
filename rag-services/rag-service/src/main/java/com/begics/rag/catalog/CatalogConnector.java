package com.begics.rag.catalog;

import java.util.List;

/** Searches one public catalog. Throws on any failure; the search service reports it and carries on. */
interface CatalogConnector {
  CatalogSource source();

  List<CatalogEntry> search(CatalogQuery query) throws Exception;
}
