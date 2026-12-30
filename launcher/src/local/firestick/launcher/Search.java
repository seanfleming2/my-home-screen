package local.firestick.launcher;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.StaticLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The search screen, and the page for one title showing which apps have it. HomeView hands over the remote and the canvas while
 * either is open, and does the shared drawing.
 */
final class Search {
  private static final String[] KEYS = "a b c d e f g h i j k l m n o p q r s t u v w x y z 1 2 3 4 5 6 7 8 9 0 Space Delete Clear".split(" ");
  // STEP_Y is for names on one line
  private static final int WIDE = 36, LEFT = Space.EDGE, BOX_W = 340, BOX_H = 192, STEP_X = BOX_W + Space.L, STEP_Y = BOX_H + 88 + Space.L,
      GRID_X = 1920 - Space.EDGE - 3 * STEP_X + Space.L, GRID_Y = 232, KEY = 80, OPT_W = 300, OPT_H = 169, OPT_Y = 640, MAX = 60;

  private static final class Hit {
    final App app; Title title;       // one or the other
    float lit; String sub, fitSub; StaticLayout name;
    Hit(App app, Title title) { this.app = app; this.title = title; }
  }

  final Titles titles;
  private final HomeView v;
  private final MainActivity act;
  private final Store store;
  private final Drawable lens;
  private final int[] tops = new int[MAX / 3 + 2];     // where each row of results starts, since long names make some taller

  private boolean open, onHits, moved;     // moved: the person has picked their own place in the results
  private String query = "", plain = "";    // plain: the query as names are compared, from the last fill
  private int key, hit;
  private float gridY;
  private final float[] keyLit = new float[KEYS.length];
  private List<Hit> hits = new ArrayList<>();
  private boolean checking, toHits;        // checking: more matches may come. toHits: typed on a real keyboard, so go to the first match when there is one
  private long typedAt; private boolean firstSeen;      // for the speed log: when the last letter went in, and whether anything has shown for it
  private int elsewhere;                   // matches left out because none of these apps have them

  private Title page;
  private int opt;
  private float optX;
  private List<Title.Choice> options = new ArrayList<>();
  private float[] optLit = new float[0];

  Search(HomeView v, MainActivity act, Store store) {
    this.v = v; this.act = act; this.store = store;
    titles = new Titles(act.getApplicationContext(), this::arrived);
    lens = act.getDrawable(R.drawable.ic_lens).mutate();
  }

  String where() { return page != null ? "title" : "search"; }

  boolean active() { return open || page != null; }

  void start() { open = true; onHits = moved = false; query = ""; key = hit = 0; gridY = 0; titles.openIndex(); titles.search(""); fill(); v.changed(); }

  void close() { open = false; page = null; titles.open = null; titles.search(""); }

  /** Apps may have come or gone, and anything looked up may have changed. */
  void rebuild() { if (open) fill(); if (page != null) fillPage(); }

  /** Several answers often land together, so the list is rebuilt once for all of them. Between drawings, as doing it during one makes that one late. */
  private boolean due;
  private void arrived() {
    if (due) return;
    due = true;
    v.post(() -> { due = false; rebuild(); v.changed(); });
  }

  // ---- Results ----

  private void fill() {
    Hit was = onHits && moved && hit < hits.size() ? hits.get(hit) : null;
    String q = plain = Titles.plain(query);
    List<Hit> next = new ArrayList<>();
    checking = titles.searching && !q.isEmpty(); elsewhere = 0;
    if (q.isEmpty()) for (Title t : featured()) next.add(new Hit(null, t));
    else {
      if (q.length() > 1) for (App a : store.apps) if (Titles.rank(a.plain, q) < 3) next.add(new Hit(a, null));
      List<Title> found = titles.matches(query);
      Set<String> seen = new HashSet<>();
      Set<String> shown = new HashSet<>();
      for (Hit h : hits) if (h.title != null) shown.add(h.title.id);
      // Only what these apps have. Titles come in order: one still being looked up holds back those after it, unless they're already showing.
      // Looks up a few rows past the selected one, and more as it moves down.
      int enough = (onHits ? hit : 0) + 12, ahead = 0;
      boolean held = false;
      for (Title f : found) {
        // Past the last one that can show, there's nothing more to do for now
        if (next.size() >= MAX || held && shown.isEmpty() && (next.size() + ahead >= enough || !titles.room())) break;
        if (!seen.add(f.id)) continue;
        boolean before = shown.remove(f.id);
        Title t = titles.latest(f);
        if (titles.waiting(t)) {
          checking = held = true;
          if (next.size() + ahead++ < enough && titles.room()) titles.want(t);
        } else if (t.known && choices(t).isEmpty()) elsewhere++;
        else if (!held || before) next.add(new Hit(null, t));
      }
    }
    // Keep the ring and the place in the list steady when the same things come back
    for (Hit h : next) for (Hit o : hits) if (same(h, o)) {
      h.lit = o.lit;
      // Laying out a name is the slowest part of a new result, so keep the one it had
      if (h.app != null || h.title.name.equals(o.title.name)) { h.name = o.name; h.sub = o.sub; h.fitSub = o.fitSub; }
    }
    hits = next;
    if (was != null) for (int i = 0; i < next.size(); i++) if (same(next.get(i), was)) hit = i;
    hit = Math.max(0, Math.min(hit, next.size() - 1));
    if (typedAt != 0 && !q.isEmpty()) {
      long took = android.os.SystemClock.uptimeMillis() - typedAt;
      if (!firstSeen && !next.isEmpty()) { firstSeen = true; Speed.add("search first match", took); }
      if (!checking || next.size() >= 9) { Speed.add("search filled", took); typedAt = 0; }
    }
    if (next.isEmpty()) onHits = false;
    else if (toHits) { onHits = true; toHits = false; }
  }

  private static boolean same(Hit a, Hit b) { return a.app != null ? b.app != null && a.app.id.equals(b.app.id) : b.title != null && a.title.id.equals(b.title.id); }

  /** Before anything is typed: the first show from each row, then the second. */
  private List<Title> featured() {
    List<Title> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (int n = 0; n < 10 && out.size() < 9; n++) for (String id : store.rows) {
      App a = store.app(id);
      if (a == null || n >= a.shows.size() || out.size() >= 9) continue;
      Show s = a.shows.get(n);
      if (s.id != null && s.img != null && !store.hidden.contains(id + "/" + s.title) && seen.add(s.id)) out.add(titleOf(s));
    }
    return out;
  }

  private Title titleOf(Show s) {
    Title t = titles.get(s.id);
    if (t == null) { t = new Title(s.id, s.title); t.img = s.img; }
    return t;
  }

  /** The apps on this stick that have a title: included first, starting with the app whose row it's in. YouTube TV goes last. */
  private List<Title.Choice> choices(Title t) {
    Set<String> free = new HashSet<>();
    for (Title.Choice c : t.on) if (!c.costs()) free.add(c.app);
    List<Title.Choice> out = new ArrayList<>();
    for (Title.Choice c : t.on) if (store.app(c.app) != null && !(c.costs() && free.contains(c.app))) out.add(c.how.equals("free") && !c.app.equals("youtube") ? new Title.Choice(c.app, "included") : c);     // a subscription app just says Available
    for (App a : store.apps) if (a.service != null) for (Title.Choice c : t.services) if (c.app.equals(a.service)) { out.add(new Title.Choice(a.id, c.how)); break; }
    Collections.sort(out, (a, b) -> place(t, a) - place(t, b));
    return out;
  }

  private int place(Title t, Title.Choice c) {
    int row = store.rows.indexOf(c.app);
    return (c.costs() ? 1000 : c.how.equals("free") ? 500 : 0) + (c.app.equals("yttv") ? 200 : featuredIn(c.app, t.id) != null ? -1 : row < 0 ? 100 : row);
  }

  private Show featuredIn(String app, String id) {
    App a = store.app(app);
    if (a != null) for (Show s : a.shows) if (id.equals(s.id)) return s;
    return null;
  }

  private String brief(Title t) {
    if (!t.known) return t.facts;
    List<Title.Choice> all = choices(t);
    int own = 0, free = 0; boolean rent = false;
    for (Title.Choice c : all) { if (!c.costs()) { own++; if (c.how.equals("free")) free++; } else if (!c.how.equals("buy")) rent = true; }
    return own > 1 ? (free == own ? "Free on " : "Available on ") + own + " apps" : own == 1 ? all.get(0).label() + ", " + store.app(all.get(0).app).name : all.isEmpty() ? "Not on your apps" : rent ? "Rent or buy" : "Buy only";
  }

  // ---- One title ----

  void openTitle(String id, String name, String img) {
    Title t = titles.get(id);
    if (t == null) { t = new Title(id, name); t.img = img; }
    page = t; opt = 0; optX = 0;
    titles.open = id;
    fillPage();
    optLit = new float[options.size()];
    titles.refresh(id);
    v.changed();
  }

  boolean canShow(Show s) { return s != null && s.id != null && (titles.live() || titles.get(s.id) != null); }

  private void fillPage() {
    String was = opt < options.size() ? options.get(opt).app + options.get(opt).costs() : null;
    page = titles.latest(page);
    options = choices(page);
    if (optLit.length != options.size()) optLit = new float[options.size()];
    // A fresh lookup can add or drop an app, so follow the one that was selected
    if (opt > 0) for (int i = 0; i < options.size(); i++) if ((options.get(i).app + options.get(i).costs()).equals(was)) opt = i;
    opt = Math.max(0, Math.min(opt, options.size() - 1));
  }

  private void openIn(Title.Choice c) {
    Show s = featuredIn(c.app, page.id);
    if (s == null) { s = new Show(page.name); s.id = page.id; s.img = page.img; }
    if (s.link == null) s.link = page.links.get(c.app);
    act.open(store.app(c.app), s);
  }

  // ---- The remote ----

  void move(int dx, int dy) {
    int was = key + hit * 100 + opt * 10000 + (onHits ? 1000000 : 0), at = hit;
    toHits = false;
    if (page != null) opt = Math.max(0, Math.min(options.size() - 1, opt + dx));
    else if (onHits) {
      if (dx < 0 && hit % 3 == 0) onHits = false;
      else if (dx != 0) hit = Math.min(hits.size() - 1, hit + dx);
      else if (dy > 0 && hit / 3 < (hits.size() - 1) / 3) hit = Math.min(hits.size() - 1, hit + 3);
      else if (dy < 0 && hit > 2) hit -= 3;
      moved = onHits;
    } else {
      boolean last = key >= WIDE;
      int col = last ? (key - WIDE) * 2 : key % 6;
      if (dx > 0 && (last ? key == KEYS.length - 1 : col == 5)) { if (!hits.isEmpty()) onHits = moved = true; }
      else if (dx < 0 ? col > 0 : dx > 0) key += dx;
      else if (dy > 0 && !last) key = key < 30 ? key + 6 : WIDE + col / 2;
      else if (dy < 0 && key > 5) key = last ? 30 + col : key - 6;
    }
    if (was != key + hit * 100 + opt * 10000 + (onHits ? 1000000 : 0)) v.sounds.move();
    if (page == null && onHits && hit > at && checking) fill();
    v.changed();
  }

  void ok() {
    if (page != null) { if (opt < options.size()) openIn(options.get(opt)); return; }
    if (onHits) {
      Hit h = hits.get(hit);
      if (h.app != null) act.open(h.app, null); else openTitle(h.title.id, h.title.name, h.title.img);
      return;
    }
    String k = KEYS[key];
    type(k.equals("Space") ? " " : k.equals("Delete") ? "\b" : k.equals("Clear") ? "" : k);
    v.changed();
  }

  /** Whether OK would open another app. */
  boolean leaves() { return page != null ? !options.isEmpty() : onHits && hits.get(hit).app != null; }

  void back() {
    if (page != null) { page = null; titles.open = null; if (open) fill(); }
    else if (onHits) onHits = moved = false;
    else close();
    v.changed();
  }

  /** From a real keyboard, or a phone acting as one. OK then opens the best match. */
  boolean typed(String s) {
    if (!open || page != null) return false;
    type(s);
    onHits = !query.isEmpty() && !hits.isEmpty();
    toHits = !query.isEmpty() && hits.isEmpty();
    v.changed();
    return true;
  }

  private void type(String s) {
    String was = query;
    if (s.isEmpty()) query = "";
    else if (s.equals("\b")) query = query.isEmpty() ? "" : query.substring(0, query.length() - 1);
    else if (s.equals(" ")) query = query.isEmpty() || query.endsWith(" ") ? query : query + " ";
    else if (query.length() < 40) query += s.toLowerCase(java.util.Locale.ROOT);
    if (query.equals(was)) return;
    hit = 0; moved = false;
    typedAt = android.os.SystemClock.uptimeMillis(); firstSeen = false;
    // A space on the end doesn't change what's being looked for
    if (!query.trim().equals(was.trim())) titles.search(query);
    fill();
  }

  // ---- Drawing ----

  String describe() {
    if (page != null) return options.isEmpty() ? page.name + ". " + verdict() : store.app(options.get(opt).app).name + ", " + options.get(opt).label() + ". " + page.name;
    if (onHits) { Hit h = hits.get(hit); return h.app != null ? h.app.name : h.title.name + ", " + brief(titles.latest(h.title)); }
    return KEYS[key] + ". " + (query.isEmpty() ? "" : query + ", ") + heading();
  }

  /** The picture whose colors belong behind the screen, or null to keep the current one. */
  String artwork() {
    if (page != null) return page.img;
    if (onHits && hits.get(hit).title != null && hits.get(hit).title.img != null) return hits.get(hit).title.img;
    for (Hit h : hits) if (h.title != null && h.title.img != null) return h.title.img;
    return null;
  }

  private String heading() {
    if (plain.isEmpty()) return "Featured on your apps";
    if (hits.isEmpty()) return checking ? "Searching\u2026" : titles.trouble ? "Couldn\u2019t reach the internet" : elsewhere > 0 ? "Not on your apps" : "No matches";
    if (checking) return "Matches";
    return (hits.size() == 1 ? "1 match" : hits.size() + (hits.size() == MAX ? "+" : "") + " matches") + (titles.trouble ? " in saved shows. Couldn\u2019t reach the internet." : "");
  }

  void draw(Canvas c) { if (page != null) page(c); else search(c); }

  private void search(Canvas c) {
    lens.setTint(v.ink);
    lens.setBounds(90, 48, 154, 112);
    lens.draw(c);
    float x = 90 + 64 + Space.S;
    if (!query.isEmpty()) {
      v.type(60, v.semi, v.ink, Paint.Align.LEFT);
      c.drawText(query, x, 101, v.text);
      x += v.text.measureText(query);
    }
    v.fill.setColor(v.ink);
    c.drawRoundRect(x + 6, 48, x + 11, 112, 3, 3, v.fill);
    if (query.isEmpty()) { v.type(60, v.medium, v.soft, Paint.Align.LEFT); c.drawText("Search shows and movies", x + 19, 101, v.text); }

    for (int i = 0; i < KEYS.length; i++) {
      boolean on = !onHits && i == key;
      float w = i < WIDE ? KEY : 168, kx = LEFT + (i < WIDE ? i % 6 : i - WIDE) * (w + Space.XS), ky = GRID_Y + (i < WIDE ? i / 6 : 6) * (KEY + Space.XS);
      float grow = 1 + .08f * (keyLit[i] = v.lit(keyLit[i], on));
      c.save();
      c.scale(grow, grow, kx + w / 2, ky + KEY / 2f);
      v.fill.setColor(on ? v.ink : v.pill);
      c.drawRoundRect(kx, ky, kx + w, ky + KEY, 16, 16, v.fill);
      v.type(i < WIDE ? 34 : 30, v.semi, on ? v.bg : v.ink, Paint.Align.CENTER);
      c.drawText(KEYS[i], kx + w / 2, ky + (i < WIDE ? 52 : 51), v.text);
      c.restore();
    }

    v.type(36, v.semi, v.ink, Paint.Align.LEFT);
    c.drawText(v.fit(heading(), 1084), GRID_X, 196, v.text);
    if (hits.isEmpty()) {
      if (!checking) { v.type(32, v.medium, v.soft, Paint.Align.LEFT); c.drawText(titles.trouble ? "Check the Fire Stick\u2019s Wi-Fi, then try again." : elsewhere > 0 ? (elsewhere == 1 ? "1 title matches, but none of your apps have it." : elsewhere + " titles match, but none are on your apps.") : "Check the spelling, or try fewer letters.", GRID_X, 260, v.text); }
      return;
    }
    // Two rows fit whole, so the last row can always come fully into view
    int row = hit / 3, last = Math.max(0, (hits.size() - 1) / 3 - 1);
    for (int i = 0; i < hits.size(); i += 3) {
      int more = 0;
      for (Hit h : hits.subList(i, Math.min(i + 3, hits.size()))) {
        if (h.name == null) h.name = v.name(h.app != null ? h.app.name : h.title.name, BOX_W);
        more = Math.max(more, HomeView.more(h.name));
      }
      tops[i / 3 + 1] = tops[i / 3] + STEP_Y + more;
    }
    gridY = v.to(gridY, tops[Math.min(row, last)], .5f);
    c.save();
    c.clipRect(GRID_X - 40, GRID_Y - Space.M, 1920, 1080);
    for (int i = 0; i < hits.size(); i++) v.halo(c, hits.get(i).lit, GRID_X + i % 3 * STEP_X, GRID_Y + tops[i / 3] - gridY, BOX_W, BOX_H);
    // The selected one goes last, so its shadow falls on both neighbours
    for (int n = 0; n <= hits.size(); n++) {
      if (n == hits.size() ? !onHits : onHits && n == hit) continue;
      int i = n == hits.size() ? hit : n;
      Hit h = hits.get(i);
      float hx = GRID_X + i % 3 * STEP_X, hy = GRID_Y + tops[i / 3] - gridY;
      if (hy > 1080 + 100 || GRID_Y + tops[i / 3 + 1] - gridY < GRID_Y - Space.M) { h.lit = 0; continue; }
      h.lit = v.lit(h.lit, onHits && i == hit);
      if (h.title != null) {
        Title now = titles.latest(h.title);
        if (now != h.title) h.title = now;
        if (hy < 1080 && !titles.searching) titles.want(now);
      }
      v.lift(c, h.lit, hx, hy, BOX_W, BOX_H);
      if (h.app != null) v.appBox(c, h.app, BOX_W, BOX_H);
      else v.showBox(c, h.title.img == null ? null : v.pictures.show(h.title.img), h.title.img == null ? h.title.name : null, BOX_W, BOX_H, h.lit > .5f);
      c.restore();
      v.type(30, v.semi, v.ink, Paint.Align.LEFT);
      v.write(c, h.name, hx, hy + BOX_H, h.lit);
      if (h.title != null) {
        v.type(28, v.medium, v.soft, Paint.Align.LEFT);
        String sub = brief(h.title);
        if (!sub.equals(h.sub)) { h.sub = sub; h.fitSub = v.fit(sub, BOX_W); }
        c.drawText(h.fitSub, hx, hy + BOX_H + 80 + HomeView.more(h.name) + HomeView.DROP * h.lit, v.text);
      }
    }
    c.restore();
  }

  private String verdict() { return page.known ? "Not on your apps" : titles.failed(page.id) ? "Couldn\u2019t check where it\u2019s on" : "Checking your apps\u2026"; }

  private String elsewhere() {
    if (!page.known) return titles.failed(page.id) ? "Check the Fire Stick\u2019s Wi-Fi, then try again." : "";
    for (Title.Choice c : options) if (!c.costs()) return "";
    int n = Math.min(3, page.other.size());
    if (n == 0) return options.isEmpty() ? "No way to watch it at home in the US right now." : "";
    StringBuilder s = new StringBuilder(options.isEmpty() ? "It\u2019s on " : "Also on ");
    for (int i = 0; i < n; i++) s.append(i == 0 ? "" : i == n - 1 ? " and " : ", ").append(page.other.get(i));
    return s.append(", which you don\u2019t have.").toString();
  }

  /** The full-size picture, or the small one from the row it came from until that's ready. */
  private Pictures.Pic large(String img) {
    Pictures.Pic p = v.pictures.large(img), small = p == null ? v.pictures.small(img) : null;
    if (small != null) swapped = img;
    // Nothing to fade in if the small one was already there
    if (p != null && img.equals(swapped)) p.at = 0;
    return p != null ? p : small;
  }
  private String swapped;

  private void page(Canvas c) {
    c.save();
    c.translate(LEFT, Space.EDGE);
    v.showBox(c, page.img == null ? null : large(page.img), null, 720, 405, false);
    c.restore();

    v.type(64, v.semi, v.ink, Paint.Align.LEFT);
    StaticLayout name = v.lines(page.name.length() > 24 ? HomeView.calm(page.name) : page.name, 960, 2);
    int nameH = name.getHeight();
    // Text is measured with one shared brush, so each block is measured, then set up again to draw
    v.type(28, v.medium, v.soft, Paint.Align.LEFT);
    StaticLayout about = page.about.isEmpty() ? null : v.lines(page.about, 960, 4);
    int aboutH = about == null ? 0 : about.getHeight() + Space.S;
    float x = LEFT + 720 + Space.XL, y = Space.EDGE + (405 - nameH - Space.S - 36 - aboutH) / 2f;
    c.save(); c.translate(x, y); v.type(64, v.semi, v.ink, Paint.Align.LEFT); name.draw(c); c.restore();
    v.type(30, v.medium, v.ink, Paint.Align.LEFT);
    c.drawText(page.facts, x, y + nameH + Space.S + 28, v.text);
    if (about != null) { c.save(); c.translate(x, y + nameH + 2 * Space.S + 36); v.type(28, v.medium, v.soft, Paint.Align.LEFT); about.draw(c); c.restore(); }

    if (options.isEmpty()) { v.type(36, v.semi, v.ink, Paint.Align.LEFT); c.drawText(verdict(), LEFT, 604, v.text); }
    else options(c);
    v.type(30, v.medium, v.soft, Paint.Align.LEFT);
    c.drawText(elsewhere(), LEFT, options.isEmpty() ? 656 : 960, v.text);
  }

  private void options(Canvas c) {
    // Where each app goes: 28 between neighbours, and more between the two groups
    float[] at = new float[options.size()];
    float x = 0;
    for (int i = 0; i < at.length; i++) {
      if (i > 0) x += options.get(i).costs() != options.get(i - 1).costs() ? Space.XXL : Space.L;
      // The first group's heading is wider than one button, so leave it room
      if (i > 0 && options.get(i).costs() && !options.get(i - 1).costs()) x = Math.max(x, 448);
      at[i] = x;
      x += OPT_W;
    }
    optX = v.to(optX, Math.max(0, at[opt] + OPT_W - 1728), .5f);
    for (int i = 0; i < at.length; i++) v.halo(c, optLit[i], LEFT + at[i] - optX, OPT_Y, OPT_W, OPT_H);
    for (int i = 0; i < at.length; i++) {
      Title.Choice o = options.get(i);
      App a = store.app(o.app);
      if (a == null) continue;
      float ox = LEFT + at[i] - optX;
      if (i == 0 || o.costs() != options.get(i - 1).costs()) {
        v.type(36, v.semi, v.ink, Paint.Align.LEFT);
        c.drawText(o.costs() ? "Costs extra" : "Available on your apps", ox, 604, v.text);
      }
      optLit[i] = v.lit(optLit[i], i == opt && v.free());
      v.lift(c, optLit[i], ox, OPT_Y, OPT_W, OPT_H);
      v.appBox(c, a, OPT_W, OPT_H);
      c.restore();
      v.type(30, v.semi, v.ink, Paint.Align.LEFT);
      c.drawText(v.fit(a.name, OPT_W), ox, OPT_Y + OPT_H + 44 + HomeView.DROP * optLit[i], v.text);
      if (!o.how.equals("included")) { v.type(28, v.medium, v.soft, Paint.Align.LEFT); c.drawText(o.label(), ox, OPT_Y + OPT_H + 80 + HomeView.DROP * optLit[i], v.text); }
    }
  }
}
