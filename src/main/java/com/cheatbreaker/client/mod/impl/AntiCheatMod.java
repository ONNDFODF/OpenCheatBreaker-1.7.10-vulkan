package com.cheatbreaker.client.mod.impl;

import com.cheatbreaker.client.CheatBreaker;
import com.cheatbreaker.client.anticheat.AntiCheatData;
import com.cheatbreaker.client.anticheat.ViolationTracker;
import com.cheatbreaker.client.chat.ChatPrinter;
import com.cheatbreaker.client.event.ClientTickEvent;
import com.cheatbreaker.client.event.WorldClientEvent;
import com.cheatbreaker.client.friends.FriendsManager;
import com.cheatbreaker.client.mod.AbstractMod;
import com.cheatbreaker.client.mod.ModCategory;
import com.cheatbreaker.client.mod.setting.Setting;
import com.cheatbreaker.client.mod.setting.SettingGroup;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.ResourceLocation;

/**
 * 客户端侧的「可疑行为检测」：盯着附近玩家，命中原版做不到的状态就报警。
 *
 * <p>移植自 Meowtils 2.1.0 的 {@code wtf.tatp.meowtils.module.antisnipe.AntiCheat}（1.8.9 Fabric），
 * 四个检查各自独立、各有自己的阈值：
 * <ul>
 *   <li>{@code AutoBlock}：一边格挡一边挥砍持续 10 tick</li>
 *   <li>{@code NoSlow}：一边用物品一边冲刺且速度没掉 20 tick</li>
 *   <li>{@code Killaura}：正在吃/喝却挥砍，违规分攒到 8</li>
 *   <li>{@code Legit Scaffold}：连续三次 1~2 tick 的蹲起都卡在挥手同一帧</li>
 * </ul>
 * 判定攒够 {@code Violation Level}（默认 3）次才真的报一次，报完只归零对应那个检查，
 * 所以持续作弊的人会反复报警，偶尔抖一下的正常玩家不会。
 *
 * <p>自己、队友、好友默认跳过；换图 / 换服时状态清空。
 */
public class AntiCheatMod extends AbstractMod {
    public Setting checks;
    public Setting autoBlock;
    public Setting noSlow;
    public Setting killaura;
    public Setting legitScaffold;
    public Setting generalOptions;
    public Setting violationLevel;
    public Setting flagSound;
    public Setting chatMessages;
    public Setting notifications;
    public Setting ignoreFriends;
    public Setting ignoreTeam;

    private final Map<UUID, AntiCheatData> data = new HashMap<>();
    private final Map<UUID, ViolationTracker> violations = new HashMap<>();

    public AntiCheatMod() throws java.io.IOException {
        super("AntiCheat");
        this.setDescription("Flags nearby players for AutoBlock, NoSlow, Killaura and Legit Scaffold. Ported from Meowtils.");
        this.setLabel("[AntiCheat]");
        this.setCategories(ModCategory.COMBAT, ModCategory.SERVER);
        this.setShowLabelInList(false);
        this.checks = new SettingGroup(this, "Checks").changeValue(true);
        this.autoBlock = new Setting(this, "AutoBlock").withParents(this.checks).changeValue(true);
        this.noSlow = new Setting(this, "NoSlow").withParents(this.checks).changeValue(true);
        this.killaura = new Setting(this, "Killaura").withParents(this.checks).changeValue(true);
        this.legitScaffold = new Setting(this, "Legit Scaffold").withParents(this.checks).changeValue(true);
        this.generalOptions = new SettingGroup(this, "General Options").changeValue(true);
        this.violationLevel = new Setting(this, "Violation Level")
            .setDescription("How many detections a check has to pile up before it is reported.")
            .withParents(this.generalOptions)
            .changeValue(3)
            .setRange(1, 10);
        this.flagSound = new Setting(this, "Flag Sound").withParents(this.generalOptions).changeValue(true);
        this.notifications = new Setting(this, "Notification").withParents(this.generalOptions).changeValue(true);
        this.chatMessages = new Setting(this, "Chat Message").withParents(this.generalOptions).changeValue(false);
        this.ignoreFriends = new Setting(this, "Ignore Friends").withParents(this.generalOptions).changeValue(true);
        this.ignoreTeam = new Setting(this, "Ignore Teammates").withParents(this.generalOptions).changeValue(true);
        this.addEventHandler(ClientTickEvent.class, this::onClientTickEvent);
        this.addEventHandler(WorldClientEvent.class, worldClientEvent -> this.reset());
        this.setEnabledByDefault(true);
    }

    public void onClientTickEvent(ClientTickEvent clientTickEvent) {
        if (this.mc.theWorld == null || this.mc.thePlayer == null) {
            return;
        }

        long tick = this.mc.theWorld.getTotalWorldTime();
        List<EntityPlayer> players = new ArrayList<>(this.mc.theWorld.playerEntities);

        for (EntityPlayer player : players) {
            if (player == null || player == this.mc.thePlayer) {
                continue;
            }

            String name = player.getCommandSenderName();
            if (name == null || name.isEmpty() || this.isIgnored(player)) {
                continue;
            }

            UUID id = player.getUniqueID();
            AntiCheatData playerData = this.data.get(id);
            if (playerData == null) {
                playerData = new AntiCheatData();
                this.data.put(id, playerData);
            }

            playerData.check(
                player,
                this.mc.thePlayer,
                tick,
                this.autoBlock.getBooleanValue(),
                this.noSlow.getBooleanValue(),
                this.killaura.getBooleanValue(),
                this.legitScaffold.getBooleanValue()
            );

            if (playerData.failedAutoBlock() && this.count(id, "AutoBlock")) {
                this.announce(player, "AutoBlock");
                playerData.resetAutoBlock();
            }

            if (playerData.failedNoSlow() && this.count(id, "NoSlow")) {
                this.announce(player, "NoSlow");
                playerData.resetNoSlow();
            }

            if (playerData.failedLegitScaffold() && this.count(id, "Legit Scaffold")) {
                this.announce(player, "Legit Scaffold");
                playerData.resetLegitScaffold();
            }

            if (playerData.failedKillaura() && this.count(id, "Killaura")) {
                this.announce(player, "Killaura");
                playerData.resetKillaura();
            }
        }
    }

    /** 自己、好友、队友都不算。 */
    private boolean isIgnored(EntityPlayer player) {
        String name = player.getCommandSenderName();

        if (this.ignoreFriends.getBooleanValue()) {
            FriendsManager friendsManager = CheatBreaker.getInstance().getFriendsManager();
            if (friendsManager != null && friendsManager.get(name) != null) {
                return true;
            }
        }

        if (this.ignoreTeam.getBooleanValue() && this.mc.theWorld != null && this.mc.thePlayer != null) {
            Scoreboard scoreboard = this.mc.theWorld.getScoreboard();
            ScorePlayerTeam own = scoreboard.getPlayersTeam(this.mc.thePlayer.getCommandSenderName());
            ScorePlayerTeam theirs = scoreboard.getPlayersTeam(name);
            return own != null && own == theirs;
        }

        return false;
    }

    private boolean count(UUID id, String check) {
        ViolationTracker tracker = this.violations.get(id);
        if (tracker == null) {
            tracker = new ViolationTracker();
            this.violations.put(id, tracker);
        }

        return tracker.flag(check, this.violationLevel.getIntValue());
    }

    private void announce(EntityPlayer player, String check) {
        String message = EnumChatFormatting.DARK_GRAY
            + "["
            + EnumChatFormatting.RED
            + "AntiCheat"
            + EnumChatFormatting.DARK_GRAY
            + "] "
            + EnumChatFormatting.WHITE
            + player.getCommandSenderName()
            + EnumChatFormatting.GRAY
            + " failed "
            + EnumChatFormatting.RED
            + check;

        if (this.chatMessages.getBooleanValue()) {
            ChatPrinter.print(message, false, false);
        }

        if (this.notifications.getBooleanValue()) {
            CheatBreaker.getInstance().getModManager().notificationsMod.addNotification("info", message, 3000L);
        }

        if (this.flagSound.getBooleanValue()) {
            this.mc
                .getSoundHandler()
                .playSound(PositionedSoundRecord.createPositionedSoundRecord(new ResourceLocation("random.orb"), 1.0F));
        }
    }

    /** 换图 / 换服 / 断线后一切从头算。 */
    public void reset() {
        this.data.clear();
        this.violations.clear();
    }

    public AntiCheatData getData(UUID id) {
        return this.data.get(id);
    }

    public ViolationTracker getTracker(UUID id) {
        return this.violations.get(id);
    }
}
