package com.shermansplanet.otherverse.binding;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import com.shermansplanet.otherverse.Otherverse;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.*;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

import java.util.*;

/**
 * Lets a mob right-click blocks and use items as a player would, by puppeting a fake player that stands in for it.
 * The fake player is shared per level and is set up from the mob's state before every action, then the results
 * (items, effects, movement, item cooldowns) are copied back onto the mob.
 */
@Mod.EventBusSubscriber(modid = Otherverse.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public class MobItemUser {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final GameProfile PROFILE = new GameProfile(UUID.fromString("6f1c2b3e-8a4d-4c1e-9f7a-0e5d3c2b1a90"), "[Otherverse]");
    /**
     * Held items whose use duration is effectively endless (bows, tridents, shields) are released after this many ticks.
     */
    private static final int MAX_RELEASE_HOLD_TICKS = 30;

    private static final Map<ServerLevel, UserPlayer> players = new HashMap<>();
    private static UserPlayer actingPlayer;
    private static Mob actingMob;

    /**
     * @param consumed   whether the interaction was consumed
     * @param holdTicks  if positive, the item must be held for this many ticks and then finished with {@link #finishUsing}
     * @param finishes   whether finishing completes the item's use (food, drink) rather than releasing it (bows)
     */
    public record UseResult(boolean consumed, int holdTicks, boolean finishes) {
        static final UseResult FAILED = new UseResult(false, 0, false);
    }

    private static class UserPlayer extends FakePlayer {
        private final Map<Item, Integer> startedCooldowns = new HashMap<>();

        UserPlayer(ServerLevel level) {
            super(level, PROFILE);
            setSilent(true);
        }

        @Override
        protected ItemCooldowns createItemCooldowns() {
            return new ItemCooldowns() {
                @Override
                protected void onCooldownStarted(Item item, int ticks) {
                    startedCooldowns.put(item, ticks);
                }
            };
        }
    }

    /**
     * The face of the target block on the side the mob is standing on, based on the block its feet are in.
     */
    public static Direction getClickedFace(Mob mob, BlockPos target) {
        BlockPos feet = mob.blockPosition();
        int dx = feet.getX() - target.getX();
        int dz = feet.getZ() - target.getZ();
        if (feet.getY() > target.getY() || (dx == 0 && dz == 0 && feet.getY() == target.getY())) return Direction.UP;
        if (dx == 0 && dz == 0) return Direction.DOWN;
        return Direction.getNearest(dx, 0, dz);
    }

    public static Vec3 getClickLocation(BlockPos target, Direction face) {
        return target.getCenter().add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.5));
    }

    /**
     * Right-click with the mob's held item: on the target block from the given face, or into the air if target is null.
     *
     * @param aim the point the mob is aiming at, or null to use the mob's own facing
     */
    public static UseResult use(Mob mob, BoundGoal goal, BlockPos target, Direction face, Vec3 aim) {
        if (!(mob.level() instanceof ServerLevel level)) return UseResult.FAILED;
        var player = setUp(level, mob, aim);
        try {
            var stack = player.getMainHandItem();
            InteractionResult result;
            if (target != null) {
                var hit = new BlockHitResult(getClickLocation(target, face), face, target, false);
                result = player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND, hit);
            } else {
                result = player.gameMode.useItem(player, level, stack, InteractionHand.MAIN_HAND);
            }
            if (!result.consumesAction()) return UseResult.FAILED;
            if (!player.isUsingItem()) return new UseResult(true, 0, false);

            var anim = player.getUseItem().getUseAnimation();
            var duration = Math.max(1, player.getUseItemRemainingTicks());
            var finishes = anim == UseAnim.EAT || anim == UseAnim.DRINK || anim == UseAnim.NONE;
            var holdTicks = finishes ? duration : Mth.clamp(duration - 1, 1, MAX_RELEASE_HOLD_TICKS);
            return new UseResult(true, holdTicks, finishes);
        } catch (RuntimeException e) {
            LOGGER.error("Mob {} failed to use {}", mob, mob.getMainHandItem(), e);
            return UseResult.FAILED;
        } finally {
            tearDown(player, mob, goal);
        }
    }

    /**
     * Complete a use that was started by {@link #use} and held for heldTicks: finishes food and drink, and releases
     * other items (firing bows, throwing tridents, loading crossbows).
     */
    public static boolean finishUsing(Mob mob, BoundGoal goal, Vec3 aim, int heldTicks, boolean finishes) {
        if (!(mob.level() instanceof ServerLevel level)) return false;
        var player = setUp(level, mob, aim);
        try {
            var stack = player.getMainHandItem();
            if (stack.isEmpty()) return false;
            if (finishes) {
                var before = stack.copy();
                var result = ForgeEventFactory.onItemUseFinish(player, before.copy(), 0, stack.finishUsingItem(level, player));
                if (result != stack) player.setItemInHand(InteractionHand.MAIN_HAND, result);
                if (before.getItem() instanceof PotionItem) {
                    // Instant effects (healing, harming) hit the fake player and leave no trace to copy back.
                    for (var effect : PotionUtils.getMobEffects(before)) {
                        if (effect.getEffect().isInstantenous()) {
                            effect.getEffect().applyInstantenousEffect(null, null, mob, effect.getAmplifier(), 1.0);
                        }
                    }
                }
            } else {
                var timeLeft = stack.getUseDuration() - heldTicks;
                if (!ForgeEventFactory.onUseItemStop(player, stack, timeLeft)) {
                    stack.releaseUsing(level, player, timeLeft);
                }
            }
            return true;
        } catch (RuntimeException e) {
            LOGGER.error("Mob {} failed to finish using {}", mob, mob.getMainHandItem(), e);
            return false;
        } finally {
            tearDown(player, mob, goal);
        }
    }

    private static UserPlayer setUp(ServerLevel level, Mob mob, Vec3 aim) {
        var player = players.computeIfAbsent(level, UserPlayer::new);
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.selected = 0;
        // Set slots directly rather than through setItemSlot, so equipping doesn't make sounds or game events.
        inventory.items.set(0, mob.getItemBySlot(EquipmentSlot.MAINHAND));
        inventory.offhand.set(0, mob.getItemBySlot(EquipmentSlot.OFFHAND));
        for (var slot : EquipmentSlot.values()) {
            if (slot.getType() == EquipmentSlot.Type.ARMOR) {
                inventory.armor.set(slot.getIndex(), mob.getItemBySlot(slot));
            }
        }

        player.stopUsingItem();
        player.setShiftKeyDown(false);
        player.getFoodData().setFoodLevel(0);
        player.removeAllEffects();
        for (var effect : mob.getActiveEffects()) {
            player.forceAddEffect(new MobEffectInstance(effect), null);
        }
        player.startedCooldowns.clear();

        // Line the player's eyes up with the mob's so projectiles come from the right place.
        var eye = mob.getEyePosition();
        player.setPos(eye.x, eye.y - player.getEyeHeight(), eye.z);
        float yRot, xRot;
        if (aim == null) {
            yRot = mob.getYHeadRot();
            xRot = mob.getXRot();
        } else {
            var diff = aim.subtract(eye);
            yRot = (float) (Mth.atan2(diff.z, diff.x) * Mth.RAD_TO_DEG) - 90f;
            xRot = (float) -(Mth.atan2(diff.y, diff.horizontalDistance()) * Mth.RAD_TO_DEG);
        }
        player.setYRot(yRot);
        player.setXRot(xRot);
        player.setYHeadRot(yRot);
        player.setYBodyRot(yRot);
        player.yRotO = yRot;
        player.xRotO = xRot;

        actingPlayer = player;
        actingMob = mob;
        return player;
    }

    private static void tearDown(UserPlayer player, Mob mob, BoundGoal goal) {
        actingPlayer = null;
        actingMob = null;
        player.stopUsingItem();

        // Items
        var inventory = player.getInventory();
        BindingManager.setHeldItem(mob, inventory.getItem(0));
        inventory.items.set(0, ItemStack.EMPTY);
        copyEquipmentBack(mob, EquipmentSlot.OFFHAND, inventory.offhand.get(0));
        inventory.offhand.set(0, ItemStack.EMPTY);
        for (var slot : EquipmentSlot.values()) {
            if (slot.getType() == EquipmentSlot.Type.ARMOR) {
                copyEquipmentBack(mob, slot, inventory.armor.get(slot.getIndex()));
                inventory.armor.set(slot.getIndex(), ItemStack.EMPTY);
            }
        }
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var leftover = inventory.removeItemNoUpdate(i);
            if (!leftover.isEmpty()) mob.spawnAtLocation(leftover);
        }

        // Effects
        var after = new HashMap<MobEffect, MobEffectInstance>();
        for (var effect : player.getActiveEffects()) after.put(effect.getEffect(), effect);
        for (var effect : new ArrayList<>(mob.getActiveEffects())) {
            if (!after.containsKey(effect.getEffect())) mob.removeEffect(effect.getEffect());
        }
        for (var effect : after.values()) {
            var current = mob.getEffect(effect.getEffect());
            if (current != null && current.getAmplifier() == effect.getAmplifier() && current.getDuration() == effect.getDuration())
                continue;
            if (current != null) mob.removeEffect(effect.getEffect());
            mob.addEffect(new MobEffectInstance(effect));
        }
        player.removeAllEffects();

        // Movement (e.g. chorus fruit)
        var eye = mob.getEyePosition();
        var moved = player.position().subtract(eye.x, eye.y - player.getEyeHeight(), eye.z);
        if (moved.lengthSqr() > 1e-4) {
            mob.teleportTo(mob.getX() + moved.x, mob.getY() + moved.y, mob.getZ() + moved.z);
        }

        // Cooldowns belong to the mob, not the shared fake player
        var gameTime = mob.level().getGameTime();
        for (var entry : player.startedCooldowns.entrySet()) {
            goal.itemCooldowns.put(entry.getKey(), gameTime + entry.getValue());
            player.getCooldowns().removeCooldown(entry.getKey());
        }
        player.startedCooldowns.clear();
    }

    private static void copyEquipmentBack(Mob mob, EquipmentSlot slot, ItemStack stack) {
        if (mob.getItemBySlot(slot) == stack) return;
        mob.setItemSlot(slot, stack);
        if (!stack.isEmpty()) mob.setGuaranteedDrop(slot);
    }

    /**
     * Projectiles thrown or fired through the fake player belong to the mob.
     */
    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (actingPlayer == null || actingMob == null) return;
        if (event.getEntity() instanceof Projectile projectile && !(projectile instanceof FishingHook)
                && projectile.getOwner() == actingPlayer) {
            projectile.setOwner(actingMob);
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) players.remove(level);
    }
}
