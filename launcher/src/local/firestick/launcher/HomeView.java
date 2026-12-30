package local.firestick.launcher;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * The whole home screen, drawn on a 1920 by 1080 canvas and scaled to the TV.
 * One view that draws only what is on screen keeps this light on a stick with little memory.
 */
final class HomeView extends View {
  private static final int W = 1920, H = 1080, SIDE = Space.EDGE, HEAD = 160, APP = 340, APP_H = 192, LEAD = APP + Space.XXL;
  private static final int BAR = 144, BAR_H = 81;      // ten across
  private static final int LABEL = 48 + Space.M, NAME = Space.S + 40, PANEL = 768;    // a row's heading, a card's name, the side panel
  private static final int LIGHT_INK = 0xFFF4F6F7, DARK_INK = 0xFF16191B;
  private static final String NOTICE = "This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming availability by JustWatch. Live TV shows from TVmaze.com, CC BY-SA.";

  private static final class Cell {
    final App app; final Show show; final boolean recent, choose;
    float lit; StaticLayout name; String sub;      // sub: a second, softer line under the name
    Cell(App app, Show show, boolean recent, boolean choose) { this.app = app; this.show = show; this.recent = recent; this.choose = choose; }
  }
  private static final int LINE = 35;     // every row has room for a second line, so they're evenly spaced
  private static final class Row {
    final String id, label; final App app; final List<Cell> cells = new ArrayList<>();
    int top, col, w = 340, h = 192, more; float x, scroll; boolean subs;     // scroll: where x is heading
        // more: extra height for names that take several lines. subs: has second lines
    Row(String id, String label, App app) { this.id = id; this.label = label; this.app = app; }
    boolean isTop() { return id.equals("top"); }
    boolean isMore() { return id.equals("more"); }
    boolean isBar() { return id.equals("apps"); }      // the slim row of every app at the top
    boolean isAcross() { return isMore() || isBar(); }   // its apps move left and right
    int height() { return isTop() ? h : isBar() ? h + Space.S : (label == null ? 0 : LABEL) + h + NAME + (isMore() ? more : Math.max(LINE, more + (subs ? 32 : 0))); }
    int lead() { return app == null ? 0 : 1; }
    int gap() { return isBar() ? Space.L : Space.XL; }     // room for the selected one to grow
    int step() { return w + gap(); }
  }
  private static final class Item {
    String id;            // the app, in App rows
    boolean apart;        // starts a new group, so it gets a little space above
    Item apart() { apart = true; return this; }
    final String name, value; final Runnable go; final IntConsumer turn;
    Item(String name, String value, Runnable go, IntConsumer turn) { this.name = name; this.value = value; this.go = go; this.turn = turn; }
    Item(String name, Runnable go) { this(name, null, go, null); }
  }
  private enum Panel { NONE, LOOK, ROWS, CELL, SAVER, ABOUT, CLEAR, RESET }
  private static final int[] WAITS = {1, 2, 3, 5, 10, 15, 30};

  final Pictures pictures;
  final Search search;
  final Sounds sounds;
  private final MainActivity act;
  private final Store store;
  private List<Row> rows = new ArrayList<>();
  private int r, top, pick, pageHeight;            // r is the focused row, -1 is the header
  private Panel panel = Panel.NONE, shown = Panel.LOOK;
  private Cell panelCell;
  private List<Item> items = new ArrayList<>();
  private String panelTitle = "";
  private boolean moving;
  private float pageY, panelIn;
  private final float[] topLit = new float[5];
  private long frameAt, messageUntil;
  private String message;
  private Runnable undo;         // takes back the last thing hidden or removed, for as long as its message shows
  private boolean hintDue;

  final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
  final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
  private final Typeface regular = Old.weight(400);
  final Typeface medium = Old.weight(500), semi = Old.weight(600), bold = Old.weight(700);
  private final Drawable up;
  private final Motion motion = new Motion();
  private int topOn = -1;          // the top button that was selected in the last frame
  private boolean wasDark;
  int bg, ink, soft, pill;
  private int note;          // quieter still, for the notes in the side panel
  private int line, veil, panelVeil;

  // The blurred artwork behind everything, fading from one show to the next
  private String behind, before, waiting;
  private long waitingSince;
  private float mix = 1;
  private final Paint soften = new Paint(Paint.FILTER_BITMAP_FLAG);
  // Tints the blur as it's drawn, which costs one full-screen layer instead of two or three
  private ColorFilter veiled, panelVeiled;
  private final RectF screen = new RectF(0, 0, W, H);

  HomeView(MainActivity act, Store store) {
    super(act);
    this.act = act;
    this.store = store;
    pictures = new Pictures(act.getApplicationContext(), store, this::invalidate);
    setFocusable(true);
    if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
    edge.setStyle(Paint.Style.STROKE);
    edge.setStrokeWidth(2);
    up = act.getDrawable(R.drawable.ic_up).mutate();
    sounds = new Sounds(act.getApplicationContext(), store);
    search = new Search(this, act, store);
    colors();
  }

  /** Called every minute, for the clock and for sunrise and sunset. */
  void minute() { changed(); }

  private void colors() {
    store.light();
    bg = store.dark ? Pictures.BLACK : 0xFFC9CED2;
    ink = store.dark ? LIGHT_INK : DARK_INK;
    soft = store.dark ? 0xFFC5CCD0 : 0xFF353C40;
    note = store.dark ? 0xFFA3ACB1 : 0xFF535C61;
    pill = store.dark ? 0x2EFFFFFF : 0x73FFFFFF;
    line = store.dark ? 0 : 0x1A000000;      // no outlines in dark mode
    int was = veil;
    // Laid over the blur so text stays readable whatever the artwork is. In dark mode the blur is already nearly black, see Pictures.faint
    veil = store.dark ? 0x00000000 : 0xCFE3E6E9;
    panelVeil = store.dark ? 0xEE15181A : 0xE6F1F3F4;
    if (veil != was || panelVeiled == null) { veiled = veil == 0 ? null : new PorterDuffColorFilter(veil, PorterDuff.Mode.SRC_ATOP); panelVeiled = new PorterDuffColorFilter(panelVeil, PorterDuff.Mode.SRC_ATOP); }
  }

  // ---- What is on the screen ----

  /** Builds the rows from the current choices, keeping each row's place and the focus. */
  void rebuild() {
    Map<String, Row> old = new HashMap<>();
    for (Row w : rows) old.put(w.id, w);
    String focus = r >= 0 && r < rows.size() ? rows.get(r).id : null;
    List<Row> next = new ArrayList<>();

    Row bar = new Row("apps", null, null);
    bar.w = BAR; bar.h = BAR_H;
    for (App a : store.bar()) if (!store.hidden.contains(a.id) && !store.hidden.contains("apps/" + a.id)) bar.cells.add(new Cell(a, null, false, false));
    if (!bar.cells.isEmpty()) next.add(bar);
    if (!store.recents.isEmpty()) {
      Row w = new Row("recent", "Recently watched", null);
      for (Store.Recent x : store.recents) w.cells.add(new Cell(x.app, x.show, true, false));
      next.add(w);
    }
    for (String id : store.rows) {
      App a = store.app(id);
      if (a == null || !a.canBeRow) continue;
      Row w = new Row(id, null, a);
      w.cells.add(new Cell(a, null, false, false));
      for (Show s : a.shows) if (!store.hidden.contains(id + "/" + s.key())) w.cells.add(new Cell(a, s, false, false));
      next.add(w);
    }
    Row more = new Row("more", "More apps", null);
    for (App a : store.ordered()) if (!(a.canBeRow && store.rows.contains(a.id)) && !store.hidden.contains(a.id)) more.cells.add(new Cell(a, null, false, false));
    if (!more.cells.isEmpty()) next.add(more);
    // The last thing on the page, a button rather than a row of cards
    Row last = new Row("top", null, null);
    last.h = Space.ROUND;
    last.cells.add(new Cell(new App("top", "Back to top", "", 0, 0), null, false, true));
    next.add(last);

    int y = HEAD - Space.XL + Space.M;
    boolean cards = false;      // whether the row above has names, which move down when selected and need the room
    for (Row w : next) {
      // Close under the small apps, so the third row's top shows at the bottom of the screen and it's clear there's more
      y += cards ? (w.label == null ? Space.XL : Space.XXL) : w.label == null || y > HEAD ? Space.L : Space.XL;
      cards = !w.isBar();
      w.top = y;
      if (!w.isTop() && !w.isBar()) for (Cell k : w.cells) { k.sub = sub(k, w.w); w.subs |= k.sub != null; k.name = name(k.show != null ? k.show.title : k.app.name, w.w); w.more = Math.max(w.more, more(k.name)); }
      y += w.height();
      Row was = old.get(w.id);
      if (was != null) { w.col = Math.min(was.col, w.cells.size() - 1); w.x = was.x; w.scroll = was.scroll; follow(was, w); }
    }
    pageHeight = y + Space.XL;
    rows = next;
    if (r >= 0) {
      int at = -1;
      for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(focus)) at = i;
      r = at >= 0 ? at : Math.min(r, next.size() - 1);
    }
    if (panel != Panel.NONE) fillPanel();
    search.rebuild();
    changed();
  }

  /** Channels change places as programs start and end, so the selection stays with its channel. */
  private static void follow(Row was, Row now) {
    if (was.col >= was.cells.size()) return;
    Show s = was.cells.get(was.col).show;
    if (s == null || s.channel == null) return;
    for (int i = 0; i < now.cells.size(); i++) { Show n = now.cells.get(i).show; if (n != null && s.channel.equals(n.channel)) { now.col = i; now.cells.get(i).lit = was.cells.get(was.col).lit; return; } }
  }

  private String sub(Cell k, int w) {
    String s = k.recent ? k.app.name : k.show == null || k.show.until == 0 ? null
        : k.show.guess ? (k.show.face != null ? null : k.show.label) : (k.show.face != null ? "Until " : k.show.label + ", until ") + new SimpleDateFormat(store.h24 ? "HH:mm" : "h:mm", Locale.US).format(new Date(k.show.until));
    if (s == null) return null;
    type(28, medium, soft, Paint.Align.LEFT);
    return fit(s, w);
  }

  /** Whether the remote is on the main screen, rather than in the side panel. */
  boolean free() { return panel == Panel.NONE; }

  /** Nothing is open or being moved, so the rows can change. */
  boolean resting() { return panel == Panel.NONE && !moving && !search.active(); }

  void goHome() {
    search.close();
    panel = Panel.NONE; moving = carrying = false; r = 0;
    for (Row w : rows) w.col = 0;
    changed();
  }

  /** A new message replaces an offer to undo, so Menu never undoes something the screen no longer mentions. */
  void say(String s) { undo = null; say(s, 3500); }

  private void say(String s, int ms) { message = s; messageUntil = SystemClock.uptimeMillis() + ms; postInvalidateDelayed(ms + 50); announceForAccessibility(s); invalidate(); }

  void dropUndo() { if (undo != null) { undo = null; message = null; } }

  /** The home screen has just come up, so the hint may show at the next move. */
  void arrived() { hintDue = store.hints < 2; }

  /** Holding OK has no sign on screen, so say so the first two times, unless it gets used before that. */
  private void hint() {
    Cell c = cell();
    if (!hintDue || c == null || !hasOptions(c) || message != null && SystemClock.uptimeMillis() < messageUntil) return;
    hintDue = false;
    store.hints++;
    store.save();
    say("Hold OK for options", 5000);
  }

  /** What was just opened moves to the front of Recently watched, so the selection goes with it. */
  void opened() {
    if (r >= 0 && rows.get(r).id.equals("recent")) rows.get(r).col = 0;
    rebuild();
  }

  private static boolean hasOptions(Cell c) { return !c.choose && !(c.show != null && c.show.ask); }

  private Cell cell() { return r < 0 || r >= rows.size() ? null : rows.get(r).cells.get(rows.get(r).col); }

  private String[] topNames() { return new String[] {"Search", "Customize", "Fire TV settings", "Amazon home", store.dark ? "Light mode" : "Dark mode"}; }

  private String spoken = "";
  void changed() {
    colors();
    Cell c = cell();
    String s = panel != Panel.NONE ? items.get(pick).name + (carrying ? ", moving, " + pick + " of " + (items.size() - 1) : items.get(pick).value == null ? "" : ", " + items.get(pick).value)
        : search.active() ? search.describe() : c == null ? topNames()[top] : c.show == null ? c.app.name : (c.show.face == null || c.show.face.equals(c.show.title) ? "" : c.show.face + ", ") + c.show.title + ", " + (c.sub != null && !c.recent ? c.sub + ", " : "") + c.app.name;
    if (moving) {
      int first = 0;
      while (rows.get(first).app == null) first++;
      s = c.app.name + ", moving, " + (rows.get(r).isAcross() ? rows.get(r).col + 1 + " of " + rows.get(r).cells.size() : r - first + 1 + " of " + (rows.size() - first - (rows.get(rows.size() - 2).isMore() ? 2 : 1)));
    }
    if (!s.equals(spoken)) { spoken = s; setContentDescription(s); announceForAccessibility(s); }
    invalidate();
  }

  // ---- The remote ----

  void move(int dx, int dy) {
    if (search.active() && free()) { search.move(dx, dy); return; }
    int was = r * 1000 + top + pick * 7 + (cell() == null ? 0 : rows.get(r).col);
    if (panel != Panel.NONE) {
      if (items.isEmpty()) return;
      if (carrying) { if (dy != 0) carry(dy); return; }
      if (dy != 0) pick = Math.max(0, Math.min(items.size() - 1, pick + dy));
      else if (items.get(pick).turn != null) {
        boolean style = "Sounds".equals(items.get(pick).name);
        items.get(pick).turn.accept(dx);
        if (style) sounds.ok(); else sounds.move();
        refresh();
        return;
      }
    } else if (moving && rows.get(r).isAcross()) {
      Row w = rows.get(r);
      int next = w.col + dx;
      if (dx == 0 || next < 0 || next >= w.cells.size()) return;
      store.swap(w.isBar(), w.cells.get(w.col).app, w.cells.get(next).app);
      w.col = next;
      sounds.move();
      rebuild();
      return;
    } else if (moving) {
      int a = store.rows.indexOf(rows.get(r).id), b = a + dy;
      // Rows for apps that aren't installed stay in the list but aren't drawn, so step over them
      while (b >= 0 && b < store.rows.size() && store.app(store.rows.get(b)) == null) b += dy;
      if (dy != 0 && b >= 0 && b < store.rows.size()) { Collections.swap(store.rows, a, b); store.save(); sounds.move(); rebuild(); }
      return;
    } else if (r < 0) {
      if (dx != 0) top = Math.max(0, Math.min(topLit.length - 1, top + dx));
      else if (dy > 0) r = 0;
    } else if (dx != 0) {
      Row w = rows.get(r);
      w.col = Math.max(0, Math.min(w.cells.size() - 1, w.col + dx));
    } else upDown(dy);
    if (was != r * 1000 + top + pick * 7 + (cell() == null ? 0 : rows.get(r).col)) sounds.move();
    if (panel == Panel.NONE) hint();
    changed();
  }

  // Going up and down keeps to one place across the screen. A row with nothing near that place starts a new one, so going on from there never jumps
  private float across;
  private String landed = "";
  private int landedCol;

  /** To the card straight above or below, by where the cards' left edges are on the screen. */
  private void upDown(int dy) {
    int next = Math.max(-1, Math.min(rows.size() - 1, r + dy));
    if (next == r) return;
    Row from = rows.get(r);
    if (!from.id.equals(landed) || from.col != landedCol) across = left(from, from.col);
    r = next;
    if (r < 0) { top = 0; return; }       // the buttons always start on Search
    Row w = rows.get(r);
    settle(w);
    int best = 0;
    for (int j = 1; j < w.cells.size(); j++) if (Math.abs(left(w, j) - across) < Math.abs(left(w, best) - across)) best = j;
    w.col = best;
    if (Math.abs(left(w, best) - across) > w.step()) across = left(w, best);
    landed = w.id; landedCol = best;
  }

  /** Where a card's left edge is once its row has stopped sliding. */
  private static float left(Row w, int j) { return j < w.lead() ? SIDE : SIDE + w.lead() * LEAD + (j - w.lead()) * w.step() - w.scroll; }

  /** Slides a row only as far as it takes to show the selected card and its neighbours. */
  private static void settle(Row w) {
    int lead = w.lead(), step = w.step(), at = w.col - lead;
    float room = W - 2 * SIDE - lead * LEAD, total = (w.cells.size() - lead) * step - w.gap();
    float least = (at + 2) * step - w.gap() - room, most = (at - 1) * step;
    w.scroll = Math.max(0, Math.min(Math.max(least, Math.min(most, w.scroll)), total - room));
  }

  /** OK has gone down. Acts at once and returns true, unless holding would mean something else or this opens another app. */
  boolean press() {
    if (!waits()) { ok(); return true; }
    pressed = true;
    sounds.ok();
    invalidate();
    return false;
  }

  /** OK has come up. */
  void release(boolean act) {
    boolean was = pressed;
    pressed = false;
    invalidate();
    if (was && act) select();
  }
  private boolean pressed;
  private float dip;             // how far the selected card is pushed in

  private boolean waits() {
    if (moving || carrying) return false;
    if (panel != Panel.NONE) return pick > 0 && (panel == Panel.ROWS || panel == Panel.CELL && pick == 1);
    if (search.active()) return search.leaves();
    if (r < 0) return top == 2 || top == 3;
    return !cell().choose;
  }

  void ok() {
    if (carrying) { carrying = false; sounds.ok(); changed(); return; }
    if (panel != Panel.NONE && pick == 0) { back(); return; }
    // A new sound style plays itself instead of the old one
    if (panel == Panel.LOOK && "Sounds".equals(items.get(pick).name)) { select(); sounds.ok(); return; }
    sounds.ok();
    select();
  }

  private void select() {
    if (panel != Panel.NONE) {
      Item it = items.get(pick);
      if (it.turn != null) { it.turn.accept(1); refresh(); } else it.go.run();
    } else if (search.active()) search.ok();
    else if (moving) { moving = false; changed(); }
    else if (r < 0) {
      if (top == 0) search.start();
      else if (top == 1) openPanel(Panel.LOOK, null);
      else if (top == 2) act.openSettings();
      else if (top == 3) act.openAmazonHome();
      else { store.flip(); changed(); }
    } else {
      Cell c = cell();
      if (rows.get(r).isTop()) goHome(); else act.open(c.app, c.show);
    }
  }

  void back() {
    if (panel != Panel.NONE || search.active() || moving || r != 0 || rows.get(0).col > 0) sounds.back();
    if (carrying) { carrying = false; changed(); return; }
    // One step up, to the same place in Customize
    if (panel != Panel.NONE && !above.isEmpty()) {
      int[] up = above.pop();
      panel = shown = Panel.values()[up[0]]; pick = up[1];
      fillPanel();
    } else if (panel != Panel.NONE) panel = Panel.NONE;
    else if (search.active()) { search.back(); return; }
    else if (moving) moving = false;
    else if (r < 0) r = 0;
    else if (rows.get(r).col > 0) rows.get(r).col = 0;
    else r = 0;
    changed();
  }

  void menu() {
    if (undo != null && SystemClock.uptimeMillis() < messageUntil && panel == Panel.NONE && !moving && !search.active()) {
      Runnable back = undo;
      dropUndo();
      sounds.ok();
      back.run();
    } else if (moving || carrying) ok();
    else if (panel != Panel.NONE && !(panel == Panel.ROWS && pick > 0)) { sounds.back(); panel = Panel.NONE; changed(); }
    else hold();
  }

  /**
   * Holding OK: opens options, or picks up a row in App rows. It never undoes, so several shows can be hidden one after another.
   * False when holding means nothing here, and then it counts as an ordinary press when OK is let go.
   */
  boolean hold() {
    if (moving || carrying || search.active()) return false;
    if (panel == Panel.ROWS && pick > 0) { pressed = false; carrying = true; sounds.ok(); changed(); return true; }
    Cell c = cell();
    if (panel != Panel.NONE || c == null || !hasOptions(c)) return false;
    hintDue = false;
    if (store.hints < 2) { store.hints = 2; store.save(); }
    pressed = false;
    sounds.ok();
    openPanel(Panel.CELL, c);
    return true;
  }

  // ---- The side panel ----

  private final ArrayDeque<int[]> above = new ArrayDeque<>();     // the panels Back returns to, and the place in each
  private float backLit;

  private void openPanel(Panel p, Cell c) {
    if (panel == Panel.NONE) above.clear(); else above.push(new int[] {panel.ordinal(), pick});
    panel = shown = p; panelCell = c;
    undo = null; message = null;
    pick = 1;                  // 0 is the Back button, so start on the first real choice
    if (p == Panel.ROWS) {
      order = new ArrayList<>(store.rows);
      for (App a : store.apps) if (a.canBeRow && !order.contains(a.id)) order.add(a.id);
    }
    fillPanel();
    changed();
  }

  // The list in App rows: rows in the order they appear on screen, then the ones that are off. It stays put while the panel is open,
  // so turning a row off and on again leaves it where it was.
  private List<String> order = new ArrayList<>();
  private boolean carrying;      // the selected row in that list is being moved

  private void carry(int dy) {
    int a = order.indexOf(items.get(pick).id), b = a + dy;
    // Apps that aren't installed keep their place in the list but aren't shown, so step over them
    while (b >= 0 && b < order.size() && store.app(order.get(b)) == null) b += dy;
    if (a < 0 || b < 0 || b >= order.size()) return;
    Collections.swap(order, a, b);
    pick += dy;
    keepRows(new HashSet<>(store.rows));
    sounds.move();
    refresh();
  }

  private void keepRows(Set<String> on) { store.rows.clear(); for (String id : order) if (on.contains(id)) store.rows.add(id); }

  private void refresh() { store.save(); rebuild(); }

  private void close(Runnable then) { panel = Panel.NONE; then.run(); store.save(); rebuild(); }

  /** Closes the panel, hides or removes something, and offers to put it back in the same place. */
  private void close(String done, Runnable then, Runnable back) {
    String row = rows.get(r).id;
    int col = rows.get(r).col;
    close(then);
    undo = () -> {
      back.run();
      store.save();
      rebuild();
      for (int i = 0; i < rows.size(); i++) if (rows.get(i).id.equals(row)) { r = i; rows.get(i).col = Math.min(col, rows.get(i).cells.size() - 1); }
      changed();
    };
    say(done + " Press Menu to undo.", 6000);
  }

  private void hide(String key) { close("Hidden.", () -> store.hidden.add(key), () -> store.hidden.remove(key)); }

  private static String minutes(int n) { return n == 1 ? "1 minute" : n + " minutes"; }

  private String dated = "";     // the note with a date or times in it, worked out once rather than for every frame

  private void fillPanel() {
    items = new ArrayList<>();
    if (panel == Panel.ABOUT) {
      dated = "";
      try { dated = "Shows update daily, last on " + new SimpleDateFormat("MMMM d", Locale.US).format(new Date(Old.time(store.updated))) + ".\n\n"; }
      catch (IllegalArgumentException ignored) { }
    } else if (panel == Panel.LOOK) {
      SimpleDateFormat at = new SimpleDateFormat(store.h24 ? "HH:mm" : "h:mm a", Locale.US);
      long[] sun = Sun.times(System.currentTimeMillis());
      dated = "Light from " + at.format(new Date(sun[0])) + " to " + at.format(new Date(sun[1])) + " in " + Sun.PLACE;
    }
    items.add(new Item("Back", this::back));
    if (panel == Panel.LOOK) {
      panelTitle = "Customize";
      items.add(new Item("Appearance", new String[] {"Automatic", "Light", "Dark"}[store.mode], null, d -> store.setMode((store.mode + d + 3) % 3)));
      items.add(new Item("Background", store.frosted ? "Frosted" : "Plain", null, d -> store.frosted = !store.frosted));
      items.add(new Item("Clock", store.h24 ? "24 hour" : "12 hour", null, d -> store.h24 = !store.h24));
      items.add(new Item("Sounds", Sounds.name(store.sound), null, d -> store.sound = (store.sound + d + Sounds.OFF + 1) % (Sounds.OFF + 1)).apart());
      items.add(new Item("Screensaver", store.saver ? "After " + minutes(store.saverAfter) : "Off", () -> openPanel(Panel.SAVER, null), null));
      items.add(new Item("App rows", () -> openPanel(Panel.ROWS, null)).apart());
      items.add(new Item("About and reset", () -> openPanel(Panel.ABOUT, null)));
    } else if (panel == Panel.ABOUT) {
      panelTitle = "About and reset";
      if (!store.hidden.isEmpty()) items.add(new Item("Bring back hidden items", String.valueOf(store.hidden.size()), () -> { store.hidden.clear(); pick = 1; refresh(); say("Hidden items are back."); }, null));
      if (Watching.allowed(getContext())) items.add(new Item("Track what\u2019s playing", store.watching ? "On" : "Off", null, d -> { store.watching = !store.watching; act.watch(); }));
      if (!store.recents.isEmpty() || !store.channels.isEmpty()) items.add(new Item("Clear Recently watched", () -> openPanel(Panel.CLEAR, null)));
      items.add(new Item("Reset layout and colors", () -> openPanel(Panel.RESET, null)));
    } else if (panel == Panel.CLEAR) {
      panelTitle = "Clear Recently watched?";
      items.add(new Item("Keep it", this::back));
      items.add(new Item("Clear", () -> { store.forgetAll(); rebuild(); act.forgetLive(); say("Recently watched is cleared."); back(); }));
    } else if (panel == Panel.SAVER) {
      panelTitle = "Screensaver";
      items.add(new Item("Screensaver", store.saver ? "On" : "Off", null, d -> store.saver = !store.saver));
      if (store.saver) {
        items.add(new Item("Start after", minutes(store.saverAfter), null, d -> {
          int at = 0;
          while (at < WAITS.length - 1 && WAITS[at] < store.saverAfter) at++;
          store.saverAfter = WAITS[(at + d + WAITS.length) % WAITS.length];
        }));
        items.add(new Item("Start now", () -> { panel = Panel.NONE; changed(); act.saver.start(); }).apart());
      }
    } else if (panel == Panel.RESET) {
      // Starts on the harmless answer, so pressing OK twice by accident changes nothing
      panelTitle = "Reset layout and colors?";
      items.add(new Item("Keep my settings", this::back));
      items.add(new Item("Reset", () -> { store.reset(); rebuild(); say("Layout and colors are reset."); back(); }));
    } else if (panel == Panel.ROWS) {
      panelTitle = "App rows";
      for (String id : order) {
        App a = store.app(id);
        if (a == null) continue;
        Item it = new Item(a.name, store.rows.contains(id) ? "On" : "Off", null, d -> {
          Set<String> on = new HashSet<>(store.rows);
          if (!on.remove(id)) on.add(id);
          keepRows(on);
        });
        it.id = id;
        items.add(it);
      }
    } else if (panel == Panel.CELL) {
      Cell c = panelCell;
      App a = c.app;
      panelTitle = c.show == null ? a.name : c.show.face != null && c.show.channel == null ? c.show.face : c.show.title;
      if (panelTitle.length() > 24) panelTitle = calm(panelTitle);      // all capitals would be cut short
      items.add(new Item("Open", () -> { panel = Panel.NONE; changed(); act.open(a, c.show); }));
      if (search.canShow(c.show)) items.add(new Item("Where to watch", () -> { panel = Panel.NONE; search.openTitle(c.show.id, c.show.title, c.show.img); }));
      if (c.recent) items.add(new Item("Remove from this row", () -> { int at = rows.get(r).col; close("Removed.", () -> store.forget(a, c.show), () -> store.remember(at, a, c.show)); }).apart());
      else if (c.show != null) items.add(new Item(c.show.channel != null ? "Hide " + c.show.channel : "Don\u2019t show this again", () -> hide(a.id + "/" + c.show.key())).apart());
      else if (rows.get(r).isBar()) {
        if (rows.get(r).cells.size() > 1) items.add(new Item("Move app", () -> { panel = Panel.NONE; moving = true; changed(); }));
        items.add(new Item("Hide from this row", () -> hide("apps/" + a.id)).apart());
      } else if (a.canBeRow && store.rows.contains(a.id)) {
        items.add(new Item("Move row", () -> { panel = Panel.NONE; moving = true; changed(); }));
        items.add(new Item("Remove row", () -> { int at = store.rows.indexOf(a.id); close("Row removed.", () -> store.rows.remove(a.id), () -> store.rows.add(at, a.id)); }).apart());
      } else {
        if (a.canBeRow) items.add(new Item("Give it a row", () -> close(() -> store.rows.add(a.id))));
        if (rows.get(r).cells.size() > 1) items.add(new Item("Move app", () -> { panel = Panel.NONE; moving = true; changed(); }));
        items.add(new Item("Hide this app", () -> hide(a.id)).apart());
      }
    }
    pick = Math.min(pick, Math.max(0, items.size() - 1));
  }

  // ---- Drawing ----

  private boolean still;
  private float ease, dt;
  float to(float now, float want, float close) {
    if (Math.abs(want - now) < close) return want;
    still = false;
    return now + (want - now) * ease;
  }

  /** The same, but settling in about the given number of milliseconds instead of the usual. */
  private float to(float now, float want, float close, float pace) {
    if (Math.abs(want - now) < close) return want;
    still = false;
    return ease == 1 ? want : now + (want - now) * (1 - (float) Math.exp(-dt / pace));
  }

  /** The selection lands almost at once and leaves more gently, so the remote feels quick without anything looking abrupt. */
  float lit(float now, boolean on) { return to(now, on ? 1 : 0, .01f, on ? 26 : 62); }

  void type(float size, Typeface face, int color, Paint.Align align) {
    text.setTextSize(size); text.setTypeface(face); text.setColor(color); text.setAlpha(color >>> 24); text.setTextAlign(align);
  }

  /** Which screen the remote is on, for the speed log. */
  String where() { return panel != Panel.NONE ? "panel" : search.active() ? search.where() : "home"; }

  @Override protected void onDraw(Canvas c) {
    Speed.drew();
    raised = 0;
    long now = SystemClock.uptimeMillis();
    dt = Math.min(48, now - frameAt);
    frameAt = now;
    ease = Old.animations(getContext()) ? 1 - (float) Math.exp(-dt / 62) : 1;
    still = true;

    c.drawColor(bg);
    float s = Math.min(getWidth() / (float) W, getHeight() / (float) H);
    c.save();
    c.translate((getWidth() - W * s) / 2, (getHeight() - H * s) / 2);
    c.scale(s, s);

    dip = to(dip, pressed ? 1 : 0, .02f, 26);
    backdrop(c, now);

    if (search.active()) search.draw(c); else page(c);

    if (moving) pillText(c, rows.get(r).isAcross() ? "Left and right to move this app. OK when done." : "Up and down to move this row. OK when done.");
    else if (message != null && now < messageUntil) pillText(c, message);

    panelIn = to(panelIn, panel == Panel.NONE ? 0 : 1, .003f, 45);
    if (panelIn > 0) panel(c);
    c.restore();
    if (!still) postInvalidateOnAnimation();
    if (timing != 0) timed(now);
  }

  // How long the screen took to appear, and then to have all its pictures. For the log, and to know when to load the rest.
  private long timing;
  private boolean appeared;
  void time(long since) { timing = since; appeared = false; }
  private void timed(long now) {
    if (!appeared) {
      appeared = true;
      long took = SystemClock.uptimeMillis() - timing;
      Speed.add("shown", took);
      android.util.Log.i(Store.TAG, "screen drawn after " + took + " ms");
    }
    if (pictures.waiting()) return;
    Speed.add("pictures complete", now - timing);
    android.util.Log.i(Store.TAG, "pictures complete after " + (now - timing) + " ms");
    timing = 0;
    // Now that nothing is waiting, get the rest of the rows ready, so scrolling never shows an empty card
    List<Runnable> rest = new ArrayList<>();
    for (Row w : rows) for (Cell x : w.cells.subList(0, Math.min(w.isBar() ? 11 : 7, w.cells.size()))) {
      if (x.show != null) rest.add(() -> pictures.card(x.show));
      else if (!x.choose) rest.add(() -> pictures.app(x.app));
    }
    pictures.ahead(rest);
  }

  private void page(Canvas c) {
    float wantY = r <= 0 ? 0 : Math.max(0, Math.min(rows.get(r).top - 390, pageHeight - H));
    pageY = to(pageY, wantY, .5f);
    c.save();
    c.translate(0, -pageY);
    if (pageY < HEAD + 40) header(c);
    // Draw a little past the edges, so pictures are ready before they scroll in
    for (int i = 0; i < rows.size(); i++) {
      Row w = rows.get(i);
      if (w.top + w.height() > pageY - 320 && w.top < pageY + H + 320) row(c, w, i == r && panel == Panel.NONE, i == r);
    }
    c.restore();
  }

  /** Asks for every picture on the screen, so they start loading before the first frame, and count as the ones used last. */
  void want() {
    String art = artwork();
    if (store.frosted && art != null) pictures.blurred(art);
    for (Row w : rows) {
      if (w.top + w.height() < pageY || w.top > pageY + H) continue;
      int first = w.lead() + (int) (w.x / w.step());
      for (int j = 0; j < w.cells.size(); j++) {
        Cell k = w.cells.get(j);
        if (j >= w.lead() && (j < first || j > first + W / w.step()) || k.choose) continue;
        if (k.show == null) pictures.app(k.app); else pictures.card(k.show);
      }
    }
  }

  /** The show whose artwork belongs behind the screen, or the current one if nothing better is selected. */
  private String artwork() {
    if (search.active()) { String a = search.artwork(); return a == null ? behind : a; }
    Cell k = cell();
    if (k != null && k.show != null && k.show.img != null) return k.show.img;
    if (r >= 0) for (Cell x : rows.get(r).cells) if (x.show != null && x.show.img != null) return x.show.img;
    if (behind == null) for (Row w : rows) for (Cell x : w.cells) if (x.show != null && x.show.img != null) return x.show.img;
    return behind;
  }

  private void backdrop(Canvas c, long now) {
    if (!store.frosted) return;
    String want = artwork();
    if (want != null && !want.equals(behind)) {
      if (!want.equals(waiting)) { waiting = want; waitingSince = now; }
      // Wait for the remote to rest, so scrolling quickly doesn't flash through every show
      if (behind != null && now - waitingSince < 150) postInvalidateDelayed(160 - (now - waitingSince));
      else if (pictures.blurred(want) != null) { before = behind; behind = want; mix = before == null || !Old.animations(getContext()) ? 1 : 0; }
    }
    if (mix < 1) { mix = Math.min(1, mix + dt / 400); still = false; }
    if (!glass(c, veiled)) c.drawColor(veil);
  }

  /** False if there's no artwork to draw yet. */
  private boolean glass(Canvas c, ColorFilter tint) {
    Pictures.Pic now = behind == null ? null : pictures.blurred(behind), old = mix < 1 && before != null ? pictures.blurred(before) : null;
    soften.setColorFilter(tint);
    if (old != null) { soften.setAlpha(255); c.drawBitmap(old.bitmap, null, screen, soften); }
    if (now != null) { soften.setAlpha(old == null ? 255 : Math.round(255 * mix)); c.drawBitmap(now.bitmap, null, screen, soften); }
    return now != null || old != null;
  }

  private long clockAt;          // the minute the words below are for
  private String time, day;

  private void header(Canvas c) {
    long minute = System.currentTimeMillis() / 60_000 * 2 + (store.h24 ? 1 : 0);
    if (minute != clockAt) {
      clockAt = minute;
      Date d = new Date();
      time = new SimpleDateFormat(store.h24 ? "HH:mm" : "h:mm", Locale.US).format(d);
      day = new SimpleDateFormat("EEEE, MMMM d", Locale.US).format(d);
    }
    type(64, semi, ink, Paint.Align.LEFT);
    c.drawText(time, SIDE, 103, text);
    float x = SIDE + text.measureText(time) + Space.M;
    type(30, medium, soft, Paint.Align.LEFT);
    c.drawText(day, x, 103, text);

    String[] names = topNames();
    int now = r < 0 && panel == Panel.NONE ? top : -1;
    boolean moves = ease < 1;      // not when the stick's animations are off
    if (now != topOn) { motion.stop(); if (now >= 0 && moves) motion.play(now, frameAt); topOn = now; }
    if (store.dark != wasDark) { wasDark = store.dark; if (now == Motion.THEME && moves) motion.theme(!wasDark, frameAt); }
    for (int i = 0; i < names.length; i++) {
      boolean on = i == now;
      float f = topLit[i] = lit(topLit[i], on), cx = W - SIDE - Space.ROUND / 2 - (names.length - 1 - i) * (Space.ROUND + Space.S);
      fill.setColor(on ? ink : pill);
      c.drawCircle(cx, 80, Space.ROUND / 2f * (1 + .06f * f), fill);
      if (motion.draw(c, i, store.dark, cx, 80, 40, on ? bg : ink, frameAt)) still = false;
      if (on) { type(28, semi, ink, Paint.Align.CENTER); c.drawText(names[i], cx, 148, text); }
    }
  }

  /** An up or back arrow in a circle, like the buttons at the top. It says what it is when it's selected. */
  private void arrow(Canvas c, String name, float x, float y, float turn, float lit, boolean on) {
    float radius = Space.ROUND / 2f, cx = x + radius, cy = y + radius;
    fill.setColor(on ? ink : pill);
    c.drawCircle(cx, cy, radius * (1 + .06f * lit), fill);
    c.save();
    c.rotate(turn, cx, cy);
    up.setTint(on ? bg : ink);
    up.setBounds((int) cx - 16, (int) cy - 16, (int) cx + 16, (int) cy + 16);
    up.draw(c);
    c.restore();
    if (on) { type(28, semi, ink, Paint.Align.LEFT); c.drawText(name, cx + radius + Space.S, cy + 10, text); }
  }

  private void row(Canvas c, Row w, boolean focused, boolean current) {
    int y = w.top;
    if (w.isTop()) {
      Cell k = w.cells.get(0);
      arrow(c, k.app.name, SIDE, y, 0, k.lit = lit(k.lit, focused), focused);
      return;
    }
    if (w.label != null) { type(36, semi, ink, Paint.Align.LEFT); c.drawText(w.label, SIDE, y + 36, text); y += LABEL; }
    int lead = w.lead(), step = w.step();
    settle(w);
    w.x = to(w.x, w.scroll, .5f);
    float left = SIDE + (lead == 1 ? LEAD : 0);
    c.save();
    // Cards slide under the app's button. Until they do, the first card's shadow needs the room
    c.clipRect(lead == 1 && w.x > .5f ? left - Space.M : 0, y - 64, W, y + w.height() + 64);
    // The selected card goes last, so its shadow falls on both neighbours
    for (int n = lead; n <= w.cells.size(); n++) {
      boolean on = n == w.cells.size();
      if (on ? !focused || w.col < lead : focused && n == w.col) continue;
      int j = on ? w.col : n;
      float x = left + (j - lead) * step - w.x;
      Cell k = w.cells.get(j);
      if (x > W + 2 * step || x + w.w < 0) { k.lit = 0; continue; }
      if (k.show == null) app(c, k, x, y, w.isBar() ? BAR : APP, w.isBar() ? BAR_H : APP_H, on, on && moving ? "\u2190 \u2192" : null); else card(c, w, k, x, y, on);
    }
    c.restore();
    if (lead == 1) app(c, w.cells.get(0), SIDE, y, APP, APP_H, focused && w.col == 0, moving && current ? "\u2191 \u2193" : null);
  }

  // How selected the next picture is
  private float raised;
  private static final int RIM = 0x14;     // how strong the light edge is. 0x48, 0x30 and 0x20 were too much

  /** Lifts whatever is selected off the screen: larger, over a heavy shadow, the same in light and dark mode. Leaves the canvas scaled and moved so 0,0 is the box's corner. */
  void lift(Canvas c, float f, float x, float y, float w, float h) {
    raised = f;
    raise(c, f, x, y, w, h);
    if (f > 0) {
      // White shows only on a card with no picture. Just inside the edge, so it never peeks out from behind one
      fill.setColor(0xFFFFFFFF);
      // Only its strength changes, so the blurred edge can be reused from frame to frame
      int strength = Math.round(0xE0 * f);
      if (Old.NO_SHADOWS) Old.shadow(c, w, h, strength); else fill.setShadowLayer(24, 0, 8, strength << 24);     // dark but tight, so it stays off the name below
      c.drawRoundRect(1, 1, w - 1, h - 1, 15, 15, fill);
      fill.clearShadowLayer();
    }
  }

  static final float GROW = .145f, GROW_BAR = .2f;    // how much larger what's selected gets, and the small apps at the top, where the same share looks like less
  private void raise(Canvas c, float f, float x, float y, float w, float h) {
    float grow = 1 + ((w == BAR ? GROW_BAR : GROW) - .05f * dip) * f;
    c.save();
    c.translate(x + w / 2, y + h / 2);
    c.scale(grow, grow);
    c.translate(-w / 2, -h / 2);
  }

  private void app(Canvas c, Cell k, float x, float y, int w, int h, boolean on, String arrows) {
    lift(c, k.lit = lit(k.lit, on), x, y, w, h);
    if (arrows != null) {
      fill.setColor(DARK_INK);
      c.drawRoundRect(0, 0, w, h, 16, 16, fill);
      type(h * .355f, bold, 0xFFFFFFFF, Paint.Align.CENTER);
      c.drawText(arrows, w / 2f, h * .625f, text);
      outline(c, w, h);
      rim(c, w, h, raised);
      raised = 0;
    } else appBox(c, k.app, w, h);
    c.restore();
    if (k.name == null) return;      // the slim row is logos only
    type(30, semi, title(k.lit), Paint.Align.LEFT);
    write(c, k.name, x, y + h, k.lit);
  }

  /** An app's button at 0,0. */
  void appBox(Canvas c, App a, float w, float h) {
    picture(c, pictures.app(a), w, h);
    outline(c, w, h);
  }

  /** A picture at 0,0, or an empty card until it has loaded. One that arrives while its card is showing fades in. */
  private static final ColorFilter CALM = new android.graphics.LightingColorFilter(0xF2F2F2, 0);     // 5% darker
  private void picture(Canvas c, Pictures.Pic p, float w, float h) {
    float up = raised;
    raised = 0;
    float in = p == null ? 0 : p.at == 0 || ease == 1 ? 1 : Math.min(1, (frameAt - p.at) / 140f);
    if (in < 1) { fill.setColor(pill); c.drawRoundRect(0, 0, w, h, 16, 16, fill); }
    if (p == null) return;
    Paint look = p.fill(w, h);
    look.setAlpha(Math.round(255 * Math.max(0, in)));
    look.setColorFilter(store.dark && p.white ? CALM : null);
    c.drawRoundRect(0, 0, w, h, 16, 16, look);
    if (in < 1) still = false; else p.at = 0;
    rim(c, w, h, up * p.dim * in);
  }

  /** A thin, faint light edge. In dark mode a dark picture has no visible edge of its own, so when it's selected it's easy to lose. */
  private void rim(Canvas c, float w, float h, float strength) {
    if (!store.dark || strength <= 0) return;
    edge.setColor(Math.round(RIM * strength) << 24 | 0xFFFFFF);
    c.drawRoundRect(1, 1, w - 1, h - 1, 15, 15, edge);
  }

  /** A show's picture at 0,0, or words if it has none. */
  void showBox(Canvas c, Pictures.Pic p, String words, int w, int h, boolean on) {
    picture(c, p, w, h);
    if (p == null && words != null) {
      type(32, semi, on ? DARK_INK : ink, Paint.Align.LEFT);
      StaticLayout t = lines(words, w - 2 * Space.M, 3);
      c.save();
      c.translate(Space.M, (h - t.getHeight()) / 2f);
      t.draw(c);
      c.restore();
    }
    outline(c, w, h);
  }

  private void outline(Canvas c, float w, float h) { if (line == 0) return; edge.setColor(line); c.drawRoundRect(1, 1, w - 1, h - 1, 15, 15, edge); }

  private void card(Canvas c, Row w, Cell k, float x, float y, boolean on) {
    lift(c, k.lit = lit(k.lit, on), x, y, w.w, w.h);
    showBox(c, pictures.card(k.show), k.show.face, w.w, w.h, on);
    if (k.show.until != 0) liveTag(c);
    c.restore();
    type(30, semi, title(k.lit), Paint.Align.LEFT);
    write(c, k.name, x, y + w.h, k.lit);
    if (k.sub != null) { type(28, medium, soft, Paint.Align.LEFT); c.drawText(k.sub, x, y + w.h + 80 + more(k.name) + DROP * k.lit, text); }
  }

  /** Marks a card whose program is on now. */
  private void liveTag(Canvas c) {
    type(20, bold, 0xFFFFFFFF, Paint.Align.LEFT);
    float w = text.measureText("LIVE") + 20;
    fill.setColor(0xFFD3222A);
    c.drawRoundRect(12, 12, 12 + w, 44, 8, 8, fill);
    c.drawText("LIVE", 22, 35, text);
  }

  static final int DROP = 24;    // how far a name moves down to make room for its card when it's selected
  // Every name on the page, kept so the rows can be rebuilt without measuring them all again
  private final Map<String, StaticLayout> names = new LinkedHashMap<String, StaticLayout>(256, .75f, true) {
    @Override protected boolean removeEldestEntry(Map.Entry<String, StaticLayout> e) { return size() > 300; }
  };

  /** A name under a card, on two lines at most, so the rows keep even spacing. A long one is set a little smaller, and only then cut short. */
  StaticLayout name(String s, int w) {
    return names.computeIfAbsent(w + "/" + s, k -> {
      type(30, semi, ink, Paint.Align.LEFT);
      TextPaint p = new TextPaint(text);      // its own, because the size varies
      StaticLayout t = name(s, w, p, false);
      if (t.getLineCount() <= 2) return t;
      String calm = calm(s);
      for (int size = 30; size >= 26; size -= 2) {
        p.setTextSize(size);
        t = name(calm, w, p, false);
        if (t.getLineCount() <= 2) return t;
      }
      return name(calm, w, p, true);
    });
  }
  private static StaticLayout name(String s, int w, TextPaint p, boolean cut) {
    StaticLayout.Builder b = StaticLayout.Builder.obtain(s, 0, s.length(), p, w).setIncludePad(false).setBreakStrategy(cut ? Layout.BREAK_STRATEGY_SIMPLE : Layout.BREAK_STRATEGY_BALANCED);
    return (cut ? b.setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END) : b).build();
  }

  /** A title in all capitals in ordinary ones, which take less room. Others stay as they are. */
  static String calm(String s) {
    if (!s.equals(s.toUpperCase(Locale.ROOT)) || s.equals(s.toLowerCase(Locale.ROOT))) return s;
    StringBuilder out = new StringBuilder();
    for (String word : s.toLowerCase(Locale.ROOT).split(" ")) {
      if (out.length() > 0) out.append(' ');
      if (out.length() > 0 && word.matches("a|an|and|at|for|in|of|on|or|the|to|with")) { out.append(word); continue; }
      boolean up = true;
      for (char ch : word.toCharArray()) { out.append(up ? Character.toUpperCase(ch) : ch); up = ch == '-' || ch == '(' || ch == '"'; }
    }
    return out.toString();
  }

  /** The height a name needs beyond its first line. */
  static int more(StaticLayout name) { return name.getLineBaseline(name.getLineCount() - 1) - name.getLineBaseline(0); }

  /** The color of a card's name: full strength when it's selected, softer when it isn't, so the selected one stands out. */
  int title(float lit) {
    int out = 0xFF;
    for (int s = 16; s >= 0; s -= 8) { int a = soft >> s & 255, b = ink >> s & 255; out = out << 8 | Math.round(a + (b - a) * lit); }
    return out;
  }

  /** Writes a name under a card whose bottom edge is at y, with the current type. */
  void write(Canvas c, StaticLayout name, float x, float y, float lit) {
    c.save();
    c.translate(x, y + 44 + DROP * lit - name.getLineBaseline(0));
    name.getPaint().setColor(text.getColor());
    name.draw(c);
    c.restore();
  }

  String fit(String s, float w) { return TextUtils.ellipsize(s, text, w, TextUtils.TruncateAt.END).toString(); }

  // Wrapping text is slow, so recent results are kept
  private final Map<String, StaticLayout> wrapped = new LinkedHashMap<String, StaticLayout>(48, .75f, true) {
    @Override protected boolean removeEldestEntry(Map.Entry<String, StaticLayout> e) { return size() > 32; }
  };

  StaticLayout lines(String s, int w, int max) {
    return wrapped.computeIfAbsent(text.getTextSize() + "/" + text.getTypeface().hashCode() + "/" + w + "/" + max + "/" + s, k -> wrap(s, w, max));
  }

  private StaticLayout wrap(String s, int w, int max) {
    return StaticLayout.Builder.obtain(s, 0, s.length(), text, w).setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(max).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build();
  }

  private void pillText(Canvas c, String s) {
    float mid = (W - PANEL * panelIn) / 2;      // the middle of what the side panel leaves uncovered
    type(30, semi, bg, Paint.Align.CENTER);
    float half = text.measureText(s) / 2 + Space.L;
    fill.setColor(ink);
    c.drawRoundRect(mid - half, H - Space.XL - 64, mid + half, H - Space.XL, 32, 32, fill);
    c.drawText(s, mid, H - Space.XL - 22, text);
  }

  private void panel(Canvas c) {
    final int left = Space.EDGE, right = PANEL - Space.EDGE, wide = right - left;
    c.save();
    c.translate(W - PANEL * panelIn, 0);
    c.save();
    c.clipRect(0, 0, PANEL, H);
    c.save();
    c.translate(PANEL * panelIn - W, 0);
    boolean glass = store.frosted && glass(c, panelVeiled);
    c.restore();
    if (!glass) { c.drawColor(bg); c.drawColor(panelVeil); }
    c.restore();
    // In line with the round buttons at the top of the main screen
    arrow(c, "Back", left, Space.XL, -90, backLit = lit(backLit, pick == 0), pick == 0);
    float y = Space.XL + Space.ROUND + Space.M;
    type(48, semi, ink, Paint.Align.LEFT);
    y += write(c, panelTitle, left, y, wide, 3) + Space.M;
    for (int i = 1; i < items.size(); i++) {
      Item it = items.get(i);
      boolean on = i == pick;
      if (it.apart) y += Space.M;
      // The highlight reaches past the words, so they stay in line with the title
      if (on) { fill.setColor(ink); c.drawRoundRect(left - Space.M, y, right + Space.M, y + Space.ROW, 16, 16, fill); }
      int words = !on ? ink : store.dark ? DARK_INK : LIGHT_INK;
      type(32, semi, words, Paint.Align.LEFT);
      c.drawText(it.name, left, y + 47, text);
      String value = on && carrying ? "\u2191 \u2193" : it.value;
      if (value != null) { type(32, medium, words, Paint.Align.RIGHT); c.drawText(value, right, y + 47, text); }
      y += Space.ROW;
    }
    // Notes are smaller, lighter and dimmer than anything that can be selected
    type(24, regular, note, Paint.Align.LEFT);
    if (shown == Panel.ABOUT) {
      y += Space.M + write(c, dated + NOTICE, left, y + Space.M, wide, 8) + Space.M;
      Pictures.Pic logo = pictures.asset("tmdb.png");
      if (logo != null) c.drawBitmap(logo.bitmap, null, new RectF(left, y, left + 247, y + 32), logo.paintPlain());
      type(24, regular, note, Paint.Align.LEFT);
      write(c, "Screensaver videos are Apple\u2019s, streamed from Apple.\n\nTop right icons are from Gentleface, MIT license. Copyright (c) 2026 Alexander Kiselev.", left, y + 32 + Space.M, wide, 8);
    }
    if (shown == Panel.ROWS)
      write(c, carrying ? "Up and down to move it. OK when done." : "OK turns a row on or off. To move one, hold OK.", left, y + Space.M, wide, 3);
    if (shown == Panel.CLEAR) write(c, "Empties the top row for good. It fills up again as you watch. To remove just one show, hold OK on it instead.", left, y + Space.M, wide, 5);
    if (shown == Panel.SAVER)
      write(c, "Plays Apple TV\u2019s videos when this screen sits idle. They stream from Apple, using 2 to 3 GB an hour, and stop after an hour. Any button ends it.", left, y + Space.M, wide, 6);
    if (shown == Panel.RESET)
      write(c, "Puts the app rows, the apps at the top and More apps back in their original order, brings back hidden items, and returns to automatic light and dark, the frosted background and the 12-hour clock. Recently watched, sounds and the screensaver stay as they are.", left, y + Space.M, wide, 8);
    if (shown == Panel.LOOK && store.mode == Store.AUTO) write(c, dated, left, y + Space.M, wide, 1);
    c.restore();
  }

  /** Writes wrapped text with the current type, and returns its height. */
  private int write(Canvas c, String s, float x, float y, int wide, int max) {
    StaticLayout t = lines(s, wide, max);
    c.save();
    c.translate(x, y);
    t.draw(c);
    c.restore();
    return t.getHeight();
  }
}
