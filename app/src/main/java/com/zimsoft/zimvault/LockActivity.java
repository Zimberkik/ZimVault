package com.zimsoft.zimvault;

import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.zimsoft.zimvault.databinding.ActivityLockBinding;

import java.io.File;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Вход: обычная системная клавиатура, пароль любой длины.
 * Отпечаток — только по нажатию кнопки, сам не всплывает.
 */
public class LockActivity extends BaseActivity {

    private ActivityLockBinding b;
    private Prefs prefs;
    private Vault vault;

    private boolean setup;
    private boolean changeMode;
    private String firstPass;
    private boolean askedAccess;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        b = ActivityLockBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        vault = new Vault(this);
        prefs = Prefs.get(this);
        changeMode = getIntent().getBooleanExtra("change", false);
        // режим входа определяет ключ сейфа, а не сохранённый хеш пароля:
        // ключ есть — пароль уже придуман, проверяем его расшифровкой ключа
        boolean hasKey = Vault.hasAccess(this) && Crypto.hasKey(vault.root());
        setup = changeMode || !hasKey;

        if (setup) {
            b.subtitle.setText("Придумай пароль");
            b.btnGo.setText("Дальше");
            b.hint.setText("Буквы, цифры и символы — длину выбираешь сам.");
        } else {
            b.subtitle.setText("Введи пароль");
            b.btnGo.setText("Войти");
            b.hint.setText("");
        }

        b.pass.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void afterTextChanged(Editable e) {
                b.btnGo.setEnabled(e.length() > 0);
            }
        });

        b.pass.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit();
                return true;
            }
            return false;
        });

        b.btnGo.setOnClickListener(v -> submit());
        b.btnBio.setOnClickListener(v -> bio());

        if (!setup && prefs.biometric() && bioAvailable()) {
            b.btnBio.setVisibility(View.VISIBLE);
        }

        b.btnGo.setEnabled(false);

        if (!Vault.hasAccess(this)) {
            askAccess();
        } else {
            migrate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Vault.hasAccess(this)) askAccess();
    }

    private void askAccess() {
        if (askedAccess) return;
        askedAccess = true;
        Ui.confirm(this, "Нужен доступ ко всем файлам",
                "Сейф хранится в памяти телефона, чтобы файлы пережили удаление приложения. "
                        + "Разреши «Доступ ко всем файлам» — и сейф откроется.",
                "Открыть настройки", () -> Restore.openAllFilesSettings(this));
    }

    /** Старый сейф лежал в приватной папке — переносим его в общую память. */
    private void migrate() {
        File old = new File(getFilesDir(), "vault");
        if (!old.isDirectory()) return;
        Dialog busy = Ui.busy(this, "Переношу сейф в память телефона…");
        io.execute(() -> {
            try {
                vault.migrateFromPrivate();
            } catch (Exception ignored) { }
            ui.post(() -> {
                try {
                    busy.dismiss();
                } catch (Exception ignored) { }
            });
        });
    }

    private void submit() {
        String p = b.pass.getText() == null ? "" : b.pass.getText().toString();
        if (p.isEmpty()) return;

        if (setup) {
            if (firstPass == null) {
                firstPass = p;
                b.pass.setText("");
                b.subtitle.setText("Повтори пароль");
                b.btnGo.setText("Сохранить");
                b.hint.setText("");
            } else if (!firstPass.equals(p)) {
                firstPass = null;
                b.pass.setText("");
                b.subtitle.setText("Не совпало. Введи пароль заново");
                b.btnGo.setText("Дальше");
                b.hint.setText("Буквы, цифры и символы — длину выбираешь сам.");
                Ui.toast(this, "Пароли не совпали");
            } else {
                if (changeMode) {
                    changePass(p);
                } else {
                    prefs.setBiometric(true);
                    unlockWithPin(p);
                }
            }
        } else {
            // проверка пароля — это и есть попытка открыть ключ сейфа
            unlockWithPin(p);
        }
    }

    /** Смена пароля: сначала переворачиваем ключ сейфа, потом меняем PIN. */
    private void changePass(final String newPin) {
        b.btnGo.setEnabled(false);
        io.execute(() -> {
            boolean ok = true;
            try {
                Crypto.changePin(vault.root(), newPin);
            } catch (Exception e) {
                ok = false;
            }
            final boolean okf = ok;
            ui.post(() -> {
                b.btnGo.setEnabled(true);
                if (!okf) {
                    b.hint.setText("Ключ сейфа недоступен — пароль не изменён");
                    return;
                }
                Ui.toast(this, "Пароль обновлён");
                finish();
            });
        });
    }

    private void unlockWithPin(final String pin) {
        b.btnGo.setEnabled(false);
        io.execute(() -> {
            String err = null;
            try {
                File root = vault.root();
                if (!Crypto.hasKey(root)) Crypto.setup(root, pin);
                else Crypto.unlockWithPin(root, pin);
                // ключ Keystore мог смениться (переустановка) — обновляем обёртку для отпечатка
                Crypto.refreshBio(root);
            } catch (Exception e) {
                err = "Неверный пароль. Попробуй ещё раз.";
            }
            final String e2 = err;
            ui.post(() -> {
                b.btnGo.setEnabled(true);
                if (e2 != null) {
                    b.hint.setText(e2);
                    b.pass.setText("");
                    Ui.toast(this, "Неверный пароль");
                    return;
                }
                encryptIfNeeded();
            });
        });
    }

    /** Первый запуск после обновления: файлы ещё лежат открытым текстом. */
    private void encryptIfNeeded() {
        final File root = vault.root();
        final boolean pending = Vault.encryptionPending(root);

        if (pending && !Crypto.selfTest()) {
            // не рискуем файлами, если шифрование не отрабатывает
            Ui.toast(this, "Шифрование недоступно — файлы не тронуты");
            afterUnlock();
            return;
        }

        final Dialog busy = pending ? Ui.busy(this, "Шифрую файлы сейфа…") : null;
        io.execute(() -> {
            try {
                if (pending) vault.encryptAll();
            } catch (Exception ignored) { }
            try {
                // старые папки с открытыми названиями — переименовываем в токены
                Names.migrate(root);
            } catch (Exception ignored) { }
            ui.post(() -> {
                if (busy != null) {
                    try {
                        busy.dismiss();
                    } catch (Exception ignored) { }
                }
                afterUnlock();
            });
        });
    }

    private void afterUnlock() {
        App.unlocked = true;
        // пароль проверяется расшифровкой ключа — старый открытый отпечаток .pin больше не нужен
        try {
            new File(vault.root(), ".pin").delete();
        } catch (Exception ignored) { }
        if (isTaskRoot()) {
            startActivity(new Intent(this, MainActivity.class));
        }
        finish();
    }

    private boolean bioAvailable() {
        try {
            return BiometricManager.from(this)
                    .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    == BiometricManager.BIOMETRIC_SUCCESS;
        } catch (Exception e) {
            return false;
        }
    }

    private void bio() {
        if (setup) return;
        try {
            if (!bioAvailable()) {
                b.hint.setText("Биометрия недоступна — введи пароль");
                return;
            }
            Executor ex = ContextCompat.getMainExecutor(this);
            BiometricPrompt prompt = new BiometricPrompt(this, ex, new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    bioUnlock();
                }
            });
            BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Разблокировка сейфа")
                    .setSubtitle("Отпечаток пальца или лицо")
                    .setNegativeButtonText("Ввести пароль")
                    .build();
            prompt.authenticate(info);
        } catch (Exception e) {
            b.hint.setText("Биометрия недоступна — введи пароль");
        }
    }

    private void bioUnlock() {
        if (Crypto.ready()) {
            encryptIfNeeded();
            return;
        }
        io.execute(() -> {
            boolean ok = Crypto.unlockWithKeystore(vault.root());
            ui.post(() -> {
                if (ok) {
                    encryptIfNeeded();
                } else {
                    b.hint.setText("Введи пароль один раз — и отпечаток снова заработает");
                }
            });
        });
    }

    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }
}
