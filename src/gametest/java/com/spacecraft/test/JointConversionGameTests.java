package com.spacecraft.test;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointDrive;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Changement d'état d'une construction articulée (monde → vaisseau, vaisseau → monde) : il s'applique à l'ensemble. La tête d'un
 * piston, d'un rotor ou d'une charnière, toujours un vaisseau à part, reste liée à sa base (même {@link ShipEntity}, même valeur,
 * mêmes réglages), et une conversion impossible est refusée en entier sans rien changer.
 *
 * <p>La tête automatique est coupée dès que la tête existe : une base alimentée rattacherait sinon une tête décrochée mais restée
 * alignée, et le décrochage passerait inaperçu. Les assertions préfixées « préparation : » portent sur l'état d'avant la conversion.
 * Ce que chaque test crée est retiré à la fin, réussi ou non ({@link TestCleanups}).
 */
public class JointConversionGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;
	/** Zone haute de 24 blocs : un piston sorti de 10 blocs et son bras y tiennent. */
	private static final String TALL = "spacecraft-test:empty_48x24x8";

	/** Base posée dans le monde (relatif au test), sur un pont d'armure de 5 × 5. */
	private static final BlockPos WORLD_BASE = new BlockPos(10, 2, 3);
	/** Origine du vaisseau de {@link JointTests#shipWithBase} : sa base est en {@code (10, 4, 3)}. */
	private static final BlockPos SHIP_ORIGIN = new BlockPos(9, 3, 2);
	/** Bras soudé sur chaque tête (repère de la tête) : un bloc au-dessus d'elle, un second à l'est du premier. */
	private static final List<BlockPos> ARM = List.of(new BlockPos(0, 1, 0), new BlockPos(1, 1, 0));
	/** Pilier de la grille de la base (depuis la base) contre lequel le bras d'un piston sorti d'un bloc est collé. */
	private static final List<BlockPos> PILLAR = List.of(new BlockPos(2, 0, 0), new BlockPos(2, 1, 0), new BlockPos(2, 2, 0),
		new BlockPos(2, 3, 0));

	/** Décalage (blocs) et lacet (radians) du vaisseau avant son désassemblage. */
	private static final Vector3d TILT_OFFSET = new Vector3d(0.3, 0.2, 0.15);
	private static final double TILT_YAW = 0.1;

	/** Tolérances : valeur articulaire, écart de pose de la tête avec son articulation, tête immobile à la conversion. */
	private static final double VALUE_TOLERANCE = 1.0e-6;
	private static final double POSE_TOLERANCE = 1.0e-6;
	private static final double STILL_TOLERANCE = 1.0e-3;

	/** Vitesse (rad/s, piston : blocs/s) de l'articulation en mouvement : assez lente pour que le recul du vaisseau reste sous la limite du désassemblage. */
	private static final double SPIN = 0.25;

	// --- Aides : construction articulée d'un test ----------------------------------------------------------------------

	/** Réglages d'une base que la conversion doit garder. */
	private record Settings(JointDrive.Mode mode, double velocity, double target, double lower, double upper, double effort, boolean locked,
			boolean autoHead, boolean enabled) {
		static Settings of(JointBaseBlockEntity base) {
			return new Settings(base.mode(), base.velocity(), base.target(), base.lower(), base.upper(), base.effort(), base.isLocked(),
				base.autoHead(), base.isEnabled());
		}
	}

	/** Une articulation : sa base (à bord de {@code ship}, ou du monde si null), sa tête, et leur état d'avant la conversion. */
	private static final class Joint {
		JointBaseBlockEntity base;
		@Nullable ShipEntity ship;
		ShipEntity head;
		/** Relevé de {@link Rig#remember}. */
		Settings settings;
		double value;
		LocalTransform headPose;

		Joint(JointBaseBlockEntity base, @Nullable ShipEntity ship) {
			this.base = base;
			this.ship = ship;
		}

		String name() {
			return base.kind().getSerializedName();
		}
	}

	/** Construction articulée d'un test : articulation racine (base du monde ou à bord), puis celles portées par ses têtes. */
	private static final class Rig {
		final GameTestHelper helper;
		final List<Joint> joints = new ArrayList<>();
		/** Blocs de grille du monde et des vaisseaux de la zone, relevés avant la conversion. */
		private int blocks;

		private Rig(GameTestHelper helper, JointBaseBlockEntity base, @Nullable ShipEntity ship) {
			this.helper = helper;
			joints.add(new Joint(base, ship));
			TestCleanups.always(helper, () -> clearZone(helper));
		}

		/** Base dans le monde, sur un pont de 5 × 5 ; {@code extra} : blocs d'armure en plus (depuis la base). */
		static Rig inWorld(GameTestHelper helper, Block block, List<BlockPos> extra) {
			for (BlockPos pos : BlockPos.betweenClosed(WORLD_BASE.offset(-2, -1, -2), WORLD_BASE.offset(2, -1, 2))) {
				helper.setBlock(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
			for (BlockPos offset : extra) {
				helper.setBlock(WORLD_BASE.offset(offset), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
			return new Rig(helper, JointTests.worldBase(helper, WORLD_BASE, block, Direction.UP, 1), null);
		}

		/** La même construction, base à bord d'un vaisseau. */
		static Rig aboard(GameTestHelper helper, Block block, List<BlockPos> extra) {
			ShipEntity ship = JointTests.shipWithBase(helper, SHIP_ORIGIN, block, Direction.UP, 1, storage -> {
				for (BlockPos pos : BlockPos.betweenClosed(JointTests.SHIP_BASE.offset(-2, -1, -2), JointTests.SHIP_BASE.offset(2, -1, 2))) {
					if (!storage.getBlockState(pos).is(block)) {
						storage.setBlockState(pos.immutable(), TopologyTests.armor());
					}
				}
				for (BlockPos offset : extra) {
					storage.setBlockState(JointTests.SHIP_BASE.offset(offset), TopologyTests.armor());
				}
			});
			return new Rig(helper, JointTests.shipBase(helper, ship), ship);
		}

		Joint root() {
			return joints.getFirst();
		}

		/** Vaisseau de la base racine (échec du test si elle est dans le monde). */
		ShipEntity ship() {
			ShipEntity ship = root().ship;
			helper.assertTrue(ship != null, "base racine à bord d'un vaisseau");
			return ship;
		}

		// --- Préparation ---------------------------------------------------------------------------------------

		/** Attente : la tête de la racine est apparue et son groupe est formé. */
		void spawned() {
			ShipEntity head = JointTests.head(helper, root().base);
			helper.assertTrue(head != null && JointTests.clusterJoint(head) != null, "préparation : tête apparue et groupe formé");
		}

		/** Tête apparue : soudée, bras posé dessus, tête automatique coupée. */
		void arm() {
			Joint joint = root();
			joint.head = JointTests.requireHead(helper, joint.base);
			joint.base.setAutoHead(false);
			JointTests.weldHead(joint.head);
			addArm(joint.head);
		}

		/** Bras d'armure ({@link #ARM}) posé sur la tête. */
		void addArm(ShipEntity head) {
			for (BlockPos pos : ARM) {
				head.setBlockState(pos, TopologyTests.armor());
			}
		}

		/** Pose sur la dernière tête une base de plus, avec sa tête (offerte, complète). */
		void stack(Block block) {
			ShipEntity carrier = joints.getLast().head;
			BlockPos pos = new BlockPos(0, 1, 0);
			carrier.setBlockState(pos, JointTests.base(block, Direction.UP));
			Joint joint = new Joint(TopologyTests.hosted(helper, carrier, pos, JointBaseBlockEntity.class), carrier);
			joint.base.setAutoHead(false);
			helper.assertValueEqual(JointHeads.spawnFree(joint.base, joint.base.gridContext()), JointHeads.Result.SPAWNED,
				"préparation : tête de " + joint.name());
			joint.head = JointTests.requireHead(helper, joint.base);
			joints.add(joint);
		}

		/** Attente : toutes les têtes sont dans un groupe formé. */
		void linked() {
			for (Joint joint : joints) {
				helper.assertTrue(JointTests.clusterJoint(joint.head) != null, "préparation : groupe de " + joint.name());
			}
		}

		/** Attente : chaque articulation est à sa cible, arrêtée. */
		void atTarget() {
			for (Joint joint : joints) {
				helper.assertTrue(Math.abs(joint.base.value() - joint.base.target()) < 1.0e-9 && joint.base.rate() == 0.0,
					"préparation : " + joint.name() + " à sa cible " + joint.base.target() + " : " + joint.base.value() + " (" + joint.base.status() + ")");
			}
		}

		/** Réglages non par défaut, une fois la cible atteinte : effort, limites autour de la valeur, verrou. */
		void tune() {
			for (Joint joint : joints) {
				JointBaseBlockEntity base = joint.base;
				base.setEffort(0.75);
				base.setLimits(base.value() - 0.5, base.value() + 0.75);
				base.setLocked(true);
			}
		}

		/**
		 * Pose le vaisseau (et tout son groupe, d'un bloc) à {@code offset} de la grille du monde, tourné de {@code yaw} autour de la
		 * verticale, et l'arrête : chaque membre est déplacé avec lui, les articulations ne changent pas.
		 */
		void place(Vector3d offset, double yaw) {
			place(offset, new Quaterniond().rotateY(yaw));
		}

		/** Comme {@link #place(Vector3d, double)}, avec une orientation quelconque. */
		void place(Vector3d offset, Quaterniond orientation) {
			ShipEntity ship = ship();
			ShipCluster cluster = ship.dock().cluster();
			helper.assertTrue(cluster != null && cluster.isDynamic(), "préparation : groupe simulé du vaisseau");
			BlockPos origin = helper.absolutePos(SHIP_ORIGIN);
			Vector3d from = new Vector3d(ship.getTransform().position());
			Vector3d to = new Vector3d(ship.getCenterOfMass()).add(origin.getX(), origin.getY(), origin.getZ()).add(offset);
			Quaterniond turn = new Quaterniond(orientation).mul(new Quaterniond(ship.getTransform().rotation()).conjugate());
			for (ShipEntity member : cluster.members()) {
				Vector3d position = turn.transform(new Vector3d(member.getTransform().position()).sub(from)).add(to);
				Quaterniond rotation = new Quaterniond(turn).mul(member.getTransform().rotation()).normalize();
				member.setPose(position, rotation);
				member.stopMotion();
			}
		}

		/** Décalage et léger lacet ordinaires d'un vaisseau à désassembler. */
		void tilt() {
			place(TILT_OFFSET, TILT_YAW);
		}

		/** Relevé de l'état d'avant une conversion, vérifié : articulations liées, têtes exactement placées, vaisseau presque arrêté. */
		void remember() {
			blocks = zoneBlocks(helper);
			for (Joint joint : joints) {
				joint.settings = Settings.of(joint.base);
				joint.value = joint.base.value();
				joint.headPose = JointTests.worldOf(joint.head);
				helper.assertFalse(joint.base.autoHead(), "préparation : tête automatique coupée");
			}
			assertKept("préparation : avant la conversion");
			ShipEntity ship = root().ship;
			if (ship != null) {
				helper.assertTrue(ship.getVelocity().length() < ShipSettings.disassemblyMaxLinearSpeed
					&& ship.getAngularVelocity().length() < ShipSettings.disassemblyMaxAngularSpeed,
					"préparation : vaisseau assez lent pour être désassemblé : " + ship.getVelocity() + ", " + ship.getAngularVelocity());
			}
		}

		// --- Conversions ---------------------------------------------------------------------------------------

		/** Monde → vaisseau : relève l'état, assemble la grille de la base racine et retrouve la base à bord. */
		void assemble() {
			remember();
			ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), root().base.getBlockPos());
			helper.assertTrue(result.success() && result.ship() != null, "assemblage refusé : " + result.message().getString());
			for (Joint joint : joints) {
				if (joint.ship == null) {
					BlockPos pos = joint.base.getBlockPos();
					joint.ship = result.ship();
					joint.base = TopologyTests.hosted(helper, joint.ship, pos.subtract(joint.ship.getSeedOrigin()), JointBaseBlockEntity.class);
				}
			}
		}

		/** Vaisseau → monde : relève l'état et désassemble le vaisseau de la base racine. */
		void disassemble() {
			remember();
			disassembled(ShipDisassembler.disassemble(ship()));
		}

		/** Suite d'un désassemblage : il doit avoir réussi et retiré le vaisseau de la base racine, retrouvée dans le monde. */
		void disassembled(ShipOperationResult result) {
			ShipEntity ship = ship();
			helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			helper.assertTrue(ship.isRemoved(), "le vaisseau de la base est toujours un vaisseau après le désassemblage");
			for (Joint joint : joints) {
				if (joint.ship == ship) {
					joint.ship = null;
					joint.base = findWorldBase(joint.base.getBlockState().getBlock());
				}
			}
		}

		/** Seule base de ce type posée dans la zone du test (sa case principale). */
		private JointBaseBlockEntity findWorldBase(Block block) {
			JointBaseBlockEntity found = null;
			for (BlockPos pos : zone(helper)) {
				BlockState state = helper.getLevel().getBlockState(pos);
				if (state.is(block) && !MultiCellBlock.isSecondary(state)) {
					helper.assertTrue(found == null, "deux bases du monde après le désassemblage");
					found = helper.getLevel().getBlockEntity(pos) instanceof JointBaseBlockEntity base ? base : null;
				}
			}
			helper.assertTrue(found != null, "base introuvable dans le monde après le désassemblage");
			return found;
		}

		// --- Vérifications -------------------------------------------------------------------------------------

		/** Tout est gardé : liens, têtes, valeurs, réglages, poses, nombre de blocs. */
		void assertKept(String when) {
			assertLinks(when);
			for (Joint joint : joints) {
				helper.assertTrue(Math.abs(joint.base.value() - joint.value) < VALUE_TOLERANCE,
					when + " : valeur de " + joint.name() + " gardée : " + joint.value + " → " + joint.base.value());
			}
		}

		/** Chaque articulation est liée des deux côtés à la même tête, à sa place, avec ses réglages ; aucun bloc perdu ni doublé. */
		void assertLinks(String when) {
			ServerLevel level = helper.getLevel();
			for (Joint joint : joints) {
				String what = when + " : " + joint.name();
				ShipEntity head = joint.head;
				helper.assertTrue(!head.isRemoved() && level.getEntity(head.getUUID()) == head, what + " : la tête n'est plus un vaisseau");
				BlockPos basePos = joint.base.gridPos();
				Endpoint baseEnd;
				if (joint.ship != null) {
					DockLink link = joint.ship.dock().linkAt(DockLink.Kind.JOINT, basePos);
					helper.assertTrue(link != null, what + " : tête décrochée, la base à bord n'a plus de lien (liens de la tête : " + links(head) + ")");
					helper.assertTrue(head.getUUID().equals(link.other().shipOrNull()) && link.otherPos().equals(BlockPos.ZERO),
						what + " : base à bord liée ailleurs : " + link);
					baseEnd = new Endpoint.ShipEndpoint(joint.ship.getUUID());
				} else {
					WorldJointLink link = joint.base.worldLink();
					helper.assertTrue(link != null, what + " : tête décrochée, la base du monde n'a pas de lien (liens de la tête : " + links(head) + ")");
					helper.assertTrue(link.ship().equals(head.getUUID()) && link.head().equals(BlockPos.ZERO),
						what + " : base du monde liée ailleurs : " + link);
					baseEnd = new Endpoint.WorldEndpoint(level.dimension(), basePos);
				}
				DockLink back = head.dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO);
				helper.assertTrue(back != null && back.other().equals(baseEnd) && back.otherPos().equals(basePos),
					what + " : la tête n'est pas liée à sa base (" + baseEnd + ", " + basePos.toShortString() + ") mais : " + links(head));
				helper.assertValueEqual(Settings.of(joint.base), joint.settings, what + " : réglages");
				double deviation = deviation(joint);
				helper.assertTrue(deviation < POSE_TOLERANCE, what + " : tête hors de son articulation, écart " + deviation);
			}
			helper.assertValueEqual(zoneBlocks(helper), blocks, when + " : blocs de la construction");
		}

		/** Les têtes n'ont pas bougé dans le monde depuis le relevé. */
		void assertHeadsStill(String when) {
			for (Joint joint : joints) {
				double moved = joint.headPose.maxDeviation(JointTests.worldOf(joint.head), new Vector3d(-2.0), new Vector3d(3.0));
				helper.assertTrue(moved < STILL_TOLERANCE, when + " : tête de " + joint.name() + " déplacée de " + moved);
			}
		}

		/** Après quelques ticks : groupe reformé avec chaque articulation, sans conflit, base liée à son vaisseau (ou au monde). */
		void assertGroups(String when) {
			for (Joint joint : joints) {
				ClusterJoint formed = JointTests.clusterJoint(joint.head);
				helper.assertTrue(formed != null && formed.base() == joint.ship && !formed.conflict(),
					when + " : articulation de " + joint.name() + " absente du groupe ou en conflit : " + formed);
			}
		}

		/** Bases verrouillées : elles se savent verrouillées (ni retenues, ni sans tête). */
		void assertLocked(String when) {
			for (Joint joint : joints) {
				helper.assertValueEqual(joint.base.status(), JointBaseBlockEntity.Status.LOCKED, when + " : état de " + joint.name());
			}
		}

		/** Écart entre la pose de la tête et celle de son articulation. */
		private double deviation(Joint joint) {
			return joint.ship != null ? JointTests.shipHeadDeviation(joint.head, joint.ship, joint.base)
				: JointTests.worldHeadDeviation(joint.head, joint.base);
		}

		// --- Rechargement --------------------------------------------------------------------------------------

		/** Tête de la racine déchargée avec son chunk puis relue de son NBT ({@code JointGameTests#headLinkSurvivesReload}). */
		void reloadHead() {
			Joint joint = root();
			CompoundTag saved = TopologyTests.save(helper, joint.head);
			joint.head.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
			joint.head = TopologyTests.read(helper, saved);
			helper.assertTrue(helper.getLevel().addFreshEntity(joint.head), "tête relue ajoutée");
		}

		/** Block entity de la base du monde remplacée par celle relue de son NBT, sans les réglages d'articulation {@code forgotten}. */
		void reloadWorldBase(String... forgotten) {
			Joint joint = root();
			ServerLevel level = helper.getLevel();
			BlockPos pos = joint.base.getBlockPos();
			CompoundTag saved = joint.base.saveWithFullMetadata(level.registryAccess());
			for (String key : forgotten) {
				saved.getCompoundOrEmpty(JointBaseBlockEntity.KEY).remove(key);
			}
			level.removeBlockEntity(pos);
			BlockEntity loaded = BlockEntity.loadStatic(pos, level.getBlockState(pos), saved, level.registryAccess());
			helper.assertTrue(loaded instanceof JointBaseBlockEntity, "base relue : " + loaded);
			level.setBlockEntity(loaded);
			joint.base = (JointBaseBlockEntity) loaded;
		}
	}

	private static List<String> links(ShipEntity ship) {
		return ship.dock().links().stream().map(link -> link.kind().getSerializedName() + " en " + link.selfPos().toShortString() + " → "
			+ link.other() + " en " + link.otherPos().toShortString()).toList();
	}

	// --- Aides : zone du test ------------------------------------------------------------------------------------------

	/** Positions monde de la zone du test. */
	private static Iterable<BlockPos> zone(GameTestHelper helper) {
		AABB bounds = helper.getBounds().deflate(0.01);
		return BlockPos.betweenClosed(BlockPos.containing(bounds.minX, bounds.minY, bounds.minZ),
			BlockPos.containing(bounds.maxX, bounds.maxY, bounds.maxZ));
	}

	private static List<ShipEntity> zoneShips(GameTestHelper helper) {
		List<ShipEntity> ships = new ArrayList<>();
		for (ShipEntity ship : ShipManager.get(helper.getLevel()).intersecting(helper.getBounds())) {
			if (!ship.isRemoved()) {
				ships.add(ship);
			}
		}
		return ships;
	}

	/** Blocs de grille de la zone, dans le monde et à bord des vaisseaux. */
	private static int zoneBlocks(GameTestHelper helper) {
		int count = 0;
		for (BlockPos pos : zone(helper)) {
			if (GridMembership.isMember(helper.getLevel().getBlockState(pos))) {
				count++;
			}
		}
		for (ShipEntity ship : zoneShips(helper)) {
			count += ship.getStorage().blockCount();
		}
		return count;
	}

	/** Fin de test : têtes automatiques des bases du monde coupées (elles restent en place), tous les vaisseaux de la zone retirés. */
	private static void clearZone(GameTestHelper helper) {
		for (BlockPos pos : zone(helper)) {
			if (helper.getLevel().getBlockEntity(pos) instanceof JointBaseBlockEntity base) {
				base.setAutoHead(false);
			}
		}
		for (ShipEntity ship : zoneShips(helper)) {
			ship.discard();
		}
	}

	/** Un vaisseau de la zone : pose, nombre de blocs, liens. */
	private record ShipState(LocalTransform pose, int blocks, List<DockLink> links) {
	}

	/** Photographie de la zone, pour vérifier qu'une conversion refusée n'a rien changé : blocs, vaisseaux, liens des bases du monde. */
	private record Zone(Map<BlockPos, BlockState> blocks, Map<UUID, ShipState> ships, Map<BlockPos, WorldJointLink> worldLinks) {
		static Zone capture(GameTestHelper helper) {
			Map<BlockPos, BlockState> blocks = new HashMap<>();
			Map<BlockPos, WorldJointLink> worldLinks = new HashMap<>();
			for (BlockPos pos : zone(helper)) {
				BlockState state = helper.getLevel().getBlockState(pos);
				if (state.isAir()) {
					continue;
				}
				blocks.put(pos.immutable(), state);
				if (helper.getLevel().getBlockEntity(pos) instanceof JointBaseBlockEntity base && base.worldLink() != null) {
					worldLinks.put(pos.immutable(), base.worldLink());
				}
			}
			Map<UUID, ShipState> ships = new HashMap<>();
			for (ShipEntity ship : zoneShips(helper)) {
				ships.put(ship.getUUID(), new ShipState(JointTests.worldOf(ship), ship.getStorage().blockCount(), List.copyOf(ship.dock().links())));
			}
			return new Zone(blocks, ships, worldLinks);
		}

		void assertSame(GameTestHelper helper, String what) {
			Zone now = capture(helper);
			helper.assertValueEqual(now.ships().keySet(), ships.keySet(), what + " : vaisseaux de la zone");
			helper.assertValueEqual(now.ships(), ships, what + " : poses, blocs et liens des vaisseaux");
			helper.assertTrue(now.blocks().equals(blocks), what + " : blocs du monde changés (" + blocks.size() + " → " + now.blocks().size() + ")");
			helper.assertValueEqual(now.worldLinks(), worldLinks, what + " : liens des bases du monde");
		}
	}

	/** Une conversion impossible est refusée, pour la raison attendue (clé {@code message.spacecraft.…}), et n'a rien changé. */
	private static void assertRefused(GameTestHelper helper, ShipOperationResult result, Zone before, String key, String why) {
		helper.assertFalse(result.success(), why + " : conversion permise au lieu d'être refusée (« " + result.message().getString() + " »)");
		helper.assertTrue(result.message().getContents() instanceof TranslatableContents contents
			&& contents.getKey().equals("message.spacecraft." + key), why + " : refusée pour une autre raison (" + result.message() + ")");
		before.assertSame(helper, why);
	}

	// --- 1 et 2 : monde → vaisseau -------------------------------------------------------------------------------------

	/** Assemblage de la grille d'une base du monde à la valeur {@code value} : tout est gardé, aussitôt puis 20 ticks après. */
	private static void worldToShip(GameTestHelper helper, Block block, double value) {
		Rig rig = Rig.inWorld(helper, block, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, value);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(rig::tune)
			.thenExecuteAfter(2, () -> {
				rig.assemble();
				rig.assertKept("aussitôt après l'assemblage");
				rig.assertHeadsStill("aussitôt après l'assemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après l'assemblage");
				rig.assertGroups("20 ticks après l'assemblage");
				rig.assertLocked("20 ticks après l'assemblage");
			})
			.thenSucceed();
	}

	/** Vitesse non nulle puis cible (mode cible). */
	private static void command(JointBaseBlockEntity base, double value) {
		base.setVelocity(base.definition().maxRate() * 0.8);
		base.setTarget(value);
	}

	/** Piston à mi-course. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadPiston(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.PISTON, 2.25);
	}

	/** Rotor tourné. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadRotor(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.ROTOR, 0.7);
	}

	/** Charnière pliée. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadHinge(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.HINGE, 0.4);
	}

	/** Piston rentré. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadPistonRetracted(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.PISTON, 0.0);
	}

	/** Piston sorti au maximum. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadPistonExtended(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.PISTON, 10.0);
	}

	/** Piston à sa vraie taille, à mi-course, rentré et sorti au maximum : sa tête reste liée comme celle de l'ancien. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadSizedPiston(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.PISTON_1X1X2, 2.25);
	}

	/** Piston à sa vraie taille, rentré. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadSizedPistonRetracted(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.PISTON_1X1X2, 0.0);
	}

	/** Piston à sa vraie taille, sorti au maximum. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void worldToShipKeepsHeadSizedPistonExtended(GameTestHelper helper) {
		worldToShip(helper, ModBlocks.PISTON_1X1X2, 10.0);
	}

	// --- 3 et 2 : vaisseau → monde -------------------------------------------------------------------------------------

	/**
	 * Désassemblage d'un vaisseau à articulation, décalé et tourné de {@code yaw} : ses blocs sont recalés sur la grille du monde, la
	 * tête suit et reste un vaisseau lié à la base du monde ; aussitôt puis 20 ticks après.
	 */
	private static void shipToWorld(GameTestHelper helper, Block block, double value, double yaw) {
		shipToWorld(helper, block, value, new Quaterniond().rotateY(yaw));
	}

	/** Comme ci-dessus, vaisseau d'orientation quelconque. */
	private static void shipToWorld(GameTestHelper helper, Block block, double value, Quaterniond orientation) {
		Rig rig = Rig.aboard(helper, block, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, value);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				rig.place(TILT_OFFSET, orientation);
			})
			.thenExecuteAfter(3, () -> {
				double error = new Quaterniond(rig.ship().getTransform().rotation()).conjugate().mul(orientation).angle();
				helper.assertTrue(Math.min(error, 2.0 * Math.PI - error) < 1.0e-3, "préparation : orientation du vaisseau, écart " + error);
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage");
				rig.assertGroups("20 ticks après le désassemblage");
				rig.assertLocked("20 ticks après le désassemblage");
			})
			.thenSucceed();
	}

	/** Piston à mi-course. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadPiston(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON, 2.25, TILT_YAW);
	}

	/** Rotor tourné. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadRotor(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.ROTOR, 0.7, TILT_YAW);
	}

	/** Charnière pliée. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadHinge(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.HINGE, 0.4, TILT_YAW);
	}

	/** Piston rentré. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadPistonRetracted(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON, 0.0, TILT_YAW);
	}

	/** Piston sorti au maximum. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadPistonExtended(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON, 10.0, TILT_YAW);
	}

	/** Piston à sa vraie taille, à mi-course. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadSizedPiston(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON_1X1X2, 2.25, TILT_YAW);
	}

	/** Piston à sa vraie taille, rentré. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadSizedPistonRetracted(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON_1X1X2, 0.0, TILT_YAW);
	}

	/** Piston à sa vraie taille, sorti au maximum. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldKeepsHeadSizedPistonExtended(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON_1X1X2, 10.0, TILT_YAW);
	}

	/** Piston à sa vraie taille, vaisseau couché sur le côté : ses deux cases sont posées couchées, la tête devant celle de l'avant. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldOnItsSideKeepsHeadSizedPiston(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.PISTON_1X1X2, 2.25, new Quaterniond().rotateZ(-Math.PI / 2.0 - TILT_YAW));
	}

	/** Vaisseau tourné d'un quart de tour (et un peu plus) : l'axe de la charnière, couché, tourne avec les blocs posés. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldQuarterTurnKeepsHeadHinge(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.HINGE, 0.4, Math.PI / 2.0 + TILT_YAW);
	}

	/**
	 * Vaisseau basculé d'un quart de tour vers le sud, désassemblé : la charnière garde le sens de son axe, qui n'est plus celui d'une
	 * charnière posée dans sa nouvelle orientation. Tête détachée puis rattachée : même angle, même signe ; sous la même cible, le bras
	 * revient où il était, sans partir de l'autre côté.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void tippedHingeReattachesOnTheSameSide(GameTestHelper helper) {
		tippedHinge(helper, false, rig -> {
			JointBaseBlockEntity base = rig.root().base;
			helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED, "tête rattachée");
			helper.assertTrue(base.value() > 0.2 && base.value() < 0.6, "du même côté qu'avant (0,4) : " + base.value());
		});
	}

	/** Même chose pour une tête recréée : sous la même cible, elle va du même côté que celle d'avant. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void tippedHingeTurnsANewHeadToTheSameSide(GameTestHelper helper) {
		tippedHinge(helper, false, rig -> {
			JointBaseBlockEntity base = rig.root().base;
			rig.root().head.discard();
			helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()), JointHeads.Result.SPAWNED, "nouvelle tête");
		});
	}

	/** Même chose pour une base sauvegardée avant que le sens de l'axe ne soit noté (0.3.0) : il est repris de son lien. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void tippedHingeFromAnOldSaveReattachesOnTheSameSide(GameTestHelper helper) {
		tippedHinge(helper, true, rig -> {
			JointBaseBlockEntity base = rig.root().base;
			helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED, "tête rattachée");
			helper.assertTrue(base.value() > 0.2 && base.value() < 0.6, "du même côté qu'avant (0,4) : " + base.value());
		});
	}

	/**
	 * Charnière pliée à 0,4 rad à bord, vaisseau basculé puis désassemblé ({@code oldSave} : base relue sans le sens de son axe), tête
	 * détachée ; {@code again} redonne une tête à la base, et l'avant de cette tête doit revenir où était celui de la première.
	 */
	private static void tippedHinge(GameTestHelper helper, boolean oldSave, Consumer<Rig> again) {
		Rig rig = Rig.aboard(helper, ModBlocks.HINGE, List.of());
		Quaterniond tipped = new Quaterniond().rotateX(Math.PI / 2.0 + TILT_YAW);
		Vector3d front = new Vector3d();
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 0.4);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> rig.place(TILT_OFFSET, tipped))
			.thenExecuteAfter(3, () -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
				helper.assertValueEqual(SEBlock.facing(rig.root().base.getBlockState()), Direction.SOUTH, "préparation : base posée face au sud");
				// Avant tout tick : les réglages tournés avec la grille suffisent, la base n'a pas encore pu relire son lien.
				helper.assertTrue(axisGap(rig.root().base) < 1.0e-9, "sens de l'axe gardé par la conversion : écart " + axisGap(rig.root().base));
				if (oldSave) {
					rig.reloadWorldBase("axis_reversed");
					helper.assertTrue(axisGap(rig.root().base) > 1.0, "préparation : sens de l'axe oublié : écart " + axisGap(rig.root().base));
				}
			})
			.thenExecuteAfter(5, () -> {
				JointBaseBlockEntity base = rig.root().base;
				front.set(headFront(rig.root().head));
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			})
			.thenWaitUntil(() -> helper.assertTrue(rig.root().head.dock().links().isEmpty() && rig.root().head.dock().cluster() == null, "tête libre"))
			.thenExecute(() -> {
				again.accept(rig);
				rig.root().head = JointTests.requireHead(helper, rig.root().base);
			})
			.thenWaitUntil(rig::linked)
			.thenWaitUntil(rig::atTarget)
			.thenExecuteAfter(2, () -> {
				double gap = headFront(rig.root().head).distance(front);
				helper.assertTrue(gap < 1.0e-6, "avant de la tête revenu où il était : écart " + gap);
			})
			.thenSucceed();
	}

	/** Écart entre l'axe qu'une base du monde donnerait à une tête et celui de son lien (2 : opposés). */
	private static double axisGap(JointBaseBlockEntity base) {
		return base.axis().axis().distance(base.worldLink().axis().axis());
	}

	/** Direction de l'avant du bloc de tête, dans le monde. */
	private static Vector3d headFront(ShipEntity head) {
		Direction facing = SEBlock.facing(head.getBlockState(BlockPos.ZERO));
		return JointTests.worldOf(head).applyDirection(new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ()), new Vector3d());
	}

	/** Vaisseau couché sur le côté (un quart de tour de roulis et un peu plus) : l'axe du rotor, vertical à bord, est posé couché. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipToWorldOnItsSideKeepsHeadRotor(GameTestHelper helper) {
		shipToWorld(helper, ModBlocks.ROTOR, 0.7, new Quaterniond().rotateZ(-Math.PI / 2.0 - TILT_YAW));
	}

	/** Rotor et piston sur la même grille : chacun garde sa tête, dans les deux sens. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void twoHeadsOnTheSameGridStayLinked(GameTestHelper helper) {
		Rig rig = Rig.inWorld(helper, ModBlocks.ROTOR, List.of(new BlockPos(5, -1, 0), new BlockPos(4, -1, 0), new BlockPos(3, -1, 0)));
		BlockPos second = WORLD_BASE.offset(5, 0, 0);
		helper.setBlock(second, JointTests.base(ModBlocks.PISTON, Direction.UP));
		Joint piston = new Joint(helper.getBlockEntity(second, JointBaseBlockEntity.class), null);
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				piston.base.setAutoHead(false);
				if (JointTests.head(helper, piston.base) == null) {
					helper.assertValueEqual(JointHeads.spawnFree(piston.base, piston.base.gridContext()), JointHeads.Result.SPAWNED,
						"préparation : tête du piston");
				}
				piston.head = JointTests.requireHead(helper, piston.base);
				rig.joints.add(piston);
				command(rig.root().base, 0.7);
				command(piston.base, 1.25);
			})
			.thenWaitUntil(rig::linked)
			.thenWaitUntil(rig::atTarget)
			.thenExecute(rig::tune)
			.thenExecuteAfter(2, () -> {
				rig.assemble();
				rig.assertKept("aussitôt après l'assemblage");
				rig.assertHeadsStill("aussitôt après l'assemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après l'assemblage");
				rig.assertGroups("20 ticks après l'assemblage");
				rig.tilt();
			})
			.thenExecuteAfter(3, () -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage");
				rig.assertGroups("20 ticks après le désassemblage");
			})
			.thenSucceed();
	}

	// --- 4 : articulation en mouvement ---------------------------------------------------------------------------------

	/** L'articulation bouge et a déjà fait un peu de chemin. */
	private static void spinning(GameTestHelper helper, Rig rig) {
		JointBaseBlockEntity base = rig.root().base;
		helper.assertTrue(base.value() > 0.3 && Math.abs(base.rate() - SPIN) < 1.0e-9,
			"préparation : articulation en mouvement : " + base.value() + ", " + base.rate() + " par seconde (" + base.status() + ")");
	}

	/** 20 ticks après la conversion : toujours liée, et elle a continué (au moins la moitié du trajet prévu). */
	private static void stillSpinning(GameTestHelper helper, Rig rig, String when) {
		Joint joint = rig.root();
		rig.assertLinks(when);
		rig.assertGroups(when);
		helper.assertTrue(joint.base.value() - joint.value > 0.5 * SPIN, when + " : l'articulation ne bouge plus : " + joint.value + " → "
			+ joint.base.value() + " (" + joint.base.status() + ")");
	}

	/** Rotor en mouvement. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void movingJointKeepsHeadBothWays(GameTestHelper helper) {
		movingBothWays(helper, ModBlocks.ROTOR);
	}

	/** Piston en mouvement. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void movingPistonKeepsHeadBothWays(GameTestHelper helper) {
		movingBothWays(helper, ModBlocks.PISTON);
	}

	/** Piston à sa vraie taille, en mouvement. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void movingSizedPistonKeepsHeadBothWays(GameTestHelper helper) {
		movingBothWays(helper, ModBlocks.PISTON_1X1X2);
	}

	/** Charnière en mouvement. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void movingHingeKeepsHeadBothWays(GameTestHelper helper) {
		movingBothWays(helper, ModBlocks.HINGE);
	}

	/** Articulation en mouvement pendant l'assemblage, puis pendant le désassemblage du vaisseau obtenu : liée et mobile après chacun. */
	private static void movingBothWays(GameTestHelper helper, Block block) {
		Rig rig = Rig.inWorld(helper, block, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.root().base.setVelocity(SPIN);
			})
			.thenWaitUntil(() -> spinning(helper, rig))
			.thenExecute(() -> {
				rig.assemble();
				rig.assertKept("aussitôt après l'assemblage");
				rig.assertHeadsStill("aussitôt après l'assemblage");
			})
			.thenExecuteAfter(20, () -> {
				stillSpinning(helper, rig, "20 ticks après l'assemblage");
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> stillSpinning(helper, rig, "20 ticks après le désassemblage"))
			.thenSucceed();
	}

	/** Rotor qui tourne à bord d'un vaisseau pendant son désassemblage. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void movingJointKeepsHeadToWorld(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.root().base.setVelocity(SPIN);
			})
			.thenWaitUntil(() -> spinning(helper, rig))
			.thenExecute(() -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> stillSpinning(helper, rig, "20 ticks après le désassemblage"))
			.thenSucceed();
	}

	// --- 5 : chaîne d'articulations ------------------------------------------------------------------------------------

	/** Rotor, piston sur sa tête, charnière sur celle du piston, bras sur la dernière tête. */
	private static void chain(Rig rig) {
		Joint root = rig.root();
		root.head = JointTests.requireHead(rig.helper, root.base);
		root.base.setAutoHead(false);
		JointTests.weldHead(root.head);
		rig.stack(ModBlocks.PISTON);
		rig.stack(ModBlocks.HINGE);
		rig.addArm(rig.joints.getLast().head);
	}

	/** Cibles de la chaîne, une fois tous ses liens actifs (un rotor rapide qui part avant éloignerait la tête suivante de son lien). */
	private static void commandChain(Rig rig) {
		command(rig.joints.get(0).base, 0.5);
		command(rig.joints.get(1).base, 1.5);
		command(rig.joints.get(2).base, 0.4);
	}

	/** Chaîne de trois articulations, base racine du monde : assemblage puis désassemblage du vaisseau obtenu, tous les liens restent. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void chainKeepsAllLinks(GameTestHelper helper) {
		Rig rig = Rig.inWorld(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> chain(rig))
			.thenWaitUntil(rig::linked)
			.thenExecute(() -> commandChain(rig))
			.thenWaitUntil(rig::atTarget)
			.thenExecute(rig::tune)
			.thenExecuteAfter(2, () -> {
				rig.assemble();
				rig.assertKept("aussitôt après l'assemblage");
				rig.assertHeadsStill("aussitôt après l'assemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après l'assemblage");
				rig.assertGroups("20 ticks après l'assemblage");
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage");
				rig.assertGroups("20 ticks après le désassemblage");
			})
			.thenSucceed();
	}

	/** La même chaîne, base racine à bord d'un vaisseau décalé et tourné, désassemblé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 400)
	public void chainKeepsAllLinksToWorld(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> chain(rig))
			.thenWaitUntil(rig::linked)
			.thenExecute(() -> commandChain(rig))
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				rig.tilt();
			})
			.thenExecuteAfter(3, () -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage");
				rig.assertGroups("20 ticks après le désassemblage");
			})
			.thenSucceed();
	}

	// --- 6 : tête collée à la grille de sa base ------------------------------------------------------------------------

	/** Le bras du piston sorti d'un bloc touche, face contre face, le haut du pilier de la grille de la base. */
	private static void assertTouching(GameTestHelper helper, Rig rig) {
		Joint joint = rig.root();
		BlockPos pillar = joint.base.gridPos().offset(PILLAR.getLast());
		BlockState state = joint.ship != null ? joint.ship.getBlockState(pillar) : helper.getLevel().getBlockState(pillar);
		helper.assertTrue(state.is(ModBlocks.LIGHT_ARMOR_BLOCK), "préparation : pilier de la grille de la base : " + state);
		LocalTransform baseWorld = joint.ship != null ? JointTests.worldOf(joint.ship) : LocalTransform.IDENTITY;
		Vector3d arm = baseWorld.inverse().compose(JointTests.worldOf(joint.head)).apply(1.5, 1.5, 0.5, new Vector3d());
		double distance = arm.distance(pillar.getX() + 0.5, pillar.getY() + 0.5, pillar.getZ() + 0.5);
		helper.assertTrue(Math.abs(distance - 1.0) < 1.0e-6, "préparation : bras collé au pilier : centres à " + distance);
	}

	/** Bras collé à un autre bloc de la grille de la base : assemblage puis désassemblage, tête liée, aucun bloc perdu ni doublé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void headTouchingItsBaseGridStaysLinked(GameTestHelper helper) {
		Rig rig = Rig.inWorld(helper, ModBlocks.PISTON, PILLAR);
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 1.0);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(rig::tune)
			.thenExecuteAfter(2, () -> {
				assertTouching(helper, rig);
				int headBlocks = rig.root().head.getStorage().blockCount();
				rig.assemble();
				rig.assertKept("aussitôt après l'assemblage");
				helper.assertValueEqual(rig.root().head.getStorage().blockCount(), headBlocks, "blocs de la tête après l'assemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après l'assemblage");
				int headBlocks = rig.root().head.getStorage().blockCount();
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
				helper.assertValueEqual(rig.root().head.getStorage().blockCount(), headBlocks, "blocs de la tête après le désassemblage");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le désassemblage"))
			.thenSucceed();
	}

	/** Le même contact à bord d'un vaisseau décalé et tourné, désassemblé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void headTouchingItsBaseGridStaysLinkedToWorld(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.PISTON, PILLAR);
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 1.0);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				rig.tilt();
			})
			.thenExecuteAfter(3, () -> {
				assertTouching(helper, rig);
				int headBlocks = rig.root().head.getStorage().blockCount();
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
				helper.assertValueEqual(rig.root().head.getStorage().blockCount(), headBlocks, "blocs de la tête après le désassemblage");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le désassemblage"))
			.thenSucceed();
	}

	// --- 7 et 8 : désassembler la tête ---------------------------------------------------------------------------------

	/** Désassembler la tête d'une base à bord convertit toute la construction : la base passe dans le monde, la tête reste un vaisseau. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void disassemblingTheHeadConvertsTheWholeShip(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 0.7);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				rig.tilt();
			})
			.thenExecuteAfter(3, () -> {
				rig.remember();
				ShipOperationResult result = ShipDisassembler.disassemble(rig.root().head);
				helper.assertFalse(rig.root().head.isRemoved(), "la tête a été désassemblée seule (vaisseau de la base "
					+ (rig.ship().isRemoved() ? "retiré" : "toujours là, liens : " + links(rig.ship())) + ")");
				rig.disassembled(result);
				rig.assertKept("aussitôt après le désassemblage de la tête");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage de la tête");
				rig.assertGroups("20 ticks après le désassemblage de la tête");
			})
			.thenSucceed();
	}

	/** La base est déjà dans le monde : désassembler sa tête est refusé, rien ne change. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void disassemblingAWorldHeadIsRefused(GameTestHelper helper) {
		Rig rig = Rig.inWorld(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(rig::arm)
			.thenExecuteAfter(2, () -> {
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.root().head), before, "joint.convert.already_static", "tête d'une base du monde");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le refus"))
			.thenSucceed();
	}

	// --- 9 à 11 : refus en entier --------------------------------------------------------------------------------------

	/**
	 * Vaisseau décalé de 0,6 bloc vers le haut, piston sorti de 1,3 : le recalage sur la grille du monde le monterait de 0,4 bloc, et
	 * le bras, juste sous une pierre, y entrerait de 0,3 bloc. Refus, rien n'a changé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void obstructedArmRefusesWholeDisassembly(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.PISTON, List.of());
		// Base en y = 4, tête en 5 + 1,3, second bloc du bras de 7,3 à 8,3 ; décalé : 7,9 à 8,9 ; recalé : 8,3 à 9,3.
		BlockPos stone = new BlockPos(11, 9, 3);
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 1.3);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				rig.place(new Vector3d(0.0, 0.6, 0.0), 0.0);
			})
			.thenExecuteAfter(3, () -> {
				double top = JointTests.worldOf(rig.root().head).apply(1.5, 2.0, 0.5, new Vector3d()).y;
				double floor = helper.absolutePos(stone).getY();
				helper.assertTrue(top < floor && top + 0.4 > floor + 0.25, "préparation : dessus du bras à " + (top - floor) + " de la pierre");
				helper.setBlock(stone, Blocks.STONE);
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship()), before, "joint.convert.arm_obstructed", "bras qui entrerait dans une pierre");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le refus"))
			.thenSucceed();
	}

	/**
	 * Zone protégée qui ne couvre que la case du bloc de tête d'un rotor, pas un seul bloc posé (audit de sécurité de la 0.3.0) : refus
	 * entier, rien n'a changé ; protection levée, le même joueur désassemble et la tête suit.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void protectedHeadCellRefusesDisassembly(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		TestPlayers.Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(2, 1, 1), TestPlayers.uniqueName("tete"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		// Base en (10, 4, 3) : une fois le vaisseau redressé, sa tête est juste au-dessus.
		BlockPos head = new BlockPos(10, 5, 3);
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.place(new Vector3d(), 0.35);
			})
			.thenExecuteAfter(3, () -> {
				rig.remember();
				Zone before = Zone.capture(helper);
				DisassemblyProtectionGameTests.claim(helper, player, head, head, false);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship(), player), before, "ship.protected", "case de la tête protégée");
				DisassemblyProtectionGameTests.release(player);
				rig.disassembled(ShipDisassembler.disassemble(rig.ship(), player));
				rig.assertLinks("protection levée");
			})
			.thenSucceed();
	}

	/** Long bras à l'est de la tête, à la hauteur du premier bloc du bras. */
	private static final List<BlockPos> LONG_ARM = List.of(new BlockPos(2, 1, 0), new BlockPos(3, 1, 0), new BlockPos(4, 1, 0), new BlockPos(5, 1, 0));
	/** Case du bout de ce bras une fois le vaisseau redressé (relative au test) : base en (10, 4, 3), tête en y = 5, bras en y = 6. */
	private static final BlockPos LONG_ARM_TIP = new BlockPos(15, 6, 3);

	/**
	 * Rotor à zéro et vaisseau tourné de 0,35 rad : redressé, le long bras retombe exactement sur les cases du monde, et son bout sur
	 * celle de l'obstacle, libre avant. Toutes ses faces sont alors sur celles de l'obstacle : seul son intérieur le voit.
	 */
	private static void alignedArm(GameTestHelper helper, Runnable obstacle, String why) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				LONG_ARM.forEach(pos -> rig.root().head.setBlockState(pos, TopologyTests.armor()));
				rig.place(new Vector3d(), 0.35);
				obstacle.run();
			})
			.thenExecuteAfter(3, () -> {
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship()), before, "joint.convert.arm_obstructed", why);
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le refus"))
			.thenSucceed();
	}

	/** Bras qui retomberait, aligné, dans une pierre. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void alignedArmInsideAStoneRefusesDisassembly(GameTestHelper helper) {
		alignedArm(helper, () -> helper.setBlock(LONG_ARM_TIP, Blocks.STONE), "bras aligné dans une pierre");
	}

	/** Bras qui retomberait dans la coque d'un vaisseau voisin. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void armInsideAnotherShipRefusesDisassembly(GameTestHelper helper) {
		alignedArm(helper, () -> DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, TopologyTests.armor()), LONG_ARM_TIP),
			"bras aligné dans un autre vaisseau");
	}

	/**
	 * Vaisseau debout sur une jambe à piston sortie de 1,7, le pied posé sur une pierre : la hauteur la plus proche enfoncerait le pied
	 * de 0,3 bloc dans la pierre. Le vaisseau est posé à la case du dessus, pas refusé.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void shipStandingOnAPistonLegIsPlacedOneBlockHigher(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.PISTON, List.of());
		// Jambe à l'est du pont : son pied est deux blocs sous le bas de la tête, soit 0,7 au-dessus du bas de la base (y = 4) ; décalé
		// de 0,3 : pied en y = 5, sur la pierre.
		List<BlockPos> leg = List.of(new BlockPos(2, 1, 0), new BlockPos(3, 1, 0), new BlockPos(3, 0, 0), new BlockPos(3, -1, 0), new BlockPos(3, -2, 0));
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 1.7);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				leg.forEach(pos -> rig.root().head.setBlockState(pos, TopologyTests.armor()));
				rig.place(new Vector3d(0.0, 0.3, 0.0), 0.0);
				helper.setBlock(new BlockPos(13, 4, 3), Blocks.STONE);
			})
			.thenExecuteAfter(3, () -> {
				double foot = JointTests.worldOf(rig.root().head).apply(3.5, -2.0, 0.5, new Vector3d()).y - helper.absolutePos(BlockPos.ZERO).getY();
				helper.assertTrue(Math.abs(foot - 5.0) < 0.01, "préparation : pied posé sur la pierre : " + foot);
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
				helper.assertValueEqual(rig.root().base.getBlockPos().getY(), helper.absolutePos(new BlockPos(0, 5, 0)).getY(), "hauteur de la base posée");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le désassemblage"))
			.thenSucceed();
	}

	/**
	 * Joueur debout sur le bras, contre le pilier de la grille : le recalage rapproche le pilier de l'endroit où il était, mais il suit
	 * le bras. Il ne gêne pas le désassemblage et reste à sa place sur le bras.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void passengerOfTheArmFollowsIt(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, PILLAR);
		Vec3 feet = new Vec3(1.6, 2.0, 0.5);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.place(new Vector3d(0.3, 0.0, 0.0), 0.0);
				player[0] = ProjectileTests.attachedPlayer(helper, rig.root().head, feet, 0.0F);
				TestCleanups.always(helper, () -> ProjectileTests.remove(helper, player[0]));
			})
			.thenExecuteAfter(1, () -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
				ShipAttachment attachment = ShipAttachable.of(player[0]);
				helper.assertTrue(attachment != null && attachment.shipId == rig.root().head.getId(), "le joueur n'est plus à bord du bras");
				helper.assertTrue(attachment.feet.distanceTo(feet) < 0.05, "le joueur a bougé sur le bras : " + attachment.feet);
			})
			.thenSucceed();
	}

	/**
	 * Le bras est téléporté avec sa base désassemblée : un pas du même tick à travers la vitre d'un vaisseau voisin, que rien n'a encore jugé, n'y
	 * mène pas le joueur ; il reste à bord du bras, et son pas suivant est accepté.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void aStepThenADisassemblyDoNotCrossANeighbour(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, PILLAR);
		Vec3 feet = new Vec3(1.6, 2.0, 0.5);
		ServerPlayer[] player = new ServerPlayer[1];
		double pane = 4.5;
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.place(new Vector3d(0.3, 0.0, 0.0), 0.0);
				ShipBlockStorage storage = new ShipBlockStorage();
				TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(3, 1, 0), Blocks.GLASS_PANE.defaultBlockState()
					.setValue(CrossCollisionBlock.EAST, true).setValue(CrossCollisionBlock.WEST, true));
				Vec3 at = helper.relativeVec(rig.root().head.getTransform().toWorld(feet));
				TopologyTests.spawn(helper, storage, new BlockPos(10, (int) Math.round(at.y), 4)).setAnchored(true);
				player[0] = ProjectileTests.attachedPlayer(helper, rig.root().head, feet, 0.0F);
				TestCleanups.always(helper, () -> ProjectileTests.remove(helper, player[0]));
			})
			.thenExecuteAfter(1, () -> {
				double z = helper.relativeVec(player[0].position()).z;
				helper.assertTrue(Math.abs(z - 3.5) < 0.01, "montage : joueur en z " + z);
				HeldPlaceGameTests.send(player[0], rig.root().head, feet.add(0.0, 0.0, 1.45));
				helper.assertTrue(ShipAttachable.of(player[0]).feet.z > 1.9, "montage : pas refusé");
				rig.disassemble();
			})
			.thenExecuteAfter(1, () -> {
				double z = helper.relativeVec(player[0].position()).z;
				helper.assertTrue(z < pane - 0.3, "de l'autre côté de la vitre : z " + z);
				helper.assertTrue(ShipAttachable.isAttached(player[0]), "détaché");
				HeldPlaceGameTests.send(player[0], rig.root().head, feet.add(-0.2, 0.0, 0.0));
				helper.assertTrue(ShipAttachable.of(player[0]).feet.x < 1.5, "pas suivant refusé");
			})
			.thenSucceed();
	}

	/** Comme ci-dessus, joueur assis à un poste du bras (passager, pas attaché) : il ne gêne pas non plus et reste assis. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void seatedPlayerOfTheArmFollowsIt(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, PILLAR);
		BlockPos seat = new BlockPos(1, 2, 0);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				ShipEntity head = rig.root().head;
				head.setBlockState(seat, JointTests.base(ModBlocks.PILOT_SEAT, Direction.NORTH));
				rig.place(new Vector3d(0.4, 0.0, 0.0), 0.0);
				player[0] = ProjectileTests.worldPlayer(helper, head.getTransform().toWorld(new Vec3(1.5, 2.0, 0.5)), 0.0F, 0.0F);
				TestCleanups.always(helper, () -> ProjectileTests.remove(helper, player[0]));
				helper.assertValueEqual(head.trySeat(player[0], seat), InteractionResult.SUCCESS, "préparation : joueur assis sur le bras");
			})
			.thenExecuteAfter(2, () -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(5, () -> helper.assertTrue(player[0].getVehicle() == rig.root().head, "le joueur n'est plus assis sur le bras"))
			.thenSucceed();
	}

	/** Protection active : A ne peut pas embarquer sa base si la tête appartient à B, non allié. Refus, rien n'a changé. */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 300)
	public void foreignHeadRefusesWholeAssembly(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Rig rig = Rig.inWorld(helper, ModBlocks.ROTOR, List.of());
		Probe a = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 3), TestPlayers.validName("jointa"), false);
		Probe b = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(4, 1, 3), TestPlayers.validName("jointb"), false);
		TestCleanups.always(helper, () -> {
			TestPlayers.disconnect(helper, a);
			TestPlayers.disconnect(helper, b);
		});
		for (BlockPos offset : List.of(BlockPos.ZERO, new BlockPos(1, 0, 0), new BlockPos(-1, 0, 0))) {
			helper.getBlockEntity(WORLD_BASE.offset(offset), SEBlockEntity.class).setPlacer(a.getUUID(), a.getScoreboardName());
		}
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.root().head.setOwner(b.getUUID(), b.getScoreboardName());
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(AccessRules.active(level.getServer()), "préparation : protection active");
				helper.assertTrue(AccessRules.mayAccess(a, a.getUUID(), a.getScoreboardName())
					&& !AccessRules.mayAccess(a, b.getUUID(), b.getScoreboardName()), "préparation : A et B ne sont pas alliés");
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipAssembler.assemble(level, rig.root().base.getBlockPos(), a), before, "ship.owned_by", "tête d'un joueur non allié");
				helper.assertValueEqual(rig.root().head.owner(), b.getUUID(), "propriétaire de la tête");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le refus"))
			.thenSucceed();
	}

	/**
	 * La tête de la racine est déchargée, connue du seul registre dans un chunk lointain jamais chargé (copie hors du niveau notée au
	 * registre, comme {@code ShipLimitGameTests.Scene#unloaded}).
	 */
	private static void unloadHeadFarAway(GameTestHelper helper, Rig rig) {
		ServerLevel level = helper.getLevel();
		ShipEntity head = rig.root().head;
		ShipEntity copy = TopologyTests.read(helper, TopologyTests.save(helper, head));
		head.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		copy.setPose(new Vector3d(copy.getTransform().position()).add(100_000.0, 0.0, 0.0), new Quaterniond(copy.getTransform().rotation()));
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		registry.update(copy);
		UUID uuid = head.getUUID();
		TestCleanups.always(helper, () -> registry.remove(uuid));
	}

	/** La tête n'est pas dans le niveau, mais le registre la connaît dans un chunk non chargé. */
	private static void assertHeadFarAway(GameTestHelper helper, Rig rig) {
		ServerLevel level = helper.getLevel();
		UUID uuid = rig.root().head.getUUID();
		helper.assertTrue(level.getEntity(uuid) == null, "préparation : tête absente du niveau");
		ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(uuid);
		helper.assertTrue(entry != null, "préparation : tête connue du registre");
		BlockPos pos = BlockPos.containing(entry.position());
		helper.assertTrue(level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null, "préparation : chunk de la tête non chargé");
		helper.assertTrue(uuid.equals(JointHeads.headShip(rig.root().base)), "préparation : la base attend toujours sa tête");
	}

	/** Tête non chargée : la grille de la base du monde n'est pas assemblée sans elle. Refus, rien n'a changé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void missingHeadPartRefusesConversion(GameTestHelper helper) {
		Rig rig = Rig.inWorld(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				unloadHeadFarAway(helper, rig);
			})
			.thenExecuteAfter(3, () -> {
				assertHeadFarAway(helper, rig);
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipAssembler.assemble(helper.getLevel(), rig.root().base.getBlockPos()), before, "joint.convert.part_unloaded", "tête non chargée");
			})
			.thenSucceed();
	}

	/** Tête non chargée : le vaisseau de la base n'est pas désassemblé sans elle. Refus, rien n'a changé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void missingHeadPartRefusesDisassembly(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				unloadHeadFarAway(helper, rig);
			})
			.thenExecuteAfter(3, () -> {
				assertHeadFarAway(helper, rig);
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship()), before, "joint.convert.part_unloaded", "tête non chargée");
			})
			.thenSucceed();
	}

	/** Tête ancrée : elle ne peut pas suivre le recalage de la grille. Désassemblage refusé en entier, rien n'a changé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void anchoredArmRefusesWholeDisassembly(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				rig.tilt();
				rig.root().head.setAnchored(true);
			})
			.thenExecuteAfter(3, () -> {
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship()), before, "joint.convert.arm_fixed", "bras ancré");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le refus"))
			.thenSucceed();
	}

	// --- Convertisseur de grille en main -------------------------------------------------------------------------------

	/** Clic droit du convertisseur, debout ou accroupi, par un joueur placé à 2,5 blocs du bras de la tête et qui le regarde. */
	private static void convertArm(GameTestHelper helper, Rig rig, Probe player, boolean crouched) {
		Vector3d arm = JointTests.worldOf(rig.root().head).apply(1.5, 1.5, 0.5, new Vector3d());
		player.setShiftKeyDown(crouched);
		player.setPose(crouched ? Pose.CROUCHING : Pose.STANDING);
		player.snapTo(arm.x, arm.y - player.getEyeHeight(), arm.z + 2.5, 180.0F, 0.0F);
		player.setYHeadRot(180.0F);
		// Un joueur de test ne tique pas : sans cela, le délai de recharge du clic précédent ne finirait jamais.
		player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
		player.gameMode.useItem(player, helper.getLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND);
	}

	/**
	 * Convertisseur en main, un joueur ne vise que la tête : debout, la grille de sa base du monde est assemblée ; accroupi, le
	 * vaisseau de sa base revient dans le monde. La tête reste liée dans les deux sens.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void converterOnTheHeadConvertsTheWholeConstruction(GameTestHelper helper) {
		Rig rig = Rig.inWorld(helper, ModBlocks.ROTOR, List.of());
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 3), TestPlayers.validName("jointc"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRID_CONVERTER));
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(rig::arm)
			.thenExecuteAfter(2, () -> {
				rig.remember();
				Joint joint = rig.root();
				BlockPos pos = joint.base.getBlockPos();
				convertArm(helper, rig, player, false);
				DockLink link = joint.head.dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO);
				UUID uuid = link == null ? null : link.other().shipOrNull();
				ShipEntity ship = uuid != null && helper.getLevel().getEntity(uuid) instanceof ShipEntity found ? found : null;
				helper.assertTrue(ship != null, "la grille de la base n'a pas été assemblée (liens de la tête : " + links(joint.head) + ")");
				helper.assertTrue(player.shown("message.spacecraft.ship.assemble.success_joints"), "message d'assemblage articulé");
				joint.ship = ship;
				joint.base = TopologyTests.hosted(helper, ship, pos.subtract(ship.getSeedOrigin()), JointBaseBlockEntity.class);
				rig.assertKept("aussitôt après l'assemblage");
				helper.assertValueEqual(ship.owner(), player.getUUID(), "propriétaire du vaisseau assemblé");
			})
			.thenExecuteAfter(20, () -> {
				rig.remember();
				ShipEntity ship = rig.ship();
				convertArm(helper, rig, player, true);
				helper.assertTrue(ship.isRemoved(), "le vaisseau de la base n'a pas été désassemblé : " + player.overlays);
				helper.assertTrue(player.shown("message.spacecraft.ship.disassemble.success_joints"), "message de désassemblage articulé");
				rig.disassembled(ShipOperationResult.success(Component.empty(), null));
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage");
				rig.assertGroups("20 ticks après le désassemblage");
			})
			.thenSucceed();
	}

	// --- 12 : vaisseau amarré au bras ----------------------------------------------------------------------------------

	/** Connecteur du bras, posé par {@link #moor}. */
	private static final BlockPos ARM_CONNECTOR = new BlockPos(2, 1, 0);

	/** Amarre au bras, par connecteur, un vaisseau de blocs {@code storage} (connecteur en {@link DockingTests#CONNECTOR_B}, face à l'ouest). */
	private static ShipEntity moor(GameTestHelper helper, Rig rig, ShipBlockStorage storage) {
		ShipEntity head = rig.root().head;
		head.setBlockState(ARM_CONNECTOR, DockingTests.connector(Direction.EAST));
		ShipEntity visitor = DockingTests.spawn(helper, storage, new BlockPos(20, 10, 3));
		// Connecteur du visiteur dans la case (3, 1, 0) de la tête, faces confondues.
		Vector3d center = new Vector3d(visitor.getCenterOfMass()).add(3.0, 1.0, 0.0);
		visitor.setPose(head.getTransform().localToWorld(center, new Vector3d()), new Quaterniond(head.getTransform().rotation()));
		return visitor;
	}

	/** Un tick après {@link #moor} : verrouille le connecteur s'il ne l'a pas fait seul. */
	private static void lock(GameTestHelper helper, Rig rig, ShipEntity visitor) {
		if (!DockingTests.linked(visitor, DockingTests.CONNECTOR_B, DockLink.Kind.CONNECTOR)) {
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(rig.root().head, ARM_CONNECTOR, visitor, DockingTests.CONNECTOR_B),
				DockingService.LockResult.LOCKED, "préparation : amarrage au bras");
		}
	}

	/** {@code visitor} est toujours un vaisseau, amarré au bras, à la même place par rapport à la tête. */
	private static void assertMoored(GameTestHelper helper, Rig rig, ShipEntity visitor, LocalTransform relative) {
		ShipEntity head = rig.root().head;
		helper.assertTrue(!visitor.isRemoved(), "le vaisseau amarré n'est plus un vaisseau");
		DockLink out = visitor.dock().linkAt(DockLink.Kind.CONNECTOR, DockingTests.CONNECTOR_B);
		DockLink in = head.dock().linkAt(DockLink.Kind.CONNECTOR, ARM_CONNECTOR);
		helper.assertTrue(out != null && head.getUUID().equals(out.other().shipOrNull()) && in != null
			&& visitor.getUUID().equals(in.other().shipOrNull()), "vaisseau désamarré de la tête : " + links(visitor) + ", " + links(head));
		double moved = DockingTests.deviation(DockingTests.relative(visitor, head), relative);
		helper.assertTrue(moved < POSE_TOLERANCE, "vaisseau amarré déplacé par rapport à la tête : " + moved);
	}

	/** Un vaisseau amarré par connecteur au bras n'est pas une partie de la construction : il reste un vaisseau, amarré à la tête. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void dockedShipIsNotConverted(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.PISTON, List.of());
		ShipEntity[] docked = new ShipEntity[1];
		LocalTransform[] relative = new LocalTransform[1];
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 1.25);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				docked[0] = moor(helper, rig, DockingTests.simpleB());
			})
			.thenExecuteAfter(1, () -> lock(helper, rig, docked[0]))
			.thenExecuteAfter(2, () -> {
				ShipCluster cluster = rig.ship().dock().cluster();
				helper.assertTrue(cluster != null && cluster.size() == 3, "préparation : groupe de trois vaisseaux : " + cluster);
				rig.tilt();
			})
			.thenExecuteAfter(3, () -> {
				relative[0] = DockingTests.relative(docked[0], rig.root().head);
				assertMoored(helper, rig, docked[0], relative[0]);
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
				assertMoored(helper, rig, docked[0], relative[0]);
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après le désassemblage");
				rig.assertGroups("20 ticks après le désassemblage");
				assertMoored(helper, rig, docked[0], relative[0]);
			})
			.thenSucceed();
	}

	/** Bras amarré à un vaisseau plus lourd que la construction : il ne doit pas tourner autour d'elle. Refus, rien n'a changé. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void armDockedToAHeavierShipRefusesDisassembly(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		ShipBlockStorage heavy = DockingTests.simpleB();
		TopologyTests.box(heavy, new BlockPos(1, 0, 0), new BlockPos(6, 1, 1), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		ShipEntity[] docked = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				docked[0] = moor(helper, rig, heavy);
			})
			.thenExecuteAfter(1, () -> lock(helper, rig, docked[0]))
			.thenExecuteAfter(2, rig::tilt)
			.thenExecuteAfter(3, () -> {
				double mass = rig.ship().getMass() + rig.root().head.getMass();
				helper.assertTrue(docked[0].getMass() > mass, "préparation : vaisseau plus lourd : " + docked[0].getMass() + " contre " + mass);
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship()), before, "joint.convert.arm_fixed", "bras amarré à plus lourd");
			})
			.thenExecuteAfter(20, () -> rig.assertKept("20 ticks après le refus"))
			.thenSucceed();
	}

	/**
	 * Protection active : le vaisseau de B, amarré au bras de A, ne peut pas être déplacé par A ; et B ne peut pas désassembler le
	 * vaisseau de A en visant sa tête. Refus, rien n'a changé. Vaisseau de A ancré : cet environnement a de la gravité.
	 */
	@GameTest(environment = PROTECTION, structure = TALL, maxTicks = 300)
	public void foreignShipsAreNeitherMovedNorConverted(GameTestHelper helper) {
		Rig rig = Rig.aboard(helper, ModBlocks.ROTOR, List.of());
		rig.ship().setAnchored(true);
		Probe a = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 3), TestPlayers.validName("jointa"), false);
		Probe b = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(4, 1, 3), TestPlayers.validName("jointb"), false);
		TestCleanups.always(helper, () -> {
			TestPlayers.disconnect(helper, a);
			TestPlayers.disconnect(helper, b);
		});
		ShipEntity[] docked = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				docked[0] = moor(helper, rig, DockingTests.simpleB());
			})
			.thenExecuteAfter(1, () -> lock(helper, rig, docked[0]))
			.thenExecuteAfter(2, () -> {
				rig.ship().setOwner(a.getUUID(), a.getScoreboardName());
				rig.root().head.setOwner(a.getUUID(), a.getScoreboardName());
				docked[0].setOwner(b.getUUID(), b.getScoreboardName());
				rig.remember();
				Zone before = Zone.capture(helper);
				assertRefused(helper, ShipDisassembler.disassemble(rig.ship(), a), before, "ship.owned_by", "vaisseau de B amarré au bras de A");
				rig.root().head.setOwner(b.getUUID(), b.getScoreboardName());
				assertRefused(helper, ShipDisassembler.disassemble(rig.root().head, b), before, "ship.owned_by", "vaisseau de A visé par la tête de B");
			})
			.thenSucceed();
	}

	// --- 13 : rechargement ---------------------------------------------------------------------------------------------

	/** Tête et base du monde relues de leur NBT, puis assemblées : lien gardé avec la tête relue. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void linkSurvivesReloadThenConversion(GameTestHelper helper) {
		reloadThenConversion(helper, ModBlocks.ROTOR);
	}

	/** Même chose avec un piston à sa vraie taille. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void sizedPistonLinkSurvivesReloadThenConversion(GameTestHelper helper) {
		reloadThenConversion(helper, ModBlocks.PISTON_1X1X2);
	}

	private static void reloadThenConversion(GameTestHelper helper, Block block) {
		Rig rig = Rig.inWorld(helper, block, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 0.7);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(rig::tune)
			.thenExecuteAfter(2, () -> {
				rig.reloadHead();
				rig.reloadWorldBase();
			})
			.thenWaitUntil(rig::linked)
			.thenExecuteAfter(2, () -> {
				rig.assemble();
				rig.assertKept("aussitôt après l'assemblage");
				rig.assertHeadsStill("aussitôt après l'assemblage");
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après l'assemblage");
				rig.assertGroups("20 ticks après l'assemblage");
			})
			.thenSucceed();
	}

	/** Vaisseau désassemblé, puis tête et base du monde relues de leur NBT : lien gardé avec la tête relue. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void linkSurvivesConversionThenReload(GameTestHelper helper) {
		conversionThenReload(helper, ModBlocks.ROTOR);
	}

	/** Même chose avec un piston à sa vraie taille. */
	@GameTest(environment = NO_GRAVITY, structure = TALL, maxTicks = 300)
	public void sizedPistonLinkSurvivesConversionThenReload(GameTestHelper helper) {
		conversionThenReload(helper, ModBlocks.PISTON_1X1X2);
	}

	private static void conversionThenReload(GameTestHelper helper, Block block) {
		Rig rig = Rig.aboard(helper, block, List.of());
		helper.startSequence()
			.thenWaitUntil(rig::spawned)
			.thenExecute(() -> {
				rig.arm();
				command(rig.root().base, 0.7);
			})
			.thenWaitUntil(rig::atTarget)
			.thenExecute(() -> {
				rig.tune();
				rig.tilt();
			})
			.thenExecuteAfter(3, () -> {
				rig.disassemble();
				rig.assertKept("aussitôt après le désassemblage");
			})
			.thenExecuteAfter(2, () -> {
				rig.reloadHead();
				rig.reloadWorldBase();
			})
			.thenExecuteAfter(20, () -> {
				rig.assertKept("20 ticks après la relecture");
				rig.assertGroups("20 ticks après la relecture");
			})
			.thenSucceed();
	}
}
