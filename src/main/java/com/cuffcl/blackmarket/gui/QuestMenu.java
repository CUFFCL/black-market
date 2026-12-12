package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.quest.QuestDefinition;
import com.cuffcl.blackmarket.quest.QuestDefinition.Period;
import com.cuffcl.blackmarket.quest.QuestService.View;
import com.cuffcl.blackmarket.quest.QuestStore.ClaimStatus;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Daily and weekly quests with progress, and a click to collect finished ones. */
public final class QuestMenu extends Menu {
    private static final int[] DAILY = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
    private static final int[] WEEKLY = {37, 38, 39, 40, 41, 42, 43, 46, 47, 48, 49, 50, 51, 52};

    private final BlackMarketPlugin plugin;
    private final Player viewer;
    private boolean claiming;

    public QuestMenu(BlackMarketPlugin plugin, Player viewer) {
        super(6, Text.mm(plugin.messages().raw("quests.gui.title")));
        this.plugin = plugin;
        this.viewer = viewer;
    }

    @Override
    protected void render() {
        Messages m = plugin.messages();
        Predicate<QuestDefinition> allowed = q -> q.permission().isEmpty() || viewer.hasPermission(q.permission());
        long balance = plugin.money().cached(viewer.getUniqueId());
        set(4, icon(Material.GOLD_NUGGET, m.raw("shop.gui.balance-name"), List.of(
                m.raw("shop.gui.balance-line").replace("<amount>", Text.number(balance)).replace("<currency>", m.currency()))));
        set(1, icon(Material.SUNFLOWER, m.raw("quests.gui.daily-name"), List.of(m.raw("quests.gui.resets").replace("<time>",
                Text.duration(plugin.time().millisUntilNextDay() / 1000)))));
        set(28, icon(Material.NETHER_STAR, m.raw("quests.gui.weekly-name"), List.of(m.raw("quests.gui.resets").replace("<time>",
                Text.duration(plugin.time().millisUntilNextWeek() / 1000)))));
        place(plugin.quests().views(viewer.getUniqueId(), Period.DAILY, allowed), DAILY);
        place(plugin.quests().views(viewer.getUniqueId(), Period.WEEKLY, allowed), WEEKLY);
        fill(Material.BLACK_STAINED_GLASS_PANE);
    }

    private void place(List<View> views, int[] slots) {
        for (int i = 0; i < views.size() && i < slots.length; i++) {
            View view = views.get(i);
            set(slots[i], display(view), e -> claim(view));
        }
    }

    private ItemStack display(View view) {
        Messages m = plugin.messages();
        QuestDefinition q = view.quest();
        List<String> lore = new ArrayList<>();
        if (!q.description().isBlank()) {
            lore.add("<gray>" + q.description());
        }
        lore.add("");
        int filled = (int) Math.round(20.0 * view.progress() / q.amount());
        lore.add("<green>" + "█".repeat(filled) + "<dark_gray>" + "█".repeat(20 - filled) + " <white>" + Text.number(view.progress())
                + "<gray>/<white>" + Text.number(q.amount()));
        lore.add(m.raw("quests.gui.reward").replace("<amount>", Text.number(q.reward())).replace("<currency>", m.currency()));
        lore.add("");
        lore.add(m.raw(view.claimed() ? "quests.gui.claimed" : view.completed() ? "quests.gui.claim" : "quests.gui.in-progress"));
        ItemStack item = icon(view.claimed() ? Material.GRAY_DYE : q.icon(), (view.completed() ? "<green>" : "<yellow>") + q.name(), lore);
        if (view.completed() && !view.claimed()) {
            ItemMeta meta = item.getItemMeta();
            meta.setEnchantmentGlintOverride(true);
            item.setItemMeta(meta);
        }
        return item;
    }

    private void claim(View view) {
        if (claiming || !view.completed() || view.claimed()) {
            return;
        }
        claiming = true;
        Messages m = plugin.messages();
        plugin.quests().claim(viewer.getUniqueId(), view.quest().id()).whenComplete((claim, error) -> {
            claiming = false;
            if (error != null) {
                m.send(viewer, "quests.result.error");
            } else if (claim.status() == ClaimStatus.OK) {
                m.send(viewer, "quests.result.ok", "quest", view.quest().name(), "amount",
                        Text.number(claim.money() == null ? 0 : claim.money().applied()), "currency", m.currency());
            } else {
                m.send(viewer, "quests.result." + claim.status().name().toLowerCase(Locale.ROOT).replace('_', '-'));
            }
            if (viewer.isOnline() && Menu.current(viewer) == this) {
                refresh();
            }
        });
    }
}
