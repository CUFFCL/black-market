package com.cuffcl.arcade.api.event;

import java.util.Map;
import java.util.UUID;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Test stand-in mirroring Arcade's ArcadeRewardActionEvent. */
public final class ArcadeRewardActionEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String action;
    private final Map<String, String> params;
    private final UUID playerId;
    private final String gameId;
    private final String matchId;
    private final int placement;
    private final boolean test;
    private boolean handled;

    public ArcadeRewardActionEvent(String action, Map<String, String> params, UUID playerId, String gameId, String matchId,
                                   int placement, boolean test) {
        this.action = action;
        this.params = Map.copyOf(params);
        this.playerId = playerId;
        this.gameId = gameId;
        this.matchId = matchId;
        this.placement = placement;
        this.test = test;
    }

    public String action() {
        return action;
    }

    public Map<String, String> params() {
        return params;
    }

    public UUID playerId() {
        return playerId;
    }

    public String gameId() {
        return gameId;
    }

    public String matchId() {
        return matchId;
    }

    public int placement() {
        return placement;
    }

    public boolean isTest() {
        return test;
    }

    public void handled() {
        this.handled = true;
    }

    public boolean isHandled() {
        return handled;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
