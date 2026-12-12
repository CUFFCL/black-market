package com.cuffcl.blackmarket.config;

import com.cuffcl.blackmarket.util.Text;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Text from messages.yml (MiniMessage). {@code <prefix>} and {@code <map>} (the clickable map command,
 * key {@code map-command}) are available in every message.
 *
 * <p>Servers keep the messages.yml of the version they were installed with, so a text this plugin
 * improved later would never reach them. A line that is still exactly an earlier default is therefore
 * shown with the current default; a line staff changed is always used as written.
 */
public final class Messages {
    /** Earlier default files, bundled under defaults-history/. */
    public static final List<String> HISTORY = List.of("messages-1.0.0-a.yml", "messages-1.0.0.yml", "messages-1.0.1.yml",
            "messages-1.0.2.yml", "messages-1.0.4.yml", "messages-1.0.6.yml", "messages-1.0.7.yml");

    private final Configs configs;
    private final List<YamlConfiguration> history = new ArrayList<>();

    public Messages(Configs configs) {
        this.configs = configs;
        for (String name : HISTORY) {
            try (InputStream in = Messages.class.getResourceAsStream("/defaults-history/" + name)) {
                if (in != null) {
                    history.add(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
                }
            } catch (IOException ignored) {
                // without history every line is used as written
            }
        }
    }

    /** True when the server's value is an unchanged default of an earlier version that has changed since. */
    private boolean outdated(String key, Object value) {
        YamlConfiguration yaml = configs.messages();
        Configuration defaults = yaml.getDefaults();
        if (defaults == null || !yaml.isSet(key) || Objects.equals(value, defaults.get(key))) {
            return false;
        }
        for (YamlConfiguration old : history) {
            if (old.isSet(key) && Objects.equals(value, old.get(key))) {
                return true;
            }
        }
        return false;
    }

    public String raw(String key) {
        String s = configs.messages().getString(key);
        if (s == null) {
            return "<red>Missing message: " + key;
        }
        if (outdated(key, s)) {
            String current = configs.messages().getDefaults().getString(key);
            return current == null ? s : current;
        }
        return s;
    }

    /** The bundled default of this version, whatever the server's file says. */
    public String defaultRaw(String key) {
        Configuration defaults = configs.messages().getDefaults();
        String v = defaults == null ? null : defaults.getString(key);
        return v == null ? raw(key) : v;
    }

    public List<String> rawList(String key) {
        List<String> list = configs.messages().getStringList(key);
        if (outdated(key, configs.messages().get(key))) {
            return configs.messages().getDefaults().getStringList(key);
        }
        return list;
    }

    public Component prefix() {
        // through raw(): an unchanged old prefix ("[Black Market]") is upgraded like any other line
        String raw = configs.messages().isSet("prefix") ? raw("prefix") : "<#a66bff>✦</#a66bff> ";
        return Text.mm(raw);
    }

    /** The map command as it appears in chat: distinctive and clickable. */
    public Component mapCommand() {
        return Text.mm(raw("map-command"));
    }

    public Component get(String key, Object... kv) {
        return format(raw(key), kv);
    }

    /** Formats any template with the prefix, the map command and the given placeholders. */
    public Component format(String template, Object... kv) {
        Object[] all = new Object[kv.length + 4];
        all[0] = "prefix";
        all[1] = prefix();
        all[2] = "map";
        all[3] = template.contains("<map>") ? mapCommand() : Component.empty();
        System.arraycopy(kv, 0, all, 4, kv.length);
        return Text.mm(template, all);
    }

    public void send(CommandSender to, String key, Object... kv) {
        to.sendMessage(get(key, kv));
    }

    public String currency() {
        return configs.main().getString("economy.currency-name", "Dirty Money");
    }

    /** "1,250 Dirty Money". */
    public String money(long amount) {
        return Text.number(amount) + " " + currency();
    }
}
