package com.zimsoft.zimvault;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Мелкие UI-помощники: все окна и подписи — наши, без системных. */
public class Ui {

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** Всплывающая подпись в стиле приложения вместо системного тоста. */
    public static void toast(Context c, String s) {
        if (!(c instanceof Activity)) {
            Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
            return;
        }
        Activity a = (Activity) c;
        if (a.isFinishing()) return;

        ViewGroup content = a.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) {
            Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
            return;
        }
        FrameLayout root = (FrameLayout) content;

        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(a.getColor(R.color.text));
        t.setTextSize(13f);
        t.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 10));

        GradientDrawable g = new GradientDrawable();
        g.setColor(a.getColor(R.color.surface2));
        g.setCornerRadius(dp(a, 14));
        g.setStroke(dp(a, 1), a.getColor(R.color.stroke));
        t.setBackground(g);
        t.setElevation(dp(a, 8));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(a, 96);
        root.addView(t, lp);

        t.setAlpha(0f);
        t.animate().alpha(1f).setDuration(140).withEndAction(() ->
                t.animate().alpha(0f).setStartDelay(1500).setDuration(220)
                        .withEndAction(() -> {
                            try {
                                root.removeView(t);
                            } catch (Exception ignored) { }
                        }).start()
        ).start();
    }

    public static Dialog busy(Context c, String msg) {
        return Sheet.progress(c, msg);
    }

    public static void result(Context c, String title, String msg) {
        Sheet.info(c, title, msg, "Понятно");
    }

    public static void confirm(Context c, String title, String msg, Runnable ok) {
        Sheet.confirm(c, title, msg, "Да", ok);
    }

    public static void confirm(Context c, String title, String msg, String okText, Runnable ok) {
        Sheet.confirm(c, title, msg, okText, ok);
    }

    public static void input(Context c, String title, String hint, String prefill, Consumer<String> ok) {
        Sheet.input(c, title, hint, prefill, ok);
    }

    public static void list(Context c, String title, String[] items, IntConsumer pick) {
        Sheet.list(c, title, items, pick);
    }

    /** Открыть свой же экран — без мелькания заглушки. */
    public static void openInternal(Activity a, android.content.Intent i) {
        App.internalNav = true;
        a.startActivity(i);
    }
}
