package ua.nika.montazh;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.core.content.FileProvider;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import androidx.media3.transformer.Transformer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Ніка Монтаж: доступний відео- та аудіоредактор. Вгорі ярлики (Відео, Аудіо, Мої файли, Налаштування), посередині
 * відео, внизу п'ять іконок під вибраний режим. Кожна іконка відкриває вікно поверх усього, яке закривається лише «Назад». Усе, що змінює проєкт, можна скасувати. Файли людини не змінюються: готовий
 * результат зберігається новим файлом у «Фільми» чи «Музика», папка «Ніка Монтаж».
 */
public class MainActivity extends Activity {
    private static final int REQ_ADD = 1, REQ_EXTRA = 2, REQ_VOICE = 3;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Project p = new Project();
    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();
    private ExoPlayer player;
    private TextView status;
    private long stopAt = -1;
    private Transformer running;
    private AlertDialog progressDlg;
    private int lastPct = -1;
    private boolean busy;

    // ------------------------------------------------------------------ життєвий цикл

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        p = Project.fromJson(readText(projectFile()));
        player = new ExoPlayer.Builder(this).build();
        buildUi();
        rebuildPlayer(0);
        refresh(null);
        Updater.autoCheck(this, this::say);
        handleIntent(getIntent());
        main.post(tick);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Updater.resumeIfAllowed(this, this::say);
        if (Activation.pending(this)) {
            bg(() -> {
                String r = Activation.poll(this);
                ui(() -> {
                    if ("ok".equals(r)) info("Ключ прийшов", "Ключ активації прийнято. " + Activation.status(this) + ". Дякуємо!");
                    else if ("no".equals(r)) info("Ключ", "На жаль, розробник не підтвердив запит на ключ. Напишіть йому, якщо є питання.");
                    else if (r.startsWith("err:")) info("Ключ", r.substring(4));
                });
            });
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null) player.pause();
        save();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacks(tick);
        if (player != null) player.release();
    }

    /** Кожні 200 мс: зупинка в кінці вибраного відрізка під час прослуховування. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (stopAt >= 0 && player != null && player.isPlaying() && pos() >= stopAt) {
                player.pause();
                stopAt = -1;
                say("Кінець відрізка");
            }
            main.postDelayed(this, 200);
        }
    };

    // ------------------------------------------------------------------ екран

    // Кольори як у Ніці Плейстрім.
    private static final int BLUE = Color.rgb(0, 87, 183), YELLOW = Color.rgb(255, 215, 0),
            BG = Color.rgb(10, 22, 40), BLUE_DARK = Color.rgb(0, 58, 122);

    // ------------------------------------------------------------------ екран: ярлики вгорі, відео, іконки внизу

    private static final int M_VIDEO = 0, M_AUDIO = 1;
    private int mode;
    private Button topVideo, topAudio;
    private final Button[] bottom = new Button[5];
    private PlayerView video;
    private TextView audioInfo;

    private static final String[] V_NAMES = {"Керування", "Редагування", "Ефекти й підписи", "Помічник ШІ", "Створити відео"};
    private static final String[] V_SHORT = {"Керування", "Редагування", "Ефекти", "ШІ", "Створити"};
    private static final String[] A_NAMES = {"Керування", "Редагування", "Звук", "Голос і текст", "Створити аудіо"};
    private static final String[] A_SHORT = {"Керування", "Редагування", "Звук", "Голос, текст", "Створити"};

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        setContentView(root);

        // Вгорі: що створюємо (відео чи аудіо), мої файли, налаштування.
        LinearLayout top = new LinearLayout(this);
        topVideo = icon(top, "Відео", "Створення відео", R.drawable.ic_video, v -> setMode(M_VIDEO, true));
        topAudio = icon(top, "Аудіо", "Створення аудіо", R.drawable.ic_audio, v -> setMode(M_AUDIO, true));
        icon(top, "Мої файли", "Мої файли", R.drawable.ic_folder, v -> openWin("Мої файли", this::fillFiles));
        icon(top, "Налашт.", "Налаштування", R.drawable.ic_settings, v -> openWin("Налаштування", this::fillSettings));
        root.addView(top);

        // Посередині: відео (у режимі аудіо — стан проєкту великими літерами).
        FrameLayout mid = new FrameLayout(this);
        mid.setBackgroundColor(Color.BLACK);
        video = new PlayerView(this);
        video.setUseController(false);
        video.setPlayer(player);
        video.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mid.addView(video, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        audioInfo = new TextView(this);
        audioInfo.setTextColor(Color.WHITE);
        audioInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        audioInfo.setGravity(Gravity.CENTER);
        audioInfo.setPadding(dp(16), dp(16), dp(16), dp(16));
        audioInfo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mid.addView(audioInfo, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(mid, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        status.setTextColor(Color.WHITE);
        status.setPadding(dp(10), dp(4), dp(10), dp(4));
        status.setMaxLines(4);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);

        // Внизу: п'ять іконок, кожна відкриває своє вікно.
        LinearLayout bot = new LinearLayout(this);
        for (int k = 0; k < bottom.length; k++) bottom[k] = icon(bot, "", "", 0, null);
        root.addView(bot);

        int m = Cfg.i(this, "mode", M_VIDEO);
        setMode(m == M_AUDIO ? M_AUDIO : M_VIDEO, false);
    }

    private Button icon(LinearLayout row, String label, String desc, int drawable, View.OnClickListener l) {
        Button b = plain(label, l);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setMaxLines(2);
        b.setMinHeight(dp(64));
        b.setPadding(dp(2), dp(6), dp(2), dp(4));
        if (drawable != 0) b.setCompoundDrawablesWithIntrinsicBounds(0, drawable, 0, 0);
        b.setContentDescription(desc);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        row.addView(b, lp);
        return b;
    }

    /** Режим: створення відео чи аудіо. Нижні іконки міняються під режим. */
    private void setMode(int m, boolean speak) {
        mode = m;
        Cfg.put(this, "mode", m);
        style(topVideo, m == M_VIDEO);
        style(topAudio, m == M_AUDIO);
        topVideo.setContentDescription("Створення відео" + (m == M_VIDEO ? ", вибрано" : ""));
        topAudio.setContentDescription("Створення аудіо" + (m == M_AUDIO ? ", вибрано" : ""));
        String[] names = m == M_VIDEO ? V_NAMES : A_NAMES, shorts = m == M_VIDEO ? V_SHORT : A_SHORT;
        int[] icons = m == M_VIDEO
                ? new int[]{R.drawable.ic_play, R.drawable.ic_edit, R.drawable.ic_effects, R.drawable.ic_ai, R.drawable.ic_create}
                : new int[]{R.drawable.ic_play, R.drawable.ic_edit, R.drawable.ic_sound, R.drawable.ic_voice, R.drawable.ic_create};
        for (int k = 0; k < bottom.length; k++) {
            final int idx = k;
            bottom[k].setText(shorts[k]);
            bottom[k].setContentDescription(names[k] + ", меню");
            bottom[k].setCompoundDrawablesWithIntrinsicBounds(0, icons[k], 0, 0);
            bottom[k].setOnClickListener(v -> openMenu(idx));
        }
        video.setVisibility(m == M_VIDEO ? View.VISIBLE : View.GONE);
        audioInfo.setVisibility(m == M_VIDEO ? View.GONE : View.VISIBLE);
        refresh(null);
        if (speak) say(m == M_VIDEO ? "Створення відео" : "Створення аудіо");
    }

    private void openMenu(int k) {
        String name = (mode == M_VIDEO ? V_NAMES : A_NAMES)[k];
        Runnable fill;
        switch (k) {
            case 0: fill = this::fillControl; break;
            case 1: fill = this::fillEdit; break;
            case 2: fill = mode == M_VIDEO ? this::fillEffects : this::fillSound; break;
            case 3: fill = mode == M_VIDEO ? this::fillAi : this::fillVoice; break;
            default: fill = mode == M_VIDEO ? this::fillCreateVideo : this::fillCreateAudio; break;
        }
        openWin(name, fill);
    }

    // ------------------------------------------------------------------ вікна поверх екрана

    /**
     * Вікно на весь екран поверх усього. Після дії не закривається (можна зробити кілька дій поспіль), підписи
     * пунктів оновлюються. Закриває його лише жест чи кнопка «Назад».
     */
    private final class Win {
        final Dialog d;
        final LinearLayout list;
        final TextView state;
        final Runnable fill;
        List<String> collect;

        Win(String title, Runnable fill) {
            this.fill = fill;
            d = new Dialog(MainActivity.this, android.R.style.Theme_DeviceDefault_NoActionBar);
            LinearLayout root = new LinearLayout(MainActivity.this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(BG);
            root.setPadding(dp(8), dp(8), dp(8), dp(8));
            TextView head = new TextView(MainActivity.this);
            head.setText(title);
            head.setTextColor(YELLOW);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            head.setPadding(dp(4), dp(4), dp(4), dp(4));
            if (Build.VERSION.SDK_INT >= 28) head.setAccessibilityHeading(true);
            root.addView(head);
            state = new TextView(MainActivity.this);
            state.setTextColor(Color.WHITE);
            state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            state.setPadding(dp(4), 0, dp(4), dp(6));
            state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(state);
            ScrollView sv = new ScrollView(MainActivity.this);
            list = new LinearLayout(MainActivity.this);
            list.setOrientation(LinearLayout.VERTICAL);
            sv.addView(list);
            root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
            d.setContentView(root);
            d.setTitle(title);
            d.setOnDismissListener(x -> {
                if (win == this) win = null;
                refresh(null);
            });
        }
    }

    private Win win;

    private boolean winOpen() {
        return win != null && win.d.isShowing();
    }

    private void openWin(String title, Runnable fill) {
        if (winOpen()) win.d.dismiss();
        Win w = new Win(title, fill);
        win = w;
        fill.run();
        w.state.setText(statusText());
        w.d.show();
    }

    /** Пункт у відкритому вікні. */
    private void item(String label, Runnable action) {
        Win w = win;
        if (w == null) return;
        if (w.collect != null) {
            w.collect.add(label);
            return;
        }
        Button b = plain(label, v -> {
            action.run();
            main.post(() -> relabel(w));
        });
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(dp(14), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        w.list.addView(b, lp);
    }

    /** Підзаголовок у вікні (Ніка переходить за заголовками). */
    private void sub(String text) {
        Win w = win;
        if (w == null || w.collect != null) return;
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(YELLOW);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        t.setPadding(dp(4), dp(12), dp(4), dp(2));
        if (Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
        w.list.addView(t);
    }

    /** Оновити підписи пунктів після дії, не збиваючи фокус Ніки. */
    private void relabel(Win w) {
        if (!w.d.isShowing()) return;
        w.collect = new ArrayList<>();
        Win keep = win;
        win = w;
        try {
            w.fill.run();
        } finally {
            win = keep;
        }
        List<String> labels = w.collect;
        w.collect = null;
        List<Button> btns = new ArrayList<>();
        for (int i = 0; i < w.list.getChildCount(); i++) {
            View c = w.list.getChildAt(i);
            if (c instanceof Button) btns.add((Button) c);
        }
        if (btns.size() != labels.size()) {
            w.list.removeAllViews();
            keep = win;
            win = w;
            try {
                w.fill.run();
            } finally {
                win = keep;
            }
        } else {
            for (int i = 0; i < btns.size(); i++) {
                if (!btns.get(i).getText().toString().equals(labels.get(i))) btns.get(i).setText(labels.get(i));
            }
        }
        w.state.setText(statusText());
    }

    private static String yes(boolean b) {
        return b ? "так" : "ні";
    }

    // ------------------------------------------------------------------ вміст вікон

    private void fillControl() {
        item(player.getPlayWhenReady() ? "Пауза" : "Грати", this::togglePlay);
        item("Назад 1 секунда", () -> jump(-1000));
        item("Вперед 1 секунда", () -> jump(1000));
        item("Назад 5 секунд", () -> jump(-5000));
        item("Вперед 5 секунд", () -> jump(5000));
        item("Назад 30 секунд", () -> jump(-30000));
        item("Вперед 30 секунд", () -> jump(30000));
        item("Назад 1 хвилина", () -> jump(-60000));
        item("Вперед 1 хвилина", () -> jump(60000));
        item("Назад 5 хвилин", () -> jump(-300000));
        item("Вперед 5 хвилин", () -> jump(300000));
        item("На початок", () -> {
            seek(0);
            say("Початок");
        });
        item("Де я зараз", () -> say(where()));
        item("Перейти до часу", () -> askTime("Перейти до часу", "Наприклад: 90, або 1:30, або 1 хв 30 с", t -> {
            seek(t);
            say(where());
        }));
        item("Знайти місце за текстом", this::findByText);
    }

    private void fillEdit() {
        sub("Відрізок");
        item("Початок відрізка тут", this::markStart);
        item("Кінець відрізка тут", this::markEnd);
        item("Послухати вибраний відрізок", this::playRange);
        item("Вписати відрізок вручну", this::typeRange);
        item("Скинути вибір", () -> {
            p.clearMarks();
            save();
            refresh("Вибір скинуто");
            say("Вибір скинуто");
        });
        sub("Зміни");
        item("Вирізати вибраний відрізок", this::cutSel);
        item("Залишити тільки вибраний відрізок", this::keepSel);
        item("Розрізати тут на два шматки", this::splitHere);
        item("Вставити копію відрізка тут", this::copySel);
        item("Перенести відрізок сюди", this::moveSel);
        item("Монтаж за текстом", this::textEdit);
        item("Шматки проєкту (" + p.clips.size() + ")", this::clipList);
        sub("Проєкт");
        item("Скасувати останню дію", this::doUndo);
        item("Повторити скасоване", this::doRedo);
        item("Додати відео чи звук", () -> pick(REQ_ADD, new String[]{"video/*", "audio/*"}));
        item("Новий проєкт (почати спочатку)", this::newProject);
    }

    private void fillEffects() {
        sub("Написи на відео");
        item("Додати свій напис тут", () -> gate(this::addTitle));
        item("Мої написи (" + p.titles.size() + ")", this::titleList);
        sub("Вигляд");
        item("Швидкість: " + Math.round(p.speed * 100) + "%", this::speedDialog);
        item("Плавна поява на початку: " + yes(p.fadeIn), this::toggleFadeIn);
        item("Плавне зникання в кінці: " + yes(p.fadeOut), this::toggleFadeOut);
        item("Поворот: " + (p.rotate == 0 ? "немає" : p.rotate + " градусів"), this::rotateDialog);
        sub("Субтитри");
        item("Розшифрувати мову в текст", () -> gate(this::transcribeDialog));
        item("Вшивати субтитри у відео: " + yes(p.burnSubs), this::toggleSubs);
        item("Зберегти субтитри у файл SRT", this::saveSrt);
        sub("Звук відео");
        item("Звук відео: " + (p.muteOrig ? "вимкнено" : "увімкнено"), this::toggleMute);
        item("Гучність звуку відео (" + Math.round(p.origVol * 100) + "%)", () -> volumeDialog(true));
        item("Додати музику чи голос поверх", () -> pick(REQ_EXTRA, new String[]{"audio/*", "video/*"}));
        item("Додатковий звук: гучність, по колу, прибрати", this::extraDialog);
        item("Озвучити текст", () -> gate(this::ttsDialog));
        item("Прибрати паузи (тишу)", () -> gate(this::pausesDialog));
    }

    private void fillSound() {
        item("Гучність звуку (" + Math.round(p.origVol * 100) + "%)", () -> volumeDialog(true));
        item("Додати музику чи фон поверх", () -> pick(REQ_EXTRA, new String[]{"audio/*", "video/*"}));
        item("Додатковий звук: гучність, по колу, прибрати", this::extraDialog);
        item("Прибрати паузи (тишу)", () -> gate(this::pausesDialog));
        item("Швидкість: " + Math.round(p.speed * 100) + "%", this::speedDialog);
        item("Плавна поява на початку: " + yes(p.fadeIn), this::toggleFadeIn);
        item("Плавне зникання в кінці: " + yes(p.fadeOut), this::toggleFadeOut);
    }

    private void fillVoice() {
        sub("Голос і текст");
        item("Озвучити текст", () -> gate(this::ttsDialog));
        item("Розшифрувати мову в текст", () -> gate(this::transcribeDialog));
        item("Монтаж за текстом", this::textEdit);
        item("Знайти місце за текстом", this::findByText);
        item("Скопіювати весь текст", this::copyAllText);
        item("Зберегти текст як субтитри SRT", this::saveSrt);
        item("Голос для озвучення тексту", this::ttsSettings);
        sub("Помічник ШІ");
        item("Сказати команду голосом", () -> gate(this::voiceCommand));
        item("Написати команду", () -> gate(this::writeCommand));
        item("Опиши весь запис", () -> gate(this::describeAll));
        item("Своє запитання про запис", () -> gate(this::askQuestion));
    }

    private void fillAi() {
        item("Сказати команду голосом", () -> gate(this::voiceCommand));
        item("Написати команду", () -> gate(this::writeCommand));
        item("Що зараз на екрані", () -> gate(this::describeNow));
        item("Опиши все відео", () -> gate(this::describeAll));
        item("Як було і як стало", () -> gate(this::beforeAfter));
        item("Придумати назву, опис і хештеги", () -> gate(this::titles));
        item("Своє запитання про відео", () -> gate(this::askQuestion));
        item("Помічники ШІ і їхні ключі", this::aiSettings);
    }

    private void fillCreateVideo() {
        item("Формат: " + Media.formatName(p.format), this::formatDialog);
        item("Переглянути перед створенням", this::preview);
        item("Помічник ШІ: як було і як стало", () -> gate(this::beforeAfter));
        item("Створити відео", () -> gate(() -> exportNow(Media.FULL)));
        item("Поділитися останнім створеним", this::shareLast);
        item("Мої файли", () -> openWin("Мої файли", this::fillFiles));
    }

    private void fillCreateAudio() {
        item("Формат файлу: M4A (AAC)", () -> info("Формат файлу", "Звук зберігається у файл M4A (AAC). Його відкривають "
                + "Telegram, WhatsApp, Viber, YouTube, будь-які програвачі на телефоні й комп'ютері. Розмір менший, ніж у MP3 "
                + "такої самої якості."));
        item("Прослухати перед створенням", this::preview);
        item("Помічник ШІ: як було і як стало", () -> gate(this::beforeAfter));
        item("Створити аудіо", () -> gate(() -> exportNow(Media.AUDIO)));
        item("Поділитися останнім створеним", this::shareLast);
        item("Мої файли", () -> openWin("Мої файли", this::fillFiles));
    }

    private void fillSettings() {
        item("Помічники ШІ і їхні ключі", this::aiSettings);
        item("Голос для озвучення тексту", this::ttsSettings);
        item("Ключ без Ніки і донат", this::activationDialog);
        item("Журнал роботи", this::journalDialog);
        item("Перевірити оновлення зараз", () -> Updater.check(this, true, this::say));
        item("Про програму", () -> info("Про програму", "Ніка Монтаж, збірка " + BuildConfig.VERSION_CODE + ".\n\n"
                + "Доступний редактор відео і звуку для незрячих.\n\n"
                + "Вгорі ярлики: Відео, Аудіо, Мої файли, Налаштування. Посередині відео. Внизу іконки, кожна відкриває "
                + "своє вікно: Керування, Редагування, Ефекти чи Звук, ШІ чи Голос і текст, Створити. Вікно закривається "
                + "жестом «Назад».\n\n"
                + "З увімкненою Нікою чи Нікою SmartKey працює повністю. Без Ніки — з ключем від розробника.\n"
                + "Зв'язок: Telegram t.me/Volodymyr0412sh, пошта volodymyrsh0412@gmail.com\n\n"
                + "Відкритий код. Використано Media3 (Apache 2.0)."));
    }

    private File exportsDir() {
        File dir = new File(getFilesDir(), "exports");
        dir.mkdirs();
        return dir;
    }

    private void fillFiles() {
        File[] fs = exportsDir().listFiles();
        List<File> files = new ArrayList<>();
        if (fs != null) for (File f : fs) if (f.isFile()) files.add(f);
        Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        if (files.isEmpty()) {
            sub("Ще нічого не створено. Створене відео чи аудіо з'явиться тут.");
            return;
        }
        SimpleDateFormat df = new SimpleDateFormat("d.MM, HH:mm", Locale.US);
        for (File f : files) {
            String size = f.length() >= 1024 * 1024 ? (f.length() / (1024 * 1024)) + " МБ" : Math.max(1, f.length() / 1024) + " КБ";
            item(f.getName() + ", " + size + ", " + df.format(new Date(f.lastModified())), () -> fileMenu(f));
        }
    }

    private static String mimeOf(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".srt")) return "application/x-subrip";
        return "*/*";
    }

    private void fileMenu(File f) {
        new AlertDialog.Builder(this).setTitle(f.getName())
                .setItems(new String[]{"Відтворити", "Поділитися", "Відкрити для монтажу (новий проєкт)", "Додати в поточний проєкт",
                        "Перейменувати", "Видалити"}, (d, w) -> {
                    switch (w) {
                        case 0:
                            try {
                                Uri u = FileProvider.getUriForFile(this, "ua.nika.montazh.files", f);
                                startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, mimeOf(f))
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                            } catch (Exception e) {
                                say("Немає програми, щоб відтворити цей файл");
                            }
                            break;
                        case 1:
                            share(f);
                            break;
                        case 2:
                            if (f.getName().endsWith(".srt")) {
                                say("Це файл субтитрів, його не можна монтувати");
                                break;
                            }
                            change();
                            p = new Project();
                            originFile().delete();
                            List<Uri> one = new ArrayList<>();
                            one.add(Uri.fromFile(f));
                            addFiles(one, false, false);
                            break;
                        case 3:
                            if (f.getName().endsWith(".srt")) {
                                say("Це файл субтитрів, його не можна монтувати");
                                break;
                            }
                            List<Uri> u2 = new ArrayList<>();
                            u2.add(Uri.fromFile(f));
                            addFiles(u2, false, false);
                            break;
                        case 4:
                            String n = f.getName();
                            int dot = n.lastIndexOf('.');
                            String ext = dot > 0 ? n.substring(dot) : "";
                            askText("Нова назва", "Назва файлу", dot > 0 ? n.substring(0, dot) : n, t -> {
                                String clean = t.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
                                if (clean.isEmpty()) return;
                                File to = new File(f.getParentFile(), clean + ext);
                                if (to.exists()) say("Файл з такою назвою вже є");
                                else if (f.renameTo(to)) {
                                    if (f.getAbsolutePath().equals(Cfg.s(this, "last_export", ""))) Cfg.put(this, "last_export", to.getAbsolutePath());
                                    say("Перейменовано");
                                    if (winOpen()) relabel(win);
                                } else say("Не вдалося перейменувати");
                            });
                            break;
                        default:
                            confirm("Видалити", "Видалити " + f.getName() + " з «Мої файли»? Копія в «Фільми» чи «Музика» залишиться.", () -> {
                                say(f.delete() ? "Видалено" : "Не вдалося видалити");
                                if (winOpen()) relabel(win);
                            });
                    }
                }).setNegativeButton("Закрити", null).show();
    }

    // ------------------------------------------------------------------ дії

    private void cutSel() {
        needRange(() -> {
            change();
            long a = p.markA, b = p.markB;
            p.cut(a, b);
            afterChange("Вирізано " + Project.say(b - a), a);
        });
    }

    private void keepSel() {
        needRange(() -> {
            change();
            long d = p.markB - p.markA;
            p.keep(p.markA, p.markB);
            afterChange("Залишено " + Project.say(d), 0);
        });
    }

    private void splitHere() {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        change();
        long at = pos();
        if (p.split(at)) afterChange("Розрізано в місці " + Project.say(at), at);
        else {
            undo.pop();
            say("Тут уже межа шматків або край. Відійдіть трохи далі.");
        }
    }

    private void copySel() {
        needRange(() -> {
            change();
            long d = p.markB - p.markA, at = pos();
            p.copyTo(p.markA, p.markB, at);
            p.clearMarks();
            afterChange("Вставлено копію, " + Project.say(d), at);
        });
    }

    private void moveSel() {
        needRange(() -> {
            long at = pos();
            if (at > p.markA && at < p.markB) {
                say("Позиція всередині відрізка. Перейдіть туди, куди переносити.");
                return;
            }
            change();
            long d = p.markB - p.markA;
            p.moveTo(p.markA, p.markB, at);
            p.clearMarks();
            afterChange("Перенесено " + Project.say(d), at);
        });
    }

    private void newProject() {
        confirm("Новий проєкт", "Почати новий проєкт? Поточний можна буде повернути кнопкою «Скасувати».", () -> {
            change();
            p = new Project();
            originFile().delete();
            afterChange("Новий порожній проєкт", 0);
        });
    }

    private void toggleMute() {
        change();
        p.muteOrig = !p.muteOrig;
        afterChange(p.muteOrig ? "Звук відео вимкнено" : "Звук відео увімкнено", pos());
    }

    private void toggleSubs() {
        if (p.text.isEmpty()) {
            say("Спершу розшифруйте мову в текст");
            return;
        }
        change();
        p.burnSubs = !p.burnSubs;
        afterChange(p.burnSubs ? "Субтитри буде вшито у відео" : "Субтитри не вшиваються", pos());
    }

    private void toggleFadeIn() {
        change();
        p.fadeIn = !p.fadeIn;
        afterChange(p.fadeIn ? "Плавна поява на початку увімкнена" : "Плавна поява вимкнена", pos());
    }

    private void toggleFadeOut() {
        change();
        p.fadeOut = !p.fadeOut;
        afterChange(p.fadeOut ? "Плавне зникання в кінці увімкнене" : "Плавне зникання вимкнене", pos());
    }

    private void speedDialog() {
        String[] names = {"Повільно, 50%", "Трохи повільніше, 75%", "Як є, 100%", "Трохи швидше, 125%", "Швидше, 150%", "Удвічі швидше, 200%"};
        float[] v = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
        new AlertDialog.Builder(this).setTitle("Швидкість").setItems(names, (d, w) -> {
            change();
            p.speed = v[w];
            afterChange("Швидкість " + Math.round(v[w] * 100) + " відсотків. Голос не стає писклявим чи низьким", pos());
        }).show();
    }

    private void rotateDialog() {
        String[] names = {"Без повороту", "На 90 градусів (за годинниковою)", "На 180 градусів (догори дриґом)", "На 270 градусів (проти годинникової)"};
        int[] v = {0, 90, 180, 270};
        new AlertDialog.Builder(this).setTitle("Поворот відео").setItems(names, (d, w) -> {
            change();
            p.rotate = v[w];
            afterChange("Поворот: " + names[w] + ". Видно в готовому відео", pos());
        }).show();
    }

    /** Свій напис на відео з поточного місця. */
    private void addTitle() {
        if (p.isEmpty() || !p.hasVideo()) {
            say("Написи можна додати тільки у відео");
            return;
        }
        long at = pos();
        LinearLayout l = form();
        EditText t = field(l, "Текст напису", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        EditText sec = field(l, "Скільки секунд показувати", "4", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        new AlertDialog.Builder(this).setTitle("Напис з " + Project.say(at) + ". Де показати?").setView(l)
                .setItems(new String[]{"Вгорі", "Посередині", "Внизу"}, (d, w) -> {
                    String text = t.getText().toString().trim();
                    if (text.isEmpty()) {
                        say("Текст порожній");
                        return;
                    }
                    double s;
                    try {
                        s = Double.parseDouble(sec.getText().toString().replace(',', '.'));
                    } catch (Exception e) {
                        s = 4;
                    }
                    long dur = Math.max(500, Math.round(s * 1000));
                    change();
                    Project.Seg g = new Project.Seg(at, Math.min(p.duration(), at + dur), text);
                    g.place = w;
                    p.titles.add(g);
                    Collections.sort(p.titles, (x, y) -> Long.compare(x.s, y.s));
                    afterChange("Напис додано з " + Project.say(at) + ", " + Project.say(g.e - g.s) + ". Видно в готовому відео", at);
                }).setNegativeButton("Скасувати", null).show();
    }

    private void titleList() {
        if (p.titles.isEmpty()) {
            say("Написів ще немає. Пункт «Додати свій напис тут».");
            return;
        }
        String[] places = {"вгорі", "посередині", "внизу"};
        String[] items = new String[p.titles.size()];
        for (int i = 0; i < items.length; i++) {
            Project.Seg g = p.titles.get(i);
            items[i] = Project.clock(g.s) + ", " + Project.say(g.e - g.s) + ", " + places[Math.max(0, Math.min(2, g.place))] + ": " + g.t;
        }
        new AlertDialog.Builder(this).setTitle("Мої написи").setItems(items, (d, w) -> {
            Project.Seg g = p.titles.get(w);
            new AlertDialog.Builder(this).setTitle(g.t)
                    .setItems(new String[]{"Перейти сюди", "Змінити текст", "Видалити"}, (d2, k) -> {
                        if (k == 0) {
                            seek(g.s);
                            say(where());
                        } else if (k == 1) {
                            askText("Текст напису", "Текст", g.t, nt -> {
                                if (nt.trim().isEmpty()) return;
                                change();
                                p.titles.get(w).t = nt.trim();
                                afterChange("Напис змінено", pos());
                            });
                        } else {
                            change();
                            p.titles.remove(w);
                            afterChange("Напис видалено", pos());
                        }
                    }).show();
        }).setNegativeButton("Закрити", null).show();
    }

    private void copyAllText() {
        if (p.text.isEmpty()) {
            say("Тексту ще немає");
            return;
        }
        StringBuilder b = new StringBuilder();
        for (Project.Seg s : p.text) b.append(s.t).append('\n');
        copy(b.toString().trim());
    }

    private void writeCommand() {
        askText("Команда помічнику", "Наприклад: відріж перші 10 секунд; прибери всі паузи; зроби відео для TikTok з субтитрами", "", this::runCommand);
    }

    private void askQuestion() {
        askText("Запитання", "Наприклад: чи видно моє обличчя на початку?", "", this::freeQuestion);
    }

    /** Переглянути (прослухати) весь результат з початку. Вікно закривається, щоб було видно відео. */
    private void preview() {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        if (winOpen()) win.d.dismiss();
        stopAt = -1;
        seek(0);
        player.play();
        say("Грає з початку, " + Project.say(Math.round(p.duration() / Math.max(0.1, p.speed)))
                + (p.titles.isEmpty() && !p.burnSubs && p.rotate == 0 && !p.fadeIn && !p.fadeOut ? ""
                : ". Написи, субтитри, поворот і плавність видно тільки в готовому відео"));
    }

    private File originFile() {
        return new File(getFilesDir(), "origin.json");
    }

    /** Помічник порівнює: яким був проєкт до монтажу і яким є зараз. */
    private void beforeAfter() {
        if (p.isEmpty() || !needAi()) return;
        Project o = Project.fromJson(readText(originFile()));
        if (o.isEmpty()) {
            info("Як було і як стало", "Немає збереженого вигляду до монтажу. Він запам'ятовується, коли ви додаєте перший файл у новий проєкт.");
            return;
        }
        say("Порівнюю, як було і як стало. Це може тривати хвилину…");
        bg(() -> {
            List<byte[]> fr = new ArrayList<>();
            int nb = 0;
            if (o.hasVideo()) {
                List<byte[]> a = Media.framesAll(this, o, 5);
                nb = a.size();
                fr.addAll(a);
            }
            if (p.hasVideo()) fr.addAll(Media.framesAll(this, p, 5));
            String prompt = "Порівняй два варіанти одного запису для незрячого автора." +
                    (fr.isEmpty() ? "" : " Перші " + nb + " кадрів — ДО монтажу, решта — ЗАРАЗ, рівномірно від початку до кінця.") +
                    "\n\nДО МОНТАЖУ:\n" + o.describe(0) + "\n\nЗАРАЗ:\n" + p.describe(pos()) +
                    "\n\nНапиши трьома частинами з підписами «Як було:», «Як стало:», «Що змінилось:». Тривалість, що вирізано, " +
                    "порядок, звук, написи, формат і чи все гаразд із кадром. Коротко і зрозуміло.";
            try {
                Ai.Answer a = Ai.ask(this, SYS_BASE, prompt, fr, false);
                ui(() -> info("Як було і як стало", a.text));
            } catch (Exception e) {
                ui(() -> info("Помічник", "Не вдалося: " + e.getMessage()));
            }
        });
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void style(Button b, boolean selected) {
        android.graphics.drawable.GradientDrawable normal = new android.graphics.drawable.GradientDrawable();
        normal.setCornerRadius(dp(12));
        normal.setColor(selected ? YELLOW : BLUE);
        normal.setStroke(dp(1), selected ? BLUE : Color.rgb(90, 140, 210));
        android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
        focused.setCornerRadius(dp(12));
        focused.setColor(YELLOW);
        focused.setStroke(dp(3), Color.WHITE);
        android.graphics.drawable.GradientDrawable pressed = new android.graphics.drawable.GradientDrawable();
        pressed.setCornerRadius(dp(12));
        pressed.setColor(BLUE_DARK);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sl.addState(new int[]{android.R.attr.state_focused}, focused);
        sl.addState(new int[]{}, normal);
        b.setBackground(sl);
        int[][] states = {{android.R.attr.state_pressed}, {android.R.attr.state_focused}, {}};
        int[] colors = {YELLOW, BLUE, selected ? BLUE : YELLOW};
        b.setTextColor(new android.content.res.ColorStateList(states, colors));
    }

    /** Кнопка (без місця на екрані). */
    private Button plain(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setMinHeight(dp(52));
        b.setOnClickListener(l);
        style(b, false);
        return b;
    }

    private String statusText() {
        StringBuilder b = new StringBuilder();
        if (p.isEmpty()) {
            b.append("Проєкт порожній. Внизу «Редагування», пункт «Додати відео чи звук».");
        } else {
            b.append(p.hasVideo() ? "Відео" : "Звук").append(", ").append(p.clips.size()).append(" ")
                    .append(plural(p.clips.size(), "шматок", "шматки", "шматків")).append(", ")
                    .append(Project.say(p.duration())).append(". Позиція ").append(Project.say(pos())).append(". ");
            if (p.hasMarks()) b.append("Вибрано від ").append(Project.say(p.markA)).append(" до ").append(Project.say(p.markB)).append(". ");
            else if (p.markA >= 0) b.append("Початок відрізка: ").append(Project.say(p.markA)).append(". ");
        }
        if (!NikaGuard.allowed(this)) b.append("\nНіка не ввімкнена: створювати, озвучувати й питати ШІ можна з ключем.");
        return b.toString();
    }

    private void refresh(String said) {
        String t = statusText();
        if (said != null) t = said + ". " + t;
        status.setText(t);
        if (audioInfo != null) audioInfo.setText(t);
        if (winOpen()) win.state.setText(t);
    }

    private static String plural(int n, String one, String few, String many) {
        int m10 = n % 10, m100 = n % 100;
        if (m10 == 1 && m100 != 11) return one;
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
        return many;
    }

    /** Сказати людині: у рядок стану і голосом скрінрідера. */
    private void say(String text) {
        if (text == null || text.isEmpty()) return;
        status.setText(text);
        if (winOpen()) {
            win.state.setText(text);
            win.state.announceForAccessibility(text);
        } else {
            status.announceForAccessibility(text);
        }
    }

    // ------------------------------------------------------------------ програвач

    private void rebuildPlayer(long at) {
        List<MediaItem> items = new ArrayList<>();
        for (Project.Clip c : p.clips) {
            items.add(new MediaItem.Builder().setUri(Uri.parse(c.uri))
                    .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(c.start).setEndPositionMs(c.end).build())
                    .build());
        }
        player.stop();
        player.setVolume(p.muteOrig ? 0f : Math.min(1f, p.origVol));
        player.setPlaybackSpeed(p.speed);
        if (items.isEmpty()) {
            player.clearMediaItems();
            return;
        }
        long[] l = p.locate(Math.max(0, Math.min(at, p.duration())));
        player.setMediaItems(items, (int) l[0], l[1]);
        player.prepare();
    }

    private long pos() {
        if (p.isEmpty()) return 0;
        int i = player.getCurrentMediaItemIndex();
        if (i < 0 || i >= p.clips.size()) return 0;
        return Math.min(p.duration(), p.startOf(i) + Math.max(0, player.getCurrentPosition()));
    }

    private void seek(long t) {
        if (p.isEmpty()) return;
        t = Math.max(0, Math.min(t, p.duration()));
        long[] l = p.locate(t);
        player.seekTo((int) l[0], l[1]);
    }

    private void togglePlay() {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        stopAt = -1;
        if (player.getPlayWhenReady()) {
            player.pause();
            say("Пауза, " + Project.say(pos()));
        } else {
            if (pos() >= p.duration() - 100) seek(0);
            player.play();
        }
    }

    private void jump(long d) {
        if (p.isEmpty()) return;
        seek(pos() + d);
        main.postDelayed(() -> say(Project.say(pos())), 150);
    }

    private String where() {
        if (p.isEmpty()) return "Проєкт порожній";
        long t = pos();
        long[] l = p.locate(t);
        String s = Project.say(t) + " з " + Project.say(p.duration()) + ", шматок " + (l[0] + 1) + " з " + p.clips.size();
        for (Project.Seg g : p.text) {
            if (t >= g.s && t < g.e) {
                s += ". Звучить: " + g.t;
                break;
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ відрізок

    private void markStart() {
        if (p.isEmpty()) return;
        p.markA = pos();
        if (p.markB <= p.markA) p.markB = -1;
        save();
        refresh("Початок відрізка: " + Project.say(p.markA));
    }

    private void markEnd() {
        if (p.isEmpty()) return;
        long t = pos();
        if (p.markA < 0 || t <= p.markA) {
            say("Спершу поставте початок відрізка раніше цього місця");
            return;
        }
        p.markB = t;
        save();
        refresh("Кінець відрізка: " + Project.say(t) + ". Довжина " + Project.say(p.markB - p.markA));
    }

    private void typeRange() {
        if (p.isEmpty()) return;
        LinearLayout l = form();
        EditText a = field(l, "Від (наприклад 0:10)", p.markA >= 0 ? Project.clock(p.markA) : "", InputType.TYPE_CLASS_TEXT);
        EditText b = field(l, "До (наприклад 0:25)", p.markB >= 0 ? Project.clock(p.markB) : "", InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(this).setTitle("Відрізок").setView(l)
                .setPositiveButton("Готово", (d, w) -> {
                    long x = Project.parse(a.getText().toString()), y = Project.parse(b.getText().toString());
                    if (x < 0 || y <= x) {
                        say("Не зрозуміла час. Кінець має бути пізніше за початок.");
                        return;
                    }
                    p.markA = Math.min(x, p.duration());
                    p.markB = Math.min(y, p.duration());
                    save();
                    refresh("Вибрано від " + Project.say(p.markA) + " до " + Project.say(p.markB));
                })
                .setNegativeButton("Скасувати", null).show();
    }

    private void playRange() {
        needRange(() -> {
            seek(p.markA);
            stopAt = p.markB;
            player.play();
        });
    }

    private void needRange(Runnable r) {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        if (!p.hasMarks()) {
            say("Спершу виберіть відрізок: кнопки «Початок відрізка тут» і «Кінець відрізка тут»");
            return;
        }
        r.run();
    }

    // ------------------------------------------------------------------ зміни і скасування

    /** Перед зміною: запам'ятати для «Скасувати». */
    private void change() {
        undo.push(p.toJson());
        while (undo.size() > 60) undo.removeLast();
        redo.clear();
    }

    private void afterChange(String said, long at) {
        save();
        // вигляд «до монтажу» для порівняння «як було і як стало» — перший непорожній стан проєкту
        if (!p.isEmpty() && !originFile().exists()) writeText(originFile(), p.toJson());
        rebuildPlayer(at);
        refresh(said);
        say(status.getText().toString());
    }

    private void doUndo() {
        if (undo.isEmpty()) {
            say("Немає чого скасовувати");
            return;
        }
        long at = pos();
        redo.push(p.toJson());
        p = Project.fromJson(undo.pop());
        afterChange("Скасовано", at);
    }

    private void doRedo() {
        if (redo.isEmpty()) {
            say("Немає чого повторювати");
            return;
        }
        long at = pos();
        undo.push(p.toJson());
        p = Project.fromJson(redo.pop());
        afterChange("Повторено", at);
    }

    private File projectFile() {
        return new File(getFilesDir(), "project.json");
    }

    private void save() {
        writeText(projectFile(), p.toJson());
    }

    // ------------------------------------------------------------------ файли

    private void pick(int req, String[] mimes) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, mimes).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            say("Не вдалося відкрити вибір файлів");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_VOICE) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty()) runCommand(r.get(0));
            return;
        }
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        for (Uri u : uris) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) { }
        }
        addFiles(uris, req == REQ_EXTRA, false);
    }

    private void handleIntent(Intent in) {
        if (in == null) return;
        String a = in.getAction();
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(a)) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            ArrayList<Uri> l = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) uris.addAll(l);
        } else if ((Intent.ACTION_VIEW.equals(a) || Intent.ACTION_EDIT.equals(a)) && in.getData() != null) {
            uris.add(in.getData());
        } else if ("ua.nika.montazh.INSTALL_UPDATE".equals(a)) {
            Updater.check(this, true, this::say);
            return;
        }
        if (uris.isEmpty()) return;
        in.setAction(null);
        // файли з інших програм доступні недовго: копія до себе
        addFiles(uris, false, true);
    }

    /** Додати файли: шматками проєкту чи додатковим звуком. Відомості читаються не з головного потоку. */
    private void addFiles(List<Uri> uris, boolean asExtra, boolean copyFirst) {
        say("Читаю " + (uris.size() == 1 ? "файл" : "файли") + "…");
        bg(() -> {
            List<Project.Clip> got = new ArrayList<>();
            StringBuilder bad = new StringBuilder();
            for (Uri u0 : uris) {
                try {
                    Uri u = copyFirst ? copyIn(u0) : u0;
                    got.add(Media.probe(this, u));
                } catch (Exception e) {
                    Journal.add(this, "файл не прочитано " + u0 + ": " + e);
                    bad.append(Media.displayName(this, u0)).append("; ");
                }
            }
            ui(() -> {
                if (bad.length() > 0) info("Не всі файли", "Не вдалося прочитати: " + bad + "Можливо, це не відео і не звук.");
                if (got.isEmpty()) return;
                if (asExtra) {
                    change();
                    for (Project.Clip c : got) {
                        c.video = false;
                        p.extra.add(c);
                    }
                    afterChange("Додано додатковий звук: " + got.get(0).name, pos());
                    return;
                }
                placeClips(got);
            });
        });
    }

    private void placeClips(List<Project.Clip> got) {
        boolean newVideo = false, newAudioOnly = false;
        for (Project.Clip c : got) {
            if (c.video) newVideo = true;
            else newAudioOnly = true;
        }
        if (p.isEmpty() && newVideo && newAudioOnly) {
            List<Project.Clip> vids = new ArrayList<>(), auds = new ArrayList<>();
            for (Project.Clip c : got) (c.video ? vids : auds).add(c);
            change();
            p.clips.addAll(vids);
            p.extra.addAll(auds);
            afterChange("Додано відео: " + vids.size() + ". Звукові файли додано поверх відео як додатковий звук", 0);
            return;
        }
        if (!p.isEmpty() && p.hasVideo() && newAudioOnly && !newVideo) {
            confirm("Звук без відео", "Це звук без картинки. Додати його поверх відео як музику чи голос?", () -> {
                change();
                p.extra.addAll(got);
                afterChange("Додано додатковий звук", pos());
            });
            return;
        }
        if (!p.isEmpty() && !p.hasVideo() && newVideo) {
            info("Проєкт зі звуком", "Зараз проєкт лише зі звуку, а цей файл з відео. Почніть новий проєкт для відео, "
                    + "або в цьому проєкті беріть звук: кнопка «Додати музику чи голос поверх» бере і звук з відео.");
            return;
        }
        if (p.isEmpty()) {
            change();
            p.clips.addAll(got);
            afterChange("Додано: " + got.get(0).name + (got.size() > 1 ? " і ще " + (got.size() - 1) : "")
                    + ", " + Project.say(p.duration()), 0);
            return;
        }
        long at = pos();
        new AlertDialog.Builder(this).setTitle("Куди додати")
                .setItems(new String[]{"У кінець проєкту", "У місце, де я зараз (" + Project.say(at) + ")", "На початок"}, (d, w) -> {
                    change();
                    int idx = w == 0 ? p.clips.size() : w == 2 ? 0 : p.insertIndex(at);
                    p.clips.addAll(idx, got);
                    if (!p.text.isEmpty()) p.textStale = true;
                    afterChange("Додано " + got.size() + " " + plural(got.size(), "файл", "файли", "файлів"), p.startOf(idx));
                }).show();
    }

    /** Копія файлу з іншої програми в папку програми (повертає її адресу). */
    private Uri copyIn(Uri u) throws Exception {
        File dir = new File(getFilesDir(), "media");
        dir.mkdirs();
        String name = Media.displayName(this, u).replaceAll("[\\\\/:*?\"<>|]", "_");
        File f = new File(dir, System.currentTimeMillis() + "-" + name);
        try (InputStream in = getContentResolver().openInputStream(u); OutputStream o = new FileOutputStream(f)) {
            if (in == null) throw new IllegalStateException("файл не відкрився");
            Media.copy(in, o);
        }
        return Uri.fromFile(f);
    }

    private void clipList() {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        String[] items = new String[p.clips.size()];
        for (int i = 0; i < items.length; i++) {
            Project.Clip c = p.clips.get(i);
            items[i] = (i + 1) + ". " + c.name + ", з " + Project.clock(p.startOf(i)) + ", довжина " + Project.say(c.len());
        }
        new AlertDialog.Builder(this).setTitle("Шматки проєкту").setItems(items, (d, w) -> clipMenu(w))
                .setNegativeButton("Закрити", null).show();
    }

    private void clipMenu(int i) {
        new AlertDialog.Builder(this).setTitle("Шматок " + (i + 1))
                .setItems(new String[]{"Послухати", "Вибрати як відрізок", "Перемістити вище", "Перемістити нижче", "Видалити"}, (d, w) -> {
                    if (w == 0) {
                        seek(p.startOf(i));
                        stopAt = p.startOf(i) + p.clips.get(i).len();
                        player.play();
                    } else if (w == 1) {
                        p.markA = p.startOf(i);
                        p.markB = p.markA + p.clips.get(i).len();
                        save();
                        refresh("Шматок " + (i + 1) + " вибрано");
                    } else if (w == 2 || w == 3) {
                        change();
                        p.moveClip(i, w == 2 ? -1 : 1);
                        afterChange("Переміщено", p.startOf(Math.max(0, Math.min(p.clips.size() - 1, i + (w == 2 ? -1 : 1)))));
                    } else {
                        change();
                        p.removeClip(i);
                        afterChange("Шматок видалено", p.startOf(Math.min(i, Math.max(0, p.clips.size() - 1))));
                    }
                }).show();
    }

    // ------------------------------------------------------------------ звук

    private void volumeDialog(boolean orig) {
        String[] names = {"Тихо, 25%", "Половина, 50%", "75%", "Як є, 100%", "Голосніше, 150%", "Дуже голосно, 200%"};
        float[] vals = {0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f};
        new AlertDialog.Builder(this).setTitle(orig ? "Гучність звуку відео" : "Гучність додаткового звуку")
                .setItems(names, (d, w) -> {
                    change();
                    if (orig) p.origVol = vals[w];
                    else p.extraVol = vals[w];
                    afterChange("Гучність " + Math.round(vals[w] * 100) + " відсотків. Почуєте у збереженому відео", pos());
                }).show();
    }

    private void extraDialog() {
        if (p.extra.isEmpty()) {
            say("Додаткового звуку немає. Кнопка «Додати музику чи голос поверх».");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Додатковий звук: " + p.extra.size() + " " + plural(p.extra.size(), "файл", "файли", "файлів"))
                .setItems(new String[]{"Гучність (зараз " + Math.round(p.extraVol * 100) + "%)",
                        "Грати по колу до кінця відео: " + (p.extraLoop ? "так" : "ні"),
                        "Прибрати весь додатковий звук"}, (d, w) -> {
                    if (w == 0) volumeDialog(false);
                    else if (w == 1) {
                        change();
                        p.extraLoop = !p.extraLoop;
                        afterChange(p.extraLoop ? "Додатковий звук гратиме по колу" : "Додатковий звук гратиме один раз", pos());
                    } else {
                        change();
                        p.extra.clear();
                        afterChange("Додатковий звук прибрано", pos());
                    }
                }).show();
    }

    private void ttsDialog() {
        LinearLayout l = form();
        EditText t = field(l, "Текст для озвучення", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        t.setMinLines(4);
        List<String> modes = new ArrayList<>();
        modes.add(p.isEmpty() || !p.hasVideo() ? "Окремим шматком у місце, де я зараз" : "Голосом поверх відео (додатковий звук)");
        modes.add("Лише зберегти звуковий файл");
        new AlertDialog.Builder(this).setTitle("Озвучити текст").setView(l)
                .setPositiveButton(modes.get(0), (d, w) -> tts(t.getText().toString(), 0))
                .setNeutralButton(modes.get(1), (d, w) -> tts(t.getText().toString(), 1))
                .setNegativeButton("Скасувати", null).show();
    }

    private void tts(String text, int mode) {
        if (text.trim().isEmpty()) {
            say("Текст порожній");
            return;
        }
        say("Озвучую текст…");
        bg(() -> {
            try {
                List<File> files = Media.speak(this, text, new File(getFilesDir(), "media"));
                List<Project.Clip> clips = new ArrayList<>();
                for (File f : files) clips.add(Media.probe(this, Uri.fromFile(f)));
                for (Project.Clip c : clips) c.name = "Озвучений текст";
                ui(() -> {
                    if (mode == 1) {
                        Project tmp = new Project();
                        tmp.clips.addAll(clips);
                        exportProject(tmp, Media.AUDIO, "Озвучення");
                        return;
                    }
                    change();
                    long at = pos();
                    if (p.hasVideo()) {
                        p.extra.addAll(clips);
                        afterChange("Озвучений текст додано поверх відео, від початку. Гучність відео можна зменшити", at);
                    } else {
                        int idx = p.isEmpty() ? 0 : p.insertIndex(at);
                        p.clips.addAll(idx, clips);
                        if (!p.text.isEmpty()) p.textStale = true;
                        afterChange("Озвучений текст вставлено", p.startOf(idx));
                    }
                });
            } catch (Exception e) {
                Journal.add(this, "озвучення: " + e);
                ui(() -> info("Озвучення", "Не вдалося озвучити: " + e.getMessage()
                        + ". Перевірте синтезатор: Налаштування, «Голос для озвучення тексту»."));
            }
        });
    }

    private void pausesDialog() {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        String[] names = {"Довші за пів секунди", "Довші за 1 секунду", "Довші за 1,5 секунди", "Довші за 2 секунди"};
        long[] ms = {700, 1000, 1500, 2000};
        new AlertDialog.Builder(this).setTitle("Які паузи прибрати").setItems(names, (d, w) -> removePauses(ms[w])).show();
    }

    private void removePauses(long min) {
        if (busy) {
            say("Зачекайте, попередня дія ще триває");
            return;
        }
        busy = true;
        say("Шукаю паузи. Це може тривати хвилину…");
        bg(() -> {
            try {
                List<long[]> s = Media.silences(this, p, min);
                ui(() -> {
                    busy = false;
                    if (s.isEmpty()) {
                        info("Паузи", "Пауз такої довжини не знайдено.");
                        return;
                    }
                    long total = 0;
                    for (long[] r : s) total += r[1] - r[0];
                    final long tot = total;
                    confirm("Паузи", "Знайдено пауз: " + s.size() + ", разом " + Project.say(total) + ". Прибрати їх?", () -> {
                        change();
                        for (int i = s.size() - 1; i >= 0; i--) p.cut(s.get(i)[0], s.get(i)[1]);
                        afterChange("Прибрано " + s.size() + " " + plural(s.size(), "паузу", "паузи", "пауз") + ", " + Project.say(tot), 0);
                    });
                });
            } catch (Exception e) {
                Journal.add(this, "паузи: " + e);
                ui(() -> {
                    busy = false;
                    info("Паузи", "Не вдалося знайти паузи: " + e.getMessage());
                });
            }
        });
    }

    // ------------------------------------------------------------------ текст

    private void transcribeDialog() {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        String[] langs = {"Українська", "Англійська", "Російська", "Польська", "Німецька", "Визначити саму"};
        new AlertDialog.Builder(this).setTitle("Якою мовою говорять").setItems(langs, (d, w) -> transcribe(langs[w].toLowerCase())).show();
    }

    private void transcribe(String lang) {
        if (busy) {
            say("Зачекайте, попередня дія ще триває");
            return;
        }
        busy = true;
        File speech = new File(getCacheDir(), "speech.m4a");
        showProgress("Розшифровка", "Готую звук…");
        running = Media.export(this, p, Media.SPEECH, speech, new Media.Done() {
            @Override
            public void progress(int pct) {
                setProgress("Готую звук: " + pct + "%");
            }

            @Override
            public void ok(File out, long ms) {
                running = null;
                setProgress("Надсилаю помічнику ШІ. Довгий запис — кілька хвилин…");
                bg(() -> {
                    try {
                        List<Project.Seg> segs = Ai.transcribe(MainActivity.this, out, lang);
                        ui(() -> {
                            busy = false;
                            hideProgress();
                            change();
                            p.text.clear();
                            p.text.addAll(segs);
                            p.textStale = false;
                            afterChange("Розшифровано: " + segs.size() + " " + plural(segs.size(), "рядок", "рядки", "рядків")
                                    + ". Кнопка «Монтаж за текстом»", pos());
                        });
                    } catch (Exception e) {
                        ui(() -> {
                            busy = false;
                            hideProgress();
                            info("Розшифровка", "Не вдалося: " + e.getMessage());
                        });
                    }
                });
            }

            @Override
            public void fail(String why) {
                running = null;
                busy = false;
                hideProgress();
                info("Розшифровка", why);
            }
        });
        if (running == null && busy) {
            busy = false;
            hideProgress();
        }
    }

    private String[] textLines() {
        String[] items = new String[p.text.size()];
        for (int i = 0; i < items.length; i++) {
            Project.Seg s = p.text.get(i);
            items[i] = Project.clock(s.s) + ". " + s.t;
        }
        return items;
    }

    private boolean needText() {
        if (p.text.isEmpty()) {
            say("Тексту ще немає. Спершу «Розшифрувати мову в текст».");
            return false;
        }
        if (p.textStale) say("Увага: після переставлянь текст застарів, часи можуть не збігатися. Краще розшифрувати ще раз.");
        return true;
    }

    private void findByText() {
        if (!needText()) return;
        new AlertDialog.Builder(this).setTitle("Перейти до рядка").setItems(textLines(), (d, w) -> {
            seek(p.text.get(w).s);
            stopAt = p.text.get(w).e;
            player.play();
        }).setNegativeButton("Закрити", null).show();
    }

    /** Відмітити рядки тексту і видалити їх з відео (або залишити тільки їх). */
    private void textEdit() {
        if (!needText()) return;
        boolean[] chk = new boolean[p.text.size()];
        new AlertDialog.Builder(this).setTitle("Відмітьте рядки")
                .setMultiChoiceItems(textLines(), chk, (d, w, on) -> chk[w] = on)
                .setPositiveButton("Видалити відмічені", (d, w) -> cutLines(chk, false))
                .setNeutralButton("Залишити лише відмічені", (d, w) -> cutLines(chk, true))
                .setNegativeButton("Закрити", null).show();
    }

    private void cutLines(boolean[] chk, boolean keepOnly) {
        List<long[]> ranges = new ArrayList<>();
        int n = 0;
        for (int i = 0; i < chk.length; i++) {
            if (chk[i] != keepOnly) {
                Project.Seg s = p.text.get(i);
                ranges.add(new long[]{s.s, s.e});
            }
            if (chk[i]) n++;
        }
        if (n == 0) {
            say("Нічого не відмічено");
            return;
        }
        if (keepOnly) {
            // залишити: вирізати все між відміченими, а також до першого й після останнього
            List<long[]> keep = new ArrayList<>();
            for (int i = 0; i < chk.length; i++) if (chk[i]) keep.add(new long[]{p.text.get(i).s, p.text.get(i).e});
            ranges.clear();
            long prev = 0;
            for (long[] k : keep) {
                if (k[0] > prev) ranges.add(new long[]{prev, k[0]});
                prev = Math.max(prev, k[1]);
            }
            if (prev < p.duration()) ranges.add(new long[]{prev, p.duration()});
        }
        List<long[]> merged = merge(ranges);
        change();
        for (int i = merged.size() - 1; i >= 0; i--) p.cut(merged.get(i)[0], merged.get(i)[1]);
        afterChange(keepOnly ? "Залишено відмічене, " + Project.say(p.duration()) : "Видалено рядків: " + n, 0);
    }

    private static List<long[]> merge(List<long[]> in) {
        List<long[]> r = new ArrayList<>(in);
        Collections.sort(r, (x, y) -> Long.compare(x[0], y[0]));
        List<long[]> out = new ArrayList<>();
        for (long[] x : r) {
            if (x[1] <= x[0]) continue;
            if (!out.isEmpty() && x[0] <= out.get(out.size() - 1)[1] + 100) {
                out.get(out.size() - 1)[1] = Math.max(out.get(out.size() - 1)[1], x[1]);
            } else {
                out.add(new long[]{x[0], x[1]});
            }
        }
        return out;
    }

    private void saveSrt() {
        if (!needText()) return;
        gate(() -> bg(() -> {
            try {
                File f = new File(new File(getFilesDir(), "exports"), "Субтитри-" + stamp() + ".srt");
                f.getParentFile().mkdirs();
                writeText(f, Media.srt(p.text));
                ui(() -> startActivity(Media.shareIntent(this, f, "application/x-subrip")));
            } catch (Exception e) {
                ui(() -> info("Субтитри", "Не вдалося: " + e.getMessage()));
            }
        }));
    }

    // ------------------------------------------------------------------ помічник ШІ

    private void voiceCommand() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uk-UA")
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажіть, що зробити з відео");
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            say("На телефоні немає розпізнавання мови. Скористайтеся кнопкою «Написати команду».");
        }
    }

    private boolean needAi() {
        if (Ai.anyKey(this)) return true;
        confirm("Помічник ШІ", "Ще немає ключа жодного помічника. Ключ Gemini безкоштовний: його дає Google. Відкрити налаштування помічників?",
                this::aiSettings);
        return false;
    }

    private static final String SYS_BASE =
            "Ти — помічник у програмі «Ніка Монтаж», відео- та аудіоредакторі для незрячих на Android. Людина не бачить " +
            "екран і користується скрінрідером. Відповідай українською (або мовою людини), коротко, ясно, без markdown, " +
            "без зірочок і решіток. Час пиши словами чи як 1:05, не мілісекундами.";

    private static final String SYS_CMD = SYS_BASE +
            " Зараз ти виконуєш команди монтажу. Поверни ТІЛЬКИ JSON: {\"say\":\"що відповісти людині\",\"actions\":[...]}. " +
            "Дії (час у секундах від початку проєкту, дробові можна): " +
            "{\"op\":\"cut\",\"from\":0,\"to\":10} — вирізати відрізок; {\"op\":\"keep\",\"from\":5,\"to\":60} — залишити тільки відрізок; " +
            "{\"op\":\"split\",\"at\":12} — розрізати; {\"op\":\"seek\",\"to\":30} — перейти; {\"op\":\"mark\",\"from\":1,\"to\":2} — вибрати відрізок; " +
            "{\"op\":\"mute\",\"on\":true} — вимкнути/увімкнути звук відео; {\"op\":\"orig_volume\",\"value\":0.5}; {\"op\":\"extra_volume\",\"value\":0.3}; " +
            "{\"op\":\"format\",\"value\":\"tiktok\"} (keep, tiktok, reels, stories, igpost, facebook, shorts, youtube, 1x1); " +
            "{\"op\":\"subtitles\",\"on\":true}; {\"op\":\"speed\",\"value\":1.5}; {\"op\":\"fade\",\"in\":true,\"out\":true}; " +
            "{\"op\":\"rotate\",\"value\":90}; {\"op\":\"title\",\"text\":\"...\",\"from\":0,\"to\":4,\"place\":\"top\"} — свій напис " +
            "(place: top, center, bottom); " +
            "{\"op\":\"remove_pauses\",\"min\":1.0}; {\"op\":\"transcribe\"}; {\"op\":\"tts\",\"text\":\"...\"} — озвучити текст; " +
            "{\"op\":\"export\"} — зберегти відео; {\"op\":\"export_audio\"} — зберегти лише звук. " +
            "Кілька вирізань став від кінця до початку. Слова-паразити чи зайві фрази вирізай за часами з розшифровки. " +
            "Якщо для команди потрібна розшифровка, а її немає — дай дію transcribe і скажи, щоб людина повторила команду потім. " +
            "Якщо команда незрозуміла або це просто запитання — actions порожній, а в say відповідь чи уточнення. " +
            "Нічого не вигадуй про вміст відео, якщо не знаєш.";

    private void runCommand(String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) return;
        if (!needAi()) return;
        say("Думаю над командою: " + cmd);
        String user = "Проєкт:\n" + p.describe(pos()) + "\n\nКоманда людини: " + cmd;
        bg(() -> {
            try {
                Ai.Answer a = Ai.ask(this, SYS_CMD, user, null, true);
                JSONObject o = new JSONObject(jsonPart(a.text));
                JSONArray acts = o.optJSONArray("actions");
                String saidText = o.optString("say", "");
                ui(() -> showPlan(a.who, saidText, acts == null ? new JSONArray() : acts));
            } catch (Exception e) {
                ui(() -> info("Помічник", "Не вдалося: " + e.getMessage()));
            }
        });
    }

    private static String jsonPart(String t) {
        String s = Ai.stripFence(t);
        int a = s.indexOf('{'), b = s.lastIndexOf('}');
        return a >= 0 && b > a ? s.substring(a, b + 1) : s;
    }

    private void showPlan(String who, String saidText, JSONArray acts) {
        if (acts.length() == 0) {
            info(Ai.name(who), saidText.isEmpty() ? "Помічник нічого не запропонував." : saidText);
            return;
        }
        StringBuilder b = new StringBuilder(saidText);
        b.append("\n\nЩо буде зроблено:");
        for (int i = 0; i < acts.length(); i++) b.append("\n").append(i + 1).append(". ").append(human(acts.optJSONObject(i)));
        new AlertDialog.Builder(this).setTitle(Ai.name(who)).setMessage(b.toString())
                .setPositiveButton("Виконати", (d, w) -> apply(acts))
                .setNegativeButton("Скасувати", null).show();
    }

    private static long sec(JSONObject o, String k) {
        return Math.round(o.optDouble(k, -1) * 1000);
    }

    private String human(JSONObject o) {
        if (o == null) return "?";
        switch (o.optString("op")) {
            case "cut": return "вирізати від " + Project.clock(sec(o, "from")) + " до " + Project.clock(sec(o, "to"));
            case "keep": return "залишити тільки від " + Project.clock(sec(o, "from")) + " до " + Project.clock(sec(o, "to"));
            case "split": return "розрізати в " + Project.clock(sec(o, "at"));
            case "seek": return "перейти до " + Project.clock(sec(o, "to"));
            case "mark": return "вибрати відрізок " + Project.clock(sec(o, "from")) + " – " + Project.clock(sec(o, "to"));
            case "mute": return o.optBoolean("on", true) ? "вимкнути звук відео" : "увімкнути звук відео";
            case "orig_volume": return "гучність звуку відео " + Math.round(o.optDouble("value", 1) * 100) + "%";
            case "extra_volume": return "гучність додаткового звуку " + Math.round(o.optDouble("value", 1) * 100) + "%";
            case "format": return "формат: " + Media.formatName(o.optString("value", "keep"));
            case "speed": return "швидкість " + Math.round(o.optDouble("value", 1) * 100) + "%";
            case "fade": return "плавна поява: " + yes(o.optBoolean("in")) + ", плавне зникання: " + yes(o.optBoolean("out"));
            case "rotate": return "поворот на " + o.optInt("value") + " градусів";
            case "title": return "напис «" + Ai.cut(o.optString("text"), 80) + "» з " + Project.clock(sec(o, "from")) + " до " + Project.clock(sec(o, "to"));
            case "subtitles": return o.optBoolean("on", true) ? "вшити субтитри" : "не вшивати субтитри";
            case "remove_pauses": return "прибрати паузи довші за " + o.optDouble("min", 1) + " с";
            case "transcribe": return "розшифрувати мову в текст";
            case "tts": return "озвучити текст: " + Ai.cut(o.optString("text"), 120);
            case "export": return "зберегти готове відео";
            case "export_audio": return "зберегти лише звук";
            default: return "невідома дія " + o.optString("op") + " (буде пропущена)";
        }
    }

    /** Виконати план помічника: спершу всі швидкі зміни (одним кроком для «Скасувати»), потім одна довга дія. */
    private void apply(JSONArray acts) {
        change();
        long d = p.duration();
        Runnable later = null;
        int done = 0;
        for (int i = 0; i < acts.length(); i++) {
            JSONObject o = acts.optJSONObject(i);
            if (o == null) continue;
            String op = o.optString("op");
            long a = clamp(sec(o, "from"), d), b = clamp(sec(o, "to"), d);
            switch (op) {
                case "cut":
                    if (b > a) {
                        p.cut(a, b);
                        done++;
                    }
                    break;
                case "keep":
                    if (b > a) {
                        p.keep(a, b);
                        done++;
                    }
                    break;
                case "split":
                    if (p.split(clamp(sec(o, "at"), d))) done++;
                    break;
                case "mark":
                    if (b > a) {
                        p.markA = a;
                        p.markB = b;
                        done++;
                    }
                    break;
                case "mute":
                    p.muteOrig = o.optBoolean("on", true);
                    done++;
                    break;
                case "orig_volume":
                    p.origVol = (float) Math.max(0, Math.min(2, o.optDouble("value", 1)));
                    done++;
                    break;
                case "extra_volume":
                    p.extraVol = (float) Math.max(0, Math.min(2, o.optDouble("value", 1)));
                    done++;
                    break;
                case "format":
                    String f = o.optString("value", "keep");
                    if (f.equals("keep") || Media.formatIndex(f) != 0) {
                        p.format = f;
                        done++;
                    }
                    break;
                case "subtitles":
                    p.burnSubs = o.optBoolean("on", true) && !p.text.isEmpty();
                    done++;
                    break;
                case "speed":
                    double sp = o.optDouble("value", 1);
                    if (sp >= 0.25 && sp <= 4) {
                        p.speed = (float) sp;
                        done++;
                    }
                    break;
                case "fade":
                    p.fadeIn = o.optBoolean("in", p.fadeIn);
                    p.fadeOut = o.optBoolean("out", p.fadeOut);
                    done++;
                    break;
                case "rotate":
                    int r = o.optInt("value");
                    if (r == 0 || r == 90 || r == 180 || r == 270) {
                        p.rotate = r;
                        done++;
                    }
                    break;
                case "title":
                    String tt = o.optString("text").trim();
                    if (!tt.isEmpty() && b > a && p.hasVideo()) {
                        Project.Seg g = new Project.Seg(a, b, tt);
                        String pl = o.optString("place", "bottom");
                        g.place = pl.startsWith("top") ? 0 : pl.startsWith("center") ? 1 : 2;
                        p.titles.add(g);
                        done++;
                    }
                    break;
                case "seek":
                    final long to = clamp(sec(o, "to"), d);
                    main.postDelayed(() -> seek(to), 300);
                    done++;
                    break;
                case "remove_pauses":
                    if (later == null) {
                        long min = Math.max(300, Math.round(o.optDouble("min", 1) * 1000));
                        later = () -> removePauses(min);
                    }
                    break;
                case "transcribe":
                    if (later == null) later = () -> transcribe("визначити саму");
                    break;
                case "tts":
                    if (later == null) {
                        String t = o.optString("text");
                        later = () -> tts(t, 0);
                    }
                    break;
                case "export":
                    if (later == null) later = () -> exportNow(Media.FULL);
                    break;
                case "export_audio":
                    if (later == null) later = () -> exportNow(Media.AUDIO);
                    break;
                default:
                    break;
            }
        }
        if (done == 0) undo.pop();
        else afterChange("Виконано дій: " + done, Math.min(pos(), p.duration()));
        if (later != null) main.postDelayed(later, 600);
    }

    private static long clamp(long t, long d) {
        return Math.max(0, Math.min(t, d));
    }

    private void describeNow() {
        if (p.isEmpty() || !needAi()) return;
        if (!p.hasVideo()) {
            say("У проєкті немає відео, лише звук");
            return;
        }
        long t = pos();
        say("Дивлюся кадр…");
        bg(() -> {
            List<byte[]> fr = Media.framesAround(this, p, t);
            String near = textNear(t, 5000);
            try {
                Ai.Answer a = Ai.ask(this, SYS_BASE, "Це три кадри відео: за секунду до, у мить " + Project.clock(t)
                        + " і через секунду. Опиши коротко для незрячого автора відео, що видно: хто чи що в кадрі, що "
                        + "відбувається, текст на екрані. Скажи, якщо кадр темний, розмитий, завалений набік, або обличчя чи "
                        + "предмет обрізані краєм. 3–6 речень." + (near.isEmpty() ? "" : "\nУ цей час звучить: " + near), fr, false);
                ui(() -> info("Що на екрані, " + Project.clock(t), a.text));
            } catch (Exception e) {
                ui(() -> info("Помічник", "Не вдалося: " + e.getMessage()));
            }
        });
    }

    private void describeAll() {
        if (p.isEmpty() || !needAi()) return;
        say("Дивлюся відео. Це може тривати хвилину…");
        bg(() -> {
            int n = p.hasVideo() ? (int) Math.max(4, Math.min(16, p.duration() / 10000)) : 0;
            List<byte[]> fr = n > 0 ? Media.framesAll(this, p, n) : new ArrayList<>();
            StringBuilder times = new StringBuilder();
            for (int i = 0; i < n; i++) times.append(Project.clock(p.duration() * (2L * i + 1) / (2L * n))).append(i + 1 < n ? ", " : "");
            try {
                Ai.Answer a = Ai.ask(this, SYS_BASE, "Опиши все відео для незрячого автора: про що воно, які сцени і приблизно "
                        + "коли, що видно, чи все гаразд із кадром (світло, різкість, обрізані обличчя). "
                        + (n > 0 ? "Кадри взято в такі моменти: " + times + ". " : "Відео немає, лише звук. ")
                        + "\nПроєкт:\n" + p.describe(pos()), fr, false);
                ui(() -> info("Опис відео", a.text));
            } catch (Exception e) {
                ui(() -> info("Помічник", "Не вдалося: " + e.getMessage()));
            }
        });
    }

    private void titles() {
        if (p.isEmpty() || !needAi()) return;
        say("Придумую назву й опис…");
        bg(() -> {
            List<byte[]> fr = p.hasVideo() ? Media.framesAll(this, p, 6) : new ArrayList<>();
            try {
                Ai.Answer a = Ai.ask(this, SYS_BASE, "Придумай для цього відео: 3 варіанти короткої назви; опис для YouTube "
                        + "(3–5 речень); підпис для TikTok (1–2 речення з емодзі); 10 хештегів. Кожну частину з нового рядка "
                        + "з підписом «Назви:», «Опис:», «TikTok:», «Хештеги:».\nПроєкт:\n" + p.describe(pos()), fr, false);
                ui(() -> info("Назва, опис і хештеги", a.text));
            } catch (Exception e) {
                ui(() -> info("Помічник", "Не вдалося: " + e.getMessage()));
            }
        });
    }

    private void freeQuestion(String q) {
        if (p.isEmpty() || q.trim().isEmpty() || !needAi()) return;
        long t = pos();
        say("Питаю помічника…");
        bg(() -> {
            List<byte[]> fr = p.hasVideo() ? Media.framesAround(this, p, t) : new ArrayList<>();
            try {
                Ai.Answer a = Ai.ask(this, SYS_BASE, "Кадри — навколо моменту " + Project.clock(t) + ".\nПроєкт:\n"
                        + p.describe(t) + "\n\nЗапитання людини: " + q, fr, false);
                ui(() -> info(Ai.name(a.who), a.text));
            } catch (Exception e) {
                ui(() -> info("Помічник", "Не вдалося: " + e.getMessage()));
            }
        });
    }

    private String textNear(long t, long span) {
        StringBuilder b = new StringBuilder();
        for (Project.Seg s : p.text) if (s.e > t - span && s.s < t + span) b.append(s.t).append(' ');
        return b.toString().trim();
    }

    // ------------------------------------------------------------------ готове відео

    private void formatDialog() {
        String[] names = new String[Media.FORMATS.length];
        for (int i = 0; i < names.length; i++) names[i] = Media.FORMATS[i][1];
        new AlertDialog.Builder(this).setTitle("Для якої програми відео").setItems(names, (d, w) -> {
            change();
            p.format = Media.FORMATS[w][0];
            afterChange("Формат: " + names[w] + (w == 0 ? "" : ". Відео вписується повністю, вільне місце буде чорним"), pos());
            String warn = Media.formatWarning(p);
            if (warn != null) info("Тривалість", warn);
        }).show();
    }

    private void exportNow(int mode) {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        String warn = mode == Media.FULL && p.hasVideo() ? Media.formatWarning(p) : null;
        Runnable go = () -> exportProject(p, mode, mode == Media.AUDIO || !p.hasVideo() ? "Звук" : "Відео");
        if (warn != null) confirm("Тривалість", warn + "\n\nСтворити все одно?", go);
        else go.run();
    }

    private void exportProject(Project what, int mode, String kind) {
        if (busy) {
            say("Зачекайте, попередня дія ще триває");
            return;
        }
        busy = true;
        boolean video = mode == Media.FULL && what.hasVideo();
        String name = "Montazh-" + stamp() + (video ? ".mp4" : ".m4a");
        File dir = new File(getFilesDir(), "exports");
        dir.mkdirs();
        // «Мої файли»: залишаються 50 останніх (копії є в «Фільми»/«Музика»)
        File[] old = dir.listFiles();
        if (old != null && old.length > 50) {
            java.util.Arrays.sort(old, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
            for (int i = 0; i < old.length - 50; i++) old[i].delete();
        }
        File out = new File(dir, name);
        lastPct = -1;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showProgress(kind + ": збираю", "Почалося. Не закривайте програму.");
        running = Media.export(this, what, mode, out, new Media.Done() {
            @Override
            public void progress(int pct) {
                setProgress("Зібрано " + pct + "%");
                if (pct / 10 != lastPct / 10) {
                    lastPct = pct;
                    if (pct > 0) status.announceForAccessibility(pct + " відсотків");
                }
            }

            @Override
            public void ok(File f, long ms) {
                running = null;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                setProgress("Зберігаю…");
                bg(() -> {
                    String where;
                    try {
                        where = Media.saveToGallery(MainActivity.this, f, video, name);
                    } catch (Exception e) {
                        Journal.add(MainActivity.this, "збереження: " + e);
                        where = "у галерею зберегти не вдалося (" + e.getMessage() + "), але файлом можна поділитися";
                    }
                    Cfg.put(MainActivity.this, "last_export", f.getAbsolutePath());
                    final String w = where;
                    ui(() -> {
                        busy = false;
                        hideProgress();
                        new AlertDialog.Builder(MainActivity.this).setTitle("Готово")
                                .setMessage(kind + " готове, " + Project.say(ms) + ", " + Math.max(1, f.length() / (1024 * 1024)) + " МБ.\nЗбережено: " + w)
                                .setPositiveButton("Поділитися", (d, x) -> share(f))
                                .setNegativeButton("Добре", null).show();
                    });
                });
            }

            @Override
            public void fail(String why) {
                running = null;
                busy = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                hideProgress();
                info("Не вдалося", why);
            }
        });
        if (running == null && busy) {
            busy = false;
            hideProgress();
        }
    }

    private void share(File f) {
        try {
            startActivity(Media.shareIntent(this, f, f.getName().endsWith(".mp4") ? "video/mp4" : "audio/mp4"));
        } catch (Exception e) {
            say("Не вдалося поділитися: " + e.getMessage());
        }
    }

    private void shareLast() {
        String path = Cfg.s(this, "last_export", "");
        File f = new File(path);
        if (path.isEmpty() || !f.exists()) {
            say("Ще нічого не збережено");
            return;
        }
        share(f);
    }

    private void showProgress(String title, String msg) {
        hideProgress();
        progressDlg = new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setCancelable(false)
                .setNegativeButton("Зупинити", (d, w) -> {
                    if (running != null) {
                        try {
                            running.cancel();
                        } catch (Exception ignored) { }
                        running = null;
                    }
                    busy = false;
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    say("Зупинено");
                }).show();
    }

    private void setProgress(String msg) {
        if (progressDlg != null && progressDlg.isShowing()) progressDlg.setMessage(msg);
    }

    private void hideProgress() {
        if (progressDlg != null) {
            try {
                progressDlg.dismiss();
            } catch (Exception ignored) { }
            progressDlg = null;
        }
    }

    // ------------------------------------------------------------------ ключ без Ніки і донат

    /** Як у Ніці Плейстрім: з Нікою все працює, без Ніки збереження, озвучення й ШІ — з ключем. */
    private void gate(Runnable r) {
        if (NikaGuard.allowed(this)) {
            r.run();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Потрібна Ніка або ключ")
                .setMessage("Збереження, озвучення і помічник ШІ працюють, коли на телефоні ввімкнена Ніка або Ніка SmartKey. "
                        + "Тут вони не знайдені чи вимкнені. Прослуховувати й монтувати можна й так.\n\n"
                        + "Щоб працювати без Ніки, потрібен ключ: його можна попросити в розробника просто тут, і програма "
                        + "отримає його сама.")
                .setPositiveButton("Попросити ключ", (d, w) -> askKey())
                .setNeutralButton("Ключ без Ніки", (d, w) -> activationDialog())
                .setNegativeButton("Пізніше", null).show();
    }

    private void activationDialog() {
        String code = Activation.code(this);
        List<String> items = new ArrayList<>();
        items.add("Код телефона: " + code + ". Скопіювати");
        items.add("Ввести ключ");
        items.add("Попросити ключ через інтернет");
        items.add("Підтримати донатом");
        items.add("Написати розробнику в Telegram");
        if (Activation.pending(this)) items.add("Перевірити, чи прийшов ключ");
        String state = Activation.status(this) + (Activation.active(this) ? ""
                : NikaGuard.nikaOn(this) ? ". Ніка ввімкнена, усе працює" : ". Без Ніки збереження і ШІ не працюють");
        new AlertDialog.Builder(this).setTitle(state)
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    switch (w) {
                        case 0: copy(code); break;
                        case 1: enterKey(); break;
                        case 2: askKey(); break;
                        case 3: payInfo(); break;
                        case 4: open("https://t.me/Volodymyr0412sh"); break;
                        default:
                            bg(() -> {
                                String r = Activation.poll(this);
                                ui(() -> say("ok".equals(r) ? "Ключ прийнято. " + Activation.status(this)
                                        : "no".equals(r) ? "Розробник не підтвердив запит" : r.startsWith("err:") ? r.substring(4)
                                        : "Ключа ще немає. Розробник отримав запит і відповість."));
                            });
                    }
                }).setNegativeButton("Закрити", null).show();
    }

    private void payInfo() {
        new AlertDialog.Builder(this).setTitle("Підтримати донатом")
                .setMessage("Якщо вам подобається ця програма, допоможіть, будь ласка, донатом для подальшого розвитку "
                        + "цього проєкту.\n\nКартка для донату: 5355 2800 3680 8622, Володимир Шубинець.\n\n"
                        + "Щоб працювати без Ніки, натисніть «Попросити ключ» і вкажіть своє ім'я. Ключ прийде в програму сам.")
                .setPositiveButton("Скопіювати номер картки", (d, w) -> copy("5355280036808622"))
                .setNeutralButton("Попросити ключ", (d, w) -> askKey())
                .setNegativeButton("Закрити", null).show();
    }

    private void enterKey() {
        LinearLayout l = form();
        EditText k = field(l, "Ключ активації", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this).setTitle("Ввести ключ").setView(l)
                .setPositiveButton("Активувати", (d, w) -> {
                    String err = Activation.enter(this, k.getText().toString());
                    if (err == null) {
                        refresh(null);
                        info("Готово", "Ключ прийнято. " + Activation.status(this) + ". Дякуємо!");
                    } else {
                        info("Ключ", err);
                    }
                }).setNegativeButton("Скасувати", null).show();
    }

    private void askKey() {
        LinearLayout l = form();
        EditText name = field(l, "Ваше ім'я", Cfg.s(this, "ask_name", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText phone = field(l, "Ваш номер телефону", Cfg.s(this, "ask_phone", ""), InputType.TYPE_CLASS_PHONE);
        new AlertDialog.Builder(this).setTitle("На який строк потрібен ключ?")
                .setView(l)
                .setItems(Activation.TERM_NAMES, (d, w) -> {
                    String n = name.getText().toString().trim(), ph = phone.getText().toString().trim();
                    if (n.isEmpty() && ph.isEmpty()) {
                        say("Вкажіть ім'я або номер телефону, щоб розробник знав, від кого запит");
                        return;
                    }
                    Cfg.put(this, "ask_name", n);
                    Cfg.put(this, "ask_phone", ph);
                    say("Надсилаю запит…");
                    bg(() -> {
                        String err = Activation.ask(this, n, ph, Activation.TERM_IDS[w]);
                        ui(() -> info("Запит ключа", err == null
                                ? "Запит надіслано розробнику. Коли він підтвердить, ключ прийде в програму сам, щойно буде інтернет."
                                : "Не вдалося надіслати: " + err));
                    });
                }).setNegativeButton("Скасувати", null).show();
    }

    // ------------------------------------------------------------------ налаштування

    private void aiSettings() {
        List<String> items = new ArrayList<>();
        String m = Ai.main(this);
        for (String id : Ai.IDS) {
            items.add(Ai.name(id) + ": " + (Ai.has(this, id) ? "ключ є" : "немає ключа") + (id.equals(m) && Ai.has(this, id) ? ", головний" : ""));
        }
        items.add("Якщо головний не відповів, пробувати інших: " + (Cfg.b(this, "ai_fallback", true) ? "так" : "ні"));
        items.add("Перевірити всіх помічників");
        items.add("Модель розшифровки ChatGPT (зараз " + (Cfg.s(this, "ai_whisper_model", "").isEmpty() ? Ai.DEF_WHISPER : Cfg.s(this, "ai_whisper_model", "")) + ")");
        new AlertDialog.Builder(this).setTitle("Помічники ШІ").setItems(items.toArray(new String[0]), (d, w) -> {
            if (w < Ai.IDS.length) providerDialog(Ai.IDS[w]);
            else if (w == Ai.IDS.length) {
                Cfg.put(this, "ai_fallback", !Cfg.b(this, "ai_fallback", true));
                aiSettings();
            } else if (w == Ai.IDS.length + 1) testAi();
            else askText("Модель розшифровки", "Порожньо — " + Ai.DEF_WHISPER, Cfg.s(this, "ai_whisper_model", ""), t -> {
                Cfg.put(this, "ai_whisper_model", t.trim());
                say("Збережено");
            });
        }).setNegativeButton("Закрити", null).show();
    }

    private void providerDialog(String id) {
        int i = Ai.index(id);
        LinearLayout l = form();
        TextView help = new TextView(this);
        help.setText(i == 3
                ? "Будь-який сервіс, сумісний з OpenAI. Адреса, наприклад: https://api.deepseek.com/v1, https://api.x.ai/v1 (Grok), "
                + "https://openrouter.ai/api/v1, https://api.groq.com/openai/v1, https://api.mistral.ai/v1. Модель — як у сервісі."
                : i == 0 ? "Ключ Gemini безкоштовний: Google AI Studio, кнопка «Create API key». Gemini вміє і розшифровку мови."
                : i == 1 ? "Ключ OpenAI платний (оплата на сайті OpenAI). ChatGPT вміє і розшифровку мови (Whisper)."
                : "Ключ Anthropic платний. Claude добре описує кадри й пише тексти; звук не розшифровує.");
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        l.addView(help);
        EditText url = null;
        if (i == 3) url = field(l, "Адреса сервісу", Cfg.s(this, "ai_other_url", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText keys = field(l, "Ключ (кілька — через кому)", Ai.keysRaw(this, id), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText model = field(l, "Модель" + (Ai.DEF_MODEL[i].isEmpty() ? "" : " (порожньо — " + Ai.DEF_MODEL[i] + ")"),
                Cfg.s(this, "ai_" + id + "_model", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText urlF = url;
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(Ai.name(id)).setView(l)
                .setPositiveButton("Зберегти і зробити головним", (d, w) -> {
                    Cfg.put(this, "ai_" + id + "_keys", keys.getText().toString().trim());
                    Cfg.put(this, "ai_" + id + "_model", model.getText().toString().trim());
                    if (urlF != null) Cfg.put(this, "ai_other_url", urlF.getText().toString().trim());
                    if (Ai.has(this, id)) Cfg.put(this, "ai_main", id);
                    say(Ai.has(this, id) ? Ai.name(id) + " — головний помічник" : "Збережено");
                })
                .setNegativeButton("Скасувати", null);
        if (!Ai.KEY_PAGE[i].isEmpty()) b.setNeutralButton("Отримати ключ", (d, w) -> open(Ai.KEY_PAGE[i]));
        b.show();
    }

    private void testAi() {
        say("Перевіряю…");
        bg(() -> {
            StringBuilder r = new StringBuilder();
            for (String id : Ai.IDS) {
                if (!Ai.has(this, id)) continue;
                String keep = Cfg.s(this, "ai_main", ""), fb = String.valueOf(Cfg.b(this, "ai_fallback", true));
                try {
                    Cfg.put(this, "ai_main", id);
                    Cfg.put(this, "ai_fallback", false);
                    Ai.Answer a = Ai.ask(this, "Відповідай одним словом.", "Скажи слово «готово».", null, false);
                    r.append(Ai.name(id)).append(": працює (").append(Ai.cut(a.text, 30)).append(")\n");
                } catch (Exception e) {
                    r.append(Ai.name(id)).append(": ").append(Ai.cut(e.getMessage(), 200)).append("\n");
                } finally {
                    Cfg.put(this, "ai_main", keep);
                    Cfg.put(this, "ai_fallback", Boolean.parseBoolean(fb));
                }
            }
            String res = r.length() == 0 ? "Немає жодного ключа." : r.toString().trim();
            ui(() -> info("Перевірка помічників", res));
        });
    }

    private void ttsSettings() {
        say("Шукаю синтезатори…");
        bg(() -> {
            List<String[]> eng = Media.engines(this);
            ui(() -> {
                String[] names = new String[eng.size() + 2];
                names[0] = "Як у телефоні за замовчуванням";
                for (int i = 0; i < eng.size(); i++) names[i + 1] = eng.get(i)[1] + (eng.get(i)[0].equals(Cfg.s(this, "tts_engine", "")) ? " (вибрано)" : "");
                names[names.length - 1] = "Швидкість мовлення (зараз " + Cfg.i(this, "tts_rate", 100) + "%)";
                new AlertDialog.Builder(this).setTitle("Голос для озвучення").setItems(names, (d, w) -> {
                    if (w == 0) {
                        Cfg.put(this, "tts_engine", "");
                        say("Синтезатор як у телефоні");
                    } else if (w == names.length - 1) {
                        String[] rates = {"70%", "85%", "100%", "115%", "130%", "150%"};
                        int[] v = {70, 85, 100, 115, 130, 150};
                        new AlertDialog.Builder(this).setTitle("Швидкість").setItems(rates, (d2, k) -> {
                            Cfg.put(this, "tts_rate", v[k]);
                            say("Швидкість " + rates[k]);
                        }).show();
                    } else {
                        Cfg.put(this, "tts_engine", eng.get(w - 1)[0]);
                        say("Вибрано " + eng.get(w - 1)[1]);
                    }
                }).show();
            });
        });
    }

    private void journalDialog() {
        new AlertDialog.Builder(this).setTitle("Журнал роботи")
                .setItems(new String[]{"Надіслати журнал розробнику", "Показати журнал", "Очистити журнал",
                        "Вести журнал: " + (Journal.isOn(this) ? "так" : "ні")}, (d, w) -> {
                    if (w == 0) {
                        askText("Що сталося?", "Коротко опишіть, що не так", "", note -> {
                            say("Надсилаю…");
                            bg(() -> {
                                String err = LogSend.send(this, note);
                                ui(() -> say(err == null ? "Журнал надіслано розробнику" : "Не вдалося: " + err));
                            });
                        });
                    } else if (w == 1) {
                        String j = Journal.read(this);
                        info("Журнал", j.isEmpty() ? "Журнал порожній" : j.substring(Math.max(0, j.length() - 6000)));
                    } else if (w == 2) {
                        Journal.clear(this);
                        say("Журнал очищено");
                    } else {
                        Cfg.put(this, "journal", !Journal.isOn(this));
                        say(Journal.isOn(this) ? "Журнал увімкнено" : "Журнал вимкнено");
                    }
                }).show();
    }

    // ------------------------------------------------------------------ дрібниці

    interface TextDone {
        void done(String t);
    }

    interface TimeDone {
        void done(long t);
    }

    private LinearLayout form() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        l.setPadding(pad, dp(8), pad, 0);
        return l;
    }

    private EditText field(LinearLayout l, String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setContentDescription(hint);
        e.setInputType(type);
        e.setText(value);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        l.addView(e);
        return e;
    }

    private void askText(String title, String hint, String value, TextDone done) {
        LinearLayout l = form();
        EditText e = field(l, hint, value, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        new AlertDialog.Builder(this).setTitle(title).setView(l)
                .setPositiveButton("Готово", (d, w) -> done.done(e.getText().toString()))
                .setNegativeButton("Скасувати", null).show();
    }

    private void askTime(String title, String hint, TimeDone done) {
        if (p.isEmpty()) {
            say("Проєкт порожній");
            return;
        }
        askText(title, hint, "", t -> {
            long v = Project.parse(t);
            if (v < 0) say("Не зрозуміла час. Напишіть, наприклад, 1:30");
            else done.done(v);
        });
    }

    private void confirm(String title, String msg, Runnable yes) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
                .setPositiveButton("Так", (d, w) -> yes.run())
                .setNegativeButton("Ні", null).show();
    }

    private void info(String title, String msg) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
                .setPositiveButton("Добре", null)
                .setNeutralButton("Скопіювати", (d, w) -> copy(msg)).show();
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("text", text));
        say("Скопійовано");
    }

    private void open(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            say("Не вдалося відкрити: " + url);
        }
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.US).format(new Date());
    }

    private void bg(Runnable r) {
        new Thread(r).start();
    }

    private void ui(Runnable r) {
        main.post(() -> {
            if (!isFinishing() && !isDestroyed()) r.run();
        });
    }

    private static String readText(File f) {
        try {
            if (!f.exists()) return "";
            return new String(Ai.readFile(f), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeText(File f, String s) {
        try {
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(s.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) {
                try (FileOutputStream o = new FileOutputStream(f)) {
                    o.write(s.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) { }
    }
}
