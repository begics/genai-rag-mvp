package com.begics.rag.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import org.junit.jupiter.api.Test;

/** OpenReview, Hugging Face datasets and swisscovery against their real response shapes. */
class ResearchCatalogConnectorsTest {
  private static CatalogQuery query(String topic, int page) {
    return new CatalogQuery(topic, "", null, null, 2, page, null);
  }

  @Test
  void openReviewReadsWrappedFieldsLinksTheForumAndPagesByOffset() {
    var http = new FakeHttp("""
        {"count":2,"notes":[
          {"id":"abcDEF123","forum":"abcDEF123","pdate":1717200000000,"cdate":1716000000000,
           "content":{"title":{"value":"Dense Retrieval at Scale"},"authors":{"value":["Ada Li","Bo Chen"]},
                      "venue":{"value":"ICLR 2024 Poster"},"abstract":{"value":"We study dense retrieval."}}},
          {"id":"bad id!","forum":"bad id!","content":{"title":{"value":"Ignored"}}}]}""");

    var notes = new OpenReviewConnector(http, URI.create("https://api2.openreview.net/notes/search"))
        .search(query("dense retrieval", 2));

    assertThat(http.last()).contains("term=dense retrieval").contains("source=forum").contains("limit=2&offset=2");
    assertThat(notes).singleElement().satisfies(note -> {
      assertThat(note.id()).isEqualTo("abcDEF123");
      assertThat(note.title()).isEqualTo("Dense Retrieval at Scale");
      assertThat(note.authors()).containsExactly("Ada Li", "Bo Chen");
      assertThat(note.year()).isEqualTo(2024);
      assertThat(note.snippet()).isEqualTo("ICLR 2024 Poster · We study dense retrieval.");
      assertThat(note.url()).isEqualTo("https://openreview.net/forum?id=abcDEF123");
      assertThat(note.importKind()).isEqualTo(CatalogEntry.ImportKind.NONE);
    });
  }

  @Test
  void huggingFaceDatasetsSkipsPrivateOrOddIdsAndShowsDownloads() {
    var http = new FakeHttp("""
        [{"id":"BeIR/scifact","author":"BeIR","createdAt":"2022-06-05T10:00:00.000Z","downloads":1500,
          "description":"SciFact retrieval benchmark."},
         {"id":"someone/secret","private":true,"downloads":3},
         {"id":"../escape","downloads":3}]""");

    var datasets = new HuggingFaceDatasetsConnector(http, URI.create("https://huggingface.co/api/datasets"))
        .search(query("scifact", 1));

    assertThat(http.last()).contains("search=scifact").contains("sort=downloads&direction=-1").contains("limit=2");
    assertThat(datasets).singleElement().satisfies(dataset -> {
      assertThat(dataset.title()).isEqualTo("BeIR/scifact");
      assertThat(dataset.authors()).containsExactly("BeIR");
      assertThat(dataset.year()).isEqualTo(2022);
      assertThat(dataset.snippet()).isEqualTo("1500 downloads · SciFact retrieval benchmark.");
      assertThat(dataset.url()).isEqualTo("https://huggingface.co/datasets/BeIR/scifact");
    });
    assertThat(CatalogSource.PAGED_ONCE).contains(CatalogSource.HF_DATASETS);
  }

  private static final String MARC = """
      <?xml version="1.0" encoding="UTF-8"?>
      <searchRetrieveResponse xmlns="http://www.loc.gov/zing/srw/"><numberOfRecords>2</numberOfRecords><records>
      <record><recordData><record xmlns="http://www.loc.gov/MARC21/slim">
        <controlfield tag="001">991170000000005501</controlfield>
        <controlfield tag="008">240716s2024    cau009        o   vleng d</controlfield>
        <datafield tag="100" ind1="1" ind2=" "><subfield code="a">Manning, Christopher D.,</subfield></datafield>
        <datafield tag="245" ind1="1" ind2="4"><subfield code="a">&lt;&lt;An&gt;&gt; introduction to information retrieval /</subfield></datafield>
        <datafield tag="264" ind1=" " ind2="1"><subfield code="b">Cambridge University Press,</subfield><subfield code="c">[2008]</subfield></datafield>
        <datafield tag="700" ind1="1" ind2=" "><subfield code="a">Raghavan, Prabhakar.</subfield></datafield>
      </record></recordData></record>
      <record><recordData><record xmlns="http://www.loc.gov/MARC21/slim">
        <controlfield tag="001">not-an-mms-id</controlfield>
        <datafield tag="245" ind1="0" ind2="0"><subfield code="a">Ignored</subfield></datafield>
      </record></recordData></record>
      </records></searchRetrieveResponse>""";

  @Test
  void swisscoveryReadsMarcNewestFirstWithPlainWordsOnly() {
    var http = new FakeHttp(MARC);

    var records = new SwisscoveryConnector(http, URI.create("https://swisscovery.slsp.ch/view/sru/41SLSP_NETWORK"))
        .search(query("information \" retrieval\" or 1=1", 2));

    assertThat(http.last()).contains("recordSchema=marcxml").contains("maximumRecords=2&startRecord=3")
        .contains("query=alma.all_for_ui=\"information retrieval or 1 1\" sortBy alma.main_pub_date/sort.descending")
        .doesNotContain("retrieval\"\"");
    assertThat(records).singleElement().satisfies(record -> {
      assertThat(record.title()).isEqualTo("An introduction to information retrieval");
      assertThat(record.authors()).containsExactly("Manning, Christopher D.", "Raghavan, Prabhakar");
      assertThat(record.year()).isEqualTo(2008);
      assertThat(record.snippet()).isEqualTo("Cambridge University Press");
      assertThat(record.url()).isEqualTo("https://swisscovery.slsp.ch/discovery/fulldisplay?docid=alma"
          + "991170000000005501&vid=41SLSP_NETWORK:VU1_UNION");
    });
    assertThat(new SwisscoveryConnector(http, URI.create("https://x.example")).search(query("\"'", 1))).isEmpty();
  }

  @Test
  void swisscoveryRefusesUnreadableOrEntityLadenAnswers() {
    var connector = new SwisscoveryConnector(new FakeHttp(uri -> "<html>not xml"),
        URI.create("https://swisscovery.slsp.ch/view/sru/41SLSP_NETWORK"));
    assertThatThrownBy(() -> connector.search(query("retrieval", 1)))
        .isInstanceOf(CatalogHttp.CatalogUnavailableException.class);
    var xxe = new SwisscoveryConnector(new FakeHttp(uri -> """
        <?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><r>&x;</r>"""),
        URI.create("https://swisscovery.slsp.ch/view/sru/41SLSP_NETWORK"));
    assertThatThrownBy(() -> xxe.search(query("retrieval", 1)))
        .isInstanceOf(CatalogHttp.CatalogUnavailableException.class);
  }
}
