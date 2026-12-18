package com.begics.rag.preparation.scholarly;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Reads a paper's metadata from arXiv's OAI-PMH interface, whose {@code arXiv} format carries the licence (the
 * Atom search API does not). The PDF link is built from the checked identifier, never taken from the response.
 * arXiv asks automated clients to leave a few seconds between requests, so calls are spaced out here.
 */
public class ArxivClient {
  private static final String OAI = "http://www.openarchives.org/OAI/2.0/";
  private static final String ARXIV = "http://arxiv.org/OAI/arXiv/";
  private static final int MAX_METADATA_BYTES = 1_048_576;

  private final SafeHttpFetcher fetcher;
  private final URI oaiBase;
  private final URI pdfBase;
  private final long intervalNanos;
  private final long maxWaitNanos;
  private long nextRequestNanos = System.nanoTime();

  public ArxivClient(SafeHttpFetcher fetcher, URI oaiBase, URI pdfBase, Duration interval, Duration maxWait) {
    this.fetcher = fetcher;
    this.oaiBase = oaiBase;
    this.pdfBase = pdfBase;
    this.intervalNanos = interval.toNanos();
    this.maxWaitNanos = maxWait.toNanos();
  }

  public PaperMetadata metadata(PaperIds.ArxivId id) {
    awaitTurn();
    URI uri = URI.create(oaiBase + "?verb=GetRecord&metadataPrefix=arXiv&identifier="
        + URLEncoder.encode("oai:arXiv.org:" + id.id(), StandardCharsets.UTF_8));
    var body = new ByteArrayOutputStream();
    var response = fetcher.get(uri, "application/xml, text/xml", MAX_METADATA_BYTES, body);
    if (response.status() == 503 || response.status() == 429) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "arXiv is busy. Try again in a minute.");
    }
    if (response.status() != 200) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "arXiv answered with status " + response.status());
    }
    Document document = parse(body.toByteArray());
    NodeList errors = document.getElementsByTagNameNS(OAI, "error");
    if (errors.getLength() > 0) {
      String code = ((Element) errors.item(0)).getAttribute("code");
      if ("idDoesNotExist".equals(code)) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "arXiv has no paper " + id.id());
      }
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "arXiv could not return the paper");
    }
    NodeList records = document.getElementsByTagNameNS(ARXIV, "arXiv");
    if (records.getLength() == 0) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "arXiv returned no metadata for " + id.id());
    }
    Element record = (Element) records.item(0);
    List<String> authors = new ArrayList<>();
    NodeList authorNodes = record.getElementsByTagNameNS(ARXIV, "author");
    for (int i = 0; i < authorNodes.getLength(); i++) {
      Element author = (Element) authorNodes.item(i);
      String name = String.join(" ", text(author, "forenames"), text(author, "keyname"), text(author, "suffix"))
          .strip().replaceAll("\\s+", " ");
      if (!name.isEmpty()) {
        authors.add(name);
      }
    }
    String license = text(record, "license");
    return new PaperMetadata(
        emptyToNull(text(record, "title")),
        authors.isEmpty() ? null : String.join("; ", authors),
        id.year(),
        emptyToNull(license),
        "https://arxiv.org/abs/" + id.id(),
        URI.create(pdfBase + "/" + id.id()));
  }

  /** Waits for this request's slot; refuses rather than holding the caller for long. */
  void awaitTurn() {
    long wait = reserveSlot();
    if (wait > 0) {
      try {
        Thread.sleep(Duration.ofNanos(wait));
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The import was interrupted");
      }
    }
  }

  /** Takes the next free slot and returns how long to wait for it; the sleep happens outside the lock. */
  private synchronized long reserveSlot() {
    long now = System.nanoTime();
    long wait = nextRequestNanos - now;
    if (wait > maxWaitNanos) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "Too many arXiv imports at once. Try again in a minute.");
    }
    nextRequestNanos = Math.max(now, nextRequestNanos) + intervalNanos;
    return wait;
  }

  private static String text(Element parent, String name) {
    NodeList nodes = parent.getElementsByTagNameNS(ARXIV, name);
    return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().strip().replaceAll("\\s+", " ");
  }

  private static String emptyToNull(String value) {
    return value == null || value.isEmpty() ? null : value;
  }

  /** Namespace-aware parsing with DOCTYPEs, external entities and XInclude switched off. */
  static Document parse(byte[] xml) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      factory.setXIncludeAware(false);
      factory.setExpandEntityReferences(false);
      DocumentBuilder builder = factory.newDocumentBuilder();
      builder.setErrorHandler(null);
      return builder.parse(new ByteArrayInputStream(xml));
    } catch (ParserConfigurationException | SAXException | IOException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "arXiv returned a response that could not be read");
    }
  }
}
