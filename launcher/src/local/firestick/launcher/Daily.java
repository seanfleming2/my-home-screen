package local.firestick.launcher;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Gets new shows for the rows once a day, so the launcher doesn't have to be rebuilt. It picks them the way scripts/fetch-shows.mjs
 * does, with the same services.json, one small request at a time on a low-priority thread that ends when it's done.
 * Anything that fails keeps what was there before.
 */
final class Daily {
  // A little under a day, so someone who watches at the same time every evening gets new shows each evening
  private static final long EVERY = 20 * 3600_000L, RETRY = 30 * 60_000L;
  private static final int TV = 7, MOVIES = 3;
  private static final Pattern RESOLD = Pattern.compile("channel|roku|store");   // the same service sold through another app
  private static final String SKIP_TV = "10763,10766,10767";                     // news, soaps, talk shows

  private final Store store;
  private final Titles titles;
  private final Pictures pictures;
  private final Handler main = new Handler(Looper.getMainLooper());
  private boolean busy;
  private long triedAt;
  boolean ready;             // new shows are saved and waiting for a quiet moment to appear

  Daily(Store store, Titles titles, Pictures pictures) { this.store = store; this.titles = titles; this.pictures = pictures; }

  void clockMoved() { if (!busy) triedAt = 0; }

  /** Starts an update when the shows are old enough. Cheap to call often. */
  void check() {
    if (!Store.clockSet()) return;
    long now = SystemClock.elapsedRealtime();
    if (busy || ready || !titles.live() || triedAt != 0 && now - triedAt < RETRY || !old(store.updated)) return;
    busy = true;
    triedAt = now;
    Set<String> mine = new HashSet<>();
    for (App a : store.apps) if (a.canBeRow) mine.add(a.id);
    new Thread(() -> {
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
      boolean ok = false;
      try { ok = update(mine); }
      catch (IOException | JSONException | RuntimeException e) { Speed.count("update failed"); Log.w(Store.TAG, "Shows weren't updated: " + e.getClass().getSimpleName()); }
      final boolean done = ok;
      main.post(() -> { busy = false; ready = done; });
    }, "daily").start();
  }

  /** A date in the future means the clock was wrong when it was written, so that counts as old too. */
  private static boolean old(String when) {
    try { long age = System.currentTimeMillis() - Old.time(when); return age < 0 || age > EVERY; }
    catch (IllegalArgumentException e) { return true; }
  }

  private boolean update(Set<String> mine) throws IOException, JSONException {
    long began = SystemClock.elapsedRealtime();
    JSONObject services = store.bundled("services.json"), before = store.shows().getJSONObject("apps"), apps = new JSONObject(before.toString());
    Map<String, List<String[]>> providers = new HashMap<>();
    for (String kind : new String[] {"tv", "movie"}) providers.put(kind, providers(kind));

    // What was already known about each show, so only new ones need looking up
    Map<String, JSONObject> known = new HashMap<>();
    Map<String, List<JSONObject>> need = new HashMap<>();       // Wikidata id to the shows waiting for its links
    int updated = 0, added = 0;
    for (java.util.Iterator<String> ids = services.keys(); ids.hasNext(); ) {
      String id = ids.next();
      if (!mine.contains(id)) continue;
      JSONArray was = before.optJSONArray(id), now = new JSONArray();
      known.clear();
      for (int i = 0; was != null && i < was.length(); i++) known.put(was.getJSONObject(i).optString("id"), was.getJSONObject(i));
      List<JSONObject> picked;
      try { picked = pick(services.getJSONObject(id), providers); }
      catch (IOException e) { continue; }
      for (JSONObject s : picked) {
        try { pictures.keep(s.getString("img")); } catch (IOException e) { continue; }
        JSONObject old = known.get(s.getString("id"));
        if (old == null) added++;
        if (old != null && old.has("link")) s.put("link", old.getString("link"));
        else if (old != null && old.has("asked")) s.put("asked", true);
        else if (Titles.canLink(id)) {
          String q = titles.wikidataId(s.getString("id"));
          if (q != null) need.computeIfAbsent(q, k -> new ArrayList<>()).add(s.put("app", id));
        }
        now.put(s);
      }
      if (now.length() == 0) continue;
      apps.put(id, now);
      updated++;
    }
    if (updated == 0) return false;
    if (!need.isEmpty()) try {
      Map<String, Map<String, String>> found = titles.links(need.keySet());
      for (Map.Entry<String, List<JSONObject>> e : need.entrySet()) for (JSONObject s : e.getValue()) {
        Map<String, String> links = found.get(e.getKey());
        Object app = s.remove("app");
        String link = links == null ? null : links.get(app);
        if (link == null) s.put("asked", true); else s.put("link", link);
      }
    } catch (IOException | JSONException e) { Log.w(Store.TAG, "No new direct links this time"); }

    store.saveShows(new JSONObject().put("fetched", Old.stamp()).put("apps", apps));
    Speed.add("daily update", SystemClock.elapsedRealtime() - began);
    Log.i(Store.TAG, "Updated " + updated + " apps with " + added + " new shows in " + (SystemClock.elapsedRealtime() - began) / 1000 + " s");
    return true;
  }

  // ---- Picking shows, as in fetch-shows.mjs ----

  /** Every service TMDB knows, as its id and its name with only letters and digits. */
  private List<String[]> providers(String kind) throws IOException, JSONException {
    JSONArray all = titles.tmdb("/watch/providers/" + kind, "watch_region", Titles.REGION).getJSONArray("results");
    List<String[]> out = new ArrayList<>();
    for (int i = 0; i < all.length(); i++) {
      String name = all.getJSONObject(i).getString("provider_name").toLowerCase(Locale.ROOT).replace("+", "plus").replaceAll("[^a-z0-9]", "");
      if (!RESOLD.matcher(name).find()) out.add(new String[] {String.valueOf(all.getJSONObject(i).getInt("provider_id")), name});
    }
    return out;
  }

  /** The ids of a service's plans. The first pattern that finds anything wins. */
  private static String ids(JSONArray patterns, List<String[]> providers) throws JSONException {
    for (int i = 0; i < patterns.length(); i++) {
      Pattern p = Pattern.compile(patterns.getString(i));
      List<String> hits = new ArrayList<>();
      for (String[] one : providers) if (p.matcher(one[1]).find()) hits.add(one[0]);
      if (!hits.isEmpty()) return android.text.TextUtils.join("|", hits);
    }
    return "";
  }

  /** Two series, then a movie, and so on. */
  private List<JSONObject> pick(JSONObject service, Map<String, List<String[]>> providers) throws IOException, JSONException {
    JSONArray names = service.getJSONArray("names");
    List<JSONObject> tv = featured("tv", ids(names, providers.get("tv")), TV, "with_networks", service.getString("network"), "air_date.gte", monthsAgo(18), "air_date.lte", monthsAgo(0));
    List<JSONObject> movies = featured("movie", ids(names, providers.get("movie")), MOVIES, "primary_release_date.gte", monthsAgo(24), "primary_release_date.lte", monthsAgo(0));
    List<JSONObject> mix = new ArrayList<>();
    while (!tv.isEmpty() || !movies.isEmpty()) {
      for (int i = 0; i < 2 && !tv.isEmpty(); i++) mix.add(tv.remove(0));
      if (!movies.isEmpty()) mix.add(movies.remove(0));
    }
    return mix;
  }

  /** Recent ones first, then whatever is popular to fill the row. Titles made in English come before any others, since TMDB's popularity is worldwide. */
  private List<JSONObject> featured(String kind, String ids, int count, String... recent) throws IOException, JSONException {
    List<JSONObject> out = new ArrayList<>();
    if (ids.isEmpty()) return out;
    Set<String> seen = new HashSet<>();
    String[] english = java.util.Arrays.copyOf(recent, recent.length + 2);
    english[recent.length] = "with_original_language";
    english[recent.length + 1] = "en";
    discover(out, seen, count, kind, ids, "20", english);
    if (out.size() < count) discover(out, seen, count, kind, ids, "100", "with_original_language", "en");
    if (out.size() < count) discover(out, seen, count, kind, ids, "100");
    return out;
  }

  private void discover(List<JSONObject> out, Set<String> seen, int count, String kind, String ids, String votes, String... more) throws IOException, JSONException {
    List<String> ask = new ArrayList<>(java.util.Arrays.asList("with_watch_providers", ids, "watch_region", Titles.REGION, "with_watch_monetization_types", "flatrate|ads",
        "sort_by", "popularity.desc", "include_adult", "false", "language", "en-US", "vote_count.gte", votes));
    if (kind.equals("tv")) { ask.add("without_genres"); ask.add(SKIP_TV); }
    ask.addAll(java.util.Arrays.asList(more));
    JSONArray list = titles.tmdb("/discover/" + kind, ask.toArray(new String[0])).getJSONArray("results");
    for (int i = 0; i < list.length() && out.size() < count; i++) {
      JSONObject o = list.getJSONObject(i);
      String img = Titles.picture(o), id = kind + "-" + o.getInt("id"), name = Titles.text(o, kind.equals("tv") ? "name" : "title");
      if (img != null && !name.isEmpty() && seen.add(id)) out.add(new JSONObject().put("id", id).put("title", name).put("img", img));
    }
  }

  private static String monthsAgo(int n) { return Old.day(java.util.TimeZone.getDefault(), java.util.Calendar.MONTH, n); }
}
