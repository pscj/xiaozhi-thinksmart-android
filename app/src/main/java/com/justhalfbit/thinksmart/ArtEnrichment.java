package com.justhalfbit.thinksmart;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Automatic Chinese caption enrichment for art mode, run in the background
 * on the device — no hand-filled table. For each catalog painting without a
 * Chinese entry yet, Wikidata is searched by the English title and a
 * candidate is accepted only on a strong match (museum accession/inventory
 * number, or exact title + "painting by &lt;artist&gt;" + matching inception
 * year); anything weaker is dropped rather than guessed, because a wrong
 * Chinese title is worse than the English original. Accepted entries take
 * the zh label as the Chinese title, the creator's (P170) zh label as the
 * artist name, and — when a Chinese Wikipedia article exists — the first
 * sentence of its summary as the story line. Famous works usually have
 * Chinese entries; the long tail does not, and those keep the English
 * caption with an empty story line. Nothing is machine-translated.
 *
 * <p>Results (including "tried, nothing found") persist in
 * {@code enrichment.json} so restarts do not refetch; misses are retried
 * after a week, in step with the catalog refresh cycle. Paintings whose
 * image is already cached (i.e. likely to be shown soon) are enriched
 * first. Requests are serial with a gap, carry an identifying User-Agent,
 * and stop the run on network trouble without marking anything tried.
 *
 * <p>Sources: Wikidata (CC0) and Chinese Wikipedia summaries (CC BY-SA,
 * first sentence quoted with the artwork's own caption context).
 * {@link ArtStories} manual entries still win over automatic results.
 */
final class ArtEnrichment {

  static final String WIKIDATA_API = "https://www.wikidata.org/w/api.php";
  static final String ZHWIKI_SUMMARY = "https://zh.wikipedia.org/api/rest_v1/page/summary/";
  static final String USER_AGENT = "ThinkSmartArtMode/1.0 (photo frame caption enrichment)";
  /** Artworks enriched per background run; the rest wait for the next run. */
  static final int BATCH = 30;
  static final long REQUEST_GAP_MS = 350;
  /** A miss is retried after this long, not every run. */
  static final long RETRY_AFTER_MS = 7L * 24 * 3600 * 1000;
  static final int STORY_MAX_CHARS = 64;

  /** One persisted enrichment result; empty fields mean "not available". */
  static final class Entry {
    String qid = "";
    String titleZh = "";
    String artistZh = "";
    String storyZh = "";
    long triedAt;

    JSONObject toJson() throws JSONException {
      return new JSONObject().put("qid", qid).put("titleZh", titleZh)
          .put("artistZh", artistZh).put("storyZh", storyZh).put("triedAt", triedAt);
    }

    static Entry fromJson(JSONObject o) {
      Entry e = new Entry();
      e.qid = o.optString("qid");
      e.titleZh = o.optString("titleZh");
      e.artistZh = o.optString("artistZh");
      e.storyZh = o.optString("storyZh");
      e.triedAt = o.optLong("triedAt");
      return e;
    }
  }

  private final File directory;
  private final OkHttpClient http;
  private Map<String, Entry> entries;
  private boolean running;

  ArtEnrichment(File directory, OkHttpClient http) {
    this.directory = directory;
    this.http = http;
  }

  private File file() {
    return new File(directory, "enrichment.json");
  }

  /** Automatic caption for this artwork, or null when none was found (yet). */
  synchronized ArtStories.Caption captionFor(ArtRepository.Artwork artwork) {
    if (artwork == null) return null;
    Entry e = entries().get(artwork.id);
    if (e == null || (e.titleZh.isEmpty() && e.artistZh.isEmpty() && e.storyZh.isEmpty())) {
      return null;
    }
    return new ArtStories.Caption(e.titleZh, e.artistZh, e.storyZh);
  }

  private synchronized Map<String, Entry> entries() {
    if (entries == null) {
      entries = new HashMap<>();
      try {
        if (file().isFile()) {
          JSONObject root = new JSONObject(new String(
              Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8));
          JSONArray names = root.names();
          if (names != null) {
            for (int i = 0; i < names.length(); i++) {
              String id = names.optString(i);
              JSONObject o = root.optJSONObject(id);
              if (o != null) entries.put(id, Entry.fromJson(o));
            }
          }
        }
      } catch (IOException | JSONException e) {
        entries = new HashMap<>(); // corrupt cache: re-enrich from scratch
      }
    }
    return entries;
  }

  private synchronized void persist() {
    try {
      if (!directory.isDirectory() && !directory.mkdirs()) return;
      JSONObject root = new JSONObject();
      for (Map.Entry<String, Entry> e : entries().entrySet()) {
        root.put(e.getKey(), e.getValue().toJson());
      }
      File tmp = new File(directory, "enrichment.json.tmp");
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(root.toString().getBytes(StandardCharsets.UTF_8));
      }
      if (!tmp.renameTo(file())) tmp.delete();
    } catch (IOException | JSONException ignored) {
      // Losing the cache only costs refetching later.
    }
  }

  /**
   * Start one background enrichment run over the given catalog order
   * (caller puts likely-to-show paintings first). No-op if a run is active.
   */
  synchronized void start(List<ArtRepository.Artwork> priorityOrder) {
    if (running) return;
    running = true;
    new Thread(() -> {
      try {
        runBatch(priorityOrder);
      } finally {
        synchronized (ArtEnrichment.this) {
          running = false;
        }
      }
    }, "art-enrichment").start();
  }

  private void runBatch(List<ArtRepository.Artwork> order) {
    long now = System.currentTimeMillis();
    int done = 0;
    for (ArtRepository.Artwork artwork : order) {
      if (done >= BATCH) break;
      Entry existing;
      synchronized (this) {
        existing = entries().get(artwork.id);
      }
      if (existing != null && now - existing.triedAt < RETRY_AFTER_MS) continue;
      if (ArtStories.forArtwork(artwork) != null) continue; // manual entry wins
      try {
        Entry entry = enrichOne(artwork);
        entry.triedAt = System.currentTimeMillis();
        synchronized (this) {
          entries().put(artwork.id, entry);
        }
        persist();
        done++;
        gap();
      } catch (IOException | JSONException e) {
        // Offline or API trouble: stop without marking tried; next launch
        // or catalog refresh resumes.
        return;
      }
    }
  }

  /** Search + verify + collect Chinese text for one painting. */
  Entry enrichOne(ArtRepository.Artwork artwork) throws IOException, JSONException {
    Entry entry = new Entry();
    JSONObject search = getJson(WIKIDATA_API
        + "?action=wbsearchentities&language=en&type=item&limit=5&format=json&search="
        + encode(artwork.title));
    JSONArray hits = search.optJSONArray("search");
    if (hits == null || hits.length() == 0) return entry;

    // One batched entity fetch for all candidates: labels, sitelinks, claims.
    StringBuilder ids = new StringBuilder();
    Map<String, JSONObject> hitById = new HashMap<>();
    for (int i = 0; i < hits.length(); i++) {
      JSONObject hit = hits.optJSONObject(i);
      if (hit == null) continue;
      String qid = hit.optString("id");
      if (qid.isEmpty()) continue;
      if (ids.length() > 0) ids.append('|');
      ids.append(qid);
      hitById.put(qid, hit);
    }
    if (ids.length() == 0) return entry;
    gap();
    JSONObject entities = getJson(WIKIDATA_API
        + "?action=wbgetentities&props=labels|sitelinks|claims"
        + "&languages=zh|zh-cn|zh-hans|en&sitefilter=zhwiki&format=json&ids=" + ids)
        .optJSONObject("entities");
    if (entities == null) return entry;

    for (int i = 0; i < hits.length(); i++) {
      JSONObject hit = hits.optJSONObject(i);
      if (hit == null) continue;
      String qid = hit.optString("id");
      JSONObject entity = entities.optJSONObject(qid);
      if (entity == null) continue;
      if (!strongMatch(artwork, hit.optString("label"), hit.optString("description"), entity)) {
        continue;
      }
      entry.qid = qid;
      entry.titleZh = zhLabel(entity.optJSONObject("labels"));
      String creatorQid = claimEntityId(entity, "P170");
      if (!creatorQid.isEmpty()) {
        gap();
        JSONObject creator = getJson(WIKIDATA_API
            + "?action=wbgetentities&props=labels&languages=zh|zh-cn|zh-hans&format=json&ids="
            + creatorQid).optJSONObject("entities");
        JSONObject creatorEntity = creator == null ? null : creator.optJSONObject(creatorQid);
        if (creatorEntity != null) entry.artistZh = zhLabel(creatorEntity.optJSONObject("labels"));
      }
      JSONObject sitelinks = entity.optJSONObject("sitelinks");
      JSONObject zhwiki = sitelinks == null ? null : sitelinks.optJSONObject("zhwiki");
      String zhTitle = zhwiki == null ? "" : zhwiki.optString("title");
      if (!zhTitle.isEmpty()) {
        gap();
        try {
          JSONObject summary = getJson(ZHWIKI_SUMMARY + encode(zhTitle.replace(' ', '_')));
          entry.storyZh = firstSentence(summary.optString("extract"));
        } catch (IOException e) {
          // Summary fetch failed: keep title/artist, story stays empty.
        }
      }
      return entry;
    }
    return entry; // no candidate verified: recorded as tried, English stays
  }

  /**
   * A candidate is the same painting only on strong evidence: the museum
   * accession/inventory number appears in its description or P217 claim, or
   * the label is exactly the title, the description says "painting by
   * &lt;artist surname&gt;", and the inception year (P571, or the
   * description) matches the catalog year. Series entries, films, songs and
   * same-title works by other artists fail this on purpose.
   */
  static boolean strongMatch(ArtRepository.Artwork artwork, String label,
                             String description, JSONObject entity) {
    String accession = artwork.accession == null ? "" : artwork.accession.trim();
    if (!accession.isEmpty()) {
      if (description != null && description.contains(accession)) return true;
      for (String inventory : claimStrings(entity, "P217")) {
        if (accession.equals(inventory.trim())) return true;
      }
    }
    if (!normalize(label).equals(normalize(artwork.title))) return false;
    String desc = description == null ? "" : description.toLowerCase(Locale.ROOT);
    if (!desc.contains("painting by")) return false;
    String surname = surnameOf(artwork.artist);
    if (surname.isEmpty() || !desc.contains(surname)) return false;
    if (artwork.year == null || artwork.year.isEmpty()) return true;
    if (desc.contains(artwork.year)) return true;
    for (String time : claimTimes(entity, "P571")) {
      if (time.contains(artwork.year)) return true;
    }
    return false;
  }

  static String normalize(String s) {
    if (s == null) return "";
    return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u4e00-\\u9fff]", "");
  }

  /** "Pieter Bruegel the Elder" -> "bruegel"; single names pass through. */
  static String surnameOf(String artist) {
    if (artist == null) return "";
    String[] parts = artist.trim().toLowerCase(Locale.ROOT).split("\\s+");
    // Family name is the last token before a particle/title, covering both
    // "Frederic Edwin Church" and "Pieter Bruegel the Elder".
    String last = "";
    for (String part : parts) {
      if (part.equals("the") || part.equals("elder") || part.equals("younger")) break;
      if (part.length() > 2) last = part;
    }
    return last;
  }

  /** Simplified Chinese label, preferring zh-cn, then zh-hans, then zh. */
  static String zhLabel(JSONObject labels) {
    if (labels == null) return "";
    for (String lang : new String[] {"zh-cn", "zh-hans", "zh"}) {
      JSONObject label = labels.optJSONObject(lang);
      if (label != null && !label.optString("value").isEmpty()) {
        return label.optString("value");
      }
    }
    return "";
  }

  /** First sentence of a summary extract, capped for one caption line. */
  static String firstSentence(String extract) {
    if (extract == null) return "";
    String text = extract.trim().replaceAll("\\s+", " ");
    if (text.isEmpty()) return "";
    int end = text.length();
    for (char stop : new char[] {'。', '！', '？'}) {
      int i = text.indexOf(stop);
      if (i >= 0 && i + 1 < end) end = i + 1;
    }
    String sentence = text.substring(0, end);
    if (sentence.length() > STORY_MAX_CHARS) {
      sentence = sentence.substring(0, STORY_MAX_CHARS) + "…";
    }
    return sentence;
  }

  private static List<String> claimStrings(JSONObject entity, String property) {
    List<String> out = new ArrayList<>();
    for (JSONObject value : claimValues(entity, property)) {
      if (value.has("value") && value.opt("value") instanceof String) {
        out.add(value.optString("value"));
      }
    }
    return out;
  }

  private static List<String> claimTimes(JSONObject entity, String property) {
    List<String> out = new ArrayList<>();
    for (JSONObject value : claimValues(entity, property)) {
      JSONObject v = value.optJSONObject("value");
      if (v != null) out.add(v.optString("time"));
    }
    return out;
  }

  private static String claimEntityId(JSONObject entity, String property) {
    for (JSONObject value : claimValues(entity, property)) {
      JSONObject v = value.optJSONObject("value");
      if (v != null && !v.optString("id").isEmpty()) return v.optString("id");
    }
    return "";
  }

  private static List<JSONObject> claimValues(JSONObject entity, String property) {
    List<JSONObject> out = new ArrayList<>();
    if (entity == null) return out;
    JSONObject claims = entity.optJSONObject("claims");
    JSONArray statements = claims == null ? null : claims.optJSONArray(property);
    if (statements == null) return out;
    for (int i = 0; i < statements.length(); i++) {
      JSONObject statement = statements.optJSONObject(i);
      JSONObject mainsnak = statement == null ? null : statement.optJSONObject("mainsnak");
      JSONObject datavalue = mainsnak == null ? null : mainsnak.optJSONObject("datavalue");
      if (datavalue != null) out.add(datavalue);
    }
    return out;
  }

  private JSONObject getJson(String url) throws IOException, JSONException {
    IOException last = null;
    for (int attempt = 0; attempt < 3; attempt++) {
      if (attempt > 0) {
        try {
          Thread.sleep(REQUEST_GAP_MS * (attempt + 1));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      Request request = new Request.Builder().url(url)
          .header("Accept", "application/json")
          .header("User-Agent", USER_AGENT).build();
      try (Response response = http.newCall(request).execute()) {
        ResponseBody body = response.body();
        if (!response.isSuccessful() || body == null) {
          throw new IOException("Enrichment HTTP " + response.code());
        }
        return new JSONObject(body.string());
      } catch (IOException e) {
        last = e;
      }
    }
    throw last;
  }

  private static String encode(String s) {
    try {
      return URLEncoder.encode(s, "UTF-8");
    } catch (UnsupportedEncodingException e) {
      return s;
    }
  }

  private static void gap() {
    try {
      Thread.sleep(REQUEST_GAP_MS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
