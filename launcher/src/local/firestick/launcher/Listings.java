package local.firestick.launcher;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** YouTube TV's channels, from the list it shares with the stick, with what's on now where the guide knows. The channels opened last come first, then those with a known program. */
final class Listings {
  static final String PERMISSION = "android.permission.READ_TV_LISTINGS";
  private static final int MAX = 12, RECENT = 6;

  static boolean allowed(Context ctx) { return ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED; }

  // Another app writes these links, so only YouTube TV's own watch pages are used
  private static final Pattern WATCH = Pattern.compile("tv\\.youtube\\.com/watch/[\\w-]+(\\?[\\w=&-]*)?");

  // Channels to leave out of the row for good, by their YouTube TV names, such as "AWE"
  private static final Set<String> SKIP = new HashSet<>(Arrays.<String>asList());

  // Your local stations whose names don't say which network they carry, in pairs: {"WXYZ", "ABC", "Channel 4", "NBC"}
  private static final String[] NETWORK = {};
  private static String label(String name) {
    for (int i = 0; i < NETWORK.length; i += 2) if (NETWORK[i].equals(name)) return name + " \u00b7 " + NETWORK[i + 1];
    return name;
  }

  /** Every channel's name, once the list has been read. */
  static volatile Set<String> names = new HashSet<>();

  /** Slow. Call it off the main thread. */
  static List<Show> now(Context ctx, String pkg, Guide guide, List<String> last, Set<String> hidden) {
    Show[] recent = new Show[Math.min(RECENT, last.size())];
    List<Show> row = new ArrayList<>(), on = new ArrayList<>(), plain = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    ContentResolver cr = ctx.getContentResolver();
    Set<String> logos = new HashSet<>(), pictures = new HashSet<>();
    try { logos.addAll(Arrays.asList(ctx.getAssets().list("logo"))); pictures.addAll(Arrays.asList(ctx.getAssets().list("img"))); } catch (IOException e) { /* names only */ }
    long t = System.currentTimeMillis();
    // This provider refuses filters from ordinary apps, so pick out the app's channels here
    String[] want = {TvContract.Channels._ID, TvContract.Channels.COLUMN_PACKAGE_NAME, TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA};
    try (Cursor c = cr.query(TvContract.Channels.CONTENT_URI, want, null, null, null)) {
      while (c != null && c.moveToNext()) {
        String name = c.getString(2);
        if (!pkg.equals(c.getString(1)) || name == null || name.isEmpty()) continue;
        name = name.trim();
        if (!seen.add(name) || SKIP.contains(name) || hidden.contains("yttv/" + name)) continue;      // a few are listed twice
        JSONObject slot = guide.on(name, t);
        Show s = new Show(slot == null ? label(name) : slot.optString("title"));
        s.channel = name;
        s.label = label(name);
        s.tune = TvContract.buildChannelUri(c.getLong(0)).toString();
        s.link = watch(c, 3);
        if (slot != null) { s.until = slot.optLong("end"); s.guess = slot.optBoolean("guess"); s.img = guide.art(slot); }
        // Shows the guide leaves out, such as talk shows and reruns, may have a picture inside the app
        String own = "own-" + Guide.plain(s.title) + ".jpg", known = "daytime-" + Guide.plain(s.title) + ".jpg";
        if (slot != null && pictures.contains(own)) s.img = own;      // your own picture wins
        if (slot != null && s.img == null && pictures.contains(known)) s.img = known;
        String logo = Guide.plain(name) + ".png";
        if (logos.contains(logo)) s.logo = logo;
        else if (s.img == null) s.face = name;
        int at = last.indexOf(name);
        if (at >= 0 && at < recent.length) recent[at] = s; else (slot != null ? on : plain).add(s);
      }
    } catch (Exception e) { Log.w(Store.TAG, "Couldn't read the channel list: " + e); }
    Log.i(Store.TAG, "listings: " + on.size() + " channels with a program on now, " + plain.size() + " without");
    if (!seen.isEmpty()) names = seen;
    for (Show s : recent) if (s != null) row.add(s);
    row.addAll(on);
    row.addAll(plain);
    return row.size() > MAX ? new ArrayList<>(row.subList(0, MAX)) : row;
  }

  /** YouTube TV's own page for a channel, or null. */
  private static String watch(Cursor c, int col) {
    try {
      String data = c.getType(col) == Cursor.FIELD_TYPE_BLOB ? new String(c.getBlob(col), "UTF-8") : c.getString(col);
      Matcher m = data == null ? null : WATCH.matcher(new JSONObject(data).optString("playbackDeepLinkUri"));
      return m != null && m.find() ? "https://" + m.group() : null;
    } catch (JSONException | java.io.UnsupportedEncodingException e) { return null; }
  }
}
