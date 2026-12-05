package com.cheatbreaker.client.anticheat;

import java.util.UUID;
import net.minecraft.entity.player.EntityPlayer;

/**
 * 一个玩家身上那四个检查的集合，对应 Meowtils 的 {@code util.anticheat.AntiCheatData}。
 *
 * <p>和原版唯一的区别：检查本身不再回头去查模块开关（原版是
 * {@code ((AntiCheat)Module.get(AntiCheat.class)).autoBlock}），开关由调用方传进来，
 * 这样这些类可以脱离 Minecraft 单测。
 */
public class AntiCheatData {
    public final AutoBlockCheck autoBlockCheck = new AutoBlockCheck();
    public final NoSlowCheck noSlowCheck = new NoSlowCheck();
    public final LegitScaffoldCheck legitScaffoldCheck = new LegitScaffoldCheck();
    public final KillauraCheck killauraCheck = new KillauraCheck();

    private UUID lastUuid;

    public void check(
        EntityPlayer player, EntityPlayer self, long tick, boolean autoBlock, boolean noSlow, boolean killaura, boolean legitScaffold
    ) {
        this.lastUuid = player.getUniqueID();

        if (autoBlock) {
            this.autoBlockCheck.check(player);
        }

        if (noSlow) {
            this.noSlowCheck.check(player);
        }

        if (legitScaffold) {
            this.legitScaffoldCheck.check(player, tick);
        }

        if (killaura) {
            this.killauraCheck.check(player, self, tick);
        }
    }

    public UUID getLastUuid() {
        return this.lastUuid;
    }

    public boolean failedAutoBlock() {
        return this.autoBlockCheck.failed();
    }

    public boolean failedNoSlow() {
        return this.noSlowCheck.failed();
    }

    public boolean failedLegitScaffold() {
        return this.legitScaffoldCheck.failed(this.lastUuid);
    }

    public boolean failedKillaura() {
        return this.killauraCheck.failed();
    }

    public void resetAutoBlock() {
        this.autoBlockCheck.reset();
    }

    public void resetNoSlow() {
        this.noSlowCheck.reset();
    }

    public void resetKillaura() {
        this.killauraCheck.reset();
    }

    public void resetLegitScaffold() {
        if (this.lastUuid != null) {
            this.legitScaffoldCheck.reset(this.lastUuid);
        }
    }
}
