package local.firestick.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Decides what belongs in Recently watched, by what plays while another app is in front.
 * HBO Max, Disney+ and Peacock say what's playing, so whatever that is counts, even when it was started in there. Other apps say only that
 * something is playing, or nothing at all, so for those it's the show opened from here, after five minutes of playing, or five minutes in the app.
 * Off, or without notification access, it goes by the time in the app alone. Titles are looked up on TMDB for a picture. The list stays on the stick.
 */
final class Plays {
  interface Counted { void on(App app, Show show); }
  /** The app named something that wasn't opened from here. The names are the likeliest first. */
  interface Named { void on(App app, List<String> names); }

  private static final long EVERY = 20_000, SURE = 60_000, LONG = 5 * 60_000;
  private static final List<String> TITLED = java.util.Arrays.asList("max", "disney", "peacock");
  private static final Pattern PREVIEW = Pattern.compile("\\((official )?(trailer|teaser|preview|promo|clip)\\)\\s*$", Pattern.CASE_INSENSITIVE);

  private final Context ctx;
  private final Store store;
  private final Counted counted;
  private final Named named;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final MediaSessionManager sessions;
  private final PowerManager power;
  private final ComponentName us;

  private App app; private Show show;        // opened from here, and not counted yet
  private long spent;                        // how long that has played
  private boolean spoke;                     // its app has said something about playing, so time in the app alone no longer counts
  private String title = ""; private long titleFor; private boolean titleDone;     // the same for what an app names
  private long last;
  private boolean away;

  Plays(Context ctx, Store store, Counted counted, Named named) {
    this.ctx = ctx; this.store = store; this.counted = counted; this.named = named;
    sessions = ctx.getSystemService(MediaSessionManager.class);
    power = ctx.getSystemService(PowerManager.class);
    us = new ComponentName(ctx, AccessService.class);
  }

  /** A show was opened from here. */
  void opened(App a, Show s) { app = a; show = s; spent = 0; spoke = false; }

  /** Another app is in front now. */
  void begin() {
    if (away) return;
    away = true;
    title = ""; titleFor = 0; titleDone = false;
    last = SystemClock.uptimeMillis();
    main.postDelayed(tick, EVERY);
  }

  /** Ours is back in front. */
  void end() {
    if (!away) return;
    away = false;
    main.removeCallbacks(tick);
    look();
    app = null; show = null;
  }

  void stop() { away = false; main.removeCallbacks(tick); }

  private final Runnable tick = new Runnable() {
    @Override public void run() { look(); if (away) main.postDelayed(this, EVERY); }
  };

  private void look() {
    long now = SystemClock.uptimeMillis(), step = Math.min(now - last, 2 * EVERY);
    last = now;
    if (!power.isInteractive()) return;
    List<MediaController> all = new ArrayList<>();
    if (store.watching && Watching.allowed(ctx)) try { all = sessions.getActiveSessions(us); } catch (SecurityException e) { /* access was just taken away */ }

    boolean playing = false;
    for (MediaController c : all) {
      PlaybackState state = c.getPlaybackState();
      boolean on = state != null && state.getState() == PlaybackState.STATE_PLAYING;
      boolean ours = app != null && app.pkg.equals(c.getPackageName());
      if (ours && state != null) spoke = true;
      if (!on) continue;
      App a = titled(c.getPackageName());
      List<String> names = a == null ? new ArrayList<>() : names(c.getMetadata());
      if (!names.isEmpty()) { heard(a, names, c.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION), step); continue; }
      playing |= ours;
    }
    if (app == null || !playing && spoke) return;
    spent += step;
    if (spent >= LONG) { App a = app; Show s = show; app = null; show = null; counted.on(a, s); }
  }

  private App titled(String pkg) {
    for (String id : TITLED) { App a = store.app(id); if (a != null && a.pkg.equals(pkg)) return a; }
    return null;
  }

  /** HBO Max gives the episode with the show under it. Disney+ gives the show, and Peacock the movie. */
  private static List<String> names(MediaMetadata m) {
    List<String> out = new ArrayList<>();
    MediaDescription d = m == null ? null : m.getDescription();
    if (d == null) return out;
    for (CharSequence s : new CharSequence[] {d.getSubtitle(), d.getTitle()}) if (s != null && !s.toString().trim().isEmpty()) out.add(s.toString().trim());
    return out;
  }

  private void heard(App a, List<String> names, long length, long step) {
    String t = a.id + "\n" + names.get(0);
    if (!t.equals(title)) { title = t; titleFor = 0; titleDone = false; Log.i(Store.TAG, "Something new is playing in " + a.id + ", length " + length); }
    for (String n : names) if (PREVIEW.matcher(n).find()) return;
    if (length > 0 && length < LONG) return;       // a preview, too
    titleFor += step;
    if (titleDone || titleFor < (length > 0 ? SURE : LONG)) return;
    titleDone = true;
    Show s = known(a, names);
    if (a == app) { app = null; show = null; }
    if (s != null) counted.on(a, s); else named.on(a, names);
  }

  /** The same show as one opened from here, or already in a row, has its picture and link. */
  private Show known(App a, List<String> names) {
    for (String n : names) {
      String p = Titles.plain(n);
      if (a == app && Titles.plain(show.title).equals(p)) return show;
      for (Store.Recent r : store.recents) if (r.app == a && Titles.plain(r.show.title).equals(p)) return r.show;
      for (Show s : a.shows) if (Titles.plain(s.title).equals(p)) return s;
    }
    return null;
  }
}
