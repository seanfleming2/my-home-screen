package local.firestick.launcher;

import android.app.Activity;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * Apple TV's screensaver videos, streamed from Apple. Nothing is created until the screen has sat idle, and everything
 * is let go when a button is pressed. The home screen stays up until the first video is ready, so being offline shows nothing odd.
 */
final class Saver implements SurfaceHolder.Callback {
  private static final String BASE = "https://sylvan.apple.com/";
  // Stop after an hour, to limit data and let the Fire Stick sleep as usual
  private static final long LONGEST = 60 * 60_000, PATIENCE = 30_000, FADE = 1200;

  private final Activity act;
  private final Store store;
  private final ViewGroup root;
  private final Runnable ended;           // it stopped by itself
  private final Handler main = new Handler(Looper.getMainLooper());

  private List<String[]> list;            // name, HEVC file, H.264 file
  private int at, failures;
  private boolean on, plain;              // plain: this player can't manage HEVC, so use H.264
  private long until;
  private MediaPlayer player;
  private boolean ready, playing;
  private FrameLayout layer;
  private SurfaceHolder surface;
  private View shade;
  private TextView words;

  private final Runnable tooSlow = () -> failed("took too long");
  private final Runnable finish = this::fadeOut;

  Saver(Activity act, Store store, ViewGroup root, Runnable ended) { this.act = act; this.store = store; this.root = root; this.ended = ended; }

  /** Whether it covers the screen. Before that, the remote still belongs to the home screen. */
  boolean showing() { return layer != null; }

  void start() {
    if (on) return;
    list = new ArrayList<>();
    try {
      JSONArray all = new JSONArray(new String(Store.read(act.getAssets().open("screensavers.json")), "UTF-8"));
      for (int i = 0; i < all.length(); i++) list.add(new String[] {all.getJSONArray(i).getString(0), all.getJSONArray(i).getString(1), all.getJSONArray(i).getString(2)});
    } catch (IOException | JSONException e) { Log.w(Store.TAG, "No screensaver list in this build: " + e); }
    if (list.isEmpty()) { ended.run(); return; }
    Collections.shuffle(list);
    on = true; at = failures = 0;
    until = SystemClock.elapsedRealtime() + LONGEST;
    prepare();
  }

  void stop() {
    if (!on) return;
    on = false;
    drop();
    if (layer != null) root.removeView(layer);
    layer = null; surface = null; shade = null; words = null; list = null;
  }

  private void giveUp() { stop(); ended.run(); }

  // ---- One video at a time ----

  private void prepare() {
    ready = playing = false;
    final MediaPlayer p = player = new MediaPlayer();
    p.setOnPreparedListener(x -> { if (x == player) { ready = true; if (layer == null) cover(); play(); } });
    p.setOnErrorListener((x, what, extra) -> { if (x == player) failed("error " + what + ", " + extra); return true; });
    p.setOnCompletionListener(x -> { if (x == player) next(); });
    p.setOnInfoListener((x, what, extra) -> {
      if (x == player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) reveal();
      return false;
    });
    main.postDelayed(tooSlow, PATIENCE);
    try {
      p.setDataSource(act.getApplicationContext(), Uri.parse(BASE + list.get(at)[plain ? 2 : 1]));
      p.prepareAsync();
    } catch (IOException | IllegalStateException e) { main.post(() -> { if (p == player) failed(e.getClass().getSimpleName()); }); }
  }

  private void play() {
    if (!ready || surface == null || playing) return;
    playing = true;
    try {
      player.setDisplay(surface);
      player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
      player.start();
    } catch (IllegalStateException e) { failed("couldn't start"); }
  }

  /** The first frame is up, so uncover it. */
  private void reveal() {
    main.removeCallbacks(tooSlow);
    failures = 0;
    shade.animate().alpha(0).setDuration(FADE);
    label();
    int length = player.getDuration();
    if (length > 4 * FADE) main.postDelayed(finish, length - FADE - 300);
  }

  private void fadeOut() { if (shade != null) shade.animate().alpha(1).setDuration(FADE); }

  private void next() {
    drop();
    if (SystemClock.elapsedRealtime() > until) { giveUp(); return; }
    if (shade != null) { shade.animate().cancel(); shade.setAlpha(1); }
    at = (at + 1) % list.size();
    prepare();
  }

  private void failed(String why) {
    Log.w(Store.TAG, "Screensaver video " + why);
    if (++failures >= 4) { giveUp(); return; }
    if (failures == 2) plain = !plain;
    next();
  }

  private void drop() {
    main.removeCallbacks(tooSlow);
    main.removeCallbacks(finish);
    final MediaPlayer old = player;
    player = null;
    ready = playing = false;
    // Letting go of a stream can take a moment, and the remote shouldn't have to wait for it
    if (old != null) new Thread(old::release, "saver-release").start();
  }

  // ---- What covers the screen ----

  private void cover() {
    layer = new FrameLayout(act);
    layer.setBackgroundColor(0xFF000000);
    SurfaceView video = new SurfaceView(act);
    video.getHolder().addCallback(this);
    layer.addView(video);
    shade = new View(act);
    shade.setBackgroundColor(0xFF000000);
    layer.addView(shade);
    words = new TextView(act);
    words.setTextColor(0xE6FFFFFF);
    words.setTextSize(TypedValue.COMPLEX_UNIT_PX, root.getHeight() * 30 / 1080f);
    words.setTypeface(Old.weight(500));
    words.setShadowLayer(12, 0, 2, 0x99000000);
    int side = root.getWidth() * 96 / 1920;
    FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
    corner.setMargins(side, 0, side, root.getHeight() * 64 / 1080);
    layer.addView(words, corner);
    layer.setAlpha(0);
    root.addView(layer);
    layer.animate().alpha(1).setDuration(700);
  }

  /** The time and place, in a different corner for each video so nothing sits in one spot for long. */
  private void label() {
    minute();
    ((FrameLayout.LayoutParams) words.getLayoutParams()).gravity = Gravity.BOTTOM | (at % 2 == 0 ? Gravity.START : Gravity.END);
    words.requestLayout();
  }

  void minute() {
    if (words != null) words.setText(new SimpleDateFormat(store.h24 ? "HH:mm" : "h:mm", Locale.US).format(new Date()) + "   " + list.get(at)[0]);
  }

  @Override public void surfaceCreated(SurfaceHolder h) { surface = h; if (player != null) play(); }
  @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int ht) { }
  @Override public void surfaceDestroyed(SurfaceHolder h) { surface = null; if (on && playing) stop(); }
}
