package com.cuffcl.blackmarket.npc;

import de.oliver.fancyholograms.api.FancyHologramsPlugin;
import de.oliver.fancyholograms.api.HologramManager;
import de.oliver.fancyholograms.api.data.TextHologramData;
import de.oliver.fancyholograms.api.hologram.Hologram;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.joml.Vector3f;

/**
 * The merchant's title through the FancyHolograms API: one text hologram per line (1.0.13), each with its own
 * size and height, no box behind the text by default, fully lit. Not persistent: FancyHolograms never writes these
 * to its own files. Only loaded when FancyHolograms is installed.
 */
public final class FancyHologram implements MerchantPresenter.Label {
    static final String PREFIX = "blackmarket_hologram_";

    private final List<Hologram> holograms = new ArrayList<>();

    public static int removeStale() {
        HologramManager manager = FancyHologramsPlugin.get().getHologramManager();
        int removed = 0;
        for (Hologram old : new ArrayList<>(manager.getHolograms())) {
            if (old.getName().startsWith(PREFIX)) {
                manager.removeHologram(old);
                removed++;
            }
        }
        return removed;
    }

    @Override
    public String kind() {
        return "FancyHolograms";
    }

    @Override
    public void show(String eventId, Location base, List<HologramLayout.Line> lines, HologramLayout.Style style) {
        remove();
        HologramManager manager = FancyHologramsPlugin.get().getHologramManager();
        for (int i = 0; i < lines.size(); i++) {
            HologramLayout.Line line = lines.get(i);
            TextHologramData data = new TextHologramData(PREFIX + eventId + "_" + i, base.clone());
            data.setText(new ArrayList<>(List.of(line.text())));
            data.setTextShadow(style.shadow());
            data.setSeeThrough(false);
            data.setTextAlignment(TextDisplay.TextAlignment.CENTER);
            // null = Minecraft's grey box; 0 must be FancyHolograms' own TRANSPARENT to mean "no box"
            Integer bg = style.background();
            data.setBackground(bg == null ? null : bg == 0 ? Hologram.TRANSPARENT : Color.fromARGB(bg));
            data.setBillboard(Display.Billboard.CENTER);
            data.setBrightness(new Display.Brightness(15, 15));
            data.setShadowRadius(0);
            data.setShadowStrength(0);
            data.setScale(new Vector3f(line.scale(), line.scale(), line.scale()));
            data.setTranslation(new Vector3f(0, line.offset(), 0));
            data.setPersistent(false);
            Hologram created = manager.create(data);
            manager.addHologram(created);
            holograms.add(created);
        }
    }

    @Override
    public void update(Location base, List<HologramLayout.Line> lines) {
        for (int i = 0; i < lines.size() && i < holograms.size(); i++) {
            if (holograms.get(i).getData() instanceof TextHologramData data) {
                List<String> text = List.of(lines.get(i).text());
                if (!text.equals(data.getText())) {
                    data.setText(new ArrayList<>(text));
                    holograms.get(i).queueUpdate();
                }
            }
        }
    }

    @Override
    public void remove() {
        HologramManager manager = FancyHologramsPlugin.get().getHologramManager();
        try {
            for (Hologram h : holograms) {
                manager.removeHologram(h);
            }
        } finally {
            holograms.clear();
        }
    }
}
