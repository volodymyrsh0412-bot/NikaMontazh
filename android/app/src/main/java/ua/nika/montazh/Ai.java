package ua.nika.montazh;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Помічники ШІ зі своїми ключами людини: Gemini (Google), ChatGPT (OpenAI), Claude (Anthropic) та «Інший» —
 * будь-який сервіс, сумісний з OpenAI (DeepSeek, Grok, OpenRouter, Groq, Mistral…), за адресою, яку людина вписує.
 * Кожному можна вписати кілька ключів через кому: коли ліміт ключа вичерпано, береться наступний. Якщо головний
 * помічник не відповів, програма сама пробує інших, у яких є ключ (можна вимкнути).
 * Усі виклики — не з головного потоку.
 */
final class Ai {
    static final String[] IDS = {"gemini", "openai", "claude", "other"};
    static final String[] NAMES = {"Gemini (Google)", "ChatGPT (OpenAI)", "Claude (Anthropic)", "Інший, сумісний з OpenAI"};
    static final String[] DEF_MODEL = {"gemini-flash-latest", "chat-latest", "claude-sonnet-5-5", ""};
    static final String[] KEY_PAGE = {
            "https://aistudio.google.com/apikey",
            "https://platform.openai.com/api-keys",
            "https://console.anthropic.com/settings/keys",
            ""};
    static final String DEF_WHISPER = "whisper-1";

    private Ai() { }

    static int index(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return 0;
    }

    static String keysRaw(Context c, String id) {
        return Cfg.s(c, "ai_" + id + "_keys", "").trim();
    }

    static List<String> keys(Context c, String id) {
        List<String> out = new ArrayList<>();
        for (String k : keysRaw(c, id).split("[,;\\s]+")) if (k.trim().length() > 8) out.add(k.trim());
        return out;
    }

    static boolean has(Context c, String id) {
        if ("other".equals(id) && otherUrl(c).isEmpty()) return false;
        return !keys(c, id).isEmpty();
    }

    static String model(Context c, String id) {
        String m = Cfg.s(c, "ai_" + id + "_model", "").trim();
        return m.isEmpty() ? DEF_MODEL[index(id)] : m;
    }

    static String otherUrl(Context c) {
        String u = Cfg.s(c, "ai_other_url", "").trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    static String main(Context c) {
        String m = Cfg.s(c, "ai_main", "");
        if (!m.isEmpty() && has(c, m)) return m;
        for (String id : IDS) if (has(c, id)) return id;
        return m.isEmpty() ? "gemini" : m;
    }

    static String name(String id) {
        return NAMES[index(id)];
    }

    static boolean anyKey(Context c) {
        for (String id : IDS) if (has(c, id)) return true;
        return false;
    }

    /** Порядок помічників: головний, далі інші з ключами (якщо дозволено). */
    static List<String> order(Context c) {
        List<String> out = new ArrayList<>();
        String m = main(c);
        if (has(c, m)) out.add(m);
        if (Cfg.b(c, "ai_fallback", true) || out.isEmpty()) {
            for (String id : IDS) if (!out.contains(id) && has(c, id)) out.add(id);
        }
        return out;
    }

    static final class AiException extends Exception {
        final int code;

        AiException(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    /** Відповідь: текст і хто відповів. */
    static final class Answer {
        final String text, who;

        Answer(String text, String who) {
            this.text = text;
            this.who = who;
        }
    }

    // ------------------------------------------------------------------ запитання (текст і картинки)

    /** Спитати помічника. jpegs — кадри відео (можна порожньо). json — просити відповідь JSON. */
    static Answer ask(Context c, String system, String user, List<byte[]> jpegs, boolean json) throws Exception {
        List<String> order = order(c);
        if (order.isEmpty()) throw new AiException(0, "Немає ключа жодного помічника ШІ. Додайте ключ: Налаштування, «Помічники ШІ».");
        Exception last = null;
        for (String id : order) {
            for (String key : keys(c, id)) {
                try {
                    String t;
                    switch (id) {
                        case "gemini": t = gemini(c, key, system, user, jpegs, json); break;
                        case "claude": t = claude(c, key, system, user, jpegs); break;
                        case "openai": t = openai(c, "https://api.openai.com/v1", key, model(c, id), system, user, jpegs, json); break;
                        default: t = openai(c, otherUrl(c), key, model(c, id), system, user, jpegs, false); break;
                    }
                    Journal.add(c, "ШІ: відповів " + id);
                    return new Answer(t, id);
                } catch (AiException e) {
                    last = e;
                    Journal.add(c, "ШІ: " + id + " помилка " + e.code + " " + cut(e.getMessage(), 300));
                    // 400 — щось не так із самим запитом: інший ключ того самого сервісу не допоможе
                    if (e.code == 400 || e.code == 404) break;
                } catch (Exception e) {
                    last = e;
                    Journal.add(c, "ШІ: " + id + " " + e);
                    break;
                }
            }
        }
        throw last != null ? last : new AiException(0, "Помічник не відповів");
    }

    private static String gemini(Context c, String key, String system, String user, List<byte[]> jpegs, boolean json) throws Exception {
        JSONArray parts = new JSONArray();
        if (jpegs != null) {
            for (byte[] j : jpegs) {
                parts.put(new JSONObject().put("inline_data", new JSONObject().put("mime_type", "image/jpeg")
                        .put("data", Base64.encodeToString(j, Base64.NO_WRAP))));
            }
        }
        parts.put(new JSONObject().put("text", user));
        JSONObject body = new JSONObject()
                .put("system_instruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))))
                .put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)));
        if (json) body.put("generationConfig", new JSONObject().put("responseMimeType", "application/json"));
        return geminiText(post("https://generativelanguage.googleapis.com/v1beta/models/" + model(c, "gemini") + ":generateContent",
                new String[]{"x-goog-api-key", key}, body));
    }

    private static String geminiText(JSONObject r) throws AiException {
        JSONArray cands = r.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            JSONObject fb = r.optJSONObject("promptFeedback");
            throw new AiException(0, "Gemini не дав відповіді" + (fb != null ? ": " + fb.optString("blockReason") : ""));
        }
        JSONArray ps = cands.optJSONObject(0).optJSONObject("content") == null ? null
                : cands.optJSONObject(0).optJSONObject("content").optJSONArray("parts");
        StringBuilder b = new StringBuilder();
        if (ps != null) for (int i = 0; i < ps.length(); i++) b.append(ps.optJSONObject(i).optString("text", ""));
        if (b.length() == 0) throw new AiException(0, "Gemini дав порожню відповідь");
        return b.toString().trim();
    }

    private static String openai(Context c, String base, String key, String model, String system, String user,
                                 List<byte[]> jpegs, boolean json) throws Exception {
        if (base.isEmpty()) throw new AiException(0, "Не вписано адресу іншого помічника");
        if (model.isEmpty()) throw new AiException(0, "Не вписано модель іншого помічника");
        Object content;
        if (jpegs == null || jpegs.isEmpty()) {
            content = user;
        } else {
            JSONArray arr = new JSONArray();
            for (byte[] j : jpegs) {
                arr.put(new JSONObject().put("type", "image_url").put("image_url",
                        new JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(j, Base64.NO_WRAP))));
            }
            arr.put(new JSONObject().put("type", "text").put("text", user));
            content = arr;
        }
        JSONObject body = new JSONObject().put("model", model).put("messages", new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", system))
                .put(new JSONObject().put("role", "user").put("content", content)));
        if (json) body.put("response_format", new JSONObject().put("type", "json_object"));
        JSONObject r = post(base + "/chat/completions", new String[]{"Authorization", "Bearer " + key}, body);
        JSONArray ch = r.optJSONArray("choices");
        if (ch == null || ch.length() == 0) throw new AiException(0, "порожня відповідь");
        String t = ch.optJSONObject(0).optJSONObject("message").optString("content", "");
        if (t.isEmpty()) throw new AiException(0, "порожня відповідь");
        return t.trim();
    }

    private static String claude(Context c, String key, String system, String user, List<byte[]> jpegs) throws Exception {
        JSONArray content = new JSONArray();
        if (jpegs != null) {
            for (byte[] j : jpegs) {
                content.put(new JSONObject().put("type", "image").put("source", new JSONObject().put("type", "base64")
                        .put("media_type", "image/jpeg").put("data", Base64.encodeToString(j, Base64.NO_WRAP))));
            }
        }
        content.put(new JSONObject().put("type", "text").put("text", user));
        JSONObject body = new JSONObject().put("model", model(c, "claude")).put("max_tokens", 4096).put("system", system)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", content)));
        JSONObject r = post("https://api.anthropic.com/v1/messages",
                new String[]{"x-api-key", key, "anthropic-version", "2023-06-01"}, body);
        JSONArray parts = r.optJSONArray("content");
        StringBuilder b = new StringBuilder();
        if (parts != null) for (int i = 0; i < parts.length(); i++) b.append(parts.optJSONObject(i).optString("text", ""));
        if (b.length() == 0) throw new AiException(0, "Claude дав порожню відповідь");
        return b.toString().trim();
    }

    // ------------------------------------------------------------------ розшифровка мови

    /**
     * Мова у звуковому файлі (m4a) — у рядки з часом. Уміють Gemini і ChatGPT (Whisper); Claude та інші звук не
     * приймають, тоді береться Gemini чи ChatGPT, якщо є ключ.
     */
    static List<Project.Seg> transcribe(Context c, File audio, String lang) throws Exception {
        List<String> order = new ArrayList<>();
        for (String id : order(c)) if (id.equals("gemini") || id.equals("openai")) order.add(id);
        if (order.isEmpty()) {
            throw new AiException(0, "Для розшифровки мови потрібен ключ Gemini або ChatGPT. Claude та інші помічники звук не приймають.");
        }
        Exception last = null;
        for (String id : order) {
            for (String key : keys(c, id)) {
                try {
                    List<Project.Seg> r = id.equals("gemini") ? geminiTranscribe(c, key, audio, lang) : whisper(c, key, audio, lang);
                    Journal.add(c, "розшифровка: " + id + ", рядків " + r.size());
                    return r;
                } catch (AiException e) {
                    last = e;
                    Journal.add(c, "розшифровка: " + id + " помилка " + e.code + " " + cut(e.getMessage(), 300));
                    if (e.code == 400 || e.code == 404 || e.code == 413) break;
                } catch (Exception e) {
                    last = e;
                    Journal.add(c, "розшифровка: " + id + " " + e);
                    break;
                }
            }
        }
        throw last;
    }

    private static final String TR_PROMPT =
            "Розшифруй дослівно всю мову в цьому записі. Поверни ТІЛЬКИ JSON-масив без пояснень: " +
            "[{\"s\":початок у секундах,\"e\":кінець у секундах,\"t\":\"текст\"}]. Рядок — одна фраза або речення, " +
            "від 1 до 10 секунд. Часи точні, від початку запису, з десятими. Слова-паразити (ееее, мммм) і " +
            "повтори теж пиши окремими рядками, як вони звучать. Тишу, музику і звуки без мови не пиши. Мова розмови: ";

    private static List<Project.Seg> geminiTranscribe(Context c, String key, File audio, String lang) throws Exception {
        JSONObject media;
        if (audio.length() < 14L * 1024 * 1024) {
            media = new JSONObject().put("inline_data", new JSONObject().put("mime_type", "audio/mp4")
                    .put("data", Base64.encodeToString(readFile(audio), Base64.NO_WRAP)));
        } else {
            String uri = geminiUpload(c, key, audio, "audio/mp4");
            media = new JSONObject().put("file_data", new JSONObject().put("mime_type", "audio/mp4").put("file_uri", uri));
        }
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", new JSONArray()
                        .put(media).put(new JSONObject().put("text", TR_PROMPT + lang)))))
                .put("generationConfig", new JSONObject().put("responseMimeType", "application/json"));
        String t = geminiText(post("https://generativelanguage.googleapis.com/v1beta/models/" + model(c, "gemini") + ":generateContent",
                new String[]{"x-goog-api-key", key}, body));
        return parseSegs(t);
    }

    /** Великий файл — через File API Gemini (завантаження частинами не потрібне: один запит). */
    private static String geminiUpload(Context c, String key, File f, String mime) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/upload/v1beta/files").openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("x-goog-api-key", key);
        conn.setRequestProperty("X-Goog-Upload-Protocol", "resumable");
        conn.setRequestProperty("X-Goog-Upload-Command", "start");
        conn.setRequestProperty("X-Goog-Upload-Header-Content-Length", String.valueOf(f.length()));
        conn.setRequestProperty("X-Goog-Upload-Header-Content-Type", mime);
        conn.setRequestProperty("Content-Type", "application/json");
        byte[] meta = new JSONObject().put("file", new JSONObject().put("display_name", "nika-montazh")).toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream o = conn.getOutputStream()) {
            o.write(meta);
        }
        int rc = conn.getResponseCode();
        String upUrl = conn.getHeaderField("X-Goog-Upload-URL");
        if (rc != 200 || upUrl == null) throw new AiException(rc, "Gemini: файл не прийнято: " + cut(readErr(conn), 300));
        conn.disconnect();

        HttpURLConnection up = (HttpURLConnection) new URL(upUrl).openConnection();
        up.setRequestMethod("POST");
        up.setDoOutput(true);
        up.setConnectTimeout(20000);
        up.setReadTimeout(300000);
        up.setFixedLengthStreamingMode(f.length());
        up.setRequestProperty("X-Goog-Upload-Offset", "0");
        up.setRequestProperty("X-Goog-Upload-Command", "upload, finalize");
        try (InputStream in = new FileInputStream(f); OutputStream o = up.getOutputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        }
        rc = up.getResponseCode();
        if (rc != 200) throw new AiException(rc, "Gemini: файл не завантажено: " + cut(readErr(up), 300));
        JSONObject file = new JSONObject(readAll(up.getInputStream())).optJSONObject("file");
        up.disconnect();
        if (file == null) throw new AiException(0, "Gemini: немає відомостей про файл");
        String name = file.optString("name"), uri = file.optString("uri"), state = file.optString("state");
        for (int i = 0; i < 60 && "PROCESSING".equals(state); i++) {
            Thread.sleep(3000);
            JSONObject st = get("https://generativelanguage.googleapis.com/v1beta/" + name, new String[]{"x-goog-api-key", key});
            state = st.optString("state");
        }
        if ("FAILED".equals(state)) throw new AiException(0, "Gemini не зміг обробити файл");
        return uri;
    }

    private static List<Project.Seg> whisper(Context c, String key, File audio, String lang) throws Exception {
        if (audio.length() > 25L * 1024 * 1024) {
            throw new AiException(413, "Запис завеликий для ChatGPT (більше 25 МБ). Розшифруйте частинами або через Gemini.");
        }
        String boundary = "----nika" + System.currentTimeMillis();
        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.openai.com/v1/audio/transcriptions").openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(300000);
        conn.setRequestProperty("Authorization", "Bearer " + key);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        String model = Cfg.s(c, "ai_whisper_model", "").trim();
        if (model.isEmpty()) model = DEF_WHISPER;
        try (OutputStream o = conn.getOutputStream()) {
            field(o, boundary, "model", model);
            field(o, boundary, "response_format", "verbose_json");
            field(o, boundary, "timestamp_granularities[]", "segment");
            String code = langCode(lang);
            if (!code.isEmpty()) field(o, boundary, "language", code);
            o.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.m4a\"\r\n"
                    + "Content-Type: audio/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            try (InputStream in = new FileInputStream(audio)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            }
            o.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        int rc = conn.getResponseCode();
        if (rc != 200) throw new AiException(rc, "ChatGPT: " + cut(readErr(conn), 400));
        JSONObject r = new JSONObject(readAll(conn.getInputStream()));
        conn.disconnect();
        List<Project.Seg> out = new ArrayList<>();
        JSONArray segs = r.optJSONArray("segments");
        if (segs != null) {
            for (int i = 0; i < segs.length(); i++) {
                JSONObject s = segs.getJSONObject(i);
                String t = s.optString("text").trim();
                if (!t.isEmpty()) out.add(new Project.Seg(Math.round(s.optDouble("start") * 1000), Math.round(s.optDouble("end") * 1000), t));
            }
        }
        if (out.isEmpty() && !r.optString("text").trim().isEmpty()) {
            out.add(new Project.Seg(0, Math.round(r.optDouble("duration", 0) * 1000), r.optString("text").trim()));
        }
        return out;
    }

    private static void field(OutputStream o, String b, String name, String value) throws Exception {
        o.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
    }

    static String langCode(String lang) {
        String l = lang == null ? "" : lang.toLowerCase();
        if (l.startsWith("укр")) return "uk";
        if (l.startsWith("англ")) return "en";
        if (l.startsWith("рос")) return "ru";
        if (l.startsWith("пол")) return "pl";
        if (l.startsWith("нім")) return "de";
        return "";
    }

    /** JSON-масив рядків з відповіді помічника (буває обгорнутий у ```). */
    static List<Project.Seg> parseSegs(String t) throws Exception {
        String s = stripFence(t);
        int a = s.indexOf('['), b = s.lastIndexOf(']');
        if (a < 0 || b <= a) throw new AiException(0, "помічник повернув не той формат");
        JSONArray arr = new JSONArray(s.substring(a, b + 1));
        List<Project.Seg> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String text = o.optString("t", o.optString("text", "")).trim();
            if (text.isEmpty()) continue;
            long st = Math.round(o.optDouble("s", o.optDouble("start", 0)) * 1000);
            long en = Math.round(o.optDouble("e", o.optDouble("end", 0)) * 1000);
            if (en <= st) en = st + 1000;
            out.add(new Project.Seg(st, en, text));
        }
        return out;
    }

    static String stripFence(String t) {
        String s = t == null ? "" : t.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            s = nl > 0 ? s.substring(nl + 1) : s.substring(3);
            if (s.endsWith("```")) s = s.substring(0, s.length() - 3);
        }
        return s.trim();
    }

    // ------------------------------------------------------------------ мережа

    private static JSONObject post(String url, String[] headers, JSONObject body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(180000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            for (int i = 0; i + 1 < headers.length; i += 2) conn.setRequestProperty(headers[i], headers[i + 1]);
            byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = conn.getOutputStream()) {
                o.write(b);
            }
            int rc = conn.getResponseCode();
            if (rc < 200 || rc > 299) throw new AiException(rc, explain(rc, readErr(conn)));
            return new JSONObject(readAll(conn.getInputStream()));
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject get(String url, String[] headers) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            for (int i = 0; i + 1 < headers.length; i += 2) conn.setRequestProperty(headers[i], headers[i + 1]);
            int rc = conn.getResponseCode();
            if (rc < 200 || rc > 299) throw new AiException(rc, explain(rc, readErr(conn)));
            return new JSONObject(readAll(conn.getInputStream()));
        } finally {
            conn.disconnect();
        }
    }

    private static String explain(int rc, String err) {
        String why;
        if (rc == 401 || rc == 403) why = "ключ не підходить або не має доступу";
        else if (rc == 429) why = "вичерпано ліміт ключа, спробуйте пізніше або додайте інший ключ";
        else if (rc == 404) why = "модель не знайдено, перевірте назву моделі в налаштуваннях";
        else if (rc == 402) why = "на рахунку сервісу немає грошей";
        else if (rc >= 500) why = "сервіс зараз не працює, спробуйте пізніше";
        else why = "помилка " + rc;
        return why + ". " + cut(err, 300);
    }

    private static String readErr(HttpURLConnection conn) {
        try {
            InputStream e = conn.getErrorStream();
            return e == null ? "" : readAll(e);
        } catch (Exception ex) {
            return "";
        }
    }

    static String readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = i.read(b)) > 0) o.write(b, 0, n);
            return o.toString("UTF-8");
        }
    }

    static byte[] readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
