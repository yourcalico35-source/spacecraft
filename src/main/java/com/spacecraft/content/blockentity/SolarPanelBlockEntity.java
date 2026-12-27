package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.power.SolarPanel;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.solar.SolarBudget;
import com.spacecraft.space.solar.SolarExposure;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Panneau solaire : production renouvelable proportionnelle à l'éclairement de sa face active
 * ({@link SolarPanel#cellFace} : incidence du soleil, exposition au ciel, météo ; dans l'espace, rayon vers le soleil fixe ;
 * à bord, ombre propre du vaisseau) et à la puissance crête de son bloc. Un panneau à sa vraie taille compte la moyenne de ses cases à
 * cellules ({@link SolarPanel#cellBlocks}). Rien à sauvegarder.
 *
 * <p>Cadence du recalcul (P6B_DESIGN §4.2) : 20 ticks dans l'overworld (inchangé) ; 200 ticks pour une grille statique de
 * l'espace (soleil fixe) ; à bord, 20 ticks si la pose a changé de plus de 2° ou d'un bloc depuis le dernier calcul, 200
 * sinon. Les recalculs sont étalés (décalage selon la position) et les rayons plafonnés par niveau et par tick
 * ({@link SolarBudget}) : sans budget, le panneau garde sa valeur et réessaie au tick suivant, les jamais calculés puis les calculs les
 * plus anciens passant d'abord. Un panneau réorienté sur place
 * garde sa block entity : un changement de face active force le recalcul.
 */
public class SolarPanelBlockEntity extends SEBlockEntity implements PowerProducer {
	private static final int EXPOSURE_INTERVAL = 20;
	/** Soleil fixe et pose inchangée : recalcul rare (le budget des rayons sert aux panneaux qui bougent). */
	private static final int STATIC_INTERVAL = 200;
	/** Seuils de changement de pose d'un vaisseau qui ramènent la cadence à {@link #EXPOSURE_INTERVAL}. */
	private static final double POSE_ANGLE_RADIANS = Math.toRadians(2.0);
	private static final double POSE_DISTANCE = 1.0;
	/** Au-delà, le panneau n'est plus tické (chunk inactif) : on ne compte plus sur sa production. */
	private static final int STALE_TICKS = 40;

	private double available;
	private double output;
	private long lastTick = Long.MIN_VALUE;
	/** Tick de jeu du dernier calcul ({@code Long.MIN_VALUE} : jamais) ; un calcul refusé faute de budget est retenté au tick suivant. */
	private long computedAt = Long.MIN_VALUE;
	private boolean retry;
	/** Face active au dernier calcul (null : jamais). */
	private @Nullable Direction lastFace;
	/** Pose du vaisseau porteur au dernier calcul (à bord). */
	private @Nullable Vec3 lastPosition;
	private final Quaterniond lastRotation = new Quaterniond();

	public SolarPanelBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.SOLAR_PANEL, pos, state);
	}

	/** Puissance crête du bloc (panneau de base si l'état n'est pas un panneau, par prudence). */
	public double maxOutput() {
		return getBlockState().getBlock() instanceof SolarPanel panel
			? panel.definition().maxOutputMW() : BlockDefinitions.SOLAR_PANEL.maxOutputMW();
	}

	@Override
	public void serverTick(GridContext context) {
		long gameTime = context.level().getGameTime();
		lastTick = gameTime;
		if (!(context.level() instanceof ServerLevel level)) {
			return;
		}
		ShipEntity ship = context.ship().orElse(null) instanceof ShipEntity s ? s : null;
		Direction face = SolarPanel.faceOf(getBlockState());
		boolean due;
		if (!computed() || retry || face != lastFace) {
			due = true;
		} else if (level.dimensionType().hasSkyLight() && ship == null) {
			// Overworld, grille statique : comme en P1.
			due = gameTime % EXPOSURE_INTERVAL == 0;
		} else {
			int interval = ship != null && poseChanged(ship) ? EXPOSURE_INTERVAL : level.dimensionType().hasSkyLight() ? EXPOSURE_INTERVAL : STATIC_INTERVAL;
			due = (gameTime + (gridPos().hashCode() & 0xFFFF)) % interval == 0;
		}
		if (!due) {
			return;
		}
		List<BlockPos> cells = SolarPanel.cellBlocksOf(getBlockState(), gridPos());
		int rays = SolarExposure.raysNeeded(level, ship != null) * cells.size();
		// Réorienté sur place : sa valeur est celle d'une autre face, il passe avec les jamais calculés.
		if (rays > 0 && !SolarBudget.tryConsume(level, rays, face == lastFace ? computedAt : Long.MIN_VALUE)) {
			retry = true;
			return;
		}
		retry = false;
		computedAt = gameTime;
		available = maxOutput() * meanExposure(context, cells, face);
		lastFace = face;
		if (ship != null) {
			ShipTransform pose = ship.getTransform();
			lastPosition = new Vec3(pose.position().x(), pose.position().y(), pose.position().z());
			lastRotation.set(pose.rotation());
		}
	}

	/** Éclairement moyen des cases qui portent les cellules : à demi à l'ombre, un panneau de huit cases donne la moitié. */
	private static double meanExposure(GridContext context, List<BlockPos> cells, Direction face) {
		double sum = 0.0;
		for (BlockPos cell : cells) {
			sum += context.sunExposure(cell, face);
		}
		return sum / cells.size();
	}

	/** La pose du vaisseau a changé de plus de 2° ou d'un bloc depuis le dernier calcul. */
	private boolean poseChanged(ShipEntity ship) {
		if (lastPosition == null) {
			return true;
		}
		ShipTransform pose = ship.getTransform();
		Vec3 position = new Vec3(pose.position().x(), pose.position().y(), pose.position().z());
		double dot = Math.min(1.0, Math.abs(lastRotation.dot(new Quaterniond(pose.rotation()))));
		return position.distanceToSqr(lastPosition) > POSE_DISTANCE * POSE_DISTANCE || 2.0 * Math.acos(dot) > POSE_ANGLE_RADIANS;
	}

	/** Le premier calcul d'éclairement a été fait (tests : une production nulle n'est pas un panneau jamais calculé). */
	public boolean computed() {
		return computedAt != Long.MIN_VALUE;
	}

	/** Tick de jeu du dernier calcul d'éclairement, {@code Long.MIN_VALUE} s'il n'y en a pas (tests). */
	public long computedAt() {
		return computedAt;
	}

	/** Éclairement relatif au dernier calcul (0 à 1), pour les tests et l'affichage. */
	public double exposure() {
		double max = maxOutput();
		return max > 0.0 ? available / max : 0.0;
	}

	@Override
	public PowerSource source() {
		return PowerSource.RENEWABLE;
	}

	/** Production disponible ; nulle sous le seuil critique (P4) ou si le panneau n'est plus tické. */
	@Override
	public double availableOutput() {
		return isWorking() && isTicking() ? available : 0;
	}

	/**
	 * Production à cet instant, même si le panneau n'est pas tické (chunk tout juste chargé, ou trop loin des joueurs pour être simulé) :
	 * l'éclairement est alors calculé sur le champ, sans rien garder. Sert à la réapparition (une station alimentée par le soleil seul
	 * n'est pas sans énergie parce que son joueur est mort loin d'elle), jamais au bilan : une grille arrêtée ne produit rien.
	 */
	public double outputNow(GridContext context) {
		if (isTicking()) {
			return availableOutput();
		}
		BlockState state = getBlockState();
		return isWorking() ? maxOutput() * meanExposure(context, SolarPanel.cellBlocksOf(state, gridPos()), SolarPanel.faceOf(state)) : 0;
	}

	private boolean isTicking() {
		return level != null && lastTick != Long.MIN_VALUE && level.getGameTime() - lastTick <= STALE_TICKS;
	}

	@Override
	public void onOutput(double outputMW) {
		output = outputMW;
	}

	/** Puissance effectivement prélevée au dernier tick (MW). */
	public double output() {
		return output;
	}
}
