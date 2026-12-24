package com.begics.rag.preparation;

import java.text.Normalizer;

/** File names are stored in ASCII; letters outside it are spelt out the way a reader expects, not dropped. */
public final class FileNames {
  private FileNames() {}

  /**
   * German umlauts and ß as ae, oe, ue and ss; other accented Latin letters without their accent. Characters with no
   * such spelling (for example CJK) are left for the caller to replace.
   */
  public static String spellOutAscii(String text) {
    String german = text.replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue")
        .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss");
    return Normalizer.normalize(german, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
  }
}
