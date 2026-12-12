package com.cuffcl.blackmarket.npc;

import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The NPCs of the auction room (auctioneer, photographers, guards, guests, an assistant). Two
 * implementations: FancyNpcs NPCs with skins, or built-in mannequins when FancyNpcs is missing. NPCs
 * are created when an auction opens and removed when it ends; they never move and run no AI. Every
 * method is called on the main thread.
 */
public interface AuctionCast {
    String kind();

    /** Creates one NPC. {@code id} is unique within the room ("auctioneer", "photographer-1"...). */
    void spawn(String id, Location at, String name, String skin, ItemStack mainHand, Consumer<Player> onClick);

    /** Turns an NPC (head and body) towards a position. */
    void look(String id, Location target);

    /** One arm swing: the auctioneer's gesture, a photographer raising the camera. */
    void swing(String id);

    /** Crouches (a short bow when followed by standing up) or stands up again. Optional. */
    default void crouch(String id, boolean down) {
    }

    /** Where an NPC stands, or null. */
    Location where(String id);

    int count();

    void removeAll();
}
