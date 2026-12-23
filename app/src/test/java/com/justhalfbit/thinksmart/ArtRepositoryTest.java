package com.justhalfbit.thinksmart;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.json.JSONArray;
import org.junit.Test;

/** Parsing/filtering rules for the Cleveland CC0 catalog (art mode). */
public class ArtRepositoryTest {

  private static JSONArray page(String json) throws Exception {
    return new org.json.JSONObject(json).getJSONArray("data");
  }

  @Test
  public void keepsOnlyLandscapeWithImage() throws Exception {
    List<ArtRepository.Artwork> out = ArtRepository.parsePage(page(
        "{\"data\":["
        + "{\"id\":1,\"title\":\"Wide\",\"creation_date\":\"c. 1765\","
        + "\"creators\":[{\"description\":\"John Singleton Copley (American, 1738-1815)\"}],"
        + "\"dimensions\":{\"unframed\":{\"width\":0.9,\"height\":0.6}},"
        + "\"images\":{\"web\":{\"url\":\"https://example.org/wide.jpg\"}}},"
        + "{\"id\":2,\"title\":\"Tall\",\"creation_date\":\"1900\","
        + "\"dimensions\":{\"unframed\":{\"width\":0.5,\"height\":0.8}},"
        + "\"images\":{\"web\":{\"url\":\"https://example.org/tall.jpg\"}}},"
        + "{\"id\":3,\"title\":\"Square\",\"creation_date\":\"1900\","
        + "\"dimensions\":{\"unframed\":{\"width\":0.7,\"height\":0.7}},"
        + "\"images\":{\"web\":{\"url\":\"https://example.org/sq.jpg\"}}},"
        + "{\"id\":4,\"title\":\"NoImage\",\"creation_date\":\"1900\","
        + "\"dimensions\":{\"unframed\":{\"width\":0.9,\"height\":0.6}},"
        + "\"images\":{}},"
        + "{\"id\":5,\"title\":\"FramedOnly\",\"creation_date\":\"1889\","
        + "\"dimensions\":{\"framed\":{\"width\":1.2,\"height\":0.8}},"
        + "\"images\":{\"print\":{\"url\":\"https://example.org/framed.jpg\"}}}"
        + "]}"));
    assertEquals(2, out.size());
    assertEquals("cle-1", out.get(0).id);
    assertEquals("Wide", out.get(0).title);
    assertEquals("John Singleton Copley", out.get(0).artist);
    assertEquals("1765", out.get(0).year);
    assertEquals("https://example.org/wide.jpg", out.get(0).imageUrl);
    // Framed dimensions are the fallback; print rendition likewise.
    assertEquals("FramedOnly", out.get(1).title);
    assertEquals("https://example.org/framed.jpg", out.get(1).imageUrl);
  }

  @Test
  public void yearExtraction() {
    assertEquals("1765", ArtRepository.yearOf("c. 1765"));
    assertEquals("1889", ArtRepository.yearOf("1889"));
    assertEquals("1860", ArtRepository.yearOf("1860-61"));
    assertEquals("", ArtRepository.yearOf(null));
    assertTrue(ArtRepository.yearOf("unknown").equals("unknown"));
  }

  private static org.json.JSONObject met(String json) throws Exception {
    return new org.json.JSONObject(json);
  }

  @Test
  public void metKeepsPublicDomainLandscape() throws Exception {
    ArtRepository.Artwork a = ArtRepository.parseMetObject(met(
        "{\"objectID\":10035,\"isPublicDomain\":true,\"title\":\"Pasture at Evening\","
        + "\"artistDisplayName\":\"Albert Pinkham Ryder\",\"objectDate\":\"1912–32\","
        + "\"primaryImageSmall\":\"https://example.org/small.jpg\","
        + "\"primaryImage\":\"https://example.org/big.jpg\","
        + "\"dimensions\":\"12 x 16 in. (30.5 x 40.6 cm)\","
        + "\"measurements\":[{\"elementName\":\"Overall\","
        + "\"elementMeasurements\":{\"Height\":30.5,\"Width\":40.6}}]}"));
    assertNotNull(a);
    assertEquals("met-10035", a.id);
    assertEquals("Albert Pinkham Ryder", a.artist);
    assertEquals("1912", a.year);
    assertEquals("https://example.org/small.jpg", a.imageUrl);
  }

  @Test
  public void metRejectsNonPublicDomainAndPortrait() throws Exception {
    assertNull(ArtRepository.parseMetObject(met(
        "{\"objectID\":1,\"isPublicDomain\":false,\"title\":\"X\","
        + "\"primaryImageSmall\":\"https://example.org/x.jpg\","
        + "\"dimensions\":\"12 x 16 in. (30.5 x 40.6 cm)\"}")));
    // Overall element wins over a landscape Framed element.
    assertNull(ArtRepository.parseMetObject(met(
        "{\"objectID\":2,\"isPublicDomain\":true,\"title\":\"Tall\","
        + "\"primaryImageSmall\":\"https://example.org/x.jpg\","
        + "\"measurements\":["
        + "{\"elementName\":\"Framed\",\"elementMeasurements\":{\"Height\":40,\"Width\":60}},"
        + "{\"elementName\":\"Overall\",\"elementMeasurements\":{\"Height\":50,\"Width\":30}}]}")));
    assertNull(ArtRepository.parseMetObject(met(
        "{\"objectID\":3,\"isPublicDomain\":true,\"title\":\"NoImage\","
        + "\"dimensions\":\"12 x 16 in. (30.5 x 40.6 cm)\"}")));
  }

  @Test
  public void metLandscapeFallsBackToDimensionsString() throws Exception {
    assertTrue(ArtRepository.metLandscape(met(
        "{\"dimensions\":\"54 1/4 x 127 1/4 in. (137.8 x 323.2 cm)\"}")));
    assertFalse(ArtRepository.metLandscape(met(
        "{\"dimensions\":\"54 5/8 × 11 5/8 in. (138.7 × 29.5 cm)\"}")));
    assertFalse(ArtRepository.metLandscape(met("{\"dimensions\":\"\"}")));
    assertFalse(ArtRepository.metLandscape(met("{}")));
  }

  @Test
  public void artistStripsParenthetical() {
    assertEquals("", ArtRepository.artistOf(null));
    assertEquals("", ArtRepository.artistOf(new JSONArray()));
  }
}
