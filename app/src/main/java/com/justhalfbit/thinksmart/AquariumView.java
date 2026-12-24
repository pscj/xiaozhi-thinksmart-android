package com.justhalfbit.thinksmart;

import static android.opengl.GLES20.*;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Created only for a visible visit. Detaching the surface releases its GL thread and context. */
final class AquariumView extends GLSurfaceView implements Choreographer.FrameCallback {
  private long lastFrame;

  AquariumView(Context context) {
    super(context);
    setContentDescription("水族馆，轻触返回");
    setEGLContextClientVersion(2);
    setEGLConfigChooser(8, 8, 8, 0, 16, 0);
    setRenderer(new TankRenderer(getResources()));
    setRenderMode(RENDERMODE_WHEN_DIRTY);
  }

  @Override
  protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    Choreographer.getInstance().postFrameCallback(this);
  }

  @Override
  public void doFrame(long nanos) {
    // One frame every two refreshes on the 60 Hz panel, independent of animation speed.
    if (nanos - lastFrame >= 32_000_000L) {
      lastFrame = nanos;
      requestRender();
    }
    Choreographer.getInstance().postFrameCallback(this);
  }

  @Override
  protected void onDetachedFromWindow() {
    Choreographer.getInstance().removeFrameCallback(this);
    super.onDetachedFromWindow();
  }

  private static final class TankRenderer implements Renderer {
    private final Resources resources;
    private final Random random = new Random();
    private final FloatBuffer quad = floats(8).put(new float[]{-1,-1, 1,-1, -1,1, 1,1});
    private final FloatBuffer bubbles = floats(3 * 24);
    private final AquariumMesh[] models = new AquariumMesh[4];
    private final int[] textures = new int[2];
    private AquariumMesh plants;
    private AquariumScene scene;
    private Program water, fish, shadow, grass, bubble;
    private int center, heading, shadowCenter, direction, size;
    private float aspect;
    private int height;
    private long started;

    TankRenderer(Resources resources) {
      this.resources = resources;
    }

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
      glClearColor(.015f, .36f, .58f, 1);
      glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
      try {
        water = new Program(resources, R.raw.aquarium_water_vert, R.raw.aquarium_water_frag);
        fish = new Program(resources, R.raw.aquarium_fish_vert, R.raw.aquarium_fish_frag);
        center = fish.uniform("center");
        heading = fish.uniform("heading");
        shadow = new Program(resources, R.raw.aquarium_shadow_vert, R.raw.aquarium_shadow_frag);
        shadowCenter = shadow.uniform("center");
        direction = shadow.uniform("direction");
        grass = new Program(resources, R.raw.aquarium_grass_vert, R.raw.aquarium_color_frag);
        bubble = new Program(resources, R.raw.aquarium_bubble_vert, R.raw.aquarium_bubble_frag);
        size = bubble.uniform("size");
        glGenTextures(2, textures, 0);
        loadTexture(textures[0], R.drawable.aquarium_reef);
        loadTexture(textures[1], R.drawable.aquarium_fish);
        for (int i = 0; i < models.length; i++) models[i] = AquariumMesh.fish(i);
        bubbles.clear();
        for (int i = 0; i < 24; i++) {
          bubbles.put((i % 2 == 0 ? -.64f : .72f) + random.nextFloat() * .07f)
              .put(random.nextFloat()).put(random.nextFloat());
        }
      } catch (IOException | IllegalStateException e) {
        Log.e("Aquarium", "Unable to initialize renderer", e);
        fish = null;
      }
    }

    private void loadTexture(int id, int drawable) {
      Bitmap bitmap = BitmapFactory.decodeResource(resources, drawable);
      glBindTexture(GL_TEXTURE_2D, id);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
      GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0);
      if (drawable == R.drawable.aquarium_fish) {
        // Power-of-two atlas: prefilter shrinking fins and scales on distant fish.
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
      }
      bitmap.recycle();
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
      glViewport(0, 0, width, height);
      this.height = height;
      aspect = width / (float) Math.max(1, height);
      scene = new AquariumScene(random, aspect);
      plants = AquariumMesh.grass(scene.grassSeed, aspect);
      started = SystemClock.uptimeMillis();
    }

    @Override
    public void onDrawFrame(GL10 unused) {
      glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
      if (fish == null) return;
      float seconds = (SystemClock.uptimeMillis() - started) * .001f;
      float time = seconds + scene.lightPhase;
      scene.update(seconds);
      glDisable(GL_DEPTH_TEST);
      glDisable(GL_BLEND);
      glEnableVertexAttribArray(0);
      glDisableVertexAttribArray(1);
      glDisableVertexAttribArray(2);
      // Water frequencies are multiples of 0.05. Wrap before fragment precision degrades.
      water.use(aspect, time % (AquariumScene.TAU * 20));
      glBindTexture(GL_TEXTURE_2D, textures[0]);
      glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad.position(0));
      glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

      glEnable(GL_BLEND);
      shadow.use(aspect, time);
      for (int i = 0; i < scene.reefCount; i++) {
        AquariumScene.Fish f = scene.fish[i];
        glUniform4f(shadowCenter, f.x, f.y, f.z, f.length);
        glUniform2f(direction, f.dx, f.dz);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
      }
      bubble.use(aspect, time);
      glUniform1f(size, height);
      glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, bubbles.position(0));
      glDrawArrays(GL_POINTS, 0, bubbles.capacity() / 3);

      glDisable(GL_BLEND);
      glEnable(GL_DEPTH_TEST);
      glEnableVertexAttribArray(1);
      glEnableVertexAttribArray(2);
      fish.use(aspect, time);
      glBindTexture(GL_TEXTURE_2D, textures[1]);
      int bound = -1;
      for (AquariumScene.Fish f : scene.fish) {
        if (bound != f.species) {
          bound = f.species;
          bind(models[bound]);
        }
        glUniform4f(center, f.x, f.y, f.z, f.length);
        glUniform4f(heading, f.dx, f.dz, f.pitch, f.beat);
        draw(models[bound]);
      }
      glEnable(GL_BLEND);
      grass.use(aspect, time);
      bind(plants);
      draw(plants);
    }

    private static FloatBuffer floats(int n) {
      return ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private static void bind(AquariumMesh mesh) {
      int bytes = AquariumMesh.STRIDE * 4;
      glVertexAttribPointer(0, 3, GL_FLOAT, false, bytes, mesh.vertices.position(0));
      glVertexAttribPointer(1, 2, GL_FLOAT, false, bytes, mesh.vertices.position(3));
      glVertexAttribPointer(2, 3, GL_FLOAT, false, bytes, mesh.vertices.position(5));
    }

    private static void draw(AquariumMesh mesh) {
      glDrawElements(GL_TRIANGLES, mesh.indices.limit(), GL_UNSIGNED_SHORT, mesh.indices);
    }
  }

  private static final class Program {
    final int id, aspect, time;

    Program(Resources resources, int vertex, int fragment) throws IOException {
      id = glCreateProgram();
      compile(resources, vertex, GL_VERTEX_SHADER);
      compile(resources, fragment, GL_FRAGMENT_SHADER);
      glBindAttribLocation(id, 0, "position");
      glBindAttribLocation(id, 1, "texcoord");
      glBindAttribLocation(id, 1, "blade");
      glBindAttribLocation(id, 2, "shape");
      glBindAttribLocation(id, 2, "tint");
      glLinkProgram(id);
      int[] ok = new int[1];
      glGetProgramiv(id, GL_LINK_STATUS, ok, 0);
      if (ok[0] == 0) throw new IllegalStateException(glGetProgramInfoLog(id));
      aspect = uniform("aspect");
      time = uniform("time");
    }

    private void compile(Resources resources, int source, int type) throws IOException {
      int shader = glCreateShader(type);
      try (InputStream in = resources.openRawResource(source)) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] bytes = new byte[4096];
        int n;
        while ((n = in.read(bytes)) != -1) out.write(bytes, 0, n);
        glShaderSource(shader, new String(out.toByteArray(), StandardCharsets.UTF_8));
      }
      glCompileShader(shader);
      int[] ok = new int[1];
      glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0);
      if (ok[0] == 0) throw new IllegalStateException(glGetShaderInfoLog(shader));
      glAttachShader(id, shader);
      glDeleteShader(shader);
    }

    int uniform(String name) {
      return glGetUniformLocation(id, name);
    }

    void use(float ratio, float seconds) {
      glUseProgram(id);
      glUniform1f(aspect, ratio);
      glUniform1f(time, seconds);
    }
  }
}
