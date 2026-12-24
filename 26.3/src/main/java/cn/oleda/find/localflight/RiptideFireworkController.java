package cn.oleda.find.localflight;

import cn.oleda.find.FindKeyMappings;
import cn.oleda.find.FindConfig;
import cn.oleda.find.OledaFind;
import cn.oleda.find.onboarding.ClientAccess;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.Random;

/**
 * Opt-in manual riptide automation.
 *
 * <p>The feature only prepares and releases a legal vanilla use cycle. It never
 * touches look direction, movement, camera, or any other player input. Rapid
 * clicks hand the use cadence to the same server-tuned parameters and jitter
 * helpers used by automatic flight.
 */
public final class RiptideFireworkController {
    private static final long AUTO_EXIT_MS = 1_000L;
    private static final long MINIMUM_LEGAL_RELEASE_MS =
            TridentReleasePolicy.REQUIRED_RIPTIDE_USE_MS;
    private static final long MANUAL_RECHARGE_DELAY_MS = 50L;

    private static final Random rng = new Random();
    private static final RiptideFireworkCadence cadence =
            new RiptideFireworkCadence(MINIMUM_LEGAL_RELEASE_MS, AUTO_EXIT_MS);
    private static final RiptideFireworkInputGate inputGate = new RiptideFireworkInputGate();
    private static final RiptideFireworkAttackGate attackGate = new RiptideFireworkAttackGate();
    private static final RiptideFireworkMode mode = new RiptideFireworkMode();

    private static boolean charging;
    private static long chargeStartedAt = -1L;
    private static long cycleStartedAt = -1L;
    private static long currentHoldMs = MINIMUM_LEGAL_RELEASE_MS;
    private static long currentIntervalMs = 1_000L;
    private static long nextChargeAt;
    private static long lastClickAt = -1L;
    private static long clickIntervalMs = -1L;
    private static double peakMps;
    private static boolean restoreSprintForCharge;
    private static boolean useKeyHeldByController;
    private static boolean eatingOffhandFood;
    private static boolean authorizationWarningShown;

    private RiptideFireworkController() {
    }

    public static void tick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        KeyMapping toggle = FindKeyMappings.RIPTIDE_FIREWORK;
        // Lite: the feature ships switched off. Until it is turned on with
        // "/xfind 设置 启用激流烟花 开" the key only explains why it does nothing.
        cn.oleda.find.FindConfig cfg = cn.oleda.find.OledaFind.config();
        boolean featureEnabled = cfg != null && cfg.riptideFireworkFeatureEnabled;
        if (toggle != null && toggle.consumeClick()) {
            if (mc.player == null) {
                // not in a world: nothing to toggle or to tell
            } else if (!featureEnabled) {
                cn.oleda.find.OverlayNotice.actionBar(
                        "§e[欧乐达] 激流烟花功能未开启：/xfind 设置 启用激流烟花 开");
            } else if (mc.gui.screen() == null) {
                setEnabled(mc, !mode.enabled());
            }
        }
        if (!featureEnabled) {
            if (mode.enabled()) {
                mode.disable();
                cancelWithoutRelease(mc, mc.player);
            } else if (useKeyHeldByController || charging || eatingOffhandFood) {
                cancelWithoutRelease(mc, mc.player);
            }
            return;
        }

        boolean authorized = authorized();
        if (!authorized) {
            if (mode.enabled()) {
                mode.disable();
                cancelWithoutRelease(mc, mc.player);
                warnAuthorization("已离开世界，激流烟花已自动关闭");
            } else if (useKeyHeldByController || charging || eatingOffhandFood) {
                cancelWithoutRelease(mc, mc.player);
            }
            return;
        }
        authorizationWarningShown = false;

        if (!mode.enabled()) {
            return;
        }
        LocalPlayer player = mc.player;
        if (player == null) {
            clearSyntheticUse(mc);
            abandonTiming();
            return;
        }
        if (LocalFlightManager.isRunning() || TakeoffMask.isVisible()) {
            if (mode.suspendForFlight()) {
                handoffToAutomaticFlight(mc);
            }
            return;
        }
        if (mode.resumeAfterFlight()) {
            lastClickAt = -1L;
            clickIntervalMs = -1L;
            nextChargeAt = System.currentTimeMillis();
        }
        boolean screenOpen = mc.gui.screen() != null;
        boolean selectorOpen = false;
        if (RiptideFireworkScreenPolicy.shouldSuppressChargeWhileInterfaceOpen(
                screenOpen, selectorOpen, true, LocalFlightManager.isRunning() || TakeoffMask.isVisible())
                || mc.gameMode == null || mc.gui.overlay() != null) {
            cancelWithoutRelease(mc, player);
            return;
        }
        if (!hasUsableTrident(player)) {
            cancelWithoutRelease(mc, player);
            return;
        }

        long now = System.currentTimeMillis();
        peakMps = Math.max(peakMps, horizontalMps(player));
        RiptideFireworkAttackGate.Action attackAction = attackGate.update(
                ownsUse(mc), charging, attackKeyDown(mc));
        if (attackAction == RiptideFireworkAttackGate.Action.CANCEL_AND_HOLD) {
            cancelWithoutRelease(mc, player);
            return;
        }
        if (attackAction == RiptideFireworkAttackGate.Action.HOLD) {
            return;
        }
        if (attackAction == RiptideFireworkAttackGate.Action.RESUME) {
            nextChargeAt = Math.max(nextChargeAt, now + MANUAL_RECHARGE_DELAY_MS);
        }

        if (eatingOffhandFood) {
            if (player.isUsingItem()) {
                return;
            }
            if (canEatOffhandFood(player)) {
                // A held right-click consumes the complete usable stack one
                // item at a time. Restarting here avoids losing the hold for a
                // tick after vanilla completes the previous item.
                startOffhandFood(mc, player);
                return;
            }
            eatingOffhandFood = false;
            if (!charging) {
                // The same physical hold hands off from food to a trident
                // charge. No click is queued, so this hold cannot auto-release.
                startCharge(mc, player, now);
            }
        }

        if (prioritizesOffhandFood(mc, player)) {
            // Food remains absolute priority, including over the background
            // pre-charge prepared by this mode. Cancellation changes slots so
            // the server drops the use state without emitting a riptide burst.
            if (charging || player.isUsingItem()) {
                cancelWithoutRelease(mc, player);
            }
            return;
        }

        if (charging && !player.isUsingItem()) {
            clearSyntheticUse(mc);
            charging = false;
            chargeStartedAt = -1L;
            restoreSprintForCharge = false;
            nextChargeAt = Math.min(nextChargeAt, now + MANUAL_RECHARGE_DELAY_MS);
        }

        if (!charging && !player.isUsingItem() && now >= nextChargeAt) {
            startCharge(mc, player, now);
        }

        if (!charging) {
            return;
        }

        maintainSprint(mc, player);
        boolean ready = chargeReady(player, now);
        RiptideFireworkCadence.TickResult result = cadence.tick(now, ready);
        if (result == RiptideFireworkCadence.TickResult.RELEASE) {
            releaseCharge(mc, player, now,
                    RiptideFireworkVisualPolicy.ReleaseTrigger.AUTOMATIC_CADENCE);
        } else if (result == RiptideFireworkCadence.TickResult.EXIT_AUTO && !charging) {
            nextChargeAt = now;
        }
    }

    /**
     * Called before vanilla queues a physical use event. Capturing here bypasses
     * the right-click delay and {@code isUsingItem} gate that would otherwise
     * discard the click while the automatic charge is already held.
     */
    public static boolean handlePhysicalUseInput(Minecraft mc, int action) {
        LocalPlayer player = mc == null ? null : mc.player;
        if (player != null && !authorized()) {
            if (mode.enabled()) {
                mode.disable();
                cancelWithoutRelease(mc, player);
                warnAuthorization("已离开世界，激流烟花已自动关闭");
            }
            return false;
        }
        boolean screenOpen = mc != null && mc.gui.screen() != null;
        boolean selectorOpen = false;
        if (player != null && (screenOpen || selectorOpen)) {
            // Cancel only what this mode owns. The click itself belongs to the
            // interface: swallowing it here disabled every right-click inside
            // screens and ran ahead of the selector's own mouse mixin
            // (user report 2026-12-05). It also precedes the food hand-off, so
            // an offhand snack is never started behind an open interface.
            cancelWithoutRelease(mc, player);
            return RiptideFireworkScreenPolicy.shouldConsumeUseWhileInterfaceOpen(
                    screenOpen, false,
                    action == InputConstants.RELEASE);
        }
        if (player != null && (LocalFlightManager.isRunning() || TakeoffMask.isVisible())) {
            handoffToAutomaticFlight(mc);
            return false;
        }
        if (player != null && eatingOffhandFood) {
            if (action == InputConstants.REPEAT) {
                return true;
            }
            if (action == InputConstants.RELEASE) {
                inputGate.release(true);
                stopOffhandFood(mc, player);
                return true;
            }
        }
        if (player != null && action == InputConstants.PRESS
                && prioritizesOffhandFood(mc, player)) {
            if (charging || player.isUsingItem()) {
                // Background pre-charge must be cancelled client- and
                // server-side without sending RELEASE_USE_ITEM.
                cancelWithoutRelease(mc, player);
            }
            inputGate.fallback(true, false);
            startOffhandFood(mc, player);
            return true;
        }

        boolean active = ownsUse(mc);
        RiptideFireworkInputGate.Decision decision;
        if (action == InputConstants.PRESS) {
            decision = inputGate.press(active);
        } else if (action == InputConstants.REPEAT) {
            decision = inputGate.repeat(active);
        } else if (action == InputConstants.RELEASE) {
            decision = inputGate.release(active);
        } else {
            return false;
        }
        if (!active) {
            return false;
        }
        if (decision.trigger()) {
            handleUseClick(mc, mc.player, System.currentTimeMillis());
        }
        return decision.consume();
    }

    /**
     * A left-click attack is never consumed. It only interrupts our synthetic
     * use so vanilla can perform the attack; charging resumes after release.
     */
    public static void handlePhysicalAttackInput(Minecraft mc, int action) {
        LocalPlayer player = mc == null ? null : mc.player;
        if (player == null || !authorized() || !ownsUse(mc)) {
            return;
        }
        if (action == InputConstants.PRESS) {
            RiptideFireworkAttackGate.Action decision =
                    attackGate.update(true, charging, true);
            if (decision == RiptideFireworkAttackGate.Action.CANCEL_AND_HOLD) {
                cancelWithoutRelease(mc, player);
            }
        } else if (action == InputConstants.RELEASE
                && attackGate.update(true, charging, false)
                == RiptideFireworkAttackGate.Action.RESUME) {
            nextChargeAt = Math.max(nextChargeAt,
                    System.currentTimeMillis() + MANUAL_RECHARGE_DELAY_MS);
        }
    }

    /**
     * Runs at the head of {@code setScreen}, before vanilla calls
     * {@link KeyMapping#releaseAll()}. Cancelling here prevents the synthesized
     * use binding from being read as a real riptide release while a menu opens.
     */
    public static void beforeScreenOpens(Minecraft mc) {
        if (mc == null) {
            return;
        }
        if (eatingOffhandFood && mc.player != null) {
            stopOffhandFood(mc, mc.player);
        }
        if (!authorized()) {
            cancelWithoutRelease(mc, mc.player);
            return;
        }
        boolean flightOwnsUse = LocalFlightManager.isRunning() || TakeoffMask.isVisible();
        boolean modeActive = mode.active(authorized());
        boolean vanillaUsing = mc.player != null && mc.player.isUsingItem()
                && mc.player.getMainHandItem().is(Items.TRIDENT);
        if (!RiptideFireworkScreenPolicy.shouldArmInterfaceReleaseGuard(
                true, modeActive, flightOwnsUse)) {
            return;
        }
        if (RiptideFireworkScreenPolicy.shouldCancelBeforeScreen(
                true, modeActive, flightOwnsUse, charging, useKeyHeldByController, vanillaUsing)) {
            cancelWithoutRelease(mc, mc.player);
        }
    }

    /**
     * Blocks vanilla's implicit RELEASE_USE_ITEM while a secondary interface
     * owns input. This is what prevents a synthetic charge from becoming a
     * real riptide burst when the player presses the selector/menu/chat key.
     */
    public static boolean suppressVanillaReleaseDuringInterfaceTransition(Minecraft mc) {
        LocalPlayer player = mc == null ? null : mc.player;
        boolean interfaceOpen = mc != null
                && (mc.gui.screen() != null
                );
        boolean mainHandTrident = player != null && player.getMainHandItem().is(Items.TRIDENT);
        boolean flightOwnsUse = LocalFlightManager.isRunning() || TakeoffMask.isVisible();
        return RiptideFireworkScreenPolicy.shouldSuppressVanillaRelease(
                interfaceOpen,
                mode.active(authorized()),
                mainHandTrident,
                flightOwnsUse);
    }

    /** Returns true only when this mode owns the use input and vanilla must be suppressed. */
    public static boolean interceptUseStart(Minecraft mc) {
        if (!ownsUse(mc)) {
            return false;
        }
        LocalPlayer player = mc.player;
        KeyMapping use = mc.options.keyUse;
        boolean clickQueued = use != null && use.consumeClick();
        if (prioritizesOffhandFood(mc, player)) {
            if (!eatingOffhandFood && !player.isUsingItem()) {
                if (charging) {
                    cancelWithoutRelease(mc, player);
                }
                inputGate.fallback(true, clickQueued);
                startOffhandFood(mc, player);
            }
            return true;
        }
        RiptideFireworkInputGate.Decision decision = inputGate.fallback(true, clickQueued);
        if (decision.trigger()) {
            handleUseClick(mc, player, System.currentTimeMillis());
        }
        return decision.consume();
    }

    public static boolean enabled() {
        return mode.enabled();
    }

    public static boolean hudVisible(Minecraft mc) {
        FindConfig config = OledaFind.config();
        return mc != null
                && mc.player != null
                && RiptideFireworkInteractionPolicy.showChargeHud(
                        mode.active(authorized()),
                        config != null && config.riptideFireworkEnabled,
                        true,
                        mc.gui.screen() != null,
                        charging,
                        hasUsableTrident(mc.player));
    }

    /**
     * Used by the LocalPlayer movement mixins. This restores vanilla walking,
     * sprint eligibility and jumping only for this feature's own held charge.
     */
    public static boolean movementCompensationActive(LocalPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        return player != null
                && mc != null
                && mc.player == player
                && RiptideFireworkMovementPolicy.compensate(
                        mode.active(authorized()),
                        charging,
                        player.isUsingItem(),
                        player.getMainHandItem().is(Items.TRIDENT),
                        LocalFlightManager.isRunning() || TakeoffMask.isVisible(),
                        mc.gui.screen() != null,
                        mc.gui.overlay() != null);
    }

    /** Removes vanilla's "using an item" sprint lock while this mode is charging. */
    public static boolean normalMovementSlowdown(boolean original, LocalPlayer player) {
        return movementCompensationActive(player) ? false : original;
    }

    /**
     * Covers Tweakeroo's permanent-sprint mixin, which intentionally skips
     * LocalPlayer while {@code isUsingItem()} is true and therefore cannot see
     * the movement-policy override above.
     */
    public static boolean sprintEligibilityOverride(LocalPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        if (player == null || mc == null || mc.player != player
                || player.input == null || !player.input.hasForwardImpulse()) {
            return false;
        }
        return RiptideFireworkMovementPolicy.maintainSprint(
                mode.active(authorized()),
                charging,
                player.isUsingItem(),
                player.getMainHandItem().is(Items.TRIDENT),
                LocalFlightManager.isRunning() || TakeoffMask.isVisible(),
                mc.gui.screen() != null,
                mc.gui.overlay() != null,
                true,
                restoreSprintForCharge || player.isSprinting() || sprintKeyDown(mc),
                RiptideFireworkTweakerooBridge.permanentSprintEnabled(),
                canSprint(player));
    }

    /**
     * Renderer-only view: a mode-owned main-hand trident always uses the normal
     * held-item pose in first person, including the post-release spin window.
     */
    public static boolean forceNormalFirstPersonHand(LocalPlayer player) {
        return forceNormalFirstPersonHand(player, InteractionHand.MAIN_HAND);
    }

    public static boolean forceNormalFirstPersonHand(LocalPlayer player,
                                                     InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        return player != null
                && mc != null
                && mc.player == player
                && RiptideFireworkInteractionPolicy.normalFirstPersonHand(
                        mode.active(authorized()), player.getMainHandItem().is(Items.TRIDENT), hand);
    }

    public static HudState hudState(Minecraft mc) {
        LocalPlayer player = mc == null ? null : mc.player;
        boolean ready = player != null && chargeReady(player, System.currentTimeMillis());
        return new HudState(
                player == null ? 0.0 : horizontalMps(player),
                peakMps,
                clickIntervalMs,
                cadence.autoAssistActive(),
                ready,
                charging);
    }

    public record HudState(
            double speedMps,
            double peakMps,
            long clickIntervalMs,
            boolean autoAssist,
            boolean ready,
            boolean charging) {
    }

    private static void handleUseClick(Minecraft mc, LocalPlayer player, long now) {
        if (now >= lastClickAt && lastClickAt >= 0L) {
            clickIntervalMs = now - lastClickAt;
        }
        lastClickAt = now;

        boolean ready = chargeReady(player, now);
        RiptideFireworkCadence.ClickResult result = cadence.onUseClick(now, ready);
        if (result == RiptideFireworkCadence.ClickResult.RELEASE) {
            releaseCharge(mc, player, now,
                    RiptideFireworkVisualPolicy.ReleaseTrigger.PLAYER_CLICK);
        } else if (needsImmediateClickFeedback(result)) {
            // Every right-click remains immediately visible locally, including
            // clicks that only renew the automatic timing lease. This does not
            // send a swing packet or release the server-side trident use.
            player.swing(InteractionHand.MAIN_HAND,
                    net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
        }
    }

    static boolean needsImmediateClickFeedback(RiptideFireworkCadence.ClickResult result) {
        return result != RiptideFireworkCadence.ClickResult.RELEASE;
    }

    private static void startCharge(Minecraft mc, LocalPlayer player, long now) {
        FlightParams params = FlightParams.current();
        currentHoldMs = Math.max(MINIMUM_LEGAL_RELEASE_MS, holdMs(params));
        currentIntervalMs = Math.max(currentHoldMs + MANUAL_RECHARGE_DELAY_MS, intervalMs(params));
        cycleStartedAt = now;
        chargeStartedAt = now;
        nextChargeAt = 0L;
        restoreSprintForCharge = player.isSprinting() || sprintKeyDown(mc);

        charging = true;
        mc.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        if (!player.isUsingItem()) {
            player.startUsingItem(InteractionHand.MAIN_HAND);
        }
        holdSyntheticUse(mc);
        maintainSprint(mc, player);
    }

    private static void startOffhandFood(Minecraft mc, LocalPlayer player) {
        eatingOffhandFood = true;
        charging = false;
        chargeStartedAt = -1L;
        cycleStartedAt = -1L;
        restoreSprintForCharge = false;
        cadence.reset();
        lastClickAt = -1L;
        clickIntervalMs = -1L;

        mc.gameMode.useItem(player, InteractionHand.OFF_HAND);
        if (!player.isUsingItem()) {
            player.startUsingItem(InteractionHand.OFF_HAND);
        }
        holdSyntheticUse(mc);
    }

    private static void stopOffhandFood(Minecraft mc, LocalPlayer player) {
        eatingOffhandFood = false;
        if (player != null && player.isUsingItem()) {
            if (mc != null && mc.gameMode != null) {
                mc.gameMode.releaseUsingItem(player);
            } else {
                player.stopUsingItem();
            }
        }
        clearSyntheticUse(mc);
    }

    private static void releaseCharge(Minecraft mc, LocalPlayer player, long now,
                                      RiptideFireworkVisualPolicy.ReleaseTrigger trigger) {
        if (!charging) {
            return;
        }
        // A local attack swing is physical-click feedback only. It never
        // broadcasts a swing packet, and automatic cadence releases stay silent.
        if (RiptideFireworkVisualPolicy.swingOnRelease(trigger)) {
            player.swing(InteractionHand.MAIN_HAND,
                    net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
        }
        if (player.isUsingItem() && mc.gameMode != null) {
            mc.gameMode.releaseUsingItem(player);
        }
        clearSyntheticUse(mc);
        charging = false;
        chargeStartedAt = -1L;
        restoreSprintForCharge = false;
        nextChargeAt = cadence.autoAssistActive()
                ? Math.max(now + MANUAL_RECHARGE_DELAY_MS, cycleStartedAt + currentIntervalMs)
                : now + MANUAL_RECHARGE_DELAY_MS;
    }

    /**
     * End controller ownership without ever sending RELEASE_USE_ITEM. A normal
     * release is the riptide impulse, so cancellation must instead make the
     * server drop its use state by changing the selected hotbar slot.
     */
    private static void cancelWithoutRelease(Minecraft mc, LocalPlayer player) {
        if (mc != null && player != null) {
            eatingOffhandFood = false;
            int alternate = alternateSlot(player);
            RiptideFireworkCancelPolicy.Action action = RiptideFireworkCancelPolicy.action(
                    charging, player.isUsingItem(), alternate >= 0);
            if (action != RiptideFireworkCancelPolicy.Action.NONE) {
                // LocalPlayer.stopUsingItem() is client-only; unlike
                // gameMode.releaseUsingItem() it cannot settle the riptide.
                player.stopUsingItem();
            }
            if (action == RiptideFireworkCancelPolicy.Action.SLOT_BARRIER) {
                forceServerStopUsingItem(player, alternate);
            }
        }
        abandonTiming();
        clearSyntheticUse(mc);
    }

    private static void forceServerStopUsingItem(LocalPlayer player, int alternate) {
        Inventory inventory = player.getInventory();
        int original = inventory.getSelectedSlot();
        if (alternate < 0 || alternate == original || player.connection == null) {
            return;
        }
        // handleSetCarriedItem calls stopUsingItem() when the main-hand slot
        // changes. Restore it in the same tick; only the server-side use latch
        // observes the intermediate slot.
        player.connection.send(new ServerboundSetCarriedItemPacket(alternate));
        inventory.setSelectedSlot(alternate);
        player.connection.send(new ServerboundSetCarriedItemPacket(original));
        inventory.setSelectedSlot(original);
    }

    private static int alternateSlot(LocalPlayer player) {
        Inventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        int count = Inventory.getSelectionSize();
        if (count <= 1) {
            return -1;
        }
        return (selected + 1) % count;
    }

    /** Transfer only an actual main-hand trident charge to automatic flight. */
    static void handoffToAutomaticFlight(Minecraft mc) {
        LocalPlayer player = mc == null ? null : mc.player;
        boolean tridentCharge = player != null && player.isUsingItem()
                && player.getUsedItemHand() == InteractionHand.MAIN_HAND
                && player.getUseItem().is(Items.TRIDENT)
                && player.getMainHandItem().is(Items.TRIDENT);
        // Do not release the food here. FlightController owns the packet-ordered
        // handoff: it releases an offhand use, waits for the local using state to
        // clear, then starts the main-hand trident. Releasing here would erase the
        // evidence of the active use in the same tick and recreate the race.
        if (!tridentCharge) {
            clearSyntheticUse(mc);
        }
        // A real trident charge stays in place; FlightController validates and
        // adopts it. Food's synthetic key never crosses this ownership boundary.
        useKeyHeldByController = false;
        abandonTiming();
    }

    private static void abandonTiming() {
        attackGate.reset();
        charging = false;
        chargeStartedAt = -1L;
        cycleStartedAt = -1L;
        nextChargeAt = 0L;
        restoreSprintForCharge = false;
        eatingOffhandFood = false;
        cadence.reset();
        inputGate.reset();
    }

    private static void setEnabled(Minecraft mc, boolean value) {
        if (value) {
            if (!authorized()) {
                warnAuthorization("进入世界后才能启用激流烟花");
                return;
            }
            if (!mode.setEnabled(true)) {
                return;
            }
        } else {
            RiptideFireworkMode.DisableResult result = mode.disable();
            if (!result.changed()) {
                return;
            }
            if (result.preserveFlightInput()) {
                abandonTiming();
            } else {
                cancelWithoutRelease(mc, mc.player);
            }
        }
        clickIntervalMs = -1L;
        lastClickAt = -1L;
        peakMps = 0.0;
        if (value) {
            cadence.reset();
        }
        cn.oleda.find.OverlayNotice.actionBar(value ? "§f已切换 激流烟花 为 §a开启"
                : "§f已切换 激流烟花 为 §c关闭");
    }

    private static boolean ownsUse(Minecraft mc) {
        if (mc == null || mc.player == null) {
            return false;
        }
        return RiptideFireworkInteractionPolicy.ownsUse(
                mode.active(authorized()),
                mc.player.getMainHandItem().is(Items.TRIDENT),
                hasUsableTrident(mc.player),
                LocalFlightManager.isRunning() || TakeoffMask.isVisible(),
                mc.gui.screen() != null,
                mc.gui.overlay() != null,
                mc.gameMode != null);
    }

    private static boolean authorized() {
        return ClientAccess.ready();
    }

    private static void warnAuthorization(String detail) {
        if (authorizationWarningShown) {
            return;
        }
        authorizationWarningShown = true;
// Lite: one action-bar line prefixed with [欧乐达], shown once until the gate is back.
        cn.oleda.find.OverlayNotice.warning("激流烟花暂不可用", detail);
    }

    private static void maintainSprint(Minecraft mc, LocalPlayer player) {
        if (!sprintEligibilityOverride(player) || player.isSprinting()) {
            return;
        }
        player.setSprinting(true);
    }

    /**
     * A physical click only queues one use event. Vanilla ends that use on the
     * next input tick unless the binding remains held, so controller-owned
     * charges synthesize the same held state that automatic flight uses.
     */
    private static void holdSyntheticUse(Minecraft mc) {
        if (mc == null || mc.options == null || mc.options.keyUse == null) {
            return;
        }
        mc.options.keyUse.setDown(true);
        useKeyHeldByController = true;
    }

    private static void clearSyntheticUse(Minecraft mc) {
        if (!useKeyHeldByController) {
            return;
        }
        if (mc != null && mc.options != null && mc.options.keyUse != null) {
            mc.options.keyUse.setDown(false);
        }
        useKeyHeldByController = false;
    }

    private static boolean sprintKeyDown(Minecraft mc) {
        return mc != null && mc.options != null && mc.options.keySprint != null
                && mc.options.keySprint.isDown();
    }

    private static boolean attackKeyDown(Minecraft mc) {
        return mc != null && mc.options != null && mc.options.keyAttack != null
                && mc.options.keyAttack.isDown();
    }

    private static boolean canSprint(LocalPlayer player) {
        return player != null
                && !player.isMobilityRestricted()
                && (player.getAbilities().mayfly
                || player.getFoodData().getFoodLevel() > 6);
    }

    private static boolean hasUsableTrident(LocalPlayer player) {
        ItemStack stack = player.getMainHandItem();
        if (!stack.is(Items.TRIDENT)) {
            return false;
        }
        int max = stack.getMaxDamage();
        if (max <= 0) {
            return true;
        }
        double remaining = (double) (max - stack.getDamageValue()) / max;
        return remaining > GearCheck.DURABILITY_MIN_PCT;
    }

    private static boolean prioritizesOffhandFood(Minecraft mc, LocalPlayer player) {
        ItemStack offhand = player.getOffhandItem();
        FoodProperties food = offhand.get(DataComponents.FOOD);
        return RiptideFireworkOffhandFoodPolicy.prioritizesFood(
                ownsUse(mc),
                charging,
                food != null,
                food != null && player.canEat(food.canAlwaysEat()));
    }

    private static boolean canEatOffhandFood(LocalPlayer player) {
        ItemStack offhand = player.getOffhandItem();
        FoodProperties food = offhand.get(DataComponents.FOOD);
        return food != null && player.canEat(food.canAlwaysEat());
    }

    private static boolean chargeReady(LocalPlayer player, long now) {
        return charging
                && player != null
                && player.isUsingItem()
                && player.getTicksUsingItem() >= TridentReleasePolicy.REQUIRED_RIPTIDE_USE_TICKS
                && chargeStartedAt >= 0L
                && now - chargeStartedAt >= currentHoldMs;
    }

    private static long holdMs(FlightParams params) {
        long jittered = KickJitter.holdMs(params, rng);
        return jittered > 0L ? jittered
                : Math.max(MINIMUM_LEGAL_RELEASE_MS, (long) params.riptideHoldMs);
    }

    private static long intervalMs(FlightParams params) {
        long jittered = KickJitter.intervalMs(params, rng);
        return jittered > 0L ? jittered : Math.max(MINIMUM_LEGAL_RELEASE_MS + 100L,
                (long) params.cruiseKickIntervalMs);
    }

    private static double horizontalMps(LocalPlayer player) {
        return Math.hypot(player.getDeltaMovement().x, player.getDeltaMovement().z) * 20.0;
    }
}
