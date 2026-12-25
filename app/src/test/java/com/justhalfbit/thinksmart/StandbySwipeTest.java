package com.justhalfbit.thinksmart;

import static org.junit.Assert.*;

import org.junit.Test;

public class StandbySwipeTest {

  private static final float THRESHOLD = 72f;

  @Test
  public void leftwardSwipeStepsToNextMode() {
    assertEquals(1, StandbySwipe.stepForSwipe(-100f, 0f, THRESHOLD));
    assertEquals(1, StandbySwipe.stepForSwipe(-72f, 10f, THRESHOLD));
  }

  @Test
  public void rightwardSwipeStepsToPreviousMode() {
    assertEquals(-1, StandbySwipe.stepForSwipe(100f, 0f, THRESHOLD));
    assertEquals(-1, StandbySwipe.stepForSwipe(72f, -10f, THRESHOLD));
  }

  @Test
  public void shortTravelDoesNotStep() {
    assertEquals(0, StandbySwipe.stepForSwipe(0f, 0f, THRESHOLD));
    assertEquals(0, StandbySwipe.stepForSwipe(-71f, 0f, THRESHOLD));
    assertEquals(0, StandbySwipe.stepForSwipe(50f, 5f, THRESHOLD));
  }

  @Test
  public void mostlyVerticalTravelDoesNotStep() {
    assertEquals(0, StandbySwipe.stepForSwipe(-100f, 80f, THRESHOLD));
    assertEquals(0, StandbySwipe.stepForSwipe(100f, -100f, THRESHOLD));
    // Exactly 1.5x horizontal dominance still counts.
    assertEquals(1, StandbySwipe.stepForSwipe(-150f, 100f, THRESHOLD));
  }

  @Test
  public void cyclingWrapsAtBothEnds() {
    assertEquals(1, StandbySwipe.cycledIndex(0, 1, 4));
    assertEquals(0, StandbySwipe.cycledIndex(3, 1, 4));
    assertEquals(3, StandbySwipe.cycledIndex(0, -1, 4));
    assertEquals(2, StandbySwipe.cycledIndex(3, -1, 4));
  }

  @Test
  public void cyclingHandlesDegenerateCounts() {
    assertEquals(0, StandbySwipe.cycledIndex(0, 1, 1));
    assertEquals(0, StandbySwipe.cycledIndex(0, -1, 0));
  }
}
