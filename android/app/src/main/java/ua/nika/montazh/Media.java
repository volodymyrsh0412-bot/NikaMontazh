package ua.nika.montazh;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;

import androidx.core.content.FileProvider;
import androidx.media3.common.C;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.common.audio.ChannelMixingAudioProcessor;
import androidx.media3.common.audio.ChannelMixingMatrix;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.effect.OverlaySettings;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.RgbMatrix;
import androidx.media3.effect.ScaleAndRotateTransformation;
import androidx.media3.effect.SpeedChangeEffect;
import androidx.media3.effect.TextOverlay;
import androidx.media3.effect.TextureOverlay;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;

import com.google.common.collect.ImmutableList;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Робота з файлами: відомості, кадри, збирання результату (Media3 Transformer), озвучення тексту, паузи. */
final class Media {
    private Media() { }

    // ------------------------------------------------------------------ відомості про файл

    /** Відомості про файл людини як новий шматок (від початку до кінця). Не з головного потоку. */
    static Project.Clip probe(Context c, Uri uri) throws Exception {
        Project.Clip clip = new Project.Clip();
        clip.uri = uri.toString();
        clip.name = displayName(c, uri);
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, uri);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            clip.srcDur = d == null ? 0 : Long.parseLong(d);
            clip.video = "yes".equals(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
            clip.audio = "yes".equals(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO));
            if (clip.video) {
                int w = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                int h = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                int rot = parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
                if (rot == 90 || rot == 270) {
                    clip.w = h;
                    clip.h = w;
                } else {
                    clip.w = w;
                    clip.h = h;
                }
            }
        } finally {
            try {
                r.release();
            } catch (Exception ignored) { }
        }
        if (clip.srcDur <= 0) throw new IllegalStateException("не вдалося дізнатися тривалість файлу");
        clip.start = 0;
        clip.end = clip.srcDur;
        return clip;
    }

    private static int parseInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static String displayName(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String n = cur.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) { }
        String p = uri.getLastPathSegment();
        return p == null ? "файл" : p;
    }

    /** Кадр відео в шматку (час у шматку від його початку) як JPEG до 768 точок. null, якщо не вийшло. */
    static byte[] frame(Context c, Project.Clip clip, long localMs) {
        if (!clip.video) return null;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(c, Uri.parse(clip.uri));
            Bitmap b = r.getFrameAtTime((clip.start + localMs) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
            if (b == null) b = r.getFrameAtTime((clip.start + localMs) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) return null;
            int max = Math.max(b.getWidth(), b.getHeight());
            if (max > 768) {
                float k = 768f / max;
                Bitmap s = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true);
                if (s != b) b.recycle();
                b = s;
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 80, o);
            b.recycle();
            return o.toByteArray();
        } catch (Exception e) {
            Journal.add(c, "кадр: " + e);
            return null;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) { }
        }
    }

    /** Кадри навколо часу проєкту t: за секунду до, у мить і через секунду. */
    static List<byte[]> framesAround(Context c, Project p, long t) {
        List<byte[]> out = new ArrayList<>();
        for (long d : new long[]{-1000, 0, 1000}) {
            long tt = Math.max(0, Math.min(p.duration() - 1, t + d));
            long[] at = p.locate(tt);
            byte[] j = frame(c, p.clips.get((int) at[0]), at[1]);
            if (j != null) out.add(j);
        }
        return out;
    }

    /** n кадрів рівномірно по всьому проєкту. */
    static List<byte[]> framesAll(Context c, Project p, int n) {
        List<byte[]> out = new ArrayList<>();
        long d = p.duration();
        for (int i = 0; i < n; i++) {
            long t = d * (2L * i + 1) / (2L * n);
            long[] at = p.locate(t);
            byte[] j = frame(c, p.clips.get((int) at[0]), at[1]);
            if (j != null) out.add(j);
        }
        return out;
    }

    // ------------------------------------------------------------------ збирання результату

    interface Done {
        void progress(int pct);

        void ok(File out, long ms);

        void fail(String why);
    }

    /** Що збирати. */
    static final int FULL = 0, AUDIO = 1, SPEECH = 2;

    /** Формати готового відео: код, назва, ширина, висота, найбільша звична тривалість у секундах (0 — без обмежень). */
    static final String[][] FORMATS = {
            {"keep", "Як є (без змін розміру)", "0", "0", "0"},
            {"tiktok", "TikTok (вертикальне 9 на 16)", "1080", "1920", "600"},
            {"reels", "Instagram Reels (вертикальне 9 на 16)", "1080", "1920", "180"},
            {"stories", "Instagram чи Facebook Stories (вертикальне)", "1080", "1920", "60"},
            {"igpost", "Instagram допис (4 на 5)", "1080", "1350", "0"},
            {"facebook", "Facebook допис (4 на 5)", "1080", "1350", "0"},
            {"shorts", "YouTube Shorts (вертикальне)", "1080", "1920", "180"},
            {"youtube", "YouTube (горизонтальне 16 на 9)", "1920", "1080", "0"},
            {"1x1", "Квадрат 1 на 1", "1080", "1080", "0"},
    };

    static int formatIndex(String id) {
        if ("9x16".equals(id)) id = "tiktok";
        if ("16x9".equals(id)) id = "youtube";
        for (int i = 0; i < FORMATS.length; i++) if (FORMATS[i][0].equals(id)) return i;
        return 0;
    }

    static String formatName(String id) {
        return FORMATS[formatIndex(id)][1];
    }

    /** Попередження, якщо відео довше, ніж звично приймає програма-соцмережа. null — гаразд. */
    static String formatWarning(Project p) {
        String[] f = FORMATS[formatIndex(p.format)];
        long max = Long.parseLong(f[4]) * 1000L;
        long d = Math.round(p.duration() / Math.max(0.1, p.speed));
        if (max > 0 && d > max) {
            return "Увага: відео триває " + Project.say(d) + ", а для формату «" + f[1] + "» зазвичай не більше "
                    + Project.say(max) + ". Програма-соцмережа може обрізати чи не прийняти його. Правила соцмереж змінюються, "
                    + "тож перевірте там.";
        }
        return null;
    }

    private static int[] target(Project p) {
        String[] f = FORMATS[formatIndex(p.format)];
        int fw = Integer.parseInt(f[2]), fh = Integer.parseInt(f[3]);
        if (fw > 0) return new int[]{fw, fh};
        for (Project.Clip c : p.clips) {
            if (c.video && c.w > 0 && c.h > 0) {
                int w = c.w, h = c.h;
                if (p.rotate == 90 || p.rotate == 270) {
                    w = c.h;
                    h = c.w;
                }
                int max = Math.max(w, h);
                if (max > 1920) {
                    w = w * 1920 / max;
                    h = h * 1920 / max;
                }
                return new int[]{w & ~1, h & ~1};
            }
        }
        return new int[]{1280, 720};
    }

    /** Звук голосніше чи тихіше (1 — як є). Моно і стерео. */
    static AudioProcessor volume(float v) {
        ChannelMixingAudioProcessor p = new ChannelMixingAudioProcessor();
        p.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1).scaleBy(v));
        p.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(v));
        return p;
    }

    private static MediaItem item(Project.Clip clip, long end) {
        return new MediaItem.Builder()
                .setUri(Uri.parse(clip.uri))
                .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.start)
                        .setEndPositionMs(end)
                        .build())
                .build();
    }

    /**
     * Зібрати проєкт у файл. FULL — відео (або звук, якщо відео немає) з усім: звук, додатковий звук, субтитри,
     * формат. AUDIO — лише звук проєкту з додатковим звуком (m4a). SPEECH — лише звук шматків, для розшифровки.
     * Викликати з головного потоку. Повертає Transformer, щоб можна було скасувати.
     */
    static Transformer export(Context ctx, Project p, int mode, File out, Done done) {
        final Context c = ctx.getApplicationContext();
        boolean video = mode == FULL && p.hasVideo();
        List<EditedMediaItem> main = new ArrayList<>();
        int[] size = target(p);
        boolean anyNoAudio = false;
        for (int i = 0; i < p.clips.size(); i++) {
            Project.Clip clip = p.clips.get(i);
            if (clip.len() <= 0) continue;
            if (!clip.audio) anyNoAudio = true;
            EditedMediaItem.Builder b = new EditedMediaItem.Builder(item(clip, clip.end));
            if (!video) b.setRemoveVideo(true);
            boolean mute = mode != SPEECH && p.muteOrig;
            if (mute && video) b.setRemoveAudio(true);
            boolean first = i == 0, last = i == p.clips.size() - 1;
            boolean fx = mode != SPEECH;
            List<AudioProcessor> ap = new ArrayList<>();
            if (fx && !mute && Math.abs(p.origVol - 1f) > 0.01f) ap.add(volume(p.origVol));
            if (fx && ((p.fadeIn && first) || (p.fadeOut && last))) {
                ap.add(new AudioFade(p.fadeIn && first ? FADE_MS : 0, p.fadeOut && last ? FADE_MS : 0, clip.len()));
            }
            if (fx && Math.abs(p.speed - 1f) > 0.01f) {
                SonicAudioProcessor sonic = new SonicAudioProcessor();
                sonic.setSpeed(p.speed);
                sonic.setPitch(1f);
                ap.add(sonic);
            }
            List<Effect> ve = new ArrayList<>();
            if (video) {
                if (p.rotate != 0) ve.add(new ScaleAndRotateTransformation.Builder().setRotationDegrees(p.rotate).build());
                ve.add(Presentation.createForWidthAndHeight(size[0], size[1], Presentation.LAYOUT_SCALE_TO_FIT));
                ImmutableList.Builder<TextureOverlay> ov = new ImmutableList.Builder<>();
                boolean anyOv = false;
                if (p.burnSubs && !p.text.isEmpty()) {
                    ov.add(new Subs(p.text, p.startOf(i), size[0], -0.6f));
                    anyOv = true;
                }
                float[] ys = {0.75f, 0f, -0.85f};
                for (int place = 0; place < 3; place++) {
                    List<Project.Seg> mine = new ArrayList<>();
                    for (Project.Seg g : p.titles) if (g.place == place) mine.add(g);
                    if (!mine.isEmpty()) {
                        ov.add(new Subs(mine, p.startOf(i), size[0], ys[place]));
                        anyOv = true;
                    }
                }
                if (anyOv) ve.add(new OverlayEffect(ov.build()));
                if ((p.fadeIn && first) || (p.fadeOut && last)) {
                    ve.add(new VideoFade(p.fadeIn && first ? FADE_MS : 0, p.fadeOut && last ? FADE_MS : 0, clip.len()));
                }
                if (Math.abs(p.speed - 1f) > 0.01f) ve.add(new SpeedChangeEffect(p.speed));
            }
            b.setEffects(new Effects(ap, ve));
            main.add(b.build());
        }
        if (main.isEmpty()) {
            done.fail("Проєкт порожній: додайте відео чи звук.");
            return null;
        }
        List<EditedMediaItemSequence> seqs = new ArrayList<>();
        seqs.add(new EditedMediaItemSequence(main));
        if (mode != SPEECH && !p.extra.isEmpty()) {
            long left = p.duration();
            List<EditedMediaItem> ex = new ArrayList<>();
            for (Project.Clip clip : p.extra) {
                if (left <= 0) break;
                long end = p.extraLoop ? clip.end : Math.min(clip.end, clip.start + left);
                if (end <= clip.start) continue;
                left -= end - clip.start;
                List<AudioProcessor> ap = new ArrayList<>();
                if (Math.abs(p.extraVol - 1f) > 0.01f) ap.add(volume(p.extraVol));
                ex.add(new EditedMediaItem.Builder(item(clip, end)).setRemoveVideo(true)
                        .setEffects(new Effects(ap, new ArrayList<>())).build());
            }
            if (!ex.isEmpty()) seqs.add(new EditedMediaItemSequence(ex, p.extraLoop));
        }
        boolean keepsAudio = !(mode != SPEECH && p.muteOrig && video);
        Composition comp = new Composition.Builder(seqs)
                .experimentalSetForceAudioTrack(keepsAudio && anyNoAudio)
                .build();
        final long t0 = System.currentTimeMillis();
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] over = {false};
        Transformer t = new Transformer.Builder(c)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(new Transformer.Listener() {
                    @Override
                    public void onCompleted(Composition composition, ExportResult result) {
                        over[0] = true;
                        Journal.add(c, "збирання: готово " + out.getName() + ", " + out.length() / 1024 + " КБ, "
                                + (System.currentTimeMillis() - t0) / 1000 + " с");
                        done.ok(out, result.durationMs);
                    }

                    @Override
                    public void onError(Composition composition, ExportResult result, ExportException e) {
                        over[0] = true;
                        Journal.add(c, "збирання: помилка " + e.getErrorCodeName() + " " + e.getMessage()
                                + (e.getCause() != null ? " / " + e.getCause() : ""));
                        done.fail(why(e));
                    }
                })
                .build();
        Journal.add(c, "збирання: режим " + mode + ", шматків " + main.size() + ", дод. звук " + p.extra.size()
                + ", формат " + p.format + " " + size[0] + "x" + size[1] + ", субтитри " + p.burnSubs);
        try {
            if (out.exists()) out.delete();
            t.start(comp, out.getAbsolutePath());
        } catch (Exception e) {
            Journal.add(c, "збирання: не почалося " + e);
            done.fail("Не вдалося почати: " + e.getMessage());
            return null;
        }
        final ProgressHolder ph = new ProgressHolder();
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (over[0]) return;
                try {
                    if (t.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) done.progress(ph.progress);
                } catch (Exception ignored) { }
                h.postDelayed(this, 1000);
            }
        }, 1000);
        return t;
    }

    private static String why(ExportException e) {
        int code = e.errorCode;
        if (code == ExportException.ERROR_CODE_IO_FILE_NOT_FOUND || code == ExportException.ERROR_CODE_IO_NO_PERMISSION) {
            return "Немає доступу до одного з файлів. Можливо, його видалено або перенесено. Додайте файл ще раз.";
        }
        if (code == ExportException.ERROR_CODE_DECODER_INIT_FAILED || code == ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                || code == ExportException.ERROR_CODE_DECODING_FAILED) {
            return "Телефон не може прочитати один з файлів (формат не підтримується). Спробуйте інший файл.";
        }
        if (code == ExportException.ERROR_CODE_ENCODER_INIT_FAILED || code == ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED
                || code == ExportException.ERROR_CODE_ENCODING_FAILED) {
            return "Телефон не зміг записати відео такого розміру. Спробуйте формат «Як є» або коротший проєкт.";
        }
        return "Не вдалося зібрати: " + e.getErrorCodeName() + ". Надішліть журнал розробнику: Налаштування, «Журнал».";
    }

    /** Тривалість плавної появи і зникання. */
    static final long FADE_MS = 1500;

    /**
     * Текст за часом поверх відео шматка, що починається в часі проєкту offset: субтитри з розшифровки або свої написи.
     * y — місце по висоті: 1 угорі, 0 посередині, -1 унизу.
     */
    static final class Subs extends TextOverlay {
        private final List<Project.Seg> segs;
        private final long offset;
        private final int width;
        private final float y;
        private long first = Long.MIN_VALUE;

        Subs(List<Project.Seg> segs, long offset, int width, float y) {
            this.segs = new ArrayList<>(segs);
            this.offset = offset;
            this.width = width;
            this.y = y;
        }

        @Override
        public SpannableString getText(long presentationTimeUs) {
            if (first == Long.MIN_VALUE) first = presentationTimeUs;
            long t = offset + (presentationTimeUs - first) / 1000L;
            String line = "";
            for (Project.Seg s : segs) {
                if (t >= s.s && t < s.e) {
                    line = s.t;
                    break;
                }
            }
            if (line.isEmpty()) {
                // порожній текст не можна: прозора крапка
                SpannableString none = new SpannableString(".");
                none.setSpan(new ForegroundColorSpan(Color.TRANSPARENT), 0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                return none;
            }
            String wrapped = wrap(line, Math.max(16, width / 34));
            SpannableString s = new SpannableString(wrapped);
            int n = wrapped.length();
            s.setSpan(new ForegroundColorSpan(Color.WHITE), 0, n, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new BackgroundColorSpan(0xB0000000), 0, n, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new AbsoluteSizeSpan(Math.max(28, width / 22)), 0, n, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            return s;
        }

        @Override
        public OverlaySettings getOverlaySettings(long presentationTimeUs) {
            return new OverlaySettings.Builder().setBackgroundFrameAnchor(0f, y).build();
        }

        private static String wrap(String t, int max) {
            StringBuilder out = new StringBuilder();
            int lineLen = 0;
            for (String w : t.split("\\s+")) {
                if (lineLen > 0 && lineLen + 1 + w.length() > max) {
                    out.append('\n');
                    lineLen = 0;
                } else if (lineLen > 0) {
                    out.append(' ');
                    lineLen++;
                }
                out.append(w);
                lineLen += w.length();
            }
            return out.toString();
        }
    }

    /** Плавна поява з темряви і зникання в темряву (яскравість кадру за часом). */
    static final class VideoFade implements RgbMatrix {
        private final long in, out, len;
        private long first = Long.MIN_VALUE;

        VideoFade(long in, long out, long len) {
            this.in = in;
            this.out = out;
            this.len = len;
        }

        @Override
        public float[] getMatrix(long presentationTimeUs, boolean useHdr) {
            if (first == Long.MIN_VALUE) first = presentationTimeUs;
            long t = (presentationTimeUs - first) / 1000L;
            float k = 1f;
            if (in > 0 && t < in) k = Math.min(k, Math.max(0f, t / (float) in));
            if (out > 0 && t > len - out) k = Math.min(k, Math.max(0f, (len - t) / (float) out));
            return new float[]{k, 0, 0, 0, 0, k, 0, 0, 0, 0, k, 0, 0, 0, 0, 1};
        }
    }

    /** Плавна поява і зникання звуку (16-бітний звук; інший пропускається без змін). */
    static final class AudioFade extends BaseAudioProcessor {
        private final long in, out, len;
        private long frames;
        private int rate = 44100, ch = 2;

        AudioFade(long in, long out, long len) {
            this.in = in;
            this.out = out;
            this.len = len;
        }

        @Override
        protected AudioFormat onConfigure(AudioFormat f) {
            if (f.encoding != C.ENCODING_PCM_16BIT) return AudioFormat.NOT_SET;
            rate = f.sampleRate;
            ch = f.channelCount;
            return f;
        }

        @Override
        protected void onFlush() {
            frames = 0;
        }

        @Override
        public void queueInput(ByteBuffer input) {
            int size = input.remaining();
            if (size == 0) return;
            ByteBuffer outBuf = replaceOutputBuffer(size);
            ByteBuffer src = input.order(ByteOrder.LITTLE_ENDIAN);
            int n = size / (2 * Math.max(1, ch));
            for (int f = 0; f < n; f++) {
                long t = (frames + f) * 1000L / Math.max(1, rate);
                float k = 1f;
                if (in > 0 && t < in) k = Math.min(k, t / (float) in);
                if (out > 0 && t > len - out) k = Math.min(k, Math.max(0f, (len - t) / (float) out));
                for (int c = 0; c < ch; c++) outBuf.putShort((short) (src.getShort() * k));
            }
            while (src.hasRemaining()) outBuf.put(src.get());
            frames += n;
            outBuf.flip();
        }
    }

    // ------------------------------------------------------------------ збереження і поширення

    /** Скопіювати готовий файл у «Фільми/Ніка Монтаж» чи «Музика/Ніка Монтаж». Повертає, куди збережено. */
    static String saveToGallery(Context c, File f, boolean video, String name) throws Exception {
        String folder = video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC;
        String mime = video ? "video/mp4" : "audio/mp4";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder + "/Ніка Монтаж");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri coll = video ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri u = c.getContentResolver().insert(coll, v);
            if (u == null) throw new IllegalStateException("Android не дав місця для файлу");
            try (InputStream in = new FileInputStream(f); OutputStream o = c.getContentResolver().openOutputStream(u)) {
                copy(in, o);
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            c.getContentResolver().update(u, v, null, null);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(folder), "Ніка Монтаж");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("не вдалося створити папку " + dir);
            File to = new File(dir, name);
            try (InputStream in = new FileInputStream(f); OutputStream o = new FileOutputStream(to)) {
                copy(in, o);
            }
            MediaScannerConnection.scanFile(c, new String[]{to.getAbsolutePath()}, new String[]{mime}, null);
        }
        return (video ? "Фільми" : "Музика") + ", папка «Ніка Монтаж», файл " + name;
    }

    static void copy(InputStream in, OutputStream o) throws Exception {
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
    }

    static Intent shareIntent(Context c, File f, String mime) {
        Uri u = FileProvider.getUriForFile(c, "ua.nika.montazh.files", f);
        Intent i = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return Intent.createChooser(i, "Поділитися");
    }

    /** Субтитри SRT з розшифровки. */
    static String srt(List<Project.Seg> segs) {
        StringBuilder b = new StringBuilder();
        int n = 1;
        for (Project.Seg s : segs) {
            b.append(n++).append('\n').append(srtTime(s.s)).append(" --> ").append(srtTime(s.e)).append('\n')
                    .append(s.t).append("\n\n");
        }
        return b.toString();
    }

    private static String srtTime(long ms) {
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", ms / 3600000, (ms / 60000) % 60, (ms / 1000) % 60, ms % 1000);
    }

    // ------------------------------------------------------------------ озвучення тексту

    /** Список синтезаторів телефона: {пакет, назва}. */
    static List<String[]> engines(Context c) {
        List<String[]> out = new ArrayList<>();
        CountDownLatch ready = new CountDownLatch(1);
        TextToSpeech[] tts = new TextToSpeech[1];
        tts[0] = new TextToSpeech(c, status -> ready.countDown());
        try {
            ready.await(10, TimeUnit.SECONDS);
            for (TextToSpeech.EngineInfo e : tts[0].getEngines()) out.add(new String[]{e.name, e.label});
        } catch (Exception ignored) {
        } finally {
            tts[0].shutdown();
        }
        return out;
    }

    /**
     * Озвучити текст у WAV-файли (довгий текст — частинами). Синтезатор — вибраний у налаштуваннях програми або
     * той, що в телефоні за замовчуванням (наприклад, Ніка TTS). Не з головного потоку.
     */
    static List<File> speak(Context c, String text, File dir) throws Exception {
        String engine = Cfg.s(c, "tts_engine", "");
        CountDownLatch ready = new CountDownLatch(1);
        final int[] st = {TextToSpeech.ERROR};
        TextToSpeech[] holder = new TextToSpeech[1];
        TextToSpeech.OnInitListener l = status -> {
            st[0] = status;
            ready.countDown();
        };
        holder[0] = engine.isEmpty() ? new TextToSpeech(c, l) : new TextToSpeech(c, l, engine);
        TextToSpeech tts = holder[0];
        try {
            if (!ready.await(20, TimeUnit.SECONDS) || st[0] != TextToSpeech.SUCCESS) {
                throw new IllegalStateException("синтезатор мовлення не запустився");
            }
            Locale uk = new Locale("uk", "UA");
            if (tts.isLanguageAvailable(uk) >= TextToSpeech.LANG_AVAILABLE) tts.setLanguage(uk);
            tts.setSpeechRate(Cfg.i(c, "tts_rate", 100) / 100f);
            final CountDownLatch[] one = new CountDownLatch[1];
            final boolean[] bad = {false};
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String id) { }

                @Override
                public void onDone(String id) {
                    one[0].countDown();
                }

                @Override
                @SuppressWarnings("deprecation")
                public void onError(String id) {
                    bad[0] = true;
                    one[0].countDown();
                }

                @Override
                public void onError(String id, int code) {
                    bad[0] = true;
                    one[0].countDown();
                }
            });
            int max = Math.min(3500, TextToSpeech.getMaxSpeechInputLength());
            List<String> parts = chunks(text, max);
            List<File> out = new ArrayList<>();
            if (!dir.exists()) dir.mkdirs();
            long stamp = System.currentTimeMillis();
            for (int i = 0; i < parts.size(); i++) {
                File f = new File(dir, "tts-" + stamp + "-" + i + ".wav");
                one[0] = new CountDownLatch(1);
                bad[0] = false;
                int r = tts.synthesizeToFile(parts.get(i), null, f, "p" + i);
                if (r != TextToSpeech.SUCCESS) throw new IllegalStateException("синтезатор відмовив");
                if (!one[0].await(300, TimeUnit.SECONDS)) throw new IllegalStateException("синтезатор не встиг");
                if (bad[0] || !f.exists() || f.length() < 100) throw new IllegalStateException("синтезатор не створив звук");
                out.add(f);
            }
            return out;
        } finally {
            tts.shutdown();
        }
    }

    private static List<String> chunks(String text, int max) {
        List<String> out = new ArrayList<>();
        String t = text.trim();
        while (t.length() > max) {
            int cut = -1;
            for (String sep : new String[]{"\n", ". ", "! ", "? ", "; ", ", ", " "}) {
                int k = t.lastIndexOf(sep, max);
                if (k > max / 3) {
                    cut = k + sep.length();
                    break;
                }
            }
            if (cut <= 0) cut = max;
            out.add(t.substring(0, cut).trim());
            t = t.substring(cut).trim();
        }
        if (!t.isEmpty()) out.add(t);
        return out;
    }

    // ------------------------------------------------------------------ паузи

    /**
     * Знайти паузи (тишу) довші за minMs у звуку проєкту. Повертає відрізки часу проєкту {від, до}, уже з
     * запасом 150 мс по краях, щоб не зрізати початки й кінці слів. Не з головного потоку.
     */
    static List<long[]> silences(Context c, Project p, long minMs) throws Exception {
        final int win = 50;
        List<Float> levels = new ArrayList<>();
        for (Project.Clip clip : p.clips) {
            float[] lv = levels(c, clip, win);
            for (float f : lv) levels.add(f);
        }
        if (levels.isEmpty()) return new ArrayList<>();
        float[] sorted = new float[levels.size()];
        for (int i = 0; i < sorted.length; i++) sorted[i] = levels.get(i);
        Arrays.sort(sorted);
        float floor = sorted[sorted.length / 10];
        float thr = Math.min(-30f, Math.max(floor + 10f, -55f));
        Journal.add(c, "паузи: тло " + floor + " дБ, поріг " + thr + " дБ");
        List<long[]> out = new ArrayList<>();
        int run = -1;
        for (int i = 0; i <= levels.size(); i++) {
            boolean quiet = i < levels.size() && levels.get(i) < thr;
            if (quiet && run < 0) run = i;
            if (!quiet && run >= 0) {
                long a = (long) run * win, b = (long) i * win;
                if (b - a >= minMs) out.add(new long[]{a + 150, b - 150});
                run = -1;
            }
        }
        return out;
    }

    /** Гучність шматка вікнами по win мс, у дБ від повної шкали. Шматок без звуку — тиша. */
    private static float[] levels(Context c, Project.Clip clip, int win) throws Exception {
        int n = (int) Math.max(1, clip.len() / win);
        float[] out = new float[n];
        Arrays.fill(out, -90f);
        if (!clip.audio) return out;
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(c, Uri.parse(clip.uri), null);
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) return out;
            ex.selectTrack(track);
            ex.seekTo(clip.start * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            dec.configure(fmt, null, null, 0);
            dec.start();
            int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            boolean floatPcm = false;
            double[] sum = new double[n];
            int[] cnt = new int[n];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            long endUs = clip.end * 1000L;
            while (!outDone) {
                if (!inDone) {
                    int ii = dec.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(ii);
                        int sz = ex.readSampleData(ib, 0);
                        long pt = ex.getSampleTime();
                        if (sz < 0 || pt > endUs + 200000) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            dec.queueInputBuffer(ii, 0, sz, pt, 0);
                            ex.advance();
                        }
                    }
                }
                int oi = dec.dequeueOutputBuffer(info, 10000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        floatPcm = of.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT;
                    }
                } else if (oi >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                    ByteBuffer ob = dec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ByteBuffer le = ob.slice().order(ByteOrder.LITTLE_ENDIAN);
                        int bytes = floatPcm ? 4 : 2;
                        int frames = info.size / (bytes * Math.max(1, ch));
                        for (int f = 0; f < frames; f++) {
                            long tUs = info.presentationTimeUs + (long) f * 1000000L / Math.max(1, rate);
                            long local = tUs / 1000L - clip.start;
                            if (local < 0) continue;
                            int w = (int) (local / win);
                            if (w >= n) break;
                            double v = 0;
                            for (int k = 0; k < ch; k++) {
                                double s = floatPcm ? le.getFloat((f * ch + k) * 4) : le.getShort((f * ch + k) * 2) / 32768.0;
                                v += s * s;
                            }
                            sum[w] += v / Math.max(1, ch);
                            cnt[w]++;
                        }
                    }
                    dec.releaseOutputBuffer(oi, false);
                    if (info.presentationTimeUs > endUs + 100000) outDone = true;
                }
            }
            for (int i = 0; i < n; i++) {
                if (cnt[i] > 0) out[i] = (float) (10 * Math.log10(Math.max(1e-9, sum[i] / cnt[i])));
            }
            return out;
        } finally {
            if (dec != null) {
                try {
                    dec.stop();
                } catch (Exception ignored) { }
                dec.release();
            }
            ex.release();
        }
    }
}
