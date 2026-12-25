package com.justhalfbit.thinksmart;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Translate only public museum text for pictures selected for display. */
final class ArtEnrichment {
  private static final Logger LOG = Logger.getLogger("ArtFrame");
  private static final String TRANSLATE =
      "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=zh-CN&dt=t";
  private final File directory;
  private final OkHttpClient http;
  private final Map<String, ArtStories.Caption> captions = new ConcurrentHashMap<>();

  ArtEnrichment(File directory, OkHttpClient http) {
    this.directory = new File(directory, "museum-captions");
    this.http = http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build();
  }

  ArtStories.Caption captionFor(ArtRepository.Artwork artwork) {
    return captions.get(artwork.id);
  }

  /** Worker thread only. Partial results remain visible while missing fields retry. */
  boolean load(ArtRepository.Artwork art) {
    if (!art.id.matches("(cle|met)-[0-9]+")) return true;
    File file = new File(directory, art.id + ".json");
    ArtStories.Caption previous = captions.get(art.id);
    if (complete(art, previous)) return true;
    if (previous == null && file.isFile()) {
      try {
        JSONObject json = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        previous = new ArtStories.Caption(json.getString("title"), json.getString("artist"),
            json.getString("story"));
        captions.put(art.id, previous);
        if (complete(art, previous)) return true;
      } catch (IOException | JSONException e) {
        LOG.log(Level.WARNING, "Invalid caption cache " + art.id, e);
      }
    }
    String title = previous == null ? "" : previous.titleZh;
    String artist = previous == null ? "" : previous.artistZh;
    String story = previous == null ? "" : previous.storyZh;
    if (title.isEmpty()) title = translate(art.title, art.id);
    if (artist.isEmpty()) artist = translate(art.artist, art.id);
    boolean cle = art.id.startsWith("cle-");
    if (story.isEmpty()) {
      try {
        String source = art.mediumAndSize;
        boolean facts = true;
        if (source.isEmpty()) {
          String id = art.id.substring(4);
          JSONObject record = new JSONObject(get((cle ? ArtRepository.CLEVELAND_API
              : ArtRepository.MET_OBJECT_API) + id));
          if (cle) record = record.getJSONObject("data");
          if (!id.equals(record.optString(cle ? "id" : "objectID"))) {
            throw new IOException("Unexpected museum object ID");
          }
          source = description(record);
          facts = source.isEmpty();
          if (facts) source = mediumAndSize(record, cle);
        }
        if (source.isEmpty()) {
          story = museum(art) + (art.accession.isEmpty() ? "" : " · " + art.accession);
        } else {
          String translated = translate(source, art.id);
          if (!translated.isEmpty()) {
            story = firstSentence(translated) + (facts ? " · " + museum(art) : "");
          }
        }
      } catch (IOException | JSONException e) {
        LOG.log(Level.WARNING, "Museum details failed " + art.id, e);
      }
    }
    ArtStories.Caption caption = new ArtStories.Caption(title, artist, story);
    captions.put(art.id, caption);
    if (!complete(art, caption)) return false;
    try {
      Files.createDirectories(directory.toPath());
      JSONObject json = new JSONObject().put("title", title).put("artist", artist).put("story", story);
      File temp = File.createTempFile(art.id, ".tmp", directory);
      try {
        Files.write(temp.toPath(), json.toString().getBytes(StandardCharsets.UTF_8));
        if (!temp.renameTo(file)) throw new IOException("Caption rename failed");
      } finally {
        temp.delete();
      }
    } catch (IOException | JSONException e) {
      LOG.log(Level.WARNING, "Caption save failed " + art.id, e);
    }
    return true;
  }

  private static boolean complete(ArtRepository.Artwork art, ArtStories.Caption caption) {
    return caption != null && !caption.storyZh.isEmpty()
        && (art.title.isEmpty() || !caption.titleZh.isEmpty())
        && (art.artist.isEmpty() || !caption.artistZh.isEmpty());
  }

  static String museum(ArtRepository.Artwork art) {
    return art.id.startsWith("cle-") ? "克利夫兰艺术博物馆藏" : "大都会艺术博物馆藏";
  }

  static String description(JSONObject record) {
    for (String key : new String[]{"did_you_know", "description", "artlens_description"}) {
      String text = field(record, key);
      if (!text.isEmpty()) return text.substring(0, Math.min(500, text.length()));
    }
    return "";
  }

  static String mediumAndSize(JSONObject record, boolean cle) {
    String medium = field(record, cle ? "technique" : "medium");
    String size = field(record, cle ? "measurements" : "dimensions");
    return medium.isEmpty() || size.isEmpty() ? medium + size : medium + " · " + size;
  }

  private static String field(JSONObject record, String key) {
    if (record.isNull(key)) return "";
    return record.optString(key).replaceAll("<[^>]+>", " ").replace("&amp;", "&")
        .replaceAll("\\s+", " ").trim();
  }

  private String translate(String source, String id) {
    if (source.isEmpty()) return "";
    try {
      HttpUrl url = HttpUrl.parse(TRANSLATE).newBuilder().addQueryParameter("q", source).build();
      JSONArray sentences = new JSONArray(get(url.toString())).getJSONArray(0);
      StringBuilder result = new StringBuilder();
      for (int i = 0; i < sentences.length(); i++) {
        result.append(sentences.getJSONArray(i).getString(0));
      }
      return result.toString().trim();
    } catch (IOException | JSONException e) {
      LOG.log(Level.WARNING, "Translation failed " + id, e);
      return "";
    }
  }

  static String firstSentence(String text) {
    int end = text.length();
    for (int i = 0; i < text.length(); i++) {
      if ("。！？".indexOf(text.charAt(i)) >= 0) {
        end = i + 1;
        break;
      }
    }
    return end > 64 ? text.substring(0, 64) + "…" : text.substring(0, end);
  }

  private String get(String url) throws IOException {
    Request request = new Request.Builder().url(url).header("Accept", "application/json")
        .header("User-Agent", "ThinkSmartArtMode/1.0 (Android artwork captions)").build();
    try (Response response = http.newCall(request).execute()) {
      if (!response.isSuccessful() || response.body() == null) {
        throw new IOException(request.url().host() + " HTTP " + response.code());
      }
      return response.body().string();
    }
  }
}
