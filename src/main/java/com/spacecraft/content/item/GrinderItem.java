package com.spacecraft.content.item;

import com.spacecraft.access.AccessRules;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.registry.SESound;
import com.spacecraft.survival.SuitSettings;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Meuleuse (P4_DESIGN §6.4) : démonte le bloc visé, deux fois plus vite que la soudure, et rend exactement les unités
 * démontées dans l'inventaire. Inventaire plein : le meulage s'arrête, rien n'est perdu ni lâché. La dernière unité
 * retire le bloc ; le contenu d'un conteneur va dans l'inventaire si le joueur a le droit de l'ouvrir, sinon il tombe au sol au
 * bloc (docs/OWNERSHIP.md : la meuleuse n'avale pas le contenu d'un conteneur ennemi). En créatif, démontage rapide sans rien
 * rendre.
 *
 * <p>Protections, une fois par nouvelle cible ({@link ToolTargets#approveBreak}) : le bloc d'un autre se meule aussi
 * (vaisseau protégé compris) ; mode aventure, zone du point d'apparition, bordure et {@code PlayerBlockBreakEvents.BEFORE} à la
 * position monde du bloc (un refus annule le meulage de ce bloc). {@code AFTER} est émis au retrait. Chaque tick de meulage
 * prélève l'énergie de la combinaison ({@code SuitSettings#grinderEnergyPerTick}).
 *
 * <p>Réacteur allumé chargé d'uranium (docs/REACTOR_EXPLOSION_DESIGN.md D1) : il explose au retrait, le joueur pour responsable
 * ({@link Shooter#ofPlayer}) ; un avertissement s'affiche pendant le meulage, une fois tant que le même bloc est visé (vaisseau,
 * position, face : un rafraîchissement de la cible ne le renvoie pas). Pour le démonter sans danger, on l'éteint d'abord.
 */
public class GrinderItem extends HandToolItem {
	/** Étincelles vues par les autres joueurs : intervalle (ticks) et nombre ; autant de paquets et d'étincelles qu'avant, comme la soudeuse. */
	private static final int PARTICLE_INTERVAL = 6;
	private static final int PARTICLE_COUNT = 5;
	/** Retour « réacteur armé » de la session : l'avertissement n'est renvoyé que si le bloc visé change ({@code ToolTargets#set}). */
	private static final Object ARMED_REACTOR = new Object();

	public GrinderItem(Properties properties) {
		super(properties);
	}

	@Override
	public void serverTick(ServerPlayer player, ItemStack stack, int elapsedTicks) {
		ToolTargets.Resolved aimed = ToolTargets.resolve(player);
		if (aimed == null || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		// Moitié haute d'une porte de 2 blocs visée : protections et meulage sur la case modifiée (moitié basse).
		ToolTargets.Resolved target = ToolTargets.toOwner(player, aimed);
		if (target == null) {
			return;
		}
		BlockPos pos = target.gridPos();
		BlockState state = target.context().getBlockState(pos);
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		if (def == null) {
			return;
		}
		ToolTargets.Session session = ToolTargets.session(player);
		BlockEntity blockEntity = target.context().getBlockEntity(pos);
		if (!ToolTargets.approveBreak(player, target, state, blockEntity, this)
			|| !drawEnergy(player, SuitSettings.grinderEnergyPerTick)) {
			return;
		}
		PlayerComponentSource source = new PlayerComponentSource(player);
		double speed = source.infinite() ? ConstructionSettings.creativeWelderSpeed : ConstructionSettings.grinderSpeed;
		// Contenu d'un conteneur retiré : à l'inventaire de qui a le droit de l'ouvrir, sinon au sol (jamais avalé par un ennemi).
		Player receiver = AccessRules.mayAccess(player, target.context(), blockEntity) ? player : null;
		ConstructionRules.GrindResult result = ConstructionService.grind(target.context(), pos, source, def.weldPerTick(speed),
			ItemSink.dropOrGive(target.context(), pos, receiver), Shooter.ofPlayer(player));
		if (result == null) {
			return;
		}
		ToolTargets.worked(player, target);
		switch (result.outcome()) {
			case INVENTORY_FULL -> {
				if (session.feedbackChanged(ConstructionRules.GrindOutcome.INVENTORY_FULL)) {
					player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.inventory_full"));
				}
			}
			case REMOVED -> {
				session.feedbackChanged(null);
				PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, player, target.worldPos(), state, blockEntity);
				player.awardStat(Stats.BLOCK_MINED.get(state.getBlock()));
				level.levelEvent(LevelEvent.PARTICLES_DESTROY_BLOCK, target.worldPos(), Block.getId(state));
			}
			case PROGRESS -> {
				if (!source.infinite() && blockEntity instanceof ReactorBlockEntity reactor && CrashBlasts.blastRadius(reactor) > 0.0F) {
					if (session.feedbackChanged(ARMED_REACTOR)) {
						player.sendOverlayMessage(Component.translatable("message.spacecraft.reactor.armed_grind"));
					}
				} else {
					session.feedbackChanged(null);
				}
			}
		}
		if (result.outcome() != ConstructionRules.GrindOutcome.REMOVED) {
			ToolTargets.sendInfo(player, aimed);
			effects(level, player, target.worldHit(), elapsedTicks);
		}
	}

	private static void effects(ServerLevel level, ServerPlayer player, Vec3 hit, int elapsedTicks) {
		if (elapsedTicks % PARTICLE_INTERVAL == 0) {
			level.sendParticles(ParticleTypes.CRIT, hit.x, hit.y, hit.z, PARTICLE_COUNT, 0.1, 0.1, 0.1, 0.2);
		}
		if (elapsedTicks % SESound.TOOL_INTERVAL == 0) {
			SESound.HAND_GRINDER.play(level, player, hit, SoundSource.PLAYERS);
		}
	}
}
