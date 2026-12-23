package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBaseBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipConnectivity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.joint.JointHeads;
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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Impression d'un plan (P9_DESIGN §9.10) : le vaisseau du plan apparaît d'un coup, dans le tick, sans toucher au monde. Les blocs
 * sont écrits dans un {@link ShipBlockStorage} neuf (états seuls : intégrité pleine, palier complet, aucun état de construction ni
 * contenu de block entity, donc inventaires, batteries et réservoirs vides), le vaisseau est créé par {@link ShipEntity#create} puis
 * ajouté au niveau ; les têtes d'articulation des bases sont offertes ({@link JointHeads#spawnFree}). Rien n'est modifié avant la
 * création : un refus n'a jamais rien à défaire.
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
 * <p>Repères : un plan a sa boîte en (0, 0, 0) ; la case de plan {@code p} va en {@code min + R·p − min(R·boîte)} dans le monde, et en
 * {@code R·p − min(R·boîte)} dans le vaisseau, dont l'origine est {@code min} (coin minimal de la boîte monde). Dans une tranche de
 * l'espace, tout est en Y local ; le Y global ne sert qu'aux abords de la Terre.
 */
public final class BlueprintPrinter {
	/** Cases libres entre les pieds du joueur et la face proche du vaisseau, par défaut. */
	public static final int DEFAULT_GAP = 2;
	/**
	 * Volume maximal de la boîte du plan (64³ cases) : la sonde de place parcourt toute la boîte. Laisse passer un plan compact au
	 * plafond des plans ({@link BlueprintSettings#MAX_BLOCKS_CEILING} blocs) et une coque creuse d'une cinquantaine de blocs de côté.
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

	/** Coin minimal de la boîte monde du vaisseau et rotation du plan (lacet seul pour la commande). */
	public record Placement(BlockPos min, AxisRotation rotation) {
		/** Boîte posée sur la case d'appui {@code support} : couche du bas en {@code support.y + 1}, centrée en x et z. */
		public static Placement above(BlockPos support, BoundingBox plan, AxisRotation rotation) {
			return new Placement(minAbove(support, rotatedSize(plan, rotation)), rotation);
		}

		public static Placement above(BlockPos support, BlueprintData plan, AxisRotation rotation) {
			return above(support, plan.bounds(), rotation);
		}

		/** Boîte devant les pieds {@code feet}, vers {@code facing} (horizontale), à {@code gap} cases libres, centrée sur le côté. */
		public static Placement inFront(BlockPos feet, Direction facing, BoundingBox plan, AxisRotation rotation, int gap) {
			return new Placement(minInFront(feet, facing, rotatedSize(plan, rotation), gap), rotation);
		}

		public static Placement inFront(BlockPos feet, Direction facing, BlueprintData plan, AxisRotation rotation, int gap) {
			return inFront(feet, facing, plan.bounds(), rotation, gap);
		}
	}

	/** Motif d'un refus. */
	public enum Reason {
		UNUSABLE, TOO_LARGE, TOO_SPREAD, TOO_FAR, UNROTATABLE, NOT_EMBEDDABLE, BROKEN, NOT_CONNECTED, SHIP_LIMIT, OUTSIDE_WORLD, NEAR_EARTH,
		NOT_LOADED, BLOCKED_SHIP, BLOCKED_ENTITY, BLOCKED_BLOCK, PROTECTED_AREA, FAILED
	}

	/** Issue d'une impression. */
	public sealed interface Result permits Result.Printed, Result.Refused {
		/** Vaisseau créé, boîte monde occupée, têtes d'articulation créées et manquantes (case prise, limite d'articulations). */
		record Printed(ShipEntity ship, BoundingBox box, int heads, int headsMissing) implements Result {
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
		return placement.min().offset(toLocal(cell.getX(), cell.getY(), cell.getZ(), rotatedBox(plan, placement.rotation()), placement.rotation()));
	}

	/** Boîte monde (bornes comprises) du plan imprimé selon {@code placement}. */
	public static BoundingBox worldBox(BoundingBox plan, Placement placement) {
		Vec3i size = rotatedSize(plan, placement.rotation());
		BlockPos min = placement.min();
		return new BoundingBox(min.getX(), min.getY(), min.getZ(), min.getX() + size.getX() - 1, min.getY() + size.getY() - 1,
			min.getZ() + size.getZ() - 1);
	}

	/** Position dans le vaisseau de la case de plan (x, y, z) : {@code R·p − min(R·boîte)}. */
	private static BlockPos toLocal(int x, int y, int z, BoundingBox rotated, AxisRotation rotation) {
		BlockPos turned = rotation.apply(x, y, z);
		return new BlockPos(turned.getX() - rotated.minX(), turned.getY() - rotated.minY(), turned.getZ() - rotated.minZ());
	}

	// --- Impression ------------------------------------------------------------------------------------------------

	/** Imprime {@code plan} dans {@code level} selon {@code placement} (voir la classe). Fil du serveur. */
	public static Result print(ServerLevel level, BlueprintData plan, Placement placement, Request request) {
		// 1, 2) Réglages du moment : plan utilisable, vaisseau pas trop grand (la limite d'assemblage ne s'applique pas).
		if (!BlueprintResolver.usable(plan)) {
			return refused(Reason.UNUSABLE, Component.translatable(KEY + "unusable", plan.blockCount(), plan.sectionCount(),
				BlueprintSettings.MAX_BLOCKS.get(), BlueprintSettings.MAX_SECTIONS.get()));
		}
		if (!ShipSettings.fitsShipLimit(plan.blockCount())) {
			return refused(Reason.TOO_LARGE, Component.translatable(KEY + "too_large", plan.blockCount(), ShipSettings.MAX_BLOCKS.get()));
		}
		// 3) Boîte bornée : la sonde de place parcourt toute la boîte (pire cas : de l'eau partout, aucune section sautée).
		long volume = BlueprintTransform.volume(plan.bounds());
		if (volume > MAX_BOX_VOLUME) {
			return refused(Reason.TOO_SPREAD, Component.translatable(KEY + "too_spread", volume, MAX_BOX_VOLUME));
		}
		BoundingBox box = worldBox(plan.bounds(), placement);
		BlockPos min = placement.min();
		ServerPlayer actor = request.actor();
		// 4) Demandeur ordinaire : boîte dans son niveau, son point le plus proche à sa portée, son point le plus loin à MAX_EXTENT au
		// plus (pas d'impression à distance, même par le bout d'une perche).
		AABB boxAabb = new AABB(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1);
		if (!request.trusted() && !withinReach(level, actor, boxAabb)) {
			return tooFar();
		}

		// 5, 6) Cases : états tournés, complets, sans fluide, embarquables, faces permises ; blocs de plusieurs cases recalculés ;
		// plan d'un seul tenant.
		Layout layout = new Layout();
		Result.Refused refusal = layout.build(plan, placement.rotation(), min);
		if (refusal != null) {
			return refusal;
		}
		// Cases des têtes : toutes pour les zones protégées (une tête peut tomber dans un creux de la boîte), celles hors de la
		// boîte pour le reste (la boîte entière est déjà sondée).
		List<BlockPos> allHeadCells = new ArrayList<>();
		List<BlockPos> headCells = new ArrayList<>();
		for (int i = 0; i < layout.heads.size(); i++) {
			BlockPos cell = min.offset(BlockPos.of(layout.heads.getLong(i)));
			allHeadCells.add(cell);
			if (!box.isInside(cell)) {
				headCells.add(cell);
			}
		}
		if (!request.trusted() && headCells.stream().anyMatch(cell -> !withinExtent(actor, new AABB(cell)))) {
			return tooFar();
		}

		// 7) Limite de vaisseaux du propriétaire (méta, exemption : règle de l'assemblage). Les têtes sont des sous-grilles.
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

		// 10) Chunks prêts (jamais chargés ici) : boîte et cases des têtes.
		if (!LevelOccupancyProbe.chunksReady(level, boxAabb) || headCells.stream().anyMatch(cell -> !LevelOccupancyProbe.chunksReady(level, new AABB(cell)))) {
			return refused(Reason.NOT_LOADED, Component.translatable(KEY + "not_loaded"));
		}

		// 11) Place entièrement libre : boîte entière (creux compris) puis cases des têtes hors de la boîte.
		LevelOccupancyProbe probe = new LevelOccupancyProbe(level);
		ServerPlayer witness = request.trusted() ? null : actor;
		Result.Refused blocked = occupied(level, probe, boxAabb, actor, witness);
		for (int i = 0; blocked == null && i < headCells.size(); i++) {
			blocked = occupied(level, probe, new AABB(headCells.get(i)), actor, witness);
		}
		if (blocked != null) {
			return blocked;
		}

		// 12) Zones protégées (point d'apparition, mods de protection) : chaque bloc et chaque case de tête, comme une vraie pose.
		if (actor != null) {
			BlockPos denied = deniedCell(level, actor, layout.storage, min, allHeadCells);
			if (denied != null) {
				return refused(Reason.PROTECTED_AREA, revealed(witness, denied)
					? Component.translatable(KEY + "protected_area", denied.toShortString())
					: Component.translatable(KEY + "protected_area_far"));
			}
		}

		// Création : vaisseau au propriétaire, nommé comme le plan, ajouté au niveau ; puis têtes offertes.
		ShipEntity ship = ShipEntity.create(level, layout.storage, min);
		ship.setOwner(request.owner(), request.ownerName());
		String name = GpsNames.sanitize(plan.name());
		if (!name.isEmpty()) {
			ship.setCustomName(Component.literal(name));
		}
		if (!level.addFreshEntity(ship)) {
			SpaceCraft.LOGGER.warn("Impression du plan {} « {} » par {} : vaisseau refusé par le niveau {} en {}", plan.id(), plan.name(),
				request.ownerName(), level.dimension().identifier(), min.toShortString());
			return refused(Reason.FAILED, Component.translatable(KEY + "failed"));
		}
		int heads = 0;
		int missing = 0;
		if (!layout.heads.isEmpty()) {
			ShipBlockEntityHost host = ship.blockEntityHost();
			List<SEBlockEntity> blockEntities = host == null ? List.of() : List.copyOf(host.blockEntities());
			for (SEBlockEntity blockEntity : blockEntities) {
				if (blockEntity instanceof JointBaseBlockEntity base && !base.hasHead()) {
					base.updateFunctional(host.context());
					JointHeads.Result result = JointHeads.spawnFree(base, host.context());
					if (result == JointHeads.Result.SPAWNED || result == JointHeads.Result.ATTACHED) {
						heads++;
					} else {
						missing++;
					}
				}
			}
			if (host == null) {
				missing = layout.heads.size();
			}
		}
		SpaceCraft.LOGGER.info("Impression du plan {} « {} » ({}) par {} ({}) : vaisseau {} ({}), {} blocs, {} {} .. {}, rotation {}, "
				+ "{} tête(s) offerte(s), {} manquante(s)", plan.id(), plan.name(), request.origin(), request.ownerName(), request.owner(),
			ship.getId(), ship.getUUID(), plan.blockCount(), level.dimension().identifier(), min.toShortString(),
			new BlockPos(box.maxX(), box.maxY(), box.maxZ()).toShortString(), placement.rotation().asYawRotation() != null
				? placement.rotation().asYawRotation().getSerializedName() : placement.rotation(), heads, missing);
		return new Result.Printed(ship, box, heads, missing);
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
	 * Première case (bloc du vaisseau ou case de tête, même dans un creux de la boîte) que l'acteur ne peut pas modifier, ou null.
	 * Comme une vraie pose : casse de ce qui est là et clic droit avec un bloc de blindage léger en main (pas le plan : un mod de
	 * protection juge une pose de bloc), tous deux marqués comme simulés ({@link ShipProtection#simulating}). La main est rendue
	 * telle quelle (même objet), quoi qu'il arrive, et son emplacement renvoyé au client (un écouteur a pu le synchroniser entre-temps).
	 *
	 * <p>Effet de bord possible : un mod d'aide à la pose qui agit dans {@code UseBlockCallback} (au lieu de seulement juger) sans
	 * ignorer les appels simulés voit ce bloc de blindage en main et peut s'en servir ; l'objet prêté est jeté au retour, le monde
	 * reste à la charge de ce mod.
	 */
	private static @Nullable BlockPos deniedCell(ServerLevel level, ServerPlayer actor, ShipBlockStorage storage, BlockPos min, List<BlockPos> headCells) {
		ItemStack held = actor.getItemInHand(InteractionHand.MAIN_HAND);
		actor.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK));
		try {
			BlockPos[] denied = {null};
			BlockPos.MutableBlockPos world = new BlockPos.MutableBlockPos();
			storage.forEachBlock((x, y, z, state) -> {
				if (denied[0] == null && !mayModify(level, actor, world.set(min.getX() + x, min.getY() + y, min.getZ() + z))) {
					denied[0] = world.immutable();
				}
			});
			if (denied[0] != null) {
				return denied[0];
			}
			for (BlockPos cell : headCells) {
				if (!mayModify(level, actor, cell)) {
					return cell;
				}
			}
			return null;
		} finally {
			actor.setItemInHand(InteractionHand.MAIN_HAND, held);
			if (actor.connection != null) {
				actor.connection.send(actor.getInventory().createInventoryUpdatePacket(actor.getInventory().getSelectedSlot()));
			}
		}
	}

	private static boolean mayModify(ServerLevel level, ServerPlayer actor, BlockPos pos) {
		BlockPos cell = pos.immutable();
		if (!level.mayInteract(actor, cell)) {
			return false;
		}
		BlockEntity blockEntity = level.getBlockEntity(cell);
		return ShipProtection.allowBreakSimulated(actor, level, cell, level.getBlockState(cell), blockEntity)
			&& ShipProtection.allowUseAt(actor, level, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(cell), Direction.UP, cell, false));
	}

	/** Contenu du vaisseau à imprimer, construit case par case depuis le plan (sans toucher au monde). */
	private static final class Layout {
		final ShipBlockStorage storage = new ShipBlockStorage();
		/** Cases (dans le vaisseau) des têtes des bases d'articulation. */
		final LongArrayList heads = new LongArrayList();
		/** État tourné et complété de chaque état du plan, ou le motif du refus (par identité : états partagés). */
		private final Map<BlockState, Object> verdicts = new IdentityHashMap<>();
		private final LongOpenHashSet planSecondaries = new LongOpenHashSet();
		private final LongArrayList multiMains = new LongArrayList();
		private Result.@Nullable Refused refusal;

		Result.@Nullable Refused build(BlueprintData plan, AxisRotation rotation, BlockPos min) {
			BoundingBox rotated = rotatedBox(plan.bounds(), rotation);
			plan.forEachBlock((x, y, z, state) -> {
				if (refusal != null) {
					return;
				}
				BlockPos local = toLocal(x, y, z, rotated, rotation);
				Object verdict = verdicts.computeIfAbsent(state, original -> verdict(plan, original, rotation));
				if (verdict instanceof Reason reason) {
					refusal = refusal(reason, state, min.offset(local));
					return;
				}
				BlockState turned = (BlockState) verdict;
				storage.setBlockState(local, turned);
				storage.setPaint(local, plan.getPaint(x, y, z));
				if (MultiCellBlock.isSecondary(turned)) {
					planSecondaries.add(local.asLong());
				} else if (turned.getBlock() instanceof MultiCellBlock) {
					multiMains.add(local.asLong());
				}
				if (turned.getBlock() instanceof JointBaseBlock) {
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
			// D'un seul tenant (6 voisins, têtes à part : sous-grilles d'un bloc) : une scission en ferait plusieurs vaisseaux.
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
					return new Result.Refused(Reason.NOT_CONNECTED, Component.translatable(KEY + "not_connected", storage.blockCount() - reached));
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
