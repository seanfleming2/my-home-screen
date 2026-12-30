package local.firestick.launcher;

/** Sunrise and sunset at home (set PLACE, LAT and LON to yours; west is negative), worked out from the date with the standard sunrise equation. Nothing is looked up online. */
final class Sun {
  static final String PLACE = "New York";
  private static final double LAT = 40.71, LON = -74.01, DAY = 86_400_000;

  private static double sin(double deg) { return Math.sin(Math.toRadians(deg)); }
  private static double cos(double deg) { return Math.cos(Math.toRadians(deg)); }

  /** Sunrise and sunset, in milliseconds, for the local day that contains t. */
  static long[] times(long t) {
    double j = Old.epochDay(t) - 10957 - LON / 360;
    double m = 357.5291 + .98560028 * j, l = m + 1.9148 * sin(m) + .02 * sin(2 * m) + .0003 * sin(3 * m) + 282.9372;
    double noon = j + .0053 * sin(m) - .0069 * sin(2 * l), tilt = Math.toDegrees(Math.asin(sin(l) * sin(23.4397)));
    double half = Math.toDegrees(Math.acos((sin(-.833) - sin(LAT) * sin(tilt)) / (cos(LAT) * cos(tilt)))) / 360;
    return new long[] {Math.round((noon - half + 10957.5) * DAY), Math.round((noon + half + 10957.5) * DAY)};
  }

  static boolean night(long t) { long[] s = times(t); return t < s[0] || t >= s[1]; }

  static long nextChange(long t) {
    long[] s = times(t);
    return t < s[0] ? s[0] : t < s[1] ? s[1] : times(t + (long) DAY)[0];
  }
}
