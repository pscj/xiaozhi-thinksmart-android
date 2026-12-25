package com.justhalfbit.thinksmart;

/**
 * Pure decision logic for the two-finger standby-mode swipe: given the
 * two-finger centroid's travel since the second finger landed, decide
 * whether it is a deliberate horizontal swipe and which way it steps
 * through the standby modes. Kept free of Android types so the thresholds
 * are unit-testable; MainActivity owns the touch plumbing.
 */
final class StandbySwipe {

  /** Horizontal travel (dp) that counts as a deliberate swipe. */
  static final int THRESHOLD_DP = 72;

  private StandbySwipe() {}

  /**
   * Step for a centroid travel of (dxPx, dyPx): -1 for a rightward swipe
   * (previous mode), +1 for a leftward swipe (next mode), 0 while the
   * travel is short of the threshold or not clearly horizontal
   * (|dx| must be at least 1.5x |dy|).
   */
  static int stepForSwipe(float dxPx, float dyPx, float thresholdPx) {
    float absDx = Math.abs(dxPx);
    if (absDx < thresholdPx) return 0;
    if (absDx < Math.abs(dyPx) * 1.5f) return 0;
    return dxPx < 0 ? 1 : -1;
  }

  /** Index after stepping from {@code current} by {@code step}, wrapping. */
  static int cycledIndex(int current, int step, int count) {
    if (count <= 0) return 0;
    int index = (current + step) % count;
    return index < 0 ? index + count : index;
  }
}
