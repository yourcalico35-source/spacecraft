package com.spacecraft.ship.storage;

import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintSection;
import java.util.function.Predicate;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;

/** Section 16³ d'un vaisseau : palette de blocs + nombre de blocs non vides, et peintures s'il y en a ({@link PaintSection}). */
public final class ShipSection {
	public static final int SIZE = 16;

	private final PalettedContainer<BlockState> states;
	private int nonAirCount;
	/** Cases de voile d'un champ de force, comprises dans {@link #nonAirCount}. */
	private int veilCount;
	/** Peintures des blocs, ou null si aucun n'est peint. */
	private @Nullable PaintSection paint;

	public ShipSection() {
		this(new PalettedContainer<>(Blocks.AIR.defaultBlockState(), ShipBlockStorage.STATE_STRATEGY));
	}

	ShipSection(PalettedContainer<BlockState> states) {
		this.states = states;
		recount();
	}

	private ShipSection(PalettedContainer<BlockState> states, int nonAirCount, int veilCount, @Nullable PaintSection paint) {
		this.states = states;
		this.nonAirCount = nonAirCount;
		this.veilCount = veilCount;
		this.paint = paint;
	}

	/**
	 * Copie indépendante ({@link PalettedContainer#copy}, sans le détecteur de concurrence des écritures). Sert d'instantané
	 * au maillage asynchrone du client (P8 lot F) : la copie est lue par un autre thread, jamais modifiée.
	 */
	public ShipSection copy() {
		return new ShipSection(states.copy(), nonAirCount, veilCount, paint == null ? null : paint.copy());
	}

	/** Coordonnées dans la section (0..15). */
	public BlockState get(int x, int y, int z) {
		return states.get(x, y, z);
	}

	/** Pose un bloc et renvoie l'ancien. */
	BlockState set(int x, int y, int z, BlockState state) {
		BlockState previous = states.getAndSet(x, y, z, state);
		if (previous.isAir() != state.isAir()) {
			nonAirCount += state.isAir() ? -1 : 1;
		}
		veilCount += (ForceFieldBlock.is(state) ? 1 : 0) - (ForceFieldBlock.is(previous) ? 1 : 0);
		return previous;
	}

	/** Peinture du bloc ({@link Paint}), coordonnées dans la section. */
	public int getPaint(int x, int y, int z) {
		return paint == null ? Paint.NONE : paint.get(x, y, z);
	}

	/** Un bloc de la section est-il peint ? */
	public boolean hasPaint() {
		return paint != null;
	}

	/** Écrit la peinture d'un bloc et renvoie l'ancienne. */
	int setPaint(int x, int y, int z, int value) {
		if (paint == null) {
			if (!Paint.isPainted(value)) {
				return Paint.NONE;
			}
			paint = new PaintSection();
		}
		int previous = paint.set(x, y, z, value);
		if (paint.isEmpty()) {
			paint = null;
		}
		return previous;
	}

	/** Peintures de la section (à ne pas modifier), ou null. */
	@Nullable PaintSection paint() {
		return paint;
	}

	/**
	 * Faux si aucun état de la section ne vérifie {@code predicate} ; vrai s'il y en a peut-être un (la palette garde des états
	 * qui ne sont plus posés). Lecture de la palette seulement : sert à sauter les sections sans émetteur de lumière.
	 */
	public boolean maybeHas(Predicate<BlockState> predicate) {
		return states.maybeHas(predicate);
	}

	public int nonAirCount() {
		return nonAirCount;
	}

	/** Cases de voile d'un champ de force. */
	int veilCount() {
		return veilCount;
	}

	public boolean isEmpty() {
		return nonAirCount == 0;
	}

	/**
	 * Même contenu que {@code other} : mêmes peintures et 4096 états identiques (comparaison d'identité, les états de bloc sont uniques).
	 * Sert à réutiliser le maillage d'une section après un changement de dimension (P6b).
	 */
	public boolean contentEquals(ShipSection other) {
		if (other == this) {
			return true;
		}
		if (other.nonAirCount != nonAirCount || (paint == null) != (other.paint == null) || paint != null && !paint.contentEquals(other.paint)) {
			return false;
		}
		for (int y = 0; y < SIZE; y++) {
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					if (states.get(x, y, z) != other.states.get(x, y, z)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	PalettedContainer<BlockState> states() {
		return states;
	}

	/** Réseau : blocs, puis un octet « peinte ou non » et les peintures. */
	void write(FriendlyByteBuf buf) {
		states.write(buf);
		buf.writeBoolean(paint != null);
		if (paint != null) {
			paint.write(buf);
		}
	}

	/** Octets écrits par {@link #write}, sans encoder. */
	int networkSize() {
		return states.getSerializedSize() + 1 + (paint == null ? 0 : paint.networkSize());
	}

	static ShipSection read(FriendlyByteBuf buf) {
		PalettedContainer<BlockState> states = new PalettedContainer<>(Blocks.AIR.defaultBlockState(), ShipBlockStorage.STATE_STRATEGY);
		states.read(buf);
		ShipSection section = new ShipSection(states);
		if (buf.readBoolean()) {
			PaintSection paint = PaintSection.read(buf);
			section.paint = paint.isEmpty() ? null : paint;
		}
		return section;
	}

	private void recount() {
		int[] count = {0, 0};
		states.count((state, n) -> {
			if (!state.isAir()) {
				count[0] += n;
			}
			if (ForceFieldBlock.is(state)) {
				count[1] += n;
			}
		});
		nonAirCount = count[0];
		veilCount = count[1];
	}
}
