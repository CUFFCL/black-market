package com.cuffcl.blackmarket.quest;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.economy.DirtyMoneyService;
import com.cuffcl.blackmarket.quest.QuestDefinition.Period;
import com.cuffcl.blackmarket.quest.QuestDefinition.Type;
import com.cuffcl.blackmarket.quest.QuestService.View;
import com.cuffcl.blackmarket.quest.QuestStore.Claim;
import com.cuffcl.blackmarket.quest.QuestStore.ClaimStatus;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestTest {
    private TestDb test;
    private TimeSource.Manual clock;
    private DirtyMoneyService money;
    private QuestService quests;
    private final UUID player = UUID.randomUUID();
    private final List<String> completed = new ArrayList<>();

    private static QuestDefinition quest(String id, Type type, int amount, long reward, Period period, String... targets) {
        return new QuestDefinition(id, id, "", type, Set.of(targets), amount, reward, period, Material.PAPER, "", true, 0);
    }

    @BeforeEach
    void setUp() {
        test = new TestDb();
        // a Wednesday noon, UTC
        clock = new TimeSource.Manual(1_763_553_600_000L);
        clock.zone(ZoneId.of("UTC"));
        money = new DirtyMoneyService(test.db, Runnable::run, clock);
        money.configure(1_000_000, 500);
        quests = service();
    }

    private QuestService service() {
        QuestService s = new QuestService(Logger.getLogger("test"), test.db, Runnable::run, clock, money);
        s.onComplete((p, q) -> completed.add(q.id()));
        s.configure(List.of(quest("miner", Type.MINE, 5, 30, Period.DAILY, "IRON_ORE", "COAL_ORE"),
                quest("hunter", Type.KILL, 3, 20, Period.DAILY), quest("weekly", Type.MINE, 10, 100, Period.WEEKLY, "DIAMOND_ORE")), 0, 0,
                false);
        return s;
    }

    @AfterEach
    void tearDown() {
        test.close();
    }

    private View view(String id, Period period) {
        return quests.views(player, period, q -> true).stream().filter(v -> v.quest().id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void progressCountsOnlyMatchingTargetsAndStopsAtTheGoal() {
        quests.load(player).join();
        quests.progress(player, Type.MINE, "IRON_ORE", 2, q -> true);
        quests.progress(player, Type.MINE, "STONE", 50, q -> true);
        quests.progress(player, Type.KILL, "ZOMBIE", 1, q -> true);
        assertEquals(2, view("miner", Period.DAILY).progress());
        assertEquals(1, view("hunter", Period.DAILY).progress(), "a quest without targets accepts anything");
        assertFalse(view("miner", Period.DAILY).completed());
        quests.progress(player, Type.MINE, "coal_ore", 99, q -> true);
        View done = view("miner", Period.DAILY);
        assertEquals(5, done.progress(), "progress never passes the goal");
        assertTrue(done.completed());
        assertEquals(List.of("miner"), completed);
        quests.progress(player, Type.MINE, "IRON_ORE", 5, q -> true);
        assertEquals(List.of("miner"), completed, "completion is announced once");
        assertEquals(1, quests.completedCount(player));
        assertEquals(1, quests.claimableCount(player));
    }

    @Test
    void nothingIsCountedBeforeThePlayerIsLoadedOrWithoutPermission() {
        quests.progress(player, Type.MINE, "IRON_ORE", 5, q -> true);
        quests.load(player).join();
        assertEquals(0, view("miner", Period.DAILY).progress());
        quests.progress(player, Type.MINE, "IRON_ORE", 5, q -> false);
        assertEquals(0, view("miner", Period.DAILY).progress(), "permission refused");
        quests.progress(player, Type.MINE, "IRON_ORE", -3, q -> true);
        quests.progress(player, Type.MINE, "IRON_ORE", 0, q -> true);
        assertEquals(0, view("miner", Period.DAILY).progress());
    }

    @Test
    void aRewardCanBeClaimedExactlyOnce() {
        quests.load(player).join();
        assertEquals(ClaimStatus.NOT_COMPLETED, quests.claim(player, "miner").join().status());
        quests.progress(player, Type.MINE, "IRON_ORE", 5, q -> true);
        Claim first = quests.claim(player, "miner").join();
        assertEquals(ClaimStatus.OK, first.status());
        assertEquals(30, first.money().applied());
        for (int i = 0; i < 5; i++) {
            assertEquals(ClaimStatus.ALREADY_CLAIMED, quests.claim(player, "miner").join().status());
        }
        assertEquals(30, money.balance(player).join());
        assertEquals(0, quests.claimableCount(player));
        assertEquals(ClaimStatus.NOT_COMPLETED, quests.claim(player, "no_such_quest").join().status());
    }

    @Test
    void claimingTwiceAtTheSameMomentPaysOnce() {
        quests.load(player).join();
        quests.progress(player, Type.KILL, "ZOMBIE", 3, q -> true);
        // bypass the in-memory guard: two database claims for the same quest and period
        String day = clock.dayKey();
        List<CompletableFuture<Claim>> claims = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            claims.add(test.db.submit(c -> QuestStore.claim(c, player, "hunter", day, 20, clock.now(), 1_000_000, day, 0)));
        }
        long paid = claims.stream().map(CompletableFuture::join).filter(c -> c.status() == ClaimStatus.OK).count();
        assertEquals(1, paid);
        assertEquals(20, money.balance(player).join());
    }

    @Test
    void progressAndClaimsSurviveARestart() {
        quests.load(player).join();
        quests.progress(player, Type.MINE, "IRON_ORE", 3, q -> true);
        quests.progress(player, Type.KILL, "ZOMBIE", 3, q -> true);
        quests.claim(player, "hunter").join();
        quests.unload(player);
        test.db.drain();
        test.reopen();
        money = new DirtyMoneyService(test.db, Runnable::run, clock);
        money.configure(1_000_000, 500);
        quests = service();
        quests.load(player).join();
        assertEquals(3, view("miner", Period.DAILY).progress());
        assertTrue(view("hunter", Period.DAILY).claimed());
        assertEquals(ClaimStatus.ALREADY_CLAIMED, quests.claim(player, "hunter").join().status(), "no second reward after a restart");
        assertEquals(20, money.balance(player).join());
    }

    @Test
    void dailyQuestsResetAtMidnightAndWeeklyOnesOnMonday() {
        quests.load(player).join();
        quests.progress(player, Type.MINE, "IRON_ORE", 5, q -> true);
        quests.progress(player, Type.MINE, "DIAMOND_ORE", 4, q -> true);
        assertEquals(12 * 3600_000L, clock.millisUntilNextDay());
        clock.advance(12 * 3600_000L + 1000);
        quests.tick();
        assertEquals(0, view("miner", Period.DAILY).progress(), "a new day starts from zero");
        assertFalse(view("miner", Period.DAILY).completed());
        assertEquals(4, view("weekly", Period.WEEKLY).progress(), "weekly progress stays through the week");
        // yesterday's finished quest cannot be claimed today
        assertEquals(ClaimStatus.NOT_COMPLETED, quests.claim(player, "miner").join().status());
        quests.progress(player, Type.MINE, "IRON_ORE", 5, q -> true);
        assertEquals(ClaimStatus.OK, quests.claim(player, "miner").join().status(), "the quest can be done again the next day");
        clock.advance(5 * 24 * 3600_000L);
        quests.tick();
        assertEquals(0, view("weekly", Period.WEEKLY).progress(), "a new week starts from zero");
    }

    @Test
    void periodKeysFollowTheConfiguredTimeZone() {
        TimeSource.Manual t = new TimeSource.Manual(1_763_596_800_000L);
        t.zone(ZoneId.of("UTC"));
        assertEquals("D2025-11-20", t.dayKey());
        t.zone(ZoneId.of("Pacific/Auckland"));
        assertEquals("D2025-11-20", t.dayKey().substring(0, 11));
        t.zone(ZoneId.of("America/Los_Angeles"));
        assertEquals("D2025-11-19", t.dayKey(), "still the evening before on the US west coast");
        assertEquals("W2025-47", t.weekKey());
    }

    @Test
    void rateLimitSlowsAutomatedFarming() {
        quests.configure(List.of(new QuestDefinition("fish", "fish", "", Type.FISH, Set.of(), 100, 10, Period.DAILY, Material.PAPER, "",
                true, 6)), 0, 0, false);
        quests.load(player).join();
        for (int i = 0; i < 50; i++) {
            quests.progress(player, Type.FISH, "COD", 1, q -> true);
        }
        assertEquals(6, view("fish", Period.DAILY).progress(), "at most six per minute");
        clock.advance(61_000);
        quests.progress(player, Type.FISH, "COD", 20, q -> true);
        assertEquals(12, view("fish", Period.DAILY).progress());
    }

    @Test
    void placedBlocksGiveNoProgressWhenBrokenAgain() {
        PlacedBlockTracker tracker = new PlacedBlockTracker(16);
        UUID world = UUID.randomUUID();
        tracker.placed(world, 10, 64, 10);
        assertTrue(tracker.brokenWasPlaced(world, 10, 64, 10), "the block a player placed");
        assertFalse(tracker.brokenWasPlaced(world, 10, 64, 10), "after it is gone the spot is natural again");
        assertFalse(tracker.brokenWasPlaced(world, 11, 64, 10));
        assertFalse(tracker.brokenWasPlaced(UUID.randomUUID(), 10, 64, 10));
        for (int i = 0; i < 100; i++) {
            tracker.placed(world, i, 70, 0);
        }
        assertEquals(16, tracker.size(), "memory use is bounded");
        assertTrue(tracker.brokenWasPlaced(world, 99, 70, 0));
        assertFalse(tracker.brokenWasPlaced(world, 0, 70, 0), "the oldest entries are forgotten first");
    }

    @Test
    void activeQuestsAreTheSameForEveryoneAndAfterARestart() {
        List<QuestDefinition> many = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            many.add(quest("q" + i, Type.MINE, 1, 1, Period.DAILY));
        }
        quests.configure(many, 3, 0, false);
        List<QuestDefinition> today = quests.active(Period.DAILY);
        assertEquals(3, today.size());
        QuestService other = new QuestService(Logger.getLogger("test"), test.db, Runnable::run, clock, money);
        other.configure(many, 3, 0, false);
        assertEquals(today, other.active(Period.DAILY));
        clock.advance(24 * 3600_000L);
        quests.tick();
        assertEquals(3, quests.active(Period.DAILY).size());
        // a disabled quest is never active and cannot be progressed
        List<QuestDefinition> off = List.of(new QuestDefinition("off", "off", "", Type.CUSTOM, Set.of(), 1, 5, Period.DAILY,
                Material.PAPER, "", false, 0), quest("on", Type.CUSTOM, 2, 5, Period.DAILY));
        quests.configure(off, 0, 0, false);
        quests.load(player).join();
        assertFalse(quests.progressQuest(player, "off", 1));
        assertTrue(quests.progressQuest(player, "on", 1));
        assertFalse(quests.progressQuest(player, "on", 0));
        assertFalse(quests.progressQuest(UUID.randomUUID(), "on", 1), "an offline player has no progress");
    }

    @Test
    void questRewardsCanCountTowardsTheDailyLimit() {
        quests.configure(List.of(quest("big", Type.CUSTOM, 1, 400, Period.DAILY), quest("big2", Type.CUSTOM, 1, 400, Period.DAILY),
                quest("big3", Type.CUSTOM, 1, 50, Period.DAILY)), 0, 0, true);
        quests.load(player).join();
        quests.progressQuest(player, "big", 1);
        quests.progressQuest(player, "big2", 1);
        quests.progressQuest(player, "big3", 1);
        assertEquals(400, quests.claim(player, "big").join().money().applied());
        assertEquals(100, quests.claim(player, "big2").join().money().applied(), "only what fits under the limit of 500");
        Claim capped = quests.claim(player, "big3").join();
        assertEquals(ClaimStatus.CAPPED, capped.status());
        assertEquals(1, quests.claimableCount(player), "a capped reward stays claimable");
        assertEquals(500, money.balance(player).join());
    }

    @Test
    void bundledQuestFileIsValid() {
        // quest icons are checked against the item registry, which needs a (mock) server
        MockBukkit.mock();
        try {
            checkBundledQuestFile();
        } finally {
            MockBukkit.unmock();
        }
    }

    private void checkBundledQuestFile() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                QuestTest.class.getResourceAsStream("/quests.yml"), StandardCharsets.UTF_8));
        List<String> problems = new ArrayList<>();
        List<QuestDefinition> defs = QuestDefinition.load(yaml.getConfigurationSection("quests"), problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertTrue(defs.size() >= 10);
        assertTrue(defs.stream().anyMatch(d -> d.period() == Period.DAILY) && defs.stream().anyMatch(d -> d.period() == Period.WEEKLY));
        for (QuestDefinition d : defs) {
            for (String target : d.targets()) {
                if (d.type() == Type.MINE) {
                    assertTrue(Material.getMaterial(target) != null, d.id() + ": unknown block " + target);
                }
                if (d.type() == Type.KILL) {
                    EntityType.valueOf(target);
                }
            }
        }
        List<String> bad = new ArrayList<>();
        YamlConfiguration broken = new YamlConfiguration();
        broken.set("quests.Bad Id.type", "MINE");
        broken.set("quests.nope.type", "FLY");
        broken.set("quests.huge.type", "MINE");
        broken.set("quests.huge.amount", 0);
        assertTrue(QuestDefinition.load(broken.getConfigurationSection("quests"), bad).isEmpty());
        assertEquals(3, bad.size(), "every broken quest is reported and skipped: " + bad);
    }
}
