package com.shermansplanet.otherverse.binding;

import com.google.common.collect.ImmutableList;
import com.mojang.logging.LogUtils;
import com.shermansplanet.otherverse.OtherversePacketHandler;
import com.shermansplanet.otherverse.PracticeWorldManager;
import com.shermansplanet.otherverse.demesnes.DemesnesManager;
import com.shermansplanet.otherverse.diagrams.BlockFocus;
import com.shermansplanet.otherverse.diagrams.ChalkCircle;
import com.shermansplanet.otherverse.diagrams.DiagramManager;
import com.shermansplanet.otherverse.diagrams.IFocus;
import com.shermansplanet.otherverse.familiar.FaceSetter;
import com.shermansplanet.otherverse.familiar.FamiliarManager;
import com.shermansplanet.otherverse.others.TyphloticJellyfish;
import com.shermansplanet.otherverse.registries.OtherverseItems;
import com.shermansplanet.otherverse.spirits.Spirits;
import com.shermansplanet.otherverse.sympathy.SympathyManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RangedAttackGoal;
import net.minecraft.world.entity.ai.goal.SwellGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.*;

public class BoundGoal extends Goal {

    private static final String REMEMBERED_BLOCKS = "remembered_blocks";

    private Mob mob;
    private BindingInfo binding;
    private static final Logger LOGGER = LogUtils.getLogger();
    private final int bindingWearInterval;
    public int cooldown = 0;
    private int currentMode = 0;
    public Player practitioner;
    protected boolean isAttacking;
    private boolean isPartOfSwarm;
    private boolean isLoyaltyBound;
    public int nextTick = 0;
    public boolean isTamed;
    public int range = 8;
    private boolean needsToScanArea;
    public float speedModifier = 1f;
    private boolean shouldMoveToPractitioner = false;

    public BoundGoal(Mob m, BindingInfo binding) {
        mob = m;
        currentMode = mob.getPersistentData().contains("familiar_mode") ? mob.getPersistentData().getInt("familiar_mode") : 2;
        if (currentMode == 2) BindingManager.stopAttacking(mob, true);
        if (!mob.getPersistentData().contains(REMEMBERED_BLOCKS)) {
            mob.getPersistentData().put(REMEMBERED_BLOCKS, new CompoundTag());
        }
        if (mob.getType() == EntityType.VILLAGER) speedModifier = 0.5f;
        if (mob instanceof Warden w) {
            w.getBrain().setMemoryWithExpiry(MemoryModuleType.DIG_COOLDOWN, Unit.INSTANCE, 120000L);
        }
        this.binding = binding;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.TARGET));
        bindingWearInterval = BindingManager.getBindingWearInterval(mob.getMaxHealth(), binding == null || binding.isPositive);
    }

    @Override
    public boolean canUse() {
        return true;
    }

    @Override
    public boolean isInterruptable() {
        return false;
    }

    @Override
    public void start() {
        stopNav();
        mob.targetSelector.disableControlFlag(Flag.TARGET);
    }

    public boolean requiresUpdateEveryTick() {
        return true;
    }

    public HashSet<Item> itemDropDenyList = new HashSet<>();
    public boolean takesAll;
    /**
     * Game time at which each item's use cooldown (e.g. ender pearls) ends for this mob.
     */
    public final HashMap<Item, Long> itemCooldowns = new HashMap<>();

    public boolean isOnItemCooldown(Item item) {
        var end = itemCooldowns.get(item);
        if (end == null) return false;
        if (mob.level().getGameTime() < end) return true;
        itemCooldowns.remove(item);
        return false;
    }

    public void switchToDecider(ContractDecider decider) {
        currentDecider = decider;
        currentTask = null;
        needsToScanArea = false;
        for (ContractTask task : currentDecider.tasks) {
            if (task.positionFilters.isEmpty() && task.corner0 == null && !task.isTargetlessUse()) {
                needsToScanArea = true;
                break;
            }
        }
    }

    public void toggleFamiliarBehavior() {
        getPractitioner();
        if (rootDecider == null) {
            currentMode = (currentMode % 2) + 1;
        } else {
            currentMode = (currentMode + 1) % 3;
        }
        if (currentMode == 2) BindingManager.stopAttacking(mob, true);
        mob.getPersistentData().putInt("familiar_mode", currentMode);
        displayFamiliarMode();
    }

    private void getPractitioner() {
        if (practitioner != null) return;
        var playerName = isLoyaltyBound ? mob.getPersistentData().getString("practitioner_loyalty") : FamiliarManager.getPractitionerForFamiliar(mob);
        if (playerName.isEmpty()) playerName = mob.getPersistentData().getString("last_bound_by");
        for (var player : mob.level().players()) {
            if (!player.getGameProfile().getName().equals(playerName)) continue;
            practitioner = player;
            break;
        }
    }

    private void displayFamiliarMode() {
        var name = (mob.hasCustomName() ? mob.getCustomName() : mob.getType().getDescription()).copy();
        var atk = mob.getAttribute(Attributes.ATTACK_DAMAGE);
        var s = switch (currentMode) {
            case 0 -> "otherverse.familiar_mode.contract";
            case 1 ->
                    (atk == null || atk.getValue() < 0.5f) ? "otherverse.familiar_mode.follow" : "otherverse.familiar_mode.follow_attack";
            case 2 -> "otherverse.familiar_mode.stay";
            default -> throw new IllegalStateException("Unexpected value: " + currentMode);
        };
        getPractitioner();
        if (practitioner != null) {
            practitioner.displayClientMessage(Component.translatable(s, name), true);
        }
    }

    public void tetherToPlayer(ServerPlayer player, boolean isPartOfSwarm) {
        practitioner = player;
        currentMode = 1;
        mob.getPersistentData().putInt("familiar_mode", currentMode);
        this.isPartOfSwarm = isPartOfSwarm;
        this.isLoyaltyBound = true;
        if (player == null) cooldown = 60;
    }

    public void loadUnboundContract() {
        isTamed = true;
        applyContract(mob.getPersistentData().getCompound("unbound_contract"));
        cooldown = 1060;
    }

    public class ContractDecider {
        public List<ContractTask> tasks = new ArrayList<>();
        public ContractDecider fallback = null;
    }

    private ContractDecider currentDecider = null;
    public ContractDecider rootDecider = null;
    private ContractTask currentTask = null;
    private int lookIndex;

    public void tick() {
        if (!PracticeWorldManager.worldSetUp) return;
        if (!(mob.level() instanceof ServerLevel)) return;
        if (FamiliarManager.isFamiliar(mob)) {
            if (FamiliarManager.fishingMobs.contains(mob.getType())) {
                goFish();
            } else if (mob.getType() == EntityType.SHEEP) {
                makeDye();
            }
        }
        var held = BindingManager.getHeldItem(mob);
        if (held.is(OtherverseItems.SPINDLE_BLOODY.get())) {
            subdueTarget(held);
        } else if (currentMode == 1) {
            followPlayer();
        } else if (currentMode == 2) {
            stopNav();
        } else if (currentMode == 0) {
            if (currentDecider == null) {
                stopNav();
            } else {
                tickContract();
                if (isTamed && cooldown == 1000) {
                    cooldown = 0;
                    OtherversePacketHandler.INSTANCE.send(PacketDistributor.ALL.noArg(),
                            new BindingUpdateMessage(mob, BindingUpdateMessage.BindingUpdateType.CONTRACT, mob.getPersistentData(), BindingUpdateMessage.BindingType.UNBOUND, true));
                }
            }
        }
        mob.getBrain().setActiveActivityToFirstValid(ImmutableList.of(isAttacking ? Activity.FIGHT : Activity.IDLE));
        if (!held.isEmpty() && mob.level().getGameTime() % 20 == Mth.abs(mob.getId()) % 20 && mob.getHealth() > 1) {
            SympathyManager.tryBloodMend(mob, held);
        }
        if (FamiliarManager.isFamiliar(mob) || isLoyaltyBound || isTamed || mob instanceof TamableAnimal ta && ta.isTame())
            return;
        if (mob.level().getGameTime() % (20L * bindingWearInterval) != 0) {
            return;
        }
        var level = binding.getLocalLevel();
        var demesne = DemesnesManager.getData(level, binding.position);
        if (demesne != null && demesne.getPerkLevel(DemesnesManager.DemesnePerk.CAGE) > 0) return;
        if (!level.isLoaded(binding.position)) {
            LOGGER.info("BREAKING BINDING BECAUSE {}:{} IS NOT LOADED", level.dimension(), binding.position);
            BindingManager.breakBinding(binding);
            return;
        }
        BlockFocus bindingFocus = DiagramManager.getOrCreateLevelData(level).allBlockFoci.get(binding.position);

        if (bindingFocus == null) {
            LOGGER.info("FOCUS NOT FOUND");
            BindingManager.breakBinding(binding);
            return;
        }

        if (!BindingManager.drainsBindings((EntityType<? extends LivingEntity>) mob.getType(), binding.isPositive)) {
            return;
        }

        List<IFocus> foci = new ArrayList<>();

        int SPIRIT_DRAIN = BindingManager.getSpiritDrain(mob.getMaxHealth());

        var influenceItems = new ArrayList<IFocus>();
        BindingManager.fillInfluenceRecursive(mob, bindingFocus, influenceItems, new HashSet<>());
        var visitedMobs = new HashSet<Integer>();
        for (var influence : influenceItems) {
            ItemStack itemStack = influence.getItem();
            if (MobBindingInfluenceUtils.GetInfluence(mob, influence, visitedMobs) * (binding.isPositive ? 1 : -1) >= 0) {
                continue;
            }
            if (itemStack.hasTag()) {
                var tag = itemStack.getTag();
                var isTablet = tag.contains("linked_position_x");
                if (isTablet || itemStack.getTag().contains("hallow")) {
                    var spiritType = Spirits.spiritsByLabel.get(isTablet ? tag.getString("spirit_type") : tag.getCompound("hallow").getString("spirit_type"));
                    var spent = influence.drainHallow(spiritType, SPIRIT_DRAIN, true, true);
                    if (spent < SPIRIT_DRAIN) continue;
                }
            }
            foci.add(influence);
        }

        if (foci.isEmpty()) {
            BindingManager.breakBinding(binding);
            return;
        }

        IFocus mostUniqueFocus = getMostUniqueFocus(foci);

        ItemStack mostUniqueItem = mostUniqueFocus.getItem();
        if (mostUniqueItem.hasTag() && (mostUniqueItem.getTag().contains("hallow") || mostUniqueItem.getTag().contains("linked_position_x"))) {
            var tag = mostUniqueItem.getTag();
            var isTablet = tag.contains("linked_position_x");
            mostUniqueFocus.drainHallow(Spirits.spiritsByLabel.get((isTablet ? tag : tag.getCompound("hallow")).getString("spirit_type")), SPIRIT_DRAIN, true, false);
        } else if (mostUniqueItem.getItem() instanceof IdolItem) {
            BindingOrFleshbinding binding = null;
            if (mostUniqueFocus instanceof ChalkCircle cc) {
                binding = new BindingOrFleshbinding(cc);
            } else {
                BindingInfo bindingInfo = DiagramManager.getOrCreateLevelData(level).bindingsByPosition.get(mostUniqueFocus.getPos());
                if (bindingInfo == null || bindingInfo.mob == null) {
                    LOGGER.debug("NULL BINDING INFO");
                } else {
                    binding = new BindingOrFleshbinding(bindingInfo);
                    bindingInfo.mob.hurt(level.damageSources().fellOutOfWorld(), SPIRIT_DRAIN);
                }
            }
            if (binding != null) binding.changeHealth(-SPIRIT_DRAIN, level);
        } else {
            mostUniqueFocus.drainItem();
        }

        BlockPos bp = mostUniqueFocus.getPos();
        for (int i = 0; i < 10; ++i) {
            level.sendParticles(ParticleTypes.POOF, bp.getX() + 0.5, bp.getY() + 0.25, bp.getZ() + 0.5,
                    1, 0, 0, 0, 0.15);
        }

        LOGGER.debug("ACTIVATING DIAGRAM: BINDING WEAR");
        DiagramManager.markDiagramActive(level, bindingFocus.getDiagram());
    }

    private void subdueTarget(ItemStack held) {
        if (!(mob.level() instanceof ServerLevel sl)) return;
        var target = SympathyManager.getEntityByUniqueId(held.getTag().getString("sympathy_target"), sl);
        if (target == null || (target instanceof Mob m && (m.isDeadOrDying() || m.isRemoved()))) {
            ItemEntity itementity = new ItemEntity(sl,
                    mob.getX(0.5f), mob.getY(0.5f), mob.getZ(0.5f),
                    held.copy());
            itementity.setDefaultPickUpDelay();
            sl.addFreshEntity(itementity);
            BindingManager.setHeldItem(mob, ItemStack.EMPTY);
            return;
        }
        if (!(target instanceof Mob targetMob)) return;
        if (targetMob.getHealth() > mob.getHealth() / 2) {
            if (!isAttacking || mob.getTarget() != targetMob) {
                BindingManager.forceAttack(mob, targetMob);
                isAttacking = true;
            }
            return;
        }
        if (isAttacking) {
            BindingManager.stopAttacking(mob, false);
            isAttacking = false;
        }
        if (!mob.getBoundingBox().inflate(1).intersects(targetMob.getBoundingBox().inflate(1))) {
            moveTo(targetMob, speedModifier);
            return;
        }
        stopNav(targetMob);
        BindingManager.stopAttacking(targetMob, false);
        if (practitioner == null) {
            getPractitioner();
            if (practitioner == null) return;
        }
        moveTo(practitioner, speedModifier * 0.5f);
        var diff = mob.position().subtract(targetMob.position()).normalize().scale(0.03f);
        var d1 = targetMob.position().subtract(mob.position()).normalize();
        var d2 = practitioner.position().subtract(mob.position()).normalize();
        var dot = d1.dot(d2);
        if (dot < 0) {
            if (dot < -0.5f) {
                targetMob.push(diff.x, diff.y, diff.z);
                moveTo(mob, 1);
            }
        } else {
            targetMob.push(diff.z, diff.y, -diff.x);
        }
    }

    @Nullable
    private static IFocus getMostUniqueFocus(List<IFocus> foci) {
        HashMap<Item, Integer> itemCounts = new HashMap<>();

        for (IFocus focus : foci) {
            Item item = focus.getItem().getItem();
            if (!itemCounts.containsKey(item)) {
                itemCounts.put(item, 0);
            }
            itemCounts.put(item, itemCounts.get(item) + 1);
        }

        IFocus mostUniqueFocus = null;
        int lowest = Integer.MAX_VALUE;
        for (IFocus focus : foci) {
            Item item = focus.getItem().getItem();
            int count = itemCounts.get(item);
            if (count < lowest) {
                mostUniqueFocus = focus;
                lowest = count;
            }
        }
        return mostUniqueFocus;
    }

    private void makeDye() {
        if (mob.level().getGameTime() % 200 != 0 || !(mob.level() instanceof ServerLevel sl)) return;
        if (!BindingManager.getHeldItem(mob).isEmpty()) return;
        var dyeItem = switch (((Sheep) mob).getColor()) {
            case WHITE -> Items.WHITE_DYE;
            case ORANGE -> Items.ORANGE_DYE;
            case MAGENTA -> Items.MAGENTA_DYE;
            case LIGHT_BLUE -> Items.LIGHT_BLUE_DYE;
            case YELLOW -> Items.YELLOW_DYE;
            case LIME -> Items.LIME_DYE;
            case PINK -> Items.PINK_DYE;
            case GRAY -> Items.GRAY_DYE;
            case LIGHT_GRAY -> Items.LIGHT_GRAY_DYE;
            case CYAN -> Items.CYAN_DYE;
            case PURPLE -> Items.PURPLE_DYE;
            case BLUE -> Items.BLUE_DYE;
            case BROWN -> Items.BROWN_DYE;
            case GREEN -> Items.GREEN_DYE;
            case RED -> Items.RED_DYE;
            case BLACK -> Items.BLACK_DYE;
        };
        BindingManager.setHeldItem(mob, dyeItem.getDefaultInstance());
    }

    private void goFish() {
        if (mob.level().getGameTime() % 20 != 0 || !(mob.level() instanceof ServerLevel sl)) return;
        if (!BindingManager.getHeldItem(mob).isEmpty()) return;
        var FISH_KEY = "fishing_timer";
        var data = mob.getPersistentData();
        if (!data.contains(FISH_KEY)) {
            data.putInt(FISH_KEY, 10);
            return;
        }
        var isPiglin = mob.getType() == EntityType.PIGLIN;
        if (!isPiglin && !mob.isUnderWater()) return;
        var timer = data.getInt(FISH_KEY) - 1;
        if (timer > 0) {
            data.putInt(FISH_KEY, timer);
            return;
        }
        var wait = (isPiglin) ? 20 : 60 * 5;
        data.putInt(FISH_KEY, 10 + mob.getRandom().nextInt(wait));

        List<ItemStack> list = List.of();
        if (practitioner == null) getPractitioner();

        if (isPiglin) {
            LootTable loottable = sl.getServer().getLootData().getLootTable(BuiltInLootTables.PIGLIN_BARTERING);
            list = loottable.getRandomItems(new LootParams.Builder(sl).withParameter(LootContextParams.THIS_ENTITY, mob).create(LootContextParamSets.PIGLIN_BARTER));
        } else if (practitioner != null) {
            var tempFishingHook = new FishingHook(practitioner, mob.level(), 0, 0);
            LootParams.Builder lootcontext$builder = (new LootParams.Builder(sl)).withParameter(LootContextParams.ORIGIN, mob.position()).withParameter(LootContextParams.TOOL, Items.FISHING_ROD.getDefaultInstance())
                    .withParameter(LootContextParams.THIS_ENTITY, tempFishingHook).withLuck(0f);
            lootcontext$builder.withParameter(LootContextParams.KILLER_ENTITY, mob).withParameter(LootContextParams.THIS_ENTITY, tempFishingHook);
            LootTable loottable = sl.getServer().getLootData().getLootTable(BuiltInLootTables.FISHING);
            list = loottable.getRandomItems(lootcontext$builder.create(LootContextParamSets.FISHING));
            tempFishingHook.discard();
        }
        if (list.isEmpty()) return;
        var stack = list.get(0);
        var isFish = stack.is(Items.COD) || stack.is(Items.SALMON) || stack.is(Items.TROPICAL_FISH) || stack.is(Items.PUFFERFISH);
        if (isFish != (mob.getType() == EntityType.SQUID)) return;
        BindingManager.setHeldItem(mob, stack);
    }

    private void followPlayer() {
        cooldown--;
        var limit = isLoyaltyBound ? 6 : 4;
        if (cooldown <= 0) {
            shouldMoveToPractitioner = false;
            cooldown = 10;
            getPractitioner();
            if (practitioner == null) {
                if (isPartOfSwarm) poof();
                return;
            }
            var dist = mob.distanceToSqr(practitioner);
            if (isPartOfSwarm && dist > FamiliarManager.TETHER_DISTANCE * FamiliarManager.TETHER_DISTANCE) {
                poof();
                return;
            }
            if (!isAttacking && (dist > limit * limit)) {
                if (mob instanceof Shulker shulker) {
                    if (dist > 12 * 12) {
                        var pos = FamiliarManager.getSpaceAroundPlayer(practitioner, 16);
                        if (pos != null) {
                            var bp = BlockPos.containing(pos);
                            for (var dir : Direction.values()) {
                                if (mob.level().loadedAndEntityCanStandOnFace(bp.relative(dir), mob, dir.getOpposite())) {
                                    shulker.teleportTo(pos.x, pos.y, pos.z);
                                    ((FaceSetter) shulker).setFace(dir);
                                    break;
                                }
                            }
                        }
                    }
                } else {
                    shouldMoveToPractitioner = true;
                }
            }
        }
        if (practitioner == null) return;
        var targetMob = practitioner.getLastHurtMob();
        if (targetMob == null || targetMob.isDeadOrDying() || targetMob.isRemoved()) {
            targetMob = practitioner.getLastHurtByMob();
        }
        if (targetMob == practitioner) targetMob = null;
        if (targetMob == null || targetMob.isDeadOrDying() || targetMob.isRemoved()) {
            for (var e : mob.level().getEntities(mob, mob.getBoundingBox().inflate(32))) {
                if (!(e instanceof Mob otherMob)) continue;
                if (otherMob.getTarget() == practitioner) {
                    targetMob = otherMob;
                    break;
                }
                if (otherMob.getTarget() == mob) {
                    targetMob = otherMob;
                }
                if (otherMob.getBrain().hasMemoryValue(MemoryModuleType.ATTACK_TARGET)) {
                    var otherMobTarget = otherMob.getBrain().getMemory(MemoryModuleType.ATTACK_TARGET);
                    if (otherMobTarget.isPresent() && otherMobTarget.get() == practitioner) {
                        targetMob = otherMob;
                        break;
                    }
                    if (otherMobTarget.isPresent() && otherMobTarget.get() == mob) {
                        targetMob = otherMob;
                    }
                }
            }
        }
        var shouldAttack = !(targetMob == null || !targetMob.isAttackable() || targetMob.isDeadOrDying() || targetMob.isRemoved());

        if (!shouldAttack) {
            BindingManager.tickOtherGoals(mob);
            BindingManager.stopAttacking(mob, false);
            if (shouldMoveToPractitioner) {
                mob.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(practitioner, 1, limit));
                moveTo(practitioner, speedModifier);
            } else {
                stopNav();
                mob.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            }
            isAttacking = false;
            return;
        }

        startAttacking(targetMob);
    }

    public boolean moveTo(Entity entity, double speed) {
        if (shouldBypassNav(mob)) {
            mob.getMoveControl().setWantedPosition(entity.getX(), entity.getY(), entity.getZ(), speed);
        }
        return mob.getNavigation().moveTo(entity, speed);
    }

    private static boolean shouldBypassNav(Mob mob) {
        var et = mob.getType();
        return et == EntityType.GHAST || et == EntityType.BAT || et == EntityType.PHANTOM;
    }

    public void stopNav() {
        stopNav(mob);
    }

    public static void stopNav(Mob mob) {
        if (shouldBypassNav(mob)) {
            mob.getMoveControl().setWantedPosition(mob.getX(), mob.getY(), mob.getZ(), 0);
        }
        mob.getNavigation().stop();
    }

    public static boolean isAttackGoal(Goal g) {
        if (g instanceof MeleeAttackGoal || g instanceof RangedAttackGoal || g instanceof SwellGoal
                || g instanceof TyphloticJellyfish.JellyfishSeekPotionGoal) return true;
        var name = g.getClass().getName().toLowerCase();
        return name.contains("attack") || name.contains("melee");
    }

    public void startAttacking(LivingEntity targetMob) {
        BindingManager.forceAttack(mob, targetMob);
        isAttacking = true;
    }

    private void poof() {
        if (!(mob.level() instanceof ServerLevel sl)) return;
        var r = mob.level().random;
        for (int i = 0; i < 10; ++i) {
            double d0 = r.nextGaussian() * 0.02D;
            double d1 = r.nextGaussian() * 0.02D;
            double d2 = r.nextGaussian() * 0.02D;
            sl.sendParticles(ParticleTypes.POOF,
                    mob.getRandomX(1.0D),
                    mob.getRandomY(),
                    mob.getRandomZ(1.0D),
                    1, d0, d1, d2, 0.15f);
        }
        mob.discard();
    }

    public void sendDebugMessage(Player entity) {
        var s = new StringBuilder();

        if (currentTask == null) {
            s.append("no task");
        } else {
            currentTask.getDebugMessage(s);
        }
        entity.sendSystemMessage(Component.literal(s.toString()));
    }

    private void tickContract() {
        if (cooldown > 0) cooldown--;
        if (currentTask == null) {
            if (lookAround()) {
                for (var task : currentDecider.tasks) {
                    task.resetLookIndex();
                }
            } else {
                stopNav();
                return;
            }
        }
//        if (--nextTick > 0) return;
//        nextTick = mob.getRandom().nextInt(10) + 5;
        currentTask.tick();
    }

    private static final Direction[][] otherDirections = new Direction[][]{
            new Direction[]{Direction.SOUTH, Direction.EAST},
            new Direction[]{Direction.SOUTH, Direction.EAST},
            new Direction[]{Direction.EAST, Direction.UP},
            new Direction[]{Direction.EAST, Direction.UP},
            new Direction[]{Direction.SOUTH, Direction.UP},
            new Direction[]{Direction.SOUTH, Direction.UP}
    };

    private static final Direction[][] edgeDirections = new Direction[][]{
            new Direction[]{Direction.UP, Direction.SOUTH, Direction.EAST},
            new Direction[]{Direction.UP, Direction.NORTH, Direction.EAST},
            new Direction[]{Direction.UP, Direction.EAST, Direction.SOUTH},
            new Direction[]{Direction.UP, Direction.WEST, Direction.SOUTH},
            new Direction[]{Direction.DOWN, Direction.SOUTH, Direction.EAST},
            new Direction[]{Direction.DOWN, Direction.NORTH, Direction.EAST},
            new Direction[]{Direction.DOWN, Direction.EAST, Direction.SOUTH},
            new Direction[]{Direction.DOWN, Direction.WEST, Direction.SOUTH},
            new Direction[]{Direction.SOUTH, Direction.WEST, Direction.UP},
            new Direction[]{Direction.SOUTH, Direction.EAST, Direction.UP},
            new Direction[]{Direction.NORTH, Direction.WEST, Direction.UP},
            new Direction[]{Direction.NORTH, Direction.EAST, Direction.UP},
    };

    private static final Vec3i[] cornerDirections = new Vec3i[]{
            new Vec3i(1, 1, 1),
            new Vec3i(1, 1, -1),
            new Vec3i(1, -1, 1),
            new Vec3i(1, -1, -1),
            new Vec3i(-1, 1, 1),
            new Vec3i(-1, 1, -1),
            new Vec3i(-1, -1, 1),
            new Vec3i(-1, -1, -1)
    };

    private boolean lookAround() {
        BlockPos basePos = mob.blockPosition();
        if (mob.level().getGameTime() % 20 == mob.getId() % 20) {
            for (ContractTask task : currentDecider.tasks) {
                if (!task.isPossible()) {
                    continue;
                }
                if (task.isTargetlessUse()) {
                    currentTask = task;
                    currentTask.targetPos = null;
                    currentTask.targetMovePos = null;
                    lookIndex = 0;
                    return true;
                }
                for (ContractManager.PositionOrSpindle positionFilter : task.positionFilters) {
                    var pos = positionFilter.getPos(mob.level());
                    var accessFrom = task.isAcceptableTarget(pos, true);
                    if (accessFrom != null) {
                        if (!positionFilter.isPosition) task.spindle = positionFilter;
                        currentTask = task;
                        currentTask.targetMovePos = accessFrom;
                        currentTask.targetPos = pos;
                        lookIndex = 0;
                        return true;
                    }
                }
                if (task.corner0 != null) {
                    var eyePos = mob.getEyePosition();
                    if (task.potentialTargets.isEmpty()) {
                        var corner0 = task.corner0.getPos(mob.level());
                        var corner1 = task.corner1.getPos(mob.level());
                        var minCorner = new Vec3i(Math.min(corner0.getX(), corner1.getX()), Math.min(corner0.getY(), corner1.getY()), Math.min(corner0.getZ(), corner1.getZ()));
                        var maxCorner = new Vec3i(Math.max(corner0.getX(), corner1.getX()), Math.max(corner0.getY(), corner1.getY()), Math.max(corner0.getZ(), corner1.getZ()));
                        for (int x = minCorner.getX(); x <= maxCorner.getX(); x++) {
                            for (int y = minCorner.getY(); y <= maxCorner.getY(); y++) {
                                for (int z = minCorner.getZ(); z <= maxCorner.getZ(); z++) {
                                    task.potentialTargets.add(new BlockPos(x, y, z));
                                }
                            }
                        }
                        task.potentialTargets.sort(Comparator.comparingDouble(bp -> eyePos.distanceToSqr(new Vec3(bp.getX() + 0.5f, bp.getY() + 0.5f, bp.getZ() + 0.5f))));
                    } else {
                        for (var i = 0; i < 128; i++) {
                            var index = task.lookIndex + i;
                            if (index >= task.potentialTargets.size()) {
                                task.resetLookIndex();
                                break;
                            }
                            var target = task.potentialTargets.get(index);
                            var accessFrom = task.isAcceptableTarget(target, true);
                            if (accessFrom == null) continue;
                            currentTask = task;
                            currentTask.targetMovePos = accessFrom;
                            currentTask.targetPos = target;
                            return true;
                        }
                        task.lookIndex += 8;
                    }
                }
                if (task.taskType == ContractTask.TaskType.TAKE) {
                    var pair = task.getClosestReachableDroppedItem();
                    if (pair.getFirst() != null) {
                        currentTask = task;
                        currentTask.targetItem = pair.getFirst();
                        currentTask.targetMovePos = pair.getSecond();
                        currentTask.isTakingFromGround = true;
                        lookIndex = 0;
                        return true;
                    }
                } else if (task.taskType == ContractTask.TaskType.ATTACK) {
                    LivingEntity le = task.getClosestValidLivingTarget();
                    if (le != null) {
                        currentTask = task;
                        currentTask.targetMob = le;
                        lookIndex = 0;
                        return true;
                    }
                }
                var rememberedBlocks = mob.getPersistentData().getCompound(REMEMBERED_BLOCKS);
                if (rememberedBlocks.contains(task.taskId)) {
                    var ints = rememberedBlocks.getIntArray(task.taskId);
                    var pos = new BlockPos(ints[0], ints[1], ints[2]);
                    var accessFrom = task.isAcceptableTarget(pos, false);
                    if (accessFrom != null) {
                        currentTask = task;
                        currentTask.targetMovePos = accessFrom;
                        currentTask.targetPos = pos;
                        lookIndex = 0;
                        return true;
                    }
                }
            }
            if (!needsToScanArea) {
                return onCannotStartTask();
            }
        }
        if (needsToScanArea) {
            for (int i = 0; i < 256; i++) {
                int shellIndex = Mth.floor((Math.pow(lookIndex, 1f / 3f) + 1) / 2);
                if (shellIndex > range) {
                    lookIndex = 0;
                    return onCannotStartTask();
                }
                BlockPos lookOffset = BlockPos.ZERO;
                if (shellIndex > 0) {
                    int priorSideLength = shellIndex * 2 - 1;
                    int indexWithinShell = lookIndex - (int) Math.pow(priorSideLength, 3);
                    int priorSquareArea = (int) Math.pow(priorSideLength, 2);
                    if (indexWithinShell < priorSquareArea * 6) {
                        var squareIndex = (int) (indexWithinShell / priorSquareArea);
                        var direction = Direction.values()[squareIndex];
                        var indexWithinSquare = indexWithinShell - squareIndex * priorSquareArea;
                        lookOffset = lookOffset.relative(direction, shellIndex)
                                .relative(otherDirections[squareIndex][0], indexWithinSquare / priorSideLength - priorSideLength / 2)
                                .relative(otherDirections[squareIndex][1], indexWithinSquare % priorSideLength - priorSideLength / 2);
                    } else if (indexWithinShell < priorSquareArea * 6 + priorSideLength * 12) {
                        indexWithinShell -= priorSquareArea * 6;
                        var edgeIndex = indexWithinShell / priorSideLength;
                        var edgeDirection = edgeDirections[edgeIndex];
                        lookOffset = lookOffset
                                .relative(edgeDirection[0], priorSideLength / 2 + 1)
                                .relative(edgeDirection[1], priorSideLength / 2 + 1)
                                .relative(edgeDirection[2], indexWithinShell - edgeIndex * priorSideLength - priorSideLength / 2);
                    } else {
                        indexWithinShell -= priorSquareArea * 6 + priorSideLength * 12;
                        lookOffset = new BlockPos(cornerDirections[indexWithinShell].multiply(priorSideLength / 2 + 1));
                    }
                }
                BlockPos pos = basePos.offset(lookOffset);
                for (ContractTask task : currentDecider.tasks) {
                    if (task.positionFilters.isEmpty() && task.corner0 == null && !task.isTargetlessUse() && task.isPossible()) {
                        var accessFrom = task.isAcceptableTarget(pos, false);
                        if (accessFrom != null) {
                            currentTask = task;
                            currentTask.targetPos = pos;
                            currentTask.targetMovePos = accessFrom;
                            mob.getPersistentData().getCompound(REMEMBERED_BLOCKS).putIntArray(task.taskId,
                                    new int[]{pos.getX(), pos.getY(), pos.getZ()});
                            lookIndex = 0;
                            return true;
                        }
                    }
                }
                lookIndex++;
            }
        }
        return false;
    }

    private boolean onCannotStartTask() {
        for (ContractTask task : currentDecider.tasks) {
            if (task.taskType == ContractTask.TaskType.OBSERVE) {
                task.fail();
                return false;
            }
        }
        ContractDecider decider = currentDecider.fallback == null ? rootDecider : currentDecider.fallback;
        switchToDecider(decider);
        return false;
    }

    @Override
    public void stop() {
        mob.targetSelector.enableControlFlag(Flag.TARGET);
    }

    public void setContract(CompoundTag contract, boolean fromPlayerClick) {
        binding.setContract(contract);
        applyContract();

        if (fromPlayerClick && currentMode != 0) {
            currentMode = 0;
            mob.getPersistentData().putInt("familiar_mode", currentMode);
            displayFamiliarMode();
        }
    }

    public void applyContract() {
        applyContract(binding.contract);
    }

    public void applyContract(CompoundTag contractTag) {
        itemDropDenyList.clear();
        takesAll = false;
        rootDecider = makeDecider(contractTag);
        switchToDecider(rootDecider);
        range = contractTag.contains("range") ? contractTag.getInt("range") : 8;
    }

    public ContractDecider makeDecider(CompoundTag tag) {
        ContractDecider decider = new ContractDecider();
        for (String key : tag.getAllKeys().stream().sorted().toList()) {
            if (key.equals("range")) continue;
            if (key.equals("fallback")) {
                decider.fallback = makeDecider(tag.getCompound(key));
            } else {
                decider.tasks.add(new ContractTask(tag.getCompound(key), mob, this));
            }
        }
        for (var task : decider.tasks) {
            if (task.taskType == ContractTask.TaskType.TAKE) {
                if (task.itemFilters.isEmpty()) {
                    takesAll = true;
                    continue;
                }
                for (var item : task.itemFilters) {
                    if (item instanceof BlockItem) itemDropDenyList.add(item);
                }
            }
        }
        return decider;
    }
}
