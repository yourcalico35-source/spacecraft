package com.spacecraft.pressure.ship;

import com.spacecraft.pressure.AirtightProfile;
import com.spacecraft.pressure.Airtightness;
import com.spacecraft.pressure.LeakReason;
import com.spacecraft.pressure.RoomSpace;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Cases d'un vaisseau pour le solveur, en coordonnées locales (P7_DESIGN §4.1) : une case hors de la boîte englobante des
 * blocs (bornes incluses) est extérieure ; tous les blocs sont en mémoire, une case n'est donc jamais inconnue. Les
 * pièces ne dépendent pas de la pose : un vaisseau qui tourne ou file garde ses pièces telles quelles.
 */
public final class ShipRoomSpace implements RoomSpace {
	private final ShipBlockStorage storage;
	private final Function<BlockState, AirtightProfile> rule;
	private final @Nullable BoundingBox bounds;
	private AirtightProfile profile = AirtightProfile.EMPTY;
	private boolean exposed;

	public ShipRoomSpace(ShipBlockStorage storage) {
		this(storage, Airtightness::profile);
	}

	/** Vue avec une autre règle de profil ({@link Airtightness#oldProfile}). */
	ShipRoomSpace(ShipBlockStorage storage, Function<BlockState, AirtightProfile> rule) {
		this.storage = storage;
		this.rule = rule;
		this.bounds = storage.bounds();
	}

	@Override
	public int probe(long pos) {
		int x = BlockPos.getX(pos);
		int y = BlockPos.getY(pos);
		int z = BlockPos.getZ(pos);
		if (bounds == null || !bounds.isInside(x, y, z)) {
			profile = AirtightProfile.EMPTY;
			exposed = true;
			return CELL;
		}
		profile = rule.apply(storage.getBlockState(x, y, z));
		exposed = false;
		return CELL;
	}

	@Override
	public AirtightProfile profile() {
		return profile;
	}

	@Override
	public boolean exposed() {
		return exposed;
	}

	@Override
	public @Nullable LeakReason exposedReason() {
		return exposed ? LeakReason.BOUNDS : null;
	}

	@Override
	public long chunkOf(long pos) {
		return 0L;
	}
}
