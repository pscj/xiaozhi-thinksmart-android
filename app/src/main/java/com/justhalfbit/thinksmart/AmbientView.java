package com.justhalfbit.thinksmart;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.ExifInterface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Animation;
import android.view.animation.ScaleAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import okhttp3.Call;

/**
 * Standby display with information, photo frame, art and aquarium modes.
 *
 * <p>MainActivity owns the when: it shows this view after 60 s with no conversation and no
 * touch, using the selected mode, and hides it on any touch or wake-word hit
 * (activity-level dispatchTouchEvent and the snapshot flow both funnel into its touch()). This
 * view only renders and never touches the voice path — the wake word keeps running in
 * VoiceService whatever is on screen, and hiding is purely visual.
 *
 * <p>Screen care, as specced with the web prototype: the info layer shifts by a few px every
 * minute against the same-colour background (burn-in). Night dimming stays the activity's job
 * (its sleep-window brightness covers this view too, since it lives in the same window).
 *
 * <p>The photo frame downloads random originals from {@link RemotePhotoRepository#DEFAULT_URL}.
 * One next image is prefetched while the current image stays visible for at least five minutes.
 * A late or failed request never clears the current image. The last displayed image is cached.
 *
 * <p>The info screen's ground is a solid cream (the light theme): the background layer
 * still rotates the {@code photos/} pictures when the folder holds any, otherwise the
 * bundled defaults in {@code assets/ambient_bg} — the same four scenic photos the web
 * prototype used — but an opaque cream scrim covers them, so the photos never show
 * through on the info screen. These information-screen sources are independent of the
 * remote photo frame.
 */
final class AmbientView extends FrameLayout {

  enum Mode {
    INFO("信息屏模式"),
    PHOTO("相框模式"),
    ART("名画模式"),
    AQUARIUM("水族馆模式");

    final String title;

    Mode(String title) {
      this.title = title;
    }

    static Mode fromName(String name) {
      for (Mode mode : values()) if (mode.name().equalsIgnoreCase(name)) return mode;
      return INFO;
    }
  }

  private AquariumView aquarium;

  Mode mode = Mode.INFO;

  private final FrameLayout bgLayer;
  private final ImageView bgA, bgB;
  private final View bgScrim;
  private final LinearLayout infoLayer;
  private final FrameLayout photoLayer;
  private final TextView timeText, dateText, wxCity, wxFallback, newsTag, photoClock, photoDate;
  private final LinearLayout photoClockBlock;
  private final View photoTopGradient;
  private final LinearLayout leftCol;
  private final LinearLayout wxCluster;
  private final WeatherIconView wxIcon;
  private final GlyphTextView wxCondGlyph, wxTempGlyph;
  private final View wxDivider;
  private final LinearLayout wxDetails;
  private final LinearLayout wxForecast;
  private final FrameLayout[] fcCards = new FrameLayout[3];
  private final WeatherIconView[] fcIcons = new WeatherIconView[3];
  private final LinearLayout[] fcLines = new LinearLayout[3];
  private final TextView[] fcLine1 = new TextView[3];
  private final TextView[] fcLine2 = new TextView[3];
  private final LinearLayout newsList;
  private final LinearLayout dressPanel;
  private final LinearLayout dressRows;
  private final LinearLayout wakeBar;
  private final TextView wakeText;
  private final ImageView photoA, photoB, photoFallback;
  private final TextView photoEmpty;
  private final FrameLayout artCaption;
  private final TextView artTitle, artMeta, artStory;

  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Runnable clockTick =
      new Runnable() {
        public void run() {
          if (!isShowing()) return;
          renderClock();
          if (mode == Mode.INFO) {
            refreshData();
            healNewsRowCount();
          }
          ui.postDelayed(this, 1000);
        }
      };
  private final Runnable shiftTick =
      new Runnable() {
        public void run() {
          if (!isShowing()) return;
          shiftStep = (shiftStep + 1) % SHIFTS.length;
          infoLayer.setTranslationX(SHIFTS[shiftStep][0] * density());
          infoLayer.setTranslationY(SHIFTS[shiftStep][1] * density());
          ui.postDelayed(this, SHIFT_MS);
        }
      };
  private final Runnable photoTick =
      this::advancePhotoIfReady;
  private final Runnable photoRetry = this::prefetchCurrent;
  private final Runnable bgTick =
      new Runnable() {
        public void run() {
          if (!isShowing() || mode != Mode.INFO) return;
          if (bgCount() > 1) {
            bgIndex = (bgIndex + 1) % bgCount();
            showBackground(bgIndex, true);
          }
          ui.postDelayed(this, BG_MS);
        }
      };

  /**
   * The one driver behind the news titles' synchronized scroll (see
   * NewsScrollClock): every tick derives each row's offset from the same
   * elapsed reading, so the rows start together, travel at one speed, wrap
   * around their own loops and park at their heads together. It only runs
   * while the info screen is showing and some title actually overflows;
   * renderNews re-arms it for every new row set, hide() drops it.
   */
  private final Runnable newsScrollTick =
      new Runnable() {
        public void run() {
          if (!isShowing() || mode != Mode.INFO || newsScrollMaxLoopPx <= 0) return;
          int shared =
              NewsScrollClock.sharedOffsetPx(
                  SystemClock.uptimeMillis() - newsScrollAnchorMs,
                  newsScrollMaxLoopPx,
                  dp(NEWS_SCROLL_SPEED_DP));
          for (NewsTitleView title : newsTitleViews) {
            title.setScrollOffsetPx(
                NewsScrollClock.rowOffsetPx(shared, title.loopLengthPx()));
          }
          ui.postDelayed(this, NEWS_SCROLL_TICK_MS);
        }
      };

  private AmbientRepository repo;
  private File photosDir;
  private Supplier<String> wakePhrase;
  private long lastWeatherFetchMs, lastNewsFetchMs;

  private RemotePhotoRepository remotePhotos;
  private ArtRepository artRepository;
  private boolean artLoading;
  private Bitmap pendingArt;
  private Mode frontMode;
  // Keep the sampled photo and its rotation deadline while art owns the image views.
  private Bitmap savedPhoto;
  private long savedPhotoDueAt;
  private ArtRepository.Artwork pendingArtwork, frontArtwork;
  private Call photoCall;
  private boolean photoLoading;
  private boolean photoPrepared, fallbackLoading;
  private Bitmap fallbackBitmap;
  private long photoDownloadedBytes;
  private int photoGeneration;
  private long photoDueAt;
  private Bitmap pendingPhoto, retiringPhoto;
  private File pendingPhotoFile;
  /** The "today" the dressing panel currently shows; rebuilt when the date rolls over. */
  private LocalDate dressDate;
  /** The last news feed rendered; re-rendered when the news list's height changes. */
  private AmbientData.NewsFeed lastNewsFeed;
  /** Title views of the currently rendered news rows, in row order; rebuilt by renderNews. */
  private final List<NewsTitleView> newsTitleViews = new ArrayList<>();
  /** Longest title loop (px) among the current rows; 0 = nothing needs to scroll. */
  private int newsScrollMaxLoopPx;
  /** Monotonic anchor (uptimeMillis) of the current news scroll cycle. */
  private long newsScrollAnchorMs;
  private boolean frontIsA = true;
  private Bitmap frontBitmap;
  private int shiftStep;

  // Info-screen background: the user's photos when the folder has any, else the bundled
  // defaults (bgAssetNames holds file names inside assets/ambient_bg).
  private List<File> bgFiles = new ArrayList<>();
  private List<String> bgAssetNames = new ArrayList<>();
  private int bgIndex;
  private boolean bgFrontIsA = true;
  private Bitmap bgFrontBitmap;

  AmbientView(Context context) {
    super(context);
    remotePhotos = RemotePhotoRepository.forApp(new File(context.getFilesDir(), "photo-frame"));
    artRepository = new ArtRepository(new File(context.getFilesDir(), "art-mode"));
    setBackgroundColor(0xff050813);
    setVisibility(GONE);

    // ---- background layer: photo at the very bottom, the opaque cream ground over it ----
    bgLayer = new FrameLayout(context);
    addView(bgLayer, new FrameLayout.LayoutParams(-1, -1));
    bgA = photoImage(context);
    bgB = photoImage(context);
    bgLayer.addView(bgA, new FrameLayout.LayoutParams(-1, -1));
    bgLayer.addView(bgB, new FrameLayout.LayoutParams(-1, -1));
    bgScrim = new View(context);
    bgScrim.setBackgroundColor(SCRIM_COLOR);
    bgLayer.addView(bgScrim, new FrameLayout.LayoutParams(-1, -1));

    // ---- info layer ----
    // Bottom padding reserves the wake bar's strip: the news region ends above the bar, so
    // the last item can never slide under it.
    infoLayer = new LinearLayout(context);
    infoLayer.setOrientation(LinearLayout.VERTICAL);
    infoLayer.setPadding(dp(48), dp(INFO_PAD_TOP_DP), dp(48), dp(WAKE_BAR_H + 2));
    // The clock lift (see alignClockBlock) pulls the clock column above the top
    // row's frame — which is also above this layer's padding box. A ViewGroup
    // clips its children's drawing to that box by default, so the lifted clock
    // glyphs were shaved at exactly that line: the row clips first-hand, and
    // this layer would clip at the same line even if the row did not. Growing
    // the top padding (the first attempted fix) only moved the whole row down
    // the panel — the cut is measured from the row, not the panel edge, so it
    // never changed. Neither the layer nor the row may clip; the first clip
    // left above them is the panel edge itself, and alignClockBlock's padding
    // formula keeps the lifted ink physically clear of it.
    infoLayer.setClipChildren(false);
    infoLayer.setClipToPadding(false);
    addView(infoLayer, new FrameLayout.LayoutParams(-1, -1));

    LinearLayout top = new LinearLayout(context);
    top.setOrientation(LinearLayout.HORIZONTAL);
    top.setGravity(Gravity.TOP);
    top.setClipChildren(false);
    top.setClipToPadding(false);
    infoLayer.addView(top, new LinearLayout.LayoutParams(-1, -2));

    // The clock block: taller than the weather side it shares the top row with (the
    // 96 sp line reserves the font's full top..bottom), so renderWeather shifts it by
    // the measured difference — see alignClockBlock — until the date line's top
    // meets the weather cluster's bottom.
    leftCol = new LinearLayout(context);
    leftCol.setOrientation(LinearLayout.VERTICAL);
    top.addView(leftCol, new LinearLayout.LayoutParams(0, -2, 1.2f));
    timeText = text("", 96, 0xff40342a);
    timeText.setTypeface(null, Typeface.BOLD);
    leftCol.addView(timeText);
    dateText = text("", 24, 0xff7a6a58);
    LinearLayout.LayoutParams dateParams = new LinearLayout.LayoutParams(-2, -2);
    dateParams.topMargin = dp(6);
    leftCol.addView(dateText, dateParams);

    LinearLayout right = new LinearLayout(context);
    right.setOrientation(LinearLayout.VERTICAL);
    right.setGravity(Gravity.END);
    top.addView(right, new LinearLayout.LayoutParams(0, -2, 1f));
    wxCity = text("", 20, 0xff7a6a58);
    wxCity.setGravity(Gravity.END);
    right.addView(wxCity);
    // Graceful-degradation line: shown only when no reading is available at all, in
    // place of the whole weather cluster, so the corner never shows a half-empty layout.
    wxFallback = text("天气暂不可用", 24, 0xff40342a);
    wxFallback.setGravity(Gravity.END);
    wxFallback.setVisibility(GONE);
    LinearLayout.LayoutParams fallbackParams = new LinearLayout.LayoutParams(-1, -2);
    fallbackParams.topMargin = dp(16);
    right.addView(wxFallback, fallbackParams);

    // Weather cluster (the approved ref11 composition): one compact group, right-aligned
    // as a whole under the city name — an icon column (drawn icon with its condition text
    // centred directly under it), the live temperature as exact glyphs spanning that
    // column's full height, a hairline, then the detail rows (name fixed-width, the
    // value column measured to its widest value so the two sit tight together). No AQI
    // (the hub has none), no ultraviolet
    // row, no "updated at" line: just the cluster.
    wxCluster = new LinearLayout(context);
    wxCluster.setOrientation(LinearLayout.HORIZONTAL);
    wxCluster.setGravity(Gravity.END | Gravity.TOP);
    LinearLayout.LayoutParams clusterParams = new LinearLayout.LayoutParams(-1, -2);
    clusterParams.topMargin = dp(10);
    right.addView(wxCluster, clusterParams);

    LinearLayout iconCol = new LinearLayout(context);
    iconCol.setOrientation(LinearLayout.VERTICAL);
    iconCol.setGravity(Gravity.CENTER_HORIZONTAL);
    wxCluster.addView(iconCol, new LinearLayout.LayoutParams(-2, -2));
    wxIcon = new WeatherIconView(context);
    iconCol.addView(wxIcon, new LinearLayout.LayoutParams(dp(WX_ICON_DP), dp(WX_ICON_DP)));
    wxCondGlyph = new GlyphTextView(context, false);
    LinearLayout.LayoutParams condParams = new LinearLayout.LayoutParams(-2, -2);
    condParams.topMargin = dp(WX_COND_GAP_DP);
    iconCol.addView(wxCondGlyph, condParams);

    wxTempGlyph = new GlyphTextView(context, true);
    LinearLayout.LayoutParams tempGlyphParams = new LinearLayout.LayoutParams(-2, -2);
    tempGlyphParams.leftMargin = dp(10);
    wxCluster.addView(wxTempGlyph, tempGlyphParams);

    wxDivider = new View(context);
    wxDivider.setBackgroundColor(0xffeadfc8);
    LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(dp(1), dp(80));
    dividerParams.leftMargin = dp(14);
    dividerParams.rightMargin = dp(14);
    wxCluster.addView(wxDivider, dividerParams);

    wxDetails = new LinearLayout(context);
    wxDetails.setOrientation(LinearLayout.VERTICAL);
    wxCluster.addView(wxDetails, new LinearLayout.LayoutParams(dp(WX_DETAILS_W_DP), dp(80)));

    // ---- three-day forecast strip: equal translucent cards under the cluster ----
    wxForecast = new LinearLayout(context);
    wxForecast.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams forecastParams =
        new LinearLayout.LayoutParams(-1, dp(FORECAST_H_DP));
    forecastParams.topMargin = dp(8);
    infoLayer.addView(wxForecast, forecastParams);
    for (int i = 0; i < fcCards.length; i++) {
      FrameLayout card = new FrameLayout(context);
      GradientDrawable cardBg = new GradientDrawable();
      cardBg.setColor(0xfffffdf8);
      cardBg.setCornerRadius(dp(14));
      cardBg.setStroke(dp(1), 0xffebdfc6);
      card.setBackground(cardBg);
      LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(0, -1, 1);
      if (i > 0) cardParams.leftMargin = dp(16);
      wxForecast.addView(card, cardParams);
      fcCards[i] = card;
      // Icon + two lines as one group, centred in the card (the mock's composition).
      LinearLayout group = new LinearLayout(context);
      group.setOrientation(LinearLayout.HORIZONTAL);
      group.setGravity(Gravity.CENTER_VERTICAL);
      card.addView(group, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
      fcIcons[i] = new WeatherIconView(context);
      group.addView(fcIcons[i], new LinearLayout.LayoutParams(dp(40), dp(40)));
      LinearLayout lines = new LinearLayout(context);
      lines.setOrientation(LinearLayout.VERTICAL);
      LinearLayout.LayoutParams linesParams = new LinearLayout.LayoutParams(-2, -2);
      linesParams.leftMargin = dp(10);
      group.addView(lines, linesParams);
      fcLines[i] = lines;
      fcLine1[i] = text("", 19, 0xff40342a);
      fcLine1[i].setTypeface(null, Typeface.BOLD);
      fcLine1[i].setSingleLine(true);
      lines.addView(fcLine1[i]);
      fcLine2[i] = text("", 19, 0xff7a6a58);
      fcLine2[i].setSingleLine(true);
      LinearLayout.LayoutParams line2Params = new LinearLayout.LayoutParams(-2, -2);
      line2Params.topMargin = dp(3);
      lines.addView(fcLine2[i], line2Params);
    }

    // ---- news column + tomorrow's dressing-guide panel ----
    // The panel takes the news region's right side (its right edge lines up with the
    // forecast cards'); the news column narrows to what is left and its titles truncate
    // at the panel's left edge instead of running under it. The panel is anchored to
    // the region's bottom edge, level with the news column's end.
    LinearLayout newsArea = new LinearLayout(context);
    newsArea.setOrientation(LinearLayout.HORIZONTAL);
    infoLayer.addView(newsArea, new LinearLayout.LayoutParams(-1, 0, 1));

    LinearLayout newsCol = new LinearLayout(context);
    newsCol.setOrientation(LinearLayout.VERTICAL);
    newsArea.addView(newsCol, new LinearLayout.LayoutParams(0, -1, 1));

    LinearLayout newsHead = new LinearLayout(context);
    newsHead.setOrientation(LinearLayout.HORIZONTAL);
    newsHead.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams headParams = new LinearLayout.LayoutParams(-1, -2);
    headParams.topMargin = dp(8);
    newsCol.addView(newsHead, headParams);
    TextView newsTitle = text("今日 AI 新闻", 21, 0xff40342a);
    newsTitle.setTypeface(null, Typeface.BOLD);
    newsHead.addView(newsTitle);
    newsTag = text("示例 · 数据源待接入", 13, 0xff7a5a34);
    newsTag.setPadding(dp(10), dp(3), dp(10), dp(3));
    GradientDrawable tagBg = new GradientDrawable();
    tagBg.setColor(0xfff0e4ce);
    tagBg.setCornerRadius(dp(12));
    tagBg.setStroke(dp(1), 0xffebdfc6);
    newsTag.setBackground(tagBg);
    LinearLayout.LayoutParams tagParams = new LinearLayout.LayoutParams(-2, -2);
    tagParams.leftMargin = dp(12);
    newsHead.addView(newsTag, tagParams);

    newsList = new LinearLayout(context);
    newsList.setOrientation(LinearLayout.VERTICAL);
    newsCol.addView(newsList, new LinearLayout.LayoutParams(-1, 0, 1));
    // The visible row count follows the list's real height (see renderNews): when the
    // region's height settles or changes — the forecast strip appearing, the info
    // layer's top padding growing for the lifted clock block — re-render the last
    // feed so the rows refill the space instead of leaving it empty. The list's own
    // height comes from its weighted slot, never from its children, so re-rendering
    // cannot retrigger this.
    newsList.addOnLayoutChangeListener(
        (v, l, t, r, b, ol, ot, orr, ob) -> {
          if (b - t != ob - ot && lastNewsFeed != null) {
            // Posted, not run inline: the child list must not change mid-layout.
            ui.post(() -> renderNews(lastNewsFeed));
          }
        });

    // The dressing panel's title is exactly 「五行穿衣」 — no date or ganzhi suffix;
    // its today/tomorrow groups are (re)built by renderDressPanel whenever the date
    // rolls over.
    dressPanel = new LinearLayout(context);
    dressPanel.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable dressBg = new GradientDrawable();
    dressBg.setColor(0xfffffdf8);
    dressBg.setCornerRadius(dp(14));
    dressBg.setStroke(dp(1), 0xffebdfc6);
    dressPanel.setBackground(dressBg);
    dressPanel.setPadding(dp(DRESS_PAD_H_DP), dp(8), dp(DRESS_PAD_H_DP), dp(8));
    LinearLayout.LayoutParams dressParams = new LinearLayout.LayoutParams(dp(DRESS_W_DP), -2);
    dressParams.leftMargin = dp(16);
    // Bottom-anchored: the panel's lower edge sits on the news region's bottom edge,
    // level with where the news column ends, instead of hanging from the region's top.
    dressParams.gravity = Gravity.BOTTOM;
    newsArea.addView(dressPanel, dressParams);
    TextView dressTitle = text(DRESS_TITLE, 20, 0xff40342a);
    dressTitle.setTypeface(null, Typeface.BOLD);
    dressTitle.setGravity(Gravity.CENTER_VERTICAL);
    dressPanel.addView(dressTitle, new LinearLayout.LayoutParams(-1, dp(DRESS_TITLE_H_DP)));
    dressRows = new LinearLayout(context);
    dressRows.setOrientation(LinearLayout.VERTICAL);
    dressPanel.addView(dressRows);

    // ---- wake hint bar: its own full-width strip pinned to the very bottom, a sibling of
    // the info layer (not part of its flow), with an opaque band so it reads as a bar and
    // the news above can never run under it. The phrase follows the configured wake word;
    // the literal here is only the pre-bind placeholder. ----
    wakeBar = new LinearLayout(context);
    wakeBar.setOrientation(LinearLayout.HORIZONTAL);
    wakeBar.setGravity(Gravity.CENTER);
    // The bar's own ground, with the divider colour showing through as a 1 dp top
    // edge: a plain colour background cannot draw just one edge, so the fill layer is
    // inset from the top of a full-size divider-coloured layer.
    GradientDrawable wakeFill = new GradientDrawable();
    wakeFill.setColor(WAKE_BAR_BG);
    LayerDrawable wakeBg =
        new LayerDrawable(new Drawable[] {new ColorDrawable(WAKE_BAR_EDGE), wakeFill});
    wakeBg.setLayerInset(1, 0, dp(1), 0, 0);
    wakeBar.setBackground(wakeBg);
    wakeBar.setVisibility(GONE);
    addView(
        wakeBar,
        new FrameLayout.LayoutParams(-1, dp(WAKE_BAR_H), Gravity.BOTTOM));
    wakeText = text("喊「小麦小麦」随时唤醒我", 17, 0xff7a6a58);
    wakeBar.addView(wakeText, new LinearLayout.LayoutParams(-2, -2));

    // ---- photo layer ----
    photoLayer = new FrameLayout(context);
    photoLayer.setVisibility(GONE);
    addView(photoLayer, new FrameLayout.LayoutParams(-1, -1));
    photoFallback = photoImage(context);
    photoLayer.addView(photoFallback, new FrameLayout.LayoutParams(-1, -1));
    photoA = photoImage(context);
    photoB = photoImage(context);
    photoLayer.addView(photoA, new FrameLayout.LayoutParams(-1, -1));
    photoLayer.addView(photoB, new FrameLayout.LayoutParams(-1, -1));
    photoEmpty = text("正在后台下载照片…", 14, 0xfff4f6fa);
    photoEmpty.setGravity(Gravity.CENTER);
    photoEmpty.setShadowLayer(dp(2), 0, dp(1), 0x99000000);
    photoEmpty.setPadding(dp(16), dp(9), dp(16), dp(9));
    GradientDrawable loadingBackground = new GradientDrawable();
    loadingBackground.setColor(0x66000000);
    loadingBackground.setCornerRadius(dp(18));
    photoEmpty.setBackground(loadingBackground);
    photoEmpty.setVisibility(GONE);
    FrameLayout.LayoutParams loadingParams = new FrameLayout.LayoutParams(-2, -2,
        Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    loadingParams.topMargin = dp(20);
    photoLayer.addView(photoEmpty, loadingParams);
    // Invisible top gradient (user-approved spec, 2026-11-24): rgba(0,0,0,0.35)
    // at the top edge, 0.15 at 55%, fully transparent at the bottom of a band
    // 35% of the screen tall, so the white clock text stays readable on bright
    // photos without any visible frame. GradientDrawable spaces its colors
    // evenly, so five stops approximate that piecewise-linear curve.
    photoTopGradient = new View(context);
    photoTopGradient.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        new int[] {0x59000000, 0x42000000, 0x2b000000, 0x15000000, 0x00000000}));
    photoLayer.addView(photoTopGradient, new FrameLayout.LayoutParams(-1, 0, Gravity.TOP));
    photoClockBlock = new LinearLayout(context);
    photoClockBlock.setOrientation(LinearLayout.VERTICAL);
    photoClockBlock.setGravity(Gravity.CENTER_HORIZONTAL);
    photoClockBlock.setPadding(dp(20), 0, dp(20), 0);
    photoClock = text("", 100, 0xffffffff);
    photoClock.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    photoClock.setGravity(Gravity.CENTER);
    photoClock.setIncludeFontPadding(false);
    photoClock.setSingleLine(true);
    photoClock.setLetterSpacing(-0.035f);
    photoClock.setFontFeatureSettings("tnum");
    photoClock.setShadowLayer(dp(3), 0, dp(1), 0x55000000);
    photoClockBlock.addView(photoClock, new LinearLayout.LayoutParams(-2, -2));
    photoDate = text("", 20, 0xffffffff);
    photoDate.setGravity(Gravity.CENTER);
    photoDate.setIncludeFontPadding(false);
    photoDate.setSingleLine(true);
    photoDate.setLetterSpacing(0.01f);
    photoDate.setShadowLayer(dp(2), 0, dp(1), 0x66000000);
    photoClockBlock.addView(photoDate, new LinearLayout.LayoutParams(-2, -2));
    FrameLayout.LayoutParams clockParams =
        new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    photoLayer.addView(photoClockBlock, clockParams);
    // Art-mode caption (user-approved mock, 2026-12-23): bottom gradient band,
    // gold rule, then title / artist·year / one story line. No museum credit
    // at bottom right and nothing after the year — both deleted by the user.
    artCaption = new FrameLayout(context);
    artCaption.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        new int[] {0x00000000, 0x59000000, 0xa6000000, 0xd6000000}));
    artCaption.setVisibility(GONE);
    LinearLayout captionRow = new LinearLayout(context);
    captionRow.setOrientation(LinearLayout.HORIZONTAL);
    captionRow.setGravity(Gravity.BOTTOM);
    captionRow.setPadding(dp(36), 0, dp(36), dp(28));
    View goldRule = new View(context);
    goldRule.setBackgroundColor(0xffc9a227);
    LinearLayout.LayoutParams ruleParams = new LinearLayout.LayoutParams(dp(3), dp(73));
    ruleParams.rightMargin = dp(16);
    captionRow.addView(goldRule, ruleParams);
    LinearLayout captionTexts = new LinearLayout(context);
    captionTexts.setOrientation(LinearLayout.VERTICAL);
    artTitle = text("", 32, 0xfffffcf5);
    artTitle.setTypeface(Typeface.create("serif", Typeface.BOLD));
    artTitle.setSingleLine(true);
    artTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
    captionTexts.addView(artTitle, new LinearLayout.LayoutParams(-1, -2));
    artMeta = text("", 15, 0xffdcd6c8);
    artMeta.setSingleLine(true);
    captionTexts.addView(artMeta, new LinearLayout.LayoutParams(-1, -2));
    artStory = text("", 16, 0xfff0ece2);
    artStory.setSingleLine(true);
    artStory.setEllipsize(android.text.TextUtils.TruncateAt.END);
    captionTexts.addView(artStory, new LinearLayout.LayoutParams(-1, -2));
    captionRow.addView(captionTexts, new LinearLayout.LayoutParams(0, -2, 1));
    artCaption.addView(captionRow,
        new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    photoLayer.addView(artCaption,
        new FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM));
  }

  private void requestArtCaption(ArtRepository.Artwork artwork, int generation, int attempt) {
    new Thread(() -> {
      boolean complete = artRepository.loadCaption(artwork);
      ui.post(() -> {
        if (generation != photoGeneration) return;
        if (frontArtwork == artwork && mode == Mode.ART) showArtCaption(artwork);
        if (!complete && attempt < 2) {
          ui.postDelayed(() -> {
            if (generation == photoGeneration && (frontArtwork == artwork || pendingArtwork == artwork)) {
              requestArtCaption(artwork, generation, attempt + 1);
            }
          }, attempt == 0 ? 30_000L : 90_000L);
        }
      });
    }, "art-caption").start();
  }

  private void showArtCaption(ArtRepository.Artwork artwork) {
    if (artwork == null) {
      artCaption.setVisibility(GONE);
      return;
    }
    ArtStories.Caption zh = artRepository.captionFor(artwork);
    artTitle.setText(zh != null && !zh.titleZh.isEmpty() ? zh.titleZh : artwork.title);
    String artist = zh != null && !zh.artistZh.isEmpty() ? zh.artistZh : artwork.artist;
    artMeta.setText(artist == null || artist.isEmpty()
        ? artwork.year : artist + " · " + artwork.year);
    artStory.setText(zh != null && !zh.storyZh.isEmpty() ? zh.storyZh : ArtEnrichment.museum(artwork));
    artCaption.setVisibility(VISIBLE);
    artCaption.bringToFront();
  }

  @Override
  protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
    super.onSizeChanged(width, height, oldWidth, oldHeight);
    if (width <= 0 || height <= 0) return;
    // Match the approved 1280 x 800 composition, keeping the whole block inside portrait too.
    float scale = Math.min(width / 1280f, height / 800f);
    float fontScale = getResources().getDisplayMetrics().scaledDensity / density();
    photoClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, 152 * scale * fontScale);
    photoDate.setTextSize(TypedValue.COMPLEX_UNIT_PX, 30 * scale * fontScale);
    FrameLayout.LayoutParams block = (FrameLayout.LayoutParams) photoClockBlock.getLayoutParams();
    block.topMargin = Math.round(55 * scale);
    block.bottomMargin = 0;
    photoClockBlock.setLayoutParams(block);
    LinearLayout.LayoutParams date = (LinearLayout.LayoutParams) photoDate.getLayoutParams();
    date.topMargin = Math.round(6 * scale);
    photoDate.setLayoutParams(date);
    FrameLayout.LayoutParams gradient =
        (FrameLayout.LayoutParams) photoTopGradient.getLayoutParams();
    gradient.height = Math.round(height * 0.35f);
    photoTopGradient.setLayoutParams(gradient);
    FrameLayout.LayoutParams caption =
        (FrameLayout.LayoutParams) artCaption.getLayoutParams();
    caption.height = Math.round(height * 0.35f);
    artCaption.setLayoutParams(caption);
  }

  private ImageView photoImage(Context context) {
    ImageView view = new ImageView(context);
    view.setScaleType(ImageView.ScaleType.CENTER_CROP);
    return view;
  }

  private float density() {
    return getResources().getDisplayMetrics().density;
  }

  private int dp(int n) {
    return Math.round(n * density());
  }

  private TextView text(String value, int size, int color) {
    TextView view = new TextView(getContext());
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    return view;
  }

  /**
   * Wire the data source, the photo folder and the wake-phrase source. Called once from
   * MainActivity per buildUi. The wake phrase is read through the supplier every time the
   * info screen shows, so a settings change is picked up without rebinding.
   */
  void bind(AmbientRepository repository, File photosDirectory, Supplier<String> wakePhrase) {
    repo = repository;
    photosDir = photosDirectory;
    this.wakePhrase = wakePhrase;
  }

  private void refreshWakeText() {
    String phrase = wakePhrase == null ? null : wakePhrase.get();
    if (phrase == null || phrase.trim().isEmpty()) phrase = "小麦小麦";
    phrase = phrase.trim();
    // Only the wake phrase itself stands out (terracotta and bold); the rest of the hint keeps
    // the bar's plain colour and weight.
    String full = "喊「" + phrase + "」随时唤醒我";
    SpannableString span = new SpannableString(full);
    int start = full.indexOf(phrase);
    int end = start + phrase.length();
    span.setSpan(
        new ForegroundColorSpan(0xffb45a1b), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    span.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    wakeText.setText(span);
  }

  boolean isShowing() {
    return getVisibility() == VISIBLE;
  }

  void show() {
    show(Mode.INFO);
  }

  void show(Mode selectedMode) {
    if (isShowing()) return;
    enterMode(selectedMode);
  }

  /**
   * Switch the showing standby mode in place (two-finger swipe): tear down
   * the current mode's ongoing work exactly as hide() does, then enter the
   * new mode without ever dropping visibility.
   */
  void switchMode(Mode selectedMode) {
    if (!isShowing()) {
      show(selectedMode);
      return;
    }
    if (selectedMode == mode) return;
    leaveModeWork();
    enterMode(selectedMode);
  }

  private void enterMode(Mode selectedMode) {
    mode = selectedMode;
    boolean info = mode == Mode.INFO;
    bgLayer.setVisibility(info ? VISIBLE : GONE);
    photoLayer.setVisibility((mode == Mode.PHOTO || mode == Mode.ART) ? VISIBLE : GONE);
    infoLayer.setVisibility(info ? VISIBLE : GONE);
    wakeBar.setVisibility(info ? VISIBLE : GONE);
    setVisibility(VISIBLE);
    if (mode == Mode.AQUARIUM) {
      aquarium = new AquariumView(getContext());
      addView(aquarium, new FrameLayout.LayoutParams(-1, -1));
      return;
    }
    renderClock();
    ui.removeCallbacks(clockTick);
    ui.postDelayed(clockTick, 1000);
    ui.removeCallbacks(shiftTick);
    if (info) {
      refreshWakeText();
      ui.postDelayed(shiftTick, SHIFT_MS);
      startBackground();
      // A fresh feed may still be cached, so renderNews may not run again.
      if (!newsTitleViews.isEmpty()) startNewsScroll();
      refreshData();
    } else {
      enterPhotoMode(mode);
    }
  }

  void hide() {
    if (!isShowing()) return;
    setVisibility(GONE);
    leaveModeWork();
  }

  /** Stop the current mode's ticks, scroll and aquarium; visibility untouched. */
  private void leaveModeWork() {
    if (aquarium != null) {
      removeView(aquarium);
      aquarium = null;
    }
    ui.removeCallbacks(clockTick);
    ui.removeCallbacks(shiftTick);
    ui.removeCallbacks(photoTick);
    ui.removeCallbacks(bgTick);
    stopNewsScroll();
    finishPhotoTransition();
    bgA.animate().cancel();
    bgB.animate().cancel();
    bgA.clearAnimation();
    bgB.clearAnimation();
  }

  @Override
  protected void onDetachedFromWindow() {
    stopPhotoRequests();
    hide();
    finishPhotoTransition();
    photoA.setImageBitmap(null);
    photoB.setImageBitmap(null);
    if (frontBitmap != null) {
      frontBitmap.recycle();
      frontBitmap = null;
    }
    photoFallback.setImageBitmap(null);
    if (fallbackBitmap != null) fallbackBitmap.recycle();
    fallbackBitmap = null;
    super.onDetachedFromWindow();
  }

  /** Prepare before standby, and keep downloading while the user touches or talks. */
  void preparePhotos() {
    if (photoPrepared) {
      prefetchPhoto();
      return;
    }
    photoPrepared = true;
    final int generation = photoGeneration;
    photoLoading = true;
    new Thread(() -> {
      File cache = remotePhotos.cachedPhoto();
      final Bitmap cached = RemotePhotoRepository.looksComplete(cache) ? decodeSampled(cache) : null;
      ui.post(() -> {
        if (generation != photoGeneration) {
          if (cached != null) cached.recycle();
          return;
        }
        photoLoading = false;
        if (cached != null) {
          savedPhoto = cached;
          savedPhotoDueAt = SystemClock.elapsedRealtime() + PHOTO_MS;
          if (isShowing() && mode == Mode.PHOTO) {
            restorePhoto();
            advancePhotoIfReady();
          }
        }
        prefetchPhoto();
      });
    }, "photo-cache").start();
  }

  /**
   * Art-mode twin of {@link #preparePhotos()}: warm the catalog (Cleveland
   * full pass on first run, Met sync in the background) and prefetch the
   * first painting before standby, so entering art mode shows art at once.
   */
  void prepareArt() {
    prefetchArt();
  }

  private void restorePhoto() {
    if (savedPhoto == null) return;
    frontBitmap = savedPhoto;
    savedPhoto = null;
    frontMode = Mode.PHOTO;
    photoDueAt = savedPhotoDueAt;
    frontIsA = true;
    photoA.setImageBitmap(frontBitmap);
    photoA.setAlpha(1f);
    photoA.bringToFront();
    photoTopGradient.bringToFront();
    photoClockBlock.bringToFront();
    photoEmpty.setVisibility(GONE);
    clearPhotoFallback();
  }

  /** Cached/API photos replace the temporary scenic background only when fully ready. */
  boolean enterPhotoMode(Mode selectedMode) {
    mode = selectedMode;
    bgLayer.setVisibility(GONE);
    infoLayer.setVisibility(GONE);
    wakeBar.setVisibility(GONE);
    photoLayer.setVisibility(VISIBLE);
    boolean art = mode == Mode.ART;
    photoClockBlock.setVisibility(art ? GONE : VISIBLE);
    photoTopGradient.setVisibility(art ? GONE : VISIBLE);
    if (!art) artCaption.setVisibility(GONE);
    if (frontBitmap != null && frontMode != mode) {
      // The front image belongs to the other frame mode; do not show a
      // photo under an art caption or a painting under the clock.
      finishPhotoTransition();
      photoA.setImageBitmap(null);
      photoB.setImageBitmap(null);
      if (frontMode == Mode.PHOTO) {
        savedPhoto = frontBitmap;
        savedPhotoDueAt = photoDueAt;
      } else {
        frontBitmap.recycle();
      }
      frontBitmap = null;
      frontMode = null;
      frontArtwork = null;
      photoDueAt = 0;
    }
    if (art) {
      if (frontBitmap == null) photoEmpty.setText("正在抓取 CC0 名画…");
      else showArtCaption(frontArtwork);
    } else {
      restorePhoto();
      if (frontBitmap == null) showPhotoDownloadProgress();
    }
    photoEmpty.setVisibility(frontBitmap == null ? VISIBLE : GONE);
    if (frontBitmap == null) loadPhotoFallback();
    if (art) prepareArt(); else preparePhotos();
    advancePhotoIfReady();
    return frontBitmap != null;
  }

  private void loadPhotoFallback() {
    if (fallbackBitmap != null || fallbackLoading) return;
    fallbackLoading = true;
    final int generation = photoGeneration;
    new Thread(() -> {
      Bitmap bitmap = decodeSampledAsset("ambient_bg/frame-lake.jpg");
      ui.post(() -> {
        fallbackLoading = false;
        if (generation != photoGeneration || frontBitmap != null) {
          if (bitmap != null) bitmap.recycle();
          return;
        }
        fallbackBitmap = bitmap;
        photoFallback.setImageBitmap(bitmap);
        photoFallback.setVisibility(VISIBLE);
      });
    }, "photo-placeholder").start();
  }

  private void clearPhotoFallback() {
    photoFallback.setVisibility(GONE);
    photoFallback.setImageBitmap(null);
    if (fallbackBitmap != null) fallbackBitmap.recycle();
    fallbackBitmap = null;
  }

  private void showPhotoDownloadProgress() {
    String detail = photoDownloadedBytes > 0
        ? String.format(Locale.CHINA, " · 已接收 %.1f MB", photoDownloadedBytes / 1048576.0)
        : "";
    photoEmpty.setText("正在后台下载照片" + detail + "…");
  }

  private static String extensionOf(String name) {
    int dot = name.lastIndexOf('.');
    return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  /** Local information-screen backgrounds in file-name order. */
  private static List<File> listPhotoFiles(File dir) {
    File[] listed =
        dir.listFiles(f -> f.isFile() && PHOTO_EXTS.contains(extensionOf(f.getName())));
    List<File> files = new ArrayList<>();
    if (listed != null) Collections.addAll(files, listed);
    Collections.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
    return files;
  }

  // ---- info-screen background ----

  /**
   * Pick the background sources for this showing: the user's photos when the folder holds
   * any, otherwise the bundled defaults. Starts the slow rotation; the layer itself sits
   * under the scrim, so brightness never competes with the text above it.
   */
  private void startBackground() {
    bgFiles = photosDir == null ? new ArrayList<>() : listPhotoFiles(photosDir);
    bgAssetNames = bgFiles.isEmpty() ? listBundledBackgrounds() : new ArrayList<>();
    bgIndex = 0;
    ui.removeCallbacks(bgTick);
    if (bgCount() == 0) return;
    showBackground(0, false);
    ui.postDelayed(bgTick, BG_MS);
  }

  private int bgCount() {
    return !bgFiles.isEmpty() ? bgFiles.size() : bgAssetNames.size();
  }

  private List<String> listBundledBackgrounds() {
    List<String> names = new ArrayList<>();
    try {
      String[] listed = getContext().getAssets().list(BG_ASSET_DIR);
      if (listed != null) {
        for (String name : listed) {
          if (PHOTO_EXTS.contains(extensionOf(name))) names.add(name);
        }
      }
    } catch (IOException e) {
      // No bundled backgrounds readable: the solid colour behind the scrim stays.
    }
    Collections.sort(names);
    return names;
  }

  /** Same two-ImageView crossfade as the photo frame, minus the push-in animation. */
  private void showBackground(final int index, final boolean crossfade) {
    if (index < 0 || index >= bgCount()) return;
    new Thread(
            () -> {
              final Bitmap bitmap =
                  !bgFiles.isEmpty()
                      ? decodeSampled(bgFiles.get(index))
                      : decodeSampledAsset(BG_ASSET_DIR + "/" + bgAssetNames.get(index));
              if (bitmap == null) return;
              ui.post(
                  () -> {
                    if (!isShowing() || mode != Mode.INFO) {
                      bitmap.recycle();
                      return;
                    }
                    ImageView incoming = bgFrontIsA ? bgB : bgA;
                    final ImageView outgoing = bgFrontIsA ? bgA : bgB;
                    incoming.clearAnimation();
                    incoming.animate().cancel();
                    incoming.setImageBitmap(bitmap);
                    incoming.bringToFront();
                    bgScrim.bringToFront();
                    final Bitmap old = bgFrontBitmap;
                    if (crossfade) {
                      incoming.setAlpha(0f);
                      incoming
                          .animate()
                          .alpha(1f)
                          .setDuration(FADE_MS)
                          .withEndAction(
                              () -> {
                                outgoing.setImageBitmap(null);
                                if (old != null && old != bitmap) old.recycle();
                              })
                          .start();
                    } else {
                      incoming.setAlpha(1f);
                      outgoing.setImageBitmap(null);
                      if (old != null && old != bitmap) old.recycle();
                    }
                    bgFrontBitmap = bitmap;
                    bgFrontIsA = !bgFrontIsA;
                  });
            })
        .start();
  }

  // ---- clock / date ----

  private void renderClock() {
    Date now = new Date();
    String hm = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now);
    timeText.setText(hm);
    photoClock.setText(hm);
    String lunar = LunarCalendar.format(LocalDate.now());
    String date = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(now);
    photoDate.setText(date);
    dateText.setText(lunar.isEmpty() ? date : date + " · " + lunar);
    renderDressPanel();
  }

  // ---- data ----

  private void refreshData() {
    if (repo == null) return;
    long now = System.currentTimeMillis();
    if (now - lastWeatherFetchMs >= WEATHER_TTL_MS) {
      lastWeatherFetchMs = now;
      repo.fetchWeather(
          weather -> {
            if (weather != null) renderWeather(weather);
            else renderWeatherUnavailable();
          });
    }
    if (now - lastNewsFetchMs > NEWS_TTL_MS) {
      lastNewsFetchMs = now;
      repo.fetchNews(this::renderNews);
    }
  }

  private void renderWeather(AmbientData.WeatherNow wx) {
    // The city name is whatever the hub reported for this reading — never a local constant.
    wxCity.setVisibility(wx.city.isEmpty() ? GONE : VISIBLE);
    wxCity.setText(wx.city);
    wxFallback.setVisibility(GONE);
    wxCluster.setVisibility(VISIBLE);

    String condition = wx.condition == null ? "" : wx.condition;
    wxIcon.setKind(AmbientData.classifyIcon(condition));
    float condSizePx = sp(WX_COND_SP);
    wxCondGlyph.setGlyphText(condition, condSizePx, 0xff40342a);
    // The temperature's glyph height equals the icon column's full height — icon + gap +
    // the condition glyph's own height — with every part measured, never estimated: the
    // temperature's font size is scaled from a probe measurement to hit that target, so
    // its top aligns with the icon's top and its bottom with the condition's bottom.
    int targetPx =
        dp(WX_ICON_DP)
            + dp(WX_COND_GAP_DP)
            + Math.round(glyphHeightPx(condition, condSizePx, false));
    if (wx.currentTemp != null) {
      String tempText = wx.currentTemp + "°";
      float probePx = glyphHeightPx(tempText, 100f, true);
      float sizePx = probePx > 0 ? 100f * targetPx / probePx : 100f;
      wxTempGlyph.setGlyphText(tempText, sizePx, 0xff40342a);
      wxTempGlyph.setVisibility(VISIBLE);
    } else {
      // No live temperature: no empty number — the rest of the cluster keeps its shape.
      wxTempGlyph.setVisibility(GONE);
    }
    setHeightPx(wxDivider, targetPx);
    setHeightPx(wxDetails, targetPx);
    alignClockBlock(!wx.city.isEmpty(), targetPx);

    // Detail rows: name fixed-width at the left, the value column sized to the widest
    // value actually measured, one small gap between them — name and value sit close
    // as one compact group. (A weighted value column inside a fixed 160 dp box
    // stretched each value to the right margin and left a wide empty gap beside the
    // names on the real panel.) The group as a whole stays flush to the right margin
    // via the cluster's END gravity, the divider hugging the name column's left; no
    // rows, no divider, cluster stays compact.
    wxDetails.removeAllViews();
    boolean hasDetails = wx.detailRows != null && !wx.detailRows.isEmpty();
    wxDetails.setVisibility(hasDetails ? VISIBLE : GONE);
    wxDivider.setVisibility(hasDetails ? VISIBLE : GONE);
    if (hasDetails) {
      float widestValue = 0f;
      for (AmbientData.DetailRow detail : wx.detailRows) {
        widestValue = Math.max(widestValue, textWidthPx(detail.value, sp(19), true));
      }
      int valueWPx = (int) Math.ceil(widestValue) + dp(2);
      int detailsWPx = dp(WX_DETAIL_NAME_W_DP) + dp(WX_DETAIL_GAP_DP) + valueWPx;
      ViewGroup.LayoutParams detailsLp = wxDetails.getLayoutParams();
      if (detailsLp.width != detailsWPx) {
        detailsLp.width = detailsWPx;
        wxDetails.setLayoutParams(detailsLp);
      }
      for (AmbientData.DetailRow detail : wx.detailRows) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        wxDetails.addView(row, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView name = text(detail.name, 19, 0xff7a6a58);
        row.addView(name, new LinearLayout.LayoutParams(dp(WX_DETAIL_NAME_W_DP), -2));
        TextView value = text(detail.value, 19, 0xff40342a);
        value.setTypeface(null, Typeface.BOLD);
        value.setGravity(Gravity.END);
        LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(valueWPx, -2);
        valueParams.leftMargin = dp(WX_DETAIL_GAP_DP);
        row.addView(value, valueParams);
      }
    }
    renderForecast(wx.forecast);
  }

  /** The forecast strip: the hub's first three days, one card each, hidden when absent. */
  private void renderForecast(List<AmbientData.ForecastDay> days) {
    boolean any = days != null && !days.isEmpty();
    wxForecast.setVisibility(any ? VISIBLE : GONE);
    if (!any) return;
    for (int i = 0; i < fcCards.length; i++) {
      if (i >= days.size()) {
        fcCards[i].setVisibility(GONE);
        continue;
      }
      fcCards[i].setVisibility(VISIBLE);
      AmbientData.ForecastDay day = days.get(i);
      fcIcons[i].setKind(AmbientData.classifyIcon(day.text));
      String line1 =
          FORECAST_LABELS[i] + (day.text == null || day.text.isEmpty() ? "" : " " + day.text);
      String line2 = AmbientRepository.forecastRangeText(day.high, day.low);
      fcLine1[i].setText(line1);
      fcLine2[i].setText(line2);
      // The text column gets an exact width measured with a probe Paint: left as nested
      // wrap-content inside the weight-sized cards, its measured width came out short
      // and the condition's last character was clipped (多云 lost its 云）. Measured, it
      // always fits the string it has to hold, whatever the condition wording.
      int linesW =
          (int)
                  Math.ceil(
                      Math.max(
                          textWidthPx(line1, sp(19), true), textWidthPx(line2, sp(19), false)))
              + dp(2);
      ViewGroup.LayoutParams linesLp = fcLines[i].getLayoutParams();
      if (linesLp.width != linesW) {
        linesLp.width = linesW;
        fcLines[i].setLayoutParams(linesLp);
      }
    }
  }

  private void renderWeatherUnavailable() {
    wxCity.setVisibility(GONE);
    wxCity.setText("");
    wxCluster.setVisibility(GONE);
    wxForecast.setVisibility(GONE);
    wxFallback.setVisibility(VISIBLE);
  }

  // ---- five-element dressing guide (today + tomorrow, top two tiers) ----

  /**
   * Rebuild the dressing panel when the date rolls over. Today's and tomorrow's top
   * two tiers （大吉/次吉） are computed from the date on the spot (see WuxingDress) —
   * nothing is cached across days, so the panel always shows the current pair of
   * days, never yesterday's leftovers. Called from renderClock, so it rolls over at
   * midnight on the same cadence as the date line. Total height stays at the old
   * five-tier panel's ~200 dp: padding 16 + title 26 + two day groups (label 18 +
   * two 23 dp rows with 3 dp gaps) + a 13 dp divider slot.
   */
  private void renderDressPanel() {
    LocalDate today = LocalDate.now();
    if (today.equals(dressDate)) return;
    dressDate = today;
    dressRows.removeAllViews();
    LocalDate[] days = {today, today.plusDays(1)};
    String[] dayNames = {"今天", "明天"};
    // Panel width follows its widest content, measured: the title with a probe Paint,
    // each shown tier row at its established pitch (the tier-name slot plus one fixed
    // slot per swatch) — plus the panel's own side padding. No fixed width with empty
    // room at the rows' right; the panel's right edge stays put and the weighted
    // news column on its left absorbs the freed width.
    int widestRowPx = 0;
    for (LocalDate day : days) {
      WuxingDress.Element[] tiers = WuxingDress.tiersFor(day);
      for (int i = 0; i < 2; i++) {
        int rowPx =
            dp(DRESS_TIER_W_DP) + WuxingDress.swatches(tiers[i]).length * dp(DRESS_SWATCH_W_DP);
        widestRowPx = Math.max(widestRowPx, rowPx);
      }
    }
    int titlePx = (int) Math.ceil(textWidthPx(DRESS_TITLE, sp(20), true)) + dp(2);
    int panelWPx = Math.max(titlePx, widestRowPx) + 2 * dp(DRESS_PAD_H_DP);
    ViewGroup.LayoutParams panelLp = dressPanel.getLayoutParams();
    if (panelLp.width != panelWPx) {
      panelLp.width = panelWPx;
      dressPanel.setLayoutParams(panelLp);
    }
    for (int d = 0; d < days.length; d++) {
      if (d > 0) {
        View divider = new View(getContext());
        divider.setBackgroundColor(0xffeadfc8);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(-1, dp(1));
        dividerParams.topMargin = dp(6);
        dividerParams.bottomMargin = dp(6);
        dressRows.addView(divider, dividerParams);
      }
      TextView dayLabel = text(dayNames[d], 14, 0xff7a5a34);
      dayLabel.setTypeface(null, Typeface.BOLD);
      dayLabel.setGravity(Gravity.CENTER_VERTICAL);
      LinearLayout.LayoutParams labelParams =
          new LinearLayout.LayoutParams(-1, dp(DRESS_LABEL_H_DP));
      labelParams.topMargin = dp(d == 0 ? 4 : 0);
      dressRows.addView(dayLabel, labelParams);
      WuxingDress.Element[] tiers = WuxingDress.tiersFor(days[d]);
      for (int i = 0; i < 2; i++) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // Exact row height: the panel's total height is a known constant (see the
        // budget note above), so both day groups fit by construction instead of the
        // last rows being squeezed into whatever height is left over.
        LinearLayout.LayoutParams rowParams =
            new LinearLayout.LayoutParams(-1, dp(DRESS_ROW_H_DP));
        rowParams.topMargin = dp(3);
        dressRows.addView(row, rowParams);
        TextView tier = text(WuxingDress.TIER_NAMES[i], 17, tierColor(i));
        tier.setTypeface(null, Typeface.BOLD);
        row.addView(tier, new LinearLayout.LayoutParams(dp(DRESS_TIER_W_DP), -2));
        // Each colour sits in a fixed-pitch slot: dot + single-character name.
        for (WuxingDress.Swatch swatch : WuxingDress.swatches(tiers[i])) {
          LinearLayout slot = new LinearLayout(getContext());
          slot.setOrientation(LinearLayout.HORIZONTAL);
          slot.setGravity(Gravity.CENTER_VERTICAL);
          row.addView(slot, new LinearLayout.LayoutParams(dp(DRESS_SWATCH_W_DP), -2));
          View dot = new View(getContext());
          GradientDrawable dotBg = new GradientDrawable();
          dotBg.setShape(GradientDrawable.OVAL);
          dotBg.setColor(swatch.color);
          dotBg.setStroke(dp(1), 0x3340342a);
          dot.setBackground(dotBg);
          slot.addView(dot, new LinearLayout.LayoutParams(dp(13), dp(13)));
          TextView name = text(swatch.name, 16, 0xff7a6a58);
          LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(-2, -2);
          nameParams.leftMargin = dp(5);
          slot.addView(name, nameParams);
        }
      }
    }
  }

  /** Tier names take the ink colour on the light ground; bold is set at the call site. */
  private static int tierColor(int tierIndex) {
    return 0xff40342a;
  }

  /** sp → px, matching TextView's own conversion, for glyph measurements. */
  private float sp(float size) {
    return TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, size, getResources().getDisplayMetrics());
  }

  /** Exact advance width of a string at a pixel text size, measured with a probe Paint. */
  private static float textWidthPx(String value, float sizePx, boolean bold) {
    if (value == null || value.isEmpty()) return 0f;
    Paint probe = new Paint(Paint.ANTI_ALIAS_FLAG);
    probe.setTextSize(sizePx);
    probe.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    return probe.measureText(value);
  }

  /** Exact glyph height of a string at a pixel text size, measured with a probe Paint. */
  private static float glyphHeightPx(String value, float sizePx, boolean bold) {
    if (value == null || value.isEmpty()) return 0f;
    Paint probe = new Paint(Paint.ANTI_ALIAS_FLAG);
    probe.setTextSize(sizePx);
    probe.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    Rect bounds = new Rect();
    probe.getTextBounds(value, 0, value.length(), bounds);
    return bounds.height();
  }

  /**
   * Shift the clock block until the date line's top lands exactly on the weather
   * cluster's bottom. The two columns share the top row's top anchor; the shift is
   * the measured difference between the date line's top offset within the clock
   * block (the 96 sp line plus the date line's top margin) and the cluster bottom's
   * offset within its own column (city line + cluster margin + cluster body),
   * never a guessed constant. The shift comes out near zero — a small lift or a
   * small drop, whichever the measured fonts dictate — so the block's top margin
   * takes the signed value rather than clamping at zero, and the alignment holds
   * either way. The date line hangs below the cluster's bottom edge, so the top
   * row's height is the cluster bottom plus the date line; the forecast strip
   * keeps its fixed margin under the row and the difference comes out of the
   * weighted news region. Recomputed on every weather render (the cluster body
   * height arrives with it) and applied only when it changes. The burn-in nudge
   * translates the whole info layer, so the alignment is against this unshifted
   * base layout — and the layer's top padding grows with the lift (see below), so
   * the lifted clock glyphs always stay on the panel.
   */
  private void alignClockBlock(boolean cityShown, int clusterBodyPx) {
    int dateTopPx = textLineHeightPx(96f, true) + dp(6);
    int clusterBottomPx =
        (cityShown ? textLineHeightPx(20f, false) : 0) + dp(10) + clusterBodyPx;
    int shiftPx = dateTopPx - clusterBottomPx;
    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) leftCol.getLayoutParams();
    int margin = -shiftPx;
    if (lp.topMargin != margin) {
      lp.topMargin = margin;
      leftCol.setLayoutParams(lp);
    }
    // The lift is a negative margin: it pulls the block above the top row's frame
    // (and the layer's padding box, which shares that top line). Those groups no
    // longer clip — see the constructor — because they, not the layer's top edge,
    // were what shaved the clock glyphs: the cut was the lift minus the font's
    // internal top offset, identical at any padding (a padding-only fix was tried
    // and changed nothing on the real panel). What the padding is still needed
    // for is physical clearance to the panel edge, the first clip left above:
    // with the padding at the lift plus headroom, the block's top edge — and the
    // ink, which starts at or below it — sits that headroom below the panel top,
    // and the headroom also covers the burn-in nudge's upward steps, so the ink
    // keeps at least CLOCK_HEADROOM_DP − 3 dp of clearance at the cycle's highest
    // step. Both columns sit in the same row under that padding, so the bottom
    // alignment between them is untouched; the few dp come out of the weighted
    // news region.
    int padTopPx = Math.max(dp(INFO_PAD_TOP_DP), shiftPx + dp(CLOCK_HEADROOM_DP));
    if (infoLayer.getPaddingTop() != padTopPx) {
      infoLayer.setPadding(
          infoLayer.getPaddingLeft(),
          padTopPx,
          infoLayer.getPaddingRight(),
          infoLayer.getPaddingBottom());
    }
  }

  /**
   * Height a plain single-line TextView reserves at this text size: the font's full
   * top..bottom, which is how TextView itself measures a line (font padding
   * included). Measured with a probe Paint so layout arithmetic uses the same
   * numbers the real views will.
   */
  private int textLineHeightPx(float sizeSp, boolean bold) {
    Paint probe = new Paint(Paint.ANTI_ALIAS_FLAG);
    probe.setTextSize(sp(sizeSp));
    probe.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    Paint.FontMetricsInt fm = probe.getFontMetricsInt();
    return fm.bottom - fm.top;
  }

  private void setHeightPx(View view, int heightPx) {
    ViewGroup.LayoutParams lp = view.getLayoutParams();
    if (lp != null && lp.height != heightPx) {
      lp.height = heightPx;
      view.setLayoutParams(lp);
    }
  }

  /**
   * A text view sized to its glyphs' exact bounds — no font ascent/descent padding — so a
   * line of text can be aligned edge-to-edge with neighbouring graphics: the cluster's
   * temperature spans the icon column exactly, and the condition text's own measured
   * height feeds that span. The glyphs are drawn at the view's origin.
   */
  private static final class GlyphTextView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect bounds = new Rect();
    private String glyphText = "";

    GlyphTextView(Context context, boolean bold) {
      super(context);
      paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    void setGlyphText(String value, float sizePx, int color) {
      glyphText = value == null ? "" : value;
      paint.setTextSize(sizePx);
      paint.setColor(color);
      paint.getTextBounds(glyphText, 0, glyphText.length(), bounds);
      requestLayout();
      invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
      setMeasuredDimension(Math.max(1, bounds.width()), Math.max(1, bounds.height()));
    }

    @Override
    protected void onDraw(Canvas canvas) {
      if (!glyphText.isEmpty()) canvas.drawText(glyphText, -bounds.left, -bounds.top, paint);
    }
  }

  /**
   * One news headline, drawn directly so the whole list can scroll on the
   * single shared NewsScrollClock timeline instead of the framework
   * marquee's per-row schedule. The text is measured once at full width;
   * the view clips it to its own bounds, and the driver shifts it left by
   * the shared offset, taken per row by {@link NewsScrollClock#rowOffsetPx}.
   * An overflowing title is drawn on a loop — text, a blank gap, then the
   * text again — so a row that reaches its tail keeps rolling, its head
   * comes back in from the right, and it parks at its head while the group
   * travels on; a title that fits never moves. Height follows the same
   * font-metrics line a plain TextView would reserve, so the fixed-pitch
   * rows are unchanged.
   */
  private static final class NewsTitleView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String titleText = "";
    private int textWidthPx;
    private int lineHeightPx = 1;
    private int baselinePx;
    private int scrollOffsetPx;
    /** Blank (px) between a title's tail and its head coming round again. */
    private int loopGapPx;

    NewsTitleView(Context context) {
      super(context);
    }

    void setTitle(String value, float sizePx, int color) {
      titleText = value == null ? "" : value;
      paint.setTextSize(sizePx);
      paint.setColor(color);
      Paint.FontMetricsInt fm = paint.getFontMetricsInt();
      lineHeightPx = Math.max(1, fm.bottom - fm.top);
      baselinePx = -fm.top;
      textWidthPx = Math.round(paint.measureText(titleText));
      scrollOffsetPx = 0;
      requestLayout();
      invalidate();
    }

    void setLoopGapPx(int gapPx) {
      loopGapPx = Math.max(0, gapPx);
    }

    /**
     * This row's full loop length (px): text width plus the loop gap when
     * the text overflows this view's width; 0 when it fits.
     */
    int loopLengthPx() {
      return NewsScrollClock.loopLengthPx(textWidthPx, getWidth(), loopGapPx);
    }

    void setScrollOffsetPx(int offsetPx) {
      if (scrollOffsetPx == offsetPx) return;
      scrollOffsetPx = offsetPx;
      invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
      int width =
          MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
              ? textWidthPx
              : MeasureSpec.getSize(widthSpec);
      int height = lineHeightPx;
      if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) {
        height = Math.min(height, MeasureSpec.getSize(heightSpec));
      } else if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) {
        height = MeasureSpec.getSize(heightSpec);
      }
      setMeasuredDimension(Math.max(1, width), Math.max(1, height));
    }

    @Override
    protected void onDraw(Canvas canvas) {
      if (titleText.isEmpty()) return;
      canvas.save();
      canvas.clipRect(0, 0, getWidth(), getHeight());
      canvas.drawText(titleText, -scrollOffsetPx, baselinePx, paint);
      int loop = loopLengthPx();
      if (loop > 0) {
        // The head coming round again behind the tail; clipped away while
        // the first pass is still crossing the view.
        canvas.drawText(titleText, -scrollOffsetPx + loop, baselinePx, paint);
      }
      canvas.restore();
    }
  }

  /**
   * How many news rows to show: five at most (the user's pick, 2026-12-27 — the
   * feed still carries ten, the screen shows the first five). Title-only rows have
   * an exact height (row + gap), so below the cap the count is whatever the news
   * list's measured height holds; before the first layout the budgeted five stand
   * in and the list's layout listener re-renders once the real height is known.
   * Rows carrying a summary have wrap height — only the bundled placeholder feed
   * has any — and keep the same five.
   */
  private int newsRowLimit(AmbientData.NewsFeed feed) {
    for (AmbientData.NewsItem item : feed.items) {
      if (!item.summary.isEmpty()) return Math.min(feed.items.size(), MAX_NEWS_ROWS);
    }
    int heightPx = newsList.getHeight();
    if (heightPx <= 0) return MAX_NEWS_ROWS;
    int fit = heightPx / dp(NEWS_ROW_H_DP + NEWS_ROW_GAP_DP);
    return Math.min(MAX_NEWS_ROWS, fit);
  }

  /**
   * Self-heal for a stale row count: the limit is normally recomputed when the feed
   * renders and when the list's height changes, but a render that landed during a
   * transient layout (forecast strip or clock-lift padding still settling) could
   * stick at too few rows with blank space below, because no later height change
   * fired the listener. Once a second, if the rows on screen no longer match what
   * the list's current height holds, re-render the last feed. A no-op in steady
   * state, and a short feed simply expects its own size.
   */
  private void healNewsRowCount() {
    if (mode != Mode.INFO || lastNewsFeed == null || newsList.getHeight() <= 0) return;
    int expected = Math.min(newsRowLimit(lastNewsFeed), lastNewsFeed.items.size());
    if (newsTitleViews.size() != expected) renderNews(lastNewsFeed);
  }

  /**
   * Drops the news scroll driver. The title views it was driving are about
   * to be rebuilt (or the screen is going away); a fresh render re-arms it
   * through startNewsScroll, so drivers never stack.
   */
  private void stopNewsScroll() {
    ui.removeCallbacks(newsScrollTick);
    newsScrollMaxLoopPx = 0;
  }

  /**
   * (Re)starts the shared news-title scroll for the rows renderNews just
   * built. Posted onto the news list by renderNews, so it runs after the
   * layout pass that adding the rows queued — the title widths measured
   * here are real, not the pre-layout zeros. The group's trip is the
   * longest row's full loop: text, gap, and back to its head.
   */
  private void startNewsScroll() {
    stopNewsScroll();
    if (!isShowing() || mode != Mode.INFO) return;
    for (NewsTitleView title : newsTitleViews) {
      newsScrollMaxLoopPx = Math.max(newsScrollMaxLoopPx, title.loopLengthPx());
    }
    if (newsScrollMaxLoopPx <= 0) return;
    newsScrollAnchorMs = SystemClock.uptimeMillis();
    ui.post(newsScrollTick);
  }

  private void renderNews(AmbientData.NewsFeed feed) {
    lastNewsFeed = feed;
    stopNewsScroll();
    newsTitleViews.clear();
    newsTag.setVisibility(feed.fromHub ? GONE : VISIBLE);
    newsList.removeAllViews();
    int limit = newsRowLimit(feed);
    int shown = 0;
    for (AmbientData.NewsItem item : feed.items) {
      if (shown >= limit) break;
      shown++;
      LinearLayout row = new LinearLayout(getContext());
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setGravity(Gravity.CENTER_VERTICAL);
      // Title-only rows — the hub feed's shape — get an exact height, so how many
      // fit the news region is pure arithmetic (see newsRowLimit); a row carrying
      // a summary (only the bundled placeholder feed has any) keeps wrap height.
      LinearLayout.LayoutParams rowParams =
          new LinearLayout.LayoutParams(-1, item.summary.isEmpty() ? dp(NEWS_ROW_H_DP) : -2);
      rowParams.topMargin = dp(NEWS_ROW_GAP_DP);
      newsList.addView(row, rowParams);

      TextView chip = text(item.category, 14, 0xff7a5a34);
      chip.setPadding(dp(10), dp(3), dp(10), dp(3));
      GradientDrawable chipBg = new GradientDrawable();
      chipBg.setColor(0xfff0e4ce);
      chipBg.setCornerRadius(dp(10));
      chipBg.setStroke(dp(1), 0xffebdfc6);
      chip.setBackground(chipBg);
      // No category (the hub's hot-topics feed has none): hide the chip entirely
      // so the title gets the width instead of an empty label (2026-11-23).
      if (item.category.isEmpty()) chip.setVisibility(GONE);
      row.addView(chip, new LinearLayout.LayoutParams(-2, -2));

      LinearLayout texts = new LinearLayout(getContext());
      texts.setOrientation(LinearLayout.VERTICAL);
      LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(0, -2, 1);
      textsParams.leftMargin = dp(12);
      row.addView(texts, textsParams);
      // Titles live in the narrowed news column now: one line — the right edge stops
      // at the dressing panel instead of running the full screen width. A title too
      // wide for the line scrolls to show its tail, but not on the framework
      // marquee: that ran every row on its own schedule, so rows drifted apart.
      // Instead the title is drawn by NewsTitleView and all rows follow the one
      // shared NewsScrollClock timeline — start together, one speed; a row that
      // reaches its tail keeps rolling until its head is back at the left and
      // waits there, so the whole group rests at the heads together.
      NewsTitleView title = new NewsTitleView(getContext());
      title.setLoopGapPx(dp(NEWS_SCROLL_GAP_DP));
      title.setTitle(item.title, sp(20), 0xff40342a);
      texts.addView(title, new LinearLayout.LayoutParams(-1, -2));
      newsTitleViews.add(title);
      if (!item.summary.isEmpty()) {
        TextView summary = text(item.summary, 15, 0xff7a6a58);
        summary.setMaxLines(2);
        texts.addView(summary, new LinearLayout.LayoutParams(-1, -2));
      }
    }
    // Arm the synchronized scroll once this row set is laid out (posted:
    // the layout pass queued by adding the rows runs first).
    newsList.post(this::startNewsScroll);
  }

  // ---- photo frame ----

  private void stopPhotoRequests() {
    photoGeneration++;
    if (photoCall != null) photoCall.cancel();
    photoCall = null;
    photoLoading = false;
    photoPrepared = false;
    artLoading = false;
    if (savedPhoto != null) savedPhoto.recycle();
    savedPhoto = null;
    if (pendingArt != null) pendingArt.recycle();
    pendingArt = null;
    pendingArtwork = null;
    ui.removeCallbacks(photoTick);
    ui.removeCallbacks(photoRetry);
    if (pendingPhoto != null) pendingPhoto.recycle();
    pendingPhoto = null;
    if (pendingPhotoFile != null) remotePhotos.discard(pendingPhotoFile);
    pendingPhotoFile = null;
  }

  private void prefetchCurrent() {
    if (mode == Mode.ART) prefetchArt();
    else if (mode == Mode.PHOTO) prefetchPhoto();
  }

  private void prefetchArt() {
    if (artLoading || pendingArt != null) return;
    ui.removeCallbacks(photoRetry);
    final int generation = photoGeneration;
    artLoading = true;
    new Thread(() -> {
      Bitmap decoded = null;
      ArtRepository.Artwork artwork = null;
      try {
        ArtRepository.Downloaded downloaded = artRepository.nextArtwork();
        if (downloaded != null) {
          decoded = decodeSampled(downloaded.file);
          if (decoded != null) artwork = downloaded.artwork;
        }
      } catch (RuntimeException e) {
        Log.w("ArtFrame", "Art fetch failed", e);
      }
      final Bitmap bitmap = decoded;
      final ArtRepository.Artwork ready = artwork;
      ui.post(() -> {
        if (generation != photoGeneration) {
          if (bitmap != null) bitmap.recycle();
          return;
        }
        artLoading = false;
        if (bitmap == null) {
          if (frontBitmap == null && mode == Mode.ART) {
            photoEmpty.setText("名画抓取失败，正在自动重试…");
            photoEmpty.setVisibility(VISIBLE);
          }
          if (mode == Mode.ART) ui.postDelayed(photoRetry, PHOTO_RETRY_MS);
          return;
        }
        pendingArt = bitmap;
        pendingArtwork = ready;
        requestArtCaption(ready, generation, 0);
        if (mode == Mode.ART) advancePhotoIfReady();
      });
    }, "art-download").start();
  }

  private void prefetchPhoto() {
    if (!photoPrepared || photoLoading || pendingPhoto != null) return;
    ui.removeCallbacks(photoRetry);
    final int generation = photoGeneration;
    final Call call = remotePhotos.newCall();
    photoCall = call;
    photoLoading = true;
    photoDownloadedBytes = 0;
    if (mode == Mode.PHOTO && frontBitmap == null) showPhotoDownloadProgress();
    new Thread(() -> {
      File downloaded = null;
      Bitmap decoded = null;
      try {
        downloaded = remotePhotos.download(call, (received, total) -> ui.post(() -> {
          if (generation != photoGeneration || photoCall != call) return;
          photoDownloadedBytes = received;
          if (mode == Mode.PHOTO && frontBitmap == null) showPhotoDownloadProgress();
        }));
        if (RemotePhotoRepository.looksComplete(downloaded)) {
          decoded = decodeSampled(downloaded);
          if (decoded != null) Log.i("PhotoFrame", "Decoded sampled photo "
              + decoded.getWidth() + "x" + decoded.getHeight()
              + " bytes=" + decoded.getAllocationByteCount());
          else Log.w("PhotoFrame", "Photo decode failed");
        } else Log.w("PhotoFrame", "Photo response ended with an incomplete image");
      } catch (IOException | RuntimeException e) {
        if (!call.isCanceled()) Log.w("PhotoFrame", "Photo download failed", e);
      }
      final File file = downloaded;
      final Bitmap bitmap = decoded;
      ui.post(() -> {
        if (generation != photoGeneration || photoCall != call) {
          if (bitmap != null) bitmap.recycle();
          if (file != null) remotePhotos.discard(file);
          return;
        }
        photoCall = null;
        photoLoading = false;
        if (bitmap == null) {
          if (file != null) remotePhotos.discard(file);
          if (mode == Mode.PHOTO && frontBitmap == null) {
            photoEmpty.setText("照片下载失败，正在自动重试…");
            photoEmpty.setVisibility(VISIBLE);
          }
          if (mode == Mode.PHOTO) ui.postDelayed(photoRetry, PHOTO_RETRY_MS);
          return;
        }
        pendingPhoto = bitmap;
        pendingPhotoFile = file;
        if (mode == Mode.PHOTO) advancePhotoIfReady();
      });
    }, "photo-download").start();
  }

  private void advancePhotoIfReady() {
    if (!isShowing() || (mode != Mode.PHOTO && mode != Mode.ART)) return;
    long remaining = photoDueAt - SystemClock.elapsedRealtime();
    if (frontBitmap != null && remaining > 0) {
      ui.removeCallbacks(photoTick);
      ui.postDelayed(photoTick, remaining);
      return;
    }
    Bitmap bitmap = mode == Mode.ART ? pendingArt : pendingPhoto;
    if (bitmap == null) return;
    ArtRepository.Artwork artwork = null;
    if (mode == Mode.ART) {
      pendingArt = null;
      artwork = pendingArtwork;
      pendingArtwork = null;
    } else {
      pendingPhoto = null;
      if (pendingPhotoFile != null) {
        if (!remotePhotos.promote(pendingPhotoFile)) remotePhotos.discard(pendingPhotoFile);
        pendingPhotoFile = null;
      }
    }
    finishPhotoTransition();
    ImageView incoming = frontIsA ? photoB : photoA;
    ImageView outgoing = frontIsA ? photoA : photoB;
    final Bitmap old = frontBitmap;
    retiringPhoto = old;
    incoming.setImageBitmap(bitmap);
    incoming.setAlpha(old == null ? 1f : 0f);
    incoming.setScaleX(1f);
    incoming.setScaleY(1f);
    incoming.bringToFront();
    photoEmpty.setVisibility(GONE);
    clearPhotoFallback();
    frontArtwork = artwork;
    if (mode == Mode.ART) {
      showArtCaption(artwork);
    } else {
      artCaption.setVisibility(GONE);
      photoTopGradient.bringToFront();
      photoClockBlock.bringToFront();
    }
    frontBitmap = bitmap;
    frontMode = mode;
    frontIsA = !frontIsA;
    if (old != null) {
      incoming.animate().alpha(1f).setDuration(FADE_MS).withEndAction(() -> {
        outgoing.setImageBitmap(null);
        if (retiringPhoto == old) {
          old.recycle();
          retiringPhoto = null;
        }
      }).start();
    }
    ScaleAnimation pushIn = new ScaleAnimation(1f, 1.07f, 1f, 1.07f,
        Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f);
    pushIn.setDuration(PHOTO_MS);
    pushIn.setFillAfter(true);
    incoming.startAnimation(pushIn);
    photoDueAt = SystemClock.elapsedRealtime() + PHOTO_MS;
    ui.removeCallbacks(photoTick);
    ui.postDelayed(photoTick, PHOTO_MS);
    // Start now, while this image is being displayed, rather than at the deadline.
    prefetchCurrent();
  }

  private void finishPhotoTransition() {
    photoA.animate().cancel();
    photoB.animate().cancel();
    photoA.clearAnimation();
    photoB.clearAnimation();
    ImageView outgoing = frontIsA ? photoB : photoA;
    outgoing.setImageBitmap(null);
    (frontIsA ? photoA : photoB).setAlpha(1f);
    if (retiringPhoto != null) retiringPhoto.recycle();
    retiringPhoto = null;
  }

  /** Bound both dimensions and honor original-photo EXIF without loading the full image. */
  private static Bitmap decodeSampled(File file) {
    if (!file.isFile()) return null;
    Bitmap bitmap = null;
    try {
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
      int sample = 1;
      while (Math.max(bounds.outWidth, bounds.outHeight) > 1280L * sample) sample *= 2;
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inSampleSize = sample;
      opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
      bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
      if (bitmap == null) return null;
      int orientation;
      try {
        orientation = new ExifInterface(file.getAbsolutePath())
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
      } catch (IOException e) {
        return bitmap;
      }
      Matrix transform = new Matrix();
      switch (orientation) {
        case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1, 1); break;
        case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
        case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1, -1); break;
        case ExifInterface.ORIENTATION_TRANSPOSE:
          transform.setRotate(90); transform.postScale(-1, 1); break;
        case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
        case ExifInterface.ORIENTATION_TRANSVERSE:
          transform.setRotate(-90); transform.postScale(-1, 1); break;
        case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(270); break;
        default: return bitmap;
      }
      Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
          bitmap.getWidth(), bitmap.getHeight(), transform, true);
      if (rotated != bitmap) bitmap.recycle();
      return rotated;
    } catch (RuntimeException | OutOfMemoryError e) {
      if (bitmap != null) bitmap.recycle();
      return null;
    }
  }

  /** Asset twin of {@link #decodeSampled(File)}: bounds pass first, then a sampled decode. */
  private Bitmap decodeSampledAsset(String assetPath) {
    try {
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      InputStream boundsIn = getContext().getAssets().open(assetPath);
      try {
        BitmapFactory.decodeStream(boundsIn, null, bounds);
      } finally {
        boundsIn.close();
      }
      if (bounds.outWidth <= 0) return null;
      int sample = 1;
      while (bounds.outWidth / sample > 1280) sample *= 2;
      BitmapFactory.Options opts = new BitmapFactory.Options();
      opts.inSampleSize = sample;
      InputStream in = getContext().getAssets().open(assetPath);
      try {
        return BitmapFactory.decodeStream(in, null, opts);
      } finally {
        in.close();
      }
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  // Repository serves successful cache for 1 hour; check often enough for failure retries.
  private static final long WEATHER_TTL_MS = AmbientRepository.WEATHER_RETRY_INTERVAL_MS;
  private static final long NEWS_TTL_MS = 30 * 60_000L;
  private static final long SHIFT_MS = 60_000L;
  static final long PHOTO_MS = 5 * 60_000L;
  private static final long PHOTO_RETRY_MS = 30_000L;
  private static final long BG_MS = 60_000L;
  private static final long FADE_MS = 700L;

  /** Height of the wake hint strip (dp); the info layer's bottom padding reserves it. */
  private static final int WAKE_BAR_H = 54;

  /** Info layer's base top padding (dp); grows when the lifted clock block needs room. */
  private static final int INFO_PAD_TOP_DP = 20;

  /** Clearance kept above the lifted clock block (dp); covers the burn-in upward steps. */
  private static final int CLOCK_HEADROOM_DP = 6;

  /** The card white: against the cream ground the strip reads as its own bar. */
  private static final int WAKE_BAR_BG = 0xfffffdf8;

  /** Divider colour along the wake bar's top edge. */
  private static final int WAKE_BAR_EDGE = 0xffeadfc8;

  // Weather cluster + forecast strip geometry (the approved ref11 composition).
  private static final int WX_ICON_DP = 60;
  private static final int WX_COND_GAP_DP = 5;
  private static final float WX_COND_SP = 22f;
  /** Construction-time width only: render replaces it with the exact compact width. */
  private static final int WX_DETAILS_W_DP = 160;

  private static final int WX_DETAIL_NAME_W_DP = 52;

  /** Gap between a detail row's name and its value (dp). */
  private static final int WX_DETAIL_GAP_DP = 10;
  private static final int FORECAST_H_DP = 66;
  private static final String[] FORECAST_LABELS = {"今天", "明天", "后天"};

  // Vertical budget — recomputed as a whole when the forecast strip joined (the first
  // ref11 build never re-added it, and on the real panel the region below the strip
  // came up ~50 dp short: LinearLayout squeezed the overflow out of the dressing
  // panel's lower rows and the third news row). The screen is 800 px tall, ~533 dp at
  // the panel's density: top padding (20 base, growing to the clock lift + 6 when the
  // clock block is lifted — see alignClockBlock) + top row ~149 + forecast margin 8 +
  // strip 66 + bottom reserve 56 leaves ~228 dp for the news region. (The top row is
  // the weather side's ~120 plus the date line: the clock block is shifted until the
  // date line's top meets the cluster's bottom, so the date line itself hangs below
  // that line inside the row.) Against that, the dressing panel is a known
  // constant — padding 8+8, title 26, two day groups (label 18 + two rows of 23,
  // 3 dp gaps) and a 13 dp divider slot ≈ 199 — anchored to the region's bottom
  // edge; it neither grows nor shrinks the region, whose height is the weighted
  // remainder. The news column shows five exact-pitch rows (gap 6 + height 30)
  // under its ~37 dp of header: 228 − 37 = 191 ≥ 5 × 36 = 180, so five rows fit
  // with ~11 dp to spare even with the forecast strip present, and the trimmed
  // margins above keep that true when the clock lift grows the top padding.
  // (The user first picked four rows at the original 40 dp pitch, then said
  // five rows look fine, 2026-12-27.) Exact heights keep the fit independent of
  // font metrics. Note the cap is a cap, not a promise: a hub feed carrying
  // fewer items renders only that many rows, with blank space below.
  /** Cap on visible news rows — five by the user's pick; the feed still carries ten. */
  private static final int MAX_NEWS_ROWS = 5;

  /** Exact height of a title-only news row (dp); see the budget note above. */
  private static final int NEWS_ROW_H_DP = 30;

  /** Vertical gap above each news row (dp): the row pitch is height + gap. */
  private static final int NEWS_ROW_GAP_DP = 6;

  /**
   * Shared speed of the synchronized news-title scroll (dp per second):
   * in the framework marquee's neighbourhood but a touch slower, so a
   * headline stays readable while it travels.
   */
  private static final int NEWS_SCROLL_SPEED_DP = 42;

  /**
   * Blank (dp) between a scrolling title's tail and its head coming round
   * again: wide enough to read as a fresh start, narrow enough that the
   * row is not left empty for long.
   */
  private static final int NEWS_SCROLL_GAP_DP = 48;

  /** News scroll driver cadence (ms): 25 ticks a second is smooth at this speed. */
  private static final long NEWS_SCROLL_TICK_MS = 40;

  /** Dressing panel exact title, day-label and tier-row heights (dp); see renderDressPanel. */
  private static final int DRESS_TITLE_H_DP = 26;

  private static final int DRESS_LABEL_H_DP = 18;

  private static final int DRESS_ROW_H_DP = 23;

  /**
   * Dressing-guide panel width at construction; renderDressPanel replaces it with the
   * measured content width (268 dp at the pitch below: rows 46 + 3×62, padding 2×18;
   * the measured title is narrower and never governs).
   */
  private static final int DRESS_W_DP = 300;

  /** The dressing panel's title text — exactly this, no date or ganzhi suffix. */
  private static final String DRESS_TITLE = "五行穿衣";

  /** Dressing panel horizontal padding (dp), each side. */
  private static final int DRESS_PAD_H_DP = 18;

  /** Dressing tier-row pitch (dp): the tier-name slot, then one slot per swatch. */
  private static final int DRESS_TIER_W_DP = 46;

  private static final int DRESS_SWATCH_W_DP = 62;

  /** Bundled fallback backgrounds (the web prototype's four scenic photos) under assets/. */
  private static final String BG_ASSET_DIR = "ambient_bg";

  /**
   * The info screen's solid cream ground (the light theme): fully opaque over the
   * background photo, which keeps rotating unseen beneath it. The scrim — not the
   * shifting info layer — carries the colour, so the burn-in nudge never opens a
   * dark sliver at the panel's edge.
   */
  private static final int SCRIM_COLOR = 0xfffaf2e3;
  private static final List<String> PHOTO_EXTS =
      Arrays.asList("jpg", "jpeg", "png", "webp");

  /** Burn-in nudge cycle, in dp: small steps around the origin. */
  private static final float[][] SHIFTS = {
    {0, 0}, {4, 2}, {-3, 4}, {2, -3}, {-4, -2}, {0, 3}, {3, 0},
  };
}
