package com.spacecraft.grid;

import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.grid.construction.ConstructionAccess;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.pressure.RoomManager;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Seul accès au monde des blocs fonctionnels (règle R1) : une machine ne lit ni n'écrit jamais
 * le {@link Level} par position, elle passe par ce contexte. Le même code tourne ainsi dans le
 * monde (grille statique, {@code WorldGridContext}) et à bord d'un vaisseau.
 *
 * <p>Les positions sont en coordonnées de grille : position monde pour une grille statique,
 * position locale pour un vaisseau (règle R2). Les contextes n'existent que côté serveur.
 */
public interface GridContext {
	/** Niveau réel (aussi pour un vaisseau) : {@code isClientSide}, aléatoire, heure, recettes. */
	Level level();

	boolean isShip();

	/** Entité du vaisseau hôte ; vide pour une grille statique. Un vaisseau peut préciser le type de retour. */
	Optional<? extends Entity> ship();

	/** Grille à laquelle ce contexte est rattaché (énergie, convoyeurs). */
	BlockGrid grid();

	BlockState getBlockState(BlockPos gridPos);

	/**
	 * La case {@code gridPos} est-elle chargée (lecture et écriture sans charger de chunk) ? Dans le monde : {@code Level#isLoaded} ;
	 * à bord, le stockage du vaisseau est toujours entier en mémoire (défaut : vrai). Sert aux écritures sur plusieurs cases d'un bloc
	 * à cheval sur deux chunks ({@code VisualStateSync#writeCells}).
	 */
	default boolean isLoaded(BlockPos gridPos) {
		return true;
	}

	@Nullable BlockEntity getBlockEntity(BlockPos gridPos);

	/** Modifie un état de bloc (drapeaux de {@link net.minecraft.world.level.block.Block#UPDATE_ALL} etc.). */
	void setBlockState(BlockPos gridPos, BlockState state, int flags);

	/** Marque les données du bloc comme modifiées (sauvegarde du chunk ou du vaisseau). */
	void markDirty(BlockPos gridPos);

	/**
	 * Pousse aux clients la donnée de mise à jour de la block entity ({@code getUpdatePacket}) : dans le monde, comme un
	 * changement d'état de bloc ; à bord, sans effet (chaque bloc a son propre payload, P6b). Par défaut, rien.
	 */
	default void syncBlockEntity(BlockPos gridPos) {
	}

	/** Point de grille vers le monde (identité pour une grille statique). */
	Vec3 toWorld(Vec3 gridPoint);

	/** Direction de grille vers le monde (identité pour une grille statique). */
	Vec3 toWorldDir(Vec3 gridDir);

	/** Gravité naturelle au bloc, en m/s², exprimée dans le repère de la grille. */
	Vec3 gravityAt(BlockPos gridPos);

	/** Densité de l'atmosphère, de 0 (vide) à 1 (niveau de la mer). */
	double atmosphereDensity(BlockPos gridPos);

	/**
	 * Éclairement solaire reçu par une face quelconque du bloc (face active d'un panneau solaire), de 0 à 1 : incidence du soleil
	 * sur la normale de la face (nulle sous l'horizon d'une planète), exposition au ciel et météo, ou rayon vers le soleil dans
	 * l'espace ({@code SolarExposure}).
	 */
	float sunExposure(BlockPos gridPos, Direction gridFace);

	/**
	 * Entrée de construction stockée pour ce bloc (bloc incomplet ou endommagé), ou null (bloc complet, non constructible,
	 * ou chunk non chargé). Brute : la lire avec {@link ConstructionAccess#read}.
	 */
	@Nullable ConstructionState constructionState(BlockPos gridPos);

	/** Écrit ({@code null} : retire) l'entrée de construction du bloc : chunk du monde ou table du vaisseau. */
	void setConstructionState(BlockPos gridPos, @Nullable ConstructionState state);

	/** Peinture du bloc ({@code Paint}, 0 : non peint) : chunk du monde ou stockage du vaisseau. */
	int paint(BlockPos gridPos);

	/** Peint le bloc (0 : retire la peinture), sans contrôle de droits ; vrai si sa peinture a changé. */
	boolean setPaint(BlockPos gridPos, int paint);

	/**
	 * Intégrité au-dessus du seuil critique (P4) ; toujours vrai pour un bloc non constructible. Case secondaire d'un bloc de
	 * plusieurs cases (moitié haute d'une porte de 2 blocs) : celle de sa case principale, seule à porter une entrée.
	 */
	default boolean isFunctional(BlockPos gridPos) {
		BlockState state = getBlockState(gridPos);
		if (state.getBlock() instanceof MultiCellBlock) {
			BlockPos owner = MultiCellBlock.owner(gridPos, state, this::getBlockState);
			if (!owner.equals(gridPos)) {
				gridPos = owner;
				state = getBlockState(owner);
			}
		}
		return ConstructionAccess.isFunctional(state, constructionState(gridPos));
	}

	/** Donne l'objet au joueur s'il y en a un et qu'il a la place, sinon le lâche près du bloc. */
	void dropOrGive(BlockPos gridPos, ItemStack stack, @Nullable Player to);

	/** Comme {@link #dropOrGive}, mais ce qui tombe reste en une seule pile (contenu d'un très grand conteneur : {@link BulkDrops}). */
	void dropWholeOrGive(BlockPos gridPos, ItemStack stack, @Nullable Player to);

	void playSound(BlockPos gridPos, SoundEvent sound, float volume, float pitch);

	/** Le joueur est-il assez proche pour utiliser le bloc (menus, interactions) ? */
	boolean canInteract(Player player, BlockPos gridPos);

	/**
	 * Pièces pressurisées de cette grille (P7) : celles du monde du niveau pour une grille statique, celles du vaisseau à
	 * bord. Positions de grille.
	 */
	RoomManager rooms();

	/**
	 * La forme (relative au bloc {@code gridPos}) chevauche-t-elle une entité qui gêne la pose (joueur, mob) ? Dans le monde :
	 * {@code isUnobstructed} vanilla ; à bord : joueurs attachés au vaisseau, dans le repère local. Sert à la fermeture des
	 * portes (P7).
	 */
	boolean isObstructed(BlockPos gridPos, VoxelShape shape);
}
