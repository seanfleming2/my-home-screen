package local.firestick.launcher;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.FrameMetrics;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Keeps a small log of how fast the home screen is on the real stick: one line each time it's left. scripts/speed-report.mjs reads it.
 * It holds times, counts and errors only, never what was watched, opened or searched for, and it never leaves the stick by itself.
 */
final class Speed {
  private static final int MOST = 256 << 10;       // then the older half goes
  private static final Map<String, TreeMap<Integer, Integer>> times = new TreeMap<>();
  private static final Map<String, Integer> counts = new TreeMap<>();
  private static Handler own;
  private static File file;
  private static String start = "", ended = "";
  private static long build, since;
  private static int low;                          // the strongest request for memory from Android during this visit
  // A press that hasn't shown on screen yet: when the button went down, and when the first drawing after it began
  private static volatile long pressAt, drawAt;
  private static volatile String where = "home";

  static void begin(Activity act) {
    if (own == null) {
      HandlerThread t = new HandlerThread("speed", Process.THREAD_PRIORITY_BACKGROUND);
      t.start();
      own = new Handler(t.getLooper());
      Context ctx = act.getApplicationContext();
      own.post(() -> open(ctx));
      Thread.UncaughtExceptionHandler usual = Thread.getDefaultUncaughtExceptionHandler();
      Thread.setDefaultUncaughtExceptionHandler((thread, e) -> { crashed(e); if (usual != null) usual.uncaughtException(thread, e); });
    }
    act.getWindow().addOnFrameMetricsAvailableListener((w, m, missed) -> frame(m), own);
  }

  private static void open(Context ctx) {
    // Fire OS keeps USB debugging out of the app's other folders (Android/data too), but not this one
    File[] dirs = ctx.getExternalMediaDirs();
    if (dirs.length > 0 && dirs[0] != null) file = new File(dirs[0], "speed.jsonl");
    try { build = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode; } catch (Exception ignored) { }
    // Why it had to start from nothing. Usually another app needed the memory
    if (Build.VERSION.SDK_INT >= 30) {
      List<ApplicationExitInfo> last = ctx.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 1);
      if (!last.isEmpty()) synchronized (times) { ended = reason(last.get(0).getReason()); }
    }
  }

  private static String reason(int r) {
    return r == ApplicationExitInfo.REASON_LOW_MEMORY ? "low memory" : r == ApplicationExitInfo.REASON_SIGNALED ? "killed" : r == ApplicationExitInfo.REASON_CRASH ? "crash"
        : r == ApplicationExitInfo.REASON_ANR ? "stopped responding" : r == ApplicationExitInfo.REASON_USER_REQUESTED ? "closed or updated" : "other " + r;
  }

  /** The home screen is coming up. */
  static void visit(boolean cold) {
    synchronized (times) { times.clear(); counts.clear(); start = cold ? "cold" : "return"; low = 0; }
    since = SystemClock.elapsedRealtime();
    pressAt = drawAt = 0;
  }

  static void add(String what, long ms) {
    // Rounded down into steps that get coarser as times get longer, so lines stay short and days can be added together
    int step = ms < 100 ? 4 : ms < 1000 ? 25 : 250, at = (int) (Math.max(0, Math.min(60_000, ms)) / step * step);
    synchronized (times) { times.computeIfAbsent(what, k -> new TreeMap<>()).merge(at, 1, Integer::sum); }
  }

  static void count(String what) { synchronized (times) { counts.merge(what, 1, Integer::sum); } }

  static void memory(int level) { synchronized (times) { low = Math.max(low, level); } }

  /** A button went down, at a time from the system's clock. */
  static void pressed(long at, String on) {
    count("presses");
    if (drawAt != 0) return;       // the last one is still on its way to the screen
    where = on;
    pressAt = at;
  }

  /** The screen is being drawn. */
  static void drew() { if (pressAt != 0 && drawAt == 0) drawAt = System.nanoTime(); }

  private static void frame(FrameMetrics m) {
    long from = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP), all = m.getMetric(FrameMetrics.TOTAL_DURATION), drawn = drawAt;
    if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0) {
      add("frame " + where, all / 1_000_000);
      add("our part", (m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) + m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION)) / 1_000_000);
      add("graphics part", (m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) + m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)) / 1_000_000);
    }
    if (drawn == 0 || from + all < drawn) return;
    long took = (from + all) / 1_000_000 - pressAt;
    // A press that changed nothing, like left at the left edge, would otherwise be matched with some later drawing
    if (from <= drawn && took < 2000) add("press " + where, took);
    pressAt = drawAt = 0;
  }

  /** The home screen is going away, so write down how this visit went. */
  static void end() {
    long mins = (SystemClock.elapsedRealtime() - since) / 60_000;
    own.post(() -> {
      int mb = (int) (Debug.getPss() / 1024);
      String line;
      synchronized (times) {
        try {
          JSONObject o = new JSONObject().put("at", Old.stamp()).put("build", build).put("start", start).put("minutes", mins).put("mb", mb).put("low", low)
              .put("upHours", SystemClock.elapsedRealtime() / 3_600_000).put("counts", new JSONObject(counts));
          if (start.equals("cold")) o.put("ended", ended);
          JSONObject all = new JSONObject();
          for (Map.Entry<String, TreeMap<Integer, Integer>> e : times.entrySet()) {
            JSONObject one = new JSONObject();
            for (Map.Entry<Integer, Integer> b : e.getValue().entrySet()) one.put(String.valueOf(b.getKey()), b.getValue());
            all.put(e.getKey(), one);
          }
          line = o.put("times", all).toString();
        } catch (JSONException e) { return; }
        times.clear(); counts.clear();
      }
      write(line);
    });
  }

  /** What went wrong and where in the code. The message is left out, since it could hold a title. */
  private static void crashed(Throwable e) {
    try {
      while (e.getCause() != null) e = e.getCause();
      StringBuilder s = new StringBuilder(e.getClass().getName());
      for (int i = 0; i < Math.min(12, e.getStackTrace().length); i++) s.append(" < ").append(e.getStackTrace()[i]);
      write(new JSONObject().put("at", Old.stamp()).put("build", build).put("crash", s.toString()).toString());
    } catch (JSONException | RuntimeException ignored) { }
  }

  private static synchronized void write(String line) {
    if (file == null) return;
    try {
      if (file.length() > MOST) {
        String all = new String(Store.read(new java.io.FileInputStream(file)), "UTF-8");
        int cut = all.indexOf('\n', all.length() / 2);
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(all.substring(cut + 1).getBytes("UTF-8")); }
      }
      try (FileOutputStream out = new FileOutputStream(file, true)) { out.write((line + "\n").getBytes("UTF-8")); }
    } catch (IOException e) { Log.w(Store.TAG, "Couldn't write the speed log: " + e.getClass().getSimpleName()); }
  }
}
