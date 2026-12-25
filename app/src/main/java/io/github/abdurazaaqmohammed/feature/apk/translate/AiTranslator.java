package io.github.abdurazaaqmohammed.feature.apk.translate;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import io.github.abdurazaaqmohammed.util.io.TransferControl;

/**
 * Context aware translation with a language model: Gemini, or a server with an
 * OpenAI-compatible API (for example LM Studio on a computer).
 */
public final class AiTranslator {

    public static final String GEMINI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta";
    public static final String GEMINI_MODEL = "gemini-3.5-flash-lite";
    public static final String LOCAL_ENDPOINT = "http://192.168.1.10:1234/v1";

    private static final int MAX_ITEMS = 50;
    private static final int MAX_CHARS = 10_000;
    private static final int ATTEMPTS = 4;

    /** One text to translate. The text already has its protected parts replaced. */
    public static final class Item {
        final String text;
        final String context;

        public Item(String text, String context) {
            this.text = text;
            this.context = context;
        }
    }

    public interface Progress {
        void report(int done, int total);
    }

    private final boolean gemini;
    private final String endpoint;
    private final String key;
    private String model;
    private final TransferControl control;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(600, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build();

    public AiTranslator(boolean gemini, String endpoint, String key, String model,
                        TransferControl control) {
        this.gemini = gemini;
        String base = endpoint.trim().replaceAll("/+$", "");
        if (!gemini && !base.endsWith("/v1") && !base.endsWith("/openai")) base += "/v1";
        this.endpoint = base;
        this.key = key.trim();
        this.model = model.trim();
        this.control = control;
    }

    /** Makes a short description of the app, which all the requests use. */
    public String analyze(String appName, String language, List<String> samples) throws Exception {
        String prompt = "Android app: " + appName + "\nTarget language: " + language
                + "\nSample strings:\n" + new JSONArray(samples)
                + "\nDescribe the app domain, the audience, and the tone. Give a short glossary of"
                + " repeated terms and their translation, and the names that must stay unchanged."
                + " Reply with JSON only: {\"domain\":\"\",\"tone\":\"\","
                + "\"glossary\":{},\"keep\":[]}";
        return object(send(system(language), prompt)).toString();
    }

    /**
     * Translates the items. The result map uses the item index. An item that the
     * model did not return is not in the map.
     */
    public Map<Integer, String> translate(List<Item> items, String language, String profile,
                                          Progress progress) throws Exception {
        Map<Integer, String> results = new LinkedHashMap<>();
        int start = 0;
        while (start < items.size()) {
            control.checkpoint();
            int end = start;
            int chars = 0;
            while (end < items.size() && end - start < MAX_ITEMS) {
                chars += items.get(end).text.length() + items.get(end).context.length();
                if (chars > MAX_CHARS && end > start) break;
                end++;
            }
            List<Integer> indexes = new ArrayList<>();
            for (int i = start; i < end; i++) indexes.add(i);
            results.putAll(batch(items, indexes, language, profile, ""));
            start = end;
            progress.report(start, items.size());
        }
        return results;
    }

    /** Sends the listed items again, after a validation failure. */
    public Map<Integer, String> repair(List<Item> items, List<Integer> indexes, String language,
                                       String profile) throws Exception {
        Map<Integer, String> results = new LinkedHashMap<>();
        for (int start = 0; start < indexes.size(); start += MAX_ITEMS) {
            control.checkpoint();
            results.putAll(batch(items,
                    indexes.subList(start, Math.min(start + MAX_ITEMS, indexes.size())),
                    language, profile, "The previous translation of these items was missing or"
                            + " changed a __MPn__ token. Copy each token exactly once.\n"));
        }
        return results;
    }

    private Map<Integer, String> batch(List<Item> items, List<Integer> indexes, String language,
                                       String profile, String note) throws Exception {
        JSONArray list = new JSONArray();
        for (int index : indexes) {
            list.put(new JSONObject().put("id", index).put("text", items.get(index).text)
                    .put("context", items.get(index).context));
        }
        String prompt = note + "App profile: " + profile + "\nTranslate each item into " + language
                + ". Reply with JSON only: {\"items\":[{\"id\":0,\"translation\":\"\"}]}\n" + list;
        for (int attempt = 1; ; attempt++) {
            try {
                JSONArray out = object(send(system(language), prompt)).getJSONArray("items");
                Map<Integer, String> results = new LinkedHashMap<>();
                for (int i = 0; i < out.length(); i++) {
                    JSONObject item = out.getJSONObject(i);
                    int id = item.optInt("id", -1);
                    if (indexes.contains(id)) results.put(id, item.optString("translation", ""));
                }
                return results;
            } catch (JSONException e) {
                if (attempt >= ATTEMPTS) throw new IOException("The model did not return valid JSON", e);
            }
        }
    }

    private static String system(String language) {
        return "You localize the user interface of an Android app into natural, modern " + language
                + ". Use the context of each item: its resource name, its type, and the widget that"
                + " shows it. Keep the text short for buttons and menus. Keep brand names, file"
                + " extensions, and code terms. Each token such as __MP0__ stands for a value or"
                + " markup: keep every token exactly once. For a plural item, use the grammar of"
                + " the given quantity.";
    }

    private String send(String system, String prompt) throws Exception {
        for (int attempt = 1; ; attempt++) {
            control.checkpoint();
            try {
                return gemini ? sendGemini(system, prompt) : sendLocal(system, prompt);
            } catch (RetryableException e) {
                if (attempt >= ATTEMPTS) throw e;
                // Wait longer after each failure. A rate limit needs more time.
                for (int i = 0; i < (e.rateLimit ? 15 : 3) * attempt; i++) {
                    control.checkpoint();
                    Thread.sleep(1000);
                }
            }
        }
    }

    private String sendGemini(String system, String prompt) throws Exception {
        JSONObject body = new JSONObject()
                .put("systemInstruction", parts(system))
                .put("contents", new JSONArray().put(parts(prompt).put("role", "user")))
                .put("generationConfig", new JSONObject()
                        .put("temperature", 0.2)
                        .put("responseMimeType", "application/json"));
        String name = model.isEmpty() ? GEMINI_MODEL : model;
        JSONObject response = new JSONObject(call(new Request.Builder()
                .url(endpoint + "/models/" + name + ":generateContent")
                .header("x-goog-api-key", key)
                .post(json(body))));
        JSONArray out = response.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < out.length(); i++) text.append(out.getJSONObject(i).optString("text"));
        return text.toString();
    }

    private String sendLocal(String system, String prompt) throws Exception {
        if (model.isEmpty()) {
            JSONArray models = new JSONObject(call(local("/models").get())).getJSONArray("data");
            if (models.length() == 0) throw new IOException("The server has no loaded model");
            model = models.getJSONObject(0).getString("id");
        }
        JSONObject body = new JSONObject()
                .put("model", model)
                .put("temperature", 0.2)
                .put("stream", false)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", system))
                        .put(new JSONObject().put("role", "user").put("content", prompt)));
        JSONObject response = new JSONObject(call(local("/chat/completions").post(json(body))));
        return response.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content");
    }

    private Request.Builder local(String path) {
        Request.Builder request = new Request.Builder().url(endpoint + path);
        if (!key.isEmpty()) request.header("Authorization", "Bearer " + key);
        return request;
    }

    private static final class RetryableException extends IOException {
        final boolean rateLimit;

        RetryableException(String message, boolean rateLimit) {
            super(message);
            this.rateLimit = rateLimit;
        }
    }

    private String call(Request.Builder request) throws Exception {
        okhttp3.Call call = client.newCall(request.build());
        TransferControl.Listener cancel = new TransferControl.Listener() {
            @Override
            public void onCancel() {
                call.cancel();
            }
        };
        control.addListener(cancel);
        try (Response response = call.execute()) {
            String text = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) return text;
            String message = "HTTP " + response.code() + ": "
                    + (text.length() > 600 ? text.substring(0, 600) : text);
            if (response.code() == 429 || response.code() >= 500) {
                throw new RetryableException(message, response.code() == 429);
            }
            throw new IOException(message);
        } finally {
            control.removeListener(cancel);
        }
    }

    private static JSONObject parts(String text) throws JSONException {
        return new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", text)));
    }

    private static RequestBody json(JSONObject body) {
        return RequestBody.create(body.toString(), MediaType.parse("application/json"));
    }

    /** Reads the JSON object of a reply. Models can add text or code marks around it. */
    private static JSONObject object(String reply) throws JSONException {
        int start = reply.indexOf('{');
        int end = reply.lastIndexOf('}');
        if (start < 0 || end < start) throw new JSONException("No JSON object");
        return new JSONObject(reply.substring(start, end + 1));
    }
}
