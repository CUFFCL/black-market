package com.cuffcl.blackmarket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.permissions.PermissionDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/** 1.0.8: /dirtymoney pay on the whole plugin (commands, messages, limits, offline notices, restarts). */
class TransferPluginTest {
    private static final long START = 1_800_000_000_000L;

    private ServerMock server;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    private void settle() {
        for (int i = 0; i < 6; i++) {
            plugin.database().drain();
            server.getScheduler().performOneTick();
        }
    }

    private static String text(PlayerMock p) {
        StringBuilder sb = new StringBuilder();
        Component c;
        while ((c = p.nextComponentMessage()) != null) {
            sb.append(Text.plain(c)).append('\n');
        }
        return sb.toString();
    }

    private PlayerMock player(String name, long balance) {
        PlayerMock p = server.addPlayer(name);
        settle();
        if (balance > 0) {
            plugin.money().give(p.getUniqueId(), balance, TxType.ADMIN_GIVE, "admin", null, "test");
        }
        settle();
        text(p);
        return p;
    }

    private long balance(UUID id) {
        return plugin.database().sync(c -> EconomyStore.balance(c, id));
    }

    private String pay(PlayerMock p, String args) {
        p.performCommand("dm pay " + args);
        settle();
        return text(p);
    }

    @Test
    void anOnlinePaymentShowsBothPlayersTheBrandedMessages() {
        PlayerMock alex = player("Alex", 1750);
        PlayerMock steve = player("Steve", 0);
        String sender = pay(alex, "Steve 500");
        assertTrue(sender.contains("DIRTY MONEY") && sender.contains("TRANSFER"), sender);
        assertTrue(sender.contains("You sent 500 Dirty Money to Steve."), sender);
        assertTrue(sender.contains("New balance: 1,250"), sender);
        String receiver = text(steve);
        assertTrue(receiver.contains("Alex sent you 500 Dirty Money!"), receiver);
        assertEquals(1250, balance(alex.getUniqueId()));
        assertEquals(500, balance(steve.getUniqueId()));
        // /dm and /dirtymoney are the same command; history shows both sides
        alex.performCommand("dirtymoney history");
        settle();
        assertTrue(text(alex).contains("player transfer out (to Steve #"));
        steve.performCommand("dm history");
        settle();
        assertTrue(text(steve).contains("player transfer in (from Alex #"));
    }

    @Test
    void everyBadInputIsRefusedAndNothingMoves() {
        PlayerMock alex = player("Alex", 1000);
        player("Steve", 0);
        assertTrue(pay(alex, "Steve").contains("Usage"));
        for (String bad : List.of("0", "-5", "1.5", "1e3", "abc", "99999999999", "+5", "5,0")) {
            String out = pay(alex, "Steve " + bad);
            assertTrue(out.contains("whole number above 0"), bad + ": " + out);
        }
        assertTrue(pay(alex, "Alex 10").contains("cannot send Dirty Money to yourself"));
        assertTrue(pay(alex, "alex 10").contains("cannot send Dirty Money to yourself"), "any capitalisation");
        assertTrue(pay(alex, "Nobody 10").contains("No player called Nobody is known"));
        assertTrue(pay(alex, "Steve 1001").contains("You only have 1,000 Dirty Money"));
        assertEquals(1000, balance(alex.getUniqueId()));
        assertTrue(pay(alex, "Steve 100001").contains("largest transfer is 100,000"), "the default maximum per transfer");
    }

    @Test
    void theCooldownAndTheDailyLimitApplyAndCanBeConfigured() {
        PlayerMock alex = player("Alex", 5000);
        player("Steve", 0);
        assertTrue(pay(alex, "Steve 10").contains("You sent"));
        assertTrue(pay(alex, "Steve 10").contains("before your next transfer"), "default cooldown of 10 seconds");
        clock.advance(10_000);
        assertTrue(pay(alex, "Steve 10").contains("You sent"));
        plugin.setConfig("config.yml", "economy.transfers.cooldown-seconds", 0);
        plugin.setConfig("config.yml", "economy.transfers.daily-limit", 100);
        plugin.setConfig("config.yml", "economy.transfers.min-amount", 5);
        assertTrue(pay(alex, "Steve 4").contains("smallest transfer is 5"));
        assertTrue(pay(alex, "Steve 70").contains("You sent"));
        assertTrue(pay(alex, "Steve 20").contains("10 left today"), "20 + 70 + 10 + 10 > 100");
        assertEquals(5000 - 90, balance(alex.getUniqueId()));
        plugin.setConfig("config.yml", "economy.transfers.enabled", false);
        assertTrue(pay(alex, "Steve 5").contains("switched off"));
    }

    @Test
    void theRecipientsMaximumBalanceIsRespected() {
        plugin.setConfig("config.yml", "economy.max-balance", 2000);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm admin reload"));
        settle();
        PlayerMock alex = player("Alex", 1500);
        PlayerMock steve = player("Steve", 1900);
        assertTrue(pay(alex, "Steve 101").contains("Steve cannot hold that much Dirty Money"));
        assertEquals(1500, balance(alex.getUniqueId()));
        assertEquals(1900, balance(steve.getUniqueId()));
    }

    @Test
    void anOfflineRecipientGetsTheMoneyAndIsToldOnceOnTheirNextJoinEvenAfterARestart() {
        PlayerMock alex = player("Alex", 1000);
        PlayerMock steve = player("Steve", 0);
        UUID steveId = steve.getUniqueId();
        steve.disconnect();
        settle();
        assertTrue(pay(alex, "steve 300").contains("You sent 300 Dirty Money to Steve."), "found by the stored name, any case");
        assertEquals(300, balance(steveId));
        // a restart in between
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        server.getScheduler().performTicks(21);
        settle();
        steve.reconnect();
        settle();
        server.getScheduler().performTicks(61);
        settle();
        String told = text(steve);
        assertTrue(told.contains("while you were away") && told.contains("Alex sent you 300 Dirty Money!"), told);
        steve.disconnect();
        settle();
        steve.reconnect();
        server.getScheduler().performTicks(61);
        settle();
        assertFalse(text(steve).contains("sent you"), "not told twice");
    }

    @Test
    void aPlayerTheServerNeverSawCannotBePaid() {
        PlayerMock alex = player("Alex", 1000);
        assertTrue(pay(alex, "NeverJoined 10").contains("No player called NeverJoined is known"));
        assertTrue(pay(alex, "bad;name 10").contains("is known"));
        assertEquals(1000, balance(alex.getUniqueId()));
    }

    @Test
    void permissionHelpAndTabCompletion() {
        assertEquals(PermissionDefault.TRUE, server.getPluginManager().getPermission("blackmarket.money.pay").getDefault(),
                "ordinary players may pay");
        PlayerMock alex = player("Alex", 100);
        player("Steve", 0);
        List<String> first = new ArrayList<>(server.getCommandTabComplete(alex, "dm "));
        assertTrue(first.contains("pay") && first.contains("help") && !first.contains("admin"), first.toString());
        List<String> names = new ArrayList<>(server.getCommandTabComplete(alex, "dm pay "));
        assertTrue(names.contains("Steve") && !names.contains("Alex"), names.toString());
        alex.performCommand("dm help");
        settle();
        String help = text(alex);
        assertTrue(help.contains("/dirtymoney pay <player> <amount>") && help.contains("/dirtymoney history"), help);
        alex.performCommand("bm help");
        settle();
        assertTrue(text(alex).contains("/dirtymoney pay"));
        alex.addAttachment(plugin, "blackmarket.money.pay", false);
        assertTrue(pay(alex, "Steve 10").contains("not allowed"));
        assertFalse(new ArrayList<>(server.getCommandTabComplete(alex, "dm ")).contains("pay"));
        // the console cannot pay
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "dm pay Steve 10"));
        assertEquals(100, balance(alex.getUniqueId()));
    }

    @Test
    void staffCommandsAreUnchanged() {
        PlayerMock steve = player("Steve", 0);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "dm admin give Steve 250"));
        settle();
        assertEquals(250, balance(steve.getUniqueId()));
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "dm admin remove Steve 50"));
        settle();
        assertEquals(200, balance(steve.getUniqueId()));
    }
}
