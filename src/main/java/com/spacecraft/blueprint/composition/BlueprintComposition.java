package com.spacecraft.blueprint.composition;

import com.spacecraft.blueprint.BlueprintData;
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
 * d'une porte ou d'une grande plante posée sur sa moitié basse, la tête d'un lit à côté de son pied.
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
	/** Un bloc du plan : rôle et nombre. */
	public record Entry(Block block, BlockRole role, int count) {
	}

	/** Un rôle présent : nombre de blocs, et son bloc représentatif (icône : le plus nombreux qui a un objet). */
	public record RoleTotal(BlockRole role, int count, Block representative) {
	}

	public BlueprintComposition {
		entries = List.copyOf(entries);
		roles = List.copyOf(roles);
	}

	/** Composition du plan ; parcourt ses blocs une fois (n'importe quel fil : le plan n'est jamais modifié). */
	public static BlueprintComposition of(BlueprintData plan) {
		Map<Block, int[]> counts = new IdentityHashMap<>();
		plan.forEachBlock((x, y, z, state) -> {
			if (counted(plan, new BlockPos(x, y, z), state)) {
				counts.computeIfAbsent(state.getBlock(), block -> new int[1])[0]++;
			}
		});
		return from(counts, block -> BlockRoles.of(BuiltInRegistries.BLOCK.getKey(block)),
			block -> BuiltInRegistries.BLOCK.getKey(block).toString(), block -> block.asItem() != Items.AIR);
	}

	/**
	 * La case {@code pos} d'état {@code state} compte-t-elle pour un bloc ? Non pour une case secondaire ou rattachée liée à sa case
	 * principale, pour un débris, pour la moitié haute d'un bloc Minecraft de deux cases posée sur sa moitié basse, pour la tête
	 * d'un lit à côté de son pied.
	 */
	static boolean counted(BlueprintData plan, BlockPos pos, BlockState state) {
		Function<BlockPos, BlockState> blocks = plan::getBlockState;
		if (MultiCellBlock.linkedMain(pos, state, blocks) != null || MultiCellBlock.isDebris(pos, state, blocks)) {
			return false;
		}
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
			BlockState below = plan.getBlockState(pos.below());
			return !(below.is(state.getBlock()) && below.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER);
		}
		if (state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
			&& state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
			Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
			BlockState foot = plan.getBlockState(pos.relative(facing.getOpposite()));
			return !(foot.is(state.getBlock()) && foot.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT);
		}
		return true;
	}

	/**
	 * Trie et totalise des nombres par bloc ({@code counts}, nombres positifs) : rôle par {@code role}, départage par {@code key},
	 * icône possible par {@code hasIcon}. Pur (tests JUnit avec des rôles imposés).
	 */
	static BlueprintComposition from(Map<Block, int[]> counts, Function<Block, BlockRole> role, Function<Block, String> key,
		Predicate<Block> hasIcon) {
		List<Entry> entries = new ArrayList<>(counts.size());
		Map<Block, String> keys = new IdentityHashMap<>();
		for (Map.Entry<Block, int[]> count : counts.entrySet()) {
			if (count.getValue()[0] > 0) {
				entries.add(new Entry(count.getKey(), role.apply(count.getKey()), count.getValue()[0]));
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
