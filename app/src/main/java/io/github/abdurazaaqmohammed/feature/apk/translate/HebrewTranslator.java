package io.github.abdurazaaqmohammed.feature.apk.translate;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import io.github.abdurazaaqmohammed.util.io.TransferControl;

/**
 * Translates texts into Hebrew with the method of APK Translator AI: groups of 150
 * texts on 8 threads, Gemini or ML Kit, and a second pass for Arabic letters.
 */
public final class HebrewTranslator {

    private static final String URL = "https://generativelanguage.googleapis.com/v1beta/models/"
            + "gemini-3.5-flash-lite:generateContent";
    private static final int BATCH_SIZE = 150;
    private static final int THREADS = 8;
    private static final long MIN_INTERVAL_MS = 4200;
    private static final int ATTEMPTS = 5;

    private static final Pattern PLACEHOLDER = Pattern.compile("%\\d*\\$?[sdfSDF]|%%");
    private static final Pattern DATE_PATTERN = Pattern.compile(
            "([GyYMLwWDdFEuaHkKhmsSzZX])\\1+(?:[GyYMLwWDdFEuaHkKhmsSzZX0-9:\\-/.,() ]*?"
                    + "([GyYMLwWDdFEuaHkKhmsSzZX])\\2+)+");

    private static final String PROMPT = "You are translating UI string values of an Android app"
            + " from their source language into Hebrew. The input is a JSON object mapping internal"
            + " numeric keys to English (or other source-language) text values. \n\nRules:\n"
            + "1. Translate ONLY the JSON values. Never translate or alter the JSON keys themselves.\n"
            + "2. If a value is not real human-readable text - for example: a URL, email address,"
            + " package/class name, a resource reference, a HEX color code, a version number, a"
            + " language/country code (e.g. en-US), or a value consisting only of placeholder(s)"
            + " with no surrounding words - copy it through completely unchanged. If you are unsure"
            + " whether something should be translated, prefer leaving it unchanged over risking a"
            + " broken value.\n"
            + "3. Preserve placeholders exactly as they appear and in the correct grammatical"
            + " position for Hebrew: %s, %d, %1$s, %2$d, {userName}, etc.\n"
            + "4. Preserve any HTML-like tags (<b>, <i>, <u>, etc.) and special characters (\\n,"
            + " &amp;, etc.) in their correct position within the translation.\n"
            + "5. Brand and product names (company names, app names) should stay in their original"
            + " form unless they have an official, well-known Hebrew name.\n"
            + "6. Write natural, fluent Hebrew appropriate for a UI - not a literal word-for-word"
            + " translation. Prefer imperative verb forms for buttons and actions (e.g. \"שמור\""
            + " rather than \"אתה יכול לשמור\").\n"
            + "7. Use gender-neutral phrasing where natural; otherwise default to second-person"
            + " masculine singular, as is conventional in Hebrew apps.\n"
            + "Keep the JSON keys exactly the same. Output language: Hebrew (עברית) - example Hebrew"
            + " letters: א ב ג ד ה ו ז ח ט י כ ל מ נ ס ע פ צ ק ר ש ת. Do NOT use Arabic (العربية)"
            + " - example Arabic letters look different: ا ب ت ث ج ح خ د ذ ر ز س ش ص ض ط ظ ع غ ف ق"
            + " ك ل م ن ه و ي. These are two different alphabets - double check every word uses only"
            + " Hebrew letters from the first list. Return ONLY a valid JSON object, no markdown, no"
            + " explanation.";

    private static final String RETRY_NOTE = " IMPORTANT: a previous attempt at this exact text"
            + " incorrectly used Arabic script instead of Hebrew script. Hebrew and Arabic are"
            + " different scripts (Hebrew: א-ת, Arabic: ا-ي) - do NOT confuse them. Double-check"
            + " every character of your output is in the Hebrew alphabet before responding.";

    /** Translates texts on the device, in the same order. */
    public interface Offline {
        List<String> translate(List<String> texts) throws Exception;
    }

    public interface Progress {
        void report(int done, int total);
    }

    /** An error that each following request also gets. */
    public static final class FatalException extends IOException {
        public final boolean network;

        FatalException(String message, boolean network) {
            super(message);
            this.network = network;
        }
    }

    /** Keeps results while the app runs, so a second try continues after the last group. */
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static long lastRequestTime;

    private final String key;
    private final Offline offline;
    private final TransferControl control;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .callTimeout(60, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build();
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    /**
     * @param key     Gemini API key, for online translation
     * @param offline the device engine, or null for online translation
     */
    public HebrewTranslator(String key, Offline offline, TransferControl control) {
        this.key = key;
        this.offline = offline;
        this.control = control;
    }

    /**
     * Translates the texts. A text that stays in the source language is not in the
     * result. A group that fails does not stop the other groups.
     */
    public <K> Map<K, String> translate(Map<K, String> texts, Progress progress) throws Exception {
        String prefix = offline != null ? "device|" : "gemini|";
        Map<String, String> found = new ConcurrentHashMap<>();
        List<String> missing = new ArrayList<>();
        for (String text : texts.values()) {
            String cached = CACHE.get(prefix + text);
            if (cached != null) found.put(text, cached);
            else if (!missing.contains(text)) missing.add(text);
        }
        List<String> arabic = new CopyOnWriteArrayList<>();
        Exception failure = run(missing, prefix, false, found, arabic, progress);
        if (!arabic.isEmpty()) {
            Exception second = run(arabic, prefix, true, found, new ArrayList<>(), null);
            if (failure == null) failure = second;
        }
        if (found.isEmpty() && failure != null) throw failure;
        Map<K, String> results = new LinkedHashMap<>();
        for (Map.Entry<K, String> entry : texts.entrySet()) {
            String translation = found.get(entry.getValue());
            if (translation != null) results.put(entry.getKey(), translation);
        }
        return results;
    }

    /** Returns the first error of a group, or null. Throws an error that stops all work. */
    private Exception run(List<String> texts, String prefix, boolean retry,
                          Map<String, String> found, List<String> arabic, Progress progress)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        TransferControl.Listener cancel = new TransferControl.Listener() {
            @Override
            public void onCancel() {
                for (Call call : calls) call.cancel();
            }
        };
        control.addListener(cancel);
        try {
            CompletionService<Integer> jobs = new ExecutorCompletionService<>(pool);
            int groups = 0;
            for (int start = 0; start < texts.size(); start += BATCH_SIZE) {
                List<String> group = texts.subList(start, Math.min(start + BATCH_SIZE, texts.size()));
                jobs.submit(() -> {
                    control.checkpoint();
                    List<String> out = offline != null ? device(group) : gemini(group, retry);
                    for (int i = 0; i < group.size() && i < out.size(); i++) {
                        String source = group.get(i);
                        String text = out.get(i);
                        if (text == null) continue;
                        if (hasArabic(text)) text = normalizeArabic(text);
                        if (hasArabic(text)) {
                            arabic.add(source);
                        } else {
                            found.put(source, text);
                            CACHE.put(prefix + source, text);
                        }
                    }
                    return group.size();
                });
                groups++;
            }
            Exception failure = null;
            int done = 0;
            for (int i = 0; i < groups; i++) {
                Future<Integer> job = jobs.take();
                control.checkpoint();
                try {
                    done += job.get();
                    if (progress != null) progress.report(done, texts.size());
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof FatalException fatal) throw fatal;
                    if (!(e.getCause() instanceof Exception cause)) throw e;
                    if (failure == null) failure = cause;
                }
            }
            return failure;
        } finally {
            control.removeListener(cancel);
            pool.shutdownNow();
        }
    }

    /** Hides format parts from ML Kit. A text that loses a part stays in the source language. */
    private List<String> device(List<String> texts) throws Exception {
        List<String> hidden = new ArrayList<>();
        List<List<String>> parts = new ArrayList<>();
        for (String text : texts) {
            List<String> found = new ArrayList<>();
            hidden.add(hide(DATE_PATTERN, hide(PLACEHOLDER, text, found), found));
            parts.add(found);
        }
        List<String> translated = offline.translate(hidden);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            out.add(restore(texts.get(i), translated.get(i), parts.get(i)));
        }
        return out;
    }

    private static String hide(Pattern pattern, String text, List<String> parts) {
        Matcher matcher = pattern.matcher(text);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(out, "§" + parts.size() + "§");
            parts.add(matcher.group());
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String restore(String source, String text, List<String> parts) {
        if (text == null) return null;
        // ML Kit sometimes adds dashes at the end.
        if (!source.trim().endsWith("-")) {
            text = text.replaceAll("\\s*-\\s*-\\s*$", "").replaceAll("\\s+-\\s*$", "");
        }
        for (int i = 0; i < parts.size(); i++) {
            String mark = "§" + i + "§";
            if (text.contains(mark)) text = text.replace(mark, parts.get(i));
            else if (!text.contains(parts.get(i))) return null;
        }
        return text;
    }

    private List<String> gemini(List<String> texts, boolean retry) throws Exception {
        JSONObject input = new JSONObject();
        for (int i = 0; i < texts.size(); i++) input.put(String.valueOf(i), texts.get(i));
        String prompt = PROMPT + (retry ? RETRY_NOTE : "") + "\n\n" + input;
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject().put("parts",
                        new JSONArray().put(new JSONObject().put("text", prompt)))))
                .put("generationConfig", new JSONObject()
                        .put("maxOutputTokens", 16384)
                        .put("temperature", 0.2)
                        .put("responseMimeType", "application/json"));
        for (int attempt = 1; ; attempt++) {
            throttle();
            control.checkpoint();
            Call call = client.newCall(new Request.Builder().url(URL)
                    .header("x-goog-api-key", key)
                    .post(RequestBody.create(body.toString(),
                            MediaType.parse("application/json; charset=utf-8")))
                    .build());
            calls.add(call);
            try (Response response = call.execute()) {
                String text = response.body() != null ? response.body().string() : "";
                if (response.isSuccessful()) return parse(text, texts.size());
                if (text.contains("PerDay") || text.contains("API_KEY_INVALID")) {
                    throw new FatalException("Gemini API " + response.code() + ": "
                            + text.substring(0, Math.min(text.length(), 600)), false);
                }
                if (response.code() != 429 || attempt >= ATTEMPTS) {
                    throw new IOException("Gemini API " + response.code() + ": "
                            + text.substring(0, Math.min(text.length(), 600)));
                }
            } catch (UnknownHostException | ConnectException e) {
                throw new FatalException(e.getMessage(), true);
            } finally {
                calls.remove(call);
            }
            // The rate limit needs more time after each failure.
            for (int second = 0; second < 15 * attempt; second++) {
                control.checkpoint();
                Thread.sleep(1000);
            }
        }
    }

    /** Keeps a minimum time between the starts of two requests, for the free rate limit. */
    private static synchronized void throttle() throws InterruptedException {
        long wait = lastRequestTime + MIN_INTERVAL_MS - System.currentTimeMillis();
        if (wait > 0) Thread.sleep(wait);
        lastRequestTime = System.currentTimeMillis();
    }

    private static List<String> parse(String response, int size) throws JSONException {
        String reply = new JSONObject(response).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                .getString("text").trim();
        int start = reply.indexOf('{');
        int end = reply.lastIndexOf('}');
        if (start < 0 || end < start) throw new JSONException("No JSON object");
        JSONObject object = new JSONObject(reply.substring(start, end + 1));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < size; i++) out.add(null);
        for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
            String name = keys.next();
            if (!name.matches("\\d{1,4}") || object.isNull(name)) continue;
            int index = Integer.parseInt(name);
            if (index < size) out.set(index, object.getString(name));
        }
        return out;
    }

    private static boolean hasArabic(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x600 && c <= 0x6FF) || (c >= 0x750 && c <= 0x77F)
                    || (c >= 0xFB50 && c <= 0xFDFF) || (c >= 0xFE70 && c <= 0xFEFC)) {
                return true;
            }
        }
        return false;
    }

    /** Replaces Arabic digits and punctuation, which do not need a second translation. */
    private static String normalizeArabic(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x660 && c <= 0x669) c = (char) ('0' + c - 0x660);
            else if (c >= 0x6F0 && c <= 0x6F9) c = (char) ('0' + c - 0x6F0);
            else if (c == 0x66A) c = '%';
            else if (c == 0x60C) c = ',';
            else if (c == 0x61B) c = ';';
            else if (c == 0x61F) c = '?';
            out.append(c);
        }
        return out.toString();
    }
}
