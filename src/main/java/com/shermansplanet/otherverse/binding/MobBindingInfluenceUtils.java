package com.shermansplanet.otherverse.binding;

import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import com.shermansplanet.otherverse.ItemOrEntityType;
import com.shermansplanet.otherverse.Otherverse;
import com.shermansplanet.otherverse.OtherverseConfig;
import com.shermansplanet.otherverse.PracticeWorldManager;
import com.shermansplanet.otherverse.demesnes.DemesnesManager;
import com.shermansplanet.otherverse.diagrams.IFocus;
import com.shermansplanet.otherverse.implement.ImplementManager;
import com.shermansplanet.otherverse.integrations.jei.BindingRecipe;
import com.shermansplanet.otherverse.registries.OtherverseItems;
import com.shermansplanet.otherverse.spirits.*;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.FlyingAnimal;
import net.minecraft.world.entity.animal.WaterAnimal;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.Tags;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.util.*;

public class MobBindingInfluenceUtils {

    public final static PracticeWorldManager.WorldTraitComponent<HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>>> BINDINGS_FROM_JSON = new PracticeWorldManager.WorldTraitComponent<>() {
    };

    public final static PracticeWorldManager.WorldTraitComponent<HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>>> GENERATED_BINDINGS = new PracticeWorldManager.WorldTraitComponent<>() {
    };

    public static ServerLevel cachedLevel = null;
    public static boolean serverMobInstancesAnalyzed = false;

    public final static PracticeWorldManager.WorldTrait<HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>>> ALL_BINDING_INFLUENCES =
            new PracticeWorldManager.WorldTrait<>(new PracticeWorldManager.WorldTraitComponent[]{
                    BINDINGS_FROM_JSON, GENERATED_BINDINGS
            }
            ) {

                @Override
                public boolean synthesize() {
                    LOGGER.debug("BINDINGS FROM JSON: {}, GENERATED: {}", BINDINGS_FROM_JSON.data == null ? "NO" : "YES", GENERATED_BINDINGS.data == null ? "NO" : "YES");
                    for (var component : components) {
                        if (component.data == null) return false;
                    }
                    data = new HashMap<>();
                    for (var component : Arrays.stream(components).map(t -> (HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>>) t.data).toList()) {
                        for (var itemData : component.entrySet()) {
                            var key = itemData.getKey();
                            if (!data.containsKey(key)) data.put(key, new HashMap<>());
                            var map = data.get(key);
                            for (var entry : itemData.getValue().entrySet()) {
                                map.put(entry.getKey(), entry.getValue());
                            }
                        }
                    }
                    deriveMobSpirits(cachedLevel);
                    for (var mobSpirit : mobSpirits.entrySet()) {
                        var key = mobSpirit.getKey();
                        if (!data.containsKey(key)) data.put(key, new HashMap<>());
                        var map = data.get(key);
                        map.put(new ItemOrEntityType(Spirits.spiritItems.get(mobSpirit.getValue()).get()), -1);
                        var opposite = SpiritTransfer.getOppositeSpiritType(mobSpirit.getValue());
                        map.put(new ItemOrEntityType(Spirits.spiritItems.get(opposite).get()), 1);
                    }
                    putFoodsAndInfluences(data);
                    return true;
                }
            };

    public static final HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>> allFoods = new HashMap<>();
    public static final HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>> allBindingInfluences = new HashMap<>();
    public static HashMap<EntityType<? extends LivingEntity>, SpiritType> mobSpirits = new HashMap<>();

    public static void deriveMobSpirits(ServerLevel level) {

        List<TagKey<Biome>> biomeTags = List.of(BiomeTags.IS_OVERWORLD, BiomeTags.IS_NETHER, BiomeTags.IS_END,
                Tags.Biomes.IS_UNDERGROUND, Tags.Biomes.IS_HOT, Tags.Biomes.IS_DRY, Tags.Biomes.IS_COLD,
                Tags.Biomes.IS_MAGICAL, Tags.Biomes.IS_LUSH, Tags.Biomes.IS_DEAD, BiomeTags.IS_OCEAN, BiomeTags.IS_RIVER);

        HashMap<EntityType<?>, Set<TagKey<Biome>>> mobTags = new HashMap<>();
        HashMap<EntityType<?>, Set<TagKey<Biome>>> forbiddenMobTags = new HashMap<>();

        var registry = level.registryAccess().registryOrThrow(Registries.BIOME);

        for (var biomeKey : registry.registryKeySet()) {
            var biome = registry.getHolderOrThrow(biomeKey);
            var tags = new HashSet<TagKey<Biome>>();
            var antiTags = new HashSet<TagKey<Biome>>();
            for (var tag : biomeTags) {
                if (biome.is(tag)) {
                    tags.add(tag);
                } else {
                    antiTags.add(tag);
                }
            }
            for (var category : biome.get().getMobSettings().getSpawnerTypes()) {
                for (var spawnerData : biome.get().getMobSettings().getMobs(category).unwrap()) {
                    var et = spawnerData.type;
                    if (mobSpirits.containsKey(et) && mobSpirits.get(et) != Spirits.NATURE) continue;
                    if (!mobTags.containsKey(et)) {
                        mobTags.put(et, new HashSet<>());
                        forbiddenMobTags.put(et, new HashSet<>());
                    }
                    forbiddenMobTags.get(et).addAll(antiTags);
                    mobTags.get(et).addAll(tags);
                }
            }
        }

        for (var mobTag : mobTags.entrySet()) {
            var et = mobTag.getKey();
            var tags = mobTag.getValue();
            if (tags.isEmpty()) continue;
            for (var forbiddenTag : forbiddenMobTags.get(et)) {
                tags.remove(forbiddenTag);
            }
            var spirit = getSpiritType(tags);
            if (spirit == null) continue;
            if (spirit == Spirits.OVERWORLD && mobSpirits.get(et) == Spirits.NATURE) continue;
            registerMobSpirit((EntityType<? extends LivingEntity>) et, spirit);
        }
/*
        for (var biomeKey : registry.registryKeySet()) {
            var biome = registry.getOrCreateHolderOrThrow(biomeKey);
            if(getSpiritType(biome.tags().toList()) != Spirits.OVERWORLD) continue;
            var keyMaybe = biome.unwrap();
            var biomeName = "";
            if (keyMaybe.left().isPresent()) {
                biomeName = keyMaybe.left().get().location().getPath();
            } else if (keyMaybe.right().isPresent()) {
                biomeName = level.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY).getKey(keyMaybe.right().get()).getPath();
            }
            LOGGER.debug(biomeName + ": " + getNatureString(biome));
        }*/
    }

    public static String getNatureString(Holder<Biome> biome) {
        for (var category : biome.get().getMobSettings().getSpawnerTypes()) {
            for (var spawnerData : biome.get().getMobSettings().getMobs(category).unwrap()) {
                var spirit = MobBindingInfluenceUtils.mobSpirits.get(spawnerData.type);
                if (spirit == Spirits.NATURE) return spawnerData.type.toString();
            }
        }
        return "OVERWORLD";
    }

    public static SpiritType getSpiritType(Collection<TagKey<Biome>> tags) {
        if (tags.contains(Tags.Biomes.IS_MAGICAL)) return Spirits.FATE;
        if (tags.contains(Tags.Biomes.IS_DEAD)) return Spirits.DEATH;
        if (tags.contains(Tags.Biomes.IS_LUSH)) return Spirits.NATURE;
        if (tags.contains(BiomeTags.IS_END)) return Spirits.END;
        if (tags.contains(BiomeTags.IS_NETHER)) return Spirits.NETHER;
        if (tags.contains(BiomeTags.IS_OCEAN)) return Spirits.WATER;
        if (tags.contains(BiomeTags.IS_RIVER)) return Spirits.WATER;
        if (tags.contains(Tags.Biomes.IS_UNDERGROUND)) return Spirits.EARTH;
        if (tags.contains(Tags.Biomes.IS_COLD)) return Spirits.COLD;
        if (tags.contains(Tags.Biomes.IS_HOT) && tags.contains(Tags.Biomes.IS_DRY)) return Spirits.PHLOGISTON;
        if (tags.contains(BiomeTags.IS_OVERWORLD)) return Spirits.OVERWORLD;
        return null;
    }

    private static final HashMap<ResourceKey<Biome>, SpiritType> biomeSpirits = new HashMap<>();

    static {
        biomeSpirits.put(Biomes.DEEP_DARK, Spirits.DARK);
        biomeSpirits.put(Biomes.SOUL_SAND_VALLEY, Spirits.DEATH);
        biomeSpirits.put(Biomes.GROVE, Spirits.FOOD);
        biomeSpirits.put(Biomes.OLD_GROWTH_SPRUCE_TAIGA, Spirits.TIME);
        biomeSpirits.put(Biomes.OLD_GROWTH_BIRCH_FOREST, Spirits.TIME);
        biomeSpirits.put(Biomes.OLD_GROWTH_PINE_TAIGA, Spirits.TIME);
    }

    public static List<SpiritType> getSpiritTypes(Holder<Biome> biome, ServerLevel level) {
        var tags = biome.tags().toList();

        var spiritTypes = new ArrayList<SpiritType>();
        var hasDimensionSpirit = false;

//        if (tags.contains(Tags.Biomes.IS_MAGICAL)) spiritTypes.add(Spirits.FATE);
        if (tags.contains(Tags.Biomes.IS_DEAD)) spiritTypes.add(Spirits.DEATH);
        if (tags.contains(Tags.Biomes.IS_LUSH)) spiritTypes.add(Spirits.NATURE);
        if (tags.contains(BiomeTags.IS_END)) {
            hasDimensionSpirit = true;
            spiritTypes.add(Spirits.END);
        }
        if (tags.contains(BiomeTags.IS_NETHER)) {
            hasDimensionSpirit = true;
            spiritTypes.add(Spirits.NETHER);
        }
        if (tags.contains(BiomeTags.IS_OCEAN)) spiritTypes.add(Spirits.WATER);
        if (tags.contains(BiomeTags.IS_RIVER)) spiritTypes.add(Spirits.WATER);
        if (tags.contains(Tags.Biomes.IS_UNDERGROUND)) spiritTypes.add(Spirits.EARTH);
        if (tags.contains(Tags.Biomes.IS_COLD)) spiritTypes.add(Spirits.COLD);
        if (tags.contains(Tags.Biomes.IS_HOT) && tags.contains(Tags.Biomes.IS_DRY)
                && !tags.contains(BiomeTags.IS_NETHER)) spiritTypes.add(Spirits.PHLOGISTON);
        if (tags.contains(BiomeTags.IS_OVERWORLD)) {
            hasDimensionSpirit = true;
            spiritTypes.add(Spirits.OVERWORLD);
        }

        var biomeKeys = MobBindingInfluenceUtils.getBiomeKeys(biome, level);
        var biomeMod = biomeKeys.getNamespace();
        var biomeName = biomeKeys.getPath();

        if (biomeMod.equals("macabre")) {
            if (biomeName.equals("mortem_swamp") || biomeName.equals("mortem_marsh")) {
                spiritTypes.addAll(0, List.of(Spirits.DEATH, Spirits.DEATH));
            } else {
                spiritTypes.addAll(0, List.of(Spirits.FLESH, Spirits.FLESH));
            }
            hasDimensionSpirit = true;
        } else if (biomeMod.equals("otherverse")) {
            if (biomeName.equals("ruins_anger")) spiritTypes.add(0, Spirits.FIRE);
            if (biomeName.equals("ruins_chaos")) spiritTypes.add(0, Spirits.DEATH);
            if (biomeName.equals("ruins_disgust")) spiritTypes.add(0, Spirits.FLESH);
            if (biomeName.equals("ruins_ecstasy")) spiritTypes.add(0, Spirits.LIGHT);
            if (biomeName.equals("ruins_fear")) spiritTypes.add(0, Spirits.COLD);
            if (biomeName.equals("ruins_misery")) spiritTypes.add(0, Spirits.DARK);
            if (biomeName.equals("ruins_shock")) spiritTypes.add(0, Spirits.AIR);
            if (biomeName.equals("ruins_trust")) spiritTypes.add(0, Spirits.FOOD);
            if (biomeName.equals("ruins_vigil")) spiritTypes.add(0, Spirits.TECH);
            hasDimensionSpirit = true;
        } else if (biomeMod.equals("biomesoplenty")) {
            if (biomeName.equals("visceral_heap")) spiritTypes.addAll(0, List.of(Spirits.FLESH, Spirits.FLESH));
            if (biomeName.equals("erupting_inferno")) spiritTypes.add(0, Spirits.FIRE);
            if (biomeName.equals("withered_abyss")) spiritTypes.add(0, Spirits.DEATH);
            if (biomeName.equals("undergrowth")) spiritTypes.add(0, Spirits.NATURE);
            if (biomeName.equals("crystalline_chasm")) spiritTypes.add(0, Spirits.FORTUNE);
        } else if (biomeMod.equals("alexscaves")) {
            if (biomeName.equals("magnetic_caves")) spiritTypes.addAll(0, List.of(Spirits.TECH, Spirits.TECH));
            if (biomeName.equals("primordial_caves")) spiritTypes.addAll(0, List.of(Spirits.TIME, Spirits.TIME));
            if (biomeName.equals("toxic_caves")) spiritTypes.addAll(0, List.of(Spirits.WAR, Spirits.DEATH));
            if (biomeName.equals("abyssal_chasm")) spiritTypes.addAll(0, List.of(Spirits.DARK, Spirits.WATER));
            if (biomeName.equals("forlorn_hollows")) spiritTypes.addAll(0, List.of(Spirits.DARK, Spirits.DARK));
            if (biomeName.equals("candy_cavity")) spiritTypes.addAll(0, List.of(Spirits.FOOD, Spirits.FOOD));
        } else if (!biomeMod.equals("minecraft")) {
            spiritTypes.add(Spirits.END);
            hasDimensionSpirit = true;
        }

        if (!hasDimensionSpirit) {
            var levelName = level.dimensionTypeId().location().getPath();
            hasDimensionSpirit = true;
            switch (levelName) {
                case "overworld" -> spiritTypes.add(Spirits.OVERWORLD);
                case "the_nether" -> spiritTypes.add(Spirits.NETHER);
                case "the_end" -> spiritTypes.add(Spirits.END);
                default -> hasDimensionSpirit = false;
            }
        }

        if (!biome.is(Biomes.WINDSWEPT_HILLS) && biome.is(Biomes.WINDSWEPT_GRAVELLY_HILLS)) {
            for (var category : biome.get().getMobSettings().getSpawnerTypes()) {
                for (var spawnerData : biome.get().getMobSettings().getMobs(category).unwrap()) {
                    var spirit = MobBindingInfluenceUtils.mobSpirits.get(spawnerData.type);
                    if (spirit != Spirits.NATURE) continue;
                    spiritTypes.add(0, Spirits.NATURE);
                    break;
                }
            }
        }

        if (biome.is(Biomes.CRIMSON_FOREST) || biome.is(Biomes.WARPED_FOREST)) {
            spiritTypes.add(Spirits.NETHER);
            spiritTypes.add(Spirits.NATURE);
        }

        for (var part : biomeName.split("_")) {
            for (var spiritName : Spirits.spiritsByLabel.keySet()) {
                if (part.equals(spiritName)) spiritTypes.add(Spirits.spiritsByLabel.get(spiritName));
            }
        }

        if (biome.unwrap().left().isPresent()) {
            var spiritType = biomeSpirits.get(biome.unwrap().left().get());
            if (spiritType != null) spiritTypes.add(0, spiritType);
        }

        return spiritTypes;
    }

    public static ResourceLocation getBiomeKeys(Holder<Biome> biome, Level level) {
        var keyMaybe = biome.unwrap();
        ResourceLocation biomeName = null;
        if (keyMaybe.left().isPresent()) {
            biomeName = keyMaybe.left().get().location();
        } else if (keyMaybe.right().isPresent()) {
            biomeName = level.registryAccess().registryOrThrow(Registries.BIOME).getKey(keyMaybe.right().get());
        }
        return biomeName;
    }

    public static void putFoodsAndInfluences(HashMap<EntityType<? extends LivingEntity>, HashMap<ItemOrEntityType, Integer>> fai) {
        ALL_BINDING_INFLUENCES.data = fai;
        allFoods.clear();
        allBindingInfluences.clear();
        for (var entry : fai.entrySet()) {
            var foods = new HashMap<ItemOrEntityType, Integer>();
            var bindingInfluences = new HashMap<ItemOrEntityType, Integer>();
            for (var ee : entry.getValue().entrySet()) {
                if (ee.getValue() < 0) {
                    foods.put(ee.getKey(), Math.abs(ee.getValue()));
                }
                bindingInfluences.put(ee.getKey(), ee.getValue());
            }
            if (!foods.isEmpty()) allFoods.put(entry.getKey(), foods);
            if (!bindingInfluences.isEmpty()) allBindingInfluences.put(entry.getKey(), bindingInfluences);
        }
    }

    private static final HashMap<EntityType, ItemStack> idolCache = new HashMap<>();
    public static final HashMap<ItemStack, EntityType> typesByIdol = new HashMap<>();
    private static final Logger LOGGER = LogUtils.getLogger();

    private static List<EntityType<?>> leashable = new ArrayList<>();
    private static List<EntityType<?>> allIdolTypes = new ArrayList<>();

    public static void processOther(EntityType<? extends LivingEntity> other, JsonObject practice) {
        if (practice.has("binding")) {
            for (var binding : practice.getAsJsonObject("binding").entrySet()) {
                for (var item : MobTransfusions.getItemOrShortcut(binding.getKey())) {
                    if (item == null) continue;
                    register(other, item, binding.getValue().getAsInt(), false);
                }
            }
        }

        if (practice.has("healing")) {
            for (var healing : practice.getAsJsonObject("healing").entrySet()) {
                for (var item : MobTransfusions.getItemOrShortcut(healing.getKey())) {
                    if (item == null) continue;
                    registerFood(other, item, healing.getValue().getAsInt(), false);
                }
            }
        }

        if (practice.has("spirit")) {
            var spiritType = Spirits.spiritsByLabel.get(practice.get("spirit").getAsString());
            registerMobSpirit(other, spiritType);
        }
    }

    private static void registerMobSpirit(EntityType<? extends LivingEntity> other, SpiritType spiritType) {
        mobSpirits.put(other, spiritType);
    }

    public static void loadGeneratedBindings() {
        var defaultBindings = new HashMap<ItemOrEntityType, Integer>();
        defaultBindings.put(new ItemOrEntityType(Items.CHAIN), 7);
        defaultBindings.put(new ItemOrEntityType(Items.IRON_BARS), 3);

        var totem = ForgeRegistries.ITEMS.getValue(ResourceLocation.fromNamespaceAndPath("alexscaves", "totem_of_possession"));
        if (totem != null && totem != Items.AIR) defaultBindings.put(new ItemOrEntityType(totem), 60);

        GENERATED_BINDINGS.data = new HashMap<>();

        for (Item item : ForgeRegistries.ITEMS) {
            if (item.getDefaultInstance().is(ItemTags.PIGLIN_REPELLENTS)) {
                register(EntityType.PIGLIN, item, 3, true);
                register(EntityType.PIGLIN_BRUTE, item, 3, true);
                register(EntityType.ZOMBIFIED_PIGLIN, item, 3, true);
            }
        }

        for (EntityType entityType : leashable) {
            register(entityType, Items.LEAD, 9, true);
        }

        for (EntityType entityType : ForgeRegistries.ENTITY_TYPES.getValues()) {
            for (var binding : defaultBindings.entrySet()) {
                register(entityType, binding.getKey(), binding.getValue(), true);
            }
            if (BindingManager.drainsBindings(entityType, false)) {
                register(entityType, EntityType.WARDEN, 999, true);
            }
        }

        GENERATED_BINDINGS.setData(GENERATED_BINDINGS.data);
    }

    public static void onStartLoadingJson() {
        BINDINGS_FROM_JSON.data = new HashMap<>();
    }

    public static void onFinishLoadingJson() {
        BINDINGS_FROM_JSON.setData(BINDINGS_FROM_JSON.data);
    }

    private static void register(EntityType<? extends LivingEntity> entityType, EntityType<?> et, int influence, boolean fromGenerated) {
        register(entityType, new ItemOrEntityType(et), influence, fromGenerated);
    }

    private static void register(EntityType<? extends LivingEntity> entityType, Item item, int influence, boolean fromGenerated) {
        register(entityType, new ItemOrEntityType(item), influence, fromGenerated);
    }

    private static void register(EntityType<? extends LivingEntity> entityType, ItemOrEntityType item, int influence, boolean fromGenerated) {
        var bindingInfluences = fromGenerated ? GENERATED_BINDINGS.data : BINDINGS_FROM_JSON.data;
        if (!bindingInfluences.containsKey(entityType)) {
            bindingInfluences.put(entityType, new HashMap<>());
        }
        bindingInfluences.get(entityType).put(item, influence);
    }

    private static void registerFood(EntityType<? extends LivingEntity> et, ItemOrEntityType food, int amount, boolean fromGenerated) {
        register(et, food, -amount, fromGenerated);
    }

    public static int GetInfluence(Mob mob, IFocus focus, HashSet<Integer> visitedMobs) {
        HashMap<ItemOrEntityType, Integer> influenceMap = allBindingInfluences.get(mob.getType());

        if (influenceMap == null) {
            return 0;
        }

        if (influenceMap.isEmpty()) {
            return 0;
        }

        var item = focus.getItem();

        var binding = BindingOrFleshbinding.createFrom(focus);
        if (binding != null && binding.entityType != null) {
            if(binding.bindingInfo != null && binding.bindingInfo.mob != null && !visitedMobs.add(binding.bindingInfo.mob.getId())) return 0;
            var ioe = new ItemOrEntityType(IdolItem.getType(item));
            if (influenceMap.containsKey(ioe)) {
                return influenceMap.get(ioe);
            }
            var st = mobSpirits.get(binding.entityType);
            ItemOrEntityType spiritItem = new ItemOrEntityType(Spirits.spiritItems.get(st).get());
            if (influenceMap.containsKey(spiritItem)) {
                return influenceMap.get(spiritItem) * binding.getHealth();
            }
            var mobSpiritType = mobSpirits.get(mob.getType());
            if (mobSpiritType == st) {
                return -binding.getHealth();
            } else if (SpiritTransfer.getOppositeSpiritType(mobSpiritType) == st) {
                return binding.getHealth();
            }
        }

        if (item.hasTag() && item.getTag().contains("linked_position_x")) {
            CompoundTag tabletTag = item.getTag();
            var st = Spirits.spiritsByLabel.get(tabletTag.getString("spirit_type"));
            ItemOrEntityType spiritItem = new ItemOrEntityType(Spirits.spiritItems.get(st).get());
            if (influenceMap.containsKey(spiritItem)) {
                return influenceMap.get(spiritItem) * HallowHelper.getShrineSpiritCountFromTablet(tabletTag, st);
            }
            var mobSpiritType = mobSpirits.get(mob.getType());
            if (mobSpiritType == st) {
                return -HallowHelper.getShrineSpiritCountFromTablet(tabletTag, st);
            } else if (SpiritTransfer.getOppositeSpiritType(mobSpiritType) == st) {
                return HallowHelper.getShrineSpiritCountFromTablet(tabletTag, SpiritTransfer.getOppositeSpiritType(st));
            }
        }

        if (item.hasTag() && item.getTag().contains("hallow")) {
            CompoundTag hallowTag = item.getTag().getCompound("hallow");
            var st = Spirits.spiritsByLabel.get(hallowTag.getString("spirit_type"));
            ItemOrEntityType spiritItem = new ItemOrEntityType(Spirits.spiritItems.get(st).get());
            if (influenceMap.containsKey(spiritItem)) {
                return influenceMap.get(spiritItem) * hallowTag.getInt("spirit_count");
            }
            var mobSpiritType = mobSpirits.get(mob.getType());
            if (mobSpiritType == st) {
                return -hallowTag.getInt("spirit_count");
            } else if (SpiritTransfer.getOppositeSpiritType(mobSpiritType) == st) {
                return hallowTag.getInt("spirit_count");
            }
        }

        var itemSpirits = SpiritLabeler.getSpiritsFor(item.getItem());
        if (itemSpirits != null) {
            for (var spiritAmount : itemSpirits.entrySet()) {
                var st = spiritAmount.getKey();
                var amount = spiritAmount.getValue();
                ItemOrEntityType spiritItem = new ItemOrEntityType(Spirits.spiritItems.get(st).get());
                if (influenceMap.containsKey(spiritItem)) {
                    return influenceMap.get(spiritItem) * amount;
                }
                var mobSpiritType = mobSpirits.get(mob.getType());
                if (mobSpiritType == st) {
                    return -amount;
                } else if (SpiritTransfer.getOppositeSpiritType(mobSpiritType) == st) {
                    return amount;
                }
            }
        }

        var ioe = new ItemOrEntityType(item.getItem());
        if (influenceMap.containsKey(ioe)) {
            return influenceMap.get(ioe);
        }
        return 0;
    }

    public static Pair<Integer, Integer> GetTotalInfluence(Mob mob, List<IFocus> items) {
        int positiveInfluence = 0;
        int negativeInfluence = 0;
        var visitedMobs = new HashSet<Integer>();
        for (IFocus focus : items) {
            var influence = GetInfluence(mob, focus, visitedMobs);
            positiveInfluence += Math.max(0, -influence);
            negativeInfluence += Math.max(0, influence);
        }
        return new Pair<>(positiveInfluence, negativeInfluence);
    }

    public static Pair<Boolean, Boolean> CanBeBound(Mob mob, List<IFocus> items, IFocus focus) {
        var bothInfluence = GetTotalInfluence(mob, items);
        var positiveInfluence = bothInfluence.getFirst();
        var negativeInfluence = bothInfluence.getSecond();
        var level = focus.getFocusLevel();

        var mobSpiritType = mobSpirits.get(mob.getType());
        if (mobSpiritType != null) {
            for (var dx = -2; dx <= 2; dx++) {
                for (var dy = -1; dy <= 1; dy++) {
                    for (var dz = -2; dz <= 2; dz++) {
                        var block = level.getBlockState(focus.getPos().offset(dx, dy, dz)).getBlock();
                        var item = block.asItem();
                        if (block == Blocks.WATER) item = Items.WATER_BUCKET;
                        else if (block == Blocks.LAVA) item = Items.LAVA_BUCKET;
                        var spiritsForItem = SpiritLabeler.getSpiritsFor(item);
                        if (spiritsForItem == null || !spiritsForItem.containsKey(mobSpiritType)) continue;
                        positiveInfluence += spiritsForItem.get(mobSpiritType);
                    }
                }
            }
        }

        var implementData = ImplementManager.getImplementData(focus);
        boolean hasChain = !implementData.isEmpty()
                && ForgeRegistries.ITEMS.getValue(ResourceLocation.parse(implementData.getString("item"))) == Items.CHAIN;
        if (hasChain) {
            positiveInfluence = 0;
        }

        var isPositive = positiveInfluence > negativeInfluence;
        var totalInfluence = isPositive ? positiveInfluence : negativeInfluence;

        if (!hasChain && mob instanceof TamableAnimal ta && ta.isTame()) {
            return new Pair<>(totalInfluence >= 0, isPositive);
        }

        var demesneCoeff = 1f;
        var demesne = DemesnesManager.getData((ServerLevel) mob.level(), focus.getPos());
        if (demesne != null) {
            demesneCoeff = (float) Math.pow(2f / 3f, demesne.getPerkLevel(DemesnesManager.DemesnePerk.BINDING));
        }
        var configCoeff = OtherverseConfig.BINDING_COST.get();
        return new Pair<>(totalInfluence >= ((int) (mob.getMaxHealth() * demesneCoeff)) * (hasChain ? configCoeff * 2 / 3 : configCoeff) * (isPositive ? 2 : 1), isPositive);
    }

    public static List<BindingRecipe> GenerateRecipes() {
        List<BindingRecipe> recipes = new ArrayList<>();

        for (var inf : ALL_BINDING_INFLUENCES.data.entrySet()) {

            var et = inf.getKey();
            var influenceMap = inf.getValue();
            if (DefaultAttributes.getSupplier(et) == null) {
                continue; //IntelliJ says this can't be null, but it can be!!
            }

            recipes.add(new BindingRecipe(ResourceLocation.fromNamespaceAndPath(Otherverse.MODID, et.toString()), et, influenceMap));
        }
        return recipes;
    }

    public static void MakeIdol(EntityType<?> entityType) {
        CompoundTag tag = new CompoundTag();
        var loc = ForgeRegistries.ENTITY_TYPES.getKey(entityType);
        tag.putString("entity_type_namespace", loc.getNamespace());
        tag.putString("entity_type_path", loc.getPath());
        var stack = new ItemStack(OtherverseItems.IDOL.get());
        stack.setTag(tag);
        idolCache.put(entityType, stack);
        typesByIdol.put(stack, entityType);
        allIdolTypes.add(entityType);
    }

    public static ItemStack getIdol(EntityType<?> entityType) {
        if (!idolCache.containsKey(entityType)) {
            MakeIdol(entityType);
        }
        return idolCache.get(entityType);
    }

    public static void analyzeMobInstances(ServerLevel level) {
        if (serverMobInstancesAnalyzed) return;
        serverMobInstancesAnalyzed = true;
        cachedLevel = level;
        var hunterTag = TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath("desecrated", "hunters"));
        for (EntityType<?> et : ForgeRegistries.ENTITY_TYPES) {
            if (et.getCategory() == MobCategory.MISC) continue;
            Entity instance = et.create(level);
            if (instance instanceof Mob mob) {
                if (!DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) et).hasAttribute(Attributes.MAX_HEALTH))
                    continue;
                MakeIdol(et);
                // do NOT tick the temporary mobs. this is how we get giant trees
                var le = (EntityType<? extends LivingEntity>) et;
                if (!mobSpirits.containsKey(et)) {
                    var key = ForgeRegistries.ENTITY_TYPES.getKey(et);
                    var mobname = key.getPath();
                    var registered = false;
                    if (et.is(hunterTag)) {
                        registerMobSpirit(le, Spirits.TECH);
                        registered = true;
                    }
                    if (!registered) {
                        for (var namepart : mobname.split("_")) {
                            var spiritType = SpiritLabeler.SPIRIT_KEYWORDS.get(namepart);
                            if (spiritType == null) continue;
                            registerMobSpirit(le, spiritType);
                            registered = true;
                            break;
                        }
                    }
                    if (!registered) {
                        var modname = key.getNamespace();
                        if (modname.equals("macabre") || modname.equals("sons_of_sins") || modname.equals("clanginghowl") || modname.equals("bloodyhell")) {
                            registerMobSpirit(le, Spirits.FLESH);
                        } else if (modname.equals("botania")) {
                            registerMobSpirit(le, Spirits.NATURE);
                        } else if (modname.equals("netherman")) {
                            registerMobSpirit(le, Spirits.NETHER);
                        } else if (mob instanceof WaterAnimal || mob.getMobType() == MobType.WATER) {
                            registerMobSpirit(le, Spirits.WATER);
                        } else if (mob instanceof FlyingMob || mob instanceof FlyingAnimal || mob.isNoGravity()
                                || mob.getNavigation() instanceof FlyingPathNavigation) {
                            registerMobSpirit(le, Spirits.AIR);
                        } else if (mob.getMobType() == MobType.UNDEAD) {
                            registerMobSpirit(le, Spirits.DEATH);
                        } else if (mob instanceof Animal && !(mob instanceof TamableAnimal)) {
                            registerMobSpirit(le, Spirits.NATURE);
                        }
                    }
                }
                try {
                    if (mob.canBeLeashed(null)) {
                        leashable.add(et);
                    }
                } catch (NullPointerException ignored) {

                }
            }
            if (instance != null) {
                instance.discard();
            }
        }

        loadGeneratedBindings();
    }

    public static EntityType<?> getCycleType() {
        if (allIdolTypes.isEmpty()) return null;
        return allIdolTypes.get((int) ((System.currentTimeMillis() / 2000) % allIdolTypes.size()));
    }

    public static HashSet<ItemStack> getIdols(HashSet<EntityType<?>> entityTypes) {
        var stacks = new HashSet<ItemStack>();
        for (var et : entityTypes) {
            stacks.add(getIdol(et));
        }
        return stacks;
    }
}
