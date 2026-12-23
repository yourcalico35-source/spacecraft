package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Bloc de fusion (P8_DESIGN §6.5) : décompte transitoire d'alignement avec un bloc de fusion d'un autre vaisseau (rien n'est
 * sauvegardé : un alignement interrompu par un déchargement repart de zéro). Rempli par la détection de fusion du lot C ;
 * au lot B1, simple support du bloc et de son décompte.
 */
public class MergeBlockEntity extends SEBlockEntity {
	/** Partenaire suivi (identifiant d'exécution choisi par la détection) et ticks d'alignement consécutifs. */
	private @Nullable Object partner;
	private int alignedTicks;

	public MergeBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.MERGE_BLOCK, pos, state);
	}

	/** Ticks d'alignement consécutifs avec le partenaire courant. */
	public int alignedTicks() {
		return alignedTicks;
	}

	/** Partenaire du décompte en cours, ou null. */
	public @Nullable Object partner() {
		return partner;
	}

	/**
	 * Un tick d'alignement avec {@code partner} : le décompte continue s'il s'agit du même partenaire, repart à 1 sinon.
	 * Renvoie le nombre de ticks consécutifs.
	 */
	public int countAligned(Object partner) {
		if (!partner.equals(this.partner)) {
			this.partner = partner;
			alignedTicks = 0;
		}
		return ++alignedTicks;
	}

	/** Alignement interrompu : le décompte repart de zéro. */
	public void resetAlignment() {
		partner = null;
		alignedTicks = 0;
	}
}
