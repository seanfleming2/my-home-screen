package local.firestick.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.List;

/**
 * Notices which live channel YouTube TV is playing, so channels changed in there count as recent too. Other apps are ignored, and nothing
 * leaves the stick. Works while our app is still in memory behind YouTube TV. Off unless notification access was given.
 */
final class Watching {
  private static final long SETTLE = 30_000;      // flipping past a channel doesn't count
  interface Heard { void on(String channel, String title, boolean settled); }

  private final Context ctx;
  private final String pkg;
  private final Heard heard;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final MediaSessionManager sessions;
  private final ComponentName us;
  private MediaController tv;
  private String channel, title;
  private boolean on;

  Watching(Context ctx, String pkg, Heard heard) {
    this.ctx = ctx; this.pkg = pkg; this.heard = heard;
    sessions = ctx.getSystemService(MediaSessionManager.class);
    us = new ComponentName(ctx, AccessService.class);
  }

  static boolean allowed(Context ctx) {
    return Old.listens(ctx, new ComponentName(ctx, AccessService.class));
  }

  void start() {
    if (on || !allowed(ctx)) return;
    try {
      sessions.addOnActiveSessionsChangedListener(changed, us, main);
      on = true;
      find(sessions.getActiveSessions(us));
    } catch (SecurityException e) { Log.w(Store.TAG, "Can't see what's playing"); }
  }

  void stop() {
    if (!on) return;
    on = false;
    sessions.removeOnActiveSessionsChangedListener(changed);
    find(null);
  }

  private final MediaSessionManager.OnActiveSessionsChangedListener changed = this::find;

  private void find(List<MediaController> all) {
    MediaController now = null;
    if (all != null) for (MediaController c : all) if (now == null && pkg.equals(c.getPackageName())) now = c;
    if (now != null && tv != null && now.getSessionToken().equals(tv.getSessionToken())) return;
    if (tv != null) tv.unregisterCallback(playing);
    tv = now;
    if (tv != null) tv.registerCallback(playing, main);
    read(tv == null ? null : tv.getMetadata());
  }

  private final MediaController.Callback playing = new MediaController.Callback() {
    @Override public void onMetadataChanged(MediaMetadata m) { read(m); }
    @Override public void onSessionDestroyed() { tv = null; read(null); }
  };

  private final Runnable settled = this::settle;
  private void settle() { heard.on(channel, title, true); }

  /** YouTube TV gives the program as the title and the channel under it. Both go empty when it's left. */
  private void read(MediaMetadata m) {
    MediaDescription d = m == null ? null : m.getDescription();
    String t = d == null || d.getTitle() == null ? "" : d.getTitle().toString().trim(), c = d == null || d.getSubtitle() == null ? "" : d.getSubtitle().toString().trim();
    if (t.isEmpty() || !Listings.names.contains(c)) {
      main.removeCallbacks(settled);
      if (channel != null) heard.on(channel, title, false);     // still what was on a moment ago
      channel = title = null;
      return;
    }
    if (c.equals(channel) && t.equals(title)) return;
    if (!c.equals(channel)) { main.removeCallbacks(settled); main.postDelayed(settled, SETTLE); }
    channel = c; title = t;
    heard.on(c, t, false);
  }
}
