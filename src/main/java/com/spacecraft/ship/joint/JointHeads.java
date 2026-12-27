package com.spacecraft.ship.joint;

import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.limit.SingleBlockGrids;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Têtes d'articulation (P9_DESIGN §5.3) : apparition payée, rattachement d'une tête libre alignée, détachement.
 *
 * <p><b>Apparition</b> (D6 : jamais gratuite) : la case {@code H = B + f} doit être libre (monde : air ou remplaçable, sans
 * créature ; à bord : air dans le stockage de la base ; dans les deux cas, aucun bloc d'un autre vaisseau), puis la première
 * unité de la liste de la tête est prélevée sur le réseau de convoyeurs de la base (automatique) ou dans l'inventaire du
 * joueur (action « ajouter la tête » ; créatif : tête complète, rien n'est pris). Nouveau vaisseau d'un bloc (squelette),
 * posé à {@code pose_base ∘ T(0)} avec la vitesse du point, même propriétaire que la base ; liens {@code JOINT} des deux
 * côtés ; le groupe se forme en phase d'amarrage.
 *
 * <p><b>Rattachement</b> : une tête libre de même nature dont la face arrière est opposée à la face avant de la base (à
 * {@link JointSettings#attachAngleDeg} près), à {@link JointSettings#attachDistance} de l'axe (piston : écart transverse, et
 * extension dans la course), vitesse relative ≤ 0,5 m/s. Une tête de charnière est aussi reconnue pliée, sur
 * toute la course de la charnière : c'est l'écart à son plan de rotation qui compte, au même angle près. Le côté de la tête est
 * recalé (rotation la plus courte qui aligne sa face avant sur celle de la base, tournée de θ pour une charnière ; translation sur
 * l'axe), sans arrondir le roulis de la tête ; la valeur articulaire est gardée (piston : son extension ; charnière : son angle).
 * Droits (revue finale, B2) : l'auteur — joueur de l'écran ou de l'action « ajouter la tête », faux joueur du
 * propriétaire de la base pour le rattachement automatique et l'action {@code attach} (dont l'auteur a déjà le droit de
 * commander la base) — doit pouvoir modifier chaque membre du groupe de la tête ; une tête d'autrui n'est jamais capturée
 * ({@link Result#DENIED}). Boucle (2026-12-02) : une tête libre déjà reliée à la grille de la base n'est pas rattachée
 * ({@link Result#LOOP}) : par un lien de tout genre, directement ou par un tiers (par exemple son connecteur verrouillé sur
 * le vaisseau de la base pendant qu'elle était détachée), ou parce que les deux côtés sont fixes (monde ou station ancrée).
 * L'articulation fermerait une boucle et resterait en conflit, immobile. Aucune autre tête n'est alors créée à sa place.
 *
 * <p><b>Limite</b> ({@link JointSettings#maxJointsPerCluster}) : une apparition ou un rattachement qui porterait le groupe
 * au-delà de ce nombre d'articulations est refusé ({@link Result#LIMIT}) ; le groupe est compté sur les liens des vaisseaux
 * (de proche en proche par les {@code DockLink}), pas sur le groupe formé, pour qu'un ajout du même tick soit vu. Un
 * amarrage par connecteur de deux groupes déjà formés n'est pas refusé (rien n'est rompu).
 *
 * <p><b>Limite de vaisseaux par joueur</b> ({@link ShipLimits}, 2026-12-09, règle « un groupe = une grille ») : une tête et tout ce
 * qu'elle porte font partie du vaisseau ou de la base posée dans le monde (depuis le 2026-12-23) qui la porte, et ne comptent pas.
 * Est donc refusé au propriétaire à sa limite ({@link ShipLimits#refusalFor}) le détachement volontaire d'une tête ({@link
 * #detachRefusal} : écran, action logique). Assembler ou désassembler la construction garde ses têtes liées ({@link JointConversion}) :
 * elle compte toujours pour un ({@link #disassembleRefusal}). Une grille d'un seul bloc ne compte pas tant qu'elle ne porte rien ({@link SingleBlockGrids}) : lui donner
 * sa première tête, ou en rattacher une qui ne comptait pas, est contrôlé comme un deuxième bloc, avant tout prélèvement ({@link
 * Result#SHIP_LIMIT}, joueur ou automatique). Jamais : une tête sur une autre grille, un détachement involontaire (base cassée,
 * meulée, détruite : la tête compte ensuite, comme un morceau de scission), ni un désassemblage par commande d'opérateur.
 */
public final class JointHeads {
	/** Têtes créées ou rattachées : journaux qu'une minuterie peut déclencher en boucle, limités (audit du 2026-12-05, 5.M2). */
	private static final LogThrottle SPAWN_LOG = LogThrottle.flood();
	private static final LogThrottle ATTACH_LOG = LogThrottle.flood();

	/** Vitesse relative maximale (m/s) pour rattacher une tête libre. */
	static final double ATTACH_MAX_SPEED = 0.5;

	private JointHeads() {
	}

	/**
	 * Vaisseaux cités au plus en parcourant un groupe de liens (articulations comptées, boucle d'un rattachement ; borne de
	 * sécurité).
	 */
	static final int MAX_COUNTED_SHIPS = 256;

	/**
	 * Résultat d'une demande ({@code LIMIT} : le groupe a déjà {@link JointSettings#maxJointsPerCluster} articulations ;
	 * {@code LOOP} : une tête alignée est déjà reliée à la grille de la base, voir {@link #attachAlignedResult} ;
	 * {@code SHIP_LIMIT} : base seule de sa grille, et propriétaire à sa limite de vaisseaux, voir {@link #headRefusal} ;
	 * {@code FOREIGN_HEAD} : place prise, et la tête alignée ne se rattache pas : à un autre joueur, ou base prise en remorque).
	 */
	public enum Result {
		SPAWNED, ATTACHED, ALREADY, MISSING_ITEM, OBSTRUCTED, NOT_FUNCTIONAL, DENIED, FAILED, LIMIT, LOOP, SHIP_LIMIT, FOREIGN_HEAD
	}

	/**
	 * Tick de la base sans tête : rattacher une tête libre alignée (au nom du propriétaire de la base, faux joueur
	 * {@link GridAgent} : jamais celle d'autrui, revue finale B2), sinon en créer une payée par le réseau de la base (même
	 * propriétaire que la base). Tête alignée refusée pour la limite ou pour une boucle : aucune autre n'est créée.
	 */
	public static Result autoHead(JointBaseBlockEntity base, GridContext context) {
		Result attached = attachAlignedResult(base, context);
		if (refusesSpawn(attached)) {
			return attached;
		}
		return spawn(base, context, null);
	}

	/**
	 * Le rattachement a abouti, ou une tête alignée a été écartée pour la limite ({@code LIMIT}) ou pour une boucle
	 * ({@code LOOP}), ou refusée par la limite de vaisseaux ({@code SHIP_LIMIT}) : pas de nouvelle tête à sa place.
	 */
	private static boolean refusesSpawn(Result attached) {
		return attached == Result.ATTACHED || attached == Result.LIMIT || attached == Result.LOOP || attached == Result.SHIP_LIMIT;
	}

	/** Demande d'un joueur : rattacher une tête libre alignée, sinon en ajouter une payée par son inventaire. */
	public static Result attachOrAdd(JointBaseBlockEntity base, @Nullable GridContext context, ServerPlayer player) {
		if (context == null) {
			return Result.FAILED;
		}
		if (base.hasHead()) {
			return Result.ALREADY;
		}
		if (!mayOperate(player, context)) {
			if (context.ship().orElse(null) instanceof ShipEntity ship) {
				player.sendOverlayMessage(ShipOwnership.deniedMessage(ship));
			}
			return Result.DENIED;
		}
		Result result = attachOrSpawn(base, context, player, new PlayerComponentSource(player));
		Component refusal = refusalMessage(result, base, context);
		if (refusal != null) {
			player.sendOverlayMessage(refusal);
		}
		return result;
	}

	/**
	 * Tête demandée par une soudeuse sur la case que prévoit un plan (P9_DESIGN §9.12), sans message : rattacher une tête libre alignée au nom de
	 * {@code agent}, sinon en ajouter une dont la première unité vient de {@code source} (inventaire du joueur, réseau de la soudeuse). L'appelant
	 * a déjà vérifié que {@code agent} peut agir sur la base et sur la projection. Une base qui vient de recevoir sa tête répond {@link
	 * Result#ALREADY} : deux demandes du même tick n'en font et n'en paient qu'une.
	 */
	public static Result weldHead(JointBaseBlockEntity base, @Nullable GridContext context, ServerPlayer agent, ComponentSource source) {
		return context == null ? Result.FAILED : base.hasHead() ? Result.ALREADY : attachOrSpawn(base, context, agent, source);
	}

	private static Result attachOrSpawn(JointBaseBlockEntity base, GridContext context, ServerPlayer agent, ComponentSource source) {
		Result attached = attachAlignedResult(base, context, agent);
		if (refusesSpawn(attached)) {
			return attached;
		}
		Result spawned = spawn(base, context, source, false, "par " + agent.getScoreboardName());
		return attached == Result.DENIED && spawned == Result.OBSTRUCTED ? Result.FOREIGN_HEAD : spawned;
	}

	/** Ce qu'il faut dire au joueur dont la demande de tête a donné {@code result} ; null : rien à dire. */
	public static @Nullable Component refusalMessage(Result result, JointBaseBlockEntity base, GridContext context) {
		return switch (result) {
			case LIMIT -> Component.translatable("message.spacecraft.joint.limit", JointSettings.maxJointsPerCluster);
			case LOOP -> Component.translatable("message.spacecraft.joint.head_looped");
			case MISSING_ITEM -> {
				ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.jointHead(base.kind()));
				yield Component.translatable("message.spacecraft.joint.head_missing", def == null ? Component.empty() : new ItemStack(def.unit(0)).getHoverName());
			}
			case OBSTRUCTED -> Component.translatable("message.spacecraft.joint.head_obstructed");
			case NOT_FUNCTIONAL -> Component.translatable("message.spacecraft.joint.head_base_damaged");
			case SHIP_LIMIT -> context.level() instanceof ServerLevel level ? headRefusal(level, context, base) : null;
			case FOREIGN_HEAD -> Component.translatable("message.spacecraft.joint.head_foreign");
			case FAILED -> Component.translatable("message.spacecraft.joint.head_failed");
			default -> null;
		};
	}

	// --- Apparition ---------------------------------------------------------------------------------------------

	/** Crée une tête payée (voir la classe) ; {@code payer} null : réseau de convoyeurs de la base. */
	public static Result spawn(JointBaseBlockEntity base, @Nullable GridContext context, @Nullable ServerPlayer payer) {
		return spawn(base, context, payer, false);
	}

	/**
	 * Crée une tête offerte : complète d'emblée, rien n'est prélevé (ni joueur, ni réseau) ni remboursé. Mêmes refus que
	 * {@link #spawn(JointBaseBlockEntity, GridContext, ServerPlayer)} (case prise, base non fonctionnelle, limite d'articulations,
	 * limite de vaisseaux d'une base seule de sa grille). Réservé à l'impression d'un plan en créatif ({@code BlueprintPrinter},
	 * P9_DESIGN §9.10), pour une base dont le plan ne garde pas la partie mobile.
	 */
	public static Result spawnFree(JointBaseBlockEntity base, GridContext context) {
		return spawn(base, context, null, true);
	}

	/**
	 * Comme {@link #spawnFree(JointBaseBlockEntity, GridContext)}, avec tout ce que porte la tête (partie mobile d'un plan imprimé) :
	 * {@code blocks} devient tel quel le vaisseau de la tête, sa case {@code headPos} devant la base, articulation au repos. Base à bord
	 * seulement ; {@link Result#FAILED} si {@code headPos} n'est pas une tête de la nature et à l'orientation de la base. Seule la case de la
	 * tête est vérifiée ici : la place des autres blocs l'est par l'appelant. Aucun vaisseau ne reste si la tête n'est pas reliée, même par
	 * une exception d'un autre mod à son ajout. Pas de ligne au journal : l'appelant en écrit une pour toute l'impression.
	 */
	public static Result spawnFree(JointBaseBlockEntity base, GridContext context, ShipBlockStorage blocks, BlockPos headPos) {
		if (base.hasHead()) {
			return Result.ALREADY;
		}
		BlockState baseState = base.getBlockState();
		BlockState headState = blocks.getBlockState(headPos);
		if (!(context.level() instanceof ServerLevel level) || !(context.ship().orElse(null) instanceof ShipEntity baseShip)
			|| !(headState.getBlock() instanceof JointHeadBlock block) || block.kind() != base.kind()
			|| FacingRollBlock.orientation(headState) != FacingRollBlock.orientation(baseState)) {
			return Result.FAILED;
		}
		if (!base.isFunctional()) {
			return Result.NOT_FUNCTIONAL;
		}
		Direction facing = SEBlock.facing(baseState);
		BlockPos headCell = base.gridPos().relative(facing);
		if (!cellFree(level, baseShip, headCell)) {
			return Result.OBSTRUCTED;
		}
		if (!withinLimit(level, baseShip, null)) {
			return Result.LIMIT;
		}
		if (headRefusal(level, context, base) != null) {
			return Result.SHIP_LIMIT;
		}
		ShipEntity head = createAboard(level, baseShip, blocks, headCell, headPos);
		boolean linked = false;
		try {
			if (level.addFreshEntity(head)) {
				link(level, base, baseShip, head, headPos, base.axis(),
					JointKinematics.spawnZero(headCell, headPos), 0.0);
				linked = true;
			}
		} finally {
			if (!linked) {
				head.discard();
			}
		}
		return linked ? Result.SPAWNED : Result.FAILED;
	}

	private static Result spawn(JointBaseBlockEntity base, @Nullable GridContext context, @Nullable ServerPlayer payer, boolean free) {
		return spawn(base, context, payer == null ? null : new PlayerComponentSource(payer), free,
			free ? "offerte (impression d'un plan)" : payer == null ? "payée par le réseau" : "par " + payer.getScoreboardName());
	}

	/** @param source inventaire qui paie ; null : réseau de convoyeurs de la base */
	private static Result spawn(JointBaseBlockEntity base, @Nullable GridContext context, @Nullable ComponentSource source, boolean free, String how) {
		if (context == null || !(context.level() instanceof ServerLevel level) || base.hasHead()) {
			return base.hasHead() ? Result.ALREADY : Result.FAILED;
		}
		if (!base.isFunctional()) {
			return Result.NOT_FUNCTIONAL;
		}
		BlockPos basePos = base.gridPos();
		Direction facing = SEBlock.facing(base.getBlockState());
		BlockPos headCell = basePos.relative(facing);
		JointKind kind = base.kind();
		ShipEntity baseShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		if (!cellFree(level, baseShip, headCell)) {
			return Result.OBSTRUCTED;
		}
		if (!withinLimit(level, baseShip, null)) {
			return Result.LIMIT;
		}
		if (headRefusal(level, context, base) != null) {
			// Limite de vaisseaux du propriétaire de la grille de la base : refus avant tout prélèvement.
			return Result.SHIP_LIMIT;
		}
		// Tête à l'orientation de la base (face et roulis) : à θ = 0, mêmes axes que la base.
		BlockState headState = FacingRollBlock.withOrientation(ModBlocks.jointHead(kind).defaultBlockState(),
			FacingRollBlock.orientation(base.getBlockState()));
		ConstructionDefinition def = ConstructionDefinitions.get(headState);
		if (def == null) {
			return Result.FAILED;
		}
		Item first = def.unit(0);
		boolean complete;
		ConveyorNetwork network = null;
		if (free) {
			complete = true;
		} else if (source != null) {
			complete = source.infinite();
			if (!source.tryTake(first)) {
				return Result.MISSING_ITEM;
			}
		} else {
			complete = false;
			network = context.grid().conveyorNetwork(basePos);
			if (network == null || !pullOne(network, first, base)) {
				return Result.MISSING_ITEM;
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState placed = headState.setValue(BuildStage.PROPERTY, complete ? BuildStage.COMPLETE : BuildStage.FRAME);
		storage.setBlockState(BlockPos.ZERO, placed);
		if (!complete) {
			storage.setConstructionState(BlockPos.ZERO, ConstructionRules.frame(def));
		}
		JointAxis axis = base.axis();
		LocalTransform zero = JointKinematics.spawnZero(headCell, BlockPos.ZERO);
		ShipEntity head;
		if (baseShip != null) {
			head = createAboard(level, baseShip, storage, headCell, BlockPos.ZERO);
		} else {
			head = ShipEntity.create(level, storage, headCell);
			head.setOwner(GridOwners.ownerOf(context, base), GridOwners.ownerNameOf(context, base));
		}
		if (!level.addFreshEntity(head)) {
			if (!free) {
				refund(context, basePos, first, source, network, complete, base);
			}
			SpaceCraft.LOGGER.warn("Base d'articulation {} : vaisseau de la tête refusé par le niveau", basePos.toShortString());
			return Result.FAILED;
		}
		link(level, base, baseShip, head, BlockPos.ZERO, axis, zero, 0.0);
		SPAWN_LOG.info(SpaceCraft.LOGGER, level.getServer().getTickCount(), "Base d'articulation {} ({}{}) : tête créée (vaisseau {}){}",
			basePos.toShortString(), kind.getSerializedName(),
			baseShip == null ? ", monde" : ", vaisseau " + baseShip.getId(), head.getId(), ", " + how);
		return Result.SPAWNED;
	}

	/**
	 * Vaisseau de blocs {@code storage}, pas encore ajouté au niveau : sa case {@code headPos} dans la case {@code headCell} de
	 * {@code baseShip}, à la pose de ce vaisseau composée avec T(0) (mêmes axes), avec la vitesse du point et le même propriétaire.
	 */
	private static ShipEntity createAboard(ServerLevel level, ShipEntity baseShip, ShipBlockStorage storage, BlockPos headCell, BlockPos headPos) {
		BlockPos offset = headCell.subtract(headPos);
		ShipTransform pose = baseShip.getTransform();
		Vector3d originWorld = pose.localToWorld(offset.getX() + 0.5, offset.getY() + 0.5, offset.getZ() + 0.5, new Vector3d());
		ShipEntity head = ShipEntity.create(level, storage, BlockPos.containing(originWorld.x, originWorld.y, originWorld.z));
		Vector3d center = pose.localToWorld(new Vector3d(head.getCenterOfMass()).add(offset.getX(), offset.getY(), offset.getZ()), new Vector3d());
		head.setPose(center, new Quaterniond(pose.rotation()));
		Vector3d lever = new Vector3d(center).sub(pose.position());
		Vector3d velocity = new Vector3d(baseShip.getAngularVelocity()).cross(lever).add(baseShip.getVelocity());
		if (velocity.lengthSquared() > 0.0 || baseShip.getAngularVelocity().lengthSquared() > 0.0) {
			head.setVelocity(velocity);
			head.setAngularVelocity(baseShip.getAngularVelocity());
		}
		head.setOwner(baseShip.owner(), baseShip.ownerName());
		return head;
	}

	/**
	 * Refus de la limite de vaisseaux pour une tête donnée à cette base, ou null. Une tête est une sous-grille : refusée seulement si
	 * la base est le seul bloc de son vaisseau ou de sa base du monde, qui ne comptait pas et compterait alors
	 * ({@link ShipLimits#growthRefusal(ShipEntity)}, {@link ShipLimits#growthRefusal(ServerLevel, BlockPos)}).
	 */
	static @Nullable Component headRefusal(ServerLevel level, GridContext context, JointBaseBlockEntity base) {
		if (context.isShip()) {
			return context.ship().orElse(null) instanceof ShipEntity ship ? ShipLimits.growthRefusal(ship) : null;
		}
		return ShipLimits.growthRefusal(level, base.gridPos());
	}

	/** Case de la tête libre : monde (air ou remplaçable, sans créature) ou stockage de la base (air), et aucun autre vaisseau. */
	private static boolean cellFree(ServerLevel level, @Nullable ShipEntity baseShip, BlockPos cell) {
		if (baseShip != null) {
			if (!baseShip.getBlockState(cell).isAir()) {
				return false;
			}
		} else {
			BlockState state = level.getBlockState(cell);
			if (!state.isAir() && !state.canBeReplaced()
				|| !level.getEntitiesOfClass(LivingEntity.class, new AABB(cell).deflate(0.01), LivingEntity::isAlive).isEmpty()) {
				return false;
			}
		}
		return CellClearance.freeOfShips(level, baseShip, cell);
	}

	/**
	 * Prélève une unité de {@code item} sur le réseau de convoyeurs, au nom de la base (cargos de propriétaires alliés seulement,
	 * docs/OWNERSHIP.md) ; faux si aucune n'est disponible (rien n'est pris).
	 */
	private static boolean pullOne(ConveyorNetwork network, Item item, JointBaseBlockEntity base) {
		SimpleContainer slot = new SimpleContainer(1);
		return network.pull(stack -> stack.is(item), 1, null, base, slot, 0, 1) == 1;
	}

	/** Rend l'unité prélevée (création refusée par le niveau). */
	private static void refund(GridContext context, BlockPos basePos, Item item, @Nullable ComponentSource source, @Nullable ConveyorNetwork network,
			boolean creative, JointBaseBlockEntity base) {
		if (creative) {
			return;
		}
		if (source != null) {
			source.reserve(item);
			source.commit();
			return;
		}
		ItemStack stack = new ItemStack(item);
		ItemStack rest = network == null ? stack : network.push(stack, null, base);
		if (!rest.isEmpty()) {
			context.dropOrGive(basePos, rest, null);
		}
	}

	/**
	 * Liens {@code JOINT} des deux côtés (tête : {@code DockLink} vers la base ; base : {@code DockLink} inverse à bord, ou
	 * {@link WorldJointLink} dans le monde), valeur articulaire posée, groupe à recomposer.
	 */
	static void link(ServerLevel level, JointBaseBlockEntity base, @Nullable ShipEntity baseShip, ShipEntity head, BlockPos headPos,
			JointAxis axis, LocalTransform zero, double value) {
		BlockPos basePos = base.gridPos();
		Endpoint baseEnd = baseShip != null ? new Endpoint.ShipEndpoint(baseShip.getUUID()) : new Endpoint.WorldEndpoint(level.dimension(), basePos);
		DockLink headLink = new DockLink(DockLink.Kind.JOINT, headPos, baseEnd, basePos, zero, false, new JointEnd(axis, false));
		head.dock().addLink(headLink);
		if (baseShip != null) {
			baseShip.dock().addLink(headLink.reversed(new Endpoint.ShipEndpoint(head.getUUID())));
		} else {
			base.setWorldLink(new WorldJointLink(head.getUUID(), headPos, axis, zero));
		}
		base.setMotion(value, 0.0);
		DockingService.get(level).markDirty();
	}

	// --- Rattachement ---------------------------------------------------------------------------------------------

	/** Candidat au rattachement. */
	private record Candidate(ShipEntity ship, BlockPos headPos, double score) {
	}

	/**
	 * Cherche une tête libre alignée (voir la classe) et la rattache au nom du propriétaire de la base (faux joueur) ; vrai si
	 * c'est fait. Recherche dans les vaisseaux qui recoupent une boîte de 2 blocs autour de l'axe, cases voisines du point de
	 * l'axe dans leur repère.
	 */
	public static boolean attachAligned(JointBaseBlockEntity base, @Nullable GridContext context) {
		return attachAlignedResult(base, context) == Result.ATTACHED;
	}

	/** Comme {@link #attachAligned}, au nom de {@code agent} (joueur de l'écran). */
	public static boolean attachAligned(JointBaseBlockEntity base, @Nullable GridContext context, ServerPlayer agent) {
		return attachAlignedResult(base, context, agent) == Result.ATTACHED;
	}

	/** {@link #attachAlignedResult(JointBaseBlockEntity, GridContext, ServerPlayer)} au nom du propriétaire de la base. */
	public static Result attachAlignedResult(JointBaseBlockEntity base, @Nullable GridContext context) {
		if (context == null || !(context.level() instanceof ServerLevel)) {
			return Result.FAILED;
		}
		return attachAlignedResult(base, context, GridAgent.of(context, base));
	}

	/**
	 * Comme {@link #attachAligned}, avec la raison d'un refus : {@code ATTACHED}, {@code LIMIT} (tête alignée trouvée, mais
	 * le groupe réuni dépasserait la limite d'articulations), {@code LOOP} (au moins une tête à soi alignée écartée parce
	 * qu'elle est déjà reliée à la grille de la base, et aucune autre rattachée), {@code DENIED} (seules des têtes d'autrui
	 * sont alignées), sinon {@code FAILED} (aucune tête alignée, ou recalage refusé).
	 *
	 * <p>Droits (revue finale de P9, B2) : rattacher une tête recale et lie <em>tout son groupe</em> ; {@code agent} doit
	 * pouvoir modifier chacun de ses membres ({@code ShipOwnership#mayModify}) : une base ne capture jamais le vaisseau d'un
	 * autre joueur qui porte une tête libre. Remorquage (contre-revue) : une base dont la construction articulée est saisie
	 * ({@link DockingService#isGrabbed}) ne rattache aucune tête, comme si toutes étaient à autrui ({@code DENIED}) : la tête, son
	 * groupe et ses occupants seraient emportés par le remorqueur sans les contrôles de la saisie.
	 *
	 * <p>Boucle (2026-12-02) : une tête permise est écartée si elle est déjà reliée à la grille de la base ({@link LoopCheck} :
	 * son groupe de liens cite le vaisseau de la base, ou les deux côtés sont fixes, reliés au monde ou ancrés). Cas
	 * d'origine : tête détachée, son connecteur verrouillé ensuite sur le vaisseau de la base (légitime tant qu'elle était
	 * libre : {@code MechanicalGroups} ne l'en empêchait plus) ; la rattacher fermerait la boucle articulation + connecteur,
	 * recalerait le vaisseau de la base avec le groupe de la tête et laisserait l'articulation en conflit. Le lien qui l'y
	 * relie n'est pas rompu : le joueur le libère, puis la tête se rattache. Les droits sont vus d'abord : une tête d'autrui
	 * compte pour {@code DENIED}, sans lecture de ses liens. Priorité des refus : {@code LOOP} dès qu'une tête à soi a été
	 * écartée pour une boucle et qu'aucune n'est rattachée (même s'il y avait aussi des têtes d'autrui, ou si le recalage de
	 * la meilleure tête restante est refusé), pour que la base n'en crée pas une autre à côté ({@link #autoHead},
	 * {@link #attachOrAdd}) ; sinon {@code DENIED} ; sinon {@code FAILED}.
	 */
	public static Result attachAlignedResult(JointBaseBlockEntity base, @Nullable GridContext context, ServerPlayer agent) {
		if (context == null || !(context.level() instanceof ServerLevel level) || base.hasHead() || !base.isFunctional()) {
			return Result.FAILED;
		}
		ShipEntity baseShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		Direction facing = SEBlock.facing(base.getBlockState());
		JointAxis axis = base.axis();
		Scan scan = scan(level, base, baseShip, axis, facing, agent);
		Candidate best = scan.best();
		if (best == null) {
			// Une tête à soi écartée pour une boucle l'emporte sur une tête d'autrui : pas de nouvelle tête à côté d'elle.
			return scan.looped() ? Result.LOOP : scan.denied() ? Result.DENIED : Result.FAILED;
		}
		if (!withinLimit(level, baseShip, best.ship())) {
			return Result.LIMIT;
		}
		if (!countsFor(best.ship(), baseShip != null ? baseShip.owner() : GridOwners.ownerOf(context, base))
			&& headRefusal(level, context, base) != null) {
			// Base seule de sa grille et tête qui ne comptait pas : leur groupe compterait. Une tête comptée le fait déjà.
			return Result.SHIP_LIMIT;
		}
		if (attach(level, base, baseShip, best.ship(), best.headPos(), axis, facing)) {
			return Result.ATTACHED;
		}
		// Recalage refusé : la tête bouclée est toujours là, rien ne doit apparaître à côté d'elle.
		return scan.looped() ? Result.LOOP : Result.FAILED;
	}

	/**
	 * Une tête libre alignée, permise au propriétaire de la base, est-elle écartée pour une boucle (voir
	 * {@link #attachAlignedResult}) ? Rien n'est rattaché : sert à revoir l'état « tête déjà reliée » d'une base dont la tête
	 * automatique ne fait pas d'essai ({@code JointBaseBlockEntity#serverTick}).
	 */
	public static boolean hasLoopedHead(JointBaseBlockEntity base, @Nullable GridContext context) {
		if (context == null || !(context.level() instanceof ServerLevel level) || base.hasHead() || !base.isFunctional()) {
			return false;
		}
		ShipEntity baseShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		Direction facing = SEBlock.facing(base.getBlockState());
		JointAxis axis = base.axis();
		return scan(level, base, baseShip, axis, facing, GridAgent.of(context, base)).looped();
	}

	/**
	 * Recherche des têtes alignées : la meilleure retenue (null : aucune), et s'il y en avait d'écartées pour les droits
	 * ({@code denied}) ou pour une boucle ({@code looped}).
	 */
	private record Scan(@Nullable Candidate best, boolean denied, boolean looped) {
	}

	/**
	 * Têtes libres de même nature alignées devant la base (voir la classe), au nom de {@code agent} : écartées si l'agent
	 * ne peut pas modifier tout leur groupe, puis si elles sont déjà reliées à la grille de la base ; la meilleure est la plus
	 * proche du point attendu (piston : écart transverse). Rotor et piston : l'avant de la tête suit la face avant de la base, qui
	 * est leur axe. Charnière : son axe est perpendiculaire à la face avant ; l'avant de la tête doit rester dans le plan de
	 * rotation, à un angle que la charnière peut prendre.
	 */
	private static Scan scan(ServerLevel level, JointBaseBlockEntity base, @Nullable ShipEntity baseShip, JointAxis axis, Direction facing,
			ServerPlayer agent) {
		JointKind kind = base.kind();
		LocalTransform baseWorld = baseShip == null ? LocalTransform.IDENTITY : JointService.worldOf(baseShip);
		Vector3d axisWorld = baseWorld.applyDirection(axis.axis(), new Vector3d());
		Vector3d facingWorld = baseWorld.applyDirection(new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ()), new Vector3d());
		// Point d'articulation attendu : centre de la face arrière de la tête, ou centre de sa case pour une charnière (à tout angle).
		Vector3d expected = baseWorld.apply(axis.origin(), new Vector3d());
		double toCenter = kind == JointKind.HINGE ? 0.0 : 0.5;
		double reach = kind == JointKind.PISTON ? base.definition().maxValue() + 2.0 : 2.0;
		AABB search = new AABB(expected.x - reach, expected.y - reach, expected.z - reach, expected.x + reach, expected.y + reach,
			expected.z + reach);
		Candidate best = null;
		boolean denied = false;
		boolean looped = false;
		// Construction de la base saisie par un remorqueur : aucune tête ne s'y rattache (voir attachAlignedResult). Calculé au
		// premier candidat aligné seulement.
		Boolean grabbed = null;
		LoopCheck loops = new LoopCheck(level, baseShip);
		double angleLimit = Math.toRadians(JointSettings.attachAngleDeg);
		Vector3d local = new Vector3d();
		Vector3d frontWorld = new Vector3d();
		Vector3d anchor = new Vector3d();
		for (ShipEntity candidate : ShipManager.get(level).intersecting(search)) {
			if (candidate == baseShip || candidate.isRemoved() || candidate.isUnreadable()) {
				continue;
			}
			Boolean allowed = null;
			Boolean loop = null;
			ShipTransform pose = candidate.getTransform();
			int steps = kind == JointKind.PISTON ? (int) Math.ceil(base.definition().maxValue()) + 1 : 1;
			for (int step = 0; step <= steps; step++) {
				Vector3d probe = new Vector3d(expected).fma(step + toCenter, facingWorld);
				pose.worldToLocal(probe, local);
				BlockPos cell = BlockPos.containing(local.x, local.y, local.z);
				BlockState state = candidate.getBlockState(cell);
				if (!(state.getBlock() instanceof JointHeadBlock head) || head.kind() != kind || candidate.dock().linkAt(DockLink.Kind.JOINT, cell) != null) {
					continue;
				}
				Direction headFacing = SEBlock.facing(state);
				pose.localDirToWorld(new Vector3d(headFacing.getStepX(), headFacing.getStepY(), headFacing.getStepZ()), frontWorld);
				if (kind == JointKind.HINGE ? !onHingeCourse(base, facingWorld, axisWorld, frontWorld, angleLimit)
					: frontWorld.dot(facingWorld) < Math.cos(angleLimit)) {
					continue;
				}
				pose.localToWorld(cell.getX() + 0.5 - toCenter * headFacing.getStepX(), cell.getY() + 0.5 - toCenter * headFacing.getStepY(),
					cell.getZ() + 0.5 - toCenter * headFacing.getStepZ(), anchor);
				Vector3d offset = new Vector3d(anchor).sub(expected);
				double along = offset.dot(facingWorld);
				double transverse = Math.sqrt(Math.max(0.0, offset.lengthSquared() - along * along));
				boolean aligned = kind == JointKind.PISTON
					? transverse <= JointSettings.attachDistance && along >= -JointSettings.attachDistance && along <= base.definition().maxValue() + JointSettings.attachDistance
					: offset.length() <= JointSettings.attachDistance;
				if (!aligned || relativeSpeed(baseShip, candidate, anchor) > ATTACH_MAX_SPEED) {
					continue;
				}
				if (allowed == null) {
					if (grabbed == null) {
						grabbed = baseShip != null && DockingService.isGrabbed(baseShip);
					}
					allowed = !grabbed && mayModifyGroup(agent, candidate);
				}
				if (!allowed) {
					// Le vaisseau de la tête (ou un membre de son groupe) appartient à un autre : jamais capturé. Ou la base est d'une
					// construction saisie : rien ne s'y rattache.
					denied = true;
					continue;
				}
				if (loop == null) {
					loop = loops.linked(candidate);
				}
				if (loop) {
					// Déjà reliée à la grille de la base (lien direct, par un tiers, ou deux côtés fixes) : boucle.
					looped = true;
					continue;
				}
				double score = kind == JointKind.PISTON ? transverse : offset.length();
				if (best == null || score < best.score()) {
					best = new Candidate(candidate, cell, score);
				}
			}
		}
		return new Scan(best, denied, looped);
	}

	/**
	 * L'avant {@code front} d'une tête (monde) est-il dans le plan de rotation de la charnière et à un angle de sa course
	 * ({@code JointDefinition}, pas les limites réglées : comme une charnière dont on resserre les limites), à {@code tolerance} près ?
	 */
	private static boolean onHingeCourse(JointBaseBlockEntity base, Vector3d facing, Vector3d axis, Vector3d front, double tolerance) {
		double angle = facing.angleSigned(front, axis);
		return Math.abs(front.dot(axis)) <= Math.sin(tolerance) && angle >= base.definition().minValue() - tolerance
			&& angle <= base.definition().maxValue() + tolerance;
	}

	/** Ce vaisseau chargé compte-t-il dans la limite de {@code owner} ({@link ShipLimits#locatedInWorld}) ? */
	private static boolean countsFor(ShipEntity ship, @Nullable UUID owner) {
		return owner != null && owner.equals(ship.owner()) && !ship.dock().isSubgrid() && !SingleBlockGrids.isSingle(ship);
	}

	/** {@code agent} peut-il modifier le vaisseau {@code head} et chaque membre de son groupe (tous recalés et liés) ? */
	static boolean mayModifyGroup(ServerPlayer agent, ShipEntity head) {
		ShipCluster cluster = head.dock().cluster();
		for (ShipEntity member : cluster != null ? cluster.members() : List.of(head)) {
			if (!ShipOwnership.mayModify(agent, member)) {
				return false;
			}
		}
		return true;
	}

	// --- Limite d'articulations par groupe ---------------------------------------------------------------------------

	/**
	 * Une articulation de plus est-elle permise dans le groupe qui réunirait {@code a} et {@code b} (vaisseaux, null : aucun ;
	 * une base du monde n'ajoute aucun membre) ? Voir {@link JointSettings#maxJointsPerCluster}.
	 */
	static boolean withinLimit(ServerLevel level, @Nullable ShipEntity a, @Nullable ShipEntity b) {
		return jointsInGroup(level, a, b) + 1 <= JointSettings.maxJointsPerCluster;
	}

	/**
	 * Articulations du groupe de liens de {@code a} et {@code b} ({@link #linkGroup}), une articulation comptée par son lien
	 * côté tête (une articulation d'une base du monde aussi).
	 */
	public static int jointsInGroup(ServerLevel level, @Nullable ShipEntity a, @Nullable ShipEntity b) {
		int joints = 0;
		for (ShipEntity ship : linkGroup(level, a, b).ships()) {
			for (DockLink link : ship.dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT && link.joint() != null && !link.joint().base()) {
					joints++;
				}
			}
		}
		return joints;
	}

	/**
	 * Groupe de liens parcouru par {@link #linkGroup}.
	 *
	 * @param ships vaisseaux parcourus : départs, puis partenaires chargés
	 * @param cited UUID de tous les vaisseaux rencontrés, partenaires non chargés compris
	 * @param fixed le groupe tient à un point fixe : un lien a une extrémité dans le monde (connecteur du monde, base posée
	 *              dans le monde), ou un vaisseau parcouru est ancré (la physique les traite de même : membre
	 *              {@code pinned} de {@code DockingService#withJoints})
	 */
	record LinkGroup(List<ShipEntity> ships, Set<UUID> cited, boolean fixed) {
		boolean contains(ShipEntity ship) {
			return cited.contains(ship.getUUID());
		}
	}

	/**
	 * Groupe de liens de {@code a} et {@code b} (null : aucun départ) : vaisseaux reliés de proche en proche par leurs
	 * {@code DockLink} de tout genre (connecteurs, trains, articulations ; partenaires chargés seulement), en largeur, au plus
	 * {@value #MAX_COUNTED_SHIPS} vaisseaux cités. Lu sur les liens et non sur le groupe formé ({@code ShipCluster}) : un lien
	 * créé depuis la dernière composition des groupes y figure déjà (ajout du même tick ; connecteur verrouillé au tick
	 * précédent, dont le groupe n'est composé qu'en fin de phase d'amarrage, alors que les bases tiquent avant).
	 */
	static LinkGroup linkGroup(ServerLevel level, @Nullable ShipEntity a, @Nullable ShipEntity b) {
		Set<UUID> seen = new HashSet<>();
		ArrayDeque<ShipEntity> queue = new ArrayDeque<>();
		for (ShipEntity start : new ShipEntity[] {a, b}) {
			if (start != null && !start.isRemoved() && seen.add(start.getUUID())) {
				queue.add(start);
			}
		}
		List<ShipEntity> ships = new ArrayList<>();
		boolean fixed = false;
		while (!queue.isEmpty() && seen.size() <= MAX_COUNTED_SHIPS) {
			ShipEntity ship = queue.poll();
			ships.add(ship);
			fixed |= ship.isAnchored();
			for (DockLink link : ship.dock().links()) {
				UUID other = link.other().shipOrNull();
				if (other == null) {
					fixed = true;
				} else if (seen.add(other) && level.getEntity(other) instanceof ShipEntity partner && !partner.isRemoved()) {
					queue.add(partner);
				}
			}
		}
		return new LinkGroup(ships, seen, fixed);
	}

	/**
	 * Boucle d'un rattachement : une tête libre est-elle déjà reliée à la grille de la base ({@code baseShip}, null : base
	 * posée dans le monde) ? Oui si son groupe de liens ({@link #linkGroup}) cite le vaisseau de la base (directement ou par un
	 * tiers), ou si les deux côtés sont fixes ({@link LinkGroup#fixed} : reliés au monde ou ancrés ; une base posée dans le
	 * monde l'est) : ils se rejoignent alors par le monde, compté pour un seul nœud (principe repris de
	 * {@code MechanicalGroups}), et l'articulation, entre deux points fixes, serait en conflit. Le groupe du côté de la base
	 * est parcouru au plus une fois, au besoin. Au-delà de {@value #MAX_COUNTED_SHIPS} vaisseaux cités, une boucle peut
	 * échapper.
	 */
	static final class LoopCheck {
		private final ServerLevel level;
		private final @Nullable ShipEntity baseShip;
		private @Nullable Boolean baseFixed;

		LoopCheck(ServerLevel level, @Nullable ShipEntity baseShip) {
			this.level = level;
			this.baseShip = baseShip;
		}

		boolean linked(ShipEntity head) {
			LinkGroup group = linkGroup(level, head, null);
			if (baseShip != null && group.contains(baseShip)) {
				return true;
			}
			return group.fixed() && baseFixed();
		}

		private boolean baseFixed() {
			if (baseFixed == null) {
				baseFixed = baseShip == null || linkGroup(level, baseShip, null).fixed();
			}
			return baseFixed;
		}
	}

	private static double relativeSpeed(@Nullable ShipEntity baseShip, ShipEntity head, Vector3d point) {
		Vector3d headVelocity = new Vector3d(head.getAngularVelocity()).cross(new Vector3d(point).sub(head.getTransform().position())).add(head.getVelocity());
		Vector3d baseVelocity = baseShip == null ? new Vector3d()
			: new Vector3d(baseShip.getAngularVelocity()).cross(new Vector3d(point).sub(baseShip.getTransform().position())).add(baseShip.getVelocity());
		return headVelocity.distance(baseVelocity);
	}

	/**
	 * Recalage du côté de la tête (son groupe s'il en a un, jamais un groupe statique ou ancré : sinon rattachement refusé
	 * au-delà de 0,02 bloc) puis liens. Valeur articulaire : celle du rotor est gardée, celle du piston est l'extension observée,
	 * celle de la charnière est l'angle observé autour de son axe, borné à sa course (seul le reste de l'écart est redressé).
	 */
	private static boolean attach(ServerLevel level, JointBaseBlockEntity base, @Nullable ShipEntity baseShip, ShipEntity head, BlockPos headPos,
			JointAxis axis, Direction facing) {
		LocalTransform baseWorld = baseShip == null ? LocalTransform.IDENTITY : JointService.worldOf(baseShip);
		Vector3d axisWorld = baseWorld.applyDirection(axis.axis(), new Vector3d());
		Vector3d facingWorld = baseWorld.applyDirection(new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ()), new Vector3d());
		Direction headFacing = SEBlock.facing(head.getBlockState(headPos));
		ShipTransform headPose = head.getTransform();
		Vector3d headFront = headPose.localDirToWorld(new Vector3d(headFacing.getStepX(), headFacing.getStepY(), headFacing.getStepZ()), new Vector3d());
		headFront.normalize();
		facingWorld.normalize();
		Vector3d back = headPose.localToWorld(headPos.getX() + 0.5 - 0.5 * headFacing.getStepX(), headPos.getY() + 0.5 - 0.5 * headFacing.getStepY(),
			headPos.getZ() + 0.5 - 0.5 * headFacing.getStepZ(), new Vector3d());
		Vector3d frontFace = baseWorld.apply(new Vector3d(base.gridPos().getX() + 0.5 + 0.5 * facing.getStepX(),
			base.gridPos().getY() + 0.5 + 0.5 * facing.getStepY(), base.gridPos().getZ() + 0.5 + 0.5 * facing.getStepZ()), new Vector3d());
		double value = 0.0;
		Vector3d target = new Vector3d(frontFace);
		// Avant de la tête une fois recalée : celui de la base ; charnière : tourné autour de son axe de l'angle observé.
		Vector3d targetFront = facingWorld;
		if (axis.kind() == JointKind.PISTON) {
			value = Math.clamp(new Vector3d(back).sub(frontFace).dot(axisWorld), 0.0, base.definition().maxValue());
			target.fma(value, axisWorld);
		} else if (axis.kind() == JointKind.ROTOR) {
			value = base.value();
		} else {
			// Sans cet angle, un bras plié sauterait d'un coup à θ = 0, sans contrôle de collision.
			value = Math.clamp(facingWorld.angleSigned(headFront, axisWorld), base.definition().minValue(), base.definition().maxValue());
			targetFront = new Vector3d(facingWorld).rotateAxis(value, axisWorld.x, axisWorld.y, axisWorld.z);
			target.fma(0.5, facingWorld).fma(-0.5, targetFront);
		}
		// Rotation la plus courte qui aligne la face avant de la tête sur l'avant voulu.
		Quaterniond correction = new Quaterniond().rotationTo(headFront, targetFront);
		ShipCluster cluster = head.dock().cluster();
		List<ShipEntity> group = cluster != null ? cluster.members() : List.of(head);
		boolean immovable = cluster != null ? !cluster.isDynamic() : head.isAnchored();
		if (immovable) {
			if (back.distance(target) > 0.02 || correction.angle() > Math.toRadians(0.5)) {
				return false;
			}
		} else {
			for (ShipEntity member : group) {
				ShipTransform pose = member.getTransform();
				Vector3d position = correction.transform(new Vector3d(pose.position()).sub(back)).add(target);
				Quaterniond rotation = new Quaterniond(correction).mul(pose.rotation()).normalize();
				member.setPose(position, rotation);
				if (baseShip != null) {
					Vector3d lever = new Vector3d(position).sub(baseShip.getTransform().position());
					member.setVelocity(new Vector3d(baseShip.getAngularVelocity()).cross(lever).add(baseShip.getVelocity()));
					member.setAngularVelocity(baseShip.getAngularVelocity());
				} else {
					member.stopMotion();
				}
			}
		}
		// Transformation zéro : actual = T(θ) = J(θ) ∘ Z, donc Z = J(θ)⁻¹ ∘ actual (tête → base, poses recalées).
		LocalTransform headWorld = JointService.worldOf(head);
		LocalTransform actual = baseWorld.inverse().compose(headWorld);
		LocalTransform zero = axis.motion(-value).compose(actual);
		if (!zero.isFinite()) {
			return false;
		}
		link(level, base, baseShip, head, headPos, axis, zero, value);
		ATTACH_LOG.info(SpaceCraft.LOGGER, level.getServer().getTickCount(), "Base d'articulation {} : tête libre du vaisseau {} rattachée (θ = {})",
			base.gridPos().toShortString(), head.getId(), value);
		notifyOccupants(head, Component.translatable("message.spacecraft.joint.attached"));
		return true;
	}

	// --- Détachement ---------------------------------------------------------------------------------------------

	/**
	 * Détache la tête (liens rompus des deux côtés) : elle devient un vaisseau libre avec la vitesse de son point. Vrai si
	 * un lien a été rompu.
	 */
	public static boolean detach(JointBaseBlockEntity base, @Nullable GridContext context, String reason) {
		if (context == null || !(context.level() instanceof ServerLevel level)) {
			return false;
		}
		DockingService docking = DockingService.get(level);
		if (context.ship().orElse(null) instanceof ShipEntity baseShip) {
			DockLink link = baseShip.dock().linkAt(DockLink.Kind.JOINT, base.gridPos());
			if (link == null) {
				return false;
			}
			docking.detachJoint(baseShip, link, reason);
		} else {
			WorldJointLink worldLink = base.worldLink();
			if (worldLink == null) {
				return false;
			}
			ShipEntity head = level.getEntity(worldLink.ship()) instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
			DockLink link = head == null ? null : head.dock().linkAt(DockLink.Kind.JOINT, worldLink.head());
			if (link != null) {
				docking.detachJoint(head, link, reason);
			}
			base.setWorldLink(null);
		}
		base.setMotion(base.value(), 0.0);
		return true;
	}

	/**
	 * Refus d'un détachement <em>volontaire</em> (écran, action logique) par la limite de vaisseaux, ou null. Une tête est une
	 * sous-grille, que sa base soit sur un vaisseau ou dans le monde : détachée, elle deviendrait un vaisseau compté ; refusé si son
	 * propriétaire est à sa limite ({@link ShipLimits#refusalFor} : en ligne, sa méta et son exemption ; hors ligne ou automate, ses
	 * dernières connues). Tête qui reste une sous-grille par une autre base, ou tête nue (un seul bloc, jamais compté) : rien ne
	 * change ; ni quand la base, seul bloc de sa grille, cesse de compter pour le même propriétaire. Jamais pour un détachement
	 * involontaire (base cassée, meulée, détruite), qui ne passe pas par ici.
	 */
	public static @Nullable Component detachRefusal(JointBaseBlockEntity base, @Nullable GridContext context) {
		if (context == null || !(context.level() instanceof ServerLevel level)) {
			return null;
		}
		ShipEntity baseShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		DockLink shipLink = baseShip == null ? null : baseShip.dock().linkAt(DockLink.Kind.JOINT, base.gridPos());
		WorldJointLink worldLink = base.worldLink();
		UUID headId = shipLink != null ? shipLink.other().shipOrNull() : worldLink != null ? worldLink.ship() : null;
		if (headId == null) {
			return null;
		}
		UUID owner;
		if (level.getEntity(headId) instanceof ShipEntity head && !head.isRemoved()) {
			DockLink headLink = head.dock().linkAt(DockLink.Kind.JOINT, shipLink != null ? shipLink.otherPos() : worldLink.head());
			if (headLink == null || head.dock().isSubgridWithout(headLink) || SingleBlockGrids.isSingle(head)) {
				// Lien périmé (le bloc de tête a disparu pendant que la base était déchargée) : le vaisseau est déjà libre, et compté.
				return null;
			}
			owner = head.owner();
		} else {
			// Tête déchargée (rare : un groupe se charge ensemble) : son propriétaire noté au registre.
			ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(headId);
			owner = entry == null || entry.single() ? null : entry.owner().orElse(null);
		}
		return owner != null && owner.equals(stopsCounting(level, baseShip, shipLink, base.gridPos())) ? null
			: ShipLimits.refusalFor(level.getServer(), owner, ShipLimits.Reason.DETACH);
	}

	/**
	 * Propriétaire pour qui la base d'articulation cesserait de compter en perdant sa tête (base seule de sa grille, à bord de
	 * {@code baseShip} par le lien {@code link}, ou dans le monde en {@code basePos}), ou null : elle ne comptait pas, ou compte encore.
	 */
	private static @Nullable UUID stopsCounting(ServerLevel level, @Nullable ShipEntity baseShip, @Nullable DockLink link, BlockPos basePos) {
		if (baseShip != null) {
			return countsFor(baseShip, baseShip.owner()) && SingleBlockGrids.isSingleWithout(baseShip, link) ? baseShip.owner() : null;
		}
		return StaticGridBases.isOneBlock(level, basePos) ? StaticGridBases.ownerOfBaseAt(level, basePos).orElse(null) : null;
	}

	/**
	 * Refus du désassemblage de {@code ship} par un joueur ({@code ShipDisassembler}, convertisseur de grille) par la limite de
	 * vaisseaux et de bases, ou null. Refusé si le compte de {@code newBaseOwner} (joueur pour qui les blocs remis au monde font
	 * compter une base de plus, calculé par l'appelant, ou null) dépasse sa limite <em>après</em> l'opération
	 * ({@link ShipLimits#refusalFor}) : + 1 pour cette base, − 1 pour le vaisseau s'il comptait pour lui. Les têtes d'articulation du
	 * vaisseau restent liées à leur base posée ({@link JointConversion}) : toujours des sous-grilles, elles ne comptent ni avant ni
	 * après. Un vaisseau redevient donc une base du même propriétaire même à la limite, quel que soit le nombre de ses rotors,
	 * pistons et charnières. Jamais pour le désassemblage par commande d'opérateur, qui ne passe pas par ici.
	 */
	public static @Nullable Component disassembleRefusal(ShipEntity ship, @Nullable UUID newBaseOwner) {
		if (newBaseOwner == null || countsFor(ship, newBaseOwner) || !(ship.level() instanceof ServerLevel level)) {
			return null;
		}
		return ShipLimits.refusalFor(level.getServer(), newBaseOwner, ShipLimits.Reason.DISASSEMBLE_BASE);
	}

	/**
	 * Le joueur peut-il attacher, détacher ou ajouter la tête de cette base (droits sur le vaisseau de la base) ? Vérifié par
	 * {@link #attachOrAdd} ; les droits sur la tête visée le sont par {@link #attachAlignedResult}.
	 */
	public static boolean mayOperate(ServerPlayer player, GridContext context) {
		return !(context.ship().orElse(null) instanceof ShipEntity ship) || ShipOwnership.mayModify(player, ship);
	}

	private static void notifyOccupants(ShipEntity ship, Component message) {
		for (int id : ship.seats().occupantIds()) {
			if (ship.level().getEntity(id) instanceof ServerPlayer player) {
				player.sendOverlayMessage(message);
			}
		}
	}

	/** UUID du vaisseau de la tête liée à cette base, ou null. */
	public static @Nullable UUID headShip(JointBaseBlockEntity base) {
		WorldJointLink world = base.worldLink();
		if (world != null) {
			return world.ship();
		}
		DockLink link = base.shipLink();
		return link == null ? null : link.other().shipOrNull();
	}
}
