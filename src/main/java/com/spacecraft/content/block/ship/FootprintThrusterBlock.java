package com.spacecraft.content.block.ship;

import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Propulseur à empreinte (fiches 07 à 09) : 24 orientations, pose {@code FACE_OUT} (dos contre la face cliquée, avant hors d'elle),
 * block entity {@link ThrusterBlockEntity} sur la case principale (au dos). L'avant du modèle est la sortie de la poussée :
 * {@code SEBlock.facing} rend cette direction pour toutes les cases et le vaisseau est poussé dans le sens opposé. La poussée est
 * appliquée au centre de masse du vaisseau (aucun couple) : la taille du bloc ne change que la répartition de sa masse.
 *
 * <p>Chaque bloc passe au constructeur les ancres de ses effets de poussée ({@link ThrusterVisuals}, THRUSTER_EFFECTS_DESIGN §5.5,
 * « Branchement »), relevées sur sa maquette. Elles sont validées contre l'empreinte à l'enregistrement
 * ({@link ThrusterVisual#validated}) : bouches dans la face avant, hélice dans son disque ; une erreur fait échouer le chargement.
 */
public abstract class FootprintThrusterBlock extends FootprintEntityBlock implements ThrusterTypeBlock {
	private final ThrusterType type;
	private final BlockDefinitions.ThrusterDefinition definition;
	private final ThrusterVisual visual;

	/** Petite taille d'une famille : la définition de la famille (poussée, puissance, masse). */
	protected FootprintThrusterBlock(Properties properties, MultiCellSpec spec, ThrusterType type, ThrusterVisual visual) {
		this(properties, spec, type, type.definition(), visual);
	}

	/** Grande taille d'une famille : sa propre définition (poussée, puissance, masse). */
	protected FootprintThrusterBlock(Properties properties, MultiCellSpec spec, ThrusterType type, BlockDefinitions.ThrusterDefinition definition,
		ThrusterVisual visual) {
		super(properties, spec);
		this.type = type;
		this.definition = definition;
		Footprint footprint = spec.footprint();
		this.visual = visual.validated(type, footprint.sizeX(), footprint.sizeY(), footprint.sizeZ(), getDescriptionId());
	}

	@Override
	public final ThrusterType type() {
		return type;
	}

	@Override
	public final BlockDefinitions.ThrusterDefinition definition() {
		return definition;
	}

	@Override
	public final ThrusterVisual visual() {
		return visual;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new ThrusterBlockEntity(pos, state);
	}

	/** Le contrôleur du vaisseau pilote la block entity : aucun tick propre. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	public boolean isInteractive(BlockState state) {
		return false;
	}
}
