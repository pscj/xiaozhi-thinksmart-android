package com.justhalfbit.thinksmart;

import static org.junit.Assert.*;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.Test;

public class AquariumSceneTest {
  @Test public void visitsVaryFishCountsHeadingsAndPlantGeometry() {
    Random random = new Random(2026);
    Set<Integer> counts = new HashSet<>();
    Set<Integer> directions = new HashSet<>();
    Set<Integer> blades = new HashSet<>();
    for (int visit = 0; visit < 20; visit++) {
      AquariumScene scene = new AquariumScene(random, 1.6f);
      scene.update(0);
      assertTrue(scene.reefCount >= 6 && scene.reefCount <= 10);
      int school = scene.fish.length - scene.reefCount;
      assertTrue(school >= 24 && school <= 44);
      counts.add(scene.fish.length);
      directions.add((int) Math.signum(scene.fish[0].dx));
      Set<Integer> species = new HashSet<>();
      for (AquariumScene.Fish fish : scene.fish) species.add(fish.species);
      assertEquals(4, species.size());
      AquariumMesh plants = AquariumMesh.grass(scene.grassSeed, 1.6f);
      blades.add(plants.vertices.limit());
      checkMesh(plants);
    }
    assertTrue(counts.size() > 1);
    assertEquals(2, directions.size());
    assertTrue(blades.size() > 1);
    for (int i = 0; i < 4; i++) checkMesh(AquariumMesh.fish(i));
  }

  private static void checkMesh(AquariumMesh mesh) {
    int points = mesh.vertices.limit() / AquariumMesh.STRIDE;
    assertTrue(points > 0);
    assertEquals(0, mesh.indices.limit() % 3);
    for (int i = 0; i < mesh.indices.limit(); i++) {
      assertTrue(Short.toUnsignedInt(mesh.indices.get(i)) < points);
    }
  }

  @Test public void swimsContinuouslyThroughTurnsInBothOrientations() {
    for (float aspect : new float[] {1.6f, .625f}) {
      AquariumScene scene = new AquariumScene(new Random(42), aspect);
      scene.update(0);
      AquariumScene.Fish fish = scene.fish[0];
      boolean left = false, right = false;
      for (int i = 1; i <= 3600; i++) {
        float x = fish.x, z = fish.z;
        scene.update(i / 30f);
        assertTrue(Math.hypot(fish.x - x, fish.z - z) < .04);
        left |= fish.dx < -.99f;
        right |= fish.dx > .99f;
        for (AquariumScene.Fish f : scene.fish) {
          assertTrue(f.z > 2 && Math.abs(f.x) < aspect * f.z);
          assertTrue(f.y > -.30f * f.z - 1.55f && f.y < f.z);
          assertEquals(1, Math.hypot(f.dx, f.dz), .0001);
        }
      }
      assertTrue(left && right);
    }
  }
}
