package cn.oleda.find.localflight;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * 飞行中低耐久换翅。只用玩家菜单的 SWAP，不使用 cursor、丢弃或 QUICK_MOVE。
 * 快捷栏备翅直接与胸甲槽原子互换；背包备翅经非主手、非三叉戟快捷栏分三阶段搬运。
 * 每个阶段回验所有相关槽位后才继续；拒绝/改槽/开容器立即退出，不盲点逆操作。
 */
public final class ElytraSwap {
    private static final long CHECK_INTERVAL_MS = 2_000L;
    private static final long SETTLE_MS = 400L;
    private static final long FAILURE_BACKOFF_MS = 10_000L;
    private static final int MAX_FAILURES = 3;
    private static final int CHEST_SLOT = 6;
    private static final int HOTBAR_START = 36;
    public static final double SWAP_PCT = 0.15;
    public static final double SPARE_MIN_PCT = 0.10;
    public static final double MIN_GROUND_CLEARANCE = 30.0;

    private static LocalPlayer owner;
    private static Transaction transaction = new Transaction();
    private static long lastReopenAt;

    private ElytraSwap() {}

    /** 取消在途操作，但不能由飞行复位擦掉失败退避和玩家会话失败预算。 */
    public static void reset() {
        transaction.reset(System.currentTimeMillis());
    }

    public static String diagnosticStatus() {
        return transaction.status;
    }

    public static boolean tick(LocalPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        if (player == null || player.level() == null || mc == null || mc.gameMode == null) return false;
        if (owner != player) {
            owner = player;
            transaction = new Transaction();
        }
        String before = transaction.status;
        boolean changed = transaction.tick(new InventoryAccess() {
            @Override
            public boolean safe() {
                // The flight mask is our passive overlay; all interactive screens still block.
                return !player.isDeadOrDying() && (mc.screen == null || mc.screen instanceof TakeoffMask)
                        && player.containerMenu == player.inventoryMenu
                        && player.inventoryMenu.getCarried().isEmpty();
            }

            @Override
            public boolean canStart() {
                return player.isFallFlying() && !player.isInWater()
                        && player.getY() - groundY(player) >= MIN_GROUND_CLEARANCE;
            }

            @Override
            public int selectedSlot() { return player.getInventory().getSelectedSlot(); }

            @Override
            public ItemStack stack(int menuSlot) { return player.inventoryMenu.getSlot(menuSlot).getItem(); }

            @Override
            public boolean canSwap(int menuSlot, int button) {
                if (!safe() || button < 0 || button > 8 || button == selectedSlot()) return false;
                var target = player.inventoryMenu.getSlot(menuSlot);
                var buffer = player.inventoryMenu.getSlot(HOTBAR_START + button);
                ItemStack incoming = buffer.getItem();
                ItemStack outgoing = target.getItem();
                return target.mayPickup(player) && buffer.mayPickup(player)
                        && (incoming.isEmpty() || (target.mayPlace(incoming)
                            && incoming.getCount() <= target.getMaxStackSize(incoming)))
                        && (outgoing.isEmpty() || (buffer.mayPlace(outgoing)
                            && outgoing.getCount() <= buffer.getMaxStackSize(outgoing)));
            }

            @Override
            public void swap(int menuSlot, int button) {
                mc.gameMode.handleInventoryMouseClick(player.inventoryMenu.containerId,
                        menuSlot, button, ClickType.SWAP, player);
            }

            @Override
            public void reopen() {
                long now = System.currentTimeMillis();
                // Never force a restart for a failed/no-op click or an already open elytra.
                if (!player.onGround() && !player.isInWater() && !player.isFallFlying()
                        && now - lastReopenAt >= 200L) {
                    player.startFallFlying();
                    player.connection.send(new ServerboundPlayerCommandPacket(player,
                            ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
                    lastReopenAt = now;
                }
            }
        }, System.currentTimeMillis());
        if (!before.equals(transaction.status)) {
            System.out.println("[Oleda][localflight] 换翅状态=" + transaction.status);
        }
        return changed;
    }

    /** Production container boundary: indices here are menu slots, never inventory indices. */
    interface InventoryAccess {
        boolean safe();
        boolean canStart();
        int selectedSlot();
        ItemStack stack(int menuSlot);
        boolean canSwap(int menuSlot, int button);
        void swap(int menuSlot, int button);
        void reopen();
    }

    static final class Transaction {
        private enum Stage { NONE, STAGED, EQUIPPED, RESTORED }
        private Stage stage = Stage.NONE;
        private int sourceSlot = -1;
        private int bufferButton = -1;
        private int selectedBefore;
        private boolean staged;
        private ItemStack worn = ItemStack.EMPTY;
        private ItemStack spare = ItemStack.EMPTY;
        private ItemStack buffer = ItemStack.EMPTY;
        private long settleAt;
        private long nextCheckAt;
        private int failures;
        private String status = "idle";

        boolean tick(InventoryAccess inventory, long now) {
            if (stage != Stage.NONE) {
                if (!inventory.safe() || inventory.selectedSlot() != selectedBefore) {
                    fail(now, "menu/cursor/selection changed");
                    return false;
                }
                if (now < settleAt) return false;
                if (!expected(inventory)) {
                    fail(now, "slot verification failed");
                    return false;
                }
                if (stage == Stage.STAGED) {
                    if (!inventory.canStart()) {
                        fail(now, "flight clearance changed");
                        return false;
                    }
                    return send(inventory, CHEST_SLOT, Stage.EQUIPPED, now);
                }
                if (stage == Stage.EQUIPPED) {
                    // Both new chest and displaced old chest have now been observed.
                    inventory.reopen();
                    if (staged) return send(inventory, sourceSlot, Stage.RESTORED, now);
                }
                clearPending();
                failures = 0;
                nextCheckAt = Math.max(nextCheckAt, now + CHECK_INTERVAL_MS);
                status = "verified";
                return true;
            }
            if (failures >= MAX_FAILURES || now < nextCheckAt) return false;
            nextCheckAt = now + CHECK_INTERVAL_MS;
            if (!inventory.safe() || !inventory.canStart()) return false;
            ItemStack chest = inventory.stack(CHEST_SLOT);
            if (chest.isEmpty() || !GearCheck.isElytraStack(chest) || chest.getCount() != 1
                    || pct(chest) > SWAP_PCT) return false;
            selectedBefore = inventory.selectedSlot();
            if (selectedBefore < 0 || selectedBefore > 8) return false;
            double best = Math.max(SPARE_MIN_PCT, pct(chest));
            for (int slot = 9; slot <= 44; slot++) {
                if (slot == HOTBAR_START + selectedBefore) continue;
                ItemStack candidate = inventory.stack(slot);
                if (candidate.isEmpty() || candidate.getCount() != 1 || !GearCheck.isElytraStack(candidate)
                        || pct(candidate) <= best) continue;
                // If two otherwise identical stacks differ only within the wear
                // allowance, a rejected click plus mending is observationally ambiguous.
                if (ItemStack.matchesIgnoringComponents(candidate, chest, component -> component == DataComponents.DAMAGE)
                        && Math.abs(candidate.getDamageValue() - chest.getDamageValue()) <= 8) continue;
                int button = slot >= HOTBAR_START ? slot - HOTBAR_START : findBuffer(inventory, slot);
                if (button < 0 || !inventory.canSwap(slot >= HOTBAR_START ? CHEST_SLOT : slot, button)) continue;
                best = pct(candidate);
                sourceSlot = slot;
                bufferButton = button;
            }
            if (sourceSlot < 0) return false;
            worn = chest.copy();
            spare = inventory.stack(sourceSlot).copy();
            staged = sourceSlot < HOTBAR_START;
            buffer = inventory.stack(HOTBAR_START + bufferButton).copy();
            return send(inventory, staged ? sourceSlot : CHEST_SLOT,
                    staged ? Stage.STAGED : Stage.EQUIPPED, now);
        }

        private int findBuffer(InventoryAccess inventory, int source) {
            // Prefer an empty slot; full inventories may use a reversible non-trident buffer.
            for (int pass = 0; pass < 2; pass++) {
                for (int button = 0; button < 9; button++) {
                    ItemStack stack = inventory.stack(HOTBAR_START + button);
                    if (button == selectedBefore || stack.is(Items.TRIDENT)
                            || (pass == 0 && !stack.isEmpty())) continue;
                    if (inventory.canSwap(source, button)) return button;
                }
            }
            return -1;
        }

        private boolean expected(InventoryAccess inventory) {
            ItemStack chest = inventory.stack(CHEST_SLOT);
            ItemStack hotbar = inventory.stack(HOTBAR_START + bufferButton);
            ItemStack source = inventory.stack(sourceSlot);
            return switch (stage) {
                case STAGED -> sameWorn(chest, worn) && ItemStack.matches(hotbar, spare)
                        && ItemStack.matches(source, buffer);
                case EQUIPPED -> sameWorn(chest, spare) && pct(chest) > pct(worn)
                        && sameDisplaced(hotbar, worn) && (!staged || ItemStack.matches(source, buffer));
                case RESTORED -> sameWorn(chest, spare) && pct(chest) > pct(worn)
                        && ItemStack.matches(hotbar, buffer) && sameDisplaced(source, worn);
                default -> false;
            };
        }

        private boolean send(InventoryAccess inventory, int slot, Stage next, long now) {
            if (!inventory.safe() || !inventory.canSwap(slot, bufferButton)
                    || inventory.stack(HOTBAR_START + bufferButton).is(Items.TRIDENT)) {
                fail(now, "swap precondition changed");
                return false;
            }
            stage = next;
            settleAt = now + SETTLE_MS;
            status = next.name();
            try {
                // One click per stage. SWAP is not idempotent: a blind retry would undo success.
                inventory.swap(slot, bufferButton);
            } catch (RuntimeException e) {
                fail(now, "click failed: " + e.getClass().getSimpleName());
            }
            return false;
        }

        void reset(long now) {
            if (stage != Stage.NONE) fail(now, "cancelled");
        }

        private void fail(long now, String reason) {
            failures++;
            nextCheckAt = Math.max(nextCheckAt, now + FAILURE_BACKOFF_MS);
            clearPending();
            status = (failures >= MAX_FAILURES ? "exhausted" : "backoff") + ":" + reason;
        }

        private void clearPending() {
            stage = Stage.NONE;
            sourceSlot = -1;
            bufferButton = -1;
            worn = spare = buffer = ItemStack.EMPTY;
        }

        private static boolean sameDisplaced(ItemStack actual, ItemStack expected) {
            // A rejected click leaves the pristine spare here. Ignoring DAMAGE
            // alone would mistake identical vanilla elytras (plus chest mending) for a swap.
            return sameWorn(actual, expected)
                    && Math.abs(actual.getDamageValue() - expected.getDamageValue()) <= 4;
        }

        private static boolean sameWorn(ItemStack actual, ItemStack expected) {
            // Airborne wear/mending can change DAMAGE during the settle window, not item identity.
            return ItemStack.matches(actual, expected)
                    || (!expected.isEmpty() && GearCheck.isElytraStack(expected)
                    && ItemStack.matchesIgnoringComponents(actual, expected, component -> component == DataComponents.DAMAGE));
        }
    }

    private static double pct(ItemStack stack) {
        int max = stack.getMaxDamage();
        return max <= 0 ? 1.0 : (double) (max - stack.getDamageValue()) / max;
    }

    private static double groundY(LocalPlayer player) {
        try {
            return player.level().getHeight(Heightmap.Types.MOTION_BLOCKING,
                    Mth.floor(player.getX()), Mth.floor(player.getZ()));
        } catch (RuntimeException e) {
            return player.getY(); // Unknown clearance is not permission to change equipment.
        }
    }
}
