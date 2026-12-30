package local.firestick.launcher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads pictures off the main thread and keeps the recent ones ready to draw. */
final class Pictures {
  static final class Pic {
    final Bitmap bitmap;
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final BitmapShader shader;
    private float w, h;
    float dim;               // how much of its rim is too dark to see against black, 0 to 1
    boolean white;           // a logo on white, which is toned down a little in dark mode
    long at;                 // when it finished loading, if something was waiting to draw it
    Pic(Bitmap b) {
      bitmap = b;
      shader = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
      paint.setShader(shader);
    }
    /** For drawing the whole bitmap as it is. */
    Paint paintPlain() { return PLAIN; }
    private static final Paint PLAIN = new Paint(Paint.FILTER_BITMAP_FLAG);

    /** Paint that fills a w by h box with the picture, cropping whatever doesn't fit. */
    Paint fill(float w, float h) {
      if (this.w != w || this.h != h) {
        this.w = w; this.h = h;
        float s = Math.max(w / bitmap.getWidth(), h / bitmap.getHeight());
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((w - bitmap.getWidth() * s) / 2, (h - bitmap.getHeight() * s) / 2);
        shader.setLocalMatrix(m);
        paint.setShader(shader);
      }
      return paint;
    }
  }

  private interface Loader { Bitmap load() throws Exception; }

  private final Context ctx;
  private final Runnable changed;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> new Thread(() -> {
    // A little below the thread that draws, so loading never makes scrolling stutter
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 2);
    r.run();
  }, "pictures"));
  private final Set<String> busy = new HashSet<>(), early = new HashSet<>();      // early: loading before anything needs it
  private final ArrayDeque<Runnable> later = new ArrayDeque<>();
  private final LruCache<String, Pic> ready = new LruCache<String, Pic>(36 << 20) {
    @Override protected int sizeOf(String k, Pic p) { return p.bitmap.getWidth() * p.bitmap.getHeight() * 4; }
  };

  private final Store store;

  Pictures(Context ctx, Store store, Runnable changed) { this.ctx = ctx; this.store = store; this.changed = changed; pool.execute(this::tidy); }

  Pic show(String name) {
    return get("show:" + name, () -> {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inSampleSize = 2;
      Old.quick(o);
      // Its rim is read from a tiny second copy, because the fast kind above can't be read back cheaply
      BitmapFactory.Options tiny = new BitmapFactory.Options();
      tiny.inSampleSize = 16;
      try (InputStream in = open(name)) { rims.put("show:" + name, dim(BitmapFactory.decodeStream(in, null, tiny))); }
      try (InputStream in = open(name)) { return BitmapFactory.decodeStream(in, null, o); }
    });
  }

  private final java.util.Map<String, Float> rims = new java.util.concurrent.ConcurrentHashMap<>();

  /** How much of a picture's rim would disappear against dark mode's black: 0 when under a third of it is that dark, 1 from two thirds up. */
  private static float dim(Bitmap b) {
    if (b == null) return 0;
    int dark = 0;
    for (int p : rim(b)) if (.213f * (p >> 16 & 255) + .715f * (p >> 8 & 255) + .072f * (p & 255) < 48) dark++;
    return Math.max(0, Math.min(1, (dark / 48f - .33f) / .33f));
  }

  /** Whether nearly all of a picture's rim is white. */
  private static boolean white(Bitmap b) {
    int white = 0;
    for (int p : rim(b)) if ((p >> 16 & 255) > 235 && (p >> 8 & 255) > 235 && (p & 255) > 235) white++;
    return white >= 44;
  }

  /** The colors at 48 places around a picture, just inside its edge. */
  private static int[] rim(Bitmap b) {
    int[] out = new int[48];
    int w = b.getWidth(), h = b.getHeight(), in = Math.max(0, w / 60);
    for (int i = 0; i < 48; i++) {
      int far = i / 4 * 2 + 1, side = i % 4;      // twelve places along each side
      int x = side == 0 ? in : side == 1 ? w - 1 - in : w * far / 24, y = side == 2 ? in : side == 3 ? h - 1 - in : h * far / 24;
      out[i] = b.getPixel(x, y);
    }
    return out;
  }

  /** The same picture at full size, for a title's own page. */
  Pic large(String name) {
    return get("large:" + name, () -> {
      BitmapFactory.Options o = new BitmapFactory.Options();
      Old.quick(o);
      try (InputStream in = open(name)) { return BitmapFactory.decodeStream(in, null, o); }
    });
  }

  /** A small, heavily blurred copy of a show's picture. Stretched over the screen it looks like frosted glass. */
  Pic blurred(String name) {
    boolean dark = store.dark;
    return get((dark ? "dark:" : "blur:") + name, () -> {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inSampleSize = 8;
      Bitmap small;
      try (InputStream in = open(name)) { small = BitmapFactory.decodeStream(in, null, o); }
      int w = 96, h = 54, soft = 9;
      int[] px = new int[w * h], tmp = new int[w * h];
      Bitmap.createScaledBitmap(small, w, h, true).getPixels(px, 0, w, 0, 0, w, h);
      for (int pass = 0; pass < 3; pass++) { blur(px, tmp, w, h, 1, w, soft); blur(tmp, px, h, w, w, 1, soft); }
      vivid(px);
      if (dark) faint(px);
      return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    });
  }

  /** Brings back the color that blurring washes out. Done once here, so it costs nothing while drawing. */
  private static void vivid(int[] px) {
    final float s = 1.7f;
    for (int i = 0; i < px.length; i++) {
      int r = px[i] >> 16 & 255, g = px[i] >> 8 & 255, b = px[i] & 255;
      float grey = (1 - s) * (.213f * r + .715f * g + .072f * b);
      px[i] = 0xFF000000 | clamp(grey + s * r) << 16 | clamp(grey + s * g) << 8 | clamp(grey + s * b);
    }
  }
  static final int BLACK = 0xFF050506;

  /** For dark mode: black, with a faint, even tint of the artwork's colors, like light mode's. */
  private static void faint(int[] px) {
    final float light = .1f;
    for (int i = 0; i < px.length; i++) {
      int out = 0xFF;
      for (int s = 16; s >= 0; s -= 8) { int b = BLACK >> s & 255; out = out << 8 | clamp(b + ((px[i] >> s & 255) - b) * light); }
      px[i] = out;
    }
  }
  private static int clamp(float v) { return Math.max(0, Math.min(255, Math.round(v))); }

  /** Averages each pixel with its neighbours along lines of n pixels. "step" is the distance between pixels, "next" between lines. */
  private static void blur(int[] from, int[] to, int n, int lines, int step, int next, int radius) {
    for (int l = 0; l < lines; l++) for (int i = 0; i < n; i++) {
      int r = 0, g = 0, b = 0;
      for (int k = -radius; k <= radius; k++) {
        int p = from[l * next + Math.max(0, Math.min(n - 1, i + k)) * step];
        r += p >> 16 & 255; g += p >> 8 & 255; b += p & 255;
      }
      int all = 2 * radius + 1;
      to[l * next + i * step] = 0xFF000000 | r / all << 16 | g / all << 8 | b / all;
    }
  }

  private InputStream open(String name) throws IOException {
    try { return store.picture(name); }
    catch (IOException e) { download(name); return store.picture(name); }
  }

  /** What goes on a show's card: its picture, or its channel's logo. Null while loading, or when it has neither. */
  Pic card(Show s) { return s.img != null ? show(s.img) : s.logo != null ? channel(s.logo) : null; }

  /** A channel's logo on white, like the app buttons. A solid picture in the card's own shape fills it instead. */
  private Pic channel(String file) {
    return get("logo:" + file, () -> {
      Bitmap logo;
      try (InputStream in = ctx.getAssets().open("logo/" + file)) { logo = BitmapFactory.decodeStream(in); }
      int w = 408, h = 230;
      if (!logo.hasAlpha() && Math.abs(logo.getWidth() / (float) logo.getHeight() - w / (float) h) < .1f) return logo;
      float s = Math.min(w * .6f / logo.getWidth(), h * .46f / logo.getHeight()), lw = logo.getWidth() * s / 2, lh = logo.getHeight() * s / 2;
      Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
      Canvas c = new Canvas(b);
      c.drawColor(0xFFFFFFFF);
      c.drawBitmap(logo, null, new android.graphics.RectF(w / 2f - lw, h / 2f - lh, w / 2f + lw, h / 2f + lh), new Paint(Paint.FILTER_BITMAP_FLAG));
      return b;
    });
  }

  /** Makes sure a show's picture is on the stick, so its row never appears with gaps. Not for the main thread. */
  void keep(String name) throws IOException {
    try (InputStream in = store.picture(name)) { return; } catch (IOException e) { download(name); }
  }

  boolean has(String name) { try (InputStream in = store.picture(name)) { return true; } catch (IOException e) { return false; } }

  /** The same for a picture from elsewhere, which can be huge, so a copy the size of TMDB's is saved. */
  void keep(String name, String url) throws IOException {
    if (has(name)) return;
    if (Titles.safe(name) == null) throw new IOException("odd name");
    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
    c.setConnectTimeout(8000);
    c.setReadTimeout(12000);
    byte[] all;
    try (InputStream in = c.getInputStream()) { all = Store.read(in); } finally { c.disconnect(); }
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(all, 0, all.length, o);
    o.inJustDecodeBounds = false;
    o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, o.outWidth / 780)));
    Bitmap b = BitmapFactory.decodeByteArray(all, 0, all.length, o);
    if (b == null) throw new IOException("not a picture");
    if (b.getWidth() > 780) b = Bitmap.createScaledBitmap(b, 780, Math.round(780f * b.getHeight() / b.getWidth()), true);
    File dir = store.downloads();
    dir.mkdirs();
    File part = File.createTempFile("part", null, dir);
    try (java.io.FileOutputStream out = new java.io.FileOutputStream(part)) {
      if (!b.compress(Bitmap.CompressFormat.JPEG, 88, out)) throw new IOException("couldn't save");
      out.close();
      if (!part.renameTo(new File(dir, name))) throw new IOException("couldn't save");
    } finally { part.delete(); }
  }

  private void download(String name) throws IOException {
    if (Titles.safe(name) == null) throw new IOException("odd name");
    File dir = store.downloads();
    dir.mkdirs();
    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("https://image.tmdb.org/t/p/w780/" + name).openConnection();
    c.setConnectTimeout(8000);
    c.setReadTimeout(12000);
    // Two sizes of one picture can load at once, so each writes its own file and the finished one is moved into place
    File part = File.createTempFile("part", null, dir);
    try (InputStream in = c.getInputStream(); java.io.FileOutputStream out = new java.io.FileOutputStream(part)) {
      out.write(Store.read(in));
      out.close();
      if (!part.renameTo(new File(dir, name))) throw new IOException("couldn't save");
    } finally { part.delete(); c.disconnect(); }
  }

  /** Keeps downloaded pictures under 40 MB by dropping the oldest. */
  private void tidy() {
    File[] files = store.downloads().listFiles();
    if (files == null) return;
    java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
    long total = 0;
    for (File f : files) if ((total += f.length()) > 40 << 20 || f.getName().startsWith("part")) f.delete();
  }

  Pic asset(String path) {
    return get("asset:" + path, () -> { try (InputStream in = ctx.getAssets().open(path)) { return BitmapFactory.decodeStream(in); } });
  }

  /** The app's button: its own wide TV banner if it has one, otherwise its logo on a matching background. */
  Pic app(App app) {
    return get("app:" + app.pkg, () -> {
      int w = 408, h = 230;
      Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
      Canvas c = new Canvas(b);
      c.drawColor(app.color);
      Drawable wide = banner(app.pkg);
      if (wide != null) {
        // Fill the button, cropping a sliver if the banner's shape is slightly different
        float s = Math.max(w / (float) wide.getIntrinsicWidth(), h / (float) wide.getIntrinsicHeight());
        int bw = Math.round(wide.getIntrinsicWidth() * s), bh = Math.round(wide.getIntrinsicHeight() * s);
        wide.setBounds((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2);
        wide.draw(c);
        return b;
      }
      Bitmap logo = logo(app);
      int side = logo.getPixel(2, logo.getHeight() / 2);
      Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
      int lw = logo.getWidth(), lh = logo.getHeight(), at = (w - h) / 2;
      if (app.id.equals("yttv")) {      // its square logo has wide margins, which would leave the name small here
        c.drawColor(side >>> 24 == 255 ? side : 0xFFFFFFFF);
        float half = h * YTTV / 2;
        c.drawBitmap(logo, null, new android.graphics.RectF(w / 2f - half, h / 2f - half, w / 2f + half, h / 2f + half), smooth);
        return b;
      }
      if (side >>> 24 == 255) {
        // Apple TV's logo has rounded corners of its own, so trim them off first
        int t = app.id.equals("appletv") ? Math.round(lw * .09f) : 2;
        // Carry the logo's own edge colors out to the sides, so shaded backgrounds don't show a seam
        c.drawBitmap(logo, new android.graphics.Rect(t, t, t + 1, lh - t), new android.graphics.Rect(0, 0, at + 2, h), smooth);
        c.drawBitmap(logo, new android.graphics.Rect(lw - t - 1, t, lw - t, lh - t), new android.graphics.Rect(at + h - 2, 0, w, h), smooth);
        c.drawBitmap(logo, new android.graphics.Rect(t, t, lw - t, lh - t), new android.graphics.Rect(at, 0, at + h, h), smooth);
      } else c.drawBitmap(logo, null, new android.graphics.Rect(at, 0, at + h, h), smooth);
      return b;
    });
  }

  private static final float YTTV = 1.5f;

  private Drawable banner(String pkg) throws Exception {
    PackageManager pm = ctx.getPackageManager();
    android.content.Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
    android.content.pm.ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
    int id = i == null ? 0 : pm.getActivityInfo(i.getComponent(), 0).getBannerResource();
    if (id == 0) id = info.banner;
    if (id == 0) return null;
    Drawable d = pm.getResourcesForApplication(info).getDrawableForDensity(id, 640, null);
    // Some apps put a square picture here. Those look better as a logo.
    return d == null || d.getIntrinsicHeight() <= 0 || d.getIntrinsicWidth() < 1.5f * d.getIntrinsicHeight() ? null : d;
  }

  private Bitmap logo(App app) throws Exception {
    if (app.icon != null) try (InputStream in = ctx.getAssets().open("icon/" + app.icon)) { return BitmapFactory.decodeStream(in); }
    PackageManager pm = ctx.getPackageManager();
    android.content.pm.ApplicationInfo info = pm.getApplicationInfo(app.pkg, 0);
    Drawable d = null;
    if (info.icon != 0) try { d = pm.getResourcesForApplication(info).getDrawableForDensity(info.icon, 640, null); } catch (Exception ignored) { }
    if (d == null) d = pm.getApplicationIcon(info);
    int n = 230;
    Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(b);
    Drawable[] layers = Old.layers(d);
    if (layers != null) {
      // Adaptive layers carry a quarter of extra margin on each side. Draw past the edge to fill the square.
      int over = n / 4;
      for (Drawable layer : layers) if (layer != null) {
        layer.setBounds(-over, -over, n + over, n + over);
        layer.draw(c);
      }
    } else { d.setBounds(0, 0, n, n); d.draw(c); }
    return b;
  }

  private Pic get(String key, Loader loader) {
    Pic p = ready.get(key);
    if (p != null) return p;
    if (!ahead) early.remove(key); else if (!busy.contains(key)) early.add(key);
    if (busy.add(key)) pool.execute(() -> {
      Bitmap b = null;
      long began = android.os.SystemClock.uptimeMillis();
      try { b = loader.load(); Speed.add(key.startsWith("app:") ? "load app tile" : "load picture", android.os.SystemClock.uptimeMillis() - began); }
      catch (Exception e) { Speed.count("picture failed"); android.util.Log.w(Store.TAG, "No picture for " + key); }
      final Bitmap got = b;
      Float rim = rims.remove(key);
      boolean logo = got != null && (key.startsWith("app:") || key.startsWith("logo:"));
      final float dim = rim != null ? rim : logo ? dim(got) : 0;
      final boolean white = logo && white(got);
      main.post(() -> {
        if (got != null) {
          Pic done = new Pic(got);
          done.dim = dim;
          done.white = white;
          ready.put(key, done);
          busy.remove(key);
          if (!early.remove(key)) { done.at = android.os.SystemClock.uptimeMillis(); changed.run(); }
        }
        // Wait before trying a failed picture again, rather than on every frame
        else { failed.add(key); main.postDelayed(() -> { failed.remove(key); early.remove(key); busy.remove(key); changed.run(); }, 30_000); }
        next();
      });
    });
    return null;
  }

  /** Whether anything asked for is still loading. */
  boolean waiting() { return busy.size() > failed.size(); }
  private final Set<String> failed = new HashSet<>();

  /** Loads pictures that aren't on screen yet, a few at a time and only while nothing else is loading. Each one asks for a picture. */
  void ahead(List<Runnable> wanted) { later.clear(); later.addAll(wanted); next(); }
  private boolean ahead;
  private void next() {
    ahead = true;
    while (!later.isEmpty() && busy.size() - failed.size() < 2) later.poll().run();
    ahead = false;
  }

  /** The smaller copy of a show's picture, if it happens to be ready. */
  Pic small(String name) { return ready.get("show:" + name); }

  /** Another app is in front. Keeps about a screenful, so coming back shows everything at once, unless memory is really short. */
  void trim(boolean all) { later.clear(); if (all) ready.evictAll(); else ready.trimToSize(16 << 20); }
}
