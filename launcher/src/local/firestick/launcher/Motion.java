package local.firestick.launcher;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.view.animation.PathInterpolator;

/**
 * The five icons at the top, which move once when they're selected. Dark mode's turns from moon to sun and back when it's pressed.
 * Shapes, timing and easing are Gentleface's animated icons search-scan, sliders-move, settings-ratchet, home-write and sun-moon
 * (@gentleface/animated 0.10.1, MIT, see icons-LICENSE.txt), drawn here because Android can't play animated SVG files.
 * Times are the files' own, in milliseconds, starting where the movement does.
 */
final class Motion {
  static final int SEARCH = 0, SLIDERS = 1, GEAR = 2, HOME = 3, THEME = 4;
  private static final int[] FROM = {300, 300, 300, 249}, TO = {2601, 2349, 2001, 2285};
  private static final int DARKER = 699, DARKER_END = 1699, LIGHTER = 2299, LIGHTER_END = 3101;

  private static final PathInterpolator EVEN = null, SWAY = new PathInterpolator(.37f, 0, .63f, 1), OUT = new PathInterpolator(.15f, .75f, .25f, 1),
      IN = new PathInterpolator(.6f, 0, .9f, .4f), GLIDE = new PathInterpolator(.6f, 0, .25f, 1);

  /** One value over time: v[i] at t[i], reached with ease[i - 1]. */
  private static float at(float now, float[] t, float[] v, PathInterpolator... ease) {
    if (now <= t[0]) return v[0];
    for (int i = 1; i < t.length; i++) if (now < t[i]) {
      float part = (now - t[i - 1]) / (t[i] - t[i - 1]);
      if (ease[i - 1] != EVEN) part = ease[i - 1].getInterpolation(part);
      return v[i - 1] + (v[i] - v[i - 1]) * part;
    }
    return v[v.length - 1];
  }

  private static float[] times(float length, float... keys) { for (int i = 0; i < keys.length; i++) keys[i] *= length; return keys; }

  private static final float[] SCAN_T = times(3000, .1f, .233f, .367f, .5f, .633f, .767f, .867f), SCAN_X = {0, -1, 1, 1, -1, -.6f, 0}, SCAN_Y = {0, -1, -1, 1, 1, -.6f, 0};
  private static final float[] KNOB_T = times(3000, .1f, .333f, .5f, .733f), KNOB_X = {10.5f, 5, 5, 10.5f}, KNOB2_T = times(3000, .15f, .383f, .55f, .783f), KNOB2_X = {5.5f, 10.5f, 10.5f, 5.5f};
  private static final float[] TURN_T = times(3000, .1f, .133f, .2f, .253f, .34f, .407f, .46f, .547f, .613f, .667f), TURN = {0, -5, 66, 60, 55, 126, 120, 115, 186, 180};
  private static final float[] HUB_T = times(3000, .133f, .18f, .253f, .34f, .387f, .46f, .547f, .593f, .667f), HUB = {2, 1.65f, 2, 2, 1.65f, 2, 2, 1.65f, 2};

  private static final float[] SUN = {6.346f,4.731f, 5.093f,5.253f,4.346f,6.552f,4.526f,7.898f, 4.707f,9.244f,5.768f,10.301f,7.115f,10.475f, 8.461f,10.65f,9.757f,9.898f,10.274f,8.642f, 10.736f,7.52f,10.477f,6.23f,9.617f,5.374f, 8.757f,4.518f,7.466f,4.264f,6.346f,4.731f};
  private static final float[] MOON = {5.5f,2, 2.787f,3.13f,1.171f,5.94f,1.556f,8.853f, 1.942f,11.766f,4.234f,14.058f,7.147f,14.444f, 10.06f,14.829f,12.87f,13.213f,14,10.5f, 11.61f,11.103f,9.08f,10.405f,7.337f,8.663f, 5.595f,6.92f,4.897f,4.39f,5.5f,2.001f};
  // Each ray: its outer end, its inner end
  private static final float[][] RAYS = {{7.5f,1.5f,7.5f,2.5f}, {12.5f,2.5f,11.5f,3.5f}, {13.5f,7.5f,12.5f,7.5f}, {12.5f,12.5f,11.5f,11.5f}, {7.5f,13.5f,7.5f,12.5f}, {2.5f,12.5f,3.5f,11.5f}, {1.5f,7.5f,2.5f,7.5f}, {2.5f,2.5f,3.5f,3.5f}};
  private static final float[] RAY_OUT = times(3800, .184f, .193f, .203f, .212f, .221f, .23f, .239f, .249f), RAY_BACK = times(3800, .683f, .674f, .664f, .655f, .646f, .637f, .628f, .618f);
  private static final float RAY_IN_MS = 281, RAY_BACK_MS = 321;

  private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path gear = new Path(), home = new Path(), part = new Path(), shape = new Path();
  private final PathMeasure along;
  private int playing = -1;
  private boolean darker;       // which way the last one goes
  private long began;

  Motion() {
    pen.setStyle(Paint.Style.STROKE);
    pen.setStrokeWidth(1.001f);
    pen.setStrokeCap(Paint.Cap.ROUND);
    pen.setStrokeJoin(Paint.Join.ROUND);
    curves(gear, 7.5f,1.5f, "L8 1.5C8.276 1.5 8.5 1.724 8.5 2L8.5 3.5C9.248 3.636 9.942 3.983 10.5 4.5L12 3.5C12.456 4.098 12.795 4.777 13 5.5L11.5 6.5C11.669 7.156 11.669 7.844 11.5 8.5L13 9.5C12.795 10.223 12.456 10.902 12 11.5L10.5 10.5C9.942 11.017 9.248 11.364 8.5 11.5L8.5 13C8.5 13.276 8.276 13.5 8 13.5L7 13.5C6.724 13.5 6.5 13.276 6.5 13L6.5 11.5C5.752 11.364 5.058 11.017 4.5 10.5L3 11.5C2.544 10.902 2.205 10.223 2 9.5L3.5 8.5C3.331 7.844 3.331 7.156 3.5 6.5L2 5.5C2.205 4.777 2.544 4.098 3 3.5L4.5 4.5C5.058 3.983 5.752 3.636 6.5 3.5L6.5 2C6.5 1.724 6.724 1.5 7 1.5L7.5 1.5");
    curves(home, 2.5f,10, "L2.5 7.5C2.5 6.86 2.754 6.246 3.207 5.793L6.439 2.561C7.025 1.975 7.975 1.975 8.561 2.561L11.793 5.793C12.246 6.246 12.5 6.86 12.5 7.5L12.5 12C12.5 12.828 11.828 13.5 11 13.5L10 13.5C9.724 13.5 9.5 13.276 9.5 13L9.5 10C9.5 9.724 9.276 9.5 9 9.5L6 9.5C5.724 9.5 5.5 9.724 5.5 10L5.5 13C5.5 13.276 5.276 13.5 5 13.5L4 13.5C3.172 13.5 2.5 12.828 2.5 12L2.5 10");
    along = new PathMeasure(home, false);
  }

  /** Lines (L) and curves (C) from an SVG path, closed at the end. */
  private static void curves(Path p, float x, float y, String d) {
    p.moveTo(x, y);
    for (String s : d.split("(?=[LC])")) {
      if (s.isEmpty()) continue;
      String[] n = s.substring(1).split(" ");
      float[] v = new float[n.length];
      for (int i = 0; i < v.length; i++) v[i] = Float.parseFloat(n[i]);
      if (s.charAt(0) == 'L') p.lineTo(v[0], v[1]); else p.cubicTo(v[0], v[1], v[2], v[3], v[4], v[5]);
    }
    p.close();
  }

  /** Starts an icon's movement. The last one only moves by theme(). */
  void play(int icon, long now) { if (icon < THEME) { playing = icon; began = now; } }
  /** Turns the sun into the moon, or back. */
  void theme(boolean toMoon, long now) { playing = THEME; darker = toMoon; began = now; }
  void stop() { playing = -1; }

  /** Draws an icon in a box of the given size around cx, cy. True while it's moving. */
  boolean draw(Canvas c, int icon, boolean dark, float cx, float cy, float size, int color, long now) {
    float t = 0;
    boolean moving = playing == icon;
    if (moving) {
      int from = icon < THEME ? FROM[icon] : darker ? DARKER : LIGHTER, to = icon < THEME ? TO[icon] : darker ? DARKER_END : LIGHTER_END;
      t = from + (now - began);
      if (t >= to) { moving = false; playing = -1; t = 0; }
    }
    pen.setColor(color);
    c.save();
    c.translate(cx - size / 2, cy - size / 2);
    c.scale(size / 16, size / 16);
    switch (icon) {
      case SEARCH: search(c, t); break;
      case SLIDERS: sliders(c, t); break;
      case GEAR:
        c.drawCircle(7.5f, 7.5f, at(t, HUB_T, HUB, IN, SWAY, EVEN, IN, SWAY, EVEN, IN, SWAY), pen);
        c.rotate(at(t, TURN_T, TURN, SWAY, OUT, SWAY, SWAY, OUT, SWAY, SWAY, OUT, SWAY), 7.5f, 7.5f);
        c.drawPath(gear, pen);
        break;
      case HOME: home(c, t); break;
      default: theme(c, moving ? t : dark ? 0 : DARKER_END);     // dark mode shows the sun, for going back to light
    }
    c.restore();
    return moving;
  }

  private void search(Canvas c, float t) {
    c.translate(at(t, SCAN_T, SCAN_X, SWAY, SWAY, SWAY, SWAY, SWAY, SWAY), at(t, SCAN_T, SCAN_Y, SWAY, SWAY, SWAY, SWAY, SWAY, SWAY));
    c.drawCircle(6.5f, 6.5f, 5, pen);
    c.drawLine(10.04f, 10.04f, 14.5f, 14.5f, pen);
    if (t <= 801 || t >= 1800) return;
    // The shine inside the glass: a quarter circle that grows from its start, then leaves the same way
    float start = 0, end = 1;
    if (t < 1200) end = Math.min(1, 1.05f * OUT.getInterpolation((t - 801) / 399));
    else { float p = IN.getInterpolation((t - 1200) / 600); start = p; end = Math.min(1, 1.05f); }
    c.drawArc(3.5f, 3.5f, 9.5f, 9.5f, 180 + 90 * start, 90 * (end - start), false, pen);
  }

  private void sliders(Canvas c, float t) {
    rail(c, 4.5f, at(t, KNOB_T, KNOB_X, GLIDE, EVEN, GLIDE));
    rail(c, 11.5f, at(t, KNOB2_T, KNOB2_X, GLIDE, EVEN, GLIDE));
  }

  private void rail(Canvas c, float y, float knob) {
    c.drawLine(2.5f, y, knob - 2, y, pen);
    c.drawLine(knob + 2, y, 13.5f, y, pen);
    c.drawCircle(knob, y, 2, pen);
  }

  private void home(Canvas c, float t) {
    float start = 0, end = 1;
    if (t > 249 && t < 699) start = IN.getInterpolation((t - 249) / 450);
    else if (t >= 699 && t < 850) return;
    else if (t >= 850 && t < 2285) end = Math.min(1, 1.05f * GLIDE.getInterpolation((t - 850) / 1435));
    if (start == 0 && end == 1) { c.drawPath(home, pen); return; }
    part.rewind();
    along.getSegment(start * along.getLength(), end * along.getLength(), part, true);
    c.drawPath(part, pen);
  }

  private void theme(Canvas c, float t) {
    for (int i = 0; i < 8; i++) {
      float in = t < 2000 ? IN.getInterpolation(clamp((t - RAY_OUT[i]) / RAY_IN_MS)) : 1 - OUT.getInterpolation(clamp((t - RAY_BACK[i]) / RAY_BACK_MS));
      if (in >= 1) continue;
      float[] ray = RAYS[i];
      c.drawLine(ray[0] + (ray[2] - ray[0]) * in, ray[1] + (ray[3] - ray[1]) * in, ray[2], ray[3], pen);
    }
    float moon = t < 2000 ? GLIDE.getInterpolation(clamp((t - 901) / 798)) : 1 - GLIDE.getInterpolation(clamp((t - 2299) / 802));
    shape.rewind();
    shape.moveTo(mix(0, moon), mix(1, moon));
    for (int i = 2; i < SUN.length; i += 6) shape.cubicTo(mix(i, moon), mix(i + 1, moon), mix(i + 2, moon), mix(i + 3, moon), mix(i + 4, moon), mix(i + 5, moon));
    c.drawPath(shape, pen);
  }

  private static float mix(int i, float moon) { return SUN[i] + (MOON[i] - SUN[i]) * moon; }
  private static float clamp(float f) { return Math.max(0, Math.min(1, f)); }
}
