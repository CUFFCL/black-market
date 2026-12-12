package com.cuffcl.blackmarket.cinematic;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * {@link HandView} with the server's own packet classes (Paper runs with Mojang's names since 1.20.5)
 * and a small filter in the hidden player's own connection. The filter only rewrites packets that go to
 * that one player and only:
 * <ul>
 *   <li>hotbar slots: sent as the placeholder with the empty model (no arm, no item drawn);</li>
 *   <li>the off-hand slot: sent as empty;</li>
 *   <li>bundles holding either of those.</li>
 * </ul>
 * Entity data is never changed: the player is not made invisible (1.0.8 did that).
 * Coming in, it ignores creative-mode slot writes to the masked slots (they could otherwise replace a real
 * item with what the client wrongly believes is there). Any error in the filter lets the packet through
 * unchanged: the worst case is a visible hand, never a lost packet.
 */
final class PacketHands implements HandView {
    static final String HANDLER = "blackmarket_hands";

    private final Logger log;
    private final Nms nms;
    private final Map<UUID, Filter> filters = new ConcurrentHashMap<>();
    private final AtomicLong rewritten = new AtomicLong();
    private final AtomicLong ignoredWrites = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private long hides;
    private long shows;
    private boolean warned;

    private PacketHands(Plugin plugin, Nms nms) {
        this.log = plugin.getLogger();
        this.nms = nms;
    }

    static HandView create(Plugin plugin) {
        try {
            Class.forName("io.netty.channel.ChannelDuplexHandler", false, PacketHands.class.getClassLoader());
            return new PacketHands(plugin, Nms.find());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return HandView.none("first-person hands stay as the client draws them: the server classes were not found ("
                    + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
        }
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String detail() {
        return "first-person arm and held items hidden from the seated player's own view (own client only; the player stays visible)";
    }

    @Override
    public String diagnostics() {
        return detail() + "; hidden now " + filters.size() + ", hides " + hides + ", shows " + shows + ", packets rewritten "
                + rewritten.get() + ", creative writes ignored " + ignoredWrites.get() + ", errors " + errors.get();
    }

    @Override
    public boolean hide(Player player) {
        if (!player.isOnline()) {
            return false;
        }
        try {
            Object handle = nms.handle.invoke(player);
            Channel channel = nms.channel(handle);
            if (channel == null || !channel.isOpen()) {
                return false;
            }
            Filter filter = filters.get(player.getUniqueId());
            ChannelHandler present = channel.pipeline().get(HANDLER);
            if (present instanceof Filter f && f.owner.equals(player.getUniqueId())) {
                filter = f;
            } else {
                if (present != null) {
                    channel.pipeline().remove(HANDLER);
                }
                filter = new Filter(player.getUniqueId(), player.getEntityId());
                ChannelPipeline pipeline = channel.pipeline();
                if (pipeline.get("packet_handler") != null) {
                    pipeline.addBefore("packet_handler", HANDLER, filter);
                } else {
                    pipeline.addLast(HANDLER, filter);
                }
            }
            filter.active = true;
            filters.put(player.getUniqueId(), filter);
            // the hand slots again, now as the client should draw them: placeholders and an empty off-hand
            Object conn = nms.listener.get(handle);
            for (int i = 0; i <= 8; i++) {
                nms.send.invoke(conn, nms.inventoryPacket(i, nms.placeholder));
            }
            nms.send.invoke(conn, nms.inventoryPacket(OFFHAND_INDEX, nms.empty));
            hides++;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            errors.incrementAndGet();
            warnOnce("could not hide the first-person hands of " + player.getName(), e);
            return false;
        }
    }

    @Override
    public void show(Player player) {
        Filter filter = filters.remove(player.getUniqueId());
        if (filter == null) {
            return;
        }
        filter.active = false;
        shows++;
        if (!player.isOnline()) {
            return;
        }
        try {
            Object handle = nms.handle.invoke(player);
            Object conn = nms.listener.get(handle);
            if (conn != null) {
                // the real flags and the real hand slots, unfiltered
                nms.send.invoke(conn, nms.flagsPacket(handle));
                Object inventory = nms.inventory.invoke(handle);
                for (int i = 0; i <= 8; i++) {
                    nms.send.invoke(conn, nms.inventoryPacket(i, nms.copy.invoke(nms.getItem.invoke(inventory, i))));
                }
                nms.send.invoke(conn, nms.inventoryPacket(OFFHAND_INDEX, nms.copy.invoke(nms.getItem.invoke(inventory, OFFHAND_INDEX))));
            }
            player.updateInventory();
            Channel channel = nms.channel(handle);
            if (channel != null && channel.isOpen()) {
                channel.eventLoop().execute(() -> {
                    if (!filter.active && channel.pipeline().get(HANDLER) == filter) {
                        try {
                            channel.pipeline().remove(filter);
                        } catch (RuntimeException ignored) {
                            // already gone
                        }
                    }
                });
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            errors.incrementAndGet();
            warnOnce("could not give " + player.getName() + " their first-person hands back", e);
        }
    }

    @Override
    public void forget(UUID player) {
        Filter f = filters.remove(player);
        if (f != null) {
            f.active = false;
        }
    }

    @Override
    public boolean hidden(UUID player) {
        return filters.containsKey(player);
    }

    @Override
    public Set<UUID> hiddenPlayers() {
        return Set.copyOf(filters.keySet());
    }

    private void warnOnce(String what, Throwable e) {
        if (!warned) {
            warned = true;
            log.log(Level.WARNING, "Auction view: " + what + "; the hands stay visible (further errors are only counted)", e);
        }
    }

    /** The filter in one player's connection. Rewrites only while {@link #active}. */
    final class Filter extends ChannelDuplexHandler {
        final UUID owner;
        final int entityId;
        volatile boolean active = true;
        /** Slot counts of the menus this player has open (container id -> size), from the full-content packets. */
        private final Map<Integer, Integer> menuSizes = new HashMap<>();

        Filter(UUID owner, int entityId) {
            this.owner = owner;
            this.entityId = entityId;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            Object out = msg;
            if (active) {
                try {
                    out = rewrite(msg);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    errors.incrementAndGet();
                    out = msg;
                }
            }
            super.write(ctx, out, promise);
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (active && msg != null && msg.getClass() == nms.creativeSlot) {
                try {
                    int slot = ((Number) nms.creativeSlotNum.invoke(msg)).intValue();
                    if (HandView.handSlot(INVENTORY_MENU, slot, -1)) {
                        ignoredWrites.incrementAndGet();
                        return;
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    errors.incrementAndGet();
                }
            }
            super.channelRead(ctx, msg);
        }

        private Object rewrite(Object msg) throws ReflectiveOperationException {
            if (msg == null) {
                return null;
            }
            Class<?> type = msg.getClass();
            if (type == nms.setContent) {
                return content(msg);
            }
            if (type == nms.setSlot) {
                int container = (int) nms.slotContainer.invoke(msg);
                int slot = (int) nms.slotIndex.invoke(msg);
                int size = container == INVENTORY_MENU ? 46 : menuSizes.getOrDefault(container, -1);
                Object replaced = masked(HandView.mask(container, slot, size), nms.slotItem.invoke(msg));
                if (replaced != null) {
                    rewritten.incrementAndGet();
                    return nms.setSlotCtor.newInstance(container, nms.slotState.invoke(msg), slot, replaced);
                }
                return msg;
            }
            if (type == nms.playerInventory) {
                int slot = (int) nms.invSlot.invoke(msg);
                Object replaced = masked(HandView.mask(slot), nms.invItem.invoke(msg));
                if (replaced != null) {
                    rewritten.incrementAndGet();
                    return nms.playerInventoryCtor.newInstance(slot, replaced);
                }
                return msg;
            }
            if (nms.bundle.isInstance(msg)) {
                List<Object> parts = new ArrayList<>();
                boolean changed = false;
                for (Object part : (Iterable<?>) nms.subPackets.invoke(msg)) {
                    Object r = rewrite(part);
                    changed |= r != part;
                    parts.add(r);
                }
                return changed ? nms.bundleCtor.newInstance(parts) : msg;
            }
            return msg;
        }

        private Object content(Object msg) throws ReflectiveOperationException {
            int container = (int) nms.contentContainer.invoke(msg);
            List<?> items = (List<?>) nms.contentItems.invoke(msg);
            int size = items.size();
            if (container != INVENTORY_MENU) {
                menuSizes.put(container, size);
                if (menuSizes.size() > 8) {
                    menuSizes.keySet().removeIf(k -> k != container);
                }
            }
            List<Object> out = null;
            for (int i = 0; i < size; i++) {
                Object replaced = masked(HandView.mask(container, i, size), items.get(i));
                if (replaced != null) {
                    if (out == null) {
                        out = new ArrayList<>(items);
                    }
                    out.set(i, replaced);
                }
            }
            if (out == null) {
                return msg;
            }
            rewritten.incrementAndGet();
            return nms.setContentCtor.newInstance(container, nms.contentState.invoke(msg), out, nms.contentCarried.invoke(msg));
        }

        /** What to send instead of {@code stack} in a slot with this mask, or null to send it unchanged. */
        private Object masked(HandView.Mask mask, Object stack) throws ReflectiveOperationException {
            return switch (mask) {
                case NONE -> null;
                case EMPTY -> isEmpty(stack) ? null : nms.empty;
                case PLACEHOLDER -> stack == nms.placeholder ? null : nms.placeholder;
            };
        }

        private boolean isEmpty(Object stack) throws ReflectiveOperationException {
            return stack == null || (boolean) nms.isEmpty.invoke(stack);
        }
    }

    /** The server classes, members and constructors used, looked up once. */
    static final class Nms {
        Method handle;
        Field listener;
        Field connection;
        Field channelField;
        Method send;
        Object flagsAccessor;
        int flagsId;
        Method entityDataGetter;
        Method dataGet;
        Method valueCreate;
        Class<?> entityData;
        Constructor<?> entityDataCtor;
        Method dataId;
        Method dataItems;
        Constructor<?> valueCtor;
        Method valueId;
        Method valueSerializer;
        Method valueValue;
        Class<?> setContent;
        Constructor<?> setContentCtor;
        Method contentContainer;
        Method contentState;
        Method contentItems;
        Method contentCarried;
        Class<?> setSlot;
        Constructor<?> setSlotCtor;
        Method slotContainer;
        Method slotState;
        Method slotIndex;
        Method slotItem;
        Class<?> playerInventory;
        Constructor<?> playerInventoryCtor;
        Method invSlot;
        Method invItem;
        Class<?> creativeSlot;
        Method creativeSlotNum;
        Class<?> bundle;
        Constructor<?> bundleCtor;
        Method subPackets;
        Object empty;
        Object placeholder;
        Method isEmpty;
        Method copy;
        Method inventory;
        Method getItem;

        static Nms find() throws ReflectiveOperationException {
            ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
            Nms n = new Nms();
            Class<?> craftEntity = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity", false, loader);
            Class<?> entity = Class.forName("net.minecraft.world.entity.Entity", false, loader);
            Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer", false, loader);
            Class<?> packet = Class.forName("net.minecraft.network.protocol.Packet", false, loader);
            Class<?> synched = Class.forName("net.minecraft.network.syncher.SynchedEntityData", false, loader);
            Class<?> accessor = Class.forName("net.minecraft.network.syncher.EntityDataAccessor", false, loader);
            Class<?> serializer = Class.forName("net.minecraft.network.syncher.EntityDataSerializer", false, loader);
            Class<?> value = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataValue", false, loader);
            Class<?> itemStack = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
            Class<?> connectionType = Class.forName("net.minecraft.network.Connection", false, loader);
            String game = "net.minecraft.network.protocol.game.";
            n.handle = craftEntity.getMethod("getHandle");
            n.listener = serverPlayer.getField("connection");
            n.connection = n.listener.getType().getField("connection");
            n.channelField = connectionType.getField("channel");
            n.send = n.listener.getType().getMethod("send", packet);
            Field flags = entity.getDeclaredField("DATA_SHARED_FLAGS_ID");
            flags.setAccessible(true);
            n.flagsAccessor = flags.get(null);
            n.flagsId = (int) accessor.getMethod("id").invoke(n.flagsAccessor);
            n.entityDataGetter = entity.getMethod("getEntityData");
            n.dataGet = synched.getMethod("get", accessor);
            n.valueCreate = value.getMethod("create", accessor, Object.class);
            n.entityData = Class.forName(game + "ClientboundSetEntityDataPacket", false, loader);
            n.entityDataCtor = n.entityData.getConstructor(int.class, List.class);
            n.dataId = n.entityData.getMethod("id");
            n.dataItems = n.entityData.getMethod("packedItems");
            n.valueCtor = value.getConstructor(int.class, serializer, Object.class);
            n.valueId = value.getMethod("id");
            n.valueSerializer = value.getMethod("serializer");
            n.valueValue = value.getMethod("value");
            n.setContent = Class.forName(game + "ClientboundContainerSetContentPacket", false, loader);
            n.setContentCtor = n.setContent.getConstructor(int.class, int.class, List.class, itemStack);
            n.contentContainer = n.setContent.getMethod("containerId");
            n.contentState = n.setContent.getMethod("stateId");
            n.contentItems = n.setContent.getMethod("items");
            n.contentCarried = n.setContent.getMethod("carriedItem");
            n.setSlot = Class.forName(game + "ClientboundContainerSetSlotPacket", false, loader);
            n.setSlotCtor = n.setSlot.getConstructor(int.class, int.class, int.class, itemStack);
            n.slotContainer = n.setSlot.getMethod("getContainerId");
            n.slotState = n.setSlot.getMethod("getStateId");
            n.slotIndex = n.setSlot.getMethod("getSlot");
            n.slotItem = n.setSlot.getMethod("getItem");
            n.playerInventory = Class.forName(game + "ClientboundSetPlayerInventoryPacket", false, loader);
            n.playerInventoryCtor = n.playerInventory.getConstructor(int.class, itemStack);
            n.invSlot = n.playerInventory.getMethod("slot");
            n.invItem = n.playerInventory.getMethod("contents");
            n.creativeSlot = Class.forName(game + "ServerboundSetCreativeModeSlotPacket", false, loader);
            n.creativeSlotNum = n.creativeSlot.getMethod("slotNum");
            n.bundle = Class.forName(game + "ClientboundBundlePacket", false, loader);
            n.bundleCtor = n.bundle.getConstructor(Iterable.class);
            n.subPackets = Class.forName("net.minecraft.network.protocol.BundlePacket", false, loader).getMethod("subPackets");
            n.empty = itemStack.getField("EMPTY").get(null);
            n.placeholder = Class.forName("org.bukkit.craftbukkit.inventory.CraftItemStack", false, loader)
                    .getMethod("asNMSCopy", ItemStack.class).invoke(null, placeholderItem());
            n.isEmpty = itemStack.getMethod("isEmpty");
            n.copy = itemStack.getMethod("copy");
            n.inventory = serverPlayer.getMethod("getInventory");
            n.getItem = n.inventory.getReturnType().getMethod("getItem", int.class);
            return n;
        }

        /**
         * Held, so the client draws no bare arm; drawn with the game's empty item model, so nothing shows in the
         * hand or the hotbar; no tooltip and no name.
         */
        static ItemStack placeholderItem() {
            ItemStack item = new ItemStack(Material.PAPER);
            item.editMeta(m -> {
                m.setItemModel(NamespacedKey.minecraft("air"));
                m.setHideTooltip(true);
                m.itemName(Component.empty());
                m.setMaxStackSize(1);
            });
            return item;
        }

        Channel channel(Object handle) throws ReflectiveOperationException {
            Object l = listener.get(handle);
            Object c = l == null ? null : connection.get(l);
            return c == null ? null : (Channel) channelField.get(c);
        }

        /** The player's current shared flags as a data packet for their own entity. */
        Object flagsPacket(Object handle) throws ReflectiveOperationException {
            Object data = entityDataGetter.invoke(handle);
            Object flags = dataGet.invoke(data, flagsAccessor);
            Object v = valueCreate.invoke(null, flagsAccessor, flags);
            int id = (int) handle.getClass().getMethod("getId").invoke(handle);
            return entityDataCtor.newInstance(id, List.of(v));
        }

        Object inventoryPacket(int slot, Object stack) throws ReflectiveOperationException {
            return playerInventoryCtor.newInstance(slot, stack);
        }
    }
}
