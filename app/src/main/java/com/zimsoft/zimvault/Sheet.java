package com.zimsoft.zimvault;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Наши собственные окна вместо системных AlertDialog:
 * тёмная карточка, скругления, свои кнопки и своя клавиатура.
 */
public class Sheet {

    private static int dp(Context c, float v) {
        return Ui.dp(c, v);
    }

    private static Dialog create(Context c, View content) {
        Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(content);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.62f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        d.setOnShowListener(x -> {
            Window win = d.getWindow();
            if (win != null) {
                int width = (int) (c.getResources().getDisplayMetrics().widthPixels * 0.92f);
                win.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
            }
        });
        return d;
    }

    private static LinearLayout card(Context c) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(c, 18), dp(c, 18), dp(c, 18), dp(c, 12));

        GradientDrawable g = new GradientDrawable();
        g.setColor(c.getColor(R.color.surface));
        g.setCornerRadius(dp(c, 22));
        g.setStroke(dp(c, 1), c.getColor(R.color.stroke));
        root.setBackground(g);
        return root;
    }

    private static TextView title(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(c.getColor(R.color.text));
        t.setTextSize(17f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static TextView message(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(c.getColor(R.color.text_dim));
        t.setTextSize(14f);
        t.setLineSpacing(dp(c, 3), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 8);
        t.setLayoutParams(lp);
        return t;
    }

    private static LinearLayout buttons(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 14);
        row.setLayoutParams(lp);
        return row;
    }

    private static TextView button(Context c, String text, boolean primary, Runnable onClick) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(14f);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setTextColor(primary ? c.getColor(R.color.accent) : c.getColor(R.color.text_dim));
        t.setPadding(dp(c, 18), dp(c, 11), dp(c, 18), dp(c, 11));
        t.setGravity(Gravity.CENTER);
        t.setClickable(true);

        GradientDrawable g = new GradientDrawable();
        g.setColor(primary ? c.getColor(R.color.accent_dark) : Color.TRANSPARENT);
        g.setCornerRadius(dp(c, 12));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), g, null));

        t.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(c, 6);
        t.setLayoutParams(lp);
        return t;
    }

    // ---------------------------------------------------------------- окна

    public static Dialog info(Context c, String titleText, String messageText, String okText) {
        LinearLayout root = card(c);
        root.addView(title(c, titleText));
        root.addView(message(c, messageText));

        Dialog[] holder = new Dialog[1];
        LinearLayout row = buttons(c);
        row.addView(button(c, okText, true, () -> {
            if (holder[0] != null) holder[0].dismiss();
        }));
        root.addView(row);

        Dialog d = create(c, root);
        holder[0] = d;
        d.show();
        return d;
    }

    public static Dialog confirm(Context c, String titleText, String messageText,
                                 String okText, Runnable onOk) {
        LinearLayout root = card(c);
        root.addView(title(c, titleText));
        root.addView(message(c, messageText));

        Dialog[] holder = new Dialog[1];
        LinearLayout row = buttons(c);
        row.addView(button(c, "Отмена", false, () -> {
            if (holder[0] != null) holder[0].dismiss();
        }));
        row.addView(button(c, okText, true, () -> {
            if (holder[0] != null) holder[0].dismiss();
            onOk.run();
        }));
        root.addView(row);

        Dialog d = create(c, root);
        holder[0] = d;
        d.show();
        return d;
    }

    public static Dialog list(Context c, String titleText, String[] items, IntConsumer onPick) {
        LinearLayout root = card(c);
        if (titleText != null) root.addView(title(c, titleText));

        ScrollView sv = new ScrollView(c);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box);

        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        svlp.topMargin = dp(c, 10);
        if (items.length > 7) {
            svlp.height = (int) (c.getResources().getDisplayMetrics().heightPixels * 0.5f);
        }
        root.addView(sv, svlp);

        Dialog[] holder = new Dialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView row = new TextView(c);
            row.setText(items[i]);
            row.setTextSize(15f);
            row.setTextColor(c.getColor(R.color.text));
            row.setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 14));

            GradientDrawable g = new GradientDrawable();
            g.setColor(c.getColor(R.color.surface2));
            g.setCornerRadius(dp(c, 12));
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), g, null));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(c, 6);
            row.setLayoutParams(lp);

            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                onPick.accept(idx);
            });
            box.addView(row);
        }

        LinearLayout row = buttons(c);
        row.addView(button(c, "Отмена", false, () -> {
            if (holder[0] != null) holder[0].dismiss();
        }));
        root.addView(row);

        Dialog d = create(c, root);
        holder[0] = d;
        d.show();
        return d;
    }

    public static Dialog input(Context c, String titleText, String hint, String prefill,
                               Consumer<String> onOk) {
        LinearLayout root = card(c);
        root.addView(title(c, titleText));

        EditText field = new EditText(c);
        field.setHint(hint);
        field.setHintTextColor(c.getColor(R.color.text_dim));
        field.setTextColor(c.getColor(R.color.text));
        field.setTextSize(16f);
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        field.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));

        GradientDrawable fg = new GradientDrawable();
        fg.setColor(c.getColor(R.color.surface2));
        fg.setCornerRadius(dp(c, 12));
        fg.setStroke(dp(c, 1), c.getColor(R.color.stroke));
        field.setBackground(fg);

        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(c, 10);
        root.addView(field, flp);

        field.setText(prefill == null ? "" : prefill);

        Dialog[] holder = new Dialog[1];
        LinearLayout row = buttons(c);
        row.addView(button(c, "Отмена", false, () -> {
            if (holder[0] != null) holder[0].dismiss();
        }));
        row.addView(button(c, "Готово", true, () -> {
            String s = field.getText() == null ? "" : field.getText().toString().trim();
            if (s.isEmpty()) return;
            if (holder[0] != null) holder[0].dismiss();
            onOk.accept(s);
        }));
        root.addView(row);

        Dialog d = create(c, root);
        holder[0] = d;
        d.show();
        return d;
    }

    /** Ввод пароля: символы скрыты, есть кнопка «показать». */
    public static Dialog secret(Context c, String titleText, String messageText, String hint,
                                Consumer<String> onOk) {
        LinearLayout root = card(c);
        root.addView(title(c, titleText));
        if (messageText != null) root.addView(message(c, messageText));

        EditText field = new EditText(c);
        field.setHint(hint);
        field.setHintTextColor(c.getColor(R.color.text_dim));
        field.setTextColor(c.getColor(R.color.text));
        field.setTextSize(16f);
        field.setSingleLine(true);
        field.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);

        GradientDrawable fg = new GradientDrawable();
        fg.setColor(c.getColor(R.color.surface2));
        fg.setCornerRadius(dp(c, 12));
        fg.setStroke(dp(c, 1), c.getColor(R.color.stroke));
        field.setBackground(fg);

        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(c, 10);
        root.addView(field, flp);

        TextView eye = new TextView(c);
        eye.setText("👁 Показать пароль");
        eye.setTextSize(13f);
        eye.setTextColor(c.getColor(R.color.text_dim));
        eye.setPadding(0, dp(c, 8), 0, 0);
        eye.setClickable(true);

        final boolean[] hidden = {true};
        eye.setOnClickListener(v -> {
            hidden[0] = !hidden[0];
            int base = android.text.InputType.TYPE_CLASS_TEXT;
            field.setInputType(hidden[0]
                    ? base | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                    : base | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            field.setSelection(field.getText() == null ? 0 : field.getText().length());
            eye.setText(hidden[0] ? "👁 Показать пароль" : "🙈 Скрыть пароль");
        });
        root.addView(eye);

        Dialog[] holder = new Dialog[1];
        LinearLayout row = buttons(c);
        row.addView(button(c, "Отмена", false, () -> {
            if (holder[0] != null) holder[0].dismiss();
        }));
        row.addView(button(c, "Готово", true, () -> {
            String s = field.getText() == null ? "" : field.getText().toString();
            if (s.isEmpty()) return;
            if (holder[0] != null) holder[0].dismiss();
            onOk.accept(s);
        }));
        root.addView(row);

        Dialog d = create(c, root);
        holder[0] = d;
        d.show();
        return d;
    }

    public static Dialog progress(Context c, String messageText) {
        LinearLayout root = card(c);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ProgressBar pb = new ProgressBar(c);
        pb.setIndeterminateTintList(ColorStateList.valueOf(c.getColor(R.color.accent)));
        row.addView(pb, new LinearLayout.LayoutParams(dp(c, 26), dp(c, 26)));

        TextView t = new TextView(c);
        t.setText(messageText);
        t.setTextColor(c.getColor(R.color.text));
        t.setTextSize(14f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(c, 14);
        row.addView(t, tlp);

        root.addView(row);

        Dialog d = create(c, root);
        d.setCancelable(false);
        d.setCanceledOnTouchOutside(false);
        d.show();
        return d;
    }
}
