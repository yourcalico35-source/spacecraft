package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipConnectivity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.joint.JointBases;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthLayouts;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.orbit.LevelOccupancyProbe;
import com.spacecraft.space.orbit.OccupancyProbe;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterators;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Impression d'un plan (P9_DESIGN §9.10) : le vaisseau du plan apparaît d'un coup, dans le tick, sans toucher au monde. Les blocs
 * sont écrits dans un {@link ShipBlockStorage} neuf (états seuls : intégrité pleine, palier complet, aucun état de construction ni
 * contenu de block entity, donc inventaires, batteries et réservoirs vides), le vaisseau est créé par {@link ShipEntity#create} puis
 * ajouté au niveau ; les têtes d'articulation des bases sont offertes ({@link JointHeads#spawnFree}). Rien n'est modifié avant la
 * création : un refus n'a jamais rien à défaire.
 *
 * <p>Parties mobiles (P9_DESIGN §9.12) : chacune devient le vaisseau de sa tête, au repos, aux mêmes règles que la grille principale.
 * Tous les contrôles portent sur toutes les grilles avant la première création ; les parents naissent d'abord, et si une création échoue, tout
 * ce qui vient d'être créé est retiré ({@link #create}). Le tout compte pour un seul vaisseau.
 *
 * <p>Interne, non stable (hors de {@code com.spacecraft.api}) : le demandeur ne paie rien, les têtes sont offertes. Les règles de
 * mode de jeu et de droits sur les plans sont celles de l'appelant ({@code BlueprintPrintCommand}) ; ici, seulement les règles du
 * monde, qui valent pour toute impression : réglages des plans et des vaisseaux, boîte bornée ({@link #MAX_BOX_VOLUME}), plan d'un
 * seul tenant (une scission ferait plusieurs vaisseaux, hors de la limite), portée d'un demandeur ordinaire ({@link #REACH} au point
 * le plus proche de la boîte, {@link #MAX_EXTENT} au plus loin, têtes comprises, même niveau), limite de vaisseaux du
 * propriétaire, hauteur et bordure du monde, abords de la Terre, chunks chargés, place entièrement libre (creux du plan compris :
 * rien n'est jamais écrasé), zones protégées si un acteur est donné (comme une vraie pose : casse et clic droit avec un bloc en
 * main, appels simulés). Contrôles du moins cher au plus cher. Fil du serveur.
 *
 * <p>Repères : la case de plan {@code p} va en {@code min + R·p − min(R·boîte)} dans le monde, où {@code boîte} est celle de tout le plan au
 * repos ({@link BlueprintData#restBounds}, la boîte des blocs sans partie mobile) et {@code min} le coin minimal de la boîte monde. Le repère de
 * chaque vaisseau part du coin minimal de la boîte monde de sa grille ({@link Layout}). Dans une tranche de l'espace, tout est en Y local ; le Y
 * global ne sert qu'aux abords de la Terre.
 */
public final class BlueprintPrinter {
	/** Cases libres entre les pieds du joueur et la face proche du vaisseau, par défaut. */
	public static final int DEFAULT_GAP = 2;
	/**
	 * Volume maximal de la boîte du plan (64³ cases) : la sonde de place parcourt toute la boîte. Laisse passer un plan compact au
	 * plafond des plans ({@link BlueprintSettings#MAX_BLOCKS_CEILING} blocs) et une coque creuse d'une cinquantaine de blocs de côté.
	 * Avec des parties mobiles : la somme des boîtes de toutes les grilles.
	 */
	public static final long MAX_BOX_VOLUME = 64L * 64L * 64L;
	/**
	 * Portée d'un demandeur ordinaire (blocs) : le point de la boîte le plus proche de lui à cette distance au plus. Le vaisseau
	 * apparaît contre lui, aussi grand que les réglages le permettent (dans la limite de {@link #MAX_EXTENT}).
	 */
	public static final double REACH = 32.0;
	/**
	 * Distance maximale (blocs) entre un demandeur ordinaire et tout point de la boîte et des cases de tête : avec {@link #REACH}
	 * seul, une longue perche (boîte de 1 × 1 × 4 096 bornée par le volume) touchant le joueur porterait l'autre bout à des
	 * kilomètres (impression à distance, sondage de la place au loin).
	 */
	public static final double MAX_EXTENT = 160.0;
	/** Distance (blocs) au-delà de laquelle un demandeur ordinaire n'apprend pas la position d'un bloc qui gêne ni d'une zone protégée. */
	public static final double REVEAL_DISTANCE = 64.0;

	private static final String KEY = "command.spacecraft.blueprint.print.";
	private static final Map<Rotation, AxisRotation> YAWS = yaws();

	private BlueprintPrinter() {
	}

	/**
	 * Qui imprime : propriétaire du vaisseau (nom pour la protection), acteur dont on vérifie les zones protégées (null : aucune
	 * vérification, livraison par le serveur), origine du plan pour le journal (« bibliothèque », « envoi ») et confiance, toujours
	 * explicite. Un demandeur de confiance (gestionnaire, serveur) imprime n'importe où et apprend ce qui gêne (vaisseau, entité
	 * nommée, position du bloc) ; sinon l'acteur est obligatoire, la boîte doit être dans son niveau, à sa portée ({@link #REACH})
	 * et entière à {@link #MAX_EXTENT} au plus de lui, et une place prise ne dit pas ce qui la prend (pas de radar).
	 */
	public record Request(UUID owner, String ownerName, @Nullable ServerPlayer actor, String origin, boolean trusted) {
		public Request {
			if (!trusted && actor == null) {
				throw new IllegalArgumentException("Demandeur ordinaire sans acteur");
			}
		}
	}

	/** Coin minimal de la boîte monde du vaisseau, parties mobiles au repos comprises, et rotation du plan (lacet seul pour la commande). */
	public record Placement(BlockPos min, AxisRotation rotation) {
		/** Boîte posée sur la case d'appui {@code support} : couche du bas en {@code support.y + 1}, centrée en x et z. */
		public static Placement above(BlockPos support, BoundingBox plan, AxisRotation rotation) {
			return new Placement(minAbove(support, rotatedSize(plan, rotation)), rotation);
		}

		public static Placement above(BlockPos support, BlueprintData plan, AxisRotation rotation) {
			return above(support, plan.restBounds(), rotation);
		}

		/** Boîte devant les pieds {@code feet}, vers {@code facing} (horizontale), à {@code gap} cases libres, centrée sur le côté. */
		public static Placement inFront(BlockPos feet, Direction facing, BoundingBox plan, AxisRotation rotation, int gap) {
			return new Placement(minInFront(feet, facing, rotatedSize(plan, rotation), gap), rotation);
		}

		public static Placement inFront(BlockPos feet, Direction facing, BlueprintData plan, AxisRotation rotation, int gap) {
			return inFront(feet, facing, plan.restBounds(), rotation, gap);
		}
	}

	/** Motif d'un refus. */
	public enum Reason {
		UNUSABLE, TOO_LARGE, TOO_SPREAD, TOO_FAR, UNROTATABLE, NOT_EMBEDDABLE, BROKEN, NOT_CONNECTED, SHIP_LIMIT, OUTSIDE_WORLD, NEAR_EARTH,
		NOT_LOADED, BLOCKED_SHIP, BLOCKED_ENTITY, BLOCKED_BLOCK, PROTECTED_AREA, FAILED, TOO_MANY_JOINTS, OVERLAPPING_PARTS
	}

	/** Issue d'une impression. */
	public sealed interface Result permits Result.Printed, Result.Refused {
		/**
		 * Vaisseau créé, vaisseaux de ses parties mobiles (dans l'ordre du plan), boîte monde occupée, puis têtes nues des bases sans partie :
		 * créées et manquantes (case prise, limite d'articulations).
		 */
		record Printed(ShipEntity ship, List<ShipEntity> parts, BoundingBox box, int heads, int headsMissing) implements Result {
			public Printed {
				parts = List.copyOf(parts);
			}
		}

		/** Rien de créé ; message pour le joueur. */
		record Refused(Reason reason, Component message) implements Result {
		}
	}

	// --- Placement (fonctions pures) ------------------------------------------------------------------------------

	/** Rotation axiale (lacet seul) d'une rotation vanilla ; {@link Rotation#NONE} : l'identité. */
	public static AxisRotation yaw(Rotation rotation) {
		return YAWS.get(rotation);
	}

	private static Map<Rotation, AxisRotation> yaws() {
		Map<Rotation, AxisRotation> yaws = new EnumMap<>(Rotation.class);
		for (Rotation rotation : Rotation.values()) {
			AxisRotation found = null;
			for (AxisRotation candidate : AxisRotation.ALL) {
				if (candidate.isYawOnly() && candidate.asYawRotation() == rotation) {
					found = candidate;
					break;
				}
			}
			if (found == null) {
				throw new IllegalStateException("Aucune rotation axiale pour " + rotation);
			}
			yaws.put(rotation, found);
		}
		return Map.copyOf(yaws);
	}

	/** Boîte de la boîte de plan tournée par {@code rotation} autour de l'origine (bornes comprises). */
	static BoundingBox rotatedBox(BoundingBox plan, AxisRotation rotation) {
		return new BlueprintTransform(BlockPos.ZERO, rotation, BlockPos.ZERO).toGrid(plan);
	}

	/** Taille (cases par axe) de la boîte de plan tournée. */
	public static Vec3i rotatedSize(BoundingBox plan, AxisRotation rotation) {
		BoundingBox box = rotatedBox(plan, rotation);
		return new Vec3i(box.getXSpan(), box.getYSpan(), box.getZSpan());
	}

	/** Coin minimal d'une boîte de taille {@code size} posée sur la case {@code support} : {@code c − (taille − 1) / 2} en x et z. */
	public static BlockPos minAbove(BlockPos support, Vec3i size) {
		return new BlockPos(support.getX() - (size.getX() - 1) / 2, support.getY() + 1, support.getZ() - (size.getZ() - 1) / 2);
	}

	/**
	 * Coin minimal d'une boîte de taille {@code size} devant les pieds {@code feet} : {@code gap} cases libres entre les pieds et sa
	 * face proche, centrée sur le côté, bas au Y des pieds. Ni les pieds ni la tête ne sont dedans.
	 *
	 * @throws IllegalArgumentException si {@code facing} est vertical
	 */
	public static BlockPos minInFront(BlockPos feet, Direction facing, Vec3i size, int gap) {
		int y = feet.getY();
		int centredX = feet.getX() - (size.getX() - 1) / 2;
		int centredZ = feet.getZ() - (size.getZ() - 1) / 2;
		return switch (facing) {
			case SOUTH -> new BlockPos(centredX, y, feet.getZ() + gap + 1);
			case NORTH -> new BlockPos(centredX, y, feet.getZ() - gap - size.getZ());
			case EAST -> new BlockPos(feet.getX() + gap + 1, y, centredZ);
			case WEST -> new BlockPos(feet.getX() - gap - size.getX(), y, centredZ);
			default -> throw new IllegalArgumentException("Direction verticale : " + facing);
		};
	}

	/** Position monde de la case de plan {@code cell} (boîte de plan {@code plan}) imprimée selon {@code placement}. */
	public static BlockPos toWorld(BlockPos cell, BoundingBox plan, Placement placement) {
		BoundingBox rotated = rotatedBox(plan, placement.rotation());
		BlockPos turned = placement.rotation().apply(cell.getX(), cell.getY(), cell.getZ());
		return placement.min().offset(turned.getX() - rotated.minX(), turned.getY() - rotated.minY(), turned.getZ() - rotated.minZ());
	}

	/** Boîte monde (bornes comprises) du plan imprimé selon {@code placement}. */
	public static BoundingBox worldBox(BoundingBox plan, Placement placement) {
		Vec3i size = rotatedSize(plan, placement.rotation());
		BlockPos min = placement.min();
		return new BoundingBox(min.getX(), min.getY(), min.getZ(), min.getX() + size.getX() - 1, min.getY() + size.getY() - 1,
			min.getZ() + size.getZ() - 1);
	}

	// --- Impression ------------------------------------------------------------------------------------------------

	/** Imprime {@code plan} dans {@code level} selon {@code placement} (voir la classe). Fil du serveur. */
	public static Result print(ServerLevel level, BlueprintData plan, Placement placement, Request request) {
		// 1, 2) Réglages du moment : plan utilisable, aucun vaisseau trop grand (la limite d'assemblage ne s'applique pas), articulations
		// dans la limite d'un groupe.
		if (!BlueprintResolver.usable(plan)) {
			return refused(Reason.UNUSABLE, Component.translatable(KEY + "unusable", plan.totalBlockCount(), plan.totalSectionCount(),
				BlueprintSettings.MAX_BLOCKS.get(), BlueprintSettings.MAX_SECTIONS.get()));
		}
		if (!ShipSettings.fitsShipLimit(plan.blockCount())) {
			return refused(Reason.TOO_LARGE, Component.translatable(KEY + "too_large", plan.blockCount(), ShipSettings.MAX_BLOCKS.get()));
		}
		for (BlueprintPart part : plan.parts()) {
			if (!ShipSettings.fitsShipLimit(part.grid().blockCount())) {
				return refused(Reason.TOO_LARGE, Component.translatable(KEY + "too_large_part", part.grid().blockCount(), ShipSettings.MAX_BLOCKS.get()));
			}
		}
		if (plan.parts().size() > JointSettings.maxJointsPerCluster) {
			return refused(Reason.TOO_MANY_JOINTS, Component.translatable(KEY + "too_many_joints", plan.parts().size(),
				JointSettings.maxJointsPerCluster));
		}
		// 3) Boîtes bornées : la sonde de place les parcourt toutes (pire cas : de l'eau partout, aucune section sautée).
		long volume = BlueprintTransform.volume(plan.bounds());
		if (volume > MAX_BOX_VOLUME) {
			return refused(Reason.TOO_SPREAD, Component.translatable(KEY + "too_spread", volume, MAX_BOX_VOLUME));
		}
		for (BlueprintPart part : plan.parts()) {
			volume += BlueprintTransform.volume(part.grid().bounds());
		}
		if (volume > MAX_BOX_VOLUME) {
			return refused(Reason.TOO_SPREAD, Component.translatable(KEY + "too_spread_parts", volume, MAX_BOX_VOLUME));
		}
		BoundingBox box = worldBox(plan.restBounds(), placement);
		ServerPlayer actor = request.actor();
		// 4) Demandeur ordinaire : boîte dans son niveau, son point le plus proche à sa portée, son point le plus loin à MAX_EXTENT au
		// plus (pas d'impression à distance, même par le bout d'une perche).
		AABB boxAabb = aabb(box);
		if (!request.trusted() && !withinReach(level, actor, boxAabb)) {
			return tooFar();
		}

		// 5, 6) Cases de chaque grille : états tournés, complets, sans fluide, embarquables, faces permises ; blocs de plusieurs cases
		// recalculés ; grille d'un seul tenant. Puis aucune case commune à deux grilles au repos.
		BlueprintTransform main = new BlueprintTransform(toWorld(BlockPos.ZERO, plan.restBounds(), placement), placement.rotation(), BlockPos.ZERO);
		List<Layout> layouts = new ArrayList<>(plan.parts().size() + 1);
		for (int index = 0; index <= plan.parts().size(); index++) {
			Layout layout = new Layout(plan, index, main);
			Result.Refused refusal = layout.build();
			if (refusal != null) {
				return refusal;
			}
			layouts.add(layout);
		}
		if (plan.overlapsAtRest()) {
			return refused(Reason.OVERLAPPING_PARTS, Component.translatable(KEY + "overlapping_parts"));
		}
		// Cases des têtes nues : toutes pour les zones protégées (une tête peut tomber dans un creux d'une boîte), celles hors des
		// boîtes pour le reste (les boîtes entières sont déjà sondées).
		List<BlockPos> allHeadCells = new ArrayList<>();
		List<BlockPos> headCells = new ArrayList<>();
		for (Layout layout : layouts) {
			for (int i = 0; i < layout.heads.size(); i++) {
				BlockPos cell = layout.min.offset(BlockPos.of(layout.heads.getLong(i)));
				allHeadCells.add(cell);
				if (layouts.stream().noneMatch(other -> other.box.isInside(cell))) {
					headCells.add(cell);
				}
			}
		}
		if (!request.trusted() && headCells.stream().anyMatch(cell -> !withinExtent(actor, new AABB(cell)))) {
			return tooFar();
		}

		// 7) Limite de vaisseaux du propriétaire (méta, exemption : règle de l'assemblage). Les têtes et leurs parties sont des sous-grilles.
		Component limit = ShipLimits.refusalFor(level.getServer(), request.owner(), ShipLimits.Reason.ASSEMBLE);
		if (limit != null) {
			return refused(Reason.SHIP_LIMIT, limit);
		}

		// 8) Monde : hauteur de construction et bordure (coins de la boîte, cases des têtes).
		if (outsideWorld(level, box.minX(), box.minY(), box.minZ()) || outsideWorld(level, box.maxX(), box.maxY(), box.maxZ())
			|| headCells.stream().anyMatch(cell -> outsideWorld(level, cell.getX(), cell.getY(), cell.getZ()))) {
			return refused(Reason.OUTSIDE_WORLD, Component.translatable(KEY + "outside_world"));
		}

		// 9) Espace : pas dans la marge de la Terre (Y global de la tranche).
		AABB envelope = boxAabb;
		for (BlockPos cell : headCells) {
			envelope = envelope.minmax(new AABB(cell));
		}
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		if (slice.isPresent()) {
			double offset = SpaceSlices.toGlobalY(slice.getAsInt(), 0.0);
			double distance = EarthMapping.distance(EarthLayouts.current(level.getServer()), envelope.getMinPosition().add(0.0, offset, 0.0),
				envelope.getMaxPosition().add(0.0, offset, 0.0));
			if (distance < EarthLayout.CLEARANCE_MARGIN - EarthMapping.CLEARANCE_TOLERANCE) {
				return refused(Reason.NEAR_EARTH, Component.translatable(KEY + "near_earth", (int) EarthLayout.CLEARANCE_MARGIN));
			}
		}

		// 10) Chunks prêts (jamais chargés ici) : boîte de chaque grille et cases des têtes.
		List<AABB> places = new ArrayList<>(layouts.size() + headCells.size());
		layouts.forEach(layout -> places.add(aabb(layout.box)));
		headCells.forEach(cell -> places.add(new AABB(cell)));
		if (places.stream().anyMatch(place -> !LevelOccupancyProbe.chunksReady(level, place))) {
			return refused(Reason.NOT_LOADED, Component.translatable(KEY + "not_loaded"));
		}

		// 11) Place entièrement libre : boîte entière de chaque grille (creux compris) puis cases des têtes hors des boîtes.
		LevelOccupancyProbe probe = new LevelOccupancyProbe(level);
		ServerPlayer witness = request.trusted() ? null : actor;
		for (AABB place : places) {
			Result.Refused blocked = occupied(level, probe, place, actor, witness);
			if (blocked != null) {
				return blocked;
			}
		}

		// 12) Zones protégées (point d'apparition, mods de protection) : chaque bloc et chaque case de tête, comme une vraie pose.
		if (actor != null) {
			BlockPos denied = deniedCell(level, actor, layouts, allHeadCells);
			if (denied != null) {
				return refused(Reason.PROTECTED_AREA, revealed(witness, denied)
					? Component.translatable(KEY + "protected_area", denied.toShortString())
					: Component.translatable(KEY + "protected_area_far"));
			}
		}
		return create(level, plan, placement, request, box, layouts);
	}

	/**
	 * Création, tous contrôles passés : vaisseau au propriétaire, nommé comme le plan, ajouté au niveau ; puis ses parties mobiles, parents
	 * d'abord, chacune reliée à sa base au repos ; puis les têtes nues des bases sans partie. Une partie qui ne peut pas naître (niveau qui
	 * refuse l'entité, articulation refusée, exception d'un autre mod) fait tout retirer : jamais de vaisseau à moitié imprimé. Une tête nue
	 * qui manque est seulement comptée.
	 */
	private static Result create(ServerLevel level, BlueprintData plan, Placement placement, Request request, BoundingBox box, List<Layout> layouts) {
		// Rang du plan : la grille principale, puis chaque partie ; puis les têtes nues.
		List<ShipEntity> created = new ArrayList<>(layouts.size());
		boolean complete = false;
		try {
			Layout main = layouts.getFirst();
			ShipEntity ship = ShipEntity.create(level, main.storage, main.min);
			created.add(ship);
			ship.setOwner(request.owner(), request.ownerName());
			String name = GpsNames.sanitize(plan.name());
			if (!name.isEmpty()) {
				ship.setCustomName(Component.literal(name));
			}
			if (!level.addFreshEntity(ship)) {
				SpaceCraft.LOGGER.warn("Impression du plan {} « {} » par {} : vaisseau refusé par le niveau {} en {}", plan.id(), plan.name(),
					request.ownerName(), level.dimension().identifier(), main.min.toShortString());
				return refused(Reason.FAILED, Component.translatable(KEY + "failed"));
			}
			for (int index = 1; index < layouts.size(); index++) {
				BlueprintPart part = plan.parts().get(index - 1);
				Layout layout = layouts.get(index);
				JointBaseBlockEntity base = JointBases.onShip(created.get(part.parent()), layouts.get(part.parent()).local(part.base()));
				JointHeads.Result result = base == null ? JointHeads.Result.FAILED
					: addHead(level, base, context -> JointHeads.spawnFree(base, context, layout.storage, layout.local(part.head())), created);
				if (result != JointHeads.Result.SPAWNED) {
					SpaceCraft.LOGGER.warn("Impression du plan {} « {} » par {} : partie mobile {} non créée ({}), tout est retiré", plan.id(),
						plan.name(), request.ownerName(), index, result);
					return refused(Reason.FAILED, Component.translatable(KEY + "part_failed"));
				}
			}
			List<ShipEntity> parts = List.copyOf(created.subList(1, created.size()));
			int heads = 0;
			int missing = 0;
			for (int index = 0; index < layouts.size(); index++) {
				if (layouts.get(index).heads.isEmpty()) {
					continue;
				}
				ShipBlockEntityHost host = created.get(index).blockEntityHost();
				if (host == null) {
					missing += layouts.get(index).heads.size();
					continue;
				}
				for (SEBlockEntity blockEntity : List.copyOf(host.blockEntities())) {
					if (blockEntity instanceof JointBaseBlockEntity base && !base.hasHead()) {
						if (addHead(level, base, context -> JointHeads.spawnFree(base, context), created) == JointHeads.Result.SPAWNED) {
							heads++;
						} else {
							missing++;
						}
					}
				}
			}
			SpaceCraft.LOGGER.info("Impression du plan {} « {} » ({}) par {} ({}) : vaisseau {} ({}), {} blocs, {} partie(s) mobile(s), {} {} .. {}, "
					+ "rotation {}, {} tête(s) nue(s) offerte(s), {} manquante(s)", plan.id(), plan.name(), request.origin(), request.ownerName(),
				request.owner(), ship.getId(), ship.getUUID(), plan.totalBlockCount(), parts.size(), level.dimension().identifier(),
				placement.min().toShortString(), new BlockPos(box.maxX(), box.maxY(), box.maxZ()).toShortString(),
				placement.rotation().asYawRotation() != null ? placement.rotation().asYawRotation().getSerializedName() : placement.rotation(), heads,
				missing);
			complete = true;
			return new Result.Printed(ship, parts, box, heads, missing);
		} finally {
			if (!complete) {
				created.reversed().forEach(ShipEntity::discard);
			}
		}
	}

	/** Donne sa tête à {@code base} par {@code spawn} ; le vaisseau de cette tête rejoint {@code created}. */
	private static JointHeads.Result addHead(ServerLevel level, JointBaseBlockEntity base, Function<GridContext, JointHeads.Result> spawn,
			List<ShipEntity> created) {
		GridContext context = base.gridContext();
		if (context == null) {
			return JointHeads.Result.FAILED;
		}
		base.updateFunctional(context);
		JointHeads.Result result = spawn.apply(context);
		if (result != JointHeads.Result.SPAWNED) {
			return result;
		}
		if (!(level.getEntity(JointHeads.headShip(base)) instanceof ShipEntity head)) {
			return JointHeads.Result.FAILED;
		}
		created.add(head);
		return result;
	}

	private static AABB aabb(BoundingBox box) {
		return new AABB(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1);
	}

	private static Result.Refused refused(Reason reason, Component message) {
		return new Result.Refused(reason, message);
	}

	/**
	 * La boîte est dans le niveau de l'acteur, son point le plus proche de lui (de ses pieds) à {@link #REACH} au plus et tout point
	 * à {@link #MAX_EXTENT} au plus : le vaisseau apparaît contre lui, sa taille bornée par {@link #MAX_BOX_VOLUME}, les réglages et
	 * cette seconde distance.
	 */
	private static boolean withinReach(ServerLevel level, @Nullable ServerPlayer actor, AABB box) {
		return actor != null && actor.level() == level && box.distanceToSqr(actor.position()) <= REACH * REACH && withinExtent(actor, box);
	}

	/** Tout point de {@code box} à {@link #MAX_EXTENT} au plus de l'acteur (de ses pieds) : son coin le plus éloigné. */
	private static boolean withinExtent(@Nullable ServerPlayer actor, AABB box) {
		if (actor == null) {
			return false;
		}
		Vec3 at = actor.position();
		double dx = Math.max(Math.abs(at.x - box.minX), Math.abs(at.x - box.maxX));
		double dy = Math.max(Math.abs(at.y - box.minY), Math.abs(at.y - box.maxY));
		double dz = Math.max(Math.abs(at.z - box.minZ), Math.abs(at.z - box.maxZ));
		return dx * dx + dy * dy + dz * dz <= MAX_EXTENT * MAX_EXTENT;
	}

	private static Result.Refused tooFar() {
		return refused(Reason.TOO_FAR, Component.translatable(KEY + "too_far", (int) REACH, (int) MAX_EXTENT));
	}

	private static boolean outsideWorld(ServerLevel level, int x, int y, int z) {
		WorldBorder border = level.getWorldBorder();
		return level.isOutsideBuildHeight(y) || !border.isWithinBounds(new BlockPos(x, y, z));
	}

	/**
	 * Refus si la boîte n'est pas libre (règle de {@link LevelOccupancyProbe#test}), null si elle est libre. Le demandeur
	 * ({@code actor}) lui-même dans la boîte : « vous êtes dans la zone d'impression ». Sinon, pour un demandeur ordinaire
	 * ({@code witness} non nul ; null : demandeur de confiance), pas de radar : « place occupée », sans dire si c'est un vaisseau, une
	 * entité (un joueur caché n'est jamais révélé) ou un bloc, ni où. À un demandeur de confiance, ce qui bloque : un vaisseau, sinon
	 * une entité nommée, sinon la position du premier bloc. Le diagnostic ne coûte que sur ce chemin de refus.
	 */
	private static Result.@Nullable Refused occupied(ServerLevel level, LevelOccupancyProbe probe, AABB box, @Nullable ServerPlayer actor,
		@Nullable ServerPlayer witness) {
		OccupancyProbe.Occupancy occupancy = probe.test(box);
		if (occupancy == OccupancyProbe.Occupancy.FREE) {
			return null;
		}
		if (occupancy == OccupancyProbe.Occupancy.NOT_READY) {
			return refused(Reason.NOT_LOADED, Component.translatable(KEY + "not_loaded"));
		}
		if (actor != null && actor.level() == level && LevelOccupancyProbe.blocksArrival(actor) && actor.getBoundingBox().intersects(box)) {
			return refused(Reason.BLOCKED_ENTITY, Component.translatable(KEY + "self_in_box"));
		}
		for (ShipEntity ship : ShipManager.get(level).intersecting(box)) {
			if (!ship.isRemoved()) {
				return refused(Reason.BLOCKED_SHIP, Component.translatable(witness == null ? KEY + "blocked_ship" : KEY + "occupied"));
			}
		}
		List<Entity> entities = level.getEntities((Entity) null, box, LevelOccupancyProbe::blocksArrival);
		if (!entities.isEmpty()) {
			return refused(Reason.BLOCKED_ENTITY, witness == null
				? Component.translatable(KEY + "blocked_entity_named", entities.getFirst().getDisplayName())
				: Component.translatable(KEY + "occupied"));
		}
		if (witness != null) {
			return refused(Reason.BLOCKED_BLOCK, Component.translatable(KEY + "occupied"));
		}
		BlockPos block = probe.firstOccupiedBlock(box);
		BlockPos shown = block != null ? block : BlockPos.containing(box.minX, box.minY, box.minZ);
		return refused(Reason.BLOCKED_BLOCK, Component.translatable(KEY + "blocked_block", shown.toShortString()));
	}

	/**
	 * La position de la case peut-elle être dite ? Toujours à un demandeur de confiance ({@code witness} null) ; à un demandeur
	 * ordinaire, seulement si le centre de la case est à {@link #REVEAL_DISTANCE} au plus de lui (pas de radar).
	 */
	private static boolean revealed(@Nullable ServerPlayer witness, BlockPos cell) {
		return witness == null || Vec3.atCenterOf(cell).distanceToSqr(witness.position()) <= REVEAL_DISTANCE * REVEAL_DISTANCE;
	}

	/**
	 * Première case (bloc du vaisseau et de ses parties, ou case de tête, même dans un creux de la boîte) que l'acteur ne peut pas modifier, ou
	 * null : chacune est jugée comme une vraie pose ({@link ShipProtection#firstDeniedPlacement}).
	 */
	private static @Nullable BlockPos deniedCell(ServerLevel level, ServerPlayer actor, List<Layout> layouts, List<BlockPos> headCells) {
		List<BlockPos> cells = new ArrayList<>();
		for (Layout layout : layouts) {
			layout.storage.forEachBlock((x, y, z, state) -> cells.add(layout.min.offset(x, y, z)));
		}
		cells.addAll(headCells);
		return ShipProtection.firstDeniedPlacement(actor, level, cells);
	}

	/** Contenu d'un vaisseau à imprimer, une grille du plan, construit case par case (sans toucher au monde). */
	private static final class Layout {
		final ShipBlockStorage storage = new ShipBlockStorage();
		/** Cases (dans le vaisseau) des têtes nues à donner : celles des bases qui ne portent aucune partie du plan. */
		final LongArrayList heads = new LongArrayList();
		/** Boîte monde de cette grille au repos, et son coin minimal, origine du vaisseau. */
		final BoundingBox box;
		final BlockPos min;
		private final BlueprintData plan;
		private final int index;
		/** Case de la grille du plan → monde. */
		private final BlueprintTransform placed;
		/** État tourné et complété de chaque état du plan, ou le motif du refus (par identité : états partagés). */
		private final Map<BlockState, Object> verdicts = new IdentityHashMap<>();
		private final LongOpenHashSet planSecondaries = new LongOpenHashSet();
		private final LongArrayList multiMains = new LongArrayList();
		private Result.@Nullable Refused refusal;

		/** Grille {@code index} du plan ; {@code main} place la grille principale dans le monde. */
		Layout(BlueprintData plan, int index, BlueprintTransform main) {
			this.plan = plan;
			this.index = index;
			this.placed = plan.atRest(index, main);
			this.box = placed.toGrid(plan.grid(index).bounds());
			this.min = new BlockPos(box.minX(), box.minY(), box.minZ());
		}

		/** Case du vaisseau de la case {@code cell} de la grille du plan. */
		BlockPos local(BlockPos cell) {
			return placed.toGrid(cell).subtract(min);
		}

		Result.@Nullable Refused build() {
			PlanGrid grid = plan.grid(index);
			Set<BlockPos> carrying = new HashSet<>();
			for (BlueprintPart part : plan.parts()) {
				if (part.parent() == index) {
					carrying.add(part.base());
				}
			}
			grid.forEachBlock((x, y, z, state) -> {
				if (refusal != null) {
					return;
				}
				BlockPos local = placed.toGrid(x, y, z).subtract(min);
				Object verdict = verdicts.computeIfAbsent(state, original -> verdict(plan, original, placed.rotation()));
				if (verdict instanceof Reason reason) {
					refusal = refusal(reason, state, min.offset(local));
					return;
				}
				BlockState turned = (BlockState) verdict;
				storage.setBlockState(local, turned);
				storage.setPaint(local, grid.getPaint(x, y, z));
				if (MultiCellBlock.isSecondary(turned)) {
					planSecondaries.add(local.asLong());
				} else if (turned.getBlock() instanceof MultiCellBlock) {
					multiMains.add(local.asLong());
				}
				if (turned.getBlock() instanceof JointBase && !MultiCellBlock.isSecondary(turned) && !carrying.contains(new BlockPos(x, y, z))) {
					heads.add(local.relative(SEBlock.facing(turned)).asLong());
				}
			});
			if (refusal != null) {
				return refusal;
			}
			// Cases secondaires recalculées depuis la case principale tournée ; chacune doit retomber sur une case secondaire du plan.
			for (int i = 0; i < multiMains.size(); i++) {
				BlockPos main = BlockPos.of(multiMains.getLong(i));
				BlockState mainState = storage.getBlockState(main);
				for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(mainState, main)) {
					if (!planSecondaries.remove(cell.pos().asLong()) || storage.getBlockState(cell.pos()).getBlock() != mainState.getBlock()) {
						return refusal(Reason.UNROTATABLE, mainState, min.offset(main));
					}
					storage.setBlockState(cell.pos(), complete(cell.state()));
				}
			}
			// Case secondaire sans case principale (plan forgé) : bloc cassé, refusé.
			if (!planSecondaries.isEmpty()) {
				BlockPos orphan = BlockPos.of(planSecondaries.iterator().nextLong());
				return refusal(Reason.BROKEN, storage.getBlockState(orphan), min.offset(orphan));
			}
			// D'un seul tenant (6 voisins, têtes et parties mobiles à part : sous-grilles) : une scission en ferait plusieurs vaisseaux.
			if (!storage.isEmpty()) {
				long[] first = {Long.MIN_VALUE};
				storage.forEachBlock((x, y, z, state) -> {
					if (first[0] == Long.MIN_VALUE) {
						first[0] = BlockPos.asLong(x, y, z);
					}
				});
				ShipConnectivity.Cells cells = pos -> !storage.getBlockState(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos)).isAir();
				int reached = ShipConnectivity.components(cells, LongIterators.singleton(first[0])).getFirst().size();
				if (reached != storage.blockCount()) {
					return new Result.Refused(Reason.NOT_CONNECTED, Component.translatable(KEY + (index == 0 ? "not_connected" : "not_connected_part"),
						storage.blockCount() - reached));
				}
			}
			return null;
		}

		/** État tourné et complété, ou le motif du refus. */
		private static Object verdict(BlueprintData plan, BlockState state, AxisRotation rotation) {
			BlockState turned = plan.rotateState(state, rotation);
			if (turned == null) {
				return Reason.UNROTATABLE;
			}
			turned = complete(turned);
			if (!ShipAssembler.isEmbeddable(turned, EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
				return Reason.NOT_EMBEDDABLE;
			}
			if (!MultiCellBlock.isSecondary(turned) && turned.hasProperty(SEBlock.FACING)) {
				ConstructionDefinition def = ConstructionDefinitions.get(turned);
				if (def != null && !def.allowedFacings().contains(turned.getValue(SEBlock.FACING))) {
					return Reason.UNROTATABLE;
				}
			}
			return turned;
		}

		private static Result.Refused refusal(Reason reason, BlockState state, BlockPos world) {
			Component block = state.getBlock().getName();
			String key = switch (reason) {
				case NOT_EMBEDDABLE -> "not_embeddable";
				case BROKEN -> "broken";
				default -> "unrotatable";
			};
			return new Result.Refused(reason, Component.translatable(KEY + key, block, world.toShortString()));
		}
	}

	/** Palier complet, sans fluide (un plan forgé ne donne jamais de bloc noyé). */
	private static BlockState complete(BlockState state) {
		BlockState dry = ShipAssembler.withoutFluid(state);
		return dry.hasProperty(BuildStage.PROPERTY) ? dry.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE) : dry;
	}
}
