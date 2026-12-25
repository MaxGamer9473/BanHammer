package me.kixa.banhammer;

import org.yaml.snakeyaml.Yaml;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Simple key-value i18n: loads {@code lang/<locale>.yml} (falling back to the
 * bundled {@code lang/en.yml}) and resolves {@code {0}, {1}, ...} placeholders.
 * Server owners can drop new {@code lang/xx.yml} files to translate Ban Hammer
 * without touching Java code.
 */
public final class Lang {

    private final Map<String, String> strings = new LinkedHashMap<>();

    private Lang(Map<String, String> strings) {
        this.strings.putAll(strings);
    }

    /** {@code key} with {@code {0}}, {1}, ... replaced by the supplied args. */
    public String get(String key, Object... args) {
        String s = strings.get(key);
        if (s == null) return "[" + key + "]";
        for (int i = 0; i < args.length; i++) {
            s = s.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return s;
    }

    public String get(String key) {
        return get(key, (Object[]) new Object[0]);
    }

    /** Loads {@code lang/<locale>.yml} from the data folder, falling back to the bundled English file. */
    public static Lang load(Path dataFolder, String locale) {
        Map<String, String> strings = new LinkedHashMap<>();
        if (dataFolder != null) {
            Path file = dataFolder.resolve("lang").resolve(locale + ".yml");
            if (Files.exists(file)) {
                try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    Yaml yaml = new Yaml();
                    Object loaded = yaml.load(r);
                    if (loaded instanceof Map<?, ?> m) {
                        for (Map.Entry<?, ?> e : m.entrySet()) {
                            strings.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                        }
                    }
                } catch (IOException e) {
                    System.err.println("[BanHammer] Could not load lang " + locale + ": " + e.getMessage());
                }
            }
        }
        if (strings.isEmpty() && !"en".equalsIgnoreCase(locale)) {
            strings.putAll(loadBundled("en"));
        }
        if (strings.isEmpty()) {
            strings.putAll(loadBundled(locale));
        }
        return new Lang(strings);
    }

    private static Map<String, String> loadBundled(String locale) {
        Map<String, String> strings = new LinkedHashMap<>();
        try (InputStream in = Lang.class.getResourceAsStream("/lang/" + locale + ".yml")) {
            if (in == null) return strings;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                Yaml yaml = new Yaml();
                Object loaded = yaml.load(r);
                if (loaded instanceof Map<?, ?> m) {
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        strings.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                    }
                }
            }
        } catch (IOException ignored) {}
        return strings;
    }
}
