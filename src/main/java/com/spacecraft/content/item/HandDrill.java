package com.spacecraft.content.item;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.survival.SuitSettings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Forage d'une sphère de terrain à la foreuse à main (P4_DESIGN §6.5), côté serveur. Point de forage
 * {@code P = impact + regard × 0,25} ; candidats ({@link #candidates}) : blocs dont le centre est à moins de
 * {@link ConstructionSettings#drillRadius} de P, forables selon la règle commune des deux foreuses ({@link DrillRules#isDrillable} :
 * tout sauf les blocs incassables et les fluides, les blocs de vaisseau et de station, ce que refusent les protections du monde),
 * à la portée d'interaction du joueur (+ 1 bloc, comme vanilla) et en vue ({@link #inSight} : seuls les blocs forables de la
 * sphère s'effacent, un bloc non forable masque comme un mur ; pas de forage à travers une armure). Le point d'impact annoncé
 * est déjà borné au bloc visé ({@link ToolTargets}). Chaque tick de forage prélève l'énergie de la combinaison
 * ({@link SuitSettings#drillEnergyPerTick}). Débit : {@link ConstructionSettings#drillPowerPerTick} unités de dureté par tick
 * appliquées au candidat le plus proche, l'excédent passant au suivant : le temps est déterministe (Σ dureté / débit, sans
 * plafond de dureté depuis le 2026-12-16 : l'obsidienne se fore en 84 ticks) ; au plus
 * {@link ConstructionSettings#drillMaxBreaksPerTick} blocs abattus par tick.
 *
 * <p>Casse ({@link #breakBlock}, commune avec la foreuse de vaisseau par {@link DrillHarvest}) : case qui porte le butin d'un
 * bloc de deux cases (porte, lit : {@link DrillRules#mainCell}), accord des mods de protection, butin de l'outil virtuel en
 * diamant sans enchantement (glace : le bloc lui-même) dans l'inventaire, sinon au sol au bloc. Le contenu d'un bloc à inventaire
 * (coffre, four, pupitre) va aussi à l'inventaire, le surplus au sol ; au sol entier si le joueur n'a pas le droit de l'ouvrir
 * (docs/OWNERSHIP.md §2.4) ; une boîte de Shulker garde le sien. L'expérience (minerais, 2026-10-28) reste en orbes au bloc
 * foré, comme à la pioche : le bloc est à portée d'interaction (+ 1), donc à moins des 8 blocs où les orbes rejoignent le
 * foreur (aussi en apesanteur) ; Raccommodage s'applique au ramassage. Aucune en créatif ({@code preventsBlockDrops}, comme
 * vanilla) ; l'outil virtuel n'a jamais Toucher de soie. Le clic droit sur un minerai démarre toujours la foreuse, sans utiliser
 * le bloc ({@link #onUseBlock} : minerai de redstone) ; les autres blocs qui répondent au clic gardent leur usage.
 *
 * <p>Animation de minage, vue de tous les joueurs proches ({@link DrillEffects}) : fissure du bloc entamé (une par joueur qui
 * fore, effacée à la casse et quand le forage s'arrête : {@link #endTick}), particules et son de casse des blocs abattus
 * (bornés par tick), éclats et bruit de forage au point visé pour les autres joueurs (le foreur a les siens, côté client).
 */
public final class HandDrill {
	/** Blocs rendus entiers (glaces, pour le générateur O₂/H₂ de P5). */
	public static final TagKey<Block> DRILL_WHOLE_BLOCK = TagKey.create(Registries.BLOCK, SpaceCraft.id("drill_whole_block"));
	/**
	 * Blocs dont le clic droit, foreuse en main, lance le forage au lieu d'utiliser le bloc ({@link #onUseBlock}) : les minerais
	 * ({@code #c:ores}, vanilla, mod et autres mods), dont le clic n'est qu'un effet (minerai de redstone qui s'allume).
	 * Surchargeable par datapack.
	 */
	public static final TagKey<Block> DRILL_OVERRIDES_USE = TagKey.create(Registries.BLOCK, SpaceCraft.id("drill_overrides_use"));
	/** Phase de {@code UseBlockCallback} de {@link #onUseBlock}, après la phase par défaut. */
	public static final Identifier USE_PHASE = SpaceCraft.id("hand_drill");
	/** Décalage du point de forage dans la direction du regard (blocs). */
	private static final double REACH_INTO = 0.25;
	/** Éclats de forage envoyés aux autres joueurs : intervalle (ticks) et nombre. */
	private static final int PARTICLE_INTERVAL = 2;
	private static final int PARTICLE_COUNT = 3;
	/** Bruit de forage pour les autres joueurs : intervalle (ticks), comme celui du foreur. */
	private static final int SOUND_INTERVAL = 4;

	/**
	 * Progression d'un joueur : niveau, point de forage, bloc entamé, dureté déjà abattue, blocs refusés, et sa fissure (gardée
	 * d'une progression à la suivante tant que le joueur fore : identifiant stable pendant le forage).
	 */
	private static final class Progress {
		final ServerLevel level;
		Vec3 point;
		long lastTick;
		@Nullable BlockPos current;
		double done;
		final Set<BlockPos> refused = new HashSet<>();
		final DrillEffects.Crack crack;

		Progress(ServerLevel level, Vec3 point, long tick, DrillEffects.Crack crack) {
			this.level = level;
			this.point = point;
			this.lastTick = tick;
			this.crack = crack;
		}
	}

	private static final Map<UUID, Progress> PROGRESS = new HashMap<>();

	private HandDrill() {
	}

	/** Oublie la progression du joueur (déconnexion, réapparition, changement de niveau) et efface sa fissure. */
	public static void forget(UUID player) {
		Progress progress = PROGRESS.remove(player);
		if (progress != null) {
			progress.crack.clear();
		}
	}

	public static void clear() {
		PROGRESS.clear();
	}

	/**
	 * Fin de tick du serveur : un forage sans tick depuis plus d'un tick est arrêté (clic relâché, cible perdue, énergie à sec) ;
	 * sa fissure est effacée et sa progression oubliée (elle serait de toute façon reprise de zéro, voir {@link #tick}).
	 */
	public static void endTick() {
		if (PROGRESS.isEmpty()) {
			return;
		}
		Iterator<Progress> iterator = PROGRESS.values().iterator();
		while (iterator.hasNext()) {
			Progress progress = iterator.next();
			if (progress.level.getGameTime() - progress.lastTick > 1) {
				progress.crack.clear();
				iterator.remove();
			}
		}
	}

	/** Fissure de la foreuse à main du joueur (bloc et étape affichés), ou null s'il ne fore pas ; tests. */
	public static DrillEffects.@Nullable Crack crackOf(UUID player) {
		Progress progress = PROGRESS.get(player);
		return progress == null ? null : progress.crack;
	}

	/** Un tick de forage ; renvoie le nombre de blocs abattus. */
	public static int tick(ServerPlayer player, Vec3 worldHit) {
		if (!(player.level() instanceof ServerLevel level)) {
			return 0;
		}
		long now = level.getGameTime();
		Vec3 point = worldHit.add(player.getViewVector(1.0F).scale(REACH_INTO));
		Progress progress = PROGRESS.get(player.getUUID());
		double radius = ConstructionSettings.drillRadius;
		if (progress == null || progress.level != level || now - progress.lastTick > 1 || progress.point.distanceTo(point) > radius) {
			// Utilisation interrompue ou point déplacé de plus d'un rayon : on repart de zéro (la fissure suit le joueur).
			DrillEffects.Crack crack = progress != null ? progress.crack : new DrillEffects.Crack();
			progress = new Progress(level, point, now, crack);
			PROGRESS.put(player.getUUID(), progress);
		}
		progress.lastTick = now;
		progress.point = point;

		List<BlockPos> candidates = candidates(level, player, point, radius, progress.refused);
		if (candidates.isEmpty() || !HandToolItem.drawEnergy(player, SuitSettings.drillEnergyPerTick)) {
			progress.crack.clear();
			return 0;
		}
		double budget = ConstructionSettings.drillPowerPerTick;
		DrillEffects.Budget effects = DrillEffects.budget(level);
		DrillRules.LoadedArea area = new DrillRules.LoadedArea(level);
		BlockState lastBroken = null;
		int broken = 0;
		for (BlockPos pos : candidates) {
			if (budget <= 0.0 || broken >= ConstructionSettings.drillMaxBreaksPerTick) {
				break;
			}
			BlockState state = level.getBlockState(pos);
			if (state.isAir() || progress.refused.contains(pos)) {
				// Partenaire d'un bloc de deux cases cassé par sa case principale (porte, lit), ou refusé avec elle, plus tôt dans ce
				// tick.
				continue;
			}
			if (!pos.equals(progress.current)) {
				progress.current = pos;
				progress.done = 0.0;
			}
			double need = state.getDestroySpeed(level, pos) - progress.done;
			if (budget + 1.0e-9 < need) {
				progress.done += budget;
				break;
			}
			budget -= Math.max(0.0, need);
			progress.current = null;
			progress.done = 0.0;
			if (breakBlock(level, player, area, pos, state, effects, progress.refused)) {
				broken++;
				lastBroken = state;
			}
		}
		BlockPos current = progress.current;
		BlockState worked = current != null ? level.getBlockState(current) : null;
		if (current != null && progress.done > 0.0) {
			progress.crack.show(level, current, progress.done, worked.getDestroySpeed(level, current));
		} else {
			progress.crack.clear();
		}
		drillingEffects(level, player, worldHit, worked != null && !worked.isAir() ? worked : lastBroken, now);
		return broken;
	}

	/**
	 * Éclats du bloc travaillé et bruit de forage au point visé, pour les autres joueurs proches (le foreur a les siens, côté
	 * client : {@code ToolEffects}), comme le minage vanilla vu d'un autre joueur.
	 */
	private static void drillingEffects(ServerLevel level, ServerPlayer driller, Vec3 at, @Nullable BlockState state, long now) {
		if (state == null || state.isAir()) {
			return;
		}
		if (now % PARTICLE_INTERVAL == 0) {
			ClientboundLevelParticlesPacket packet = new ClientboundLevelParticlesPacket(new BlockParticleOption(ParticleTypes.BLOCK, state), false,
				false, at.x, at.y, at.z, 0.1F, 0.1F, 0.1F, 0.1F, PARTICLE_COUNT);
			for (ServerPlayer observer : level.players()) {
				if (observer != driller) {
					// Joueurs à moins de 32 blocs seulement (filtre vanilla).
					level.sendParticles(observer, false, at.x, at.y, at.z, packet);
				}
			}
		}
		if (now % SOUND_INTERVAL == 0) {
			SoundType sound = state.getSoundType();
			level.playSound(driller, at.x, at.y, at.z, sound.getHitSound(), SoundSource.PLAYERS, 0.5F, sound.getPitch() * 0.7F);
		}
	}

	/**
	 * Candidats, du plus proche au plus éloigné du point de forage, en deux passes : les cases de la sphère forables
	 * ({@link DrillRules#isDrillable}) et à portée, puis celles d'entre elles qui sont en vue ({@link #inSight}) à travers les
	 * seules cases forables de la première passe.
	 */
	static List<BlockPos> candidates(ServerLevel level, ServerPlayer player, Vec3 point, double radius, Set<BlockPos> refused) {
		Vec3 eye = player.getEyePosition();
		List<BlockPos> drillable = new ArrayList<>();
		int minX = Mth.floor(point.x - radius);
		int minY = Mth.floor(point.y - radius);
		int minZ = Mth.floor(point.z - radius);
		int maxX = Mth.floor(point.x + radius);
		int maxY = Mth.floor(point.y + radius);
		int maxZ = Mth.floor(point.z + radius);
		double radiusSqr = radius * radius;
		for (BlockPos cursor : BlockPos.betweenClosed(minX, minY, minZ, maxX, maxY, maxZ)) {
			if (Vec3.atCenterOf(cursor).distanceToSqr(point) >= radiusSqr || refused.contains(cursor)) {
				continue;
			}
			if (DrillRules.isDrillable(level, player, cursor, level.getBlockState(cursor))
				&& player.isWithinBlockInteractionRange(cursor, ToolTargets.ACTION_RANGE_BUFFER)) {
				drillable.add(cursor.immutable());
			}
		}
		if (drillable.isEmpty()) {
			return drillable;
		}
		Set<BlockPos> transparent = new HashSet<>(drillable);
		List<BlockPos> result = new ArrayList<>(drillable.size());
		for (BlockPos pos : drillable) {
			if (inSight(level, eye, pos, transparent)) {
				result.add(pos);
			}
		}
		result.sort(Comparator.comparingDouble(pos -> Vec3.atCenterOf(pos).distanceToSqr(point)));
		return result;
	}

	/**
	 * {@code UseBlockCallback}, au client comme au serveur (même règle des deux côtés : {@link DrillRules#drillableState}) : foreuse
	 * en main, le clic droit sur un minerai ({@link #DRILL_OVERRIDES_USE}) démarre le forage au lieu d'utiliser le bloc, comme
	 * vanilla quand on est accroupi un objet en main. Sans cela, le minerai de redstone gardait le clic pour lui
	 * ({@code BlockBehaviour#useItemOn}, avant {@code Item#useOn} qui démarre l'outil) : il s'allumait et la foreuse ne partait
	 * pas (retour du joueur du 2026-10-28 : « la redstone ne se mine pas avec la foreuse »). Les autres blocs forables qui
	 * répondent au clic gardent leur usage : conteneurs (coffre, four), blocs fonctionnels (portes en cuivre, boutons, enclumes,
	 * meule, tailleur de pierre) ; accroupi, ou en forant à côté, ils se forent. Écouteur inscrit après la phase par défaut : un
	 * mod de protection qui refuse le clic garde la main ; chaque casse demande de toute façon son accord ({@link #breakBlock}).
	 * Les appels simulés du mod ({@link ShipProtection#allowUseAt}) ne sont pas concernés.
	 */
	public static InteractionResult onUseBlock(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
		if (player.isSpectator() || !(player.getItemInHand(hand).getItem() instanceof HandDrillItem)
			|| !level.isClientSide() && ShipProtection.simulating()) {
			return InteractionResult.PASS;
		}
		BlockPos pos = hit.getBlockPos();
		BlockState state = level.getBlockState(pos);
		if (!state.is(DRILL_OVERRIDES_USE) || !DrillRules.drillableState(level, pos, state)) {
			return InteractionResult.PASS;
		}
		// Comme HandToolItem#useOn : l'utilisation continue démarre, sans balancer le bras.
		player.startUsingItem(hand);
		return InteractionResult.CONSUME;
	}

	/**
	 * Le bloc est-il en vue depuis l'œil ? Le segment de l'œil au centre du bloc ne doit traverser, avant lui, aucune forme de
	 * collision d'un bloc qui n'est pas dans {@code transparent} : les cases forables de la sphère partent avec lui (on fore à
	 * travers la sphère), mais un bloc non forable de la sphère (armure, bedrock, verre de station) masque comme un mur, et un
	 * bloc hors de la sphère aussi (pas de forage à travers un mur, 2026-12-16). Lecture des blocs le long du segment, à portée
	 * du joueur (chunks chargés).
	 */
	static boolean inSight(ServerLevel level, Vec3 eye, BlockPos target, Set<BlockPos> transparent) {
		Vec3 center = Vec3.atCenterOf(target);
		Boolean blocked = BlockGetter.traverseBlocks(eye, center, target, (goal, pos) -> {
			if (pos.equals(goal)) {
				return Boolean.FALSE;
			}
			if (transparent.contains(pos)) {
				return null;
			}
			BlockState state = level.getBlockState(pos);
			if (state.isAir()) {
				return null;
			}
			VoxelShape shape = state.getCollisionShape(level, pos);
			return shape.isEmpty() || shape.clip(eye, center, pos) == null ? null : Boolean.TRUE;
		}, goal -> Boolean.FALSE);
		return !blocked;
	}

	/**
	 * Casse un bloc foré ({@code pos}, état {@code state}), dans cet ordre :
	 * <ol>
	 *   <li>cases de la casse ({@link DrillRules#footprint} : chunk de chaque case et ses huit voisins chargés, {@code area}) : case
	 *       qui porte le butin (moitié basse d'une
	 *       porte, tête d'un lit), forable comme sa case partenaire ({@link DrillRules#isDrillable}), sinon refus ; une case principale
	 *       déjà refusée n'est pas redemandée ;</li>
	 *   <li>accord des mods de protection sur elle, avec sa block entity ({@code BEFORE}) ;</li>
	 *   <li>butin et copie du contenu ({@link DrillHarvest#plan}) ; droit de fouiller du joueur
	 *       ({@link ContainerOwnership#deniedBy}) ;</li>
	 *   <li>contenu retiré ({@link DrillHarvest#take}), puis bloc retiré sans casse par un joueur (la glace ne laisse pas d'eau ;
	 *       un bloc noyé rend son eau ; la partenaire part sans butin par la mise à jour vanilla ; un bloc d'un autre mod lâche au
	 *       sol ce qu'il lâcherait sous la pioche) ; retrait compté comme fait si un effet du retrait a reposé un autre bloc
	 *       ({@link DrillHarvest#removed}) ;</li>
	 *   <li>expérience en orbes au bloc (hors créatif) ;</li>
	 *   <li>butin, calculé après le retrait quand la block entity a changé ({@link DrillHarvest#drops}), et contenu dans
	 *       l'inventaire, le surplus au sol au bloc ; sans droit de fouiller, le
	 *       contenu (ou la boîte de Shulker qui le porte, ou tout le butin d'un bloc d'un autre mod) au sol ({@link DrillHarvest#route}) ;</li>
	 *   <li>particules et son de casse (selon le budget du tick), statistiques, épuisement, {@code AFTER}.</li>
	 * </ol>
	 * Un refus est mémorisé pour la case visée et sa case principale ({@code refused}, revue M2 : {@code BEFORE} et {@code CANCELED} ne
	 * partent qu'une fois par bloc), sauf une case dont le voisinage n'est pas chargé (n'arrive pas à portée d'un joueur). Si le retrait échoue
	 * après la prise du contenu, le porteur retrouve son contenu et le reste est livré sans le butin ({@link DrillHarvest#undo}) : rien
	 * n'est perdu ni doublé.
	 */
	private static boolean breakBlock(ServerLevel level, ServerPlayer player, DrillRules.LoadedArea area, BlockPos pos, BlockState state,
		DrillEffects.Budget effects, Set<BlockPos> refused) {
		DrillRules.Footprint cells = DrillRules.footprint(area, pos, state);
		if (cells == null) {
			return false;
		}
		BlockPos main = cells.main();
		BlockState mainState = cells.mainState();
		if (!main.equals(pos) && refused.contains(main)) {
			refused.add(pos.immutable());
			return false;
		}
		BlockPos partner = cells.partner();
		if (!DrillRules.isDrillable(level, player, main, mainState)
			|| partner != null && !DrillRules.isDrillable(level, player, partner, Objects.requireNonNull(cells.partnerState()))) {
			refuse(refused, pos, main);
			return false;
		}
		BlockEntity blockEntity = mainState.hasBlockEntity() ? level.getBlockEntity(main) : null;
		if (!PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, player, main, mainState, blockEntity)) {
			PlayerBlockBreakEvents.CANCELED.invoker().onBlockBreakCanceled(level, player, main, mainState, blockEntity);
			refuse(refused, pos, main);
			return false;
		}
		DrillHarvest.Plan plan = DrillHarvest.plan(level, main, mainState, blockEntity, player);
		boolean mayCollect = blockEntity == null || ContainerOwnership.deniedBy(player, level, main) == null;
		DrillHarvest.Taken taken = DrillHarvest.take(plan);
		Vec3 center = Vec3.atCenterOf(main);
		if (!DrillHarvest.removed(level, plan, level.removeBlock(main, false))) {
			deliver(level, player, center, DrillHarvest.route(List.of(), DrillHarvest.undo(plan, taken), mayCollect));
			refuse(refused, pos, main);
			return false;
		}
		// Expérience en orbes au bloc (minerais), sauf en créatif : comme la casse vanilla (ServerPlayerGameMode#destroyBlock).
		mainState.spawnAfterBreak(level, main, plan.tool(), !player.preventsBlockDrops());
		deliver(level, player, center, DrillHarvest.route(plan, DrillHarvest.drops(level, plan, taken, player), taken.loose(), mayCollect));
		effects.broken(main, mainState);
		player.awardStat(Stats.BLOCK_MINED.get(mainState.getBlock()));
		player.causeFoodExhaustion(0.005F);
		PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, player, main, mainState, blockEntity);
		return true;
	}

	/** Refus mémorisé pour la case visée et sa case principale. */
	private static void refuse(Set<BlockPos> refused, BlockPos pos, BlockPos main) {
		refused.add(pos.immutable());
		refused.add(main.immutable());
	}

	/** Objets collectés dans l'inventaire (le surplus au sol), les autres au sol, au centre du bloc foré. */
	private static void deliver(ServerLevel level, ServerPlayer player, Vec3 center, DrillHarvest.Route route) {
		for (ItemStack stack : route.collected()) {
			ItemStack rest = stack.copy();
			PlayerComponentSource.give(player, rest);
			if (!rest.isEmpty()) {
				Containers.dropItemStack(level, center.x, center.y, center.z, rest);
			}
		}
		for (ItemStack stack : route.grounded()) {
			Containers.dropItemStack(level, center.x, center.y, center.z, stack.copy());
		}
	}
}
