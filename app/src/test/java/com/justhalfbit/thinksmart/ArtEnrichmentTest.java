package com.justhalfbit.thinksmart;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * Automatic Chinese-caption enrichment rules: a Wikidata candidate counts as
 * the same painting only on strong evidence, zh labels prefer simplified
 * variants, and the story line is the summary's first sentence, capped.
 * Fixtures mirror live API shapes checked 2026-12-24 (The Harvesters,
 * Twilight in the Wilderness, Water Lilies).
 */
public class ArtEnrichmentTest {

  private static ArtRepository.Artwork artwork(
      String title, String artist, String year, String accession) {
    return new ArtRepository.Artwork("met-1", title, artist, year,
        "https://example.org/x.jpg", accession);
  }

  private static JSONObject entity(String claimsJson) throws Exception {
    return new JSONObject("{\"claims\":" + claimsJson + "}");
  }

  private static String timeClaim(String property, String time) {
    return "\"" + property + "\":[{\"mainsnak\":{\"datavalue\":"
        + "{\"value\":{\"time\":\"" + time + "\"},\"type\":\"time\"}}}]";
  }

  private static String stringClaim(String property, String value) {
    return "\"" + property + "\":[{\"mainsnak\":{\"datavalue\":"
        + "{\"value\":\"" + value + "\",\"type\":\"string\"}}}]";
  }

  @Test
  public void accessionInDescriptionIsStrongMatch() throws Exception {
    // Cleveland shape: description carries the accession number.
    assertTrue(ArtEnrichment.strongMatch(
        artwork("Twilight in the Wilderness", "Frederic Edwin Church", "1860", "1965.233"),
        "Twilight in the Wilderness",
        "painting by Frederic Edwin Church (American, 1826-1900) (1965.233)",
        entity("{}")));
  }

  @Test
  public void inventoryClaimIsStrongMatch() throws Exception {
    assertTrue(ArtEnrichment.strongMatch(
        artwork("The Harvesters", "Pieter Bruegel the Elder", "1565", "19.164"),
        "The Harvesters", "painting by Pieter Bruegel the Elder",
        entity("{" + stringClaim("P217", "19.164") + "}")));
  }

  @Test
  public void titleArtistAndInceptionYearMatch() throws Exception {
    assertTrue(ArtEnrichment.strongMatch(
        artwork("The Harvesters", "Pieter Bruegel the Elder", "1565", ""),
        "The Harvesters", "painting by Pieter Bruegel the Elder",
        entity("{" + timeClaim("P571", "+1565-00-00T00:00:00Z") + "}")));
  }

  @Test
  public void sameTitleOtherArtistRejected() throws Exception {
    assertFalse(ArtEnrichment.strongMatch(
        artwork("The Harvesters", "Pieter Bruegel the Elder", "1565", ""),
        "The Harvesters", "painting by Léon Augustin Lhermitte",
        entity("{" + timeClaim("P571", "+1565-00-00T00:00:00Z") + "}")));
  }

  @Test
  public void seriesEntryWithoutYearRejected() throws Exception {
    // "series of approximately 250 paintings by Claude Monet" must not
    // caption one specific 1906 canvas.
    assertFalse(ArtEnrichment.strongMatch(
        artwork("Water Lilies", "Claude Monet", "1906", ""),
        "Water Lilies", "series of approximately 250 paintings by Claude Monet",
        entity("{}")));
  }

  @Test
  public void filmAndSongRejected() throws Exception {
    assertFalse(ArtEnrichment.strongMatch(
        artwork("Water Lilies", "Claude Monet", "1906", ""),
        "Water Lilies", "2007 French drama film directed by Céline Sciamma",
        entity("{}")));
  }

  @Test
  public void wrongYearRejected() throws Exception {
    assertFalse(ArtEnrichment.strongMatch(
        artwork("Water Lilies", "Claude Monet", "1906", ""),
        "Water Lilies", "1919 painting by Claude Monet",
        entity("{" + timeClaim("P571", "+1919-00-00T00:00:00Z") + "}")));
  }

  @Test
  public void zhLabelPrefersSimplified() throws Exception {
    JSONObject labels = new JSONObject(
        "{\"zh\":{\"value\":\"收穫者\"},\"zh-cn\":{\"value\":\"收割者\"},"
        + "\"en\":{\"value\":\"The Harvesters\"}}");
    assertEquals("收割者", ArtEnrichment.zhLabel(labels));
    assertEquals("", ArtEnrichment.zhLabel(
        new JSONObject("{\"en\":{\"value\":\"The Harvesters\"}}")));
    assertEquals("", ArtEnrichment.zhLabel(null));
  }

  @Test
  public void firstSentenceCapped() {
    assertEquals("《星夜》是梵高在圣雷米精神病院期间创作的油画。",
        ArtEnrichment.firstSentence(
            "《星夜》是梵高在圣雷米精神病院期间创作的油画。这幅画描绘了夜空。"));
    String longText = "这是一句非常长的摘要文字".repeat(10) + "。";
    String out = ArtEnrichment.firstSentence(longText);
    assertEquals(ArtEnrichment.STORY_MAX_CHARS + 1, out.length());
    assertTrue(out.endsWith("…"));
    assertEquals("", ArtEnrichment.firstSentence(""));
    assertEquals("", ArtEnrichment.firstSentence(null));
  }

  @Test
  public void surnameExtraction() {
    assertEquals("bruegel", ArtEnrichment.surnameOf("Pieter Bruegel the Elder"));
    assertEquals("church", ArtEnrichment.surnameOf("Frederic Edwin Church"));
    assertEquals("monet", ArtEnrichment.surnameOf("Claude Monet"));
  }
}
