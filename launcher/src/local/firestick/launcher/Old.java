package local.firestick.launcher;

import android.animation.ValueAnimator;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.provider.Settings;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Stands in for what Android 7 is missing. The first Fire TV Stick 4K runs it (Fire OS 6). */
final class Old {
  // ---- Dates. java.time only came with Android 8, so nothing here uses it ----

  private static SimpleDateFormat format(String pattern, TimeZone zone) {
    SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
    f.setTimeZone(zone);
    f.setLenient(false);
    return f;
  }

  /** The time now, like 2026-12-29T19:10:40.123Z. */
  static String stamp() { return format("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", TimeZone.getTimeZone("UTC")).format(new Date()); }

  /** Reads a time with its zone, like 2026-12-29T19:10:40.123Z or 2026-12-29T19:10:40+00:00. */
  static long time(String stamp) {
    try { return format("yyyy-MM-dd'T'HH:mm:ssXXX", TimeZone.getTimeZone("UTC")).parse(stamp.replaceFirst("\\.\\d+", "")).getTime(); }
    catch (ParseException e) { throw new IllegalArgumentException("odd time"); }
  }

  /** A day there, like 2026-12-29, this many days or months before today. */
  static String day(TimeZone zone, int field, int before) {
    Calendar c = Calendar.getInstance(zone, Locale.US);
    c.add(field, -before);
    return format("yyyy-MM-dd", zone).format(c.getTime());
  }

  /** Days since 1970 at the start of the local day that contains t. */
  static long epochDay(long t) { return Math.floorDiv(t + TimeZone.getDefault().getOffset(t), 86_400_000L); }

  // ---- Settings ----

  static boolean animations(Context ctx) {
    return Build.VERSION.SDK_INT >= 26 ? ValueAnimator.areAnimatorsEnabled() : Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1) != 0;
  }

  static boolean listens(Context ctx, ComponentName service) {
    if (Build.VERSION.SDK_INT >= 27) return ctx.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(service);
    String all = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
    if (all != null) for (String one : all.split(":")) if (service.equals(ComponentName.unflattenFromString(one))) return true;
    return false;
  }

  // ---- Drawing ----

  /** Android's own font only has a medium between regular and bold, and Android 9 picks that for 600 too. */
  static Typeface weight(int w) {
    return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.DEFAULT, w, false)
        : w >= 700 ? Typeface.DEFAULT_BOLD : w >= 500 ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT;
  }

  /** Pictures kept by the graphics chip, where there is such a thing. */
  static void quick(BitmapFactory.Options o) { if (Build.VERSION.SDK_INT >= 26) o.inPreferredConfig = Bitmap.Config.HARDWARE; }

  /** An icon's two layers if it comes in layers, otherwise null. */
  static Drawable[] layers(Drawable d) {
    if (Build.VERSION.SDK_INT < 26 || !(d instanceof AdaptiveIconDrawable)) return null;
    return new Drawable[] {((AdaptiveIconDrawable) d).getBackground(), ((AdaptiveIconDrawable) d).getForeground()};
  }

  /** Before Android 9 only text can have a shadow layer while the graphics chip draws, so boxes need shadow() instead. */
  static final boolean NO_SHADOWS = Build.VERSION.SDK_INT < 28;
  private static final int REACH = 48, KEEP = 40, SIDE = 2 * (REACH + KEEP) + 1;
  static final int GLOW = 14;       // how far the light around the selected card reaches in dark mode. Kept tight on purpose
  private static final Bitmap[] shades = new Bitmap[2];
  private static final Paint shadePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
  private static final android.graphics.ColorFilter WHITE = new android.graphics.PorterDuffColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);
  private static final Rect from = new Rect();
  private static final RectF to = new RectF();

  /** The same shadow as setShadowLayer(24, 0, 8), or a white glow all round, painted once and then stretched around a w by h box at 0,0. */
  static void shadow(Canvas c, float w, float h, int alpha, boolean white) {
    Bitmap shade = shades[white ? 1 : 0];
    if (shade == null) {
      Bitmap b = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
      Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
      p.setMaskFilter(new BlurMaskFilter(white ? GLOW : 24, BlurMaskFilter.Blur.NORMAL));
      new Canvas(b).drawRoundRect(REACH, REACH, SIDE - REACH, SIDE - REACH, 15, 15, p);
      shades[white ? 1 : 0] = shade = b;
    }
    shadePaint.setAlpha(alpha);
    shadePaint.setColorFilter(white ? WHITE : null);
    // Corners as they are, edges stretched from the one row or column in the middle. The middle itself is always covered
    for (int i = 0; i < 9; i++) if (i != 4) {
      int col = i % 3, row = i / 3, n = REACH + KEEP;
      from.set(col == 0 ? 0 : col == 1 ? n : n + 1, row == 0 ? 0 : row == 1 ? n : n + 1, col == 0 ? n : col == 1 ? n + 1 : SIDE, row == 0 ? n : row == 1 ? n + 1 : SIDE);
      to.set(col == 0 ? -REACH : col == 1 ? KEEP : w - KEEP, row == 0 ? -REACH : row == 1 ? KEEP : h - KEEP, col == 0 ? KEEP : col == 1 ? w - KEEP : w + REACH, row == 0 ? KEEP : row == 1 ? h - KEEP : h + REACH);
      if (!white) to.offset(0, 8);
      c.drawBitmap(shade, from, to, shadePaint);
    }
  }
}
