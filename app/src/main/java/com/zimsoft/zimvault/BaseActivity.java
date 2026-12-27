package com.zimsoft.zimvault;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

/**
 * База для всех экранов: проверка блокировки и заглушка при уходе в фон.
 *
 * FLAG_SECURE не ставим — из-за него в «недавних» был чёрный прямоугольник.
 * Вместо этого поверх содержимого включается наша заглушка. Показываем её
 * в onPause (успевает попасть в снимок «недавних»), но не при переходах
 * между своими экранами — там App.internalNav, иначе она мелькала.
 */
public abstract class BaseActivity extends AppCompatActivity {

    private View cover;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    protected void onStart() {
        super.onStart();
        ensureCover();
        hideCover();
    }

    @Override
    protected void onResume() {
        super.onResume();
        App.internalNav = false;
        if (!App.unlocked && !(this instanceof LockActivity)) {
            // содержимое не показываем — заглушка остаётся, сверху встанет экран входа
            showCover();
            startActivity(new Intent(this, LockActivity.class));
        } else {
            hideCover();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (App.internalNav) {
            // уходим на свой же экран — заглушка не нужна
            App.internalNav = false;
            return;
        }
        if (!isFinishing()) showCover();
    }

    /** Вызывается раньше onPause при Home / «недавних» — успеваем отрисовать заглушку. */
    @Override
    public void onUserLeaveHint() {
        super.onUserLeaveHint();
        showCover();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!isFinishing()) showCover();
    }

    /** Готовим заглушку заранее, чтобы при уходе в фон её осталось только показать. */
    private void ensureCover() {
        if (cover != null) return;
        try {
            ViewGroup content = findViewById(android.R.id.content);
            if (content == null) return;
            cover = getLayoutInflater().inflate(R.layout.view_cover, content, false);
            cover.setVisibility(View.GONE);
            content.addView(cover);
        } catch (Exception ignored) { }
    }

    private void showCover() {
        try {
            ensureCover();
            if (cover == null) return;
            cover.setVisibility(View.VISIBLE);
            cover.bringToFront();
            cover.invalidate();
        } catch (Exception ignored) { }
    }

    private void hideCover() {
        if (cover != null) cover.setVisibility(View.GONE);
    }
}
