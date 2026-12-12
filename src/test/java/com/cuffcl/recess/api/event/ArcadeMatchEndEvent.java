package com.cuffcl.arcade.api.event;

import com.cuffcl.arcade.api.SessionView;
import java.util.List;
import java.util.UUID;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** Test stand-in mirroring Arcade's ArcadeMatchEndEvent (session(), ranking(), outcome()). */
public final class ArcadeMatchEndEvent extends Event {
    public enum Outcome { COMPLETED, CANCELLED, ERROR }

    private static final HandlerList HANDLERS = new HandlerList();
    private final SessionView session;
    private final List<UUID> ranking;
    private final Outcome outcome;

    public ArcadeMatchEndEvent(SessionView session, List<UUID> ranking, Outcome outcome) {
        this.session = session;
        this.ranking = List.copyOf(ranking);
        this.outcome = outcome;
    }

    public SessionView session() {
        return session;
    }

    public List<UUID> ranking() {
        return ranking;
    }

    public Outcome outcome() {
        return outcome;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
