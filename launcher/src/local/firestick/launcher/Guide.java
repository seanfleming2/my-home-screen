package local.firestick.launcher;

import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Calendar;
import java.util.TimeZone;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What's on now on the big US networks, from TVmaze (CC BY-SA, credited in About). YouTube TV shares only channel names, and Amazon keeps
 * its own guide to itself. TVmaze covers mostly network shows and cable news, so many channels have nothing here. Pictures come from TMDB, or TVmaze when TMDB has none.
 * Everything here is slow, so call it off the main thread.
 */
final class Guide {
  private static final long EVERY = 6 * 3600_000L, RETRY = 15 * 60_000L;
  private static final TimeZone EAST = TimeZone.getTimeZone("America/New_York");
  // TVmaze's network names whose channel is called something else, with letters and digits only. Add your local stations here, such as "wxyz.*|abc".
  private static final Map<String, Pattern> STATIONS = new TreeMap<>();
  static {
    String[] all = {"ABC", "abc", "CBS", "cbs", "NBC", "nbc", "FOX", "fox", "The CW", "(the)?cw.*", "PBS", "pbs", "Univision", "univision.*",
        "Telemundo", "telemundo.*", "Fox News Channel", "foxnews.*", "Investigation Discovery", "id|investigationdiscovery", "National Geographic", "natgeo|nationalgeographic.*", "CBS News", "cbsnews.*"};
    for (int i = 0; i < all.length; i += 2) STATIONS.put(all[i], Pattern.compile(all[i + 1]));
  }

  private final File file;
  private final Titles titles;
  private final Pictures pictures;
  private final Map<String, JSONObject> seen = new java.util.concurrent.ConcurrentHashMap<>();     // what YouTube TV itself said was on
  private JSONObject saved;       // at, day, slots: [network, title, start, end, show], images: {show: picture, or "" for none until the next listings}
  private volatile long triedAt;

  /** The clock was corrected, so what was fetched just before may be for the wrong day. */
  void clockMoved() { triedAt = 0; }

  private final android.content.SharedPreferences prefs;

  Guide(File dir, android.content.SharedPreferences prefs, Titles titles, Pictures pictures) {
    file = new File(dir, "guide.json"); this.prefs = prefs; this.titles = titles; this.pictures = pictures;
    try {
      JSONObject old = new JSONObject(prefs.getString("seen", "{}"));
      for (java.util.Iterator<String> i = old.keys(); i.hasNext(); ) { String channel = i.next(); if (old.getJSONObject(channel).optLong("end") > System.currentTimeMillis()) seen.put(channel, old.getJSONObject(channel)); }
    } catch (JSONException e) { /* it fills up again */ }
  }

  /** What's on a channel at a time, as title, end and picture, or null when TVmaze doesn't say. */
  synchronized JSONObject on(String channel, long t) {
    load();
    JSONObject best = null;
    JSONArray slots = saved.optJSONArray("slots");
    for (int i = 0; slots != null && i < slots.length(); i++) {
      JSONObject s = slots.optJSONObject(i);
      if (s.optLong("start") > t || s.optLong("end") <= t || !same(s.optString("network"), channel)) continue;
      if (best == null || s.optLong("start") > best.optLong("start")) best = s;
    }
    if (best != null) return best;
    JSONObject s = seen.get(channel);
    return s != null && s.optLong("start") <= t && s.optLong("end") > t ? s : null;
  }

  /** YouTube TV says this is on. It doesn't say until when, so it's trusted up to the next half hour. Never looked up online.
   *  Just after a half hour it may still give the program that ended, so for two minutes it isn't trusted at all. */
  void saw(String channel, String title) {
    long now = System.currentTimeMillis(), half = 30 * 60_000L;
    try { seen.put(channel, new JSONObject().put("title", title).put("start", now).put("end", ((now - 2 * 60_000L) / half + 1) * half).put("guess", true)); } catch (JSONException e) { /* can't happen */ }
    for (JSONObject s : seen.values()) if (s.optLong("end") <= now) seen.values().remove(s);
    prefs.edit().putString("seen", new JSONObject(seen).toString()).apply();
  }

  /** Clear Recently watched clears this too. */
  void forget() { seen.clear(); }

  /** The picture found for a show, or null. */
  synchronized String art(JSONObject slot) {
    JSONObject art = saved.optJSONObject("images");
    String img = art == null ? "" : art.optString(slot.optString("show"));
    return img.isEmpty() ? null : img;
  }

  /** Gets new listings when they're old, and pictures for whatever is on now. True when something changed. */
  synchronized boolean update(Set<String> channels) {
    if (!Store.clockSet()) return false;     // or it would replace today's listings with an old day's
    load();
    boolean changed = false;
    long now = System.currentTimeMillis(), age = now - saved.optLong("at");
    String today = Old.day(EAST, Calendar.DATE, 0);
    if ((age < 0 || age > EVERY || !today.equals(saved.optString("day"))) && (triedAt == 0 || SystemClock.elapsedRealtime() - triedAt > RETRY)) try {
      triedAt = SystemClock.elapsedRealtime();
      JSONArray slots = new JSONArray();
      add(slots, Old.day(EAST, Calendar.DATE, 1), now);      // for what runs past midnight
      add(slots, today, now);
      JSONObject old = saved.optJSONObject("images"), art = new JSONObject();
      for (int i = 0; old != null && i < slots.length(); i++) { String id = slots.getJSONObject(i).getString("show"); if (!old.optString(id).isEmpty()) art.put(id, old.getString(id)); }
      saved = new JSONObject().put("at", now).put("day", today).put("slots", slots).put("images", art);
      changed = true;
      Log.i(Store.TAG, "guide: " + slots.length() + " programs");
    } catch (IOException | JSONException | RuntimeException e) { Log.w(Store.TAG, "No new TV guide: " + e.getClass().getSimpleName()); }

    if (saved.has("slots") && !saved.has("images")) try { saved.put("images", new JSONObject()); } catch (JSONException e) { /* can't happen */ }
    Set<String> asked = new HashSet<>();
    if (titles.live()) for (String channel : channels) {
      JSONObject s = on(channel, now), art = saved.optJSONObject("images");
      if (s == null || s.optBoolean("guess") || art == null || (art.has(s.optString("show")) && !lost(art.optString(s.optString("show")))) || !asked.add(s.optString("show"))) continue;
      try { art.put(s.getString("show"), picture(s.optString("other"), s.getString("title"), s.getString("show"))); changed = true; }
      catch (IOException | JSONException e) { /* tried again next time */ }
    }
    if (changed) save();
    return changed;
  }

  private static void add(JSONArray slots, String day, long now) throws IOException, JSONException {
    JSONArray all = new JSONArray(Titles.fetch("https://api.tvmaze.com/schedule?country=US&date=" + day, null));
    for (int i = 0; i < all.length(); i++) try {
      JSONObject o = all.getJSONObject(i), show = o.getJSONObject("show"), net = show.optJSONObject("network"), ids = show.optJSONObject("externals");
      if (net == null) net = show.optJSONObject("webChannel");
      String title = Titles.text(show, "name"), stamp = Titles.text(o, "airstamp");
      if (net == null || title.isEmpty() || stamp.isEmpty()) continue;
      long start = Old.time(stamp), end = start + 60_000L * o.optInt("runtime", show.optInt("averageRuntime", 30));
      if (end <= now) continue;
      // TMDB finds a show by its number on IMDb or TheTVDB
      String imdb = ids == null ? "" : Titles.text(ids, "imdb"), tvdb = ids == null || ids.isNull("thetvdb") ? "" : String.valueOf(ids.optInt("thetvdb"));
      slots.put(new JSONObject().put("network", net.getString("name")).put("title", title).put("start", start).put("end", end).put("show", String.valueOf(show.getInt("id")))
          .put("other", imdb.matches("tt\\d+") ? imdb : tvdb));
    } catch (JSONException | IllegalArgumentException e) { /* one odd entry shouldn't cost the rest */ }
  }

  /** A picture from TVmaze that the stick has since cleared out. TMDB's download again by themselves. */
  private boolean lost(String img) { return img.startsWith("tvmaze-") && !pictures.has(img); }

  /** A wide picture, already downloaded, or "" when there is none. TMDB first, where many news and sports shows can only be found by name, then TVmaze. */
  private String picture(String other, String title, String show) throws IOException, JSONException {
    String img = null;
    if (!other.isEmpty()) {
      JSONArray hits = titles.tmdb("/find/" + other, "external_source", other.startsWith("tt") ? "imdb_id" : "tvdb_id").getJSONArray("tv_results");
      if (hits.length() > 0) img = Titles.picture(hits.getJSONObject(0));
    }
    if (img == null) {
      JSONArray hits = titles.tmdb("/search/tv", "query", title).getJSONArray("results");
      for (int i = 0; i < hits.length() && img == null; i++) {
        JSONObject h = hits.getJSONObject(i);
        if (plain(Titles.text(h, "name")).equals(plain(title)) && h.optString("origin_country").contains("US")) img = Titles.picture(h);
      }
    }
    if (img == null) {
      JSONArray all = new JSONArray(Titles.fetch("https://api.tvmaze.com/shows/" + show + "/images", null));
      for (int i = 0; i < all.length(); i++) {
        JSONObject o = all.getJSONObject(i);
        String url = o.getJSONObject("resolutions").getJSONObject("original").getString("url");
        if (!o.optString("type").equals("background") || !url.startsWith("https://static.tvmaze.com/")) continue;
        img = "tvmaze-" + o.getInt("id") + ".jpg";
        pictures.keep(img, url);
        return img;
      }
      return "";
    }
    pictures.keep(img);
    return img;
  }

  private static boolean same(String network, String channel) {
    Pattern p = STATIONS.get(network);
    return p != null ? p.matcher(plain(channel)).matches() : bare(network).equals(bare(channel));
  }
  static String plain(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }
  /** Discovery Channel and Discovery are the same channel. */
  private static String bare(String s) { return plain(s).replaceAll("(?<=.)(channel|network|tv)$", ""); }

  private void load() {
    if (saved != null) return;
    saved = new JSONObject();
    if (file.length() > 0) try { saved = new JSONObject(new String(Store.read(new FileInputStream(file)), "UTF-8")); }
    catch (IOException | JSONException e) { Log.w(Store.TAG, "Couldn't read the saved TV guide"); }
  }

  private void save() {
    File part = new File(file.getPath() + ".part");
    try (FileOutputStream out = new FileOutputStream(part)) { out.write(saved.toString().getBytes("UTF-8")); }
    catch (IOException e) { Log.w(Store.TAG, "Couldn't save the TV guide"); return; }
    part.renameTo(file);
  }
}
