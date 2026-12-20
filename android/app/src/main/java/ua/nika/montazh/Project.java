package ua.nika.montazh;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Проєкт монтажу. Нічого не змінюється у файлах людини: проєкт — це список шматків (файл + від/до), які
 * граються один за одним, плюс додатковий звук (музика, голос, озвучений текст), субтитри і формат.
 * Усі часи в мілісекундах. «Час проєкту» — від початку першого шматка, як людина чує при прослуховуванні.
 */
final class Project {

    /** Шматок: частина файлу від start до end (час у файлі). */
    static final class Clip {
        String uri = "";
        String name = "";
        long start, end;
        long srcDur;
        boolean video, audio = true;
        int w, h;

        long len() {
            return Math.max(0, end - start);
        }

        Clip copy() {
            Clip c = new Clip();
            c.uri = uri;
            c.name = name;
            c.start = start;
            c.end = end;
            c.srcDur = srcDur;
            c.video = video;
            c.audio = audio;
            c.w = w;
            c.h = h;
            return c;
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("uri", uri).put("name", name).put("s", start).put("e", end).put("d", srcDur)
                    .put("v", video).put("a", audio).put("w", w).put("h", h);
        }

        static Clip of(JSONObject o) {
            Clip c = new Clip();
            c.uri = o.optString("uri");
            c.name = o.optString("name");
            c.start = o.optLong("s");
            c.end = o.optLong("e");
            c.srcDur = o.optLong("d");
            c.video = o.optBoolean("v");
            c.audio = o.optBoolean("a", true);
            c.w = o.optInt("w");
            c.h = o.optInt("h");
            return c;
        }
    }

    /** Рядок тексту (розшифровки) з часом проєкту. */
    static final class Seg {
        long s, e;
        String t = "";
        /** Для своїх написів: 0 — вгорі, 1 — посередині, 2 — внизу. */
        int place = 2;

        Seg(long s, long e, String t) {
            this.s = s;
            this.e = e;
            this.t = t == null ? "" : t.trim();
        }
    }

    final List<Clip> clips = new ArrayList<>();
    /** Додатковий звук: грає від початку проєкту, шматки один за одним. */
    final List<Clip> extra = new ArrayList<>();
    final List<Seg> text = new ArrayList<>();
    /** Свої написи на відео (назва, підписи): час проєкту, місце. */
    final List<Seg> titles = new ArrayList<>();
    /** Швидкість усього проєкту: 1 — як є. */
    float speed = 1f;
    boolean fadeIn, fadeOut;
    /** Поворот відео: 0, 90, 180, 270. */
    int rotate;
    /** Текст розшифровано для іншого вигляду проєкту (після переставлянь): часи вже не збігаються. */
    boolean textStale;
    boolean muteOrig;
    float origVol = 1f;
    float extraVol = 0.6f;
    boolean extraLoop;
    boolean burnSubs;
    /** keep, tiktok, reels, igpost, stories, facebook, youtube, shorts (і старі 9x16, 1x1, 16x9). */
    String format = "keep";
    long markA = -1, markB = -1;

    // ------------------------------------------------------------------ відомості

    long duration() {
        long d = 0;
        for (Clip c : clips) d += c.len();
        return d;
    }

    boolean hasVideo() {
        for (Clip c : clips) if (c.video) return true;
        return false;
    }

    boolean isEmpty() {
        return clips.isEmpty();
    }

    /** {номер шматка, час у шматку від його початку} для часу проєкту t. */
    long[] locate(long t) {
        long acc = 0;
        for (int i = 0; i < clips.size(); i++) {
            long l = clips.get(i).len();
            if (t < acc + l || i == clips.size() - 1) return new long[]{i, Math.max(0, Math.min(l, t - acc))};
            acc += l;
        }
        return new long[]{0, 0};
    }

    /** Час проєкту, з якого починається шматок i. */
    long startOf(int i) {
        long acc = 0;
        for (int k = 0; k < i && k < clips.size(); k++) acc += clips.get(k).len();
        return acc;
    }

    boolean hasMarks() {
        return markA >= 0 && markB > markA;
    }

    // ------------------------------------------------------------------ зміни

    /** Вирізати з проєкту відрізок [a, b). */
    void cut(long a, long b) {
        if (b <= a) return;
        List<Clip> out = new ArrayList<>();
        long acc = 0;
        for (Clip c : clips) {
            long l = c.len(), cs = acc, ce = acc + l;
            acc = ce;
            if (ce <= a || cs >= b) {
                out.add(c);
                continue;
            }
            if (cs < a) {
                Clip left = c.copy();
                left.end = c.start + (a - cs);
                if (left.len() > 0) out.add(left);
            }
            if (ce > b) {
                Clip right = c.copy();
                right.start = c.start + (b - cs);
                if (right.len() > 0) out.add(right);
            }
        }
        clips.clear();
        clips.addAll(out);
        // текст: те, що в вирізаному місці, зникає; те, що після, зсувається
        long gap = b - a;
        List<Seg> ts = new ArrayList<>();
        for (Seg s : text) {
            if (s.e <= a) ts.add(s);
            else if (s.s >= b) ts.add(new Seg(s.s - gap, s.e - gap, s.t));
            else if (s.s < a && s.e > b) ts.add(new Seg(s.s, s.e - gap, s.t));
            else if (s.s < a) ts.add(new Seg(s.s, a, s.t));
            else if (s.e > b) ts.add(new Seg(a, s.e - gap, s.t));
        }
        text.clear();
        text.addAll(ts);
        List<Seg> tl = new ArrayList<>();
        for (Seg s : titles) {
            Seg n = null;
            if (s.e <= a) n = s;
            else if (s.s >= b) n = new Seg(s.s - gap, s.e - gap, s.t);
            else if (s.s < a) n = new Seg(s.s, Math.max(a, s.e - gap), s.t);
            else if (s.e > b) n = new Seg(a, s.e - gap, s.t);
            if (n != null && n.e > n.s) {
                n.place = s.place;
                tl.add(n);
            }
        }
        titles.clear();
        titles.addAll(tl);
        clearMarks();
    }

    /** Залишити тільки відрізок [a, b). */
    void keep(long a, long b) {
        long d = duration();
        if (b < d) cut(b, d);
        if (a > 0) cut(0, a);
    }

    /** Розрізати шматок у місці t (щоб потім переставити чи видалити частину). */
    boolean split(long t) {
        long[] at = locate(t);
        int i = (int) at[0];
        if (clips.isEmpty()) return false;
        Clip c = clips.get(i);
        if (at[1] <= 50 || at[1] >= c.len() - 50) return false;
        Clip right = c.copy();
        right.start = c.start + at[1];
        c.end = right.start;
        clips.add(i + 1, right);
        return true;
    }

    /** Копії шматків відрізка [a, b). */
    List<Clip> piece(long a, long b) {
        List<Clip> out = new ArrayList<>();
        long acc = 0;
        for (Clip c : clips) {
            long l = c.len(), cs = acc, ce = acc + l;
            acc = ce;
            if (ce <= a || cs >= b) continue;
            Clip p = c.copy();
            p.start = c.start + Math.max(0, a - cs);
            p.end = c.start + Math.min(l, b - cs);
            if (p.len() > 0) out.add(p);
        }
        return out;
    }

    /** Вставити копію відрізка [a, b) у місце t. */
    void copyTo(long a, long b, long t) {
        List<Clip> p = piece(a, b);
        if (p.isEmpty()) return;
        int at = insertIndex(t);
        clips.addAll(at, p);
        if (!text.isEmpty()) textStale = true;
    }

    /** Перенести відрізок [a, b) у місце t (t — час до перенесення). */
    void moveTo(long a, long b, long t) {
        if (t > a && t < b) return;
        List<Clip> p = piece(a, b);
        if (p.isEmpty()) return;
        long target = t >= b ? t - (b - a) : t;
        List<Seg> keepText = new ArrayList<>(text);
        cut(a, b);
        text.clear();
        text.addAll(keepText);
        int at = insertIndex(target);
        clips.addAll(at, p);
        if (!text.isEmpty()) textStale = true;
    }

    /** Номер, перед яким вставляти в місці t (розрізає шматок, якщо треба). */
    int insertIndex(long t) {
        if (t <= 0) return 0;
        if (t >= duration()) return clips.size();
        split(t);
        long acc = 0;
        for (int i = 0; i < clips.size(); i++) {
            if (acc >= t - 50) return i;
            acc += clips.get(i).len();
        }
        return clips.size();
    }

    void removeClip(int i) {
        if (i < 0 || i >= clips.size()) return;
        long a = startOf(i);
        cut(a, a + clips.get(i).len());
    }

    void moveClip(int i, int dir) {
        int j = i + dir;
        if (i < 0 || j < 0 || i >= clips.size() || j >= clips.size()) return;
        Clip c = clips.remove(i);
        clips.add(j, c);
        if (!text.isEmpty()) textStale = true;
    }

    void clearMarks() {
        markA = -1;
        markB = -1;
    }

    // ------------------------------------------------------------------ збереження

    String toJson() {
        try {
            JSONObject o = new JSONObject();
            JSONArray a = new JSONArray();
            for (Clip c : clips) a.put(c.json());
            o.put("clips", a);
            JSONArray x = new JSONArray();
            for (Clip c : extra) x.put(c.json());
            o.put("extra", x);
            JSONArray t = new JSONArray();
            for (Seg s : text) t.put(new JSONObject().put("s", s.s).put("e", s.e).put("t", s.t));
            o.put("text", t);
            JSONArray ti = new JSONArray();
            for (Seg s : titles) ti.put(new JSONObject().put("s", s.s).put("e", s.e).put("t", s.t).put("p", s.place));
            o.put("titles", ti);
            o.put("speed", (double) speed);
            o.put("fin", fadeIn);
            o.put("fout", fadeOut);
            o.put("rot", rotate);
            o.put("textStale", textStale);
            o.put("mute", muteOrig);
            o.put("ov", (double) origVol);
            o.put("xv", (double) extraVol);
            o.put("loop", extraLoop);
            o.put("subs", burnSubs);
            o.put("format", format);
            o.put("ma", markA);
            o.put("mb", markB);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    static Project fromJson(String s) {
        Project p = new Project();
        if (s == null || s.isEmpty()) return p;
        try {
            JSONObject o = new JSONObject(s);
            JSONArray a = o.optJSONArray("clips");
            if (a != null) for (int i = 0; i < a.length(); i++) p.clips.add(Clip.of(a.getJSONObject(i)));
            JSONArray x = o.optJSONArray("extra");
            if (x != null) for (int i = 0; i < x.length(); i++) p.extra.add(Clip.of(x.getJSONObject(i)));
            JSONArray t = o.optJSONArray("text");
            if (t != null) {
                for (int i = 0; i < t.length(); i++) {
                    JSONObject q = t.getJSONObject(i);
                    p.text.add(new Seg(q.optLong("s"), q.optLong("e"), q.optString("t")));
                }
            }
            JSONArray ti = o.optJSONArray("titles");
            if (ti != null) {
                for (int i = 0; i < ti.length(); i++) {
                    JSONObject q = ti.getJSONObject(i);
                    Seg g = new Seg(q.optLong("s"), q.optLong("e"), q.optString("t"));
                    g.place = q.optInt("p", 2);
                    p.titles.add(g);
                }
            }
            p.speed = (float) o.optDouble("speed", 1);
            p.fadeIn = o.optBoolean("fin");
            p.fadeOut = o.optBoolean("fout");
            p.rotate = o.optInt("rot");
            p.textStale = o.optBoolean("textStale");
            p.muteOrig = o.optBoolean("mute");
            p.origVol = (float) o.optDouble("ov", 1);
            p.extraVol = (float) o.optDouble("xv", 0.6);
            p.extraLoop = o.optBoolean("loop");
            p.burnSubs = o.optBoolean("subs");
            p.format = o.optString("format", "keep");
            p.markA = o.optLong("ma", -1);
            p.markB = o.optLong("mb", -1);
        } catch (Exception ignored) { }
        return p;
    }

    // ------------------------------------------------------------------ текст для людини

    /** «1 хвилина 5 секунд», «12,5 секунди». */
    static String say(long ms) {
        if (ms < 0) ms = 0;
        long totalS = ms / 1000;
        long h = totalS / 3600, m = (totalS % 3600) / 60, s = totalS % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) b.append(h).append(" год ");
        if (m > 0) b.append(m).append(" хв ");
        if (h == 0 && m == 0) {
            long tenth = (ms % 1000) / 100;
            b.append(s);
            if (tenth > 0) b.append(",").append(tenth);
            b.append(" с");
        } else {
            b.append(s).append(" с");
        }
        return b.toString().trim();
    }

    /** 01:05,3 — для списків. */
    static String clock(long ms) {
        if (ms < 0) ms = 0;
        long totalS = ms / 1000;
        long h = totalS / 3600, m = (totalS % 3600) / 60, s = totalS % 60;
        String t = (h > 0 ? h + ":" + two(m) : String.valueOf(m)) + ":" + two(s);
        return t + "," + ((ms % 1000) / 100);
    }

    private static String two(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    /** Час із тексту людини: «90», «1:30», «1:30,5», «1 хв 30 с». -1, якщо не вийшло. */
    static long parse(String s) {
        if (s == null) return -1;
        s = s.trim().toLowerCase().replace(',', '.');
        try {
            if (s.matches("\\d+(\\.\\d+)?")) return Math.round(Double.parseDouble(s) * 1000);
            if (s.matches("\\d+:\\d+(\\.\\d+)?")) {
                String[] p = s.split(":");
                return Math.round((Long.parseLong(p[0]) * 60 + Double.parseDouble(p[1])) * 1000);
            }
            if (s.matches("\\d+:\\d+:\\d+(\\.\\d+)?")) {
                String[] p = s.split(":");
                return Math.round((Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60 + Double.parseDouble(p[2])) * 1000);
            }
            java.util.regex.Matcher mm = java.util.regex.Pattern.compile("(\\d+)\\s*(хв|мин|m)").matcher(s);
            java.util.regex.Matcher ss = java.util.regex.Pattern.compile("(\\d+(\\.\\d+)?)\\s*(с|сек|s)(?![a-zа-я])").matcher(s);
            long r = 0;
            boolean any = false;
            if (mm.find()) {
                r += Long.parseLong(mm.group(1)) * 60000;
                any = true;
            }
            if (ss.find()) {
                r += Math.round(Double.parseDouble(ss.group(1)) * 1000);
                any = true;
            }
            return any ? r : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Коротко про проєкт для помічника ШІ. */
    String describe(long pos) {
        StringBuilder b = new StringBuilder();
        b.append("Тривалість проєкту: ").append(duration() / 1000.0).append(" с. ");
        b.append(hasVideo() ? "Є відео. " : "Тільки звук. ");
        b.append("Поточна позиція: ").append(pos / 1000.0).append(" с. ");
        if (hasMarks()) b.append("Вибрано відрізок від ").append(markA / 1000.0).append(" до ").append(markB / 1000.0).append(" с. ");
        b.append("Шматків: ").append(clips.size()).append(". ");
        for (int i = 0; i < clips.size() && i < 30; i++) {
            Clip c = clips.get(i);
            b.append("\n").append(i + 1).append(") ").append(c.name).append(": у проєкті з ").append(startOf(i) / 1000.0)
                    .append(" до ").append((startOf(i) + c.len()) / 1000.0).append(" с");
        }
        b.append("\nФормат: ").append(format).append(". Швидкість: ").append(Math.round(speed * 100)).append("%. Поворот: ")
                .append(rotate).append(". Плавна поява: ").append(fadeIn ? "так" : "ні").append(", плавне зникання: ")
                .append(fadeOut ? "так" : "ні").append(". Субтитри вшиваються: ").append(burnSubs ? "так" : "ні").append(".");
        if (!titles.isEmpty()) {
            b.append("\nСвої написи на відео:");
            for (Seg s : titles) b.append("\n[").append(s.s / 1000.0).append("-").append(s.e / 1000.0).append("] ").append(s.t);
        }
        b.append("\nЗвук відео: ").append(muteOrig ? "вимкнено" : "гучність " + Math.round(origVol * 100) + "%");
        b.append(". Додатковий звук: ").append(extra.isEmpty() ? "немає" : extra.size() + " файлів, гучність " + Math.round(extraVol * 100) + "%");
        if (!text.isEmpty()) {
            b.append("\nРозшифровка мови (секунди від початку проєкту")
                    .append(textStale ? ", УВАГА: застаріла, часи можуть не збігатися" : "").append("):");
            int chars = 0;
            for (Seg s : text) {
                String line = "\n[" + (s.s / 1000.0) + "-" + (s.e / 1000.0) + "] " + s.t;
                chars += line.length();
                if (chars > 12000) {
                    b.append("\n…(далі скорочено)");
                    break;
                }
                b.append(line);
            }
        }
        return b.toString();
    }
}
