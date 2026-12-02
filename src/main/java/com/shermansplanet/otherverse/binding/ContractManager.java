package com.shermansplanet.otherverse.binding;

import com.mojang.logging.LogUtils;
import com.shermansplanet.otherverse.Otherverse;
import com.shermansplanet.otherverse.OtherversePacketHandler;
import com.shermansplanet.otherverse.diagrams.*;
import com.shermansplanet.otherverse.familiar.FamiliarManager;
import com.shermansplanet.otherverse.registries.OtherverseBlocks;
import com.shermansplanet.otherverse.registries.OtherverseItems;
import com.shermansplanet.otherverse.spirits.SpiritItem;
import com.shermansplanet.otherverse.sympathy.FateWebBlock;
import com.shermansplanet.otherverse.sympathy.SympathyManager;
import com.shermansplanet.otherverse.sympathy.SympathyRangeUpdateMessage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.Tags;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus;
import net.minecraftforge.network.PacketDistributor;
import org.checkerframework.checker.units.qual.C;
import org.slf4j.Logger;
import oshi.util.tuples.Pair;

import java.util.*;

@Mod.EventBusSubscriber(modid = Otherverse.MODID, bus = Bus.FORGE)
public class ContractManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Vec3i[] directions = new Vec3i[]{
            new Vec3i(1, 0, 0),
            new Vec3i(-1, 0, 0),
            new Vec3i(0, 0, 1),
            new Vec3i(0, 0, -1),

            new Vec3i(1, 0, 1),
            new Vec3i(-1, 0, 1),
            new Vec3i(1, 0, -1),
            new Vec3i(-1, 0, -1),
    };

    public static boolean tryApplyContract(ServerLevel level, ChalkCircle circle, Diagram diagram) {
        var contract = circle.getItem();
        if(contract == null || !contract.is(OtherverseItems.CONTRACT.get())) return false;
        var targetPos = diagram.influences.get(circle.getPos());
        if(targetPos == null) return false;
        var binding = DiagramManager.getBindingOrBoundMobAt(level, targetPos);
        if(binding == null || binding.mob == null) return false;
        var contractTag = contract.getOrCreateTag().getCompound("contract");
        if(binding.contract.equals(contractTag)) return false;
        applyContract(contractTag, binding.mob, false);
        return true;
    }

    public static class PositionOrSpindle {
        boolean isPosition;
        int x, y, z;
        String playerName;
        DyeColor color;
        final String key;

        public PositionOrSpindle(BlockPos pos) {
            isPosition = true;
            x = pos.getX();
            y = pos.getY();
            z = pos.getZ();
            key = "";
        }

        public PositionOrSpindle(BlockFocus focus) {
            var pos = DiagramManager.getOrCreateLevelData(focus.getFocusLevel()).getSympathyPosition(focus.getPos().toString());
            if (pos != null) {
                isPosition = true;
                x = pos.getX();
                y = pos.getY();
                z = pos.getZ();
                key = "";
                return;
            }

            var state = focus.getFocusLevel().getBlockState(focus.getPos());
            color = state.getValue(FateWebBlock.color);
            playerName = focus.getDiagram().getOwner((ServerLevel) focus.getFocusLevel()).getGameProfile().getName();
            key = SympathyManager.getKey(playerName, color);
        }

        public PositionOrSpindle(CompoundTag tag) {
            isPosition = tag.getBoolean("isPosition");
            if (isPosition) {
                var coords = tag.getIntArray("coords");
                x = coords[0];
                y = coords[1];
                z = coords[2];
                key = "";
            } else {
                playerName = tag.getString("playerName");
                color = DyeColor.byId(tag.getInt("color"));
                key = SympathyManager.getKey(playerName, color);
            }
        }

        public CompoundTag toTag() {
            var tag = new CompoundTag();
            tag.putBoolean("isPosition", isPosition);
            if (isPosition) {
                tag.putIntArray("coords", new int[]{x, y, z});
            } else {
                tag.putString("playerName", playerName);
                tag.putInt("color", color.getId());
            }
            return tag;
        }

        public CompoundTag toPositionTag(Level level) {
            return new PositionOrSpindle(getPos(level)).toTag();
        }

        public BlockPos getPos(Level level) {
            if (isPosition) return new BlockPos(x, y, z);
            var data = DiagramManager.getOrCreateLevelData(level);
            return data.getSympathyPosition(key);
        }

        public boolean trySendUpdate(ServerLevel level, int dx, int dy, int dz, AABB bounds, boolean visible) {
            var player = FamiliarManager.getPlayerFromName(level, playerName);
            if (player == null) return false;
            OtherversePacketHandler.INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                    new SympathyRangeUpdateMessage(dx, dy, dz, bounds, color, visible));
            return true;
        }
    }

    public static boolean tryMakeContract(ServerLevel level, ChalkCircle circle, Diagram diagram) {
        if (!circle.getItem().is(Items.PAPER)) {
            return false;
        }
        /*var player = new HashSet<EntityType<?>>();
        player.add(EntityType.PLAYER);
        if (!diagram.trySpendPower(level, circle.getBlockPos(), 3, player)) {
            return false;
        }*/
        CompoundTag contractTag = makeDeciderTag(level, circle, diagram, circle.getBlockPos());
        if (contractTag.isEmpty()) return false;
        ItemStack contract = OtherverseItems.CONTRACT.get().getDefaultInstance();
        contract.getOrCreateTag().put("contract", contractTag);
        circle.item = contract;
        circle.markUpdated();
        level.playSound(null, circle.getBlockPos(), SoundEvents.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, SoundSource.BLOCKS, 1f, 1f);
        BlockPos bp = circle.getPos();
        for (int n = 0; n < 10; ++n) {
            level.sendParticles(ParticleTypes.POOF, bp.getX() + 0.5, bp.getY() + 0.25, bp.getZ() + 0.5,
                    1, 0, 0, 0, 0.15);
        }
        Otherverse.ADVANCEMENTS.trigger(diagram.getOwner(level), "contract");
        LOGGER.debug("DIAGRAM SUCCESS: CONTRACT");
        return true;
    }

    public static CompoundTag makeDeciderTag(ServerLevel level, ChalkCircle circle, Diagram diagram, BlockPos originalPos) {
        CompoundTag tag = new CompoundTag();
        int i = 0;
        int range = 8;
        for (var influencePos : diagram.influences.entrySet().stream().sorted(Comparator.comparingInt(entry -> entry.getKey().getZ() * 64 + entry.getKey().getX())).toList()) {
            if (!influencePos.getValue().equals(circle.getPos()) || influencePos.getKey().equals(originalPos)) {
                continue;
            }
            if (level.getBlockEntity(influencePos.getKey()) instanceof ChalkCircle sourceCircle) {
                if (sourceCircle.item.is(Items.ORANGE_DYE)) {
                    CompoundTag deciderTag = makeDeciderTag(level, sourceCircle, diagram, originalPos);
                    if (!deciderTag.isEmpty()) {
                        tag.put("fallback", deciderTag);
                    }
                    continue;
                }
                if (sourceCircle.item.is(Items.SPYGLASS)) {
                    range += 8;
                    continue;
                }
                CompoundTag taskTag = makeTaskTag(level, sourceCircle, diagram, originalPos);
                if (taskTag.isEmpty()) {
                    continue;
                }
                tag.put("Task_" + i++, taskTag);
            }
        }
        if (tag.isEmpty()) return tag;
        tag.putInt("range", range);
        return tag;
    }

    public static CompoundTag makeTaskTag(ServerLevel level, ChalkCircle circle, Diagram diagram, BlockPos originalPos) {
        CompoundTag tag = new CompoundTag();
        ItemStack taskItem = circle.getItem();
        boolean isCrafting = false;
        ArrayList<Pair<BlockPos, ItemStack>> craftingItemPositions = null;

        if (taskItem.getItem() instanceof PickaxeItem) {
            tag.putString("type", "break");
        } else if (taskItem.getItem() instanceof SwordItem) {
            tag.putString("type", "attack");
        } else if (taskItem.is(Items.HOPPER)) {
            tag.putString("type", "take");
        } else if (taskItem.is(Items.DISPENSER)) {
            tag.putString("type", "put");
        } else if (taskItem.is(Items.OBSERVER)) {
            tag.putString("type", "observe");
        } else if (taskItem.is(Items.RAIL)) {
            tag.putString("type", "go");
        } else if (taskItem.getItem() instanceof HoeItem) {
            tag.putString("type", "harvest");
        } else if (taskItem.getItem() instanceof AxeItem) {
            tag.putString("type", "fell");
        } else if (taskItem.is(OtherverseItems.SELF.get())) {
            tag.putString("type", "use");
        } else if (taskItem.is(Items.CRAFTING_TABLE)) {
            tag.putString("type", "craft");
            isCrafting = true;
            craftingItemPositions = new ArrayList<>();
        }

        if (tag.isEmpty()) {
            return tag;
        }

        int filterIndex = 0;
        int positionIndex = 0;
        int offsetIndex = 0;
        int blockIndex = 0;
        TransientDiagramData diagramData = DiagramManager.getOrCreateLevelData(level);
        for (var influencePos : diagram.influences.entrySet()) {
            if (!influencePos.getValue().equals(circle.getPos()) || influencePos.getKey().equals(originalPos)) {
                continue;
            }
            if (level.getBlockEntity(influencePos.getKey()) instanceof ChalkCircle sourceCircle) {
                ItemStack stack = sourceCircle.getItem();
                if (stack.isEmpty() || stack.is(Items.AIR) || stack.getItem() instanceof ChalkItem) {
                    var inscription = sourceCircle.inscription.replace(" ", "");
                    if (isValidInscription(inscription)) {
                        tag.putString("inscription", inscription);
                    }
                    continue;
                }
                if (stack.is(Items.GREEN_DYE) || stack.is(Items.YELLOW_DYE) || stack.is(Items.RED_DYE)) {
                    CompoundTag deciderTag = makeDeciderTag(level, sourceCircle, diagram, originalPos);
                    if (!deciderTag.isEmpty()) {
                        String label = stack.is(Items.GREEN_DYE) ? "success" : stack.is(Items.RED_DYE) ? "failure" : "either";
                        tag.put(label, deciderTag);
                        continue;
                    }
                } else if (stack.is(Items.GLASS) || stack.is(Items.COMPASS)) {
                    var positions = new ArrayList<PositionOrSpindle>();
                    for (var blockFocusPosition : diagram.blockFocusPositions) {
                        var influence = diagram.influences.get(blockFocusPosition);
                        if (influence == null || !influence.equals(influencePos.getKey())) {
                            continue;
                        }
                        var focus = diagramData.allBlockFoci.get(blockFocusPosition);
                        if (focus == null) continue;
                        var blockItem = focus.getItem();
                        if (blockItem.isEmpty()) {
                            positions.add(new PositionOrSpindle(blockFocusPosition));
                        } else if (blockItem.is(OtherverseItems.WEB_OF_FATE.get())) {
                            positions.add(new PositionOrSpindle(focus));
                        }
                    }
                    if (stack.is(Items.GLASS)) {
                        if (positions.size() == 2) {
                            for (int i = 0; i < positions.size(); i++) {
                                tag.put("corner_" + i, positions.get(i).toTag());
                            }
                            continue;
                        }
                    } else {
                        for (PositionOrSpindle pos : positions) {
                            var compassPos = influencePos.getKey();
                            tag.put("offset_" + offsetIndex, pos.toPositionTag(level));
                            tag.putIntArray("offset_" + offsetIndex + "_basis",
                                    new int[]{compassPos.getX(), compassPos.getY(), compassPos.getZ()});
                            offsetIndex++;
                        }
                        continue;
                    }
                } else if (stack.is(Items.COMPARATOR)) {
                    var hasSubFilter = false;
                    for (var entry : diagram.influences.entrySet()) {
                        if (!entry.getValue().equals(influencePos.getKey())) continue;
                        if (level.getBlockEntity(entry.getKey()) instanceof ChalkCircle cc) {
                            var item = cc.getItem();
                            if (item.isEmpty() || item.getItem() instanceof ChalkItem) continue;
                            hasSubFilter = true;
                            tag.putInt("filter_" + filterIndex, Item.getId(item.getItem()));
                            tag.put("tag_item_" + filterIndex, item.getOrCreateTag());
                            filterIndex++;
                            continue;
                        }
                        BlockFocus bf = diagramData.allBlockFoci.get(entry.getKey());
                        if (bf == null) continue;
                        var item = bf.getItem();
                        if (item.isEmpty() || item.is(Items.AIR)) continue;
                        tag.putInt("filter_" + filterIndex, Item.getId(item.getItem()));
                        var blocktags = new CompoundTag();
                        for (var blocktag : level.getBlockState(entry.getKey()).getValues().entrySet()) {
                            blocktags.putString(blocktag.getKey().getName(), blocktag.getValue().toString());
                        }
                        tag.put("tag_block_" + filterIndex, blocktags);
                        filterIndex++;
                        hasSubFilter = true;
                    }
                    if (hasSubFilter) {
                        continue;
                    }
                }
                if (isCrafting) {
                    craftingItemPositions.add(new Pair<>(influencePos.getKey().subtract(influencePos.getValue()), stack));
                }
                tag.putInt("filter_" + filterIndex, Item.getId(stack.getItem()));
                filterIndex++;
            } else {
                BlockPos pos = influencePos.getKey();
                BlockFocus blockFocus = diagramData.allBlockFoci.get(pos);
                if (blockFocus == null) {
                    continue;
                }
                var blockItem = blockFocus.getItem();
                if (blockItem.isEmpty()) {
                    tag.put("position_" + positionIndex, new PositionOrSpindle(pos).toTag());
                } else if (blockItem.is(OtherverseItems.WEB_OF_FATE.get())) {
                    tag.put("position_" + positionIndex, new PositionOrSpindle(blockFocus).toTag());
                } else {
                    var blockEntity = level.getBlockEntity(pos);
                    if (blockEntity != null && blockEntity.getCapability(ForgeCapabilities.ITEM_HANDLER).isPresent()) {
                        tag.putInt("inventory_" + blockIndex, Item.getId(blockItem.getItem()));
                    } else {
                        tag.putInt("block_" + blockIndex, Item.getId(blockItem.getItem()));
                    }
                    blockIndex++;
                }
            }
        }
        if (isCrafting) {
            var toSearch = new ArrayList<>(craftingItemPositions.stream().map(x -> x.getA().offset(circle.getPos())).toList());
            var taken = new HashSet<>(toSearch);
            taken.add(circle.getPos());

            while (!toSearch.isEmpty()) {
                var searchFrom = toSearch.remove(0);
                for (var dir : directions) {
                    var pos = searchFrom.offset(dir);
                    if (taken.contains(pos)) continue;
                    if (!(level.getBlockEntity(pos) instanceof ChalkCircle cc) || cc.getItem().isEmpty() || cc.isEmpty())
                        continue;
                    var stack = cc.getItem();
                    craftingItemPositions.add(new Pair<>(pos.subtract(circle.getPos()), stack));
                    tag.putInt("filter_" + filterIndex, Item.getId(stack.getItem()));
                    filterIndex++;
                    taken.add(pos);
                    toSearch.add(pos);
                }
            }

            var foundRecipe = false;
            for (var n = 0; n < 4; n++) {
                for (int i = 0; i < craftingItemPositions.size(); i++) {
                    var pos = craftingItemPositions.get(i).getA();
                    craftingItemPositions.set(i, new Pair<>(
                            new BlockPos(pos.getZ(), 0, -pos.getX()), craftingItemPositions.get(i).getB()));
                }
                var minX = Integer.MAX_VALUE;
                var maxX = Integer.MIN_VALUE;
                var minZ = Integer.MAX_VALUE;
                var maxZ = Integer.MIN_VALUE;
                for (var pair : craftingItemPositions) {
                    minX = Math.min(minX, pair.getA().getX());
                    maxX = Math.max(maxX, pair.getA().getX());
                    minZ = Math.min(minZ, pair.getA().getZ());
                    maxZ = Math.max(maxZ, pair.getA().getZ());
                }
                var width = maxX - minX + 1;
                var height = maxZ - minZ + 1;
                CraftingContainer craftingContainer = new TransientCraftingContainer(new DiagramCraftingMenu(), width, height);
                for (var pair : craftingItemPositions) {
                    craftingContainer.setItem((pair.getA().getX() - minX) + (maxZ - pair.getA().getZ()) * width, pair.getB());
                }
                Optional<CraftingRecipe> recipe = level.getServer().getRecipeManager().getRecipeFor(RecipeType.CRAFTING, craftingContainer, level);
                if (recipe.isPresent()) {
                    foundRecipe = true;
                    tag.putString("recipe_id", recipe.get().getId().toString());
                    tag.putInt("recipe_result", Item.getId(recipe.get().getResultItem(level.registryAccess()).getItem()));
                    break;
                }
            }
            if (!foundRecipe) return new CompoundTag();
        }
        return tag;
    }

    private static boolean isValidInscription(String inscription) {
        LOGGER.debug("CHECKING IF VALID: {}", inscription);
        return inscription.matches("[0-9]+")
                || inscription.matches("<[0-9]+")
                || inscription.matches(">[0-9]+")
                || inscription.matches("[0-9]+-[0-9]+");
    }

    @SubscribeEvent
    public static void onTooltip(ItemTooltipEvent event) {
        if (!event.getItemStack().hasTag()) {
            return;
        }
        CompoundTag tag = event.getItemStack().getTag();
        if (tag == null || !tag.contains("contract")) {
            return;
        }
        CompoundTag contractTag = tag.getCompound("contract");
        var range = contractTag.getInt("range");
        if (range > 8) event.getToolTip().add(Component.translatable("otherverse.contract.range", range));
        makeTooltipRecursive(event.getToolTip(), contractTag, "");
    }

    private static void makeTooltipRecursive(List<Component> toolTip, CompoundTag contractTag, String prefix) {
        String taskType = contractTag.getString("type");
        if (contractTag.contains("corner_0")) {
            toolTip.add(Component.literal(prefix).append(Component.translatable("otherverse.contract.area",
                    getPositionComponent(contractTag.getCompound("corner_0")),
                    getPositionComponent(contractTag.getCompound("corner_1")))));
        }
        if (contractTag.contains("recipe_result")) {
            var item = Item.byId(contractTag.getInt("recipe_result"));
            toolTip.add(Component.literal(prefix).append(item.getDescription()));
        }
        for (String key : contractTag.getAllKeys().stream().sorted().toList()) {
            if (key.startsWith("corner") || key.startsWith("tag") || key.startsWith("recipe") || key.equals("min") || key.equals("max") || key.equals("range")) {
                continue;
            }
            if (key.endsWith("_basis")) {
                continue;
            }
            if (key.equals("count")) {
                if (contractTag.contains("min")) {
                    toolTip.add(Component.literal(prefix).append(Component.translatable("otherverse.contract.count_between",
                            contractTag.getInt("min"), contractTag.getInt("max"))));
                } else {
                    toolTip.add(Component.literal(prefix).append(Component.translatable("otherverse.contract.count_exactly", contractTag.getInt(key))));
                }
                continue;
            }
            String prep = (taskType.equals("take") || taskType.equals("craft")) ? "otherverse.contract.from" : taskType.equals("go") ? "otherverse.contract.to" : "otherverse.contract.in_on";
            if (key.startsWith("filter") || key.startsWith("block") || key.startsWith("inventory")) {
                var item = Item.byId(contractTag.getInt(key));
                if (taskType.equals("attack")) {
                    if (key.startsWith("block") || key.startsWith("inventory")) {
                        var s = item == Items.HAY_BLOCK ? "otherverse.contract.target.passive"
                                : item == Items.TARGET ? "otherverse.contract.target.hostile"
                                : item == Items.CRAFTING_TABLE ? "otherverse.contract.target.players"
                                : item == Items.CHAIN ? "otherverse.contract.target.bound"
                                : "";
                        if (!s.isEmpty()) {
                            toolTip.add(Component.literal(prefix).append(Component.translatable(s)));
                            continue;
                        }
                    }
                    var entities = LootHelper.entitiesThatDropItem.get(item);
                    if (entities == null) {
                        continue;
                    }
                    for (var entity : entities) {
                        toolTip.add(Component.literal(prefix).append(entity.getDescription()));
                    }
                    continue;
                }
                if (key.startsWith("filter") && !taskType.equals("go") && !taskType.equals("craft")) {
                    prep = null;
                }
                if (item instanceof SpiritItem si) {
                    toolTip.add(Component.literal(prefix).append(si.spiritType.getDisplayName()));
                } else {
                    toolTip.add(Component.literal(prefix).append(withPreposition(prep, item.getDescription())));
                }
                var index = key.substring(7);
                var tagitemkey = "tag_item_" + index;
                if (contractTag.contains(tagitemkey)) {
                    toolTip.add(Component.literal("-" + prefix + "tag = " + contractTag.getCompound(tagitemkey)));
                }
                var tagblockkey = "tag_block_" + index;
                if (contractTag.contains(tagblockkey)) {
                    var compound = contractTag.getCompound(tagblockkey);
                    for (var k : compound.getAllKeys()) {
                        toolTip.add(Component.literal("-" + prefix + k + " = " + compound.getString(k)));
                    }
                }
                continue;
            }
            if (key.startsWith("offset")) {
                toolTip.add(Component.literal(prefix).append(Component.translatable("otherverse.contract.offset",
                        getPositionComponent(contractTag.getCompound(key), contractTag.getIntArray(key + "_basis")))));
                continue;
            }
            if (key.startsWith("position")) {
                CompoundTag pos = contractTag.getCompound(key);
                toolTip.add(Component.literal(prefix).append(withPreposition(prep, getPositionComponent(pos))));
                continue;
            }
            if (key.equals("inscription")) {
                toolTip.add(Component.literal(prefix + contractTag.getString(key)));
                continue;
            }
            if (key.startsWith("Task")) {
                CompoundTag subTag = contractTag.getCompound(key);
                if (subTag.contains("type")) {
                    String typestring = subTag.getString("type");
                    var fallback = typestring.substring(0, 1).toUpperCase() + typestring.substring(1);
                    toolTip.add(Component.literal(prefix).append(Component.translatableWithFallback("otherverse.contract.task." + typestring, fallback)));
                }
            } else if (!key.equals("type")) {
                toolTip.add(Component.literal(prefix).append(Component.translatableWithFallback("otherverse.contract.on." + key, "On " + key + ":")));
            }
            makeTooltipRecursive(toolTip, contractTag.getCompound(key), "-" + prefix);
        }
    }

    private static Component withPreposition(String prep, Component object) {
        return prep == null ? object : Component.translatable(prep, object);
    }

    private static Component getPositionComponent(CompoundTag tag) {
        var positionOrSpindle = new PositionOrSpindle(tag);
        if (positionOrSpindle.isPosition) {
            return getPositionComponent(new int[]{
                    positionOrSpindle.x, positionOrSpindle.y, positionOrSpindle.z
            });
        }
        var component = Component.translatable("otherverse.contract.spindle", positionOrSpindle.playerName,
                Component.translatable("color.minecraft." + positionOrSpindle.color.getName()));
        return component.withStyle(Style.EMPTY.withColor(positionOrSpindle.color.getTextColor()));
    }

    private static Component getPositionComponent(CompoundTag tag, int[] basis) {
        var positionOrSpindle = new PositionOrSpindle(tag);
        if (positionOrSpindle.isPosition) {
            return getPositionComponent(new int[]{
                    positionOrSpindle.x - basis[0],
                    positionOrSpindle.y - basis[1],
                    positionOrSpindle.z - basis[2]
            });
        }
        var component = Component.translatable("otherverse.contract.spindle_position", positionOrSpindle.playerName,
                Component.translatable("color.minecraft." + positionOrSpindle.color.getName()));
        return component.withStyle(Style.EMPTY.withColor(positionOrSpindle.color.getTextColor()));
    }


    private static Component getPositionComponent(int[] pos) {
        var blockpos = new BlockPos(pos[0], pos[1], pos[2]);
        var positions = new HashSet<BlockPos>();
        var positionComponent = Component.literal(String.format("[%d,%d,%d]", blockpos.getX(), blockpos.getY(), blockpos.getZ()));
        if (!positions.isEmpty()) {
            positionComponent = positionComponent.withStyle(Style.EMPTY.withColor(TextColor.fromRgb((20 << 16) | (128 << 8) | 255)));
        }
        return positionComponent;
    }

    public static void applyContract(CompoundTag contractTag, Mob mob, boolean fromPlayerClick) {
        for (var g : mob.goalSelector.getAvailableGoals()) {
            if (g.getGoal() instanceof BoundGoal bg) {
                bg.setContract(contractTag, fromPlayerClick);
                OtherversePacketHandler.INSTANCE.send(PacketDistributor.ALL.noArg(),
                        new BindingUpdateMessage(mob, BindingUpdateMessage.BindingUpdateType.CONTRACT, BindingUpdateMessage.BindingType.UNBOUND, false));
                return;
            }
        }
    }
}
