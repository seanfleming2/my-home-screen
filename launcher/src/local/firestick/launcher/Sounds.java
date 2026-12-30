package local.firestick.launcher;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.util.Locale;

/** Short sounds for moving, selecting and going back. scripts/make-sounds.mjs makes them, except Fire TV's own, which the system plays. They play over music without pausing it. */
final class Sounds {
  /** What Customize shows, and the folder each is in. Off comes after the last one. */
  static final String[] STYLES = {"Soft", "Wood", "Glass"};
  static final int SYSTEM = STYLES.length, OFF = SYSTEM + 1;
  private static final long APART = 70;
  private final Store store;
  private SoundPool pool;
  // Starting a sound can take longer than drawing a frame, so it never happens on the thread that draws
  private final HandlerThread thread = new HandlerThread("sounds");
  private final Handler own;
  private final AudioManager system;
  private final int[] move = new int[SYSTEM], ok = new int[SYSTEM], back = new int[SYSTEM];
  private long movedAt;

  Sounds(Context ctx, Store store) {
    this.store = store;
    system = ctx.getSystemService(AudioManager.class);
    thread.start();
    own = new Handler(thread.getLooper());
    own.post(() -> prepare(ctx));
  }

  private void prepare(Context ctx) {
    pool = new SoundPool.Builder().setMaxStreams(3).setAudioAttributes(new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build();
    for (int i = 0; i < SYSTEM; i++) {
      String from = STYLES[i].toLowerCase(Locale.US) + "/";
      move[i] = load(ctx, from + "move"); ok[i] = load(ctx, from + "ok"); back[i] = load(ctx, from + "back");
    }
  }

  private int load(Context ctx, String name) {
    try (AssetFileDescriptor f = ctx.getAssets().openFd("sound/" + name + ".wav")) { return pool.load(f, 1); }
    catch (IOException e) { Log.w(Store.TAG, "No sound for " + name + ": " + e); return 0; }
  }

  /** Holding a direction repeats quickly, so some are skipped to keep it from buzzing. */
  void move() {
    long now = SystemClock.uptimeMillis();
    if (now - movedAt < APART) return;
    movedAt = now;
    play(move, AudioManager.FX_FOCUS_NAVIGATION_DOWN);
  }
  void ok() { play(ok, AudioManager.FX_KEY_CLICK); }
  /** Android 11 has no sound of its own for going back, so Fire TV's is the same as selecting. */
  void back() { play(back, AudioManager.FX_KEY_CLICK); }

  private void play(int[] ids, int builtIn) {
    // Asking for a volume, even the usual one, plays it whether or not Fire TV's own navigation sounds are on. Ours has its own switch.
    int style = store.sound;
    if (style == SYSTEM) own.post(() -> system.playSoundEffect(builtIn, -1));
    else if (style < SYSTEM) own.post(() -> { if (ids[style] != 0) pool.play(ids[style], 1, 1, 0, 0, 1); });
  }
  static String name(int style) { return style < SYSTEM ? STYLES[style] : style == SYSTEM ? "Fire TV" : "Off"; }

  void release() { own.post(() -> pool.release()); thread.quitSafely(); }
}
