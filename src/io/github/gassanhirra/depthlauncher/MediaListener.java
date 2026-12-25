package io.github.gassanhirra.depthlauncher;

import android.content.ComponentName;
import android.service.notification.NotificationListenerService;

/**
 * Lets the home screen read active media sessions: the "Now playing" card, and keeping the TV awake
 * while a streaming app's video is paused (see {@link PausedGuard}). Android grants media sessions
 * to apps the user has given notification access. It reads no notifications.
 */
public class MediaListener extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        LanSync.start(this);
        PausedGuard.start(this, new ComponentName(this, MediaListener.class));
    }

    @Override
    public void onListenerDisconnected() {
        PausedGuard.stop();
        super.onListenerDisconnected();
    }
}
