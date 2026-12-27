package com.spacecraft.content.item;

import com.spacecraft.access.AccessRules;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Soudeuse (P4_DESIGN §6.3) : tant que le clic droit est tenu, monte le bloc visé en prenant les composants dans
 * l'inventaire, à {@code max / (temps × 20) × vitesse} points par tick, jusqu'à 100 % ; répare aussi les blocs
 * endommagés. Plusieurs soudeuses s'additionnent. Un composant manquant est signalé une fois (barre d'action).
 *
 * <p>Avant de terminer ou de réparer un bloc : protection du spawn et bordure ({@link ToolTargets#resolve}), puis mods de
 * protection une fois par cible ({@code UseBlockCallback} à la position monde, {@link ToolTargets#approveUse}). Chaque tick
 * de soudure prélève l'énergie de la combinaison ({@code SuitSettings#welderEnergyPerTick}) ; un bloc déjà complet ne
 * coûte rien.
 *
 * <p>Projections (P9, lot 5) : visant une case libre où une projection active prévoit un bloc constructible, la soudeuse en
 * pose le squelette (première unité prise dans l'inventaire), puis le soude comme tout bloc. Une couche masquée du projecteur ne se
 * commence pas ; un bloc déjà commencé s'y soude. Sur un bras d'articulation (§9.12), une case dont la place est prise se refuse avec un
 * message, sans rien prélever. Une partie mobile qui attend sa tête n'a que la case de cette tête : la souder la demande à sa base
 * ({@link JointHeads#weldHead}).
 */
public class WelderItem extends HandToolItem {
	/**
	 * Étincelles vues par les autres joueurs : intervalle (ticks) et nombre. Le son passe de 6 à {@link SESound#TOOL_INTERVAL} ticks et
	 * les étincelles de 4 à 6, par gerbes plus fournies : autant de paquets et d'étincelles qu'avant.
	 */
	private static final int PARTICLE_INTERVAL = 6;
	private static final int PARTICLE_COUNT = 6;
	/** Retour « droit refusé » sur une case projetée (affiché une fois par changement de cible). */
	private static final Object DENIED = new Object();
	/** Retour « plan interdit en créatif » sur une case projetée (message borné à un par seconde). */
	private static final Object CREATIVE_DENIED = new Object();
	/** Message de la limite de vaisseaux et de bases déjà montré (une fois par changement de cible ou d'état). */
	private static final Object SHIP_LIMIT = new Object();
	/** Message de la taille maximale du vaisseau déjà montré (comme {@link #SHIP_LIMIT}, clé à part : chaque refus a son message). */
	private static final Object SHIP_SIZE = new Object();
	/** Message « place prise » d'une case de bras d'articulation déjà montré. */
	private static final Object OBSTRUCTED = new Object();
	/** Refus d'une case projetée d'autrui (audit du 2026-12-05, 2.B3). */
	public static final String PROJECTION_DENIED = "message.spacecraft.projection.owned_by";

	public WelderItem(Properties properties) {
		super(properties);
	}

	@Override
	public void serverTick(ServerPlayer player, ItemStack stack, int elapsedTicks) {
		ToolTargets.Resolved aimed = ToolTargets.resolve(player);
		if (aimed == null) {
			return;
		}
		BlockState aimedState = aimed.context().getBlockState(aimed.gridPos());
		if (ConstructionDefinitions.get(aimedState) == null) {
			buildProjected(player, aimed, stack, elapsedTicks);
			return;
		}
		// Moitié haute d'une porte de 2 blocs visée : protections et soudure sur la case modifiée (moitié basse).
		ToolTargets.Resolved target = ToolTargets.toOwner(player, aimed);
		if (target == null) {
			return;
		}
		BlockState state = target.context().getBlockState(target.gridPos());
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return;
		}
		if (!BuildStage.isComplete(state) && (!ToolTargets.approveUse(player, target, player.getUsedItemHand(), this)
			|| !drawEnergy(player, SuitSettings.welderEnergyPerTick))) {
			return;
		}
		PlayerComponentSource source = new PlayerComponentSource(player);
		double speed = source.infinite() ? ConstructionSettings.creativeWelderSpeed : ConstructionSettings.welderSpeed;
		ConstructionRules.WeldResult result = ConstructionService.weld(target.context(), target.gridPos(), source, def.weldPerTick(speed));
		if (result == null) {
			return;
		}
		ToolTargets.worked(player, target);
		ToolTargets.Session session = ToolTargets.session(player);
		switch (result.outcome()) {
			case MISSING -> {
				if (session.feedbackChanged(result.missing())) {
					player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.missing",
						Component.translatable(result.missing().getDescriptionId())));
				}
			}
			case COMPLETE -> {
				if (session.feedbackChanged(ConstructionRules.WeldOutcome.COMPLETE)) {
					player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.complete",
						target.context().getBlockState(target.gridPos()).getBlock().getName()));
					SESound.WELD_COMPLETE.play(player.level(), null, target.worldHit(), SoundSource.PLAYERS);
				}
			}
			case PROGRESS -> session.feedbackChanged(null);
		}
		ToolTargets.sendInfo(player, aimed);
		if (result.outcome() != ConstructionRules.WeldOutcome.COMPLETE && player.level() instanceof ServerLevel level) {
			effects(level, player, target.worldHit(), elapsedTicks);
		}
	}

	/**
	 * Case visée libre (P9, lot 5) : si une projection active y prévoit un bloc constructible ({@link ProjectionService#buildableAt} :
	 * case libre, appui, pas d'entité), son squelette est posé avec la première unité prise dans l'inventaire (bloc complet en
	 * créatif) ; la soudure continue aux ticks suivants. Droits : à bord, celui de modifier le vaisseau (comme une pose) ;
	 * partout, celui de bâtir la projection ({@link ProjectionService#mayBuild} : alliés du propriétaire du projecteur, audit du
	 * 2026-12-05), en créatif celui de bâtir le plan ({@link ProjectionService#creativeRefusal}) et l'accord des mods de protection
	 * ({@code UseBlockCallback}, demandé une fois par cible) ; énergie de la combinaison.
	 */
	private void buildProjected(ServerPlayer player, ToolTargets.Resolved aimed, ItemStack stack, int elapsedTicks) {
		// Moitié haute d'une porte de 2 blocs projetée : la porte se pose par sa moitié basse, protections vérifiées sur elle.
		BlockPos at = ProjectionService.placementCell(aimed.context(), aimed.gridPos());
		ToolTargets.Resolved target = ToolTargets.retarget(player, aimed, at);
		ProjectionService.Buildable buildable = target == null ? null : ProjectionService.buildableAt(target.context(), at);
		if (buildable == null) {
			addHead(player, aimed, elapsedTicks);
			return;
		}
		ToolTargets.Session session = ToolTargets.session(player);
		if (!mayBuildHere(player, target, buildable.entry().projector())) {
			return;
		}
		// Bras d'articulation (P9_DESIGN §9.12) : pas de bloc dans un mur ni dans la base ; annoncé avant de prendre l'énergie.
		Component obstruction = ProjectionService.obstruction(at, buildable);
		if (obstruction != null) {
			if (session.feedbackChanged(OBSTRUCTED)) {
				player.sendOverlayMessage(obstruction);
			}
			return;
		}
		if (!ToolTargets.approveUse(player, target, player.getUsedItemHand(), this)
			|| !ShipProtection.allowUseOnCells(player, target.context(), at, buildable.state(), at, player.getUsedItemHand())
			|| !drawEnergy(player, SuitSettings.welderEnergyPerTick)) {
			return;
		}
		ConstructionService.PlaceResult result = ProjectionService.place(target.context(), at, buildable, new PlayerComponentSource(player), player, stack);
		if (result.refused() != null) {
			// Rien n'a été prélevé : limite de vaisseaux et de bases (nouvelle base, deuxième bloc d'une grille), ou taille maximale
			// du vaisseau.
			if (session.feedbackChanged(result.limited() ? SHIP_LIMIT : SHIP_SIZE)) {
				player.sendOverlayMessage(result.refused());
			}
			return;
		}
		if (result.missing() != null) {
			if (session.feedbackChanged(result.missing())) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.missing",
					Component.translatable(result.missing().getDescriptionId())));
			}
			return;
		}
		if (result.placed()) {
			ToolTargets.worked(player, target);
			session.feedbackChanged(null);
			ToolTargets.sendInfo(player, aimed);
			if (player.level() instanceof ServerLevel level) {
				effects(level, player, target.worldHit(), elapsedTicks);
			}
		}
	}

	/**
	 * Droits de bâtir la projection de {@code projector} sur la grille visée : modifier le vaisseau, bâtir la projection, et en créatif le plan.
	 * Un refus est annoncé, une fois par cible.
	 */
	private static boolean mayBuildHere(ServerPlayer player, ToolTargets.Resolved target, ProjectorBlockEntity projector) {
		ToolTargets.Session session = ToolTargets.session(player);
		if (target.ship() != null && !ShipOwnership.mayModify(player, target.ship())) {
			if (session.feedbackChanged(DENIED)) {
				player.sendOverlayMessage(ShipOwnership.deniedMessage(target.ship()));
			}
			return false;
		}
		// Projection d'autrui (audit du 2026-12-05, 2.B3) : seuls les alliés du propriétaire du projecteur la bâtissent, sinon le
		// soudeur deviendrait poseur des blocs prévus dans la base d'un autre.
		if (!ProjectionService.mayBuild(player, projector)) {
			if (session.feedbackChanged(DENIED)) {
				player.sendOverlayMessage(Component.translatable(PROJECTION_DENIED,
					AccessRules.ownerLabel(player.level().getServer(), ProjectionService.projectorOwner(projector))));
			}
			return false;
		}
		// Créatif (pose gratuite) : droits sur le plan revérifiés ici, pas seulement au chargement (copie protégée, plan d'autrui) ;
		// refus annoncé une fois par seconde au plus.
		String creativeRefusal = ProjectionService.creativeRefusal(player, projector);
		if (creativeRefusal != null) {
			session.feedbackChanged(CREATIVE_DENIED);
			if (RateLimits.tryConsume(player, RateLimits.Channel.PROJECTION_CREATIVE_DENIED, 1)) {
				ProjectionService.reportCreativeRefusal(player, projector, creativeRefusal);
			}
			return false;
		}
		return true;
	}

	/**
	 * Case visée libre où une partie mobile du plan attend sa tête (P9_DESIGN §9.12) : une tête libre alignée est rattachée, sinon la base en
	 * crée une avec le premier composant de l'inventaire, à souder ensuite comme tout bloc. Mêmes droits que {@link #buildProjected}, plus ceux
	 * de se servir de la base : la tête sera à son propriétaire. L'énergie n'est prise que si une tête paraît.
	 */
	private void addHead(ServerPlayer player, ToolTargets.Resolved target, int elapsedTicks) {
		ProjectionService.HeadSlot slot = ProjectionService.headAt(target.context(), target.gridPos());
		GridContext grid = slot == null ? null : slot.base().gridContext();
		if (grid == null || !mayBuildHere(player, target, slot.projector())) {
			return;
		}
		ToolTargets.Session session = ToolTargets.session(player);
		if (!AccessRules.mayAccess(player, grid, slot.base())) {
			if (session.feedbackChanged(DENIED)) {
				player.sendOverlayMessage(AccessRules.deniedMessage(player.level().getServer(), AccessRules.ownerOf(grid, slot.base()), false));
			}
			return;
		}
		if (!ToolTargets.approveUse(player, target, player.getUsedItemHand(), this)
			|| !ToolTargets.approveBase(player, target, slot.base().gridPos(), player.getUsedItemHand())) {
			return;
		}
		if (!SuitService.hasEnergy(player, SuitSettings.welderEnergyPerTick)) {
			drawEnergy(player, SuitSettings.welderEnergyPerTick);
			return;
		}
		JointHeads.Result result = JointHeads.weldHead(slot.base(), grid, player, new PlayerComponentSource(player));
		slot.base().noteHeadRequest(result);
		if (result != JointHeads.Result.SPAWNED && result != JointHeads.Result.ATTACHED) {
			Component refusal = JointHeads.refusalMessage(result, slot.base(), grid);
			if (session.feedbackChanged(result) && refusal != null) {
				player.sendOverlayMessage(refusal);
			}
			return;
		}
		drawEnergy(player, SuitSettings.welderEnergyPerTick);
		ToolTargets.worked(player, target);
		session.feedbackChanged(null);
		if (player.level() instanceof ServerLevel level) {
			effects(level, player, target.worldHit(), elapsedTicks);
		}
	}

	/** Étincelles pour les autres joueurs, grésillement (le soudeur a les siens, côté client). */
	private static void effects(ServerLevel level, ServerPlayer player, Vec3 hit, int elapsedTicks) {
		if (elapsedTicks % PARTICLE_INTERVAL == 0) {
			level.sendParticles(ParticleTypes.ELECTRIC_SPARK, hit.x, hit.y, hit.z, PARTICLE_COUNT, 0.1, 0.1, 0.1, 0.05);
		}
		if (elapsedTicks % SESound.TOOL_INTERVAL == 0) {
			SESound.HAND_WELDER.play(level, player, hit, SoundSource.PLAYERS);
		}
	}
}
