package com.mindcraft.ai;

import com.google.gson.*;
import java.util.*;

public final class Reply {
    public String say = "";
    public final List<JsonObject> actions = new ArrayList<>();
    public final List<String> remember = new ArrayList<>();

    /** Tolerant parser: handles code fences, several JSON objects/arrays glued together, stray brackets; never lets raw JSON leak into the chat. */
    public static Reply parse(String raw) {
        Reply r = new Reply();
        String t = raw == null ? "" : raw.trim();
        t = t.replaceAll("(?s)^```[a-zA-Z]*\\s*", "").replaceAll("(?s)\\s*```\\s*$", "").trim();
        try { absorb(r, JsonParser.parseString(t)); } catch (Exception ignored) { }
        if (r.say.isEmpty() && r.actions.isEmpty()) {
            int depth = 0, start = -1; boolean str = false, esc = false;
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                if (str) { if (esc) esc = false; else if (c == '\\') esc = true; else if (c == '"') str = false; continue; }
                if (c == '"') { str = true; continue; }
                if (c == '{' || c == '[') { if (depth++ == 0) start = i; }
                else if ((c == '}' || c == ']') && depth > 0 && --depth == 0) {
                    try { absorb(r, JsonParser.parseString(t.substring(start, i + 1))); } catch (Exception ignored) { }
                }
            }
        }
        if (r.say.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"(?:say|reply|message)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(t);
            if (m.find()) { try { r.say = JsonParser.parseString("\"" + m.group(1) + "\"").getAsString(); } catch (Exception e) { r.say = m.group(1); } }
        }
        if (r.say.isEmpty() && r.actions.isEmpty() && !t.startsWith("{") && !t.startsWith("[") && !t.contains("\"actions\"") && !t.contains("\"say\"")) r.say = t;
        return r;
    }

    private static void absorb(Reply r, JsonElement e) {
        if (e == null) return;
        if (e.isJsonArray()) { for (JsonElement x : e.getAsJsonArray()) absorb(r, x); return; }
        if (!e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        for (String k : new String[]{"say", "reply", "message", "text"}) if (r.say.isEmpty() && o.has(k) && o.get(k).isJsonPrimitive()) r.say = o.get(k).getAsString();
        for (String k : new String[]{"actions", "commands", "action"}) {
            if (!o.has(k)) continue;
            JsonElement x = o.get(k);
            if (x.isJsonArray()) { for (JsonElement y : x.getAsJsonArray()) addAction(r, y); } else addAction(r, x);
        }
        if (o.has("remember") && o.get("remember").isJsonArray()) for (JsonElement x : o.getAsJsonArray("remember")) if (x.isJsonPrimitive()) r.remember.add(x.getAsString());
        if (o.has("type") && !o.has("say") && !o.has("actions")) r.actions.add(o); // a bare action object
    }

    private static void addAction(Reply r, JsonElement y) {
        if (y.isJsonObject()) r.actions.add(y.getAsJsonObject()); else if (y.isJsonPrimitive()) r.actions.add(act(y.getAsString()));
    }

    public static JsonObject act(String type, Object... kv) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] instanceof Number n) o.addProperty((String) kv[i], n);
            else o.addProperty((String) kv[i], String.valueOf(kv[i + 1]));
        }
        return o;
    }
}
