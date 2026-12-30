package local.firestick.launcher;

import android.service.notification.NotificationListenerService;

/**
 * Android only lets an app see what others are playing if it has notification access, which needs a service like this one.
 * We don't want the notifications themselves, so it disconnects at once and never receives any. See Watching.
 */
public class AccessService extends NotificationListenerService {
  @Override public void onListenerConnected() {
    requestUnbind();
    Startup.begin(getApplicationContext());      // it's connected after a restart too
  }
}
