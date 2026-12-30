package local.firestick.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

/**
 * Opens our screen once when the stick has restarted. Only for Android before 10, which allows it. On newer sticks HomeService does this.
 * Android's own message about a restart took 3 minutes to arrive on the first Fire TV Stick 4K. With notification access the stick
 * starts AccessService after half a minute, so that counts as the sign, and the message is only for when there's no such access.
 */
public class Startup extends BroadcastReceiver {
  private static final long LATE = 90_000, WAIT = 5000;      // LATE: after this someone may be watching something

  @Override public void onReceive(Context ctx, Intent i) {
    if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) begin(ctx.getApplicationContext());
  }

  /** Amazon's home screen opens about 2 seconds after this and would cover ours, so waits for that, then opens ours. */
  static void begin(Context ctx) {
    if (Build.VERSION.SDK_INT >= 29 || SystemClock.elapsedRealtime() > LATE || MainActivity.front || done(ctx)) return;
    ctx.getSharedPreferences("startup", Context.MODE_PRIVATE).edit().putInt("boot", boot(ctx)).apply();
    Handler main = new Handler(Looper.getMainLooper());
    main.postDelayed(() -> open(ctx), WAIT);
    main.postDelayed(() -> open(ctx), 2 * WAIT);
  }

  private static void open(Context ctx) {
    if (MainActivity.seen) return;      // never over an app someone has opened from it since
    Log.i(Store.TAG, "opening " + SystemClock.elapsedRealtime() / 1000 + " s after a restart");
    try { ctx.startActivity(new Intent(ctx, MainActivity.class).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
    catch (RuntimeException e) { Log.w(Store.TAG, "Couldn't open at startup: " + e); }
  }

  private static int boot(Context ctx) { return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.BOOT_COUNT, -1); }
  /** Whether it already opened since this restart. */
  private static boolean done(Context ctx) { int n = boot(ctx); return n != -1 && ctx.getSharedPreferences("startup", Context.MODE_PRIVATE).getInt("boot", -2) == n; }
}
