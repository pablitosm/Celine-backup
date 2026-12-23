package es.hinata.celine.backup;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * What the mod says, in the language of the settings. The code has the English, which is the key to the others,
 * in res/celine-backup/words. To add a language: its file there, and its code in LANGUAGES.
 */
final class Words {
    static final List<String> LANGUAGES = List.of("en", "es", "pt", "fr", "de");
    private static volatile Map<String, String> words = Map.of();

    private Words() {}

    static void use(String language) { words = read(language); }

    /** Nothing for English, or for one that cannot be read: then it speaks English. */
    static Map<String, String> read(String language) {
        if (!LANGUAGES.contains(language) || language.equals("en")) return Map.of();
        try (InputStream in = Words.class.getResourceAsStream("/celine-backup/words/" + language + ".json")) {
            if (in == null) throw new IOException("it is not in the mod");
            Map<String, String> out = new java.util.HashMap<>();
            new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), com.google.gson.JsonObject.class).entrySet().forEach(e -> out.put(e.getKey(), e.getValue().getAsString()));
            return out;
        } catch (IOException | RuntimeException e) {
            System.out.println("[Celine-backup] Could not read the language " + language + ": " + e);
            return Map.of();
        }
    }

    /** The text with {0}, {1}… filled in. */
    static String tr(String text, Object... values) {
        String found = words.getOrDefault(text, text);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < found.length(); i++) {
            // In one go: a value may have braces of its own.
            if (found.charAt(i) == '{' && i + 2 < found.length() && found.charAt(i + 2) == '}' && found.charAt(i + 1) - '0' < values.length && found.charAt(i + 1) >= '0') {
                out.append(values[found.charAt(i + 1) - '0']);
                i += 2;
            } else out.append(found.charAt(i));
        }
        return out.toString();
    }
}
