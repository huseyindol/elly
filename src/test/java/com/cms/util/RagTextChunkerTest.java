package com.cms.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class RagTextChunkerTest {

  @Test
  void htmlToPlainText_keepsParagraphBreaksAndDropsScripts() {
    String html = "<h1>Başlık</h1><p>Birinci&nbsp;paragraf.</p><script>alert(1)</script>"
        + "<ul><li>madde 1</li><li>madde 2</li></ul><p>son<br>satır</p>";
    String text = RagTextChunker.htmlToPlainText(html);
    assertEquals("Başlık\nBirinci paragraf.\nmadde 1\nmadde 2\nson\nsatır", text);
  }

  @Test
  void htmlToPlainText_blankInputs() {
    assertEquals("", RagTextChunker.htmlToPlainText(null));
    assertEquals("", RagTextChunker.htmlToPlainText("   "));
  }

  @Test
  void chunk_shortTextIsSingleChunk() {
    assertEquals(List.of("kısa metin"), RagTextChunker.chunk("  kısa metin  "));
    assertTrue(RagTextChunker.chunk("").isEmpty());
    assertTrue(RagTextChunker.chunk(null).isEmpty());
  }

  @Test
  void chunk_respectsSizeOverlapsAndCoversAllWords() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 400; i++) {
      sb.append("kelime").append(i).append(i % 12 == 11 ? ". " : " ");
    }
    String text = sb.toString().trim();
    List<String> chunks = RagTextChunker.chunk(text, 300, 60);

    assertTrue(chunks.size() > 1);
    for (String c : chunks) {
      assertTrue(c.length() <= 300, "parça boyutu aşıldı: " + c.length());
      assertFalse(c.isBlank());
    }
    // Ardışık parçalar örtüşür: bir sonraki parçanın ilk kelimesi öncekinde geçer
    for (int i = 1; i < chunks.size(); i++) {
      String firstWord = chunks.get(i).split(" ")[0];
      assertTrue(chunks.get(i - 1).contains(firstWord), "örtüşme yok: " + firstWord);
    }
    // Hiçbir kelime kaybolmaz ve kelimeler bölünmez
    String joined = String.join(" ", chunks);
    for (int i = 0; i < 400; i++) {
      assertTrue(joined.contains("kelime" + i), "kayıp kelime: " + i);
    }
    for (String c : chunks) {
      assertTrue(c.startsWith("kelime"), "kelime ortasından başladı: " + c.substring(0, 10));
    }
  }

  @Test
  void chunk_prefersSentenceBoundary() {
    String text = "a".repeat(200) + ". " + "b".repeat(250);
    List<String> chunks = RagTextChunker.chunk(text, 300, 50);
    assertTrue(chunks.get(0).endsWith("."), chunks.get(0));
  }

  @Test
  void chunk_hardCutsUnbrokenText() {
    List<String> chunks = RagTextChunker.chunk("x".repeat(1000), 300, 50);
    assertEquals(300, chunks.get(0).length());
    assertEquals(1000, chunks.stream().mapToInt(String::length).sum() - 50 * (chunks.size() - 1));
  }

  @Test
  void chunk_rejectsInvalidArgs() {
    assertThrows(IllegalArgumentException.class, () -> RagTextChunker.chunk("x", 100, 100));
    assertThrows(IllegalArgumentException.class, () -> RagTextChunker.chunk("x", 0, 0));
  }

  @Test
  void sha256_isStableHex() {
    assertEquals(64, RagTextChunker.sha256("a").length());
    assertEquals(RagTextChunker.sha256("ğüş"), RagTextChunker.sha256("ğüş"));
  }
}
