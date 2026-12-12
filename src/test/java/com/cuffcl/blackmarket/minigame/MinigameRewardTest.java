package com.cuffcl.blackmarket.minigame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.economy.DirtyMoneyService;
import com.cuffcl.blackmarket.minigame.MinigameRewardService.Kind;
import com.cuffcl.blackmarket.minigame.MinigameRewardService.Outcome;
import com.cuffcl.blackmarket.minigame.MinigameRewardService.Status;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MinigameRewardTest {
    private TestDb test;
    private TimeSource.Manual clock;
    private DirtyMoneyService money;
    private MinigameRewardService rewards;
    private YamlConfiguration yaml;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final List<String> heard = new ArrayList<>();

    @BeforeEach
    void setUp() {
        test = new TestDb();
        clock = new TimeSource.Manual(1_763_553_600_000L);
        money = new DirtyMoneyService(test.db, Runnable::run, clock);
        money.configure(1_000_000, 500);
        yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                MinigameRewardTest.class.getResourceAsStream("/rewards.yml"), StandardCharsets.UTF_8));
        rewards = service();
    }

    private MinigameRewardService service() {
        MinigameRewardService s = new MinigameRewardService(Logger.getLogger("test"), test.db, Runnable::run, clock, money);
        s.configure(yaml.getConfigurationSection("minigames"));
        s.listener((player, game, kind, placement, amount) -> heard.add(game + ":" + kind + ":" + amount));
        return s;
    }

    @AfterEach
    void tearDown() {
        test.close();
    }

    private Outcome reward(UUID player, String match, Kind kind, int place) {
        return rewards.reward(player, "arcade", match, "hexfall", kind, place).join();
    }

    @Test
    void participationVictoryAndPlacementsPayTheConfiguredAmounts() {
        assertEquals(5, reward(alice, "m1", Kind.PARTICIPATION, 0).amount());
        assertEquals(25, reward(alice, "m1", Kind.VICTORY, 1).amount());
        assertEquals(12, reward(bob, "m1", Kind.PLACEMENT, 2).amount());
        assertEquals(Status.NO_REWARD, reward(bob, "m2", Kind.PLACEMENT, 9).status(), "no amount configured for place 9");
        assertEquals(30, money.balance(alice).join());
        assertEquals(12, money.balance(bob).join());
        assertEquals(List.of("hexfall:PARTICIPATION:5", "hexfall:VICTORY:25", "hexfall:PLACEMENT:12"), heard);
    }

    @Test
    void perGameAmountsOverrideTheDefault() {
        yaml.set("minigames.games.hexfall.victory", 40);
        rewards.configure(yaml.getConfigurationSection("minigames"));
        assertEquals(40, rewards.amount("hexfall", Kind.VICTORY, 1));
        assertEquals(40, rewards.amount("HexFall", Kind.VICTORY, 1), "game ids ignore case");
        assertEquals(5, rewards.amount("hexfall", Kind.PARTICIPATION, 0), "not overridden: the default applies");
        assertEquals(25, rewards.amount("pulse", Kind.VICTORY, 1));
    }

    @Test
    void theSameMatchNeverPaysTheSamePlayerTwice() {
        assertEquals(Status.REWARDED, reward(alice, "match-77", Kind.VICTORY, 1).status());
        for (int i = 0; i < 10; i++) {
            assertEquals(Status.DUPLICATE, reward(alice, "match-77", Kind.VICTORY, 1).status());
        }
        assertEquals(25, money.balance(alice).join());
        assertEquals(10, rewards.duplicateCount());
        // other players, other kinds and other matches are separate
        assertEquals(Status.REWARDED, reward(bob, "match-77", Kind.VICTORY, 1).status());
        assertEquals(Status.REWARDED, reward(alice, "match-77", Kind.PARTICIPATION, 0).status());
        assertEquals(Status.REWARDED, reward(alice, "match-78", Kind.VICTORY, 1).status());
        // a different reporting system has its own id space
        assertEquals(Status.REWARDED, rewards.reward(alice, "skript", "match-77", "hexfall", Kind.VICTORY, 1).join().status());
    }

    @Test
    void duplicatesAreRefusedAfterARestartToo() {
        assertEquals(Status.REWARDED, reward(alice, "m1", Kind.VICTORY, 1).status());
        test.reopen();
        money = new DirtyMoneyService(test.db, Runnable::run, clock);
        money.configure(1_000_000, 500);
        rewards = service();
        assertEquals(Status.DUPLICATE, reward(alice, "m1", Kind.VICTORY, 1).status());
        assertEquals(25, money.balance(alice).join());
    }

    @Test
    void aBurstOfIdenticalReportsPaysOnce() {
        List<CompletableFuture<Outcome>> all = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            all.add(rewards.reward(alice, "arcade", "burst", "hexfall", Kind.VICTORY, 1));
        }
        long paid = all.stream().map(CompletableFuture::join).filter(o -> o.status() == Status.REWARDED).count();
        assertEquals(1, paid);
        assertEquals(25, money.balance(alice).join());
    }

    @Test
    void theDailyMinigameLimitStopsFarming() {
        // default: 200 per day from minigames
        long total = 0;
        int capped = 0;
        for (int i = 0; i < 20; i++) {
            Outcome o = reward(alice, "day1-" + i, Kind.VICTORY, 1);
            total += o.amount();
            if (o.status() == Status.CAPPED) {
                capped++;
            }
        }
        assertEquals(200, total);
        assertEquals(12, capped);
        assertEquals(200, money.balance(alice).join());
        // a capped match is closed as well: it cannot be reported again tomorrow
        clock.advance(24 * 3600_000L);
        assertEquals(Status.DUPLICATE, reward(alice, "day1-19", Kind.VICTORY, 1).status());
        assertEquals(25, reward(alice, "day2-0", Kind.VICTORY, 1).amount());
        assertTrue(heard.contains("hexfall:VICTORY:0"), "a capped but valid result still counts for quests");
    }

    @Test
    void cooldownSpacesRewardsOfTheSameKind() {
        yaml.set("minigames.cooldown-seconds", 60);
        rewards.configure(yaml.getConfigurationSection("minigames"));
        assertEquals(Status.REWARDED, reward(alice, "a", Kind.PARTICIPATION, 0).status());
        assertEquals(Status.COOLDOWN, reward(alice, "b", Kind.PARTICIPATION, 0).status());
        assertEquals(Status.REWARDED, reward(alice, "b", Kind.VICTORY, 1).status(), "another kind has its own pause");
        clock.advance(61_000);
        assertEquals(Status.REWARDED, reward(alice, "b", Kind.PARTICIPATION, 0).status(), "a refused match can be rewarded later");
    }

    @Test
    void invalidInputIsRejectedBeforeTheDatabase() {
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "", "hexfall", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "x".repeat(65), "hexfall", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "id with spaces", "hexfall", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "id'; DROP TABLE balances;--", "hexfall", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "ok", "bad game!", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "bad source", "ok", "hexfall", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(null, "arcade", "ok", "hexfall", Kind.VICTORY, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "ok", "hexfall", Kind.PLACEMENT, 1).join().status());
        assertEquals(Status.INVALID, rewards.reward(alice, "arcade", "ok", "hexfall", Kind.PLACEMENT, 500).join().status());
        assertEquals(0, money.balance(alice).join());
    }

    @Test
    void rewardsCanBeSwitchedOff() {
        yaml.set("minigames.enabled", false);
        rewards.configure(yaml.getConfigurationSection("minigames"));
        assertEquals(Status.DISABLED, reward(alice, "m", Kind.VICTORY, 1).status());
        assertEquals(0, money.balance(alice).join());
    }

    @Test
    void fixedRewardsByKeyPayOnce() {
        assertEquals(Status.REWARDED, rewards.rewardOnce(alice, "arcade-action:m1:x", 80, "studio").join().status());
        assertEquals(Status.DUPLICATE, rewards.rewardOnce(alice, "arcade-action:m1:x", 80, "studio").join().status());
        assertEquals(Status.INVALID, rewards.rewardOnce(alice, "k", 0, "studio").join().status());
        assertEquals(Status.INVALID, rewards.rewardOnce(alice, "k", 5_000_000, "studio").join().status());
        assertEquals(80, money.balance(alice).join());
    }
}
