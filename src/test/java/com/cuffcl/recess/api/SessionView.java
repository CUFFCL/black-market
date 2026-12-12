package com.cuffcl.arcade.api;

import java.util.Set;
import java.util.UUID;

/**
 * Test stand-in with the same name and methods as Arcade's public SessionView, so the bridge's
 * lookup by name can be tested without the Arcade jar. The real jar is used on the Paper test server.
 */
public interface SessionView {
    String id();

    String gameId();

    Set<UUID> participants();

    long elapsedSeconds();

    boolean isTestSession();
}
