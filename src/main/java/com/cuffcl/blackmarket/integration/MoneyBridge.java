package com.cuffcl.blackmarket.integration;

import org.bukkit.OfflinePlayer;

/** The server's normal economy, as far as the optional exchange needs it. */
public interface MoneyBridge {

    boolean available();

    String describe();

    boolean has(OfflinePlayer player, double amount);

    boolean withdraw(OfflinePlayer player, double amount);

    boolean refund(OfflinePlayer player, double amount);

    String format(double amount);
}
