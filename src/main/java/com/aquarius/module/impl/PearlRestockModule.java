package com.aquarius.module.impl;

import com.github.rfresh2.EventConsumer;
import com.aquarius.Proxy;
import com.aquarius.cache.data.inventory.Container;
import com.aquarius.discord.Embed;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.InventoryActionRequest;
import com.aquarius.feature.inventory.actions.CloseContainer;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.util.InventoryActionMacros;
import com.aquarius.feature.job.Job;
import com.aquarius.feature.job.Jobs;
import com.aquarius.mc.block.BlockPos;
import com.aquarius.mc.item.ItemRegistry;
import com.aquarius.module.api.Module;
import com.aquarius.util.RequestFuture;
import org.geysermc.mcprotocollib.protocol.data.game.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;

public class PearlRestockModule extends Module implements Job {
    private static final long CONTAINER_OPEN_TIMEOUT_MS = 5_000L;
    private static final int INVENTORY_PRIORITY = 1000;

    private enum State {
        IDLE,
        PENDING,
        PATHING,
        LOOKING,
        WAITING_OPEN,
        WITHDRAWING
    }

    private State state = State.IDLE;
    private BlockPos startPos;
    private RequestFuture pathFuture;
    private RequestFuture withdrawFuture;
    private long waitOpenUntilMs;
    private int lookTicksRemaining;
    private int lookLockTicksRemaining;

    @Override
    public String jobName() { return "Pearl Restock"; }

    @Override
    public boolean worksWhileEnabled() { return false; }

    @Override
    public boolean enabledSetting() {
        return CONFIG.client.extra.pearlPlus.restock.enabled;
    }

    @Override
    public List<EventConsumer<?>> registerEvents() {
        return List.of(
            of(ClientBotTick.class, this::onTick),
            of(ClientBotTick.Stopped.class, event -> abort("Bot stopped"))
        );
    }

    @Override
    public void onDisable() {
        reset();
    }

    public boolean isBusy() {
        return state != State.IDLE;
    }

    public void requestAfterLoad(BlockPos startPos) {
        if (!CONFIG.client.extra.pearlPlus.restock.enabled) {
            return;
        }
        if (isBusy()) {
            info("Pearl restock already running, ignoring new request");
            return;
        }
        if (!isEnabled()) {
            syncEnabledFromConfig();
        }
        this.startPos = startPos;
        state = State.PENDING;
        Jobs.started(this);
        info("Queued pearl restock from ["
            + CONFIG.client.extra.pearlPlus.restock.x + ", "
            + CONFIG.client.extra.pearlPlus.restock.y + ", "
            + CONFIG.client.extra.pearlPlus.restock.z + "]");
        discordAndIngameNotification(Embed.builder()
            .title("Restocking Pearls")
            .description("Walking to restock container")
            .primaryColor());
    }

    private void onTick(ClientBotTick event) {
        if (state == State.IDLE) {
            return;
        }
        if (!canOperate()) {
            abort("Bot is not ready");
            return;
        }
        switch (state) {
            case PENDING -> startPathing();
            case PATHING -> tickPathing();
            case LOOKING -> tickLooking();
            case WAITING_OPEN -> tickWaitingOpen();
            case WITHDRAWING -> tickWithdrawing();
            default -> {
            }
        }
    }

    private void startPathing() {
        info("Restocking one stack of pearls from ["
            + CONFIG.client.extra.pearlPlus.restock.x + ", "
            + CONFIG.client.extra.pearlPlus.restock.y + ", "
            + CONFIG.client.extra.pearlPlus.restock.z + "]");
        pathFuture = GrimInteract.pathIntoReach(
            CONFIG.client.extra.pearlPlus.restock.x,
            CONFIG.client.extra.pearlPlus.restock.y,
            CONFIG.client.extra.pearlPlus.restock.z
        );
        state = State.PATHING;
    }

    private void tickPathing() {
        if (pathFuture == null || !pathFuture.isCompleted()) {
            return;
        }
        if (!pathFuture.isAccepted()) {
            finish("Restock Failed", "Could not reach restock container", false);
            return;
        }
        lookTicksRemaining = GrimInteract.LOOK_TICKS;
        lookLockTicksRemaining = GrimInteract.LOOK_LOCK_TIMEOUT_TICKS;
        GrimInteract.debug("In range of restock container ["
                + CONFIG.client.extra.pearlPlus.restock.x + ", "
                + CONFIG.client.extra.pearlPlus.restock.y + ", "
                + CONFIG.client.extra.pearlPlus.restock.z + "], looking for "
                + GrimInteract.LOOK_TICKS + " ticks before open");
        state = State.LOOKING;
    }

    private void tickLooking() {
        int x = CONFIG.client.extra.pearlPlus.restock.x;
        int y = CONFIG.client.extra.pearlPlus.restock.y;
        int z = CONFIG.client.extra.pearlPlus.restock.z;
        GrimInteract.lookAt(x, y, z);
        if (lookTicksRemaining > 0) {
            GrimInteract.debug("Looking at restock container [" + x + ", " + y + ", " + z
                    + "], " + lookTicksRemaining + " ticks left");
            lookTicksRemaining--;
            return;
        }
        if (!GrimInteract.hasInteractableTarget(x, y, z)) {
            finish("Restock Failed", "No interactable block at restock container, click aborted", false);
            return;
        }
        if (GrimInteract.useItemOnIfLookingAt(x, y, z)) {
            waitOpenUntilMs = System.currentTimeMillis() + CONTAINER_OPEN_TIMEOUT_MS;
            state = State.WAITING_OPEN;
            return;
        }
        if (lookLockTicksRemaining <= 0) {
            finish("Restock Failed", "Not looking at restock container, click aborted", false);
            return;
        }
        lookLockTicksRemaining--;
    }

    private void tickWaitingOpen() {
        int containerId = openContainerId();
        if (containerId != 0) {
            List<InventoryAction> withdraw = InventoryActionMacros.withdraw(
                containerId,
                PearlRestockModule::isEnderPearlStack,
                1
            );
            if (withdraw.isEmpty()) {
                if (System.currentTimeMillis() > waitOpenUntilMs) {
                    finish("Restock Failed", "No ender pearls in restock container", false);
                }
                return;
            }
            List<InventoryAction> actions = new ArrayList<>(withdraw);
            actions.add(new CloseContainer(containerId));
            withdrawFuture = INVENTORY.submit(InventoryActionRequest.builder()
                .owner(this)
                .actions(actions)
                .priority(INVENTORY_PRIORITY)
                .build());
            state = State.WITHDRAWING;
            return;
        }
        if (System.currentTimeMillis() > waitOpenUntilMs) {
            finish("Restock Failed", "Restock container did not open", false);
        }
    }

    private void tickWithdrawing() {
        if (withdrawFuture == null || !withdrawFuture.isCompleted()) {
            return;
        }
        if (!withdrawFuture.isAccepted()) {
            finish("Restock Failed", "Could not withdraw pearls", false);
            return;
        }
        if (!hasEnderPearlsInInventory()) {
            finish("Restock Failed", "Inventory full or withdraw failed", false);
            return;
        }
        finish("Pearls Restocked", "Took one stack from the restock container", true);
    }

    private void abort(String reason) {
        if (state == State.IDLE) {
            return;
        }
        finish("Restock Failed", reason, false);
    }

    private void finish(String title, String description, boolean success) {
        BlockPos returnPos = startPos;
        boolean pathHome = CONFIG.client.extra.pearlPlus.autoLoad.returnToStartPos && returnPos != null && canOperate();
        reset();
        var builder = Embed.builder()
            .title(title)
            .description(description);
        if (success) {
            builder.successColor();
        } else {
            builder.errorColor();
        }
        discordAndIngameNotification(builder);
        Jobs.ended(this, success, description, "");
        if (pathHome) {
            BARITONE.pathTo(returnPos.x(), returnPos.y(), returnPos.z())
                .addExecutedListener(f -> discordAndIngameNotification(
                    Embed.builder()
                        .description("Returned to start pos")
                        .successColor()
                ));
        }
    }

    private void reset() {
        state = State.IDLE;
        startPos = null;
        pathFuture = null;
        withdrawFuture = null;
        waitOpenUntilMs = 0L;
        lookTicksRemaining = 0;
        lookLockTicksRemaining = 0;
    }

    private static boolean canOperate() {
        Proxy proxy = Proxy.getInstance();
        return proxy != null && proxy.isConnected() && !proxy.isInQueue() && !proxy.hasActivePlayer();
    }

    private static int openContainerId() {
        if (CACHE == null || CACHE.getPlayerCache() == null || CACHE.getPlayerCache().getInventoryCache() == null) {
            return 0;
        }
        return CACHE.getPlayerCache().getInventoryCache().getOpenContainerId();
    }

    private static boolean isEnderPearlStack(ItemStack stack) {
        return stack != null
            && stack != Container.EMPTY_STACK
            && stack.getId() == ItemRegistry.ENDER_PEARL.id();
    }

    private static boolean hasEnderPearlsInInventory() {
        if (CACHE == null || CACHE.getPlayerCache() == null) {
            return false;
        }
        var inventory = CACHE.getPlayerCache().getPlayerInventory();
        if (inventory == null) {
            return false;
        }
        int end = Math.min(inventory.size(), 46);
        for (int i = 9; i < end; i++) {
            var stack = inventory.get(i);
            if (stack instanceof ItemStack item && isEnderPearlStack(item)) {
                return true;
            }
        }
        return false;
    }
}
