package local.firestick.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/** When Amazon's home screen opens, puts ours in front of it. Does nothing until it is switched on. */
public class HomeService extends AccessibilityService {
  private static final String AMAZON = "com.amazon.tv.launcher.ui.", AMAZON_HOME = AMAZON + "HomeActivity_vNext", AMAZON_SETTINGS = AMAZON + "MainSettingsActivity";
  private static final long PASS = 4000, SOON = 700, STARTUP = 3 * 60_000L;
  /** Until this time, Amazon's home screen is allowed through, because someone picked it on ours, or picked Settings, which opens by way of it. */
  static volatile long letThroughUntil;
  /** Someone picked Amazon's home screen on ours, or Appstore, whose front page is part of it, and is still looking around it. */
  private static volatile boolean visiting;
  private long last = -SOON, screenAt;
  private String screen = "";

  private final Handler main = new Handler(Looper.getMainLooper());
  private final Runnable again = () -> { if (AMAZON_HOME.equals(screen) && !MainActivity.front && SystemClock.uptimeMillis() >= letThroughUntil) open(); };

  static void visit() { letThroughUntil = SystemClock.uptimeMillis() + 2 * PASS; visiting = true; }
  static void letThrough() { letThroughUntil = SystemClock.uptimeMillis() + PASS; }

  @Override protected void onServiceConnected() {
    // After a restart Amazon's home screen is up before this is
    if (SystemClock.elapsedRealtime() < STARTUP && !MainActivity.front) open();
  }

  @Override public void onAccessibilityEvent(AccessibilityEvent e) {
    // Amazon's settings live in the same app, so go by the exact screen
    if (e.getClassName() == null || !e.getClassName().toString().startsWith("com.amazon.tv.launcher.")) return;
    String was = screen;
    long now = SystemClock.uptimeMillis(), wasAt = screenAt;
    screen = e.getClassName().toString();
    screenAt = now;
    if (screen.equals(AMAZON_SETTINGS) && now >= letThroughUntil && now - last < 1500) {
      // Settings opened from somewhere else passes through Amazon's home screen, so ours has just covered it
      letThrough();
      try { startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception x) { Log.w(Store.TAG, "Couldn't open settings: " + x); }
      return;
    }
    if (screen.equals(AMAZON_SETTINGS)) letThroughUntil = 0;      // it has arrived, so the next one is a press of Home
    if (!screen.equals(AMAZON_HOME)) return;
    if (now < letThroughUntil) { if (visiting) letThroughUntil = Math.min(letThroughUntil, now + SOON); return; }
    // Pressed twice quickly, or reported twice. Look again once things settle
    if (now - last < SOON) { main.removeCallbacks(again); main.postDelayed(again, SOON); return; }
    // Its menu and pages are screens of their own, so coming back from one isn't a press of Home
    if (visiting && !was.equals(AMAZON_HOME) && !was.equals(AMAZON_SETTINGS) && now - wasAt < 60_000) return;
    visiting = false;
    open();
  }

  private void open() {
    last = SystemClock.uptimeMillis();
    try {
      startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    } catch (Exception x) { Log.w(Store.TAG, "Couldn't open the home screen: " + x); }
  }

  @Override public void onInterrupt() {}
}
