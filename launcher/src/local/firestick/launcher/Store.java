package local.firestick.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The apps, their shows, and the person's choices. */
final class Store {
  static final String TAG = "MyHome";
  private static final int WHITE = 0xFFFFFFFF, MAX_RECENT = 12;
  private static final String ROWS = "yttv,netflix,peacock,max,disney,appletv,prime,paramount";

  final Context ctx;
  final SharedPreferences prefs;
  final List<App> apps = new ArrayList<>();
  String updated = "";

  /** Whether a blur of the selected show's artwork sits behind the rows, or a plain color. */
  boolean frosted;
  static final int AUTO = 0, LIGHT = 1, DARK = 2;
  int sound;                  // which of Sounds.STYLES, or Sounds.OFF
  boolean saver;
  int saverAfter;             // minutes
  boolean dark, h24;          // dark is what to show right now, see light()
  int mode;
  private boolean flipDark;   // a change made with the top button, which lasts until the next sunrise or sunset
  private long flipUntil;
  List<String> rows;
  List<String> order;         // apps in the order chosen for More apps, empty until one is moved
  List<String> bar;           // the same for the slim row of apps at the top
  int hints;                  // how often the hint about holding OK has been shown
  Set<String> hidden;
  final List<Recent> recents = new ArrayList<>();
  boolean watching;      // count channels watched inside YouTube TV
  List<String> channels;      // live channels opened from here, last one first

  static final class Recent {
    final App app; final Show show;
    Recent(App app, Show show) { this.app = app; this.show = show; }
  }

  // The stick has no clock of its own while it's off. For its first seconds after a restart it's weeks behind, until it asks the internet
  private static volatile long installed;
  /** False while the clock is plainly wrong, as it's earlier than when this build was installed. */
  static boolean clockSet() { return System.currentTimeMillis() >= installed; }

  Store(Context ctx) {
    try { installed = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).lastUpdateTime; } catch (android.content.pm.PackageManager.NameNotFoundException e) { /* it's this app */ }
    this.ctx = ctx;
    prefs = ctx.getSharedPreferences("choices", Context.MODE_PRIVATE);
    mode = prefs.getInt("mode", AUTO);
    flipDark = prefs.getBoolean("flipDark", false);
    flipUntil = prefs.getLong("flipUntil", 0);
    light();
    frosted = prefs.getBoolean("frosted", true);
    h24 = prefs.getBoolean("h24", false);
    sound = Math.max(0, Math.min(Sounds.OFF, prefs.getInt("sound", 0)));
    saver = prefs.getBoolean("saver", true);
    saverAfter = Math.max(1, prefs.getInt("saverAfter", 5));
    rows = split(prefs.getString("rows", ROWS));
    order = split(prefs.getString("order", ""));
    bar = split(prefs.getString("bar", ""));
    hints = prefs.getInt("hints", 0);
    watching = prefs.getBoolean("watching", true);
    channels = lines(prefs.getString("channels", ""));
    hidden = new HashSet<>(prefs.getStringSet("hidden", new HashSet<>()));
    findApps();
  }

  private static List<String> split(String s) {
    return new ArrayList<>(s.isEmpty() ? new ArrayList<>() : Arrays.asList(s.split(",")));
  }

  /** Works out whether it should be dark now. */
  void light() {
    long now = System.currentTimeMillis();
    dark = mode != AUTO ? mode == DARK : now < flipUntil ? flipDark : Sun.night(now);
  }

  void setMode(int m) { mode = m; flipUntil = 0; }

  /** Switches for now. In Automatic, the next sunrise or sunset takes over again. */
  void flip() {
    if (mode == AUTO) { flipDark = !dark; flipUntil = Sun.nextChange(System.currentTimeMillis()); }
    else mode = dark ? LIGHT : DARK;
    save();
  }

  void save() {
    hidden.removeAll(rows);      // an app with a row is wanted, so it isn't hidden if the row goes later
    prefs.edit().putInt("mode", mode).putBoolean("flipDark", flipDark).putLong("flipUntil", flipUntil).putBoolean("frosted", frosted).putBoolean("h24", h24).putInt("sound", sound).putBoolean("saver", saver).putInt("saverAfter", saverAfter)
        .putString("rows", android.text.TextUtils.join(",", rows)).putString("order", android.text.TextUtils.join(",", order)).putString("bar", android.text.TextUtils.join(",", bar)).putInt("hints", hints).putBoolean("watching", watching).putStringSet("hidden", new HashSet<>(hidden)).apply();
  }

  void reset() {
    mode = AUTO;
    flipUntil = 0;
    h24 = false;
    frosted = true;
    rows = split(ROWS);
    order.clear();
    bar.clear();
    hidden.clear();
    save();
  }

  App app(String id) {
    for (App a : apps) if (a.id.equals(id)) return a;
    return null;
  }

  /** Every app in the order for More apps. Ones installed since the last move go at the end. */
  List<App> ordered() { return ordered(order); }

  /** Every app in the order for the slim row at the top. */
  List<App> bar() { return ordered(bar); }

  private List<App> ordered(List<String> order) {
    List<App> list = new ArrayList<>();
    for (String id : order) if (app(id) != null) list.add(app(id));
    for (App a : apps) if (!list.contains(a)) list.add(a);
    return list;
  }

  /** Swaps two apps in the slim row or in More apps. Apps that have been removed keep their place in case they come back. */
  void swap(boolean top, App a, App b) {
    List<String> order = top ? bar : this.order;
    for (App x : ordered(order)) if (!order.contains(x.id)) order.add(x.id);
    Collections.swap(order, order.indexOf(a.id), order.indexOf(b.id));
    save();
  }

  /** Lists what is installed. Known apps come first, in a fixed order, then everything else by name. */
  void findApps() {
    apps.clear();
    row("yttv", "YouTube TV", "com.amazon.firetv.youtube.tv", 0xFFF1F2F3, 0xFFD3180F);
    row("netflix", "Netflix", "com.netflix.ninja", 0xFFB20A12, WHITE);
    row("peacock", "Peacock", "com.peacock.peacockfiretv", 0xFFF2C230, 0xFF201A05);
    row("max", "HBO Max", "com.hbo.hbonow", 0xFF16181D, WHITE);
    row("disney", "Disney+", "com.disney.disneyplus", 0xFF123A7C, WHITE);
    row("appletv", "Apple TV", "com.apple.atve.amazon.appletv", 0xFFDFE1E4, 0xFF16181D);
    row("prime", "Prime Video", "com.amazon.firebat", 0xFF0F5FAE, WHITE);
    row("paramount", "Paramount+", "com.cbs.ott", 0xFF0A5BE0, WHITE);
    add("youtube", "YouTube", "com.amazon.firetv.youtube", 0xFFE62117, WHITE);
    add("spotify", "Spotify", "com.spotify.tv.android", 0xFF17803D, WHITE);
    add("espn", "ESPN", "com.espn.gtv", 0xFFC8102E, WHITE);
    add("store", "Appstore", "com.amazon.venezia", 0xFF2B6F8F, WHITE);

    PackageManager pm = ctx.getPackageManager();
    TreeMap<String, String> others = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    Set<String> known = new HashSet<>();
    for (App a : apps) known.add(a.pkg);
    known.add(ctx.getPackageName());
    // Some TV apps, such as Tubi, only register as ordinary apps, so look for both
    for (String kind : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER})
      for (ResolveInfo i : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(kind), 0)) {
        android.content.pm.ApplicationInfo a = i.activityInfo.applicationInfo;
        // None of the apps Amazon builds in, apart from Prime Video and Appstore above. One installed from the Appstore still shows
        boolean builtIn = (a.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
        if (builtIn && (a.packageName.startsWith("com.amazon.") || kind.equals(Intent.CATEGORY_LAUNCHER))) continue;
        if (known.add(a.packageName)) others.put(a.loadLabel(pm).toString(), a.packageName);
      }
    for (String name : others.keySet()) apps.add(new App(others.get(name), name, others.get(name), 0xFF33393D, WHITE));

    loadShows();
    loadRecents();
  }

  private void row(String id, String name, String pkg, int color, int ink) {
    add(id, name, pkg, color, ink);
    App a = app(id);
    if (a != null) a.canBeRow = true;
  }

  private void add(String id, String name, String pkg, int color, int ink) {
    if (openIntent(pkg) != null) apps.add(new App(id, name, pkg, color, ink));
  }

  Intent openIntent(String pkg) {
    PackageManager pm = ctx.getPackageManager();
    Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
    return i != null ? i : pm.getLaunchIntentForPackage(pkg);
  }

  JSONObject bundled(String name) throws IOException, JSONException { return new JSONObject(new String(read(ctx.getAssets().open(name)), "UTF-8")); }

  /** The newest shows: the ones that came with this build, or the last daily update if that's later. */
  JSONObject shows() throws IOException, JSONException {
    JSONObject data = bundled("shows.json");
    File saved = new File(ctx.getFilesDir(), "shows.json");
    if (saved.length() > 0) try {
      JSONObject later = new JSONObject(new String(read(new FileInputStream(saved)), "UTF-8"));
      if (later.getString("fetched").compareTo(data.optString("fetched")) > 0) data.put("fetched", later.getString("fetched")).put("apps", later.getJSONObject("apps"));
    } catch (IOException | JSONException e) { Log.w(TAG, "Couldn't read the last update, so using this build's shows"); }
    return data;
  }

  /** Written to one side first, so a power cut can't leave half a file. */
  void saveShows(JSONObject data) throws IOException {
    File part = new File(ctx.getFilesDir(), "shows.part");
    try (FileOutputStream out = new FileOutputStream(part)) { out.write(data.toString().getBytes("UTF-8")); out.getFD().sync(); }
    if (!part.renameTo(new File(ctx.getFilesDir(), "shows.json"))) throw new IOException("couldn't save");
  }

  private void loadShows() {
    try {
      JSONObject data = shows();
      updated = data.optString("fetched");
      JSONObject icons = data.optJSONObject("icons"), lists = data.getJSONObject("apps");
      for (App a : apps) {
        // TMDB's Paramount+ logo names one plan, so use the installed app's icon there
        if (icons != null && icons.has(a.id) && !a.id.equals("paramount")) a.icon = icons.getString(a.id);
        JSONArray list = lists.optJSONArray(a.id);
        for (int i = 0; list != null && i < list.length(); i++) a.shows.add(show(list.getJSONObject(i)));
      }
    } catch (IOException | JSONException e) { Log.w(TAG, "No show data in this build: " + e); }
  }

  private static Show show(JSONObject o) throws JSONException {
    Show s = new Show(o.getString("title"));
    s.img = o.optString("img", null);
    s.link = o.optString("link", null);
    s.face = o.optString("face", null);
    s.id = o.optString("id", null);
    return s;
  }

  private void loadRecents() {
    recents.clear();
    try {
      JSONArray list = new JSONArray(prefs.getString("recent", "[]"));
      for (int i = 0; i < list.length(); i++) {
        JSONObject o = list.getJSONObject(i);
        App a = app(o.getString("app"));
        if (a != null) recents.add(new Recent(a, show(o)));
      }
    } catch (JSONException e) { Log.w(TAG, "Couldn't read the recent list: " + e); }
  }

  /** Puts a show at the front of Recently watched, and keeps its picture in case a later build drops it. */
  void opened(App app, Show show) {
    forget(app, show);
    recents.add(0, new Recent(app, show));
    while (recents.size() > MAX_RECENT) recents.remove(recents.size() - 1);
    if (show.img != null) {
      File copy = new File(ctx.getFilesDir(), show.img);
      if (copy.length() == 0) try {
        // Read it first: once the copy exists, picture() would find that instead
        copy.delete();
        byte[] bytes = read(picture(show.img));
        try (FileOutputStream out = new FileOutputStream(copy)) { out.write(bytes); }
      } catch (IOException e) { copy.delete(); }
    }
    saveRecents();
    dropPictures();
  }

  /** Pictures downloaded for search. Android may clear this folder when space runs low. */
  File downloads() { return new File(ctx.getCacheDir(), "img"); }

  /** A show's picture, from this build, Recently watched, or an earlier download. */
  InputStream picture(String name) throws IOException {
    try { return ctx.getAssets().open("img/" + name); } catch (IOException e) { /* look further */ }
    File kept = new File(ctx.getFilesDir(), name);
    return new FileInputStream(kept.length() > 0 ? kept : new File(downloads(), name));
  }

  /** Its saved picture stays until the next show is opened, so this can be undone. */
  void forget(App app, Show show) {
    for (Iterator<Recent> i = recents.iterator(); i.hasNext(); ) {
      Recent r = i.next();
      if (r.app.id.equals(app.id) && r.show.title.equals(show.title)) i.remove();
    }
    saveRecents();
  }

  void remember(int at, App app, Show show) { recents.add(Math.min(at, recents.size()), new Recent(app, show)); saveRecents(); }

  void forgetAll() { recents.clear(); saveRecents(); dropPictures(); channels = new ArrayList<>(); prefs.edit().remove("channels").remove("seen").apply(); }

  /** Remembers a live channel, so its row can put it first. The list is replaced, not changed, because the listings are read on another thread. */
  void tuned(String channel) {
    List<String> now = new ArrayList<>(channels);
    now.remove(channel);
    now.add(0, channel);
    channels = now.size() > MAX_RECENT ? new ArrayList<>(now.subList(0, MAX_RECENT)) : now;
    prefs.edit().putString("channels", android.text.TextUtils.join("\n", channels)).apply();
  }
  private static List<String> lines(String s) { return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(s.split("\n"))); }

  private void saveRecents() {
    JSONArray list = new JSONArray();
    try {
      for (Recent r : recents) {
        list.put(new JSONObject().put("app", r.app.id).put("title", r.show.title).put("img", r.show.img).put("link", r.show.link).put("face", r.show.face).put("id", r.show.id));
      }
    } catch (JSONException e) { return; }
    prefs.edit().putString("recent", list.toString()).apply();
  }

  /** Deletes saved pictures that Recently watched no longer needs. */
  private void dropPictures() {
    Set<String> used = new HashSet<>();
    for (Recent r : recents) used.add(r.show.img);
    File[] files = ctx.getFilesDir().listFiles((dir, name) -> name.endsWith(".jpg") || name.endsWith(".png"));
    if (files != null) for (File f : files) if (!used.contains(f.getName())) f.delete();
  }

  static byte[] read(InputStream in) throws IOException {
    try (InputStream i = in) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[16384];
      for (int n; (n = i.read(buf)) > 0; ) out.write(buf, 0, n);
      return out.toByteArray();
    }
  }
}
