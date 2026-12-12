package com.cuffcl.blackmarket.location;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A biome key pattern written by staff.
 *
 * <ul>
 *   <li>{@code minecraft:snowy_plains} matches exactly that key;</li>
 *   <li>{@code snowy_plains} (no namespace) matches that name in any namespace, so it also matches
 *       {@code terralith:snowy_plains};</li>
 *   <li>{@code *} stands for any text: {@code *snow*} matches every biome whose name contains "snow",
 *       {@code terralith:*} every biome of the Terralith data pack, {@code *:*glacier*} glaciers anywhere.</li>
 * </ul>
 * Matching ignores case. A biome key without a namespace is read as {@code minecraft:}.
 */
public final class BiomePattern {
    private static final Pattern ALLOWED = Pattern.compile("[a-z0-9_.\\-/:*]{1,96}");

    private final String text;
    private final Pattern regex;
    private final boolean withNamespace;

    private BiomePattern(String text, Pattern regex, boolean withNamespace) {
        this.text = text;
        this.regex = regex;
        this.withNamespace = withNamespace;
    }

    /** Null when the text is empty or contains characters a biome key cannot have. */
    public static BiomePattern of(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED.matcher(t).matches() || t.chars().filter(ch -> ch == ':').count() > 1) {
            return null;
        }
        return new BiomePattern(t, Pattern.compile(buildRegex(t)), t.contains(":"));
    }

    private static String buildRegex(String t) {
        StringBuilder re = new StringBuilder();
        int start = 0;
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) == '*') {
                if (i > start) {
                    re.append(Pattern.quote(t.substring(start, i)));
                }
                re.append(".*");
                start = i + 1;
            }
        }
        if (start < t.length()) {
            re.append(Pattern.quote(t.substring(start)));
        }
        return re.toString();
    }

    public boolean matches(String biomeKey) {
        if (biomeKey == null || biomeKey.isEmpty()) {
            return false;
        }
        String key = biomeKey.toLowerCase(Locale.ROOT);
        if (!key.contains(":")) {
            key = "minecraft:" + key;
        }
        String subject = withNamespace ? key : key.substring(key.indexOf(':') + 1);
        return regex.matcher(subject).matches();
    }

    public String text() {
        return text;
    }

    @Override
    public String toString() {
        return text;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof BiomePattern other && other.text.equals(text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }
}
