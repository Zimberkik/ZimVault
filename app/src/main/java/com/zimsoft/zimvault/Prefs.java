package com.zimsoft.zimvault;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Настройки сейфа.
 * Пароль здесь не хранится и нигде не дублируется: единственная проверка пароля —
 * расшифровка ключа сейфа (.zimkey). AES-GCM не откроет ключ с неверным паролем,
 * поэтому отдельный отпечаток пароля не нужен и только выдавал бы его перебором.
 */
public class Prefs {

    private static final String NAME = "vault_prefs";
    private static Prefs instance;

    private final SharedPreferences sp;

    private Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static synchronized Prefs get(Context c) {
        if (instance == null) instance = new Prefs(c);
        return instance;
    }

    public boolean biometric() {
        return sp.getBoolean("bio", true);
    }

    public void setBiometric(boolean on) {
        sp.edit().putBoolean("bio", on).apply();
    }

    // ------------------------------------------------- запоминание места

    public String getString(String key, String def) {
        return sp.getString(key, def);
    }

    public void setString(String key, String value) {
        sp.edit().putString(key, value).apply();
    }

    public int getInt(String key, int def) {
        return sp.getInt(key, def);
    }

    public void setInt(String key, int value) {
        sp.edit().putInt(key, value).apply();
    }

    public void remove(String key) {
        sp.edit().remove(key).apply();
    }
}
