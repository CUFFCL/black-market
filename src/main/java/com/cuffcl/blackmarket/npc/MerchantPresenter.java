package com.cuffcl.blackmarket.npc;

import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Everything players see at the market: the merchant, the hologram, decorations, particles and sounds.
 *
 * <p>FancyNpcs and FancyHolograms are used when installed; otherwise a vanilla mob and a text display
 * take their place. Nothing is written to the world: decorations are display entities, and every
 * entity is non-persistent, so nothing survives a restart or stays behind after the event. No chunk is
 * kept loaded: vanilla entities are created again when players load the chunk.
 */
public final class MerchantPresenter implements Listener {

    /**
     * How the merchant looks. {@code showName} false hides the body's own name tag (and with it any score other
     * plugins show under names, such as hearts): the hologram above shows the name instead.
     */
    public record Look(String name, String skin, boolean turnToPlayer, boolean showName) {
        public Look(String name, String skin, boolean turnToPlayer) {
            this(name, skin, turnToPlayer, true);
        }
    }

    /** The merchant body (FancyNpcs or vanilla). */
    public interface Body {
        String kind();

        void spawn(String eventId, Location location, Look look, Consumer<Player> onClick);

        /** Recreates the body if it disappeared with its chunk. */
        void ensure(Location location);

        boolean present();

        void remove();
    }

    /**
     * The floating title above the merchant (1.0.13): one text display per line at the same spot, each with its own
     * size and its own height in {@link HologramLayout.Line#offset()}.
     */
    public interface Label {
        String kind();

        void show(String eventId, Location base, List<HologramLayout.Line> lines, HologramLayout.Style style);

        /** New texts for the same lines (the countdown). */
        void update(Location base, List<HologramLayout.Line> lines);

        void remove();
    }

    private record Decoration(BlockData block, double x, double y, double z, float scale) {
    }

    private final Plugin plugin;
    private final NamespacedKey tag;
    private Body body;
    private Label label;
    private ConfigurationSection config;
    private String eventId;
    private String overrideName = "";
    private String overrideSkin = "";
    private String tierName = "";

    private MerchantThemes.Choice theme;
    private boolean themeSkin;
    private boolean themeProps;

    /**
     * The next merchant's regional look (1.0.12). {@code useSkin}: the theme's skin wins over merchant.skin;
     * {@code useProps}: the theme's props replace merchant.decorations. A tier's own skin always wins.
     */
    public void theme(MerchantThemes.Choice choice, boolean useSkin, boolean useProps) {
        this.theme = choice;
        this.themeSkin = useSkin;
        this.themeProps = useProps;
    }

    /** The look of the current (or last) merchant, or null. */
    public MerchantThemes.Choice theme() {
        return theme;
    }

    /** The next merchant's name and skin for a special market tier ("" = the configured ones). */
    public void override(String name, String skin, String tierName) {
        this.overrideName = name == null ? "" : name;
        this.overrideSkin = skin == null ? "" : skin;
        this.tierName = tierName == null ? "" : tierName;
    }
    private Location location;
    private Consumer<Player> onClick;
    private final List<Entity> decorations = new ArrayList<>();
    private long seconds;
    private String lastError;

    public MerchantPresenter(Plugin plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "merchant");
        this.body = new VanillaBody();
        this.label = new VanillaLabel();
    }

    /** {@code config} is the {@code merchant} section of config.yml. */
    public void configure(ConfigurationSection config) {
        this.config = config;
    }

    public void useBody(Body body) {
        if (this.body != null && eventId == null) {
            this.body = body;
        }
    }

    public void useLabel(Label label) {
        if (this.label != null && eventId == null) {
            this.label = label;
        }
    }

    public void useVanilla() {
        if (eventId == null) {
            this.body = new VanillaBody();
            this.label = new VanillaLabel();
        }
    }

    public String bodyKind() {
        return body.kind();
    }

    public String labelKind() {
        return label.kind();
    }

    public boolean spawned() {
        return eventId != null;
    }

    public String lastError() {
        return lastError;
    }

    public NamespacedKey tag() {
        return tag;
    }

    public int entityCount() {
        int n = 0;
        for (Entity e : decorations) {
            if (e.isValid()) {
                n++;
            }
        }
        return n;
    }

    private boolean flag(String path, boolean def) {
        return config == null ? def : config.getBoolean(path, def);
    }

    /** Creates the merchant. {@code remainingText} is shown in the hologram's {@code <time>} placeholder. */
    public void spawn(String eventId, Location location, Consumer<Player> onClick, String remainingText, boolean effects) {
        remove();
        this.eventId = eventId;
        this.location = location.clone();
        this.onClick = onClick;
        this.seconds = 0;
        String name = !overrideName.isBlank() ? overrideName : config == null ? "<dark_purple><bold>The Underground Merchant"
                : config.getString("name", "<dark_purple><bold>The Underground Merchant");
        String configured = config == null ? "" : config.getString("skin", "");
        String themed = theme == null ? "" : theme.skin();
        String skin = !overrideSkin.isBlank() ? overrideSkin
                : themeSkin && !themed.isBlank() ? themed
                : !configured.isBlank() ? configured : themed;
        // the hologram shows the name; the body's own name tag stays hidden (no doubled name, no hearts under it)
        Look look = new Look(name, skin, flag("turn-to-player", true), !flag("hologram.enabled", true));
        try {
            body.spawn(eventId, this.location, look, onClick);
        } catch (Throwable t) {
            // an NPC plugin problem must not cancel the event: use the vanilla merchant instead
            fail("merchant (" + body.kind() + ")", t);
            safely(body::remove);
            body = new VanillaBody();
            safely(() -> body.spawn(eventId, this.location, look, onClick));
        }
        if (flag("hologram.enabled", true)) {
            HologramLayout.Style style = HologramLayout.style(hologram());
            try {
                label.show(eventId, labelLocation(), lines(remainingText), style);
            } catch (Throwable t) {
                fail("hologram (" + label.kind() + ")", t);
                safely(label::remove);
                label = new VanillaLabel();
                safely(() -> label.show(eventId, labelLocation(), lines(remainingText), style));
            }
        }
        // decoration and effects are cosmetic: a problem there must never stop a market from opening
        safely(this::spawnDecorations);
        if (effects) {
            safely(() -> {
                burst("effects.spawn-sound", "minecraft:entity.illusioner.cast_spell", Particle.PORTAL, 60);
                if (flag("effects.spawn-lightning", false)) {
                    this.location.getWorld().strikeLightningEffect(this.location);
                }
            });
        }
    }

    private ConfigurationSection hologram() {
        return config == null ? null : config.getConfigurationSection("hologram");
    }

    /** The bottom of the title: just above the merchant's head (about 1.9 blocks), so the face stays free. */
    private Location labelLocation() {
        double height = config == null ? HologramLayout.HEIGHT : config.getDouble("hologram.height", HologramLayout.HEIGHT);
        Location at = location.clone().add(0, height, 0);
        at.setYaw(0);
        at.setPitch(0);
        return at;
    }

    /** The title's lines with the time left and the tier filled in. */
    public List<HologramLayout.Line> lines(String remainingText) {
        return HologramLayout.lines(hologram(), remainingText, tierName);
    }

    /** Once a second while the market is active. */
    public void tick(String remainingText) {
        if (eventId == null) {
            return;
        }
        try {
            tickNow(remainingText);
        } catch (RuntimeException e) {
            lastError = String.valueOf(e);
        }
    }

    private void tickNow(String remainingText) {
        seconds++;
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        boolean chunkLoaded = world.isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
        if (chunkLoaded) {
            safely(() -> body.ensure(location));
            if (decorations.stream().anyMatch(e -> !e.isValid())) {
                safely(this::spawnDecorations);
            }
        }
        int every = Math.max(1, config == null ? 5 : config.getInt("hologram.update-seconds", 5));
        if (flag("hologram.enabled", true) && seconds % every == 0) {
            safely(() -> label.update(labelLocation(), lines(remainingText)));
        }
        if (!chunkLoaded) {
            return;
        }
        double range = config == null ? 32 : config.getDouble("effects.range", 32);
        boolean near = false;
        for (Player player : world.getPlayers()) {
            if (player.getLocation().distanceSquared(location) <= range * range) {
                near = true;
                break;
            }
        }
        if (!near) {
            return;
        }
        if (flag("effects.particles", true)) {
            Particle particle = particle(config == null ? "WITCH" : config.getString("effects.particle", "WITCH"), Particle.WITCH);
            int count = Math.max(0, Math.min(config == null ? 8 : config.getInt("effects.particle-count", 8), 40));
            try {
                world.spawnParticle(particle, location.clone().add(0, 1.1, 0), count, 0.6, 0.7, 0.6, 0.01);
            } catch (RuntimeException needsData) {
                world.spawnParticle(Particle.WITCH, location.clone().add(0, 1.1, 0), count, 0.6, 0.7, 0.6, 0.01);
            }
        }
        int soundEvery = config == null ? 8 : config.getInt("effects.ambient-interval-seconds", 8);
        if (soundEvery > 0 && seconds % soundEvery == 0) {
            play(config == null ? "" : config.getString("effects.ambient-sound", "minecraft:block.portal.ambient"), 0.5f);
        }
    }

    /** The leaving animation, shown when the market closes. */
    public void farewell() {
        if (eventId != null && location.getWorld() != null) {
            safely(() -> burst("effects.despawn-sound", "minecraft:entity.enderman.teleport", Particle.LARGE_SMOKE, 40));
        }
    }

    public void remove() {
        safely(body::remove);
        safely(label::remove);
        for (Entity e : decorations) {
            if (e.isValid()) {
                e.remove();
            }
        }
        decorations.clear();
        eventId = null;
        location = null;
        onClick = null;
    }

    /** Removes tagged entities from loaded chunks (after a plugin reload without restart). */
    public int sweep() {
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity e : world.getEntities()) {
                if (e.getPersistentDataContainer().has(tag, PersistentDataType.STRING) && !decorations.contains(e)
                        && !(body instanceof VanillaBody vb && vb.entity == e) && !(label instanceof VanillaLabel vl && vl.displays.contains(e))) {
                    e.remove();
                    removed++;
                }
            }
        }
        return removed;
    }

    private void spawnDecorations() {
        for (Entity e : decorations) {
            if (e.isValid()) {
                e.remove();
            }
        }
        decorations.clear();
        if (!flag("decorations.enabled", true) || config == null || location.getWorld() == null) {
            return;
        }
        List<Map<?, ?>> list = new ArrayList<>(config.getMapList("decorations.blocks"));
        if (themeProps && theme != null && !theme.theme().props().isEmpty()) {
            list.clear();
            for (MerchantThemes.Prop p : theme.theme().props()) {
                list.add(Map.of("block", p.block(), "x", p.x(), "y", p.y(), "z", p.z(), "scale", p.scale()));
            }
        }
        for (Map<?, ?> raw : list) {
            try {
                Material material = Material.matchMaterial(String.valueOf(raw.get("block")));
                if (material == null || !material.isBlock()) {
                    continue;
                }
                Decoration d = new Decoration(material.createBlockData(), num(raw.get("x")), num(raw.get("y")), num(raw.get("z")),
                        raw.get("scale") == null ? 1f : (float) num(raw.get("scale")));
                Location at = location.clone().add(d.x(), d.y(), d.z());
                at.setYaw(0);
                at.setPitch(0);
                BlockDisplay display = at.getWorld().spawn(at, BlockDisplay.class, e -> {
                    e.setPersistent(false);
                    e.setBlock(d.block());
                    float s = Math.max(0.1f, Math.min(d.scale(), 3f));
                    e.setTransformation(new Transformation(new Vector3f(-s / 2, 0, -s / 2), new AxisAngle4f(),
                            new Vector3f(s, s, s), new AxisAngle4f()));
                    e.getPersistentDataContainer().set(tag, PersistentDataType.STRING, eventId);
                });
                decorations.add(display);
                if (decorations.size() >= 16) {
                    break;
                }
            } catch (RuntimeException e) {
                fail("decoration", e);
            }
        }
    }

    private static double num(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    private void burst(String soundPath, String defaultSound, Particle particle, int count) {
        if (flag("effects.particles", true)) {
            location.getWorld().spawnParticle(particle, location.clone().add(0, 1, 0), count, 0.5, 0.9, 0.5, 0.05);
        }
        play(config == null ? defaultSound : config.getString(soundPath, defaultSound), 1f);
    }

    private void play(String key, float volume) {
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            location.getWorld().playSound(Sound.sound(Key.key(key), Sound.Source.AMBIENT, volume, 1f), location.getX(),
                    location.getY(), location.getZ());
        } catch (RuntimeException invalidKey) {
            lastError = "invalid sound '" + key + "'";
        }
    }

    private static Particle particle(String name, Particle fallback) {
        try {
            return Particle.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private void fail(String what, Throwable t) {
        lastError = what + ": " + t;
        plugin.getLogger().log(Level.WARNING, "Black Market " + what + " failed; using the built-in fallback", t);
    }

    /** A setting that only changes how something looks or behaves cosmetically. */
    private static void optional(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException unsupported) {
            // not supported here: the entity works without it
        }
    }

    private void safely(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            plugin.getLogger().log(Level.WARNING, "Black Market presentation problem", t);
        }
    }

    // ---------------------------------------------------------------- vanilla fallbacks and their protection

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!event.getRightClicked().getPersistentDataContainer().has(tag, PersistentDataType.STRING)) {
            return;
        }
        // never open the mob's own trade window, whoever else handles this event
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND && onClick != null && body instanceof VanillaBody vb
                && vb.entity == event.getRightClicked()) {
            onClick.accept(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(tag, PersistentDataType.STRING)) {
            event.setCancelled(true);
        }
    }

    /** A plain mob standing still. Used when FancyNpcs is missing or fails. */
    private final class VanillaBody implements Body {
        private Entity entity;
        private Look look;
        // the mob's name shows when players aim at it, and health plugins may write hearts into it: hidden for players
        private final HiddenNameTag nameTag = new HiddenNameTag();

        @Override
        public String kind() {
            return "built-in (vanilla mob)";
        }

        @Override
        public void spawn(String id, Location at, Look look, Consumer<Player> click) {
            this.look = look;
            create(at);
        }

        private void create(Location at) {
            EntityType type = EntityType.WANDERING_TRADER;
            try {
                type = EntityType.valueOf(config == null ? "WANDERING_TRADER"
                        : config.getString("fallback-entity", "WANDERING_TRADER").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // keep the default
            }
            Class<? extends Entity> clazz = type.getEntityClass();
            if (clazz == null || !LivingEntity.class.isAssignableFrom(clazz)) {
                clazz = WanderingTrader.class;
            }
            Component name = Text.mm(look.name());
            entity = at.getWorld().spawn(at, clazz, e -> {
                e.setPersistent(false);
                e.setInvulnerable(true);
                e.setSilent(true);
                e.setGravity(false);
                e.customName(name);
                e.setCustomNameVisible(look.showName());
                e.getPersistentDataContainer().set(tag, PersistentDataType.STRING, eventId);
                // each cosmetic setting on its own: one that a server does not support never costs the merchant
                if (e instanceof LivingEntity living) {
                    optional(() -> living.setAI(false));
                    optional(() -> living.setCollidable(false));
                    optional(() -> living.setRemoveWhenFarAway(false));
                }
                if (e instanceof Mob mob) {
                    optional(() -> mob.setAware(false));
                }
                if (e instanceof WanderingTrader trader) {
                    optional(() -> trader.setDespawnDelay(0));
                }
            });
            // a mob is in a team by its UUID: the same client-side team as the FancyNpcs merchant
            nameTag.start(look.showName() ? null : entity.getUniqueId().toString());
        }

        @Override
        public void ensure(Location at) {
            if (look != null && (entity == null || !entity.isValid())) {
                create(at);
            }
            safely(() -> nameTag.update(at, Bukkit.getOnlinePlayers()));
        }

        @Override
        public boolean present() {
            return entity != null && entity.isValid();
        }

        @Override
        public void remove() {
            nameTag.stop();
            if (entity != null && entity.isValid()) {
                entity.remove();
            }
            entity = null;
            look = null;
        }
    }

    /**
     * Text displays, one per line. Used when FancyHolograms is missing or fails. No box behind the text by default,
     * always fully lit, a thin shadow under the letters, and every line moved up in its own camera-facing frame.
     */
    private final class VanillaLabel implements Label {
        private final List<TextDisplay> displays = new ArrayList<>();
        private List<HologramLayout.Line> lines = List.of();
        private HologramLayout.Style style = HologramLayout.style(null);

        @Override
        public String kind() {
            return "built-in (text display)";
        }

        @Override
        public void show(String id, Location at, List<HologramLayout.Line> lines, HologramLayout.Style style) {
            remove();
            this.lines = lines;
            this.style = style;
            create(at);
        }

        private void create(Location at) {
            clear();
            for (HologramLayout.Line line : lines) {
                displays.add(at.getWorld().spawn(at, TextDisplay.class, e -> {
                    e.setPersistent(false);
                    e.text(Text.mm(line.text()));
                    optional(() -> e.setBillboard(Display.Billboard.CENTER));
                    optional(() -> e.setShadowed(style.shadow()));
                    optional(() -> e.setSeeThrough(false));
                    optional(() -> e.setAlignment(TextDisplay.TextAlignment.CENTER));
                    optional(() -> e.setBrightness(new Display.Brightness(15, 15)));
                    optional(() -> e.setShadowRadius(0));
                    if (style.background() != null) {
                        optional(() -> e.setDefaultBackground(false));
                        optional(() -> e.setBackgroundColor(Color.fromARGB(style.background())));
                    }
                    optional(() -> e.setTransformation(new Transformation(new Vector3f(0, line.offset(), 0), new AxisAngle4f(),
                            new Vector3f(line.scale(), line.scale(), line.scale()), new AxisAngle4f())));
                    e.getPersistentDataContainer().set(tag, PersistentDataType.STRING, eventId);
                }));
            }
        }

        @Override
        public void update(Location at, List<HologramLayout.Line> lines) {
            boolean same = lines.size() == this.lines.size() && displays.size() == lines.size()
                    && displays.stream().allMatch(Entity::isValid);
            this.lines = lines;
            if (same) {
                for (int i = 0; i < lines.size(); i++) {
                    displays.get(i).text(Text.mm(lines.get(i).text()));
                }
            } else if (at.getWorld() != null && at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) {
                create(at);
            }
        }

        private void clear() {
            for (TextDisplay d : displays) {
                if (d.isValid()) {
                    d.remove();
                }
            }
            displays.clear();
        }

        @Override
        public void remove() {
            clear();
            lines = List.of();
        }
    }
}
