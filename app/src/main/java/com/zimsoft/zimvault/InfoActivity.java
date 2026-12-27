package com.zimsoft.zimvault;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.google.android.material.card.MaterialCardView;
import com.zimsoft.zimvault.databinding.ActivityInfoBinding;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Гайд «i»: что делает приложение, как им пользоваться, где лежат файлы
 * и как правильно делать бэкап на флешку.
 */
public class InfoActivity extends BaseActivity {

    private ActivityInfoBinding b;
    private Vault vault;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<Uri> treeLauncher;
    private Dialog busy;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        b = ActivityInfoBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        vault = new Vault(this);
        b.toolbar.setNavigationOnClickListener(v -> finish());

        treeLauncher = registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) confirmImport(uri);
        });

        b.btnCopy.setOnClickListener(v -> copy(vault.root().getAbsolutePath()));
        b.btnPick.setOnClickListener(v -> treeLauncher.launch(null));

        build();
    }

    // ------------------------------------------------------------- контент

    private void build() {
        LinearLayout c = b.content;
        c.removeAllViews();

        card(c, "⚡ Что это за приложение",
                "Личный шифрованный сейф для фото, видео, документов — и вообще любых файлов. "
                        + "Файлы лежат в памяти телефона, но каждый зашифрован AES-256-GCM: галерея, "
                        + "мессенджеры и файловые менеджеры видят только мусор. Открыть их можно только здесь — "
                        + "по паролю или отпечатку.\n\n"
                        + "Пароль нигде не хранится: в папке сейфа лежит лишь его проверочный отпечаток. "
                        + "Забыл пароль — файлы не вернуть никаким способом. Это не поломка, это и есть защита.",
                null, null);

        card(c, "🚀 Первый запуск: три шага",
                "1. Придумай пароль и запиши его туда, где он не пропадёт (не в телефон).\n"
                        + "2. Разреши «Доступ ко всем файлам» — без этого приложение не увидит папку сейфа.\n"
                        + "3. Нажми «Импорт папки» или «Добавить файлы» — файлы переедут в сейф.",
                null,
                "Сменить пароль: меню «три точки», пункт «Сменить пароль». Файлы при этом остаются на месте и открываются "
                        + "новым паролем.");

        card(c, "📥 Как добавить файлы",
                "«Импорт папки» — забирает папку целиком: DCIM/Camera, Pictures/Telegram, Download, любую другую. "
                        + "Файлы копируются в сейф, оригиналы удаляются — из галереи они исчезают.\n\n"
                        + "«Добавить файлы» — выбрать отдельные файлы, а не всю папку.\n\n"
                        + "Кнопка «+» — создать пустую папку в сейфе, чтобы разложить всё по полочкам.",
                null,
                "Импорт — это перемещение, а не копирование. Если оригинал удалить не удалось (файл на SD-карте "
                        + "или защищён системой), приложение покажет это в отчёте — тогда удали его вручную.");

        card(c, "👀 Как смотреть и наводить порядок",
                "Тап по папке — открыть её. Тап по фото — полный экран, листать свайпом.\n\n"
                        + "Долгий тап по файлу: «Открыть», «Вернуть на место», «Экспортировать в память телефона», «Удалить».\n\n"
                        + "Долгий тап по папке: «Переименовать», «Экспортировать всё в память телефона», «Удалить папку».",
                null, null);

        card(c, "🔐 Когда просит пароль",
                "При запуске приложения и когда ты ушёл в другие программы больше чем на 5 минут. "
                        + "Пока приложение открыто — не спрашивает.\n\n"
                        + "Меню «три точки», пункт «Вход по отпечатку» — входить пальцем вместо пароля.",
                null,
                "Пароль всё равно понадобится для экспорта архива, так что держи его в голове "
                        + "или в менеджере паролей на ПК.");

        card(c, "📤 Как вернуть файлы в галерею",
                "«Вернуть на место» — файл уедет туда, откуда пришёл (например, обратно в DCIM/Camera).\n\n"
                        + "«Экспортировать в память телефона» — положит в общие папки:",
                new String[]{
                        "🖼 Фото|/storage/emulated/0/Pictures/ZimVault",
                        "🎥 Видео|/storage/emulated/0/Movies/ZimVault",
                        "🎵 Аудио|/storage/emulated/0/Music/ZimVault",
                        "📄 Документы|/storage/emulated/0/Download/ZimVault"
                },
                "После экспорта файл снова открытый — любой, кто получит телефон, его увидит. "
                        + "Вернул наружу — значит, он больше не под защитой сейфа.");

        card(c, "💾 Бэкап на флешку — по правилу",
                "Меню «три точки», пункт «Экспорт ZIP-архива…». Получается один файл, закрытый паролем приложения:",
                new String[]{"📦 Архив|/storage/emulated/0/Download/ZimVault/ZimVault-ГГГГ-ММ-ДД_ЧЧ-ММ-AES256.zip"},
                "Правило: 3 копии, 2 носителя, 1 вне телефона.\n\n"
                        + "1. Экспорт — раз в неделю или сразу после важного (выгрузил отпуск — сделай архив).\n"
                        + "2. Скопируй архив на флешку: по кабелю через ПК (телефон в режиме MTP, папка "
                        + "Download/ZimVault, перетащить архив на флешку) или OTG-флешкой прямо в телефоне "
                        + "(приложение «Файлы», скопировать).\n"
                        + "3. На флешке держи папку ZimVault и не удаляй старые архивы — это история.\n"
                        + "4. Раз в месяц проверь: открой последний архив на ПК в 7-Zip и убедись, что пароль подходит "
                        + "и файлы читаются. Непроверенная копия — не копия.\n"
                        + "5. Пароль на флешку не пиши. Флешка — отдельно от телефона: пропал телефон — сейф жив, "
                        + "пропала флешка — сейф жив.");

        card(c, "🗜 Архивы и 7z",
                "Экспорт всегда один — ZIP с AES-256 паролем приложения. Его открывает и 7-Zip на ПК, и сама программа.\n\n"
                        + "Меню «три точки», пункт «Импорт архива…» — вернуть файлы из архива в сейф. Поймёт и наш ZIP, и 7z, "
                        + "в том числе запароленный.\n\n"
                        + "Меню «три точки», пункт «Открыть архив…» — покажет файлы сеткой с превью, как папка на ПК. "
                        + "Фото, видео и аудио открываются сразу внутри, текст — на экране. "
                        + "PDF откроется в MuPDF, md — в Markor, офисные файлы — в LibreOffice, книги — в CoolReader, "
                        + "остальное — «Открыть с помощью…».",
                null,
                "Создавать 7z программа не умеет — и не надо: ZIP с паролем понимает любой архиватор.");

        card(c, "⚠️ Что важно знать",
                "• Забыл пароль — данных нет. Бэкдора нет и не будет.\n"
                        + "• Удалил приложение — сейф на месте: поставь заново и открой тем же паролем.\n"
                        + "• Сброс телефона или потеря — сейф пропадёт вместе с памятью. Спасает только архив на флешке.\n"
                        + "• Пароль от сейфа и пароль от флешки — не одно и то же. Не путай, где что.",
                null, null);

        card(c, "🗄 Папка сейфа",
                "Всё импортированное лежит в памяти телефона в одной папке, каждый файл в ней зашифрован:",
                new String[]{"🗄 Сейф|/storage/emulated/0/ZimVault"},
                "После переустановки приложения разреши «Доступ ко всем файлам», иначе оно не увидит папку.");

        card(c, "🗺 Где лежат твои фото и видео",
                "Все альбомы из галереи — это обычные папки во внутренней памяти телефона. "
                        + "Правило простое: имя альбома = имя папки. Вот где они у тебя:",
                new String[]{
                        "📷 Камера|/storage/emulated/0/DCIM/Camera",
                        "🖼 Скриншоты|/storage/emulated/0/Pictures/Screenshot",
                        "🎮 Скрины игр|/storage/emulated/0/DCIM/Скрины игр",
                        "🎥 Запись экрана|/storage/emulated/0/Movies/ScreenRecord",
                        "📁 Твои альбомы: Трени, Тики токи, Красота, Оружие, Олд вайб|/storage/emulated/0/DCIM",
                        "✈️ Telegram|/storage/emulated/0/Pictures/Telegram",
                        "⬇️ Скачанное|/storage/emulated/0/Download",
                        "💬 WhatsApp и другие приложения|/storage/emulated/0/Android/media"
                },
                "/storage/emulated/0/ — это и есть «Внутренняя память». Папки «emulated» в списке нет и не ищи: "
                        + "в системном окне она называется «Внутренняя память» (Internal storage) и лежит в самом верху. "
                        + "Точный путь любой папки: приложение «Файлы», открой папку, «три точки», «Сведения».");

        card(c, "📂 Как выбрать папку или файл",
                "Папку целиком — кнопка «Импорт папки»:\n"
                        + "1. Нажми «Импорт папки».\n"
                        + "2. В системном окне нажми «три точки» справа сверху, затем «Показать внутреннюю память» "
                        + "(на некоторых прошивках — «Внутреннее хранилище»).\n"
                        + "3. Открой нужную папку: DCIM, Pictures, Movies или Download.\n"
                        + "4. Нажми «Использовать эту папку».\n\n"
                        + "Отдельные файлы — кнопка «Добавить файлы»: в том же окне можно выбрать один файл или "
                        + "несколько сразу, из любой папки.",
                null,
                "Дальше приложение скопирует всё в сейф и удалит оригиналы — файлы исчезнут из галереи.");
    }
    private void card(LinearLayout parent, String title, String body, String[] paths, String after) {
        MaterialCardView card = new MaterialCardView(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 12);
        card.setLayoutParams(lp);
        card.setRadius(Ui.dp(this, 18));
        card.setCardElevation(0);
        card.setCardBackgroundColor(getColor(R.color.surface));
        card.setStrokeColor(getColor(R.color.stroke));
        card.setStrokeWidth(Ui.dp(this, 1));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        card.addView(inner);

        if (title != null) {
            TextView t = new TextView(this);
            t.setText(title);
            t.setTextColor(getColor(R.color.text));
            t.setTextSize(16f);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            inner.addView(t);
        }

        if (body != null) {
            TextView t = new TextView(this);
            t.setText(body);
            t.setTextColor(getColor(R.color.text_dim));
            t.setTextSize(14f);
            t.setLineSpacing(Ui.dp(this, 3), 1f);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(this, 8);
            t.setLayoutParams(p);
            inner.addView(t);
        }

        if (paths != null) {
            for (String path : paths) inner.addView(pathRow(path));
        }

        if (after != null) {
            TextView t = new TextView(this);
            t.setText(after);
            t.setTextColor(getColor(R.color.text_dim));
            t.setTextSize(13f);
            t.setLineSpacing(Ui.dp(this, 3), 1f);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.topMargin = Ui.dp(this, 10);
            t.setLayoutParams(p);
            inner.addView(t);
        }

        parent.addView(card);
    }

    private View pathRow(String entry) {
        String label = null;
        String path = entry;
        int bar = entry.indexOf('|');
        if (bar > 0) {
            label = entry.substring(0, bar);
            path = entry.substring(bar + 1);
        }
        final String copyPath = path;

        LinearLayout box = new LinearLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 8);
        box.setLayoutParams(lp);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 12), Ui.dp(this, 9), Ui.dp(this, 12), Ui.dp(this, 9));

        if (label != null) {
            TextView l = new TextView(this);
            l.setText(label);
            l.setTextSize(12.5f);
            l.setTextColor(getColor(R.color.text_dim));
            box.addView(l);
        }

        TextView tv = new TextView(this);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (label != null) tp.topMargin = Ui.dp(this, 2);
        tv.setLayoutParams(tp);
        tv.setText(path);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextColor(getColor(R.color.accent));
        box.addView(tv);

        GradientDrawable g = new GradientDrawable();
        g.setColor(getColor(R.color.surface2));
        g.setCornerRadius(Ui.dp(this, 10));
        g.setStroke(Ui.dp(this, 1), getColor(R.color.stroke));
        box.setBackground(g);

        box.setOnClickListener(v -> copy(copyPath));
        return box;
    }

    // ------------------------------------------------------------ действия

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ZimVault", s));
        Ui.toast(this, "Скопировано");
    }

    private void confirmImport(Uri uri) {
        String name = Vault.treeName(this, uri);
        Ui.confirm(this, "Импортировать папку?",
                "Папка: " + name + "\n\nФайлы переедут в сейф и исчезнут из памяти телефона.",
                "Импортировать", () -> {
                    try {
                        getContentResolver().takePersistableUriPermission(uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    } catch (Exception ignored) { }
                    File dest = vault.createFolder(name);
                    busy = Ui.busy(this, "Импортирую папку «" + name + "»…");
                    io.execute(() -> {
                        Vault.Result r = vault.importTree(uri, dest);
                        ui.post(() -> {
                            dismissBusy();
                            Ui.result(InfoActivity.this, "Готово",
                                    r.summary() + "\n\nПапка в сейфе: " + Names.display(dest));
                        });
                    });
                });
    }

    private void dismissBusy() {
        try {
            if (busy != null && busy.isShowing()) busy.dismiss();
        } catch (Exception ignored) { }
        busy = null;
    }
}
