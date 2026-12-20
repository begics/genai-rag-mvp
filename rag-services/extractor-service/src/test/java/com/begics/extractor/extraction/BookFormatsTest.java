package com.begics.extractor.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class BookFormatsTest {

  static byte[] epub(Map<String, String> entries, boolean mimetypeFirst) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      if (mimetypeFirst) {
        byte[] mimetype = "application/epub+zip".getBytes(StandardCharsets.US_ASCII);
        ZipEntry entry = new ZipEntry("mimetype");
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(mimetype.length);
        CRC32 crc = new CRC32();
        crc.update(mimetype);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(mimetype);
        zip.closeEntry();
      }
      for (Map.Entry<String, String> file : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(file.getKey()));
        zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  static Map<String, String> book() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("META-INF/container.xml", """
        <?xml version="1.0"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>""");
    files.put("OEBPS/content.opf", """
        <?xml version="1.0"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Lake &amp; Clinic</dc:title></metadata>
          <manifest>
            <item id="c2" href="text/two.xhtml" media-type="application/xhtml+xml"/>
            <item id="c1" href="text/one.xhtml" media-type="application/xhtml+xml"/>
            <item id="css" href="style.css" media-type="text/css"/>
          </manifest>
          <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
        </package>""");
    files.put("OEBPS/text/one.xhtml", """
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title><style>p{}</style></head>
        <body><h1>Chapter one</h1><p>The clinic opens at eight.</p><script>alert(1)</script>
        <img src="../cover.jpg"/></body></html>""");
    files.put("OEBPS/text/two.xhtml", """
        <html xmlns="http://www.w3.org/1999/xhtml"><body class="x"><h1>Chapter two</h1><p>It closes at six.</p>
        </body></html>""");
    files.put("OEBPS/style.css", "p { color: red }");
    return files;
  }

  @Test
  void anEpubBecomesOneHtmlDocumentWithItsChaptersInReadingOrder() throws IOException {
    String html = BookFormats.epubToHtml(epub(book(), true));

    assertThat(html).startsWith("<!DOCTYPE html>").contains("<title>Lake &amp; Clinic</title>");
    assertThat(html.indexOf("Chapter one")).isPositive().isLessThan(html.indexOf("Chapter two"));
    assertThat(html).contains("The clinic opens at eight.").contains("It closes at six.");
    assertThat(html).doesNotContain("<script").doesNotContain("alert(1)").doesNotContain("<img")
        .doesNotContain("color: red").doesNotContain("<style");
  }

  @Test
  void aZipThatIsNotAnEpubIsRejected() throws IOException {
    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(book(), false)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("EPUB");
    assertThatThrownBy(() -> BookFormats.epubToHtml("not a zip".getBytes(StandardCharsets.US_ASCII)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void anEpubWithoutReadableChaptersIsRejected() throws IOException {
    Map<String, String> files = book();
    files.remove("OEBPS/text/one.xhtml");
    files.remove("OEBPS/text/two.xhtml");

    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(files, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no readable chapters");
  }

  @Test
  void chapterPathsCannotLeaveTheBook() throws IOException {
    Map<String, String> files = book();
    files.put("../outside.xhtml", "<html><body><p>Outside the book</p></body></html>");
    files.put("OEBPS/content.opf", files.get("OEBPS/content.opf")
        .replace("text/one.xhtml", "../../outside.xhtml"));

    String html = BookFormats.epubToHtml(epub(files, true));

    assertThat(html).contains("Chapter two").doesNotContain("Chapter one").doesNotContain("Outside the book");
  }

  @Test
  void theOpfMayNotDeclareADoctypeEvenWithInternalEntities() throws IOException {
    Map<String, String> files = book();
    files.put("OEBPS/content.opf", files.get("OEBPS/content.opf")
        .replace("<?xml version=\"1.0\"?>", "<?xml version=\"1.0\"?><!DOCTYPE package [<!ENTITY t \"Injected\">]>")
        .replace("Lake &amp; Clinic", "&t;"));

    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(files, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not valid XML");
  }

  @Test
  void theOpfIsParsedWithoutExternalEntities() throws IOException {
    Map<String, String> files = book();
    files.put("OEBPS/content.opf", """
        <?xml version="1.0"?>
        <!DOCTYPE package [<!ENTITY x SYSTEM "file:///etc/passwd">]>
        <package xmlns="http://www.idpf.org/2007/opf"><metadata/><manifest/><spine/></package>""");

    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(files, true)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void tooManyEntriesOrTooMuchUnpackedTextIsRejected() throws IOException {
    Map<String, String> many = book();
    for (int i = 0; i < BookFormats.MAX_EPUB_ENTRIES; i++) {
      many.put("OEBPS/extra" + i + ".txt", "x");
    }
    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(many, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too many");

    Map<String, String> large = book();
    large.put("OEBPS/text/one.xhtml", "<html><body><p>" + "a".repeat(BookFormats.MAX_EPUB_ENTRY_BYTES + 1)
        + "</p></body></html>");
    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(large, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too large");
  }

  @Test
  void aBookWithoutItsContainerOrPackageDocumentIsRejected() throws IOException {
    Map<String, String> noContainer = book();
    noContainer.remove("META-INF/container.xml");
    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(noContainer, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing META-INF/container.xml");

    Map<String, String> noRootfile = book();
    noRootfile.put("META-INF/container.xml", "<container xmlns=\"urn:x\"><rootfiles/></container>");
    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(noRootfile, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("names no package document");

    Map<String, String> outside = book();
    outside.put("META-INF/container.xml", "<container xmlns=\"urn:x\"><rootfiles>"
        + "<rootfile full-path=\"../content.opf\"/></rootfiles></container>");
    assertThatThrownBy(() -> BookFormats.epubToHtml(epub(outside, true)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("package path is invalid");
  }

  @Test
  void aTruncatedBookIsRejected() throws IOException {
    byte[] whole = epub(book(), true);
    byte[] cut = java.util.Arrays.copyOf(whole, whole.length / 2);

    assertThatThrownBy(() -> BookFormats.epubToHtml(cut)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void linksAreResolvedInsideTheBookOnly() {
    assertThat(BookFormats.resolve("OEBPS/", "text/one.xhtml#part")).isEqualTo("OEBPS/text/one.xhtml");
    assertThat(BookFormats.resolve("OEBPS/", "./text/../text/chapter%201.xhtml")).isEqualTo("OEBPS/text/chapter 1.xhtml");
    assertThat(BookFormats.resolve("", "a+b.xhtml")).isEqualTo("a+b.xhtml");
    assertThat(BookFormats.resolve("OEBPS/", "../../outside.xhtml")).isNull();
    assertThat(BookFormats.resolve("OEBPS/", "https://example.org/x.xhtml")).isNull();
    assertThat(BookFormats.resolve("OEBPS/", "bad%zz.xhtml")).isNull();
    assertThat(BookFormats.resolve("OEBPS/", " ")).isNull();
    assertThat(BookFormats.resolve("OEBPS/", null)).isNull();
    assertThat(BookFormats.resolve("", ".")).isNull();
  }

  @Test
  void aBookWithoutATitleIsCalledBookAndChaptersWithoutTextAreSkipped() throws IOException {
    Map<String, String> files = book();
    files.put("OEBPS/content.opf", files.get("OEBPS/content.opf").replace("<dc:title>Lake &amp; Clinic</dc:title>", ""));
    files.put("OEBPS/text/two.xhtml", "<html><body><script>x()</script></body></html>");

    String html = BookFormats.epubToHtml(epub(files, true));

    assertThat(html).contains("<title>Book</title>").contains("Chapter one").doesNotContain("<section>\n\n");
    assertThat(html.split("<section>", -1)).hasSize(2);
  }

  @Test
  void anRtfFileWithoutTextIsRejected() {
    assertThatThrownBy(() -> BookFormats.rtfToText("{\\rtf1\\ansi }".getBytes(StandardCharsets.US_ASCII)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no readable text");
  }

  @Test
  void rtfBecomesPlainText() {
    String rtf = "{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}\\f0 Opening hours\\par The clinic opens at \\b eight\\b0 .\\par "
        + "Z\\'fcrich\\par}";

    String text = BookFormats.rtfToText(rtf.getBytes(StandardCharsets.US_ASCII));

    assertThat(text).contains("Opening hours").contains("The clinic opens at eight.").contains("Zürich")
        .doesNotContain("\\par").doesNotContain("fonttbl");
  }

  @Test
  void somethingThatIsNotRtfIsRejected() {
    assertThatThrownBy(() -> BookFormats.rtfToText("plain words".getBytes(StandardCharsets.US_ASCII)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("RTF");
  }
}
