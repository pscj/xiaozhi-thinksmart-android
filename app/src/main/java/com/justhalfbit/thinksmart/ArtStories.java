package com.justhalfbit.thinksmart;

import java.util.HashMap;
import java.util.Map;

/**
 * Optional Chinese caption text for art mode, keyed by namespaced artwork id (cle-/met-).
 *
 * <p>The API only carries English title/artist and no story line, so entries
 * here override the caption with a Chinese title/artist and one story
 * sentence. Paintings without an entry show the English title and
 * artist·year with the story line left empty — stories are never invented
 * at runtime. Add entries by artwork id as they are written and verified.
 */
final class ArtStories {

  static final class Caption {
    final String titleZh;
    final String artistZh;
    final String storyZh;

    Caption(String titleZh, String artistZh, String storyZh) {
      this.titleZh = titleZh;
      this.artistZh = artistZh;
      this.storyZh = storyZh;
    }
  }

  private static final Map<String, Caption> BY_ID = new HashMap<>();

  static {
    // Seed entries are added here once their Chinese title and story line
    // have been verified against the museum record. Example shape:
    // BY_ID.put("cle-12345", new Caption("作品名", "作者", "一句故事。"));
  }

  private ArtStories() {}

  /** Chinese caption for this artwork, or null to use the API's English text. */
  static Caption forArtwork(ArtRepository.Artwork artwork) {
    return artwork == null ? null : BY_ID.get(artwork.id);
  }
}
