package com.cuffcl.blackmarket.integration;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Optional link to the normal server economy through Vault. Nothing in the Black Market touches Vault
 * money unless staff enable the exchange in integrations.yml; then players can buy Dirty Money with
 * server money. Only loaded when Vault is installed.
 */
public final class VaultExchange implements MoneyBridge {
    private Economy economy;

    @Override
    public boolean available() {
        if (economy == null) {
            RegisteredServiceProvider<Economy> provider = Bukkit.getServicesManager().getRegistration(Economy.class);
            economy = provider == null ? null : provider.getProvider();
        }
        return economy != null;
    }

    @Override
    public String describe() {
        return available() ? "economy provider '" + economy.getName() + "'" : "no economy provider registered";
    }

    @Override
    public boolean has(OfflinePlayer player, double amount) {
        return available() && economy.has(player, amount);
    }

    @Override
    public boolean withdraw(OfflinePlayer player, double amount) {
        if (!available() || amount <= 0) {
            return false;
        }
        EconomyResponse response = economy.withdrawPlayer(player, amount);
        return response != null && response.transactionSuccess();
    }

    @Override
    public boolean refund(OfflinePlayer player, double amount) {
        if (!available() || amount <= 0) {
            return false;
        }
        EconomyResponse response = economy.depositPlayer(player, amount);
        return response != null && response.transactionSuccess();
    }

    @Override
    public String format(double amount) {
        return available() ? economy.format(amount) : Double.toString(amount);
    }
}
