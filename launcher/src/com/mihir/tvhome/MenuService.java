package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/** Lets the remote's MENU key open the Control Center from any app. */
public class MenuService extends AccessibilityService {
    static MenuService inst;
    private VoiceResults voice;
    private SleepTrim sleep;
    @Override protected void onServiceConnected() {
        inst = this;
        if (voice == null && "TPV".equalsIgnoreCase(android.os.Build.MANUFACTURER)) voice = new VoiceResults(this);
        if (sleep == null && !MainActivity.SONY) sleep = new SleepTrim(this);
    }
    @Override public void onDestroy() { inst = null; if (voice != null) { voice.stop(); voice = null; } if (sleep != null) { sleep.stop(); sleep = null; } super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (voice != null && e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) voice.window(e.getPackageName(), e.getClassName());
    }
    @Override public void onInterrupt() { }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        if (voice != null && voice.key(e)) return true;
        if (e.getKeyCode() != KeyEvent.KEYCODE_MENU) return false;
        android.util.Log.d("MenuSvc", "MENU action=" + e.getAction());
        if (e.getAction() == KeyEvent.ACTION_UP) {
            startActivity(new Intent(this, MainActivity.class)
                    .setAction("com.mihir.tvhome.TOGGLE_CC")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        return true;
    }
}
