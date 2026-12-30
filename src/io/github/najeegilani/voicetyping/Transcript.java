package io.github.najeegilani.voicetyping;

import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Turns the recognizer's JSON events into text. */
final class Transcript {
    /** Words that became final, or "" if none did. */
    final String committed;
    /** The words still open, or null if the events did not say. */
    final String partial;

    private Transcript(String committed, String partial) {
        this.committed = committed;
        this.partial = partial;
    }

    static Transcript parse(byte[] json) throws JSONException {
        StringBuilder done = new StringBuilder();
        String open = null;
        JSONArray events = new JSONArray(new String(json, StandardCharsets.UTF_8));
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i);
            String type = e.getString("type");
            if (type.equals("commit")) {
                append(done, e.getJSONArray("words"));
                open = "";
            } else if (type.equals("partial")) {
                StringBuilder b = new StringBuilder();
                append(b, e.getJSONArray("open"));
                append(b, e.getJSONArray("tail"));
                open = b.toString();
            }
        }
        return new Transcript(done.toString(), open);
    }

    private static void append(StringBuilder b, JSONArray words) throws JSONException {
        for (int i = 0; i < words.length(); i++) {
            JSONObject w = words.getJSONObject(i);
            if (b.length() > 0 && !w.optBoolean("join")) b.append(' ');
            b.append(w.getString("text"));
        }
    }
}
