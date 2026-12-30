package local.firestick.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Finds shows and movies, and works out which apps have them. Starts with the titles saved in this build, then asks TMDB.
 * Everything here is called on the main thread. Lookups run in the background and hand their results back to it.
 */
final class Titles {
  private static final String API = "https://api.themoviedb.org/3", WIKIDATA = "https://query.wikidata.org/sparql";
  static final String REGION = "US";
  private static final int KEEP = 300;

  // TMDB's service names for each app. scripts/fetch-details.mjs has the same lists, so change both.
  // Resold versions, such as "HBO Max Amazon Channel", are separate subscriptions and don't count.
  private static final Map<String, Pattern> INCLUDED = new LinkedHashMap<>(), FREE = new LinkedHashMap<>(), PAID = new LinkedHashMap<>();
  static {
    INCLUDED.put("netflix", Pattern.compile("Netflix( Standard with Ads)?"));
    INCLUDED.put("peacock", Pattern.compile("Peacock Premium( Plus)?"));
    INCLUDED.put("max", Pattern.compile("HBO Max"));
    INCLUDED.put("disney", Pattern.compile("Disney Plus|Hulu"));   // Hulu plays inside the Disney+ app. Take it out if your plan doesn't include it
    INCLUDED.put("appletv", Pattern.compile("Apple TV"));
    INCLUDED.put("prime", Pattern.compile("Amazon Prime Video( with Ads)?"));
    INCLUDED.put("paramount", Pattern.compile("Paramount Plus (Essential|Premium)"));
    INCLUDED.put("yttv", Pattern.compile("YouTube TV"));
    FREE.put("prime", Pattern.compile("Amazon Prime Video Free with Ads"));
    FREE.put("appletv", Pattern.compile("Apple TV"));
    FREE.put("youtube", Pattern.compile("YouTube( Free)?"));
    PAID.put("prime", Pattern.compile("Amazon Video"));
    PAID.put("appletv", Pattern.compile("Apple TV Store"));
    PAID.put("youtube", Pattern.compile("YouTube"));
  }
  private static final Pattern IGNORE = Pattern.compile(
      "channel|on demand|fubo|sling|philo|fxnow|^tbs$|^tnt$|^tru tv$|netflix|amazon|youtube premium|vix|roku|^nbc$|usa network|adult swim|fox one", Pattern.CASE_INSENSITIVE);

  // Any other streaming app on the stick is matched to TMDB's services by name, so a new one is covered as soon as it's installed.
  private static final Pattern RESOLD = Pattern.compile("(amazon|amzon|apple tv|roku premium) channel", Pattern.CASE_INSENSITIVE);

  /** A service's name with the parts that vary taken off, so "Tubi" is "Tubi TV" and "AMC+" is "AMC Plus". */
  static String service(String name) {
    String s = name.replaceAll("\\s*(:| - |\\||\u2013).*", "").toLowerCase(Locale.ROOT).replace("+", "plus").replaceAll("[^a-z0-9]", "").replaceAll("^the(?=.)", "");
    return s.replaceAll("(?<=.)(tv|video|app)$", "");
  }

  /** Where an app's own page for a title is recorded on Wikidata. Anyone can edit it, so ids that don't fit the form are dropped. */
  private static final class Link {
    final String app, prop, base; final Pattern form;
    Link(String app, String prop, String form, String base) { this.app = app; this.prop = prop; this.base = base; this.form = Pattern.compile(form); }
  }
  private static final String UUID = "[\\da-f]{8}(-[\\da-f]{4}){3}-[\\da-f]{12}";
  private static final Link[] LINKS = {
    new Link("netflix", "P1874", "\\d{6,9}", "https://www.netflix.com/title/"),
    new Link("max", "P8298", "(show|movie|mini-series|topical|standalone)/" + UUID, "https://play.hbomax.com/"),
    new Link("disney", "P13902", "entity-" + UUID, "https://www.disneyplus.com/browse/"),
    new Link("appletv", "P9751", "umc\\.cmc\\.[a-z\\d]{20,26}", "https://tv.apple.com/show/"),
    new Link("appletv", "P9586", "umc\\.cmc\\.[a-z\\d]{20,26}", "https://tv.apple.com/movie/"),
    new Link("prime", "P14462", "amzn1\\.dv\\.gti\\." + UUID, "https://app.primevideo.com/detail?gti="),
    new Link("prime", "P8055", "B[\\dA-Z]{9}", "https://app.primevideo.com/detail?asin="),
  };

  static boolean canLink(String app) { for (Link l : LINKS) if (l.app.equals(app)) return true; return false; }

  private final Context ctx;
  private final Runnable changed;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService pool = Executors.newFixedThreadPool(4), lookups = Executors.newFixedThreadPool(6);   // apart, so a search never waits behind them
  private static final int AT_ONCE = 10;
  private static final long SLOW = 1500;
  private final String key;                                          // null when this build has no TMDB key
  private final List<Title> saved = new ArrayList<>(), popular = new ArrayList<>();
  private boolean indexed;
  private final Map<String, Title> all = new LinkedHashMap<String, Title>(64, .75f, true) {
    @Override protected boolean removeEldestEntry(Map.Entry<String, Title> e) { return size() > KEEP; }
  };
  private final Set<String> failed = new HashSet<>(), fresh = new HashSet<>();

  private final Map<String, Long> busy = new HashMap<>();   // when each lookup under way began

  List<Title> results;             // what TMDB found for the latest search, or null while waiting
  boolean searching, trouble;      // trouble: the last search couldn't reach TMDB
  private volatile int turn;       // goes up with each search
  private Runnable next;

  Titles(Context ctx, Runnable changed) {
    this.ctx = ctx;
    this.changed = changed;
    String k = null;
    try { k = new String(Store.read(ctx.getAssets().open("tmdb.key")), "UTF-8").trim(); } catch (IOException e) { Log.i(Store.TAG, "No TMDB key in this build, so search covers saved shows only"); }
    key = k == null || k.isEmpty() ? null : k;
    pool.execute(() -> {
      List<Title> list = new ArrayList<>();
      try {
        JSONObject items = new JSONObject(new String(Store.read(ctx.getAssets().open("details.json")), "UTF-8")).getJSONObject("items");
        for (java.util.Iterator<String> i = items.keys(); i.hasNext(); ) { String id = i.next(); list.add(fromBuild(id, items.getJSONObject(id))); }
      } catch (IOException | JSONException e) { Log.w(Store.TAG, "No saved details in this build: " + e); }
      main.post(() -> { saved.addAll(list); for (Title t : list) if (!all.containsKey(t.id)) all.put(t.id, t); changed.run(); });
    });
  }

  boolean live() { return key != null; }

  /** The latest version of a title, which may have more filled in than the one passed. */
  Title latest(Title t) { Title n = all.get(t.id); return n == null ? t : n; }
  Title get(String id) {
    Title t = all.get(id);
    if (t == null) for (Title s : saved) if (s.id.equals(id)) return s;
    return t;
  }

  // ---- Searching ----

  static String plain(String s) {
    return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("[\\p{Mn}'\u2019.]", "").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
  }

  /** 0 when it's the whole name, 1 when the name starts with it, 2 when a later word does, 3 when it's inside a word, 4 for no match. */
  static int rank(String n, String q) {
    // "bear" should count as the start of The Bear
    int from = n.startsWith("the ") && !q.startsWith("the") ? 4 : 0;
    if (n.startsWith(q, from)) return n.length() == from + q.length() ? 0 : 1;
    int at = n.indexOf(q);
    if (at < 0) return 4;
    for (int i = at; i >= 0; i = n.indexOf(q, i + 1)) if (i > 0 && n.charAt(i - 1) == ' ') return 2;
    return q.length() > 2 ? 3 : 4;
  }

  /** The names of well-known titles, read the first time search opens. */
  void openIndex() {
    if (indexed) return;
    indexed = true;
    pool.execute(() -> {
      List<Title> list = new ArrayList<>();
      try {
        JSONArray a = new JSONArray(new String(Store.read(ctx.getAssets().open("popular.json")), "UTF-8"));
        for (int i = 0; i < a.length(); i++) {
          JSONArray o = a.getJSONArray(i);
          Title t = new Title(o.getString(0), o.getString(1));
          t.img = safe(o.getString(3));
          t.facts = (t.id.startsWith("tv") ? "Series" : "Movie") + (o.getString(2).isEmpty() ? "" : ", " + o.getString(2));
          t.plain();
          list.add(t);
        }
      } catch (IOException | JSONException e) { Log.w(Store.TAG, "No list of popular titles in this build: " + e); }
      main.post(() -> {
        Set<String> have = new HashSet<>();
        for (Title t : list) have.add(t.id);
        for (Title t : saved) if (!have.contains(t.id)) popular.add(t);
        popular.addAll(list);
        changed.run();
      });
    });
  }

  /**
   * Matches for what's typed, best first. Well-known titles come before TMDB's others when both match equally well.
   * An obscure title that's exactly what's typed waits behind them, or "sever" would show six shows called Sever before Severance.
   */
  List<Title> matches(String query) {
    String q = plain(query);
    int size = saved.size() + popular.size();
    if (q.equals(matchedFor) && results == matchedFrom && size == matchedSize) return matched;
    List<Title> out = new ArrayList<>();
    matchedFor = q; matchedFrom = results; matchedSize = size; matched = out;
    if (q.isEmpty()) return out;
    // A match inside a word is only worth showing when TMDB has nothing to add
    int most = results == null ? 3 : 2;
    List<List<Title>> known = new ArrayList<>(), found = new ArrayList<>();
    for (int i = 0; i <= 4; i++) { known.add(new ArrayList<>()); found.add(new ArrayList<>()); }
    for (Title t : popular.isEmpty() ? saved : popular) { int r = rank(t.plain(), q); if (r <= most) known.get(r).add(best(t)); }
    if (results != null) for (Title t : results) found.get(Math.max(rank(t.plain(), q), t.obscure ? 1 : 0)).add(best(t));
    for (int i = 0; i <= 4; i++) { out.addAll(known.get(i)); out.addAll(found.get(i)); }
    return out;
  }

  // The last answer, as it's asked for again each time a lookup comes back
  private String matchedFor; private List<Title> matchedFrom, matched; private int matchedSize;

  private Title best(Title t) { Title n = get(t.id); return n == null ? t : n; }

  /** Asks TMDB, once typing pauses. Results for anything but the latest search are thrown away. */
  void search(String query) {
    int mine = ++turn;
    main.removeCallbacks(next);
    results = null; trouble = false; failed.clear();
    String q = query.trim();
    searching = key != null && !plain(q).isEmpty();
    if (!searching) return;
    next = () -> pool.execute(() -> {
      List<Title> found = null;
      try {
        found = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JSONArray list = tmdb("/search/multi", "query", q, "include_adult", "false", "language", "en-US").getJSONArray("results");
        for (int i = 0; i < list.length(); i++) add(found, seen, list.getJSONObject(i));
        // Searching for a person brings up what they are known for
        for (int i = 0; i < list.length() && i < 3; i++) {
          JSONArray known = list.getJSONObject(i).optJSONArray("known_for");
          for (int j = 0; known != null && j < known.length(); j++) add(found, seen, known.getJSONObject(j));
        }
        // Ones without a picture go last. Otherwise TMDB's order stands.
        Collections.sort(found, (a, b) -> (a.img == null ? 1 : 0) - (b.img == null ? 1 : 0));
      } catch (IOException | JSONException e) { found = null; Log.w(Store.TAG, "Search failed: " + e.getClass().getSimpleName()); }
      final List<Title> got = found;
      main.post(() -> {
        if (mine != turn) return;
        searching = false; trouble = got == null; results = got;
        if (got != null) for (Title t : got) if (get(t.id) == null) all.put(t.id, t);
        changed.run();
      });
    });
    main.postDelayed(next, 350);
  }

  private static void add(List<Title> out, Set<String> seen, JSONObject o) {
    String kind = o.optString("media_type"), name = text(o, kind.equals("tv") ? "name" : "title");
    if (!(kind.equals("tv") || kind.equals("movie")) || name.isEmpty() || o.optBoolean("adult")) return;
    Title t = new Title(kind + "-" + o.optInt("id"), name);
    t.img = picture(o);
    String year = year(o);
    // Obscure entries with no picture and no date are nearly always clutter
    if (t.img == null && year.isEmpty() || !seen.add(t.id)) return;
    t.facts = (kind.equals("tv") ? "Series" : "Movie") + (year.isEmpty() ? "" : ", " + year);
    t.about = text(o, "overview");
    t.obscure = o.optInt("vote_count") < 100;
    out.add(t);
  }

  // ---- One title ----

  /** Looks up which services have a title, unless that's already known. */
  void want(Title t) { if (!latest(t).known) load(t.id, turn); }

  /** Still being looked up, or about to be. One that takes too long stops counting, so it can't hold up the rest. */
  boolean waiting(Title t) {
    if (t.known || failed(t.id) || trouble) return false;
    Long since = busy.get(t.id);
    return since == null || SystemClock.uptimeMillis() - since < SLOW;
  }
  boolean room() { return busy.size() < AT_ONCE; }

  /** Looks a title up again if it only came with this build, as services change what they carry. */
  void refresh(String id) { failed.remove(id); if (!fresh.contains(id)) load(id); else findLinks(latest(new Title(id, ""))); }

  boolean failed(String id) { return failed.contains(id) || key == null; }

  private void load(String id) { load(id, -1); }

  /** For a search result, "from" is the search that asked. If typing has moved on before the lookup starts, it's dropped, and the new search asks again if it needs it. */
  private void load(String id, int from) {
    if (key == null || failed.contains(id) || busy.containsKey(id)) return;
    busy.put(id, SystemClock.uptimeMillis());
    main.postDelayed(() -> { if (busy.containsKey(id)) changed.run(); }, SLOW + 50);
    lookups.execute(() -> {
      if (from >= 0 && from != turn) { main.post(() -> { busy.remove(id); changed.run(); }); return; }
      Title t = null;
      try {
        boolean tv = id.startsWith("tv-");
        t = fromTmdb(id, tmdb("/" + id.replace('-', '/'), "language", "en-US", "append_to_response", "watch/providers,external_ids," + (tv ? "content_ratings" : "release_dates")));
      } catch (IOException | JSONException e) { Log.w(Store.TAG, "Couldn't look up " + id + ": " + e.getClass().getSimpleName()); }
      final Title got = t;
      main.post(() -> {
        busy.remove(id);
        if (got == null) failed.add(id);
        else {
          Title old = get(id);
          if (old != null) { got.links = old.links; if (old.img != null) got.img = old.img; }
          all.put(id, got); fresh.add(id);
          if (id.equals(open)) findLinks(got);
        }
        changed.run();
      });
    });
  }

  /** The title whose page is open. Only that one gets its direct links looked up. */
  String open;
  private final Set<String> linked = new HashSet<>();

  private void findLinks(Title t) {
    if (t.wikidata == null || !linked.add(t.id)) return;
    pool.execute(() -> {
      Map<String, String> found = new HashMap<>();
      try { found = links(Collections.singleton(t.wikidata)).getOrDefault(t.wikidata, found); }
      catch (IOException | JSONException e) { Log.w(Store.TAG, "No direct links for " + t.id + ": " + e.getClass().getSimpleName()); }
      final Map<String, String> got = found;
      main.post(() -> { for (String app : got.keySet()) t.links.putIfAbsent(app, got.get(app)); });
    });
  }

  /** Looks up direct links for several Wikidata ids at once: the id, then the app, then the link. Not for the main thread. */
  Map<String, Map<String, String>> links(java.util.Collection<String> ids) throws IOException, JSONException {
    StringBuilder props = new StringBuilder(), items = new StringBuilder();
    for (Link l : LINKS) props.append("wdt:").append(l.prop).append(' ');
    for (String q : ids) items.append("wd:").append(q).append(' ');
    JSONArray rows = new JSONObject(fetch(WIKIDATA + "?format=json&query=" + enc("SELECT ?i ?p ?v WHERE { VALUES ?i {" + items + "} VALUES ?p {" + props + "} ?i ?p ?v }"), null))
        .getJSONObject("results").getJSONArray("bindings");
    Map<String, Map<String, String>> out = new HashMap<>();
    for (Link l : LINKS) for (int i = 0; i < rows.length(); i++) {
      JSONObject row = rows.getJSONObject(i);
      String v = row.getJSONObject("v").getString("value"), item = row.getJSONObject("i").getString("value");
      if (row.getJSONObject("p").getString("value").endsWith("/" + l.prop) && l.form.matcher(v).matches())
        out.computeIfAbsent(item.substring(item.lastIndexOf('/') + 1), k -> new HashMap<>()).putIfAbsent(l.app, l.base + v);
    }
    return out;
  }

  /** A title's Wikidata id, or null if it has none or the lookup failed. Not for the main thread. */
  String wikidataId(String id) {
    try { String q = text(tmdb("/" + id.replace('-', '/') + "/external_ids"), "wikidata_id"); return q.matches("Q\\d+") ? q : null; }
    catch (IOException | JSONException e) { return null; }
  }

  /**
   * Finds what an app says it's playing. The names are tried in turn. A title the app really has beats a namesake it doesn't,
   * and one that's only part of the name, like WandaVision in "Marvel Studios' WandaVision", counts only if the app has it.
   */
  void name(String app, List<String> names, java.util.function.Consumer<Show> done) {
    if (key == null) { done.accept(null); return; }
    pool.execute(() -> {
      Show found = null;
      try { for (String n : names) if (found == null) found = named(app, n); }
      catch (IOException | JSONException e) { found = null; Log.w(Store.TAG, "Couldn't look up what was playing: " + e.getClass().getSimpleName()); }
      final Show got = found;
      main.post(() -> done.accept(got));
    });
  }

  private Show named(String app, String name) throws IOException, JSONException {
    String q = plain(name);
    if (q.isEmpty()) return null;
    List<Title> found = new ArrayList<>();
    JSONArray list = tmdb("/search/multi", "query", name, "include_adult", "false", "language", "en-US").getJSONArray("results");
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < list.length(); i++) add(found, seen, list.getJSONObject(i));
    Title only = null, part = null;
    int looked = 0;
    for (Title t : found) {
      boolean same = t.plain().equals(q);
      if (!same && (part != null || t.plain().length() < 4 || !(" " + q + " ").contains(" " + t.plain() + " ")) || ++looked > 5) continue;
      Title full = fromTmdb(t.id, tmdb("/" + t.id.replace('-', '/'), "language", "en-US", "append_to_response", "watch/providers,external_ids," + (t.id.startsWith("tv-") ? "content_ratings" : "release_dates")));
      boolean has = false;
      for (Title.Choice c : full.on) has |= c.app.equals(app);
      if (same && has) return show(app, full);
      if (same && only == null) only = full;
      if (!same && has) part = full;
    }
    return only != null ? show(app, only) : part != null ? show(app, part) : null;
  }

  private Show show(String app, Title t) {
    Show s = new Show(t.name);
    s.id = t.id;
    s.img = t.img;
    if (s.img == null) s.face = t.name;
    if (t.wikidata != null && canLink(app)) try { s.link = links(Collections.singleton(t.wikidata)).getOrDefault(t.wikidata, Collections.emptyMap()).get(app); }
    catch (IOException | JSONException e) { /* it just opens the app */ }
    return s;
  }

  // ---- Reading the data ----

  private static Title fromBuild(String id, JSONObject o) throws JSONException {
    Title t = new Title(id, o.getString("title"));
    t.img = safe(o.optString("img"));
    t.facts = join(o.getJSONArray("facts"));
    t.about = o.optString("text");
    JSONArray on = o.getJSONArray("on"), other = o.getJSONArray("other");
    for (int i = 0; i < on.length(); i++) t.on.add(new Title.Choice(on.getJSONArray(i).getString(0), on.getJSONArray(i).getString(1)));
    for (int i = 0; i < other.length(); i++) t.other.add(other.getString(i));
    JSONArray services = o.optJSONArray("services");
    for (int i = 0; services != null && i < services.length(); i++) t.services.add(new Title.Choice(service(services.getJSONArray(i).getString(0)), services.getJSONArray(i).getString(1)));
    t.known = true;
    return t;
  }

  private static Title fromTmdb(String id, JSONObject o) throws JSONException {
    boolean tv = id.startsWith("tv-");
    Title t = new Title(id, text(o, tv ? "name" : "title"));
    t.img = picture(o);
    t.about = text(o, "overview");
    List<String> facts = new ArrayList<>();
    facts.add(tv ? "Series" : "Movie");
    facts.add(year(o));
    int n = o.optInt(tv ? "number_of_seasons" : "runtime");
    if (tv) facts.add(n > 0 ? n + (n == 1 ? " season" : " seasons") : "");
    else facts.add(((n >= 60 ? n / 60 + " hr " : "") + (n % 60 > 0 ? n % 60 + " min" : "")).trim());
    facts.add(rating(o, tv));
    facts.removeAll(Collections.singleton(""));
    t.facts = android.text.TextUtils.join(", ", facts);
    String q = o.optJSONObject("external_ids") == null ? "" : text(o.getJSONObject("external_ids"), "wikidata_id");
    if (q.matches("Q\\d+")) t.wikidata = q;

    JSONObject places = o.getJSONObject("watch/providers").getJSONObject("results").optJSONObject(REGION);
    List<String> flat = names(places, "flatrate"), free = names(places, "free"), rent = names(places, "rent"), buy = names(places, "buy");
    free.addAll(names(places, "ads"));
    Set<String> mine = new HashSet<>();
    for (Map.Entry<String, Pattern> e : INCLUDED.entrySet()) if (any(flat, e.getValue())) { t.on.add(new Title.Choice(e.getKey(), "included")); mine.add(e.getKey()); }
    for (Map.Entry<String, Pattern> e : FREE.entrySet()) if (any(free, e.getValue()) && mine.add(e.getKey())) t.on.add(new Title.Choice(e.getKey(), "free"));
    for (Map.Entry<String, Pattern> e : PAID.entrySet()) {
      boolean r = any(rent, e.getValue()), b = any(buy, e.getValue());
      if (r || b) t.on.add(new Title.Choice(e.getKey(), r && b ? "both" : r ? "rent" : "buy"));
    }
    Map<String, String> every = new LinkedHashMap<>();
    for (String x : free) every.putIfAbsent(x, "free");
    for (String x : flat) every.putIfAbsent(x, "included");
    for (String x : rent) every.putIfAbsent(x, buy.contains(x) ? "both" : "rent");
    for (String x : buy) every.putIfAbsent(x, "buy");
    for (Map.Entry<String, String> e : every.entrySet()) if (!RESOLD.matcher(e.getKey()).find()) t.services.add(new Title.Choice(service(e.getKey()), e.getValue()));
    flat.addAll(free);
    for (String name : flat) {
      boolean ours = IGNORE.matcher(name).find();
      for (Pattern p : INCLUDED.values()) ours |= p.matcher(name).matches();
      String shown = name.equals("ESPN Plus") ? "ESPN Select" : name.equals("Tubi TV") ? "Tubi" : name.equals("YouTube Free") ? "YouTube" : name.replaceAll(" Plus$", "+");
      if (!ours && !t.other.contains(shown)) t.other.add(shown);
    }
    t.known = true;
    return t;
  }

  private static String rating(JSONObject o, boolean tv) throws JSONException {
    JSONArray list = o.getJSONObject(tv ? "content_ratings" : "release_dates").getJSONArray("results");
    for (int i = 0; i < list.length(); i++) {
      JSONObject c = list.getJSONObject(i);
      if (!REGION.equals(c.optString("iso_3166_1"))) continue;
      JSONArray dates = c.optJSONArray("release_dates");
      String r = tv ? text(c, "rating") : "";
      for (int j = 0; dates != null && j < dates.length() && r.isEmpty(); j++) r = text(dates.getJSONObject(j), "certification");
      return r.equals("NR") ? "" : r;
    }
    return "";
  }

  private static List<String> names(JSONObject places, String kind) throws JSONException {
    List<String> out = new ArrayList<>();
    JSONArray list = places == null ? null : places.optJSONArray(kind);
    for (int i = 0; list != null && i < list.length(); i++) out.add(list.getJSONObject(i).getString("provider_name"));
    return out;
  }
  private static boolean any(List<String> names, Pattern p) { for (String n : names) if (p.matcher(n).matches()) return true; return false; }
  private static String join(JSONArray a) throws JSONException {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < a.length(); i++) out.add(String.valueOf(a.get(i)));
    return android.text.TextUtils.join(", ", out);
  }
  /** Android's optString turns a JSON null into the word "null". */
  static String text(JSONObject o, String name) { return o.isNull(name) ? "" : o.optString(name).trim(); }
  private static String year(JSONObject o) { String d = text(o, o.has("first_air_date") ? "first_air_date" : "release_date"); return d.length() < 4 ? "" : d.substring(0, 4); }
  static String picture(JSONObject o) { String p = text(o, "backdrop_path"); return p.isEmpty() ? null : safe(p.substring(1)); }
  /** Picture names become file names, so only plain ones are allowed. */
  static String safe(String name) { return name.matches("[\\w-]+\\.(jpg|png)") ? name : null; }

  // ---- The network ----

  private static String enc(String s) throws IOException { return URLEncoder.encode(s, "UTF-8"); }

  JSONObject tmdb(String path, String... params) throws IOException, JSONException {
    StringBuilder url = new StringBuilder(API).append(path);
    boolean brief = key.matches("[0-9a-fA-F]{32}");       // the short API key goes in the address, the long token in a header
    url.append(brief ? "?api_key=" + key : "?");
    for (int i = 0; i < params.length; i += 2) url.append('&').append(params[i]).append('=').append(enc(params[i + 1]));
    return new JSONObject(fetch(url.toString(), brief ? null : "Bearer " + key));
  }

  /** Errors carry only the status, never the address, which can contain the key. */
  static String fetch(String url, String auth) throws IOException {
    long began = SystemClock.elapsedRealtime();
    try {
      String got = ask(url, auth);
      Speed.add("internet lookup", SystemClock.elapsedRealtime() - began);
      return got;
    } catch (IOException e) { Speed.count("lookup failed"); throw e; }
  }

  private static String ask(String url, String auth) throws IOException {
    for (int tries = 0; ; tries++) {
      HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
      boolean whole = false;
      try {
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "tv-launcher/0.2 (generic client)");
        if (auth != null) c.setRequestProperty("Authorization", auth);
        int code = c.getResponseCode();
        if (code == 200) try (InputStream in = c.getInputStream()) {
          String got = new String(Store.read(in), "UTF-8");
          whole = true;
          return got;
        }
        if (code != 429 || tries > 1) { Log.w(Store.TAG, "Lookup answered " + code); throw new IOException("status " + code); }
      } finally { if (!whole) c.disconnect(); }      // read to the end, the connection stays open for the next lookup, which saves setting one up
      SystemClock.sleep(1500);
    }
  }
}
