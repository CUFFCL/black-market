package com.cuffcl.blackmarket.cinematic;

import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * A clean first-person view at the auction: the player's own arm and the items in their hands are not
 * drawn on their screen while they are a participant (seated, during the introduction, the reveal and the
 * bidding) or run the staff test. The player stays fully visible: to everybody else, to themselves in
 * third person, and in every camera shot.
 *
 * <p><b>Why this is needed.</b> The vanilla client draws the local player's hands in every first-person
 * view, whatever entity the camera follows; it only leaves them out in spectator mode, with the GUI hidden
 * (F1) or when the camera entity sleeps. The camera packet therefore never hides the arm, and the arm's
 * sway follows the mouse while the view stays on the camera.
 *
 * <p><b>How (1.0.9).</b> The client draws the bare arm only when the main hand is empty, and draws a held
 * item with that item's model (checked in the 1.21 client). So the hotbar slots are sent to the player's own
 * client as a placeholder item whose model is the game's empty model ({@code item_model: minecraft:air},
 * no tooltip): something is "held", so no arm, and it has nothing to draw, so no item. The off-hand is sent
 * as empty (an empty off-hand draws nothing). 1.0.8 marked the player's own entity invisible instead; that
 * also hid them from themselves in third person and is no longer done.
 *
 * <p>Only what this one player's own client is told about their own slots changes. Nothing on the server
 * changes: the inventory, the held slot, the game mode, the seat and the camera stay exactly as they are,
 * and other players see the real held item. Creative-mode slot writes from the client for the masked slots
 * are ignored while hidden, so a placeholder can never replace a real item. When the view is given back,
 * the real slots (and the real entity flags, for clients that still had 1.0.8's) are sent again.
 *
 * <p>When the server's classes are not found (another server software or version), {@link #available()}
 * is false and nothing changes.
 */
public interface HandView {
    /** The vanilla "invisible" bit of the shared entity flags (1.0.8 set it; 1.0.9 only clears it). */
    int INVISIBLE_FLAG = 0x20;
    /** Player inventory index of the off-hand (the hotbar is 0-8). */
    int OFFHAND_INDEX = 40;
    /** The player's own inventory menu: hotbar slots 36-44 and the off-hand 45. */
    int INVENTORY_MENU = 0;

    /** What the player's own client is shown in a masked slot. */
    enum Mask { NONE, PLACEHOLDER, EMPTY }

    boolean available();

    /** What is used, or why nothing is. */
    String detail();

    /** Hides the player's own arm and held items from their own view. True when it was applied. */
    boolean hide(Player player);

    /** Gives the player their normal view of their hands back. Safe for anybody, hidden or not. */
    void show(Player player);

    /** Forgets a player who is gone (no packets are sent). */
    void forget(UUID player);

    boolean hidden(UUID player);

    /** Who currently has their hands hidden. */
    Set<UUID> hiddenPlayers();

    /** Counters for /blackmarket diagnostics. */
    default String diagnostics() {
        return detail();
    }

    /** The real implementation (server classes by reflection, a filter in the player's connection). */
    static HandView packets(Plugin plugin) {
        try {
            // the connection filter needs netty (every Paper server has it); checked before its class is loaded
            Class.forName("io.netty.channel.ChannelDuplexHandler", false, HandView.class.getClassLoader());
            return PacketHands.create(plugin);
        } catch (ClassNotFoundException | LinkageError e) {
            return none("first-person hands stay as the client draws them: the server classes were not found (" + e + ")");
        }
    }

    /** Never changes anything. */
    static HandView none(String why) {
        return new HandView() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public String detail() {
                return why;
            }

            @Override
            public boolean hide(Player player) {
                return false;
            }

            @Override
            public void show(Player player) {
            }

            @Override
            public void forget(UUID player) {
            }

            @Override
            public boolean hidden(UUID player) {
                return false;
            }

            @Override
            public Set<UUID> hiddenPlayers() {
                return Set.of();
            }
        };
    }

    // ------------------------------------------------------------ the rules (pure, unit tested)

    /** Whether a player-inventory index is drawn in a hand (hotbar 0-8, off-hand 40). */
    static boolean handIndex(int index) {
        return mask(index) != Mask.NONE;
    }

    /** What a player-inventory index shows while hidden: the hotbar a placeholder, the off-hand nothing. */
    static Mask mask(int index) {
        if (index >= 0 && index <= 8) {
            return Mask.PLACEHOLDER;
        }
        return index == OFFHAND_INDEX ? Mask.EMPTY : Mask.NONE;
    }

    /** Whether a slot of a menu holds something drawn in a hand (see {@link #mask(int, int, int)}). */
    static boolean handSlot(int containerId, int slot, int menuSize) {
        return mask(containerId, slot, menuSize) != Mask.NONE;
    }

    /**
     * What a slot of a menu shows while hidden. The player's own inventory menu (id 0) has the hotbar at
     * 36-44 and the off-hand at 45; every other vanilla menu with the player's inventory ends with the 9
     * hotbar slots. {@code menuSize} is the menu's slot count (unknown: -1).
     */
    static Mask mask(int containerId, int slot, int menuSize) {
        if (containerId == INVENTORY_MENU) {
            if (slot >= 36 && slot <= 44) {
                return Mask.PLACEHOLDER;
            }
            return slot == 45 ? Mask.EMPTY : Mask.NONE;
        }
        if (containerId < 0 || menuSize < 9 + 1) {
            return Mask.NONE;
        }
        return slot >= menuSize - 9 && slot < menuSize ? Mask.PLACEHOLDER : Mask.NONE;
    }
}
