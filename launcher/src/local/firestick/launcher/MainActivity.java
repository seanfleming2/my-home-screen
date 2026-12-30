package local.firestick.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.FrameLayout;
import java.util.List;

public class MainActivity extends Activity {
  private static final int ASK_LISTINGS = 1;
  private static final long LISTINGS_EVERY = 5 * 60 * 1000;
  private Store store;
  private HomeView view;
  Saver saver;
  private boolean started;
  private boolean resumed, swallow;    // swallow: the press that ended the screensaver does nothing else
  private final Runnable idle = () -> saver.start();
  private final Handler main = new Handler(Looper.getMainLooper());
  private long listingsAt, pressedAt;
  private Daily daily;
  private Guide guide;
  private Watching watching;
  private Plays plays;
  // Starts a few seconds in, so opening an app right away isn't slowed down
  private final Runnable look = new Runnable() {
    @Override public void run() { daily.check(); main.postDelayed(this, 10 * 60_000); }
  };

  // After a restart the clock is corrected a few seconds in. Everything that goes by the time then starts over
  private long zero = System.currentTimeMillis() - SystemClock.elapsedRealtime();
  private final android.content.BroadcastReceiver clock = new android.content.BroadcastReceiver() {
    @Override public void onReceive(android.content.Context c, Intent i) {
      long was = zero;
      zero = System.currentTimeMillis() - SystemClock.elapsedRealtime();
      if (Math.abs(zero - was) < 2 * 60_000) return;
      Log.i(Store.TAG, "The clock moved by " + (zero - was) / 60_000 + " minutes");
      guide.clockMoved();
      daily.clockMoved();
      listingsAt = 0;
      main.removeCallbacks(minute);
      if (resumed) minute.run();
    }
  };

  private final Runnable minute = new Runnable() {
    @Override public void run() {
      view.minute();
      saver.minute();
      // New shows wait until nobody has pressed anything for a minute, so rows never change under someone's thumb
      if (daily.ready && view.resting() && SystemClock.uptimeMillis() - pressedAt > 60_000) reload();
      readListings();
      main.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 20);
    }
  };

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    Speed.begin(this);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    store = new Store(this);
    view = new HomeView(this, store);
    FrameLayout root = new FrameLayout(this);
    root.addView(view);
    saver = new Saver(this, store, root, () -> stayOn(false));
    setContentView(root);
    getWindow().setBackgroundDrawable(null);     // the home screen covers all of it, so painting this too is wasted work
    view.requestFocus();
    daily = new Daily(store, view.search.titles, view.pictures);
    guide = new Guide(getFilesDir(), store.prefs, view.search.titles, view.pictures);
    registerReceiver(clock, new android.content.IntentFilter(Intent.ACTION_TIME_CHANGED));
    watching = new Watching(getApplicationContext(), "com.amazon.firetv.youtube.tv", (channel, title, settled) -> {
      guide.saw(channel, title);
      if (settled) store.tuned(channel);
      // Behind YouTube TV there's no hurry, so the row is only sorted once a channel counts, and again on the way back
      if (settled || resumed) sortListings(); else listingsAt = 0;
    });
    plays = new Plays(getApplicationContext(), store, this::played, (app, names) -> view.search.titles.name(app.id, names, found -> {
      // Peacock's names can be of an episode or a game, so only ones TMDB knows go in. The others name the show itself
      if (found != null) fetched(app, found);
      else if (!app.id.equals("peacock")) { Show s = new Show(names.get(0)); s.face = s.title; played(app, s); }
    }));
  }

  @Override protected void onStart() {
    super.onStart();
    plays.end();       // before the apps are read again
    Speed.visit(!started);
    view.time(started ? SystemClock.uptimeMillis() : android.os.Process.getStartUptimeMillis());
    // Coming back, last time's rows show at once, and any change to the installed apps follows a moment later
    if (!started) { refresh(); view.want(); } else if (daily.ready) reload(); else main.postDelayed(again, 400);
    started = true;
    watch();
    view.arrived();
  }

  private final Runnable again = this::reload;
  @Override protected void onStop() { plays.begin(); main.removeCallbacks(again); Speed.end(); super.onStop(); }

  /** Apps may have been added or removed while another app was in front, and there may be new shows. */
  private void reload() {
    main.removeCallbacks(again);
    daily.ready = false;
    view.dropUndo();
    List<Show> live = live();
    store.findApps();
    App tv = store.app("yttv");
    if (tv != null && live != null) tv.shows = live;
    readListings();     // puts back the card that asks for the listings, before anything is drawn without it
    refresh();
  }
  private void refresh() { view.rebuild(); }

  /** Ours is the screen in front. HomeService asks. */
  static volatile boolean front, seen;      // seen: it has been in front since the app started

  @Override protected void onResume() { super.onResume(); resumed = front = seen = true; onUserInteraction(); minute.run(); main.postDelayed(look, 6000); }
  @Override protected void onPause() {
    resumed = front = false;
    main.removeCallbacks(minute);
    main.removeCallbacks(look);
    main.removeCallbacks(idle);
    saver.stop();
    super.onPause();
  }

  /** Every press starts the wait for the screensaver again. Fire TV's own is held off meanwhile, or it could cut in first. */
  @Override public void onUserInteraction() {
    pressedAt = SystemClock.uptimeMillis();
    main.removeCallbacks(idle);
    boolean wait = resumed && store.saver;
    stayOn(wait);
    if (wait) main.postDelayed(idle, store.saverAfter * 60_000L);
  }

  private void stayOn(boolean on) {
    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  @Override public boolean dispatchKeyEvent(KeyEvent e) {
    int k = e.getKeyCode();
    if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e);
    if (e.getAction() == KeyEvent.ACTION_DOWN) {
      // One still loading is called off too, without using up the press
      if (saver.showing()) swallow = true;
      if (e.getRepeatCount() == 0) { if (!swallow) Speed.pressed(e.getEventTime(), view.where()); saver.stop(); }
    }
    if (!swallow) return super.dispatchKeyEvent(e);
    if (e.getAction() == KeyEvent.ACTION_UP) swallow = false;
    onUserInteraction();
    return true;
  }

  /** Follows the setting, and notification access given since last time. */
  void watch() { if (store.watching) watching.start(); else watching.stop(); }

  @Override protected void onDestroy() { unregisterReceiver(clock); watching.stop(); plays.stop(); view.sounds.release(); super.onDestroy(); }

  @Override public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    Speed.memory(level);
    if (level >= TRIM_MEMORY_BACKGROUND) { view.want(); view.pictures.trim(level >= TRIM_MEMORY_COMPLETE); }
  }

  /** The Home button brings us back to the top. */
  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); saver.stop(); view.goHome(); }

  private List<Show> live() {
    App tv = store.app("yttv");
    return tv == null || tv.shows.isEmpty() || tv.shows.get(0).ask ? null : tv.shows;
  }

  void forgetLive() { guide.forget(); sortListings(); }

  /** After a change to what belongs in the row. */
  void sortListings() { listingsAt = 0; readListings(); }

  private void readListings() {
    App tv = store.app("yttv");
    if (tv == null) return;
    if (!Listings.allowed(this)) {
      if (tv.shows.isEmpty()) {
        Show ask = new Show("Needs your OK");
        ask.face = "See what\u2019s on now";
        ask.ask = true;
        tv.shows.add(ask);
        view.rebuild();
      }
      return;
    }
    long now = SystemClock.elapsedRealtime();
    boolean over = false;       // something in the row has ended
    for (Show s : tv.shows) over |= s.until != 0 && s.until <= System.currentTimeMillis();
    if (listingsAt != 0 && now - listingsAt < LISTINGS_EVERY && !over) return;
    listingsAt = now;
    java.util.Set<String> hidden = new java.util.HashSet<>(store.hidden);
    new Thread(() -> {
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
      List<Show> on = Listings.now(getApplicationContext(), tv.pkg, guide, store.channels, hidden);
      showLive(on);
      // The row shows at once with what's already known, and again if the guide had to look something up
      java.util.Set<String> channels = new java.util.HashSet<>();
      for (Show s : on) channels.add(s.channel);
      if (guide.update(channels)) showLive(Listings.now(getApplicationContext(), tv.pkg, guide, store.channels, hidden));
    }, "listings").start();
  }
  private void showLive(List<Show> on) {
    if (on.isEmpty()) return;     // YouTube TV may be rewriting its list, so keep what's there
    main.post(() -> { App a = store.app("yttv"); if (a != null) { a.shows = on; view.rebuild(); } }); }

  @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
    if (code != ASK_LISTINGS) return;
    if (Listings.allowed(this)) { App tv = store.app("yttv"); if (tv != null) tv.shows.clear(); listingsAt = 0; readListings(); }
    else view.say("YouTube TV\u2019s listings stay off");
  }

  void open(App app, Show show) {
    if (show != null && show.ask) { requestPermissions(new String[] {Listings.PERMISSION}, ASK_LISTINGS); return; }
    boolean live = show != null && show.channel != null;
    String link = show == null ? null : show.link;
    // Prime Video has no page link for most titles, but it will open its own search
    if (link == null && show != null && app.id.equals("prime")) link = "https://app.primevideo.com/search?phrase=" + Uri.encode(show.title);
    // YouTube has no page links either
    if (link == null && show != null && app.id.equals("youtube") && start(youTube(app, show.title))) { plays.opened(app, show); return; }
    if (link != null) {
      Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setPackage(app.pkg);
      // Netflix only goes to the show when it's told a TV home screen sent it, and when it starts afresh rather than from where it was
      if (app.id.equals("netflix")) i.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).putExtra("source", "30").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
      if (start(i)) { if (live) tuned(show); else plays.opened(app, show); return; }
    }
    if (live && start(new Intent(Intent.ACTION_VIEW, Uri.parse(show.tune)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) { tuned(show); return; }
    if (app.id.equals("store")) HomeService.visit();
    Intent i = store.openIntent(app.pkg);
    if (i != null && start(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
      if (show != null && !live) plays.opened(app, show);
    } else view.say("Couldn\u2019t open " + app.name);
  }

  /** YouTube's own results for a title, as there's no source for its page. */
  private static Intent youTube(App app, String query) {
    return new Intent(Intent.ACTION_VIEW, Uri.parse("youtube://search?query=" + Uri.encode(query))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setPackage(app.pkg);
  }

  /** Saves the picture first, so the card never shows up without it. */
  private void fetched(App app, Show show) {
    new Thread(() -> {
      if (show.img != null) try { view.pictures.keep(show.img); } catch (java.io.IOException e) { /* the card tries again when it's drawn */ }
      main.post(() -> played(app, show));
    }, "watched").start();
  }

  /** It was really watched, so it goes first in Recently watched. */
  private void played(App was, Show show) {
    App app = store.app(was.id);       // the apps may have been read again since
    if (app == null) return;
    store.opened(app, show);
    view.opened();
  }

  private void tuned(Show show) { store.tuned(show.channel); sortListings(); }

  void openSettings() { HomeService.letThrough(); if (!start(new Intent(Settings.ACTION_SETTINGS))) view.say("Couldn\u2019t open settings"); }

  void openAmazonHome() {
    HomeService.visit();
    start(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  }

  private boolean start(Intent i) {
    try { startActivity(i); return true; }
    catch (ActivityNotFoundException | SecurityException e) { Log.w(Store.TAG, "Couldn't open " + i.getPackage() + ": " + e.getClass().getSimpleName()); return false; }
  }

  private static boolean isOk(int k) { return k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER; }

  @Override public boolean onKeyDown(int k, KeyEvent e) {
    switch (k) {
      // In the side panel these change a setting, so holding one shouldn't race through the choices
      case KeyEvent.KEYCODE_DPAD_LEFT: if (e.getRepeatCount() == 0 || view.free()) view.move(-1, 0); return true;
      case KeyEvent.KEYCODE_DPAD_RIGHT: if (e.getRepeatCount() == 0 || view.free()) view.move(1, 0); return true;
      case KeyEvent.KEYCODE_DPAD_UP: view.move(0, -1); return true;
      case KeyEvent.KEYCODE_DPAD_DOWN: view.move(0, 1); return true;
      case KeyEvent.KEYCODE_MENU: if (e.getRepeatCount() == 0) view.menu(); return true;
      case KeyEvent.KEYCODE_BACK: if (e.getRepeatCount() == 0) view.back(); return true;
      default:
        if (isOk(k)) { if (e.getRepeatCount() == 0) { e.startTracking(); done = view.press(); } return true; }
        if (k == KeyEvent.KEYCODE_DEL) return view.search.typed("\b") || super.onKeyDown(k, e);
        int letter = e.isCtrlPressed() || e.isMetaPressed() ? 0 : e.getUnicodeChar();
        if ((letter == ' ' || Character.isLetterOrDigit(letter)) && view.search.typed(new String(Character.toChars(letter)))) return true;
        return super.onKeyDown(k, e);
    }
  }

  // This press of OK did its job as it went down, so holding it or letting go does nothing more
  private boolean done;

  @Override public boolean onKeyLongPress(int k, KeyEvent e) {
    if (isOk(k)) return done || view.hold();
    return super.onKeyLongPress(k, e);
  }

  @Override public boolean onKeyUp(int k, KeyEvent e) {
    boolean real = e.isTracking() && !e.isCanceled() && (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) == 0;
    if (isOk(k)) { view.release(real && !done); done = false; return true; }
    if (k == KeyEvent.KEYCODE_BACK) return true;
    return super.onKeyUp(k, e);
  }
}
