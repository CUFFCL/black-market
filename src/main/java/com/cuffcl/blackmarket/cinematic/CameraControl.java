package com.cuffcl.blackmarket.cinematic;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Moves a player's view WITHOUT changing their game mode, through a camera that exists only on that
 * player's own client.
 *
 * <p><b>Why this way (1.0.9).</b> Earlier versions moved one server-side item display for everybody. Three
 * things made that look rough, all confirmed in the 1.21 client and server code:
 * <ul>
 *   <li>the server sends an entity's new position before its new glide time, so every move used the
 *   previous move's timing: planned glides became cuts and planned cuts became glides that were cut off
 *   halfway;</li>
 *   <li>the client glides at one constant speed (no easing), and the server rounds an entity's rotation to
 *   1.4 degrees for small moves;</li>
 *   <li>the client's camera height eases between the old and the new view entity's eye height (1.62 blocks
 *   for a player, 0 for a display), so the view sank at the start and rose out of the chair at the end.</li>
 * </ul>
 * Now each viewer gets their own camera body, known only to their client and never created on the server:
 * an invisible mannequin (it has a player's eye height, so switching views moves nothing). The plugin
 * computes the eased path itself and sends the exact position and rotation (full precision) every tick;
 * the client smooths between ticks. At the end the player's head is turned to the camera's last direction
 * in the same packet bundle that gives the view back, so the hand-over is invisible.
 *
 * <p>Nothing is left behind by a crash or a disconnect: the server never had the camera, and a client that
 * reconnects starts with its own view. When the server classes are not found (another server software or a
 * future version), {@link #available()} is false and the introduction runs from the players' seats.
 */
public interface CameraControl {
    /** True when the view can be moved. */
    boolean available();

    /** What is used, or why the camera is not available. */
    String detail();

    /** Ticks the client's smoothing lags behind; poses are sent this far ahead. */
    default int lead() {
        return 0;
    }

    /** A viewer's camera. */
    record Handle(int entityId) {
    }

    /** Creates the viewer's camera at {@code pose} and switches their view to it. Null when it could not. */
    Handle open(Player viewer, Pose pose);

    /** Moves the viewer's camera (the client glides there within a few ticks). */
    boolean move(Player viewer, Handle camera, Pose pose);

    /**
     * Gives the viewer their own view back and removes the camera. With {@code look} the player's head is
     * first turned to that direction, so the view does not jump.
     */
    boolean close(Player viewer, Handle camera, Pose look);

    /** The real implementation (reflection), checked once. */
    static CameraControl packets() {
        return Reflective.create();
    }

    /** Never moves the view. */
    static CameraControl none(String why) {
        return new CameraControl() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public String detail() {
                return why;
            }

            @Override
            public Handle open(Player viewer, Pose pose) {
                return null;
            }

            @Override
            public boolean move(Player viewer, Handle camera, Pose pose) {
                return false;
            }

            @Override
            public boolean close(Player viewer, Handle camera, Pose look) {
                return false;
            }
        };
    }

    /** The server's own packet classes (Mojang names on Paper since 1.20.5), looked up once. */
    final class Reflective implements CameraControl {
        /** The client interpolates a living entity over 3 ticks. */
        private static final int SMOOTHING = 3;
        private final Method handle;
        private final Field listener;
        private final Method send;
        private final Constructor<?> addEntity;
        private final Object entityType;
        private final Object zero;
        private final Constructor<?> vec3;
        private final Constructor<?> pmr;
        private final Constructor<?> teleport;
        private final Constructor<?> entityData;
        private final Method dataCreate;
        private final Object flagsAccessor;
        private final Method cameraDecode;
        private final Object cameraCodec;
        private final Constructor<?> cameraOfEntity;
        private final Constructor<?> friendlyBuf;
        private final Method writeVarInt;
        private final Method nettyBuffer;
        private final Constructor<?> remove;
        private final Constructor<?> rotation;
        private final Constructor<?> bundle;
        private final String detail;

        private Reflective(Lookup l) {
            this.handle = l.handle;
            this.listener = l.listener;
            this.send = l.send;
            this.addEntity = l.addEntity;
            this.entityType = l.entityType;
            this.zero = l.zero;
            this.vec3 = l.vec3;
            this.pmr = l.pmr;
            this.teleport = l.teleport;
            this.entityData = l.entityData;
            this.dataCreate = l.dataCreate;
            this.flagsAccessor = l.flagsAccessor;
            this.cameraDecode = l.cameraDecode;
            this.cameraCodec = l.cameraCodec;
            this.cameraOfEntity = l.cameraOfEntity;
            this.friendlyBuf = l.friendlyBuf;
            this.writeVarInt = l.writeVarInt;
            this.nettyBuffer = l.nettyBuffer;
            this.remove = l.remove;
            this.rotation = l.rotation;
            this.bundle = l.bundle;
            this.detail = "packet camera (" + l.kind + " per viewer, client only; game mode unchanged)";
        }

        private static final class Lookup {
            Method handle;
            Field listener;
            Method send;
            Constructor<?> addEntity;
            Object entityType;
            String kind;
            Object zero;
            Constructor<?> vec3;
            Constructor<?> pmr;
            Constructor<?> teleport;
            Constructor<?> entityData;
            Method dataCreate;
            Object flagsAccessor;
            Method cameraDecode;
            Object cameraCodec;
            Constructor<?> cameraOfEntity;
            Constructor<?> friendlyBuf;
            Method writeVarInt;
            Method nettyBuffer;
            Constructor<?> remove;
            Constructor<?> rotation;
            Constructor<?> bundle;
        }

        static CameraControl create() {
            try {
                ClassLoader loader = Bukkit.getServer().getClass().getClassLoader();
                String game = "net.minecraft.network.protocol.game.";
                Class<?> entity = Class.forName("net.minecraft.world.entity.Entity", false, loader);
                Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer", false, loader);
                Class<?> packet = Class.forName("net.minecraft.network.protocol.Packet", false, loader);
                Class<?> type = Class.forName("net.minecraft.world.entity.EntityType", false, loader);
                Class<?> vec = Class.forName("net.minecraft.world.phys.Vec3", false, loader);
                Class<?> pmrClass = Class.forName("net.minecraft.world.entity.PositionMoveRotation", false, loader);
                Class<?> accessor = Class.forName("net.minecraft.network.syncher.EntityDataAccessor", false, loader);
                Class<?> value = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataValue", false, loader);
                Class<?> buf = Class.forName("net.minecraft.network.FriendlyByteBuf", false, loader);
                Class<?> byteBuf = Class.forName("io.netty.buffer.ByteBuf", false, loader);
                Lookup l = new Lookup();
                l.handle = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity", false, loader).getMethod("getHandle");
                l.listener = serverPlayer.getField("connection");
                l.send = l.listener.getType().getMethod("send", packet);
                l.addEntity = Class.forName(game + "ClientboundAddEntityPacket", false, loader).getConstructor(int.class, UUID.class, double.class,
                        double.class, double.class, float.class, float.class, type, int.class, vec, double.class);
                try {
                    // a mannequin has a player's eye height: switching between it and the player moves nothing
                    l.entityType = type.getField("MANNEQUIN").get(null);
                    l.kind = "invisible mannequin";
                } catch (NoSuchFieldException e) {
                    l.entityType = type.getField("ITEM_DISPLAY").get(null);
                    l.kind = "item display";
                }
                l.zero = vec.getField("ZERO").get(null);
                l.vec3 = vec.getConstructor(double.class, double.class, double.class);
                l.pmr = pmrClass.getConstructor(vec, vec, float.class, float.class);
                l.teleport = Class.forName(game + "ClientboundTeleportEntityPacket", false, loader).getConstructor(int.class, pmrClass, Set.class,
                        boolean.class);
                l.entityData = Class.forName(game + "ClientboundSetEntityDataPacket", false, loader).getConstructor(int.class, List.class);
                l.dataCreate = value.getMethod("create", accessor, Object.class);
                Field flags = entity.getDeclaredField("DATA_SHARED_FLAGS_ID");
                flags.setAccessible(true);
                l.flagsAccessor = flags.get(null);
                Class<?> setCamera = Class.forName(game + "ClientboundSetCameraPacket", false, loader);
                l.cameraOfEntity = setCamera.getConstructor(entity);
                l.cameraCodec = setCamera.getField("STREAM_CODEC").get(null);
                l.cameraDecode = Class.forName("net.minecraft.network.codec.StreamDecoder", false, loader).getMethod("decode", Object.class);
                l.friendlyBuf = buf.getConstructor(byteBuf);
                l.writeVarInt = buf.getMethod("writeVarInt", int.class);
                l.nettyBuffer = Class.forName("io.netty.buffer.Unpooled", false, loader).getMethod("buffer");
                l.remove = Class.forName(game + "ClientboundRemoveEntitiesPacket", false, loader).getConstructor(int[].class);
                l.rotation = Class.forName(game + "ClientboundPlayerRotationPacket", false, loader).getConstructor(float.class, boolean.class,
                        float.class, boolean.class);
                l.bundle = Class.forName(game + "ClientboundBundlePacket", false, loader).getConstructor(Iterable.class);
                Reflective r = new Reflective(l);
                // build every packet once so a mismatch shows at startup, not in front of an audience
                r.cameraPacket(1);
                r.teleportPacket(1, Pose.of(0, 64, 0, 0, 0));
                return r;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return none("the camera packets are not available on this server (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "); the introduction is shown from the seats");
            }
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String detail() {
            return detail;
        }

        @Override
        public int lead() {
            return SMOOTHING - 1;
        }

        @Override
        @SuppressWarnings("deprecation") // UnsafeValues#nextEntityId: the server's own entity id counter, so no id is ever shared
        public Handle open(Player viewer, Pose pose) {
            if (!viewer.isOnline()) {
                return null;
            }
            try {
                int id = Bukkit.getUnsafe().nextEntityId();
                List<Object> packets = new ArrayList<>();
                packets.add(addEntity.newInstance(id, UUID.randomUUID(), pose.x(), pose.y(), pose.z(), (float) pose.pitch(), (float) pose.yaw(),
                        entityType, 0, zero, pose.yaw()));
                packets.add(entityData.newInstance(id, List.of(dataCreate.invoke(null, flagsAccessor, (byte) 0x20))));
                // the spawn packet rounds the rotation: the exact pose right after it, before the view switches
                packets.add(teleportPacket(id, pose));
                packets.add(cameraPacket(id));
                send(viewer, bundle.newInstance(packets));
                return new Handle(id);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }

        @Override
        public boolean move(Player viewer, Handle camera, Pose pose) {
            if (camera == null || !viewer.isOnline()) {
                return false;
            }
            try {
                send(viewer, teleportPacket(camera.entityId(), pose));
                return true;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }

        @Override
        public boolean close(Player viewer, Handle camera, Pose look) {
            if (!viewer.isOnline()) {
                return false;
            }
            try {
                List<Object> packets = new ArrayList<>();
                if (look != null) {
                    packets.add(rotation.newInstance((float) Pose.wrap(look.yaw()), false, (float) look.pitch(), false));
                }
                packets.add(cameraOfEntity.newInstance(handle.invoke(viewer)));
                if (camera != null) {
                    packets.add(remove.newInstance((Object) new int[] {camera.entityId()}));
                }
                send(viewer, bundle.newInstance(packets));
                return true;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }

        private Object teleportPacket(int id, Pose p) throws ReflectiveOperationException {
            Object position = vec3.newInstance(p.x(), p.y(), p.z());
            return teleport.newInstance(id, pmr.newInstance(position, zero, (float) p.yaw(), (float) p.pitch()), Set.of(), false);
        }

        private Object cameraPacket(int id) throws ReflectiveOperationException {
            Object raw = nettyBuffer.invoke(null);
            Object b = friendlyBuf.newInstance(raw);
            writeVarInt.invoke(b, id);
            return cameraDecode.invoke(cameraCodec, b);
        }

        private void send(Player viewer, Object packet) throws ReflectiveOperationException {
            Object conn = listener.get(handle.invoke(viewer));
            if (conn != null) {
                send.invoke(conn, packet);
            }
        }
    }
}
