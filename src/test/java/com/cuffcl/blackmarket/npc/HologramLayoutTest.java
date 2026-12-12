package com.cuffcl.blackmarket.npc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.0.13: the merchant's compact title: three sized lines, no box, the old default title upgraded. */
class HologramLayoutTest {

    private static YamlConfiguration bundled() {
        return YamlConfiguration.loadConfiguration(new InputStreamReader(HologramLayoutTest.class.getResourceAsStream("/config.yml"),
                StandardCharsets.UTF_8));
    }

    @Test
    void theBundledTitleIsThreeLinesWithAClearHierarchy() {
        YamlConfiguration c = bundled();
        List<HologramLayout.Line> lines = HologramLayout.lines(c.getConfigurationSection("merchant.hologram"), "29m 51s", "");
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).text().contains("The Underground Merchant"), lines.get(0).text());
        assertTrue(lines.get(1).text().contains("Right-click to trade"));
        assertTrue(lines.get(2).text().endsWith("29m 51s"), "the time is filled in: " + lines.get(2).text());
        // the name is the biggest line, the hint the smallest, the timer in between
        assertTrue(lines.get(0).scale() > lines.get(2).scale() && lines.get(2).scale() > lines.get(1).scale(), lines.toString());
        // stacked top to bottom with no overlap, the bottom line at the base
        assertEquals(0f, lines.get(2).offset());
        for (int i = 0; i < 2; i++) {
            HologramLayout.Line above = lines.get(i);
            HologramLayout.Line below = lines.get(i + 1);
            assertTrue(above.offset() >= below.offset() + HologramLayout.LINE * below.scale(), "line " + i + " clears the one below");
        }
        // compact: the whole title is well under a block, and it starts just above the head
        float h = HologramLayout.height(lines);
        assertTrue(h > 0.4f && h < 0.75f, "height " + h);
        double base = c.getDouble("merchant.hologram.height");
        assertTrue(base >= 1.95 && base <= 2.2, "base " + base);
        assertTrue(base + h < 2.9, "the top stays lower than where the old box only started");
        // no box behind it, with a letter shadow
        HologramLayout.Style style = HologramLayout.style(c.getConfigurationSection("merchant.hologram"));
        assertEquals(0, style.background());
        assertTrue(style.shadow());
    }

    @Test
    void backgroundsAndOlderLines() {
        assertEquals(0, HologramLayout.background("none"));
        assertEquals(0, HologramLayout.background(null));
        assertEquals(HologramLayout.SOFT, HologramLayout.background("soft"));
        assertTrue((HologramLayout.SOFT >>> 24) < 0x40, "soft is fainter than Minecraft's own box");
        assertNull(HologramLayout.background("default"), "Minecraft's grey box");
        assertEquals(0x20112233, HologramLayout.background("#20112233"));
        assertEquals(0x40112233, HologramLayout.background("#112233"));
        assertEquals(0, HologramLayout.background("purple"), "an unknown word is no box");
        assertFalse(HologramLayout.knownBackground("purple"));
        assertTrue(HologramLayout.knownBackground("#20112233"));

        // a title written as plain text (older config.yml): the first line is the title, the rest smaller
        YamlConfiguration c = new YamlConfiguration();
        c.set("lines", List.of("<red>Name", "<gray>Hint <tier>"));
        List<HologramLayout.Line> lines = HologramLayout.lines(c, "1m", "Rare");
        assertEquals(2, lines.size());
        assertEquals("<gray>Hint Rare", lines.get(1).text());
        assertTrue(lines.get(0).scale() > lines.get(1).scale());
        // sizes are kept in a sane range, an empty list falls back to the bundled title
        c.set("lines", List.of(Map.of("text", "x", "scale", 40)));
        assertEquals(3f, HologramLayout.lines(c, "", "").get(0).scale());
        c.set("lines", List.of());
        assertEquals(3, HologramLayout.lines(c, "", "").size());
    }

    @Test
    void theOldDefaultTitleIsUpgradedButOwnTitlesAreKept() {
        YamlConfiguration old = new YamlConfiguration();
        old.set("merchant.hologram.enabled", true);
        old.set("merchant.hologram.height", 2.9);
        old.set("merchant.hologram.lines", HologramLayout.OLD_LINES);
        Map<String, Object> changes = HologramLayout.upgrade(old);
        assertNotNull(changes);
        assertEquals(HologramLayout.LINES, changes.get("merchant.hologram.lines"));
        assertEquals(HologramLayout.HEIGHT, changes.get("merchant.hologram.height"));
        assertEquals("none", changes.get("merchant.hologram.background"));

        // the old lines with a height of your own: the height is kept
        old.set("merchant.hologram.height", 3.4);
        assertFalse(HologramLayout.upgrade(old).containsKey("merchant.hologram.height"));

        // a title of your own is never touched
        YamlConfiguration own = new YamlConfiguration();
        own.set("merchant.hologram.lines", List.of("<gold>My Merchant", "<gray>Right-click to trade", "<yellow>Leaves in <time>"));
        assertNull(HologramLayout.upgrade(own));
        // nor is a file without the lines (it uses the bundled ones anyway), nor the new title
        assertNull(HologramLayout.upgrade(new YamlConfiguration()));
        assertNull(HologramLayout.upgrade(bundled()));
    }
}
