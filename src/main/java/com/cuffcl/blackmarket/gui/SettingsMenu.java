package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.map.MapSettings;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

/**
 * A staff menu made of setting buttons and free buttons. A setting button shows the current value of
 * one configuration key and changes it with clicks or a typed value; the change is validated, saved to
 * the right file at once and applied without a restart.
 */
public class SettingsMenu extends Menu {

    public enum Kind { BOOL, INT, DECIMAL, TEXT, CHOICE, COLOR }

    public record Entry(int slot, Material icon, String label, String file, String path, Kind kind, double step, double min,
                        double max, List<String> options, String help) {

        public static Entry bool(int slot, Material icon, String label, String file, String path, String help) {
            return new Entry(slot, icon, label, file, path, Kind.BOOL, 0, 0, 0, List.of(), help);
        }

        public static Entry number(int slot, Material icon, String label, String file, String path, double step, double min,
                                   double max, String help) {
            return new Entry(slot, icon, label, file, path, Kind.INT, step, min, max, List.of(), help);
        }

        public static Entry decimal(int slot, Material icon, String label, String file, String path, double step, double min,
                                    double max, String help) {
            return new Entry(slot, icon, label, file, path, Kind.DECIMAL, step, min, max, List.of(), help);
        }

        public static Entry text(int slot, Material icon, String label, String file, String path, String help) {
            return new Entry(slot, icon, label, file, path, Kind.TEXT, 0, 0, 0, List.of(), help);
        }

        public static Entry choice(int slot, Material icon, String label, String file, String path, List<String> options, String help) {
            return new Entry(slot, icon, label, file, path, Kind.CHOICE, 0, 0, 0, options, help);
        }

        public static Entry color(int slot, Material icon, String label, String file, String path, String help) {
            return new Entry(slot, icon, label, file, path, Kind.COLOR, 0, 0, 0, List.of(), help);
        }
    }

    /** Adds the free buttons of a menu. Runs on every refresh, so they always show current data. */
    public interface Extras {
        void add(SettingsMenu menu);
    }

    protected final BlackMarketPlugin plugin;
    protected final Player viewer;
    private final List<Entry> entries;
    private final Supplier<Menu> back;
    private final Extras extras;
    private Consumer<InventoryClickEvent> bottomHandler;

    public SettingsMenu(BlackMarketPlugin plugin, Player viewer, int rows, String title, List<Entry> entries,
                        Supplier<Menu> back, Extras extras) {
        super(rows, Text.mm(title));
        this.plugin = plugin;
        this.viewer = viewer;
        this.entries = entries;
        this.back = back;
        this.extras = extras;
    }

    public Player viewer() {
        return viewer;
    }

    public void button(int slot, ItemStack item, Consumer<InventoryClickEvent> action) {
        if (action == null) {
            set(slot, item);
        } else {
            set(slot, item, action);
        }
    }

    public void onBottomClick(Consumer<InventoryClickEvent> handler) {
        this.bottomHandler = handler;
    }

    @Override
    protected void bottomClick(InventoryClickEvent event) {
        if (bottomHandler != null) {
            bottomHandler.accept(event);
        }
    }

    @Override
    protected void render() {
        for (Entry entry : entries) {
            set(entry.slot(), display(entry), e -> click(entry, e.getClick()));
        }
        if (back != null) {
            set(size() - 5, icon(Material.ARROW, "<yellow>Back"), e -> back.get().open(viewer));
        }
        if (extras != null) {
            extras.add(this);
        }
        fill(Material.GRAY_STAINED_GLASS_PANE);
    }

    private Object value(Entry entry) {
        return plugin.configs().file(entry.file()).yaml().get(entry.path());
    }

    private ItemStack display(Entry entry) {
        Object value = value(entry);
        List<String> lore = new ArrayList<>();
        if (entry.help() != null && !entry.help().isBlank()) {
            for (String line : entry.help().split("\n")) {
                lore.add("<gray>" + line);
            }
            lore.add("");
        }
        String shown = switch (entry.kind()) {
            case BOOL -> Boolean.TRUE.equals(value) ? "<green>ON" : "<red>OFF";
            case TEXT -> "<white>" + (value == null || String.valueOf(value).isEmpty() ? "(empty)"
                    : String.valueOf(value).replace("<", "\\<"));
            default -> "<white>" + value;
        };
        lore.add("<gray>Now: " + shown);
        lore.add("");
        switch (entry.kind()) {
            case BOOL -> lore.add("<yellow>Click to switch");
            case INT, DECIMAL -> {
                lore.add("<yellow>Left-click <gray>+" + trim(entry.step()) + "  <yellow>Right-click <gray>-" + trim(entry.step()));
                lore.add("<yellow>Shift <gray>x10  <yellow>Q (drop key) <gray>type a value");
            }
            case CHOICE -> lore.add("<yellow>Click for the next option");
            case TEXT -> lore.add("<yellow>Click to type a new value");
            case COLOR -> lore.add("<yellow>Click to type a colour like #8A2BE2");
        }
        Material icon = entry.kind() == Kind.BOOL ? (Boolean.TRUE.equals(value) ? Material.LIME_DYE : Material.GRAY_DYE) : entry.icon();
        return icon(icon, "<gold>" + entry.label(), lore);
    }

    private void click(Entry entry, ClickType click) {
        Object value = value(entry);
        switch (entry.kind()) {
            case BOOL -> save(entry, !Boolean.TRUE.equals(value));
            case INT, DECIMAL -> {
                if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
                    plugin.prompts().ask(viewer, entry.label() + " (" + trim(entry.min()) + " to " + trim(entry.max()) + ")", text -> {
                        try {
                            store(entry, Double.parseDouble(text.replace(',', '.')));
                        } catch (NumberFormatException e) {
                            viewer.sendMessage(plugin.messages().format("<prefix><red>'<value>' is not a number.", "value", text));
                        }
                        open(viewer);
                    });
                    return;
                }
                double current = value instanceof Number n ? n.doubleValue() : 0;
                double step = entry.step() * (click.isShiftClick() ? 10 : 1);
                store(entry, current + (click.isRightClick() ? -step : step));
            }
            case CHOICE -> {
                int index = entry.options().indexOf(String.valueOf(value));
                save(entry, entry.options().get((index + 1) % entry.options().size()));
            }
            case TEXT -> plugin.prompts().ask(viewer, entry.label(), text -> {
                save(entry, text.equalsIgnoreCase("none") || text.equalsIgnoreCase("empty") ? "" : text);
                open(viewer);
            });
            case COLOR -> plugin.prompts().ask(viewer, entry.label() + " as #RRGGBB", text -> {
                Integer rgb = MapSettings.parseColor(text);
                if (rgb == null) {
                    viewer.sendMessage(plugin.messages().format("<prefix><red>'<value>' is not a colour. Example: #8A2BE2", "value", text));
                } else {
                    save(entry, MapSettings.formatColor(rgb));
                }
                open(viewer);
            });
        }
    }

    private void store(Entry entry, double raw) {
        double clamped = Math.max(entry.min(), Math.min(entry.max(), raw));
        if (entry.kind() == Kind.INT) {
            save(entry, (long) Math.round(clamped));
        } else {
            save(entry, Math.round(clamped * 10_000) / 10_000.0);
        }
    }

    private void save(Entry entry, Object value) {
        String error = plugin.setConfig(entry.file(), entry.path(), value);
        if (error != null) {
            viewer.sendMessage(plugin.messages().format("<prefix><red><error>", "error", error));
        }
        refresh();
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v);
    }
}
