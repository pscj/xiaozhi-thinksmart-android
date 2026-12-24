package com.justhalfbit.thinksmart;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Random;

/** Indexed surfaces shared by all instances of a species, or all blades in the foreground. */
final class AquariumMesh {
  static final int STRIDE = 8;
  final FloatBuffer vertices;
  final ShortBuffer indices;

  private AquariumMesh(int points, int triangles) {
    vertices = ByteBuffer.allocateDirect(points * STRIDE * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer();
    indices = ByteBuffer.allocateDirect(triangles * 6)
        .order(ByteOrder.nativeOrder()).asShortBuffer();
  }

  private void quad(int a, int b, int c, int d) {
    indices.put((short) a).put((short) b).put((short) c);
    indices.put((short) c).put((short) b).put((short) d);
  }

  // Cross sections in the 1774 x 887 atlas: x, back, belly, half-width. The skin rounds
  // around the spine. Thin dorsal, ventral and caudal fins extend from those sections.
  private static final int[][][] PROFILES = {
    {{34,225,237,2},{56,186,263,34},{108,144,299,65},{171,105,322,84},
      {264,79,341,96},{340,76,342,90},{431,80,335,74},{534,127,303,52},
      {610,165,286,30},{657,175,286,18},{701,163,296,9},{775,136,330,5},{855,131,334,2}},
    {{918,258,274,2},{938,212,300,27},{1000,152,351,52},{1080,106,380,74},
      {1193,75,392,82},{1313,75,381,76},{1424,98,347,60},{1510,141,303,36},
      {1580,188,267,15},{1610,186,267,8},{1700,135,315,4},{1754,110,331,1}},
    {{67,700,718,2},{101,686,753,20},{149,632,779,39},{213,558,808,61},
      {302,505,829,78},{387,490,838,85},{480,503,828,75},{569,553,781,51},
      {638,644,718,15},{673,634,734,8},{750,583,770,4},{814,562,792,1}},
    {{890,669,685,1},{945,639,714,28},{1025,609,738,49},{1125,591,754,62},
      {1230,580,754,61},{1365,591,738,50},{1500,614,709,35},{1594,631,697,16},
      {1634,624,701,8},{1774,555,790,1}}
  };

  static AquariumMesh fish(int species) {
    int[][] profile = PROFILES[species];
    int sides = species == AquariumScene.SILVER ? 8 : 16;
    int stride = sides + 2;
    int last = profile.length - 1;
    int left = profile[0][0], width = profile[last][0] - left;
    float spine = (profile[0][1] + profile[0][2]) * .5f;
    AquariumMesh mesh = new AquariumMesh(profile.length * stride, last * stride * 2);
    for (int i = 0; i <= last; i++) {
      int[] ring = profile[i];
      float u = (ring[0] - left) / (float) width;
      float center = (ring[1] + ring[2]) * .5f;
      float height = (ring[2] - ring[1]) * .5f;
      int base = i * stride;
      for (int j = 0; j < stride; j++) {
        boolean fin = j >= sides;
        float angle = j * AquariumScene.TAU / sides;
        float ny = (float) Math.cos(angle), nz = (float) Math.sin(angle);
        float v = center - height * ny;
        if (fin) {
          v = (species < 2 ? 0 : 444) + (j == sides ? 0 : 442);
          nz = 0;
        }
        mesh.vertices.put(u - .46f).put((spine - v) / width).put(nz * ring[3] / width);
        mesh.vertices.put(ring[0] / 1774f).put(v / 887f).put(u).put(ny).put(nz);
        if (i == last) continue;
        int a = base + j;
        int b = base + (fin ? (j - sides) * sides / 2 : (j + 1) % sides);
        mesh.quad(a, b, a + stride, b + stride);
      }
    }
    mesh.indices.flip();
    mesh.vertices.flip();
    return mesh;
  }

  static AquariumMesh grass(long seed, float aspect) {
    Random random = new Random(seed);
    int tufts = 26 + random.nextInt(14);
    int steps = 7;
    AquariumMesh mesh = new AquariumMesh(tufts * 15 * (steps + 1) * 3, tufts * 15 * steps * 4);
    for (int i = 0; i < tufts; i++) {
      float edge = .32f + random.nextFloat() * .70f;
      float depth = 2.08f + random.nextFloat() * .93f;
      float x = (i % 2 == 0 ? -1 : 1) * edge * aspect * depth;
      float y = -.30f * depth - 1.55f;
      float height = (.24f + random.nextFloat() * .57f) * (.52f + .5f * edge);
      float hue = random.nextFloat();
      float lean = random.nextFloat() * .88f - .44f;
      float width = .011f + random.nextFloat() * .019f;
      float phase = random.nextFloat() * AquariumScene.TAU;
      int count = 7 + random.nextInt(9);
      for (int blade = 0; blade < count; blade++) {
        float spread = random.nextFloat() * 2 - 1;
        float length = height * (.55f + .45f * random.nextFloat());
        float twist = random.nextFloat() * 3 - 1.5f;
        float z = depth + .11f * (random.nextFloat() - .5f);
        for (int j = 0; j <= steps; j++) {
          float t = (float) j / steps;
          float arc = spread * t * t;
          float bend = lean * t + .75f * arc + .08f * (float) Math.sin(t * 5 + twist);
          float w = width * (1 - t * t) * (.48f + .52f * Math.min(1, t * 4));
          float angle = twist * (t + .2f);
          int base = mesh.vertices.position() / STRIDE;
          for (int k = -1; k <= 1; k++) {
            mesh.vertices.put(x + spread * .075f + length * bend + k * w * (float) Math.cos(angle))
                .put(y + length * (t - .42f * spread * arc) - k * w * bend)
                .put(z + k * w * (float) Math.sin(angle) + twist * .09f * t);
            mesh.vertices.put(t).put(phase + spread).put(hue).put(k == 0 ? 1.24f : .78f + k * .13f)
                .put(length);
          }
          if (j < steps) {
            mesh.quad(base, base + 1, base + 3, base + 4);
            mesh.quad(base + 1, base + 2, base + 4, base + 5);
          }
        }
      }
    }
    mesh.vertices.flip();
    mesh.indices.flip();
    return mesh;
  }
}
