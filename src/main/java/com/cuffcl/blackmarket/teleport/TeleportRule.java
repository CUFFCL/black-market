package com.cuffcl.blackmarket.teleport;

/** The teleport decision, separated from Bukkit so it can be tested directly. */
public final class TeleportRule {
    private TeleportRule() {
    }

    public enum Decision { ALLOW, BLOCK_INTO, BLOCK_OUT_OF }

    /**
     * @param causeListed whether this kind of teleport is covered (commands and plugins by default; ender
     *                    pearls and portals are not)
     * @param bypass      staff permission
     * @param fromInside  the player is inside the protected radius now
     * @param toInside    the destination is inside the protected radius
     * @param returning   the player already reached the market on foot, or was taken out of the area by a
     *                    teleport (for example into a minigame) and is coming back
     */
    public static Decision decide(boolean enabled, boolean blockInto, boolean blockOutOf, boolean causeListed, boolean bypass,
                                  boolean fromInside, boolean toInside, boolean returning) {
        if (!enabled || !causeListed || bypass) {
            return Decision.ALLOW;
        }
        if (toInside && !fromInside) {
            return blockInto && !returning ? Decision.BLOCK_INTO : Decision.ALLOW;
        }
        if (fromInside && !toInside) {
            return blockOutOf ? Decision.BLOCK_OUT_OF : Decision.ALLOW;
        }
        return Decision.ALLOW;
    }
}
