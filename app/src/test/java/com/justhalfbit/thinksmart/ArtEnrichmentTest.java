package com.justhalfbit.thinksmart;

import static org.junit.Assert.*;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ArtEnrichmentTest {
  @Rule public TemporaryFolder tmp = new TemporaryFolder();
  private final List<String> requests = new ArrayList<>();
  private final ArtRepository.Artwork art =
      new ArtRepository.Artwork("cle-95283", "The Oak Tree", "Rousseau", "", "");

  private ArtEnrichment loader(String... responses) {
    File directory = tmp.getRoot();
    return new ArtEnrichment(directory, new OkHttpClient.Builder().addInterceptor(chain -> {
      String body = responses[requests.size()];
      requests.add(chain.request().url().toString());
      return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
          .code(body == null ? 503 : 200).message("fixture")
          .body(ResponseBody.create(null, body == null ? "" : body)).build();
    }).build());
  }

  private String translated(String text) {
    return "[[[\"" + text + "\"]]]";
  }

  @Test public void translatesMuseumTextAndReusesDiskCache() {
    ArtEnrichment e = loader(translated("橡树"), translated("卢梭"),
        "{\"data\":{\"id\":95283,\"description\":\"An oak.\"}}",
        "[[[\"一棵橡树。\"],[\"下一句。\"]]]");
    assertTrue(e.load(art));
    assertTrue(requests.get(0).contains("translate.googleapis.com"));
    assertTrue(requests.get(2).endsWith("/artworks/95283"));
    ArtEnrichment restarted = loader();
    assertTrue(restarted.load(art));
    assertEquals("橡树", restarted.captionFor(art).titleZh);
    assertEquals("一棵橡树。", restarted.captionFor(art).storyZh);
    assertEquals(4, requests.size());
  }

  @Test public void retriesOnlyMissingFieldsAndRejectsOtherPainting() {
    ArtEnrichment e = loader(null, translated("卢梭"), "{\"data\":{\"id\":777}}",
        translated("橡树"), "{\"data\":{\"id\":95283,\"technique\":\"Oil\"}}", translated("油画"));
    assertFalse(e.load(art));
    assertEquals("卢梭", e.captionFor(art).artistZh);
    assertEquals("", e.captionFor(art).storyZh);
    assertTrue(e.load(art));
    assertEquals("油画 · 克利夫兰艺术博物馆藏", e.captionFor(art).storyZh);
    assertEquals(6, requests.size());
  }

  @Test public void metCatalogKeepsMediumAndSkipsDetailCall() throws Exception {
    ArtRepository.Artwork met = ArtRepository.parseMetObject(new JSONObject(
        "{\"objectID\":12136,\"title\":\"Buildings\",\"isPublicDomain\":true,"
        + "\"primaryImageSmall\":\"url\",\"medium\":\"Oil on wood\",\"dimensions\":\"26 x 35 cm\"}"));
    assertNotNull(met);
    met = ArtRepository.Artwork.fromJson(met.toJson());
    ArtEnrichment e = loader(translated("建筑"), translated("木板油画 · 26 x 35 厘米"));
    assertTrue(e.load(met));
    assertTrue(e.captionFor(met).storyZh.endsWith("大都会艺术博物馆藏"));
    assertEquals(2, requests.size());
  }

  @Test public void missingFieldsAndMarkup() throws Exception {
    JSONObject o = new JSONObject("{\"did_you_know\":null,\"description\":\"<p>A &amp; B</p>\"}");
    assertEquals("A & B", ArtEnrichment.description(o));
    assertEquals("", ArtEnrichment.mediumAndSize(o, true));
    assertEquals(65, ArtEnrichment.firstSentence("长".repeat(80)).length());
  }
}
