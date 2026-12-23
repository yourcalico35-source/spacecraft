package com.spacecraft.tools;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.BlockExperience;
import com.spacecraft.content.item.DrillEffects;
import com.spacecraft.content.item.DrillHarvest;
import com.spacecraft.content.item.DrillRules;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConveyorComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Foreuse de vaisseau (P9_DESIGN §7.2) : mine en volume les blocs <b>du monde</b> de sa zone, pendant le vol comme à
 * l'arrêt, et range le butin dans les cargos de sa grille par les convoyeurs.
 * <ul>
 *   <li>Zone (2026-10-28) : boîte de 3 × 3 blocs de section sur 2 de profondeur devant la face avant, orientée comme la tête
 *       dans le monde ({@link #zone}, {@link ToolVolume.DrillBox}) : le vaisseau qui avance creuse un tunnel carré de 3 × 3
 *       (une sphère de rayon 1,5 laissait une croix de 5 blocs, coins en place).</li>
 *   <li>Candidats : blocs du monde dont le centre est dans la zone, lus sans charger de chunk ({@code getChunkNow}, règle
 *       R5), forables selon la règle commune des deux foreuses ({@link DrillRules}, 2026-12-16 : tout sauf les blocs
 *       incassables et les fluides, les blocs de vaisseau et de station, ce que refusent les protections du monde) pour le
 *       faux joueur du propriétaire ; jamais un bloc de grille ni de vaisseau (seuls les chunks du monde sont lus) ; ni un bloc
 *       qu'une foreuse voisine a entamé ({@link DrillClaims} : zones qui se recouvrent, pas de débit usé deux fois sur le même
 *       bloc). Règle R5 jusqu'à la casse (revues du 2026-12-16, I2 et I-a) : une case dont le chunk ou l'un de ses huit voisins
 *       n'est pas chargé ({@link DrillRules.LoadedArea} : son retrait et le vidage d'un conteneur lisent jusqu'à deux cases
 *       autour, à travers un bloc conducteur), ou un bloc de plusieurs cases dont une case est dans ce cas (tête d'un lit, autre
 *       moitié d'un coffre double : {@link DrillRules#footprint}), attend, comme un bloc non forable.</li>
 *   <li>Pas de forage à travers un bloc non forable (2026-12-16) : les cases de la zone non forables qui ont une forme de
 *       collision (armure, bedrock, verre de station, bloc refusé par une protection) sont des obstacles ; une candidate n'est
 *       gardée que si le segment parallèle à l'axe de la tête, du plan de la face avant à son centre, n'en traverse aucun
 *       ({@link Obstacles#reachable}). Sans obstacle dans la zone (roche, air), rien de plus n'est calculé. Seules les cases de
 *       la zone font écran : sur un vaisseau tourné de biais, le segment vers une case en diagonale peut passer par une case hors
 *       de la zone, qui ne masque rien (limite documentée aux joueurs, revue M6).</li>
 *   <li>Débit : {@link ShipToolSettings#drillRatePerTick} × satisfaction, l'excédent au suivant ({@link DrillProgress}), au plus
 *       {@link ShipToolSettings#drillMaxBreaksPerTick} blocs par tick (blocs de dureté nulle). Inchangé par la zone de 3 × 3
 *       (choix du 2026-10-28) : même temps par bloc, même énergie par bloc, même coût serveur par tick ; un tunnel de 9 blocs
 *       par tranche au lieu de 5 avance donc moins vite (pierre : ≈ 1,8 bloc par seconde au lieu de 3,2). Plus de plafond de
 *       dureté : l'obsidienne se fore en ≈ 42 ticks à pleine puissance.</li>
 *   <li>Ordre (2026-10-28) : tranche par tranche depuis la face avant, de l'extérieur vers l'axe
 *       ({@link ToolVolume.DrillBox#order}) ; le centre, sur le chemin de la tête, part en dernier : un vaisseau ou un piston
 *       qui pousse la foreuse contre la roche n'avance qu'une tranche entière dégagée, le tunnel reste carré. Un vaisseau
 *       lancé plus vite que ce rythme bute sur la tranche suivante (choc sans dégât sous 5 m/s, {@code impactSafeSpeed}) ;
 *       l'ancien ordre « au plus proche de la face avant » dégageait l'axe d'abord et la tête passait, laissant les côtés.</li>
 *   <li>Casse ({@link #breakBlock}, commune avec la foreuse à main par {@link DrillHarvest}) : case qui porte le butin d'un bloc
 *       de deux cases ({@link DrillRules#mainCell}), {@code PlayerBlockBreakEvents.BEFORE} (faux joueur ; un refus est mémorisé
 *       pour la session), butin de l'outil virtuel de la foreuse à main, glaces entières ({@code drill_whole_block}).
 *       <b>Réseau d'abord</b> : le butin et le contenu d'un bloc à inventaire doivent entrer en entier dans le réseau
 *       ({@link ConveyorNetwork#simulatePush}) avant la casse, sinon le bloc et son contenu restent intacts et la foreuse s'arrête
 *       ({@link ShipToolStatus#CARGO_FULL}), et ne réessaie ce bloc qu'une fois toutes les
 *       {@link ShipToolSettings#drillCargoRetryInterval} ticks ; sans convoyeur, même état. Exceptions documentées à « rien au
 *       sol » : le contenu du conteneur d'un non-allié du propriétaire de la foreuse (ou la boîte de Shulker qui le porte) tombe au
 *       sol au bloc, comme pour la meuleuse (docs/OWNERSHIP.md §2.4 : casser oui, fouiller non) ; un conteneur d'un autre mod suit
 *       l'ordre de la pioche ({@link DrillHarvest.Kind#OPAQUE}) : ce qu'il lâche à son retrait tombe au sol, puis son butin va au
 *       cargo, ou tout entier au sol s'il appartient à un non-allié (un objet peut y porter le contenu sans qu'on le
 *       reconnaisse). La place est réservée avec le butin estimé avant le retrait ; un butin recalculé ensuite qui la dépasse
 *       (table aléatoire) va au tampon, puis au sol (contre-revue M-b).</li>
 *   <li>Expérience (minerais, 2026-10-28) : retenue à la casse ({@link BlockExperience#capture}, une fois par bloc cassé),
 *       remise au pilote aux commandes du vaisseau ou, sans pilote, en orbes regroupées à la tête ({@link #payExperience}).
 *       Celle des recettes d'un four foré reste en orbes au bloc (vanilla, hors de la casse).</li>
 *   <li>Effets : particules du bloc travaillé et son, toutes les {@link ShipToolSettings#effectInterval} ticks ; animation de
 *       minage vanilla ({@link DrillEffects}) : fissure du bloc entamé (une par foreuse, effacée à sa casse et quand la foreuse
 *       ne fore plus), particules et son de casse des blocs abattus, bornés par foreuse et par tick (sons regroupés).</li>
 * </ul>
 * Le tick des block entities de bord précède la physique du vaisseau : ce qui est foré devant la foreuse a disparu avant que
 * le vaisseau n'avance (pas de choc avec un bloc qui allait partir).
 */
final class ShipDrill {
	private ShipDrill() {
	}

	static ShipToolStatus work(ShipToolBlockEntity tool, GridContext context, ConveyorComponentSource source, double power) {
		ServerLevel level = (ServerLevel) context.level();
		ToolVolume.DrillBox zone = zone(tool, context);
		Vec3 front = zone.front();
		FakePlayer agent = null;
		List<BlockPos> candidates = new ArrayList<>();
		Obstacles obstacles = null;
		Predicate<BlockPos> taken = DrillClaims.takenByOthers(level, tool);
		tool.drillScan.clear();
		DrillRules.LoadedArea area = tool.drillArea.reset(level);
		for (BlockPos cell : zone.cells()) {
			if (taken.test(cell)) {
				continue;
			}
			LevelChunk chunk = level.getChunkSource().getChunkNow(cell.getX() >> 4, cell.getZ() >> 4);
			if (chunk == null) {
				continue;
			}
			BlockState state = chunk.getBlockState(cell);
			if (state.isAir()) {
				continue;
			}
			// Règle R5 : une case qui ne peut pas changer sans charger un chunk voisin (bord d'un chunk chargé), ou un bloc de plusieurs
			// cases dont une case est dans ce cas, attend comme un bloc non forable.
			if (!tool.isRefused(cell) && DrillRules.drillableState(level, cell, state) && area.around(cell)
				&& (!DrillRules.spansCells(state) || DrillRules.footprint(area, cell, state) != null)) {
				if (agent == null) {
					agent = tool.agent(context);
				}
				if (DrillRules.worldAllows(level, agent, cell, state)) {
					candidates.add(cell);
					tool.drillScan.put(cell.asLong(), state);
					continue;
				}
			}
			// Bloc non forable (ou refusé, ou en attente) : obstacle s'il a une forme de collision.
			VoxelShape shape = state.getCollisionShape(level, cell);
			if (!shape.isEmpty()) {
				if (obstacles == null) {
					obstacles = new Obstacles(zone);
				}
				obstacles.add(cell, shape);
			}
		}
		if (obstacles != null && !candidates.isEmpty()) {
			Obstacles walls = obstacles;
			candidates.removeIf(cell -> !walls.reachable(cell));
		}
		if (candidates.isEmpty()) {
			tool.drillCrack.clear();
			DrillClaims.release(tool);
			return ShipToolStatus.NO_TARGET;
		}
		ConveyorNetwork network = source.network();
		if (network == null) {
			tool.drillCrack.clear();
			DrillClaims.release(tool);
			return ShipToolStatus.CARGO_FULL;
		}
		candidates.sort(zone.order());
		FakePlayer player = agent;
		BlockState[] lastBroken = new BlockState[1];
		DrillEffects.Budget effects = DrillEffects.budget(level);
		Owner owner = new Owner(context, tool);
		DrillProgress.Step step = tool.drillProgress.advance(candidates, pos -> level.getBlockState(pos).getDestroySpeed(level, pos),
			ShipToolSettings.drillRatePerTick * power, ShipToolSettings.drillMaxBreaksPerTick, pos -> {
				BlockState state = level.getBlockState(pos);
				DrillProgress.Outcome outcome = breakBlock(level, player, tool, network, source, owner, pos, state);
				if (outcome == DrillProgress.Outcome.BROKEN) {
					lastBroken[0] = state;
					effects.broken(pos, state);
				}
				return outcome;
			});
		updateCrack(tool, level);
		// Bloc laissé entamé : réservé contre les foreuses voisines (zones qui se recouvrent) ; abattu mais retenu, libre.
		DrillClaims.update(level, tool, step.blocked() || !(tool.drillProgress.done() > 0.0) ? null : tool.drillProgress.current());
		if (step.working() != null) {
			BlockState shown = level.getBlockState(step.working());
			effects(tool, level, ToolVolume.surfaceToward(Vec3.atCenterOf(step.working()), front),
				shown.isAir() && lastBroken[0] != null ? lastBroken[0] : shown);
		}
		return step.blocked() ? ShipToolStatus.CARGO_FULL : ShipToolStatus.WORKING;
	}

	/**
	 * Zone de travail, repère monde : boîte de {@link BlockDefinitions.ShipToolDefinition#radius} de demi-côté (1,5 : section de
	 * 3 × 3 blocs) sur {@code 2 × forward} de profondeur (2 blocs) devant la face avant, centrée au même point que l'ancienne
	 * sphère ({@link ToolTargetScan#center}) ; axes de la grille ramenés dans le monde ({@code toWorldDir}) : la zone suit la
	 * tête quelle que soit la rotation du vaisseau.
	 */
	static ToolVolume.DrillBox zone(ShipToolBlockEntity tool, GridContext context) {
		BlockDefinitions.ShipToolDefinition def = tool.kind().definition();
		return ToolVolume.drillBox(tool.gridPos(), tool.facing(), def.radius(), 2.0 * def.forward())
			.transformed(context::toWorld, context::toWorldDir);
	}

	/**
	 * Obstacles de la zone (cases non forables, refusées ou en attente, qui ont une forme de collision), pour {@link #reachable}.
	 * Pour chacun : sa forme, sa boîte englobante dans le monde et son début le long de l'axe de la tête ; les paires obstacle ×
	 * candidate qui ne peuvent pas se toucher sont écartées sans {@code VoxelShape#clip} (revue I3 : 81 par tick contre un mur de
	 * 9 × 9) : obstacle qui commence au-delà du centre de la candidate, et, zone alignée sur les axes du monde, obstacle dont la boîte
	 * ne coupe pas la ligne de la candidate (en pratique, une autre colonne).
	 */
	static final class Obstacles {
		/** Marge du filtre par colonne, bien au-dessus de l'écart d'une tête presque alignée sur la profondeur de la zone. */
		private static final double MARGIN = 1.0e-4;
		private final ToolVolume.DrillBox zone;
		/** Axe du monde de la tête quand la zone lui est alignée, sinon null (vaisseau tourné). */
		private final Direction.@Nullable Axis aligned;
		private final List<BlockPos> cells = new ArrayList<>();
		private final List<VoxelShape> shapes = new ArrayList<>();
		private final List<AABB> bounds = new ArrayList<>();
		private final DoubleArrayList near = new DoubleArrayList();

		Obstacles(ToolVolume.DrillBox zone) {
			this.zone = zone;
			this.aligned = alignedAxis(zone.axis());
		}

		void add(BlockPos cell, VoxelShape shape) {
			AABB box = shape.bounds().move(cell);
			Vec3 axis = zone.axis();
			Vec3 middle = box.getCenter().subtract(zone.front());
			double halfAlong = 0.5 * (Math.abs(axis.x) * box.getXsize() + Math.abs(axis.y) * box.getYsize() + Math.abs(axis.z) * box.getZsize());
			cells.add(cell);
			shapes.add(shape);
			bounds.add(box);
			near.add(middle.dot(axis) - halfAlong);
		}

		/**
		 * La case est-elle atteignable par la tête ? Le segment parallèle à l'axe, du plan de la face avant jusqu'au centre de la
		 * case, ne doit traverser la forme de collision d'aucun obstacle de la zone (bloc non forable : on ne fore pas derrière une
		 * armure ou de la bedrock). Seules les cases de la zone sont consultées : aucune lecture de bloc de plus.
		 */
		boolean reachable(BlockPos cell) {
			Vec3 center = Vec3.atCenterOf(cell);
			Vec3 axis = zone.axis();
			double along = center.subtract(zone.front()).dot(axis);
			if (!(along > 0.0)) {
				return true;
			}
			Vec3 start = null;
			for (int i = 0; i < cells.size(); i++) {
				if (near.getDouble(i) > along || aligned != null && !crosses(bounds.get(i), center, aligned)) {
					continue;
				}
				if (start == null) {
					start = center.subtract(axis.scale(along));
				}
				if (shapes.get(i).clip(start, center, cells.get(i)) != null) {
					return false;
				}
			}
			return true;
		}

		/** Axe du monde auquel la direction est alignée (à 10⁻⁹ près), sinon null. */
		private static Direction.@Nullable Axis alignedAxis(Vec3 axis) {
			double tolerance = 1.0e-9;
			if (Math.abs(axis.y) < tolerance && Math.abs(axis.z) < tolerance) {
				return Direction.Axis.X;
			}
			if (Math.abs(axis.x) < tolerance && Math.abs(axis.z) < tolerance) {
				return Direction.Axis.Y;
			}
			if (Math.abs(axis.x) < tolerance && Math.abs(axis.y) < tolerance) {
				return Direction.Axis.Z;
			}
			return null;
		}

		/**
		 * La ligne parallèle à {@code axis} qui passe par {@code center} peut-elle couper la boîte ? Bornes comprises, élargies de
		 * {@link #MARGIN} : l'écart toléré par {@link #alignedAxis} ne fait jamais écarter un obstacle que le segment touche.
		 */
		private static boolean crosses(AABB box, Vec3 center, Direction.Axis axis) {
			return switch (axis) {
				case X -> within(center.y, box.minY, box.maxY) && within(center.z, box.minZ, box.maxZ);
				case Y -> within(center.x, box.minX, box.maxX) && within(center.z, box.minZ, box.maxZ);
				case Z -> within(center.x, box.minX, box.maxX) && within(center.y, box.minY, box.maxY);
			};
		}

		private static boolean within(double value, double min, double max) {
			return value >= min - MARGIN && value <= max + MARGIN;
		}
	}

	/**
	 * Propriétaire de la foreuse (celui de sa grille), lu une fois par tick et seulement pour un bloc à contenu : droit de
	 * fouiller les conteneurs forés ({@link AccessRules#ownersAllied}).
	 */
	private static final class Owner {
		private final GridContext context;
		private final ShipToolBlockEntity tool;
		private boolean known;
		private @Nullable BlockOwner owner;

		Owner(GridContext context, ShipToolBlockEntity tool) {
			this.context = context;
			this.tool = tool;
		}

		@Nullable BlockOwner get() {
			if (!known) {
				UUID id = GridOwners.ownerOf(context, tool);
				owner = id == null ? null : new BlockOwner(id, Objects.requireNonNullElse(GridOwners.ownerNameOf(context, tool), ""));
				known = true;
			}
			return owner;
		}
	}

	/**
	 * Casse d'un bloc abattu, dans cet ordre : cargo plein sur ce même bloc au tick précédent, essai pas encore dû
	 * ({@link ShipToolSettings#drillCargoRetryInterval}) : {@link DrillProgress.Outcome#BLOCKED} sans rien recalculer ; cases de la
	 * casse ({@link DrillRules#footprint} : case qui porte le butin forable comme sa partenaire, lues sans charger de chunk ; un bloc
	 * d'une case inchangé depuis le balayage du tick n'est pas relu) ; accord des protections ({@code BEFORE}, avec la block entity) ;
	 * butin et contenu ({@link DrillHarvest#plan}) ; droit de fouiller du propriétaire de la foreuse (les deux moitiés d'un double
	 * coffre) ; tout ce qui doit être collecté entre en entier dans le réseau, sinon {@link DrillProgress.Outcome#BLOCKED} sans rien
	 * toucher ; contenu retiré, bloc retiré ; expérience retenue ; objets rangés (ou au sol pour le contenu d'un non-allié) ;
	 * {@code AFTER}. Un bloc sans block entity passe par un chemin court (butin seul, sans répartition). Si le retrait échoue après la
	 * prise du contenu, le porteur retrouve son contenu, le reste est livré sans le butin ({@link DrillHarvest#undo}).
	 */
	private static DrillProgress.Outcome breakBlock(ServerLevel level, FakePlayer player, ShipToolBlockEntity tool, ConveyorNetwork network,
		ConveyorComponentSource source, Owner owner, BlockPos pos, BlockState state) {
		if (state.isAir()) {
			// Parti entre-temps (un autre outil, un joueur, la case principale d'un bloc de deux cases) : rien à faire.
			return DrillProgress.Outcome.REFUSED;
		}
		long now = level.getGameTime();
		if (state == tool.drillHeldState && pos.equals(tool.drillHeldPos) && now < tool.drillRetryTick) {
			return DrillProgress.Outcome.BLOCKED;
		}
		if (tool.isRefused(pos)) {
			// Refusée plus tôt dans ce tick avec la case principale de son bloc (autre case d'un lit, d'une porte) : pas redemandée.
			return DrillProgress.Outcome.REFUSED;
		}
		BlockPos main;
		BlockState mainState;
		if (state == tool.drillScan.get(pos.asLong()) && !DrillRules.spansCells(state)) {
			// Bloc d'une case inchangé depuis le balayage de ce tick : règle et bords de chunk déjà vérifiés.
			main = pos;
			mainState = state;
		} else {
			DrillRules.Footprint cells = DrillRules.footprint(tool.drillArea, pos, state);
			if (cells == null) {
				// Case à lire ou à modifier dans un chunk non chargé (R5) : rien n'est lu ni chargé, refus non mémorisé.
				return DrillProgress.Outcome.REFUSED;
			}
			main = cells.main();
			mainState = cells.mainState();
			if (!main.equals(pos) && tool.isRefused(main)) {
				// Case principale déjà refusée : l'accord n'est pas redemandé pour l'autre case du même bloc.
				tool.refuse(pos);
				return DrillProgress.Outcome.REFUSED;
			}
			BlockPos partner = cells.partner();
			if (!DrillRules.isDrillable(level, player, main, mainState)
				|| partner != null && !DrillRules.isDrillable(level, player, partner, Objects.requireNonNull(cells.partnerState()))) {
				refuse(tool, pos, main);
				return DrillProgress.Outcome.REFUSED;
			}
		}
		BlockEntity blockEntity = mainState.hasBlockEntity() ? level.getBlockEntity(main) : null;
		if (!PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, player, main, mainState, blockEntity)) {
			PlayerBlockBreakEvents.CANCELED.invoker().onBlockBreakCanceled(level, player, main, mainState, blockEntity);
			refuse(tool, pos, main);
			return DrillProgress.Outcome.REFUSED;
		}
		DrillHarvest.Plan plan = DrillHarvest.plan(level, main, mainState, blockEntity, player);
		if (blockEntity == null) {
			// Chemin court, sans contenu : le butin entre en entier, ou rien.
			if (!fits(network, plan.drops(), tool)) {
				return hold(tool, pos, state, now);
			}
			if (!DrillHarvest.removed(level, plan, level.removeBlock(main, false))) {
				refuse(tool, pos, main);
				return DrillProgress.Outcome.REFUSED;
			}
			tool.pendingExperience += BlockExperience.capture(() -> mainState.spawnAfterBreak(level, main, plan.tool(), true));
			for (ItemStack stack : plan.drops()) {
				if (!stack.isEmpty()) {
					source.store(stack);
				}
			}
			tool.drillHeldPos = null;
			PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, player, main, mainState, null);
			return DrillProgress.Outcome.BROKEN;
		}
		boolean mayCollect = mayCollect(level, owner, main, mainState, blockEntity);
		// Place réservée avec le butin estimé au plan ; celui calculé après le retrait peut le dépasser (table aléatoire) : deliver.
		if (!fits(network, DrillHarvest.route(plan, plan.drops(), plan.contents(), mayCollect).collected(), tool)) {
			return hold(tool, pos, state, now);
		}
		DrillHarvest.Taken taken = DrillHarvest.take(plan);
		Vec3 center = Vec3.atCenterOf(main);
		// Comme la foreuse à main : retrait sans casse par un joueur (la glace ne laisse pas d'eau).
		if (!DrillHarvest.removed(level, plan, level.removeBlock(main, false))) {
			deliver(level, source, center, DrillHarvest.route(List.of(), DrillHarvest.undo(plan, taken), mayCollect));
			refuse(tool, pos, main);
			return DrillProgress.Outcome.REFUSED;
		}
		// Expérience (minerais) retenue au lieu d'orbes au bloc foré, que le vaisseau laisserait derrière lui : payExperience.
		tool.pendingExperience += BlockExperience.capture(() -> mainState.spawnAfterBreak(level, main, plan.tool(), true));
		deliver(level, source, center, DrillHarvest.route(plan, DrillHarvest.drops(level, plan, taken, player), taken.loose(), mayCollect));
		tool.drillHeldPos = null;
		PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, player, main, mainState, blockEntity);
		return DrillProgress.Outcome.BROKEN;
	}

	/** Tout entre-t-il en entier dans le réseau (place cumulée, sans rien déplacer) ? */
	private static boolean fits(ConveyorNetwork network, List<ItemStack> stacks, ShipToolBlockEntity tool) {
		if (stacks.isEmpty()) {
			return true;
		}
		for (ItemStack rest : network.simulatePush(stacks, null, tool)) {
			if (!rest.isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/** Cargo plein sur ce bloc : il reste abattu, prochain essai dans {@link ShipToolSettings#drillCargoRetryInterval} ticks. */
	private static DrillProgress.Outcome hold(ShipToolBlockEntity tool, BlockPos pos, BlockState state, long now) {
		tool.drillHeldPos = pos.immutable();
		tool.drillHeldState = state;
		tool.drillRetryTick = now + Math.max(1, ShipToolSettings.drillCargoRetryInterval);
		return DrillProgress.Outcome.BLOCKED;
	}

	/** Refus mémorisé pour la session, pour la case visée et sa case principale. */
	private static void refuse(ShipToolBlockEntity tool, BlockPos pos, BlockPos main) {
		tool.refuse(pos);
		if (!main.equals(pos)) {
			tool.refuse(main);
		}
	}

	/**
	 * Le propriétaire de la foreuse peut-il fouiller ce bloc ? Seulement pour un bloc à contenu (conteneur, contenu gardé) : ses
	 * propriétaires et celui de l'autre moitié d'un double coffre doivent lui être alliés (bien public, même propriétaire ou
	 * équipe ; toujours vrai protection inactive), comme pour la meuleuse.
	 */
	private static boolean mayCollect(ServerLevel level, Owner owner, BlockPos main, BlockState state, BlockEntity blockEntity) {
		BlockOwner contentOwner = ContainerOwnership.owner(blockEntity);
		BlockEntity other = ContainerOwnership.otherHalf(level, main, state);
		BlockOwner otherOwner = other == null ? null : ContainerOwnership.owner(other);
		if (contentOwner == null && otherOwner == null) {
			return true;
		}
		BlockOwner actor = owner.get();
		return AccessRules.ownersAllied(level, actor, contentOwner) && AccessRules.ownersAllied(level, actor, otherOwner);
	}

	/**
	 * Objets collectés au réseau, les autres au sol au bloc foré. La place a été réservée avec le butin estimé avant le retrait ; le
	 * butin calculé après (contenu retiré, bloc d'un autre mod) peut la dépasser si sa table est aléatoire (contre-revue M-b) :
	 * l'excédent va au tampon de l'outil, puis au sol au bloc, sans alerte (cas prévu, pas une erreur de vérification).
	 */
	private static void deliver(ServerLevel level, ConveyorComponentSource source, Vec3 center, DrillHarvest.Route route) {
		for (ItemStack stack : route.collected()) {
			ItemStack rest = source.accept(stack);
			if (!rest.isEmpty()) {
				SpaceCraft.LOGGER.debug("Foreuse : {} au-delà de la place réservée, au sol", rest);
				Containers.dropItemStack(level, center.x, center.y, center.z, rest);
			}
		}
		for (ItemStack stack : route.grounded()) {
			Containers.dropItemStack(level, center.x, center.y, center.z, stack.copy());
		}
	}

	/**
	 * Expérience des blocs abattus pas encore remise ({@link ShipToolBlockEntity#pendingExperience}). Pilote aux commandes du
	 * vaisseau de la foreuse (vivant, dans ce niveau) : tout, à chaque tick, comme des orbes ramassées ({@link BlockExperience#give},
	 * Raccommodage compris ; rien pour un pilote en créatif, comme sa propre casse). Sans pilote (foreuse du monde, marche continue
	 * sans personne au poste) : orbes au centre de la zone de travail, regroupées en un seul lâcher vanilla
	 * ({@code ExperienceOrb.award}) par foreuse au plus toutes les {@link ShipToolSettings#drillExperienceInterval} ticks, et un
	 * dernier à l'arrêt ({@code flush}). Règle {@code block_drops} fausse : rien, comme vanilla.
	 */
	static void payExperience(ShipToolBlockEntity tool, GridContext context, ServerLevel level, boolean flush) {
		int amount = tool.pendingExperience;
		if (amount <= 0) {
			return;
		}
		if (!level.getGameRules().get(GameRules.BLOCK_DROPS)) {
			tool.pendingExperience = 0;
			return;
		}
		ServerPlayer pilot = context.ship().orElse(null) instanceof ShipEntity ship && ship.commander() instanceof ServerPlayer player
			&& player.isAlive() && player.level() == level ? player : null;
		if (pilot != null) {
			tool.pendingExperience = 0;
			if (!pilot.preventsBlockDrops()) {
				BlockExperience.give(pilot, amount);
			}
		} else if (flush || tool.experienceTick(ShipToolSettings.drillExperienceInterval)) {
			tool.pendingExperience = 0;
			ExperienceOrb.award(level, ToolTargetScan.center(tool, context), amount);
		}
	}

	/**
	 * Fissure du bloc entamé ({@link DrillProgress#current}) : étape de la dureté abattue ; un bloc abattu que le cargo plein
	 * retient reste à l'étape 9. Sans bloc entamé, effacée.
	 */
	private static void updateCrack(ShipToolBlockEntity tool, ServerLevel level) {
		BlockPos current = tool.drillProgress.current();
		if (current == null || !(tool.drillProgress.done() > 0.0)) {
			tool.drillCrack.clear();
			return;
		}
		tool.drillCrack.show(level, current, tool.drillProgress.done(), level.getBlockState(current).getDestroySpeed(level, current));
	}

	/** Éclats du bloc travaillé (sur sa face côté foreuse) et bruit de forage. */
	private static void effects(ShipToolBlockEntity tool, ServerLevel level, Vec3 at, BlockState state) {
		if (!tool.effectTick() || state.isAir()) {
			return;
		}
		level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state), at.x, at.y, at.z, 14, 0.3, 0.3, 0.3, 0.15);
		SoundType sound = state.getSoundType();
		level.playSound(null, at.x, at.y, at.z, sound.getHitSound(), SoundSource.BLOCKS, (sound.getVolume() + 1.0F) / 3.0F, sound.getPitch() * 0.6F);
	}
}
