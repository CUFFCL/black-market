package com.cuffcl.blackmarket.npc;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Hides the name tag of the FancyNpcs merchant for the players who can see it (1.0.12): a client-side team with
 * name tag visibility NEVER that holds the NPC's profile name. A hidden name tag also hides every score other
 * plugins show under player names (such as hearts), and the hologram above the merchant shows its name anyway.
 *
 * <p>FancyNpcs does this itself for a display name of {@code <empty>}, but in 2.10.1 its update() stops with an
 * error (a missing {@code custom_model} attribute) after building the team and before sending it, so players never
 * get it. This sends the same packet. Each player gets it once per merchant (again after a rejoin), and it is
 * removed when the merchant goes. Nothing is added to the server's scoreboard.
 */
final class HiddenNameTag {
    private static final String TEAM = "bm-merchant";
    private static Reflection nms;
    private static boolean broken;

    private final Map<UUID, Integer> sent = new HashMap<>();
    private String profileName;
    private Object addPacket;

    /** The profile name of a FancyNpcs NPC (its internal player name), or null. */
    static String profileName(Object npc) {
        try {
            Class<?> type = npc.getClass();
            Field f = null;
            for (Class<?> c = type; c != null && f == null; c = c.getSuperclass()) {
                try {
                    f = c.getDeclaredField("npc");
                } catch (NoSuchFieldException e) {
                    // look further up
                }
            }
            if (f == null) {
                return null;
            }
            f.setAccessible(true);
            Object entity = f.get(npc);
            if (entity == null) {
                return null;
            }
            Object profile = entity.getClass().getMethod("getGameProfile").invoke(entity);
            try {
                return (String) profile.getClass().getMethod("name").invoke(profile);
            } catch (NoSuchMethodException older) {
                return (String) profile.getClass().getMethod("getName").invoke(profile);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Starts hiding the name tag of this NPC. */
    void start(String profile) {
        stop();
        this.profileName = profile;
        this.addPacket = profile == null ? null : build(profile, true);
    }

    /** Once a second: sends the team to players near the merchant who do not have it yet. */
    void update(Location at, Collection<? extends Player> players) {
        if (addPacket == null || at == null || at.getWorld() == null) {
            return;
        }
        for (Player p : players) {
            if (!p.getWorld().equals(at.getWorld()) || p.getLocation().distanceSquared(at) > 96 * 96) {
                continue;
            }
            Integer known = sent.get(p.getUniqueId());
            if (known == null || known != p.getEntityId()) {
                if (send(p, addPacket)) {
                    sent.put(p.getUniqueId(), p.getEntityId());
                }
            }
        }
    }

    /** Removes the team again from the players who got it. */
    void stop() {
        if (profileName != null && !sent.isEmpty()) {
            Object remove = build(profileName, false);
            if (remove != null) {
                for (UUID id : sent.keySet()) {
                    Player p = Bukkit.getPlayer(id);
                    if (p != null) {
                        send(p, remove);
                    }
                }
            }
        }
        sent.clear();
        profileName = null;
        addPacket = null;
    }

    boolean active() {
        return addPacket != null;
    }

    // ---------------------------------------------------------------- the packet, by reflection (Mojang names at runtime)

    private record Reflection(Class<?> scoreboard, Class<?> team, Method getPlayers, Method setNameTag, Object never, Method setCollision,
                              Object noCollision, Method addOrModify, Method remove, Method handle, Field connection, Method send) {
    }

    private static Reflection nms() throws ReflectiveOperationException {
        if (nms == null) {
            ClassLoader l = Bukkit.getServer().getClass().getClassLoader();
            Class<?> scoreboard = Class.forName("net.minecraft.world.scores.Scoreboard", false, l);
            Class<?> team = Class.forName("net.minecraft.world.scores.PlayerTeam", false, l);
            Class<?> visibility = Class.forName("net.minecraft.world.scores.Team$Visibility", false, l);
            Class<?> collision = Class.forName("net.minecraft.world.scores.Team$CollisionRule", false, l);
            Class<?> packet = Class.forName("net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket", false, l);
            Class<?> anyPacket = Class.forName("net.minecraft.network.protocol.Packet", false, l);
            Class<?> craftPlayer = Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer", false, l);
            Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer", false, l);
            Field connection = serverPlayer.getField("connection");
            nms = new Reflection(scoreboard, team, team.getMethod("getPlayers"), team.getMethod("setNameTagVisibility", visibility),
                    visibility.getField("NEVER").get(null), team.getMethod("setCollisionRule", collision), collision.getField("NEVER").get(null),
                    packet.getMethod("createAddOrModifyPacket", team, boolean.class), packet.getMethod("createRemovePacket", team),
                    craftPlayer.getMethod("getHandle"), connection, connection.getType().getMethod("send", anyPacket));
        }
        return nms;
    }

    @SuppressWarnings("unchecked")
    private static Object build(String profile, boolean add) {
        if (broken) {
            return null;
        }
        try {
            Reflection r = nms();
            Object team = r.team().getConstructor(r.scoreboard(), String.class).newInstance(r.scoreboard().getConstructor().newInstance(), TEAM);
            ((Collection<String>) r.getPlayers().invoke(team)).add(profile);
            r.setNameTag().invoke(team, r.never());
            r.setCollision().invoke(team, r.noCollision());
            return add ? r.addOrModify().invoke(null, team, true) : r.remove().invoke(null, team);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            broken = true;
            Bukkit.getLogger().warning("[BlackMarket] The merchant's name tag cannot be hidden on this server version (" + e
                    + "); scores under names may show over it");
            return null;
        }
    }

    private static boolean send(Player p, Object packet) {
        try {
            Reflection r = nms();
            Object handle = r.handle().invoke(p);
            Object listener = r.connection().get(handle);
            if (listener == null) {
                return false;
            }
            r.send().invoke(listener, packet);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }
}
