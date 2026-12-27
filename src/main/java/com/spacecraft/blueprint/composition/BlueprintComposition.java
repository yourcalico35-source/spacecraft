package com.spacecraft.blueprint.composition;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.GridCells;
import com.spacecraft.blueprint.PlanGrid;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * Composition d'un plan (P9_DESIGN §9.9, composition) : nombre de blocs par bloc et par rôle ({@link BlockRole}). Code commun,
 * sans état : le client l'affiche dans le panneau d'aperçu, le serveur pourra le reprendre (infobulle d'une annonce).
 *
 * <p><b>Comptage</b> : par bloc, pas par état (un escalier compte pour un, quelle que soit son orientation). Un bloc de plusieurs
 * cases compte une fois : seule compte la case principale d'un bloc à empreinte, d'une porte coulissante ou d'une porte de
 * hangar (cases secondaires et cases rattachées, {@link MultiCellBlock#linkedMain}) ; une case secondaire orpheline qui est un
 * débris ({@link MultiCellBlock#isDebris}) ne compte pas. Même règle pour les blocs Minecraft de deux cases : la moitié haute
 * d'une porte ou d'une grande plante posée sur sa moitié basse, la tête d'un lit à côté de son pied. Toutes les grilles du plan comptent,
 * parties mobiles et têtes d'articulation comprises (P9_DESIGN §9.12).
 *
 * <p><b>Composants</b> ({@link #components()}) : ce que prennent les soudeuses pour tout bâtir, tête de chaque partie mobile comprise (sa
 * première unité la fait naître, le reste se soude). Un bloc qu'elles ne posent pas n'y est pas ({@link Entry#welded}) : bloc Minecraft, à
 * poser à la main ; case indicative ({@link GridCells#constructible}), comme un ancien bloc caché ou la tête d'un bras copié seul.
 *
 * <p><b>Ordre</b> : {@link #entries} par rôle (ordre de {@link BlockRole}), puis par nombre décroissant, puis par identifiant ;
 * {@link #roles} : les rôles présents dans l'ordre de {@link BlockRole}, chacun avec son total et son bloc le plus nombreux qui a
 * un objet (icône ; à défaut, son bloc le plus nombreux).
 *
 * @param entries blocs comptés, triés
 * @param roles   rôles présents, dans l'ordre d'affichage
 * @param total   nombre total de blocs comptés
 */
public record BlueprintComposition(List<Entry> entries, List<RoleTotal> roles, int total) {
	/**
	 * Un bloc du plan : rôle et nombre.
	 *
	 * @param welded nombre de ceux que posent les soudeuses (0 à {@code count})
	 */
	public record Entry(Block block, BlockRole role, int count, int welded) {
	}

	/** Un rôle présent : nombre de blocs, et son bloc représentatif (icône : le plus nombreux qui a un objet). */
	public record RoleTotal(BlockRole role, int count, Block representative) {
	}

	/** Nombre d'unités d'un composant. */
	public record ComponentTotal(Item item, int count) {
	}

	public BlueprintComposition {
		entries = List.copyOf(entries);
		roles = List.copyOf(roles);
	}

	/** Composition du plan ; parcourt ses blocs une fois (n'importe quel fil : le plan n'est jamais modifié). */
	public static BlueprintComposition of(BlueprintData plan) {
		Map<Block, int[]> counts = new IdentityHashMap<>();
		for (int index = 0; index <= plan.parts().size(); index++) {
			PlanGrid grid = plan.grid(index);
			BlueprintPart part = index == 0 ? null : plan.parts().get(index - 1);
			grid.forEachBlock((x, y, z, state) -> {
				BlockPos pos = new BlockPos(x, y, z);
				if (counted(grid, pos, state)) {
					int[] count = counts.computeIfAbsent(state.getBlock(), block -> new int[2]);
					count[0]++;
					// Seule la tête d'une partie mobile se paie, à sa base ; toute autre tête du plan est une case indicative.
					if (GridCells.constructible(state) || part != null && pos.equals(part.head()) && state.getBlock() instanceof JointHeadBlock) {
						count[1]++;
					}
				}
			});
		}
		return from(counts, block -> BlockRoles.of(BuiltInRegistries.BLOCK.getKey(block)),
			block -> BuiltInRegistries.BLOCK.getKey(block).toString(), block -> block.asItem() != Items.AIR);
	}

	/**
	 * La case {@code pos} d'état {@code state} compte-t-elle pour un bloc ? Non pour une case secondaire ou rattachée liée à sa case
	 * principale, pour un débris, pour la moitié haute d'un bloc Minecraft de deux cases posée sur sa moitié basse, pour la tête
	 * d'un lit à côté de son pied.
	 */
	static boolean counted(PlanGrid grid, BlockPos pos, BlockState state) {
		Function<BlockPos, BlockState> blocks = grid::getBlockState;
		if (MultiCellBlock.linkedMain(pos, state, blocks) != null || MultiCellBlock.isDebris(pos, state, blocks)) {
			return false;
		}
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
			BlockState below = grid.getBlockState(pos.below());
			return !(below.is(state.getBlock()) && below.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER);
		}
		if (state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
			&& state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
			Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
			BlockState foot = grid.getBlockState(pos.relative(facing.getOpposite()));
			return !(foot.is(state.getBlock()) && foot.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT);
		}
		return true;
	}

	/**
	 * Trie et totalise des nombres par bloc ({@code counts} : nombre, dont posés par les soudeuses) : rôle par {@code role}, départage par
	 * {@code key}, icône possible par {@code hasIcon}. Pur (tests JUnit avec des rôles imposés).
	 */
	static BlueprintComposition from(Map<Block, int[]> counts, Function<Block, BlockRole> role, Function<Block, String> key,
		Predicate<Block> hasIcon) {
		List<Entry> entries = new ArrayList<>(counts.size());
		Map<Block, String> keys = new IdentityHashMap<>();
		for (Map.Entry<Block, int[]> count : counts.entrySet()) {
			if (count.getValue()[0] > 0) {
				entries.add(new Entry(count.getKey(), role.apply(count.getKey()), count.getValue()[0], count.getValue()[1]));
				keys.put(count.getKey(), key.apply(count.getKey()));
			}
		}
		entries.sort(Comparator.comparingInt((Entry entry) -> entry.role().ordinal()).thenComparing(Comparator.comparingInt(Entry::count).reversed())
			.thenComparing(entry -> keys.get(entry.block())));
		List<RoleTotal> roles = new ArrayList<>();
		int total = 0;
		for (Entry entry : entries) {
			total += entry.count();
			RoleTotal last = roles.isEmpty() ? null : roles.getLast();
			if (last != null && last.role() == entry.role()) {
				Block representative = hasIcon.test(last.representative()) || !hasIcon.test(entry.block()) ? last.representative() : entry.block();
				roles.set(roles.size() - 1, new RoleTotal(last.role(), last.count() + entry.count(), representative));
			} else {
				roles.add(new RoleTotal(entry.role(), entry.count(), entry.block()));
			}
		}
		return new BlueprintComposition(entries, roles, total);
	}

	/** Composants à souder pour tout le plan, du plus nombreux au moins nombreux. */
	public List<ComponentTotal> components() {
		return components(entries);
	}

	/** Composants à souder pour ces blocs, du plus nombreux au moins nombreux, puis par identifiant. */
	public static List<ComponentTotal> components(List<Entry> entries) {
		Map<Item, Integer> units = new IdentityHashMap<>();
		for (Entry entry : entries) {
			ConstructionDefinition def = entry.welded() == 0 ? null : ConstructionDefinitions.get(entry.block());
			if (def != null) {
				for (ConstructionDefinition.ComponentGroup group : def.groups()) {
					units.merge(group.item(), group.count() * entry.welded(), Integer::sum);
				}
			}
		}
		return units.entrySet().stream().map(unit -> new ComponentTotal(unit.getKey(), unit.getValue()))
			.sorted(Comparator.comparingInt(ComponentTotal::count).reversed()
				.thenComparing(component -> BuiltInRegistries.ITEM.getKey(component.item()).toString())).toList();
	}

	/** Nombre de blocs du rôle {@code role} (0 s'il est absent). */
	public int count(BlockRole role) {
		for (RoleTotal total : roles) {
			if (total.role() == role) {
				return total.count();
			}
		}
		return 0;
	}

	/** Nombre de blocs {@code block} (0 s'il est absent). */
	public int count(Block block) {
		for (Entry entry : entries) {
			if (entry.block() == block) {
				return entry.count();
			}
		}
		return 0;
	}
}
