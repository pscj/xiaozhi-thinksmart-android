package com.justhalfbit.thinksmart;

import java.util.Random;

/** One visit to the aquarium. Camera looks along +Z, with vertical field of view 90 degrees. */
final class AquariumScene {
  static final int SILVER = 3;
  static final float TAU = (float) (Math.PI * 2);
  final Fish[] fish;
  final int reefCount;
  final long grassSeed;
  final float lightPhase;
  private final float aspect;

  AquariumScene(Random random, float aspect) {
    this.aspect = aspect;
    grassSeed = random.nextLong();
    lightPhase = random.nextFloat() * TAU;
    reefCount = 6 + random.nextInt(5);
    int schoolSize = 24 + random.nextInt(21);
    fish = new Fish[reefCount + schoolSize];

    // Stagger the starting lanes. Each fish can subsequently cross the other lanes.
    int firstSpecies = random.nextInt(3);
    for (int i = 0; i < reefCount; i++) {
      int species = i < 3 ? (i + firstSpecies) % 3 : random.nextInt(3);
      float lane = (i + random.nextFloat()) / reefCount;
      float level = -.33f + .89f * lane;
      float depth = 4.2f + 3.4f * random.nextFloat();
      float length = (.98f + random.nextFloat() * .39f) * (species == 1 ? 1.24f : 1);
      length *= Math.min(1, aspect + .15f);
      fish[i] = new Fish(species, length, level, depth, .38f + random.nextFloat() * .46f,
          random.nextFloat(), random.nextBoolean(), random.nextFloat() * TAU);
    }

    // School members follow the same track with individual lags and lateral offsets.
    boolean clockwise = random.nextBoolean();
    float start = random.nextFloat();
    float level = -.1f + random.nextFloat() * .48f;
    float speed = 1.05f + random.nextFloat() * .6f;
    for (int i = 0; i < schoolSize; i++) {
      float lag = (i + random.nextFloat()) / schoolSize;
      fish[reefCount + i] = new Fish(SILVER, .53f + .24f * random.nextFloat(),
          level + .105f * (random.nextFloat() - .5f), 13 + random.nextFloat() * 2,
          speed, start + lag * .14f, clockwise, random.nextFloat() * TAU);
    }
  }

  void update(float seconds) {
    for (Fish f : fish) f.swim(seconds, aspect);
  }

  static final class Fish {
    final int species;
    final float length, level, depth, speed, start, phase;
    final boolean clockwise;
    float x, y, z, dx, dz, pitch, beat;

    Fish(int species, float length, float level, float depth, float speed, float start,
        boolean clockwise, float phase) {
      this.species = species;
      this.length = length;
      this.level = level;
      this.depth = depth;
      this.speed = speed;
      this.start = start;
      this.clockwise = clockwise;
      this.phase = phase;
    }

    void swim(float t, float aspect) {
      // Rounded ends let a fish turn through depth without reversing or teleporting at an edge.
      boolean schooling = species == SILVER;
      float trackDepth = schooling ? 14 : depth;
      float radius = trackDepth * Math.min(.18f, .26f * aspect);
      float halfRun = trackDepth * aspect * .76f - radius;
      float halfLap = 2 * halfRun + TAU * radius / 2;
      float travel = (start * 2 * halfLap + speed * t) % (2 * halfLap);
      float side = travel < halfLap ? 1 : -1;
      float distance = travel % halfLap;
      float along = Math.min(distance, 2 * halfRun);
      float turn = (distance - along) / radius;
      float sin = (float) Math.sin(turn), cos = (float) Math.cos(turn);
      float direction = clockwise ? 1 : -1;
      x = direction * side * (along - halfRun + radius * sin);
      z = depth - side * radius * cos;
      dx = direction * side * cos;
      dz = side * sin;
      float wave = schooling ? t * .54f + start * TAU * 1.8f : t * .29f + phase;
      float drift = .094f * (float) Math.sin(wave) + .022f * (float) Math.sin(t * .84f + phase);
      y = (level + drift) * z;
      pitch = .108f * (float) Math.cos(wave) + .042f * (float) Math.cos(t * .84f + phase);
      beat = t * (4.5f + 4 * speed / length) + phase;
    }
  }
}
