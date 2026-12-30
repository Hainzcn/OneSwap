package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** 仅在当前玩家和世界内保存标记。中键事件只读，标记与伤害归因、原版发光状态无关。 */
public final class EnemyMarks {
    enum Change { NONE, ADDED, REMOVED }

    static final class Book {
        private static final long DOUBLE_CLICK = 350_000_000L;
        private final Set<UUID> marked = new HashSet<>();
        private UUID pending;
        private long firstPress;

        Change press(UUID id, long now) {
            if (id == null) {
                pending = null;
                return Change.NONE;
            }
            if (!id.equals(pending) || now - firstPress > DOUBLE_CLICK) {
                pending = id;
                firstPress = now;
                return Change.NONE;
            }
            pending = null;
            if (marked.add(id)) {
                return Change.ADDED;
            }
            marked.remove(id);
            return Change.REMOVED;
        }

        boolean contains(UUID id) {
            return marked.contains(id);
        }

        void reset() {
            pending = null;
            marked.clear();
        }
    }

    private static final Book book = new Book();

    private EnemyMarks() {
    }

    public static void reset() {
        book.reset();
    }

    static boolean preferred(PlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        return cfg.hudActive() && cfg.enemyMarks && book.contains(player.getUuid());
    }

    public static void press(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enemyMarks || !CombatScene.active(mc) || !mc.mouse.isCursorLocked()
                || !(Targeting.lookAt(mc, 64) instanceof PlayerEntity target) || !Targeting.visible(mc, target, 64)) {
            book.press(null, 0);
            return;
        }
        Change change = book.press(target.getUuid(), System.nanoTime());
        if (change != Change.NONE) {
            boolean added = change == Change.ADDED;
            Overlay.show(mc, Text.translatable(added ? "oneswap.mark.added" : "oneswap.mark.removed", target.getName())
                    .formatted(added ? Formatting.RED : Formatting.GRAY));
        }
    }
}
