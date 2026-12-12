package com.cuffcl.blackmarket.util;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/** MiniMessage helpers. Placeholder values are always inserted as plain text, never parsed. */
public final class Text {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private Text() {
    }

    public static Component mm(String template) {
        return MM.deserialize(template == null ? "" : template);
    }

    /** {@code kv} is a flat list: key, value, key, value... Values are inserted unparsed. */
    public static Component mm(String template, Object... kv) {
        return MM.deserialize(template == null ? "" : template, resolver(kv));
    }

    public static TagResolver resolver(Object... kv) {
        if (kv.length % 2 != 0) {
            throw new IllegalArgumentException("placeholders must be key/value pairs");
        }
        List<TagResolver> list = new ArrayList<>(kv.length / 2);
        for (int i = 0; i < kv.length; i += 2) {
            Object value = kv[i + 1];
            if (value instanceof Component c) {
                list.add(Placeholder.component(String.valueOf(kv[i]), c));
            } else {
                list.add(Placeholder.unparsed(String.valueOf(kv[i]), String.valueOf(value)));
            }
        }
        return TagResolver.resolver(list);
    }

    /** For item names and lore: removes the default italic style. */
    public static Component item(String template, Object... kv) {
        return mm(template, kv).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    public static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    /** 3725 -> "1h 2m", 95 -> "1m 35s", 12 -> "12s". */
    public static String duration(long seconds) {
        if (seconds < 0) {
            seconds = 0;
        }
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        if (h > 0) {
            return h + "h " + m + "m";
        }
        if (m > 0) {
            return s == 0 ? m + "m" : m + "m " + s + "s";
        }
        return s + "s";
    }

    /** Escapes text for use inside an HTML tooltip. */
    public static String html(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
