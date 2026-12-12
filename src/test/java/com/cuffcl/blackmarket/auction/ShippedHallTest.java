package com.cuffcl.blackmarket.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/**
 * The shipped hall and its arena file belong together: every chair position of the bundled
 * {@code arenas/obsidian_exchange_v2.yml} holds, in the shipped schematic, its chair or its hidden block,
 * and every lighting cue position one of its two light states. This is what {@code /blackmarket setup
 * validate} checks in the world; a mismatch here would be a generator or packaging bug.
 */
class ShippedHallTest {
    private static final Pattern LINE = Pattern.compile("\"(-?\\d+) (-?\\d+) (-?\\d+) ([^ |\"]+) \\| ([^ \"]+)\"");

    @Test
    void everyChairAndLightPositionOfTheBundledArenaMatchesTheShippedSchematic() throws IOException {
        Path schem = Path.of("auction-house", "out", "obsidian_exchange_v2.schem");
        Path out = Path.of("auction-house", "out", "obsidian_exchange_v2-arena.yml");
        String bundled;
        try (InputStream in = ShippedHallTest.class.getResourceAsStream("/arenas/obsidian_exchange_v2.yml")) {
            bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertEquals(Files.readString(out), bundled, "the arena bundled in the jar is the generated one");
        Map<String, String> blocks = readSchematic(schem);
        String section = "";
        int chairs = 0;
        int lights = 0;
        List<String> wrong = new ArrayList<>();
        for (String line : bundled.split("\n")) {
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0))) {
                section = line.split(":")[0];
            }
            Matcher m = LINE.matcher(line);
            if (!m.find() || !(section.equals("seating") || section.equals("lights"))) {
                continue;
            }
            String key = m.group(1) + " " + m.group(2) + " " + m.group(3);
            String found = norm(blocks.getOrDefault(key, "minecraft:air"));
            if (!found.equals(norm(m.group(4))) && !found.equals(norm(m.group(5)))) {
                wrong.add(key + " is " + found);
            }
            if (section.equals("seating")) {
                chairs++;
            } else {
                lights++;
            }
        }
        assertEquals(100, chairs);
        assertEquals(28, lights);
        assertTrue(wrong.isEmpty(), "positions that would fail /blackmarket setup validate: " + wrong);
        // the VIP balcony (the positions reported from a live server) is plain air in the shipped hall
        for (String vip : List.of("-5 76 13", "5 76 13", "-6 76 13", "6 76 13", "-9 76 13", "-10 77 15", "10 77 15")) {
            assertEquals("minecraft:air", norm(blocks.getOrDefault(vip, "minecraft:air")), vip);
        }
    }

    static String norm(String state) {
        String s = state.startsWith("minecraft:") ? state : "minecraft:" + state;
        int open = s.indexOf('[');
        if (open < 0) {
            return s;
        }
        TreeMap<String, String> props = new TreeMap<>();
        for (String kv : s.substring(open + 1, s.length() - 1).split(",")) {
            String[] p = kv.split("=", 2);
            if (p.length == 2) {
                props.put(p[0], p[1]);
            }
        }
        StringBuilder sb = new StringBuilder(s.substring(0, open)).append('[');
        props.forEach((k, v) -> sb.append(k).append('=').append(v).append(','));
        sb.setLength(sb.length() - 1);
        return sb.append(']').toString();
    }

    // ---------------------------------------------------------------- a minimal Sponge v2 schematic reader

    /** "x y z" (world coordinates) -> block state, air left out. */
    static Map<String, String> readSchematic(Path path) throws IOException {
        Map<String, Object> root;
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(path)))) {
            byte type = in.readByte();
            in.readUTF();
            root = compound(in, type);
        }
        int width = ((Number) root.get("Width")).intValue();
        int height = ((Number) root.get("Height")).intValue();
        int length = ((Number) root.get("Length")).intValue();
        int[] offset = (int[]) root.get("Offset");
        @SuppressWarnings("unchecked")
        Map<String, Object> palette = (Map<String, Object>) root.get("Palette");
        Map<Integer, String> ids = new HashMap<>();
        palette.forEach((k, v) -> ids.put(((Number) v).intValue(), k));
        byte[] data = (byte[]) root.get("BlockData");
        Map<String, String> out = new HashMap<>();
        int i = 0;
        int index = 0;
        while (i < data.length) {
            int value = 0;
            int shift = 0;
            byte b;
            do {
                b = data[i++];
                value |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            int y = index / (width * length);
            int z = (index % (width * length)) / width;
            int x = index % width;
            String state = ids.get(value);
            if (state != null && !state.equals("minecraft:air")) {
                out.put((x + offset[0]) + " " + (y + offset[1]) + " " + (z + offset[2]), state);
            }
            index++;
        }
        assertEquals(width * height * length, index, "every block of the schematic was read");
        return out;
    }

    private static Map<String, Object> compound(DataInputStream in, byte type) throws IOException {
        Map<String, Object> map = new HashMap<>();
        while (true) {
            byte t = in.readByte();
            if (t == 0) {
                return map;
            }
            String name = in.readUTF();
            map.put(name, payload(in, t));
        }
    }

    private static Object payload(DataInputStream in, byte t) throws IOException {
        switch (t) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                byte[] b = new byte[in.readInt()];
                in.readFully(b);
                return b;
            }
            case 8: return in.readUTF();
            case 9: {
                byte inner = in.readByte();
                int n = in.readInt();
                List<Object> list = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    list.add(payload(in, inner));
                }
                return list;
            }
            case 10: return compound(in, t);
            case 11: {
                int[] a = new int[in.readInt()];
                for (int i = 0; i < a.length; i++) {
                    a[i] = in.readInt();
                }
                return a;
            }
            case 12: {
                long[] a = new long[in.readInt()];
                for (int i = 0; i < a.length; i++) {
                    a[i] = in.readLong();
                }
                return a;
            }
            default: throw new IOException("unknown NBT tag " + t);
        }
    }
}
