package com.spacecraft.tools;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ConveyorComponentSource;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.ship.interact.HeldContents;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Meuleuse de vaisseau (P9_DESIGN §7.3) : démonte au plus {@link ShipToolSettings#maxTargets} blocs constructibles de sa
 * sphère, les plus proches, appartenant à <b>d'autres</b> grilles (monde ou autres vaisseaux), jamais à sa propre
 * construction (sa grille et celles qui lui sont reliées par connecteur : écart volontaire à SE). Service de construction
 * P4 ({@link ConstructionService#grind}, {@code weldPerTick(grinderSpeed) × satisfaction} points par bloc et par tick) ;
 * composants démontés vont au réseau de convoyeurs puis au tampon de l'outil. Sans place : arrêt
 * ({@link ShipToolStatus#CARGO_FULL}). Contenu d'un conteneur retiré : au réseau puis au tampon si le propriétaire de l'outil a
 * le droit de l'ouvrir (même propriétaire ou équipe, bien public), et un conteneur dont le contenu n'aurait pas de place n'est
 * pas retiré ; sinon il tombe au sol au bloc (docs/OWNERSHIP.md : la meuleuse n'avale pas le contenu d'un conteneur ennemi).
 *
 * <p>Protections, pour chaque cible (accord mémorisé {@code ShipToolBlockEntity#APPROVAL_TICKS} ticks, revue finale), avec le
 * faux joueur du propriétaire (sans propriétaire sur un serveur multijoueur : aucun meulage, {@link ShipToolStatus#NO_OWNER}) :
 * protection du point d'apparition et bordure ({@code mayInteract}) et {@code PlayerBlockBreakEvents.BEFORE} à la position monde
 * du bloc, vaisseau ou monde. Le vaisseau d'un autre se meule aussi, protégé ou non (casser oui, fouiller non ; règle de jeu
 * {@code spacecraft:break_others_property} fausse : seulement celui de son équipage). Le retrait émet
 * {@code AFTER}.
 */
final class ShipGrinder {
	private static final float EPSILON = ConstructionRules.EPSILON;

	private ShipGrinder() {
	}

	static ShipToolStatus work(ShipToolBlockEntity tool, GridContext context, ConveyorComponentSource source, double power) {
		List<ToolTargetScan.Target> targets = ToolTargetScan.constructibles(tool, context, state -> true);
		if (targets.isEmpty()) {
			return ShipToolStatus.NO_TARGET;
		}
		ServerLevel level = (ServerLevel) context.level();
		Vec3 front = ToolTargetScan.front(tool, context);
		Set<BlockGrid> construct = null;
		FakePlayer agent = null;
		BlockOwner toolOwner = null;
		boolean toolOwnerKnown = false;
		Shooter responsible = null;
		int worked = 0;
		boolean progressed = false;
		boolean full = false;
		Set<ShipToolBlockEntity.TargetKey> owners = new HashSet<>();
		for (ToolTargetScan.Target scanned : targets) {
			if (worked >= ShipToolSettings.maxTargets) {
				break;
			}
			// Case réellement modifiée : case principale d'une porte de 2 blocs (meulée une fois par tick) ; accords sur elle.
			ToolTargetScan.Target target = scanned.at(MultiCellBlock.owner(scanned.context(), scanned.gridPos()));
			if (owners.contains(target.key())) {
				continue;
			}
			if (target.ownGrid()) {
				continue;
			}
			if (construct == null) {
				construct = constructGrids(context);
			}
			if (construct.contains(target.grid())) {
				continue;
			}
			BlockState state = target.context().getBlockState(target.gridPos());
			ConstructionDefinition def = ConstructionDefinitions.get(state);
			if (def == null) {
				continue;
			}
			@Nullable BlockEntity blockEntity = target.context().getBlockEntity(target.gridPos());
			if (agent == null) {
				agent = tool.agent(context);
			}
			if (!approved(tool, level, agent, target, state, blockEntity)) {
				continue;
			}
			owners.add(target.key());
			worked++;
			float amount = (float) (def.weldPerTick(ShipToolSettings.grinderSpeed) * power);
			// Conteneur d'un non-allié (ou contenu gardé sans conteneur : livre, aliments, HeldContents, audit du 2026-12-05, 3.B1) :
			// son contenu tombe au sol, il n'entre pas dans les cargos de l'outil.
			boolean collect = true;
			if (blockEntity instanceof Container || HeldContents.mayHold(blockEntity)) {
				if (!toolOwnerKnown) {
					toolOwner = ownerOf(context, tool);
					toolOwnerKnown = true;
				}
				collect = AccessRules.ownersAllied(level, toolOwner, AccessRules.ownerOf(target.context(), blockEntity));
			}
			if (collect && !contentsFit(target, def, amount, source)) {
				full = true;
				continue;
			}
			// Réacteur (docs/REACTOR_EXPLOSION_DESIGN.md §E) : allumé et chargé, il explose au retrait, la meuleuse pour responsable.
			if (responsible == null && blockEntity instanceof ReactorBlockEntity) {
				responsible = Shooter.of(context, tool, null);
			}
			ConstructionRules.GrindResult result = ConstructionService.grind(target.context(), target.gridPos(), source, amount,
				collect ? source : ItemSink.dropOrGive(target.context(), target.gridPos(), null),
				blockEntity instanceof ReactorBlockEntity ? responsible : null);
			if (result == null) {
				continue;
			}
			switch (result.outcome()) {
				case INVENTORY_FULL -> full = true;
				case REMOVED -> {
					progressed = true;
					PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, agent, target.worldPos(), state, blockEntity);
					level.levelEvent(LevelEvent.PARTICLES_DESTROY_BLOCK, target.worldPos(), Block.getId(state));
				}
				case PROGRESS -> {
					progressed = true;
					effects(tool, level, ToolVolume.surfaceToward(target.worldCenter(), front));
				}
			}
		}
		if (progressed) {
			return ShipToolStatus.WORKING;
		}
		return full ? ShipToolStatus.CARGO_FULL : ShipToolStatus.NO_TARGET;
	}

	/** Propriétaire de l'outil (celui de sa grille), ou null. */
	private static @Nullable BlockOwner ownerOf(GridContext context, ShipToolBlockEntity tool) {
		UUID id = GridOwners.ownerOf(context, tool);
		return id == null ? null : new BlockOwner(id, Objects.requireNonNullElse(GridOwners.ownerNameOf(context, tool), ""));
	}

	/** Grilles de la construction de l'outil (sa grille, celles reliées par connecteur verrouillé), par identité. */
	private static Set<BlockGrid> constructGrids(GridContext context) {
		Set<BlockGrid> grids = Collections.newSetFromMap(new IdentityHashMap<>());
		for (Construct.Member member : ConstructResolver.resolve(context).members()) {
			grids.add(member.grid());
		}
		return grids;
	}

	/** Accord des protections pour cette cible (mémorisé par cible) ; un refus émet {@code CANCELED}. */
	private static boolean approved(ShipToolBlockEntity tool, ServerLevel level, FakePlayer agent, ToolTargetScan.Target target, BlockState state,
		@Nullable BlockEntity blockEntity) {
		Boolean known = tool.approval(target.key());
		if (known != null) {
			return known;
		}
		boolean allowed = level.mayInteract(agent, target.worldPos()) && (target.ship() == null || AccessRules.mayBreakShip(agent, target.ship()))
			&& ShipProtection.allowBreakAt(agent, level, target.worldPos(), state, blockEntity);
		tool.approve(target.key(), allowed);
		return allowed;
	}

	/**
	 * Le meulage de ce tick peut retirer le bloc ({@code intégrité ≤ quantité}) : son contenu éventuel et toutes ses unités
	 * restantes doivent avoir leur place (réseau puis tampon), sinon on n'y touche pas (rien au sol). Réacteur armé : son uranium
	 * sera consommé par l'explosion, il n'y a rien à ranger.
	 */
	private static boolean contentsFit(ToolTargetScan.Target target, ConstructionDefinition def, float amount, ConveyorComponentSource source) {
		ConstructionState current = ConstructionService.read(target.context(), target.gridPos());
		if (current == null || current.integrity() > amount + EPSILON) {
			return true;
		}
		if (target.context().getBlockEntity(target.gridPos()) instanceof ReactorBlockEntity reactor && CrashBlasts.blastRadius(reactor) > 0.0F) {
			return true;
		}
		List<ItemStack> contents = ConstructionService.peekContents(target.context(), target.gridPos());
		if (contents.isEmpty()) {
			return true;
		}
		List<ItemStack> all = new ArrayList<>(contents);
		for (int unit = current.mounted() - 1; unit >= 0; unit--) {
			all.add(new ItemStack(def.unit(unit)));
		}
		return source.fitsAfterPending(all);
	}

	/** Gerbe d'étincelles et crissement (au rythme de {@link ShipToolSettings#effectInterval}). */
	private static void effects(ShipToolBlockEntity tool, ServerLevel level, Vec3 at) {
		if (tool.effectTick()) {
			level.sendParticles(ParticleTypes.CRIT, at.x, at.y, at.z, 5, 0.25, 0.25, 0.25, 0.25);
			float pitch = 1.1F + level.getRandom().nextFloat() * 0.2F;
			level.playSound(null, at.x, at.y, at.z, SoundEvents.GRINDSTONE_USE, SoundSource.BLOCKS, 0.3F, pitch);
		}
	}
}
