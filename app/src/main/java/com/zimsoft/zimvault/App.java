package com.zimsoft.zimvault;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

/**
 * Держит флаг разблокировки и решает, когда снова требовать PIN.
 */
public class App extends Application {

    /** Сколько можно быть в фоне, прежде чем снова спросить вход. Пока приложением пользуешься — не блокируется вообще. */
    public static final long GRACE_MS = 300000L;

    public static volatile boolean unlocked = false;

    /** true — прямо сейчас открываем свой же экран, заглушка не нужна. */
    public static volatile boolean internalNav = false;

    private static long bgAt = 0L;
    private static int started = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { }

            @Override public void onActivityStarted(Activity a) {
                started++;
                if (started == 1 && bgAt > 0 && System.currentTimeMillis() - bgAt > GRACE_MS) {
                    unlocked = false;
                    // вместе с блокировкой забываем ключ и стираем расшифрованные копии
                    Crypto.lock();
                    Names.clearCache();
                    Vault.clearCache(App.this);
                }
            }

            @Override public void onActivityResumed(Activity a) { }

            @Override public void onActivityPaused(Activity a) { }

            @Override public void onActivityStopped(Activity a) {
                started = Math.max(0, started - 1);
                if (started == 0) bgAt = System.currentTimeMillis();
            }

            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }

            @Override public void onActivityDestroyed(Activity a) { }
        });
    }
}
