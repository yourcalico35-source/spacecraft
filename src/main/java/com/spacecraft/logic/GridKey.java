package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Désignation durable d'une grille (P9_DESIGN §4.2, {@code ConstructRef}) : un vaisseau par son UUID, ou une grille
 * statique par sa dimension et la position monde d'un de ses blocs (les grilles statiques ne sont pas persistées : elles
 * se retrouvent par un bloc). Sert d'ancre aux références gardées d'un tick à l'autre ({@link BlockLocator}).
 */
public sealed interface GridKey permits GridKey.Ship, GridKey.World {
	Kind kind();

	enum Kind implements StringRepresentable {
		SHIP("ship"),
		WORLD("world");

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);
		private final String name;

		Kind(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return name;
		}
	}

	/** Vaisseau, par son UUID (suivi par les relocalisations de {@code ShipRegistry} après une scission ou une fusion). */
	record Ship(UUID ship) implements GridKey {
		@Override
		public Kind kind() {
			return Kind.SHIP;
		}
	}

	/** Grille statique de la dimension contenant la position monde {@code anchor}. */
	record World(ResourceKey<Level> dimension, BlockPos anchor) implements GridKey {
		public World {
			anchor = anchor.immutable();
		}

		@Override
		public Kind kind() {
			return Kind.WORLD;
		}
	}

	/** Grille du contexte, ancrée au bloc {@code gridPos} pour une grille statique. */
	static GridKey of(GridContext context, BlockPos gridPos) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return new Ship(ship.getUUID());
		}
		return new World(context.level().dimension(), gridPos);
	}

	/** Contexte courant de la grille dans ce niveau, ou null (vaisseau absent, autre dimension, plus de grille). */
	default @Nullable GridContext resolve(ServerLevel level) {
		return switch (this) {
			case Ship ship -> level.getEntity(ship.ship()) instanceof ShipEntity entity && !entity.isRemoved()
				&& entity.blockEntityHost() instanceof ShipBlockEntityHost host ? host.context() : null;
			case World world -> {
				if (!world.dimension().equals(level.dimension())) {
					yield null;
				}
				StaticGrid grid = StaticGridManager.get(level).gridAt(world.anchor());
				yield grid == null ? null : grid.context();
			}
		};
	}

	Codec<GridKey> CODEC = Kind.CODEC.dispatch("kind", GridKey::kind, kind -> switch (kind) {
		case SHIP -> UUIDUtil.CODEC.fieldOf("ship").xmap(Ship::new, Ship::ship);
		case WORLD -> worldCodec();
	});

	private static MapCodec<World> worldCodec() {
		return RecordCodecBuilder.mapCodec(instance -> instance.group(
			ResourceKey.codec(Registries.DIMENSION).fieldOf("dimension").forGetter(World::dimension),
			BlockPos.CODEC.fieldOf("anchor").forGetter(World::anchor)
		).apply(instance, World::new));
	}
}
