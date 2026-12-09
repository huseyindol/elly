package com.cms.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

/**
 * RAG indekslemesi için yazı HTML'ini düz metne çevirir ve örtüşmeli parçalara böler.
 * Saf fonksiyonlar — durum tutmaz, birim testlenebilir.
 */
public final class RagTextChunker {

  /** Hedef parça boyutu (karakter). */
  public static final int CHUNK_SIZE = 1200;
  /** Ardışık parçalar arasındaki örtüşme (karakter). */
  public static final int CHUNK_OVERLAP = 200;

  private static final String BLOCK_TAGS =
      "p, h1, h2, h3, h4, h5, h6, li, blockquote, pre, tr, div, section, article";

  private RagTextChunker() {}

  /**
   * HTML'i paragraf sınırlarını (satır sonu olarak) koruyarak düz metne çevirir.
   * Script/style içeriği atılır; ardışık boşluklar tekleştirilir.
   */
  public static String htmlToPlainText(String html) {
    if (html == null || html.isBlank()) {
      return "";
    }
    Document doc = Jsoup.parse(html);
    doc.select("script, style, noscript").remove();
    for (Element el : doc.select(BLOCK_TAGS)) {
      el.appendText("\n");
    }
    for (Element br : doc.select("br")) {
      br.after(new TextNode("\n"));
    }
    String text = doc.body() != null ? doc.body().wholeText() : doc.wholeText();
    return text
        .replace('\u00A0', ' ')
        .replaceAll("[ \\t\\x0B\\f\\r]+", " ")
        .replaceAll(" *\\n *", "\n")
        .replaceAll("\\n{2,}", "\n")
        .trim();
  }

  /** {@link #chunk(String, int, int)} varsayılan boyut/örtüşme ile. */
  public static List<String> chunk(String text) {
    return chunk(text, CHUNK_SIZE, CHUNK_OVERLAP);
  }

  /**
   * Metni en fazla {@code size} karakterlik, {@code overlap} kadar örtüşen parçalara böler.
   * Kesim noktası tercihen satır sonu, sonra cümle sonu, sonra boşluktur (pencerenin
   * ikinci yarısında aranır); bulunamazsa sert kesilir.
   */
  public static List<String> chunk(String text, int size, int overlap) {
    if (size <= 0 || overlap < 0 || overlap >= size) {
      throw new IllegalArgumentException("Geçersiz parça boyutu/örtüşme");
    }
    List<String> chunks = new ArrayList<>();
    if (text == null) {
      return chunks;
    }
    String t = text.trim();
    if (t.isEmpty()) {
      return chunks;
    }
    int start = 0;
    int len = t.length();
    while (start < len) {
      int end = Math.min(start + size, len);
      if (end < len) {
        end = findBreak(t, start, end, size);
      }
      String piece = t.substring(start, end).trim();
      if (!piece.isEmpty()) {
        chunks.add(piece);
      }
      if (end >= len) {
        break;
      }
      int next = end - overlap;
      // İlerleme garantisi + örtüşmeyi kelime başına hizala
      if (next <= start) {
        next = end;
      } else {
        int space = t.indexOf(' ', next);
        if (space > 0 && space < end) {
          next = space + 1;
        }
      }
      start = next;
    }
    return chunks;
  }

  private static int findBreak(String t, int start, int end, int size) {
    int min = start + size / 2;
    int nl = t.lastIndexOf('\n', end - 1);
    if (nl >= min) {
      return nl + 1;
    }
    for (int i = end - 1; i >= min; i--) {
      char c = t.charAt(i);
      if ((c == '.' || c == '!' || c == '?') && i + 1 < t.length() && Character.isWhitespace(t.charAt(i + 1))) {
        return i + 1;
      }
    }
    int sp = t.lastIndexOf(' ', end - 1);
    if (sp >= min) {
      return sp + 1;
    }
    return end;
  }

  /** Hex SHA-256 (içerik değişikliği tespiti için). */
  public static String sha256(String value) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
