package com.aquarius.feature.inventory;

import com.aquarius.Proxy;
import com.aquarius.event.client.ClientBotTick;
import com.aquarius.feature.inventory.actions.CloseContainer;
import com.aquarius.feature.inventory.actions.InventoryAction;
import com.aquarius.feature.inventory.actions.SetHeldItem;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerActionType;
import org.geysermc.mcprotocollib.protocol.data.game.inventory.MoveToHotbarAction;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import com.aquarius.util.RequestFuture;
import com.aquarius.util.timer.Timer;
import com.aquarius.util.timer.Timers;
import org.jspecify.annotations.NullMarked;

import java.util.Collections;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;
import static java.util.Objects.requireNonNullElse;

@NullMarked
public class InventoryManager {
    // after modules and InputManager, before player simulation
    public static final int TICK_PRIORITY = -5000;
    private static final InventoryActionRequest DEFAULT_ACTION_REQUEST = new InventoryActionRequest(new Object(), Collections.emptyList(), Integer.MIN_VALUE, null);
    private static final RequestFuture DEFAULT_REQUEST_FUTURE = new RequestFuture();
    private final Timer tickTimer = Timers.tickTimer();
    private InventoryActionRequest currentActionRequest = DEFAULT_ACTION_REQUEST;
    private RequestFuture currentRequestFuture = DEFAULT_REQUEST_FUTURE;
    /** Keeps bursts under the server's click limiter (2b2t kicks on the 80th click in 4 s). */
    private final ClickBudget budget = new ClickBudget();
    /** Safety cap for zero-delay requests: actions sent in one tick at most. */
    private static final int MAX_ACTIONS_PER_TICK = 64;

    public ClickBudget budget() { return budget; }

    public InventoryManager() {
        EVENT_BUS.subscribe(
            this,
            of(ClientBotTick.class, TICK_PRIORITY, this::handleTick)
        );
    }

    static long t = 0;
    /**
     * Requests inventory actions to be executed at the end of the current tick, and subsequent ticks if applicable
     */
    public synchronized RequestFuture submit(final InventoryActionRequest actionRequest) {
        if (actionRequest.getPriority() <= currentActionRequest.getPriority() || hasActiveRequest())
            return RequestFuture.rejected;
        currentRequestFuture.complete(false);
        currentActionRequest = actionRequest;
        currentRequestFuture = new RequestFuture();
        return currentRequestFuture;
    }

    private synchronized void handleTick(final ClientBotTick event) {
        t++;
        if (currentActionRequest == DEFAULT_ACTION_REQUEST) return;
        int delay = requireNonNullElse(
            currentActionRequest.getActionDelayTicks(),
            CONFIG.client.inventory.actionDelayTicks
        );
        if (delay > 0) {
            if (!budgetAllowsNext()) return;                  // wait for room; keep the timer for when there is
            if (tickTimer.tick(delay)) {
                executeNextAction();
            }
        } else {
            int n = 0;
            while (currentActionRequest != DEFAULT_ACTION_REQUEST && n++ < MAX_ACTIONS_PER_TICK) {
                if (!budgetAllowsNext()) break;               // rest goes out on later ticks
                executeNextAction();
            }
        }
    }

    /** True if the next action's packet fits the click budget (actions without a click packet always fit). */
    private boolean budgetAllowsNext() {
        var next = currentActionRequest.peek();
        if (next == null || next.containerId() != CACHE.getPlayerCache().getInventoryCache().getOpenContainerId()) return true;
        if (next instanceof SetHeldItem || next instanceof CloseContainer) return true;
        try {
            return budget.allows(next.packet());
        } catch (Exception e) {
            return true;
        }
    }

    private void executeNextAction() {
        var action = currentActionRequest.next();
        if (action != null) {
            if (action.containerId() != CACHE.getPlayerCache().getInventoryCache().getOpenContainerId()) {
                CLIENT_LOG.debug("[Inventory Manager] [{}] Skipping action {} requester: {} requested container: {} != {}",
                    t,
                    action,
                    currentActionRequest.getOwnerName(),
                    action.containerId(),
                    CACHE.getPlayerCache().getInventoryCache().getOpenContainerId());
            } else {
                var packet = action.packet();
                if (packet != null) {
                    // todo: setting for toggling inv debug logging
                    CLIENT_LOG.debug("[Inventory Manager] [{}] Executing action: {} requester: {}",
                        t,
                        action,
                        currentActionRequest.getOwnerName());
                    Proxy.getInstance().getClient().sendAwait(packet);
                    if (packet instanceof ServerboundPlaceRecipePacket) budget.record(packet);
                    // Put the predicted result into the cache now, so the next action in this same tick predicts from
                    // it (the post-send hook does it too, but later, on the network thread). Offhand swaps are not
                    // idempotent there, so those wait for the hook.
                    if (packet instanceof ServerboundContainerClickPacket click
                        && !(click.getActionType() == ContainerActionType.MOVE_TO_HOTBAR_SLOT && click.getActionParam() == MoveToHotbarAction.OFF_HAND)) {
                        CACHE.getPlayerCache().getInventoryCache().handleContainerClick(click);
                    }
                    InventoryAction actionNextTick = currentActionRequest.peek();
                    if (action instanceof SetHeldItem || actionNextTick instanceof SetHeldItem) {
                        // no delay needed for set carried item
                        tickTimer.skip();
                    }
                }
            }
        } else {
            CLIENT_LOG.debug("[Inventory Manager] [{}] Executing no action, requester: {}", t, currentActionRequest.getOwnerName());
        }
        if (currentActionRequest.isCompleted()) {
            currentRequestFuture.complete(true);
            currentActionRequest = DEFAULT_ACTION_REQUEST;
            currentRequestFuture = DEFAULT_REQUEST_FUTURE;
            if (CONFIG.client.inventory.ncpStrict) {
                var closeActionPacket = new CloseContainer().packet();
                if (closeActionPacket != null) {
                    Proxy.getInstance().getClient().sendAwait(closeActionPacket);
                }
            }
        }
    }

    public int requestedContainerId() {
        var nextAction = currentActionRequest.peek();
        if (nextAction == null) return 0;
        return nextAction.containerId();
    }

    public boolean hasActiveRequest() {
        return currentActionRequest != DEFAULT_ACTION_REQUEST && currentActionRequest.isExecuting();
    }
}
