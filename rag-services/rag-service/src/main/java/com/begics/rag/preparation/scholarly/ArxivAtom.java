package com.begics.rag.preparation.scholarly;

import java.util.ArrayList;
import java.util.List;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Reads papers from an arXiv Atom search answer with the hardened XML parser; entries without an arXiv id are skipped. */
public final class ArxivAtom {
  private static final String ATOM = "http://www.w3.org/2005/Atom";

  private ArxivAtom() {}

  public record Paper(String arxivId, String title, List<String> authors, int year, String summary) {}

  public static List<Paper> papers(byte[] xml) {
    return papers(ArxivClient.parse(xml));
  }

  static List<Paper> papers(Document document) {
    NodeList entries = document.getElementsByTagNameNS(ATOM, "entry");
    List<Paper> papers = new ArrayList<>();
    for (int i = 0; i < entries.getLength(); i++) {
      Element entry = (Element) entries.item(i);
      PaperIds.ArxivId id;
      try {
        id = PaperIds.arxiv(text(entry, "id").replaceFirst("v\\d{1,3}$", ""));
      } catch (RuntimeException notAnArxivId) {
        continue;
      }
      String title = text(entry, "title");
      if (title.isEmpty()) continue;
      List<String> authors = new ArrayList<>();
      NodeList authorNodes = entry.getElementsByTagNameNS(ATOM, "author");
      for (int a = 0; a < authorNodes.getLength(); a++) {
        String name = text((Element) authorNodes.item(a), "name");
        if (!name.isEmpty()) authors.add(name);
      }
      papers.add(new Paper(id.id(), title, authors, id.year(), text(entry, "summary")));
    }
    return papers;
  }

  private static String text(Element parent, String name) {
    NodeList nodes = parent.getElementsByTagNameNS(ATOM, name);
    return nodes.getLength() == 0 ? ""
        : nodes.item(0).getTextContent().replaceAll("\\p{Cntrl}", " ").strip().replaceAll("\\s+", " ");
  }
}
