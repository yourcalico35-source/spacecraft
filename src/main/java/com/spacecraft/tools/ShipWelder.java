package com.spacecraft.tools;

import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConveyorComponentSource;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Soudeuse de vaisseau (P9_DESIGN §7.4) : soude au plus {@link ShipToolSettings#maxTargets} blocs constructibles incomplets
 * ou endommagés de sa sphère, les plus proches, avec les composants du réseau de convoyeurs (service de construction P4,
 * {@link ConstructionService#weld}, à {@code weldPerTick(welderSpeed) × satisfaction} points par bloc et par tick). Sa
 * propre grille comprise (réparation), le monde et les autres vaisseaux aussi.
 *
 * <p>Protections, pour chaque cible hors de sa grille (accord mémorisé {@code ShipToolBlockEntity#APPROVAL_TICKS} ticks), avec
 * le faux joueur du propriétaire — sans propriétaire sur un serveur multijoueur, aucune cible hors de sa grille
 * ({@link ShipToolStatus#NO_OWNER}, revue finale) : autre vaisseau, droit de le modifier ({@code ShipOwnership#mayModify}) ; partout,
 * {@code UseBlockCallback} à la position monde du bloc (claims), comme la soudeuse à main, et dans le monde la protection du
 * point d'apparition ({@code mayInteract}). Composant manquant : état {@link ShipToolStatus#MISSING} et objet retenu
 * ({@code ShipToolBlockEntity#missing}).
 *
 * <p>Projections (P9, lot 5, §9.4) : les cases constructibles d'une projection active dans la sphère
 * ({@code ToolTargetScan#projected}) reçoivent leur squelette, première unité prise au réseau, avec les mêmes contrôles ; elles
 * comptent parmi les {@link ShipToolSettings#maxTargets} cibles du tick et sont soudées ensuite comme tout bloc. Une case refusée par
 * la taille maximale de son vaisseau ({@code ships.max_blocks}) ne compte pas, et les autres cases projetées de ce vaisseau sont
 * sautées jusqu'à la fin du tick : les squelettes à souder plus loin restent servis ; s'il ne reste rien d'autre, l'état est
 * {@link ShipToolStatus#SHIP_SIZE}. Une case du monde refusée par la limite de vaisseaux et de bases du propriétaire (nouvelle base)
 * ne compte pas non plus, mais les autres restent examinées (agrandir une base n'est jamais refusé), au plus
 * {@link ShipToolSettings#maxBaseRefusals} refus par tick ; s'il ne reste rien d'autre, l'état est {@link ShipToolStatus#SHIP_LIMIT}.
 * Seulement si le propriétaire de la soudeuse est allié du propriétaire du projecteur
 * ({@code ProjectionService#mayBuild}, audit du 2026-12-05, 2.B3) ; un projecteur public reste ouvert.
 */
final class ShipWelder {
	private ShipWelder() {
	}

	static ShipToolStatus work(ShipToolBlockEntity tool, GridContext context, ConveyorComponentSource source, double power) {
		List<ToolTargetScan.Target> targets = new ArrayList<>(ToolTargetScan.constructibles(tool, context, state -> !BuildStage.isComplete(state)));
		// Cases projetées (P9, lot 5) : squelettes à poser, mêlés aux blocs à souder, du plus proche au plus lointain.
		List<ToolTargetScan.Target> projected = ToolTargetScan.projected(tool, context);
		if (!projected.isEmpty()) {
			targets.addAll(projected);
			targets.sort(ToolTargetScan.ORDER);
		}
		if (targets.isEmpty()) {
			return ShipToolStatus.NO_TARGET;
		}
		ServerLevel level = (ServerLevel) context.level();
		Vec3 front = ToolTargetScan.front(tool, context);
		FakePlayer agent = null;
		int worked = 0;
		boolean progressed = false;
		boolean ownerless = false;
		// Limite de vaisseaux et de bases du propriétaire : une case projetée du monde qui commencerait une nouvelle base est sautée,
		// sans compter parmi les cibles du tick (un squelette d'une base existante, plus loin, reste servi). Contrairement à la taille,
		// les autres cases restent examinées (agrandir une base n'est jamais refusé), au plus ShipToolSettings#maxBaseRefusals
		// refus par tick.
		boolean limited = false;
		int baseRefusals = 0;
		// Taille maximale d'un vaisseau (ships.max_blocks) : une case projetée qui le ferait grandir au-delà est sautée, sans compter
		// parmi les cibles du tick, et les autres cases projetées du même vaisseau aussi jusqu'à la fin du tick (fullShips) : les
		// squelettes et blocs à souder plus lointains restent servis.
		boolean tooLarge = false;
		Set<ShipEntity> fullShips = null;
		Item missing = null;
		boolean outside = GridAgent.mayWorkOutside(context, tool);
		Set<ShipToolBlockEntity.TargetKey> owners = new HashSet<>();
		for (ToolTargetScan.Target scanned : targets) {
			if (worked >= ShipToolSettings.maxTargets) {
				break;
			}
			// Case réellement modifiée : case principale d'une porte de 2 blocs (soudée une fois par tick), case à poser d'une
			// projection (moitié haute d'une porte projetée : la porte se pose par sa moitié basse) ; accords sur elle.
			if (scanned.projected() && fullShips != null && scanned.ship() != null && fullShips.contains(scanned.ship())) {
				continue;
			}
			if (scanned.projected() && scanned.ship() == null && baseRefusals >= ShipToolSettings.maxBaseRefusals) {
				continue;
			}
			ToolTargetScan.Target target = scanned.at(scanned.projected()
				? ProjectionService.placementCell(scanned.context(), scanned.gridPos()) : MultiCellBlock.owner(scanned.context(), scanned.gridPos()));
			if (owners.contains(target.key())) {
				continue;
			}
			if (!target.ownGrid()) {
				if (!outside) {
					// Sans propriétaire sur un serveur multijoueur : sa propre grille seulement (revue finale, I4).
					ownerless = true;
					continue;
				}
				if (agent == null) {
					agent = tool.agent(context);
				}
				if (!approved(tool, level, agent, target, front)) {
					continue;
				}
				// Bloc de plusieurs cases projeté : chacune de ses autres cases est vérifiée elle aussi (accord mémorisé par bloc).
				if (target.projected() && !approvedCells(tool, agent, target)) {
					continue;
				}
			}
			owners.add(target.key());
			if (target.projected()) {
				BlockPos at = target.gridPos();
				ProjectionService.Buildable buildable = ProjectionService.buildableAt(target.context(), at);
				if (buildable == null) {
					continue;
				}
				// Projection d'autrui (audit du 2026-12-05, 2.B3) : bâtie seulement pour un allié du propriétaire du projecteur, sa
				// propre grille comprise (soudeuse collée à la station d'un autre).
				if (!ProjectionService.mayBuild(level, GridOwners.ownerOf(context, tool), GridOwners.ownerNameOf(context, tool), buildable)) {
					continue;
				}
				// Poseur dans le monde : le faux joueur du propriétaire de la soudeuse (il devient le propriétaire du bloc).
				if (agent == null && !target.context().isShip()) {
					agent = tool.agent(context);
				}
				ConstructionService.PlaceResult placed = ProjectionService.place(target.context(), at, buildable, source,
					target.context().isShip() ? null : agent, ItemStack.EMPTY);
				if (placed.refused() != null) {
					// Refus, jamais une cible du tick (ConstructionService#placeFrame). À bord : taille du vaisseau, ou deuxième
					// bloc au-delà de la limite de son propriétaire, ses autres cases projetées sont sautées jusqu'à la fin du
					// tick ; dans le monde : nouvelle base au-delà de la limite du propriétaire, les autres cases restent
					// examinées (bornées).
					if (target.context().isShip()) {
						if (placed.limited()) {
							limited = true;
						} else {
							tooLarge = true;
						}
						if (target.ship() != null) {
							if (fullShips == null) {
								fullShips = new HashSet<>();
							}
							fullShips.add(target.ship());
						}
					} else {
						limited = true;
						baseRefusals++;
					}
					continue;
				}
				worked++;
				if (placed.placed()) {
					progressed = true;
					effects(tool, level, ToolVolume.surfaceToward(target.worldCenter(), front), false);
				} else if (placed.missing() != null && missing == null) {
					missing = placed.missing();
				}
				continue;
			}
			BlockState state = target.context().getBlockState(target.gridPos());
			ConstructionDefinition def = ConstructionDefinitions.get(state);
			if (def == null || BuildStage.isComplete(state)) {
				continue;
			}
			ConstructionRules.WeldResult result = ConstructionService.weld(target.context(), target.gridPos(), source,
				(float) (def.weldPerTick(ShipToolSettings.welderSpeed) * power));
			if (result == null) {
				continue;
			}
			worked++;
			if (result.outcome() == ConstructionRules.WeldOutcome.MISSING) {
				missing = missing == null ? result.missing() : missing;
			} else {
				progressed = true;
			}
			if (result.outcome() != ConstructionRules.WeldOutcome.MISSING || result.taken() > 0) {
				effects(tool, level, ToolVolume.surfaceToward(target.worldCenter(), front), result.outcome() == ConstructionRules.WeldOutcome.COMPLETE);
			}
		}
		if (worked == 0) {
			// Rien d'autre à faire que des cases refusées (limite de bases, taille du vaisseau) : c'est le refus qui empêche le travail.
			return ownerless ? ShipToolStatus.NO_OWNER : limited ? ShipToolStatus.SHIP_LIMIT : tooLarge ? ShipToolStatus.SHIP_SIZE
				: ShipToolStatus.NO_TARGET;
		}
		tool.setMissing(missing);
		if (progressed) {
			return ShipToolStatus.WORKING;
		}
		return missing != null ? ShipToolStatus.MISSING : limited ? ShipToolStatus.SHIP_LIMIT : tooLarge ? ShipToolStatus.SHIP_SIZE
			: ShipToolStatus.NO_TARGET;
	}

	/** Accord des protections pour une cible hors de la grille de l'outil (mémorisé par cible). */
	private static boolean approved(ShipToolBlockEntity tool, ServerLevel level, FakePlayer agent, ToolTargetScan.Target target, Vec3 front) {
		Boolean known = tool.approval(target.key());
		if (known != null) {
			return known;
		}
		boolean allowed = (target.ship() == null ? level.mayInteract(agent, target.worldPos()) : ShipOwnership.mayModify(agent, target.ship()))
			&& ShipProtection.allowUseAt(agent, level, InteractionHand.MAIN_HAND, target.hit(front));
		tool.approve(target.key(), allowed);
		return allowed;
	}

	/**
	 * Autres cases d'un bloc de plusieurs cases projeté (hors grille de la soudeuse) : protections à leur position monde, demandées une
	 * fois par bloc (accord mémorisé sous une clé dérivée de la case principale).
	 */
	private static boolean approvedCells(ShipToolBlockEntity tool, FakePlayer agent, ToolTargetScan.Target target) {
		ProjectionService.Buildable buildable = ProjectionService.buildableAt(target.context(), target.gridPos());
		if (buildable == null || MultiCellBlock.secondaries(buildable.state(), target.gridPos()).isEmpty()) {
			return true;
		}
		ShipToolBlockEntity.TargetKey key = new ShipToolBlockEntity.TargetKey(target.key().ship(), ~target.gridPos().asLong());
		Boolean known = tool.approval(key);
		if (known != null) {
			return known;
		}
		boolean allowed = ShipProtection.allowUseOnCells(agent, target.context(), target.gridPos(), buildable.state(), target.gridPos(),
			InteractionHand.MAIN_HAND);
		tool.approve(key, allowed);
		return allowed;
	}

	/** Étincelles et grésillement (au rythme de {@link ShipToolSettings#effectInterval}), tintement à l'achèvement. */
	private static void effects(ShipToolBlockEntity tool, ServerLevel level, Vec3 at, boolean completed) {
		if (completed) {
			level.playSound(null, at.x, at.y, at.z, SoundEvents.SMITHING_TABLE_USE, SoundSource.BLOCKS, 0.5F, 1.4F);
		}
		if (tool.effectTick()) {
			level.sendParticles(ParticleTypes.ELECTRIC_SPARK, at.x, at.y, at.z, 10, 0.2, 0.2, 0.2, 0.12);
			level.sendParticles(ParticleTypes.SMALL_FLAME, at.x, at.y, at.z, 2, 0.1, 0.1, 0.1, 0.01);
			float pitch = 1.6F + level.getRandom().nextFloat() * 0.3F;
			level.playSound(null, at.x, at.y, at.z, SoundEvents.FIRECHARGE_USE, SoundSource.BLOCKS, 0.12F, pitch);
		}
	}
}
