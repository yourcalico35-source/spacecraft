package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.LocalMapping;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Référence durable à un bloc précis hors de la logique d'actions (ancre d'un menu, entrée de la file différée, lot 2 :
 * terminal) : grille, position dans la grille et identifiant stable attendu (P9_DESIGN §4.2).
 *
 * <p>Survit aux scissions et fusions P8 de deux façons : {@link #rekey} applique tout de suite une relocalisation connue
 * (UUID de départ et d'arrivée, {@link LocalMapping}) ; {@link #resolve} suit sinon, à la demande, la chaîne des
 * relocalisations du registre ({@code ShipRegistry#resolve}) quand le bloc n'est plus à sa place. Dans les deux cas
 * l'identifiant stable est revérifié : une autre block entity arrivée à la même position n'est jamais prise pour lui.
 */
public record BlockLocator(GridKey grid, BlockPos pos, long blockId) {
	public BlockLocator {
		pos = pos.immutable();
	}

	public static final Codec<BlockLocator> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		GridKey.CODEC.fieldOf("grid").forGetter(BlockLocator::grid),
		BlockPos.CODEC.fieldOf("pos").forGetter(BlockLocator::pos),
		Codec.LONG.fieldOf("block_id").forGetter(BlockLocator::blockId)
	).apply(instance, BlockLocator::new));

	/** Bloc retrouvé : la référence à jour (relocalisée au besoin), son contexte et sa block entity. */
	public record Found(BlockLocator locator, GridContext context, SEBlockEntity blockEntity) {
	}

	/** Référence au bloc dans sa grille courante (identifiant tiré au besoin), ou null hors d'une grille. */
	public static @Nullable BlockLocator of(SEBlockEntity blockEntity) {
		GridContext context = blockEntity.gridContext();
		return context == null ? null : new BlockLocator(GridKey.of(context, blockEntity.gridPos()), blockEntity.gridPos(), blockEntity.blockId());
	}

	/**
	 * Applique une relocalisation : si la référence vise le vaisseau {@code from} et que {@code moved} accepte sa position
	 * (partie scindée ; toujours vrai pour une fusion), elle vise désormais {@code to}, position transformée par
	 * {@code mapping}. Sinon, inchangée.
	 */
	public BlockLocator rekey(UUID from, UUID to, LocalMapping mapping, Predicate<BlockPos> moved) {
		if (grid instanceof GridKey.Ship ship && ship.ship().equals(from) && moved.test(pos)) {
			return new BlockLocator(new GridKey.Ship(to), mapping.apply(pos), blockId);
		}
		return this;
	}

	/**
	 * Retrouve le bloc dans ce niveau : à sa place si la block entity porte toujours l'identifiant attendu, sinon (vaisseau
	 * disparu ou bloc parti) en suivant les relocalisations du registre. Null si introuvable.
	 */
	public @Nullable Found resolve(ServerLevel level) {
		Found direct = lookup(level, this);
		if (direct != null || !(grid instanceof GridKey.Ship ship)) {
			return direct;
		}
		ShipRegistry.Resolution resolution = ShipRegistry.get(level.getServer()).resolve(ship.ship(), pos, level.getGameTime());
		if (resolution == null) {
			return null;
		}
		return lookup(level, new BlockLocator(new GridKey.Ship(resolution.ship()), resolution.apply(pos), blockId));
	}

	private static @Nullable Found lookup(ServerLevel level, BlockLocator locator) {
		GridContext context = locator.grid().resolve(level);
		if (context == null) {
			return null;
		}
		if (context.getBlockEntity(locator.pos()) instanceof SEBlockEntity blockEntity && !blockEntity.isRemoved()
			&& (locator.blockId() == 0L || blockEntity.blockId() == locator.blockId())) {
			return new Found(locator, context, blockEntity);
		}
		return null;
	}
}
