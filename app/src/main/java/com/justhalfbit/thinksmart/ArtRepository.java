package com.justhalfbit.thinksmart;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * CC0 landscape paintings for the photo frame's art mode, from two museum
 * Open Access APIs (both CC0, no key), merged into one catalog. Ids are
 * namespaced by source: {@code cle-} Cleveland, {@code met-} Metropolitan.
 *
 * <p>Cleveland Museum of Art: {@code GET
 * https://openaccess-api.clevelandart.org/api/artworks/?cc0=1&type=Painting&has_image=1}
 * The full catalog (~3,964 paintings at 2026-12-23) pages in with no quantity
 * cap; only landscape works (width &gt; height) are kept. Images use the
 * "web" rendition (~900-1263 px wide), which suits the 1280x800 panel;
 * "print" is the fallback.
 *
 * <p>Metropolitan Museum of Art: the v1 search endpoint was retired
 * 2026-10-01 (410); v1.1 search is paginated ({@code GET
 * https://collectionapi.metmuseum.org/public/collection/v1.1/search?q=*&hasImages=true&medium=Paintings},
 * ~14,470 paintings with images at 2026-12-23). Public-domain and landscape
 * filtering needs one detail request per object, so the Met catalog syncs
 * incrementally in the background: each run checks a bounded batch of ids
 * (throttled), appends accepted works to the catalog, and persists its
 * offset so the next run resumes where it stopped. Images use
 * {@code primaryImageSmall}; {@code primaryImage} is the fallback.
 *
 * <p>The merged catalog and downloaded images are cached on disk so rotation
 * continues offline. Art Institute of Chicago was evaluated and rejected as
 * an image source: its catalog API works but the IIIF image host returns
 * Cloudflare 403 from the test network (2026-12-23).
 */
final class ArtRepository {

  /** One catalog entry. Title/artist are the API's English strings. */
  static final class Artwork {
    final String id;
    final String title;
    final String artist;
    final String year;
    final String imageUrl;
    /** Museum accession/inventory number; verifies Wikidata matches. */
    final String accession;

    Artwork(String id, String title, String artist, String year, String imageUrl) {
      this(id, title, artist, year, imageUrl, "");
    }

    Artwork(String id, String title, String artist, String year, String imageUrl,
            String accession) {
      this.id = id;
      this.title = title;
      this.artist = artist;
      this.year = year;
      this.imageUrl = imageUrl;
      this.accession = accession == null ? "" : accession;
    }

    JSONObject toJson() throws JSONException {
      return new JSONObject()
          .put("id", id).put("title", title).put("artist", artist)
          .put("year", year).put("imageUrl", imageUrl).put("accession", accession);
    }

    static Artwork fromJson(JSONObject o) {
      return new Artwork(o.optString("id"), o.optString("title"),
          o.optString("artist"), o.optString("year"), o.optString("imageUrl"),
          o.optString("accession"));
    }
  }

  /** A downloaded artwork ready to display. */
  static final class Downloaded {
    final Artwork artwork;
    final File file;

    Downloaded(Artwork artwork, File file) {
      this.artwork = artwork;
      this.file = file;
    }
  }

  static final String CLEVELAND_API = "https://openaccess-api.clevelandart.org/api/artworks/";
  static final String MET_SEARCH_API =
      "https://collectionapi.metmuseum.org/public/collection/v1.1/search";
  static final String MET_OBJECT_API =
      "https://collectionapi.metmuseum.org/public/collection/v1/objects/";
  static final int PAGE_SIZE = 100;
  static final int MET_PAGE_SIZE = 500;
  /** Met detail checks per background sync run; the offset persists across runs. */
  static final int MET_BATCH_IDS = 1500;
  /** Pause between API requests so a catalog sync never hammers either museum. */
  static final long REQUEST_GAP_MS = 120;
  /** Refresh catalogs at most weekly; they change slowly. */
  static final long CATALOG_TTL_MS = 7L * 24 * 3600 * 1000;
  /** Image cache cap; oldest files are evicted beyond this. */
  static final int MAX_CACHED_IMAGES = 150;

  private static final Pattern YEAR = Pattern.compile("(\\d{4})");
  /** Met dimensions are height x width: "12 x 16 in. (30.5 x 40.6 cm)". */
  private static final Pattern MET_CM =
      Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*[x×]\\s*([0-9]+(?:\\.[0-9]+)?)\\s*cm");

  private final File directory;
  private final OkHttpClient http;
  private final Random random = new Random();
  private List<Artwork> catalog;
  private String lastShownId;
  private boolean metSyncRunning;
  private ArtEnrichment enrichment;

  ArtRepository(File directory) {
    this(directory, RemotePhotoRepository.createHttpClient());
  }

  ArtRepository(File directory, OkHttpClient http) {
    this.directory = directory;
    this.http = http;
  }

  private File catalogFile() {
    return new File(directory, "catalog.json");
  }

  private File metStateFile() {
    return new File(directory, "met-state.json");
  }

  private File imageDir() {
    return new File(directory, "images");
  }

  // ---- catalog ----

  /**
   * The merged landscape catalog. Loads from disk; on first run (nothing
   * cached) the Cleveland catalog is fetched synchronously — call off the UI
   * thread. A stale Cleveland catalog and the incremental Met sync refresh
   * in the background and never block display. Offline, whatever is cached
   * is returned.
   */
  synchronized List<Artwork> catalog() {
    if (catalog == null) catalog = readCatalogFile();
    boolean hasCleveland = false;
    for (Artwork a : catalog) {
      if (a.id.startsWith("cle-")) { hasCleveland = true; break; }
    }
    if (!hasCleveland) {
      try {
        List<Artwork> fetched = fetchClevelandCatalog();
        if (!fetched.isEmpty()) {
          mergeSource("cle-", fetched);
          writeCatalogFile();
        }
      } catch (IOException | JSONException e) {
        // Offline or API trouble: fall through to whatever is cached.
      }
    } else if (catalogStale()) {
      startBackgroundRefresh();
    }
    startMetSync();
    startEnrichment();
    return new ArrayList<>(catalog);
  }

  /**
   * Caption for display: manual ArtStories entry first, then the automatic
   * Wikidata enrichment, else null (English API text, empty story line).
   */
  ArtStories.Caption captionFor(Artwork artwork) {
    ArtStories.Caption manual = ArtStories.forArtwork(artwork);
    if (manual != null) return manual;
    return enrichment().captionFor(artwork);
  }

  private synchronized ArtEnrichment enrichment() {
    if (enrichment == null) enrichment = new ArtEnrichment(directory, http);
    return enrichment;
  }

  /** Background Chinese-caption enrichment; cached-image paintings first. */
  private void startEnrichment() {
    List<Artwork> order = new ArrayList<>();
    Set<String> cachedIds = new HashSet<>();
    File[] cached = imageDir().listFiles((d, name) -> name.endsWith(".jpg"));
    if (cached != null) {
      for (File f : cached) cachedIds.add(f.getName().replace(".jpg", ""));
    }
    for (Artwork a : catalog) if (cachedIds.contains(a.id)) order.add(a);
    for (Artwork a : catalog) if (!cachedIds.contains(a.id)) order.add(a);
    if (!order.isEmpty()) enrichment().start(order);
  }

  private boolean catalogStale() {
    return !catalogFile().isFile()
        || System.currentTimeMillis() - catalogFile().lastModified() >= CATALOG_TTL_MS;
  }

  /** Replace one source's entries, keeping the other source's. Caller holds the lock. */
  private void mergeSource(String prefix, List<Artwork> fresh) {
    List<Artwork> merged = new ArrayList<>();
    for (Artwork a : catalog) if (!a.id.startsWith(prefix)) merged.add(a);
    merged.addAll(fresh);
    catalog = merged;
  }

  private void startBackgroundRefresh() {
    new Thread(() -> {
      try {
        List<Artwork> fetched = fetchClevelandCatalog();
        if (!fetched.isEmpty()) {
          synchronized (ArtRepository.this) {
            if (catalog == null) catalog = readCatalogFile();
            mergeSource("cle-", fetched);
            writeCatalogFile();
          }
        }
      } catch (IOException | JSONException ignored) {
        // Keep serving the cached catalog; next launch retries.
      }
    }, "art-catalog-refresh").start();
  }

  /** Page through the entire Cleveland CC0 painting catalog; no quantity cap. */
  List<Artwork> fetchClevelandCatalog() throws IOException, JSONException {
    List<Artwork> all = new ArrayList<>();
    int skip = 0;
    int total = Integer.MAX_VALUE;
    while (skip < total) {
      String url = CLEVELAND_API + "?cc0=1&type=Painting&has_image=1"
          + "&limit=" + PAGE_SIZE + "&skip=" + skip
          + "&fields=id,title,creators,creation_date,images,dimensions,accession_number";
      JSONObject page = getJson(url);
      total = page.optJSONObject("info") != null
          ? page.getJSONObject("info").optInt("total", 0) : 0;
      JSONArray data = page.optJSONArray("data");
      if (data == null || data.length() == 0) break;
      all.addAll(parsePage(data));
      skip += data.length();
      gap();
    }
    return all;
  }

  /** Parse one Cleveland API page, keeping only landscape works with a usable image. */
  static List<Artwork> parsePage(JSONArray data) {
    List<Artwork> out = new ArrayList<>();
    for (int i = 0; i < data.length(); i++) {
      JSONObject a = data.optJSONObject(i);
      if (a == null) continue;
      JSONObject dims = a.optJSONObject("dimensions");
      JSONObject box = dims == null ? null : dims.optJSONObject("unframed");
      if (box == null && dims != null) box = dims.optJSONObject("framed");
      if (box == null) continue;
      double w = box.optDouble("width", 0);
      double h = box.optDouble("height", 0);
      if (w <= h) continue; // landscape only
      JSONObject images = a.optJSONObject("images");
      String imageUrl = imageUrl(images, "web");
      if (imageUrl == null) imageUrl = imageUrl(images, "print");
      if (imageUrl == null) continue;
      out.add(new Artwork(
          "cle-" + a.optLong("id"),
          a.optString("title"),
          artistOf(a.optJSONArray("creators")),
          yearOf(a.optString("creation_date")),
          imageUrl,
          a.optString("accession_number")));
    }
    return out;
  }

  private static String imageUrl(JSONObject images, String rendition) {
    if (images == null) return null;
    JSONObject r = images.optJSONObject(rendition);
    if (r == null) return null;
    String url = r.optString("url");
    return url.isEmpty() ? null : url;
  }

  /** "John Singleton Copley (American, 1738-1815)" -> "John Singleton Copley". */
  static String artistOf(JSONArray creators) {
    if (creators == null || creators.length() == 0) return "";
    String description = creators.optJSONObject(0) != null
        ? creators.optJSONObject(0).optString("description") : "";
    int paren = description.indexOf('(');
    return (paren > 0 ? description.substring(0, paren) : description).trim();
  }

  /** "c. 1765" -> "1765"; no year found -> the raw string. */
  static String yearOf(String creationDate) {
    if (creationDate == null) return "";
    Matcher m = YEAR.matcher(creationDate);
    return m.find() ? m.group(1) : creationDate.trim();
  }

  // ---- Met incremental sync ----

  /**
   * Start one background Met sync run if none is running and the previous
   * full pass is missing or older than {@link #CATALOG_TTL_MS}. Each run
   * checks at most {@link #MET_BATCH_IDS} object ids, throttled, and
   * persists its offset; accepted paintings join the catalog as they arrive.
   */
  synchronized void startMetSync() {
    if (metSyncRunning) return;
    JSONObject state = readMetState();
    long doneAt = state.optLong("doneAt", 0);
    if (doneAt > 0 && System.currentTimeMillis() - doneAt < CATALOG_TTL_MS) return;
    metSyncRunning = true;
    new Thread(this::syncMetBatch, "art-met-sync").start();
  }

  private void syncMetBatch() {
    try {
      JSONObject state = readMetState();
      int offset = state.optInt("offset", 0);
      int checked = 0;
      Set<String> known = new HashSet<>();
      synchronized (this) {
        if (catalog == null) catalog = readCatalogFile();
        for (Artwork a : catalog) known.add(a.id);
      }
      while (checked < MET_BATCH_IDS) {
        String url = MET_SEARCH_API + "?q=*&hasImages=true&medium=Paintings"
            + "&limit=" + MET_PAGE_SIZE + "&offset=" + offset;
        JSONObject page = getJson(url);
        int total = page.optInt("total", 0);
        JSONArray ids = page.optJSONArray("objectIDs");
        if (ids == null || ids.length() == 0 || offset >= total) {
          writeMetState(0, System.currentTimeMillis());
          return;
        }
        for (int i = 0; i < ids.length() && checked < MET_BATCH_IDS; i++) {
          long objectId = ids.optLong(i, -1);
          offset++;
          checked++;
          if (objectId < 0 || known.contains("met-" + objectId)) continue;
          gap();
          try {
            Artwork artwork = parseMetObject(getJson(MET_OBJECT_API + objectId));
            if (artwork != null) {
              synchronized (this) {
                catalog.add(artwork);
                known.add(artwork.id);
                if (checked % 100 == 0) writeCatalogFile();
              }
            }
          } catch (IOException | JSONException e) {
            // One bad object must not stall the sync; it is skipped for this
            // pass and revisited on the next weekly pass.
          }
        }
        writeMetState(offset, 0);
        synchronized (this) {
          writeCatalogFile();
        }
        if (offset >= total) {
          writeMetState(0, System.currentTimeMillis());
          return;
        }
        gap();
      }
    } catch (IOException | JSONException e) {
      // Offline or API trouble: offset already persisted per page; the next
      // catalog() call resumes the sync.
    } finally {
      synchronized (this) {
        metSyncRunning = false;
        if (catalog != null) writeCatalogFile();
      }
    }
  }

  /**
   * One Met object detail -> catalog entry, or null unless it is public
   * domain, landscape, and has an image. Landscape is judged from the
   * structured {@code measurements} (Overall element, cm) when present,
   * else from the first cm pair in the {@code dimensions} string
   * (height x width); when neither parses the work is skipped rather than
   * guessed — the catalog is large enough without it.
   */
  static Artwork parseMetObject(JSONObject o) {
    if (o == null || !o.optBoolean("isPublicDomain", false)) return null;
    if (!metLandscape(o)) return null;
    String imageUrl = o.optString("primaryImageSmall");
    if (imageUrl.isEmpty()) imageUrl = o.optString("primaryImage");
    if (imageUrl.isEmpty()) return null;
    return new Artwork(
        "met-" + o.optLong("objectID"),
        o.optString("title"),
        o.optString("artistDisplayName").trim(),
        yearOf(o.optString("objectDate")),
        imageUrl,
        o.optString("accessionNumber"));
  }

  static boolean metLandscape(JSONObject o) {
    JSONArray measurements = o.optJSONArray("measurements");
    if (measurements != null) {
      JSONObject fallback = null;
      for (int i = 0; i < measurements.length(); i++) {
        JSONObject m = measurements.optJSONObject(i);
        if (m == null) continue;
        JSONObject dims = m.optJSONObject("elementMeasurements");
        if (dims == null) continue;
        if ("Overall".equals(m.optString("elementName"))) {
          return dims.optDouble("Height", 0) > 0
              && dims.optDouble("Width", 0) > dims.optDouble("Height", 0);
        }
        if (fallback == null) fallback = dims;
      }
      if (fallback != null) {
        return fallback.optDouble("Height", 0) > 0
            && fallback.optDouble("Width", 0) > fallback.optDouble("Height", 0);
      }
    }
    Matcher m = MET_CM.matcher(o.optString("dimensions"));
    if (!m.find()) return false;
    double height = Double.parseDouble(m.group(1));
    double width = Double.parseDouble(m.group(2));
    return width > height;
  }

  private JSONObject readMetState() {
    try {
      if (metStateFile().isFile()) {
        return new JSONObject(new String(
            Files.readAllBytes(metStateFile().toPath()), StandardCharsets.UTF_8));
      }
    } catch (IOException | JSONException ignored) {
      // Corrupt state restarts the Met pass from the beginning.
    }
    return new JSONObject();
  }

  private void writeMetState(int offset, long doneAt) {
    try {
      if (!directory.isDirectory() && !directory.mkdirs()) return;
      JSONObject state = new JSONObject().put("offset", offset).put("doneAt", doneAt);
      File tmp = new File(directory, "met-state.json.tmp");
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(state.toString().getBytes(StandardCharsets.UTF_8));
      }
      if (!tmp.renameTo(metStateFile())) tmp.delete();
    } catch (IOException | JSONException ignored) {
      // Losing the offset only rechecks some ids next run.
    }
  }

  // ---- catalog file ----

  private List<Artwork> readCatalogFile() {
    List<Artwork> out = new ArrayList<>();
    try {
      if (!catalogFile().isFile()) return out;
      String text = new String(Files.readAllBytes(catalogFile().toPath()),
          StandardCharsets.UTF_8);
      JSONArray array = new JSONArray(text);
      for (int i = 0; i < array.length(); i++) {
        JSONObject o = array.optJSONObject(i);
        if (o != null) out.add(Artwork.fromJson(o));
      }
    } catch (IOException | JSONException e) {
      return new ArrayList<>();
    }
    return out;
  }

  /** Caller holds the lock. */
  private void writeCatalogFile() {
    try {
      if (!directory.isDirectory() && !directory.mkdirs()) return;
      JSONArray array = new JSONArray();
      for (Artwork a : catalog) array.put(a.toJson());
      File tmp = new File(directory, "catalog.json.tmp");
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(array.toString().getBytes(StandardCharsets.UTF_8));
      }
      if (!tmp.renameTo(catalogFile())) tmp.delete();
    } catch (IOException | JSONException ignored) {
      // Cache write failure only costs a refetch next launch.
    }
  }

  // ---- images ----

  /**
   * Pick a random landscape painting (not the one just shown) and return its
   * image file, downloading and caching it first if needed. Blocking; call
   * off the UI thread. Returns null when nothing is available (e.g. first
   * run while offline).
   */
  Downloaded nextArtwork() {
    List<Artwork> all = catalog();
    if (all.isEmpty()) return null;
    for (int attempt = 0; attempt < 8; attempt++) {
      Artwork pick = all.get(random.nextInt(all.size()));
      if (all.size() > 1 && pick.id.equals(lastShownId)) continue;
      try {
        File file = imageFile(pick);
        if (!file.isFile() || file.length() < 10_000) download(pick, file);
        if (RemotePhotoRepository.looksComplete(file)) {
          lastShownId = pick.id;
          evictOldImages();
          return new Downloaded(pick, file);
        }
        file.delete();
      } catch (IOException e) {
        // Try another painting; a single bad URL must not stall rotation.
      }
    }
    // Offline fallback: any complete image already in the cache.
    File[] cached = imageDir().listFiles((d, name) -> name.endsWith(".jpg"));
    if (cached != null) {
      for (File f : cached) {
        if (RemotePhotoRepository.looksComplete(f)) {
          String id = f.getName().replace(".jpg", "");
          for (Artwork a : all) {
            if (a.id.equals(id)) return new Downloaded(a, f);
          }
        }
      }
    }
    return null;
  }

  private File imageFile(Artwork artwork) {
    return new File(imageDir(), artwork.id + ".jpg");
  }

  private void download(Artwork artwork, File target) throws IOException {
    if (!imageDir().isDirectory() && !imageDir().mkdirs()) {
      throw new IOException("Cannot create art cache");
    }
    Request request = new Request.Builder().url(artwork.imageUrl)
        .header("Accept", "image/*").build();
    File tmp = new File(imageDir(), artwork.id + ".tmp");
    try (Response response = http.newCall(request).execute()) {
      ResponseBody body = response.body();
      if (!response.isSuccessful() || body == null) {
        throw new IOException("Art HTTP " + response.code());
      }
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(body.bytes());
      }
    }
    if (!tmp.renameTo(target)) {
      tmp.delete();
      throw new IOException("Cannot cache art image");
    }
  }

  private void evictOldImages() {
    File[] files = imageDir().listFiles((d, name) -> name.endsWith(".jpg"));
    if (files == null || files.length <= MAX_CACHED_IMAGES) return;
    Arrays.sort(files, Comparator.comparingLong(File::lastModified));
    for (int i = 0; i < files.length - MAX_CACHED_IMAGES; i++) files[i].delete();
  }

  /** GET JSON with a few retries; catalog syncs are background work. */
  private JSONObject getJson(String url) throws IOException, JSONException {
    IOException last = null;
    for (int attempt = 0; attempt < 3; attempt++) {
      if (attempt > 0) gap();
      Request request = new Request.Builder().url(url)
          .header("Accept", "application/json").build();
      try (Response response = http.newCall(request).execute()) {
        ResponseBody body = response.body();
        if (!response.isSuccessful() || body == null) {
          throw new IOException("Art catalog HTTP " + response.code());
        }
        return new JSONObject(body.string());
      } catch (IOException e) {
        last = e;
      }
    }
    throw last;
  }

  private static void gap() {
    try {
      Thread.sleep(REQUEST_GAP_MS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
