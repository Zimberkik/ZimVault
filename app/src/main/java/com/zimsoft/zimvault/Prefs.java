package com.zimsoft.zimvault;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * PIN хранится как SHA-256(pin + salt), сам PIN нигде не лежит.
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

    public boolean hasPin() {
        return sp.contains("pin") && sp.contains("salt");
    }

    public void setPin(String pin) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        sp.edit()
                .putString("salt", toHex(salt))
                .putString("pin", hash(pin, salt))
                .apply();
    }

    public boolean checkPin(String pin) {
        String saltHex = sp.getString("salt", null);
        String stored = sp.getString("pin", null);
        if (saltHex == null || stored == null) return false;
        return stored.equals(hash(pin, fromHex(saltHex)));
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

    // ------------------------------------------- пароль переживает удаление

    /** Дублируем хеш пароля в папку сейфа: после переустановки он вернётся. */
    public void mirrorTo(java.io.File vault) {
        try {
            if (!hasPin()) return;
            String s = sp.getString("salt", "") + ":" + sp.getString("pin", "");
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(new java.io.File(vault, ".pin"))) {
                os.write(s.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }

    /** Свежая установка: забираем пароль из папки сейфа. */
    public boolean restoreFrom(java.io.File vault) {
        if (hasPin()) return false;
        try {
            java.io.File f = new java.io.File(vault, ".pin");
            if (!f.exists()) return false;
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < b.length) {
                    int n = in.read(b, off, b.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            }
            String s = new String(b, StandardCharsets.UTF_8).trim();
            int i = s.indexOf(':');
            if (i <= 0) return false;
            sp.edit()
                    .putString("salt", s.substring(0, i))
                    .putString("pin", s.substring(i + 1))
                    .apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String hash(String pin, byte[] salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            md.update(pin.getBytes(StandardCharsets.UTF_8));
            return toHex(md.digest());
        } catch (Exception e) {
            return "";
        }
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static byte[] fromHex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }
}
