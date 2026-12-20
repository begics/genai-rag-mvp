package com.begics.extractor.extraction;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultStyledDocument;
import javax.swing.text.rtf.RTFEditorKit;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Turns formats Docling cannot read into something it can: an EPUB becomes one HTML document (its chapters in
 * reading order), an RTF file becomes plain text. Both run on untrusted bytes, so the unpacked size is bounded and
 * XML is parsed without DTDs or external entities.
 */
final class BookFormats {
  static final int MAX_EPUB_ENTRIES = 500;
  static final int MAX_EPUB_ENTRY_BYTES = 10 * 1024 * 1024;
  static final long MAX_EPUB_TOTAL_BYTES = 100L * 1024 * 1024;
  private static final String EPUB_MIMETYPE = "application/epub+zip";
  private static final Pattern BODY = Pattern.compile("(?is)<body\\b[^>]*>(.*)</body\\s*>");
  private static final Pattern DROPPED = Pattern.compile(
      "(?is)<(script|style|svg|math|iframe|object|embed|noscript)\\b.*?</\\1\\s*>|<(img|link|meta|base|source|input)\\b[^>]*>");

  private BookFormats() {
  }

  static String epubToHtml(byte[] epub) {
    Map<String, byte[]> files = unpack(epub);
    String opfPath = rootfile(files);
    Document opf = parseXml(required(files, opfPath), "package document");
    String base = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";

    Map<String, String> manifest = new HashMap<>();
    NodeList items = opf.getElementsByTagNameNS("*", "item");
    for (int i = 0; i < items.getLength(); i++) {
      Element item = (Element) items.item(i);
      String type = item.getAttribute("media-type");
      if (type.equals("application/xhtml+xml") || type.equals("text/html")) {
        manifest.put(item.getAttribute("id"), item.getAttribute("href"));
      }
    }
    StringBuilder chapters = new StringBuilder();
    NodeList spine = opf.getElementsByTagNameNS("*", "itemref");
    for (int i = 0; i < spine.getLength(); i++) {
      String href = manifest.get(((Element) spine.item(i)).getAttribute("idref"));
      String path = href == null ? null : resolve(base, href);
      byte[] chapter = path == null ? null : files.get(path);
      if (chapter == null) {
        continue;
      }
      Matcher body = BODY.matcher(new String(chapter, StandardCharsets.UTF_8));
      if (body.find()) {
        String content = DROPPED.matcher(body.group(1)).replaceAll("").strip();
        if (!content.isEmpty()) {
          chapters.append("<section>\n").append(content).append("\n</section>\n");
        }
      }
    }
    if (chapters.isEmpty()) {
      throw new IllegalArgumentException("The EPUB has no readable chapters");
    }
    NodeList titles = opf.getElementsByTagNameNS("*", "title");
    String title = titles.getLength() == 0 ? "Book" : titles.item(0).getTextContent().strip();
    return "<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\"><title>" + escape(title.isEmpty() ? "Book" : title)
        + "</title></head><body>\n" + chapters + "</body></html>\n";
  }

  static String rtfToText(byte[] rtf) {
    if (rtf.length < 5 || !new String(rtf, 0, 5, StandardCharsets.US_ASCII).equals("{\\rtf")) {
      throw new IllegalArgumentException("The file is not RTF");
    }
    DefaultStyledDocument document = new DefaultStyledDocument();
    String text;
    try {
      new RTFEditorKit().read(new ByteArrayInputStream(rtf), document, 0);
      text = document.getText(0, document.getLength()).strip();
    } catch (IOException | BadLocationException | RuntimeException unreadable) {
      throw new IllegalArgumentException("The RTF file could not be read", unreadable);
    }
    if (text.isEmpty()) {
      throw new IllegalArgumentException("The RTF file has no readable text");
    }
    return text + "\n";
  }

  private static Map<String, byte[]> unpack(byte[] epub) {
    Map<String, byte[]> files = new HashMap<>();
    long total = 0;
    int count = 0;
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(epub))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if (++count > MAX_EPUB_ENTRIES) {
          throw new IllegalArgumentException("The EPUB has too many files");
        }
        byte[] content = zip.readNBytes(MAX_EPUB_ENTRY_BYTES + 1);
        if (content.length > MAX_EPUB_ENTRY_BYTES) {
          throw new IllegalArgumentException("A file in the EPUB is too large");
        }
        total += content.length;
        if (total > MAX_EPUB_TOTAL_BYTES) {
          throw new IllegalArgumentException("The unpacked EPUB is too large");
        }
        if (count == 1 && !(entry.getName().equals("mimetype")
            && new String(content, StandardCharsets.US_ASCII).strip().equals(EPUB_MIMETYPE))) {
          throw new IllegalArgumentException("The file is not an EPUB");
        }
        if (!entry.isDirectory()) {
          files.put(entry.getName(), content);
        }
      }
    } catch (IOException exception) {
      throw new IllegalArgumentException("The EPUB could not be unpacked", exception);
    }
    if (count == 0) {
      throw new IllegalArgumentException("The file is not an EPUB");
    }
    return files;
  }

  private static String rootfile(Map<String, byte[]> files) {
    Document container = parseXml(required(files, "META-INF/container.xml"), "container");
    NodeList rootfiles = container.getElementsByTagNameNS("*", "rootfile");
    if (rootfiles.getLength() == 0) {
      throw new IllegalArgumentException("The EPUB names no package document");
    }
    String path = ((Element) rootfiles.item(0)).getAttribute("full-path");
    String resolved = resolve("", path);
    if (resolved == null) {
      throw new IllegalArgumentException("The EPUB package path is invalid");
    }
    return resolved;
  }

  private static byte[] required(Map<String, byte[]> files, String path) {
    byte[] content = files.get(path);
    if (content == null) {
      throw new IllegalArgumentException("The EPUB is missing " + path);
    }
    return content;
  }

  /**
   * Resolves a manifest link against the package directory to an entry name in the book. A link with a scheme, one
   * that climbs above the book's root, or one that cannot be decoded gives null.
   */
  static String resolve(String base, String href) {
    if (href == null || href.isBlank() || href.contains(":")) {
      return null;
    }
    Deque<String> parts = new ArrayDeque<>();
    for (String part : (base + href.split("#", 2)[0]).split("/")) {
      if (part.isEmpty() || part.equals(".")) continue;
      if (part.equals("..")) {
        if (parts.isEmpty()) return null;
        parts.removeLast();
        continue;
      }
      try {
        parts.addLast(URLDecoder.decode(part.replace("+", "%2B"), StandardCharsets.UTF_8));
      } catch (IllegalArgumentException malformed) {
        return null;
      }
    }
    return parts.isEmpty() ? null : String.join("/", parts);
  }

  private static Document parseXml(byte[] xml, String what) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      factory.setExpandEntityReferences(false);
      factory.setXIncludeAware(false);
      DocumentBuilder builder = factory.newDocumentBuilder();
      return builder.parse(new ByteArrayInputStream(xml));
    } catch (ParserConfigurationException | SAXException | IOException exception) {
      throw new IllegalArgumentException("The EPUB " + what + " is not valid XML", exception);
    }
  }

  private static String escape(String value) {
    return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
