package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedAnchor;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.earth.EarthClearance;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.earth.SpaceLayoutData;
import com.spacecraft.space.orbit.ArrivalFinder;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.transit.TransitPlan;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.parrot.Parrot;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Migration et sécurité de l'espace (P6C_DESIGN §I, étape 11). Lot isolé {@code earth_clearance} : l'End joue la tranche 0
 * (hôte de la Terre) et le Nether la tranche 1, la Terre de test {@link #TEST_EARTH} (h = 16) est dans le vide de l'End, ses
 * chunks sont forcés et générés pendant le lot ({@link #forceEarthChunks}).
 * <ul>
 *   <li>vaisseau chargé dans la Terre : noté à {@code ENTITY_LOAD}, sorti par la face la plus proche avant son premier tick
 *       (sortie notée avec 0 tick vécu), à la marge exacte, registre tenu à jour ; témoin hors de la marge laissé ;</li>
 *   <li>groupe amarré : le membre chargé suit le même décalage, le membre absent le reçoit à son chargement ;</li>
 *   <li>joueur connecté dans la Terre : téléporté au-dessus ; joueur sauvegardé à bord (ancre) laissé à sa restauration ;</li>
 *   <li>{@code /spacecraft earth audit} : vaisseaux de toutes les tranches d'après le registre, Terre d'abord, permission ;</li>
 *   <li>{@code SpaceLayoutData} v2 : migration faite au démarrage, purge des seuls émetteurs du monde de l'ancien espace,
 *       une seule fois ; fichier d'avant P6c lu en version 1, aller-retour du codec ;</li>
 *   <li>revue de P6c : entités embarquées d'un chunk chargé après le vaisseau (vaisseau retenu, puis déplacé avec elles) ;
 *       vaisseaux empilés le long de la même normale, sans chevauchement à l'arrivée ; copie arrivée d'une autre dimension
 *       dans la marge sortie, arrivée normale laissée.</li>
 * </ul>
 * Les tests du lot tournent ensemble : chacun a sa hauteur ou sa rangée dans la Terre de test.
 */
public class EarthClearanceGameTests {
	private static final String CLEARANCE = "spacecraft-test:earth_clearance";
	/** Terre de test : x ∈ [584,5 ; 616,5], y ∈ [104 ; 136], z ∈ [−616,5 ; −584,5], à ≈ 850 blocs de l'île centrale de l'End. */
	static final EarthLayout TEST_EARTH = new EarthLayout(600.5, 120.0, -600.5, 16.0, 8.0, 0.0, 0.0);
	/** Chunks forcés autour du centre de la Terre (rayon en chunks) : la Terre, la marge et les arrivées des sorties. */
	private static final int FORCED_RADIUS = 4;
	private static final double EPS = 1.0e-6;

	/** Force (ou rend) les chunks de l'End autour de la Terre de test et les génère tout de suite (mise en place du lot). */
	static void forceEarthChunks(MinecraftServer server, boolean force) {
		ServerLevel end = server.getLevel(Level.END);
		if (end == null) {
			return;
		}
		ChunkPos centre = ChunkPos.containing(BlockPos.containing(TEST_EARTH.centerX(), TEST_EARTH.centerY(), TEST_EARTH.centerZ()));
		for (int dx = -FORCED_RADIUS; dx <= FORCED_RADIUS; dx++) {
			for (int dz = -FORCED_RADIUS; dz <= FORCED_RADIUS; dz++) {
				end.setChunkForced(centre.x() + dx, centre.z() + dz, force);
				if (force) {
					end.getChunk(centre.x() + dx, centre.z() + dz);
				}
			}
		}
	}

	private static ServerLevel end(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		if (end == null) {
			throw helper.assertionException("le serveur de test n'a pas d'End");
		}
		helper.assertTrue(EarthClearance.isEarthHost(end) && SpaceRules.isSpaceLike(end), "l'End joue la tranche 0, hôte de la Terre");
		return end;
	}

	/** Le chunk de ce point est chargé avec ses entités et tické ; sinon, laisse travailler les fils de chargement. */
	private static boolean ready(ServerLevel level, BlockPos pos) {
		ChunkPos chunk = ChunkPos.containing(pos);
		if (level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null || !level.areEntitiesLoaded(chunk.pack())
			|| !level.isPositionEntityTicking(pos)) {
			OrbitGameTests.letLoadersWork();
			return false;
		}
		return true;
	}

	/** Cube de 3 × 3 × 3 blocs d'armure légère. */
	private static ShipBlockStorage cube() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 3; x++) {
			for (int y = 0; y < 3; y++) {
				for (int z = 0; z < 3; z++) {
					storage.setBlockState(new BlockPos(x, y, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		return storage;
	}

	/**
	 * Vaisseau relu d'une sauvegarde, comme un chunk rechargé : seul ce cas est sorti de la Terre (un vaisseau créé dans la
	 * partie ne l'est pas, voir {@code shipLoadedInsideTheEarthIsMovedOutBeforeItsFirstTick}).
	 */
	private static ShipEntity reloaded(ServerLevel level, ShipEntity fresh) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, level.registryAccess());
			fresh.saveWithoutId(output);
			ShipEntity loaded = new ShipEntity(ModEntities.SHIP, level);
			loaded.load(TagValueInput.create(reporter, level.registryAccess(), output.buildResult()));
			return loaded;
		}
	}

	private static Vec3 position(ShipEntity ship) {
		return new Vec3(ship.getTransform().position().x(), ship.getTransform().position().y(), ship.getTransform().position().z());
	}

	private static double earthDistance(ShipEntity ship) {
		AABB box = ship.getWorldBounds();
		return EarthMapping.distance(TEST_EARTH, box.getMinPosition(), box.getMaxPosition());
	}

	private static SpaceLayoutData.@Nullable Relocation relocation(MinecraftServer server, UUID entity) {
		List<SpaceLayoutData.Relocation> all = SpaceLayoutData.get(server).relocations();
		for (int i = all.size() - 1; i >= 0; i--) {
			if (all.get(i).entity().equals(entity)) {
				return all.get(i);
			}
		}
		return null;
	}

	private static void assertVec(GameTestHelper helper, Vec3 expected, Vec3 actual, double tolerance, String what) {
		helper.assertTrue(expected.distanceTo(actual) <= tolerance, what + " : attendu " + expected + ", obtenu " + actual);
	}

	// --- Vaisseaux ---------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau ajouté dans la Terre (10 blocs à l'est du centre) : noté à son chargement sans être déplacé ni tické, puis sorti
	 * par la face est avant son premier tick, bord ouest de ses blocs à 32 blocs du plan (y et z inchangés), sortie notée avec
	 * 0 tick vécu, registre des vaisseaux à la nouvelle pose. Témoin : un vaisseau à 44 blocs du dessus n'est pas noté ; un
	 * vaisseau créé dans la partie (pas relu d'une sauvegarde) dans la marge non plus, et reste en place.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 400)
	public void shipLoadedInsideTheEarthIsMovedOutBeforeItsFirstTick(GameTestHelper helper) {
		ServerLevel end = end(helper);
		MinecraftServer server = end.getServer();
		BlockPos origin = new BlockPos(609, 119, -602);
		BlockPos witnessOrigin = new BlockPos(600, 180, -602);
		// Vaisseau créé dans la partie (pas relu d'une sauvegarde) dans la marge, au-dessus de la Terre : laissé en place.
		BlockPos freshOrigin = new BlockPos(598, 142, -602);
		ShipEntity[] ships = new ShipEntity[3];
		Vec3[] freshBefore = new Vec3[1];
		Vec3[] before = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, origin) && ready(end, witnessOrigin), "chunks de la Terre de test pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity ship = reloaded(end, ShipEntity.create(end, cube(), origin));
				ShipEntity witness = reloaded(end, ShipEntity.create(end, cube(), witnessOrigin));
				helper.assertTrue(earthDistance(ship) == 0.0 && earthDistance(witness) > EarthLayout.CLEARANCE_MARGIN, "mise en place");
				before[0] = position(ship);
				ShipEntity fresh = ShipEntity.create(end, cube(), freshOrigin);
				helper.assertTrue(earthDistance(fresh) > 0.0 && earthDistance(fresh) < EarthLayout.CLEARANCE_MARGIN, "vaisseau neuf dans la marge");
				freshBefore[0] = position(fresh);
				helper.assertTrue(end.addFreshEntity(ship) && end.addFreshEntity(witness) && end.addFreshEntity(fresh), "vaisseaux ajoutés");
				helper.assertFalse(EarthClearance.isPending(fresh), "vaisseau créé dans la partie non noté");
				ships[2] = fresh;
				// ENTITY_LOAD est synchrone (chunk chargé) : noté, pas encore déplacé (hors du rappel des sections d'entités).
				helper.assertTrue(EarthClearance.isPending(ship), "vaisseau dans la Terre noté à son chargement");
				helper.assertFalse(EarthClearance.isPending(witness), "témoin hors de la marge non noté");
				helper.assertValueEqual(ship.tickCount, 0, "pas encore tické");
				assertVec(helper, before[0], position(ship), 0.0, "pas encore déplacé");
				ships[0] = ship;
				ships[1] = witness;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0] != null && !EarthClearance.isPending(ships[0]), "vaisseau toujours en attente"))
			.thenExecute(() -> {
				ShipEntity ship = ships[0];
				// Bord ouest des blocs en x = 609, plan est en 616,5 : 7,5 + 32 = 39,5 blocs vers +X.
				assertVec(helper, before[0].add(TEST_EARTH.maxX() + EarthLayout.CLEARANCE_MARGIN - origin.getX(), 0.0, 0.0), position(ship), EPS,
					"sorti par la face est jusqu'à la marge");
				helper.assertTrue(Math.abs(earthDistance(ship) - EarthLayout.CLEARANCE_MARGIN) < EPS, "à 32 blocs de la Terre : " + earthDistance(ship));
				SpaceLayoutData.Relocation relocation = relocation(server, ship.getUUID());
				helper.assertTrue(relocation != null, "sortie notée");
				helper.assertTrue(!relocation.player() && !relocation.group() && relocation.face() == EarthFace.EAST, "sortie : " + relocation);
				helper.assertValueEqual(relocation.ticks(), 0, "sorti avant son premier tick");
				helper.assertTrue(relocation.dimension() == Level.END, "niveau noté");
				assertVec(helper, before[0], relocation.from(), EPS, "position d'avant notée");
				assertVec(helper, position(ship), relocation.to(), EPS, "position d'après notée");
				ShipRegistry.Entry entry = ShipRegistry.get(server).get(ship.getUUID());
				helper.assertTrue(entry != null, "vaisseau au registre");
				assertVec(helper, position(ship), entry.position(), EPS, "registre à la nouvelle pose");
				helper.assertTrue(earthDistance(ships[1]) > EarthLayout.CLEARANCE_MARGIN && relocation(server, ships[1].getUUID()) == null,
					"témoin laissé");
				assertVec(helper, freshBefore[0], position(ships[2]), EPS, "vaisseau créé dans la partie laissé en place");
				helper.assertTrue(relocation(server, ships[2].getUUID()) == null, "aucune sortie notée pour le vaisseau neuf");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(ships[0].tickCount > 0, "le vaisseau tique ensuite normalement");
				helper.assertTrue(Math.abs(earthDistance(ships[0]) - EarthLayout.CLEARANCE_MARGIN) < EPS, "pas de seconde sortie");
				ships[0].discard();
				ships[1].discard();
				ships[2].discard();
			})
			.thenSucceed();
	}

	/**
	 * Groupe amarré : le vaisseau A, dans la Terre, a un lien vers B (chargé, hors de la marge) et vers C (pas encore chargé).
	 * A et B reçoivent le même décalage (poses relatives gardées), C le garde en attente ({@link SpaceLayoutData}) et le reçoit
	 * à son chargement, bien qu'hors de la marge. Un quatrième partenaire D, noté au registre dans une autre dimension (le
	 * Nether), ne reçoit aucun décalage (il le recevrait à sa prochaine montée normale). Les liens sont posés à la main (sans
	 * connecteur : le service d'amarrage les rompra ensuite, sans effet sur les poses).
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 400)
	public void dockedPartnersFollowTheSameShift(GameTestHelper helper) {
		ServerLevel end = end(helper);
		MinecraftServer server = end.getServer();
		BlockPos originA = new BlockPos(611, 112, -600);
		BlockPos originB = new BlockPos(649, 112, -600);
		BlockPos originC = new BlockPos(600, 180, -612);
		UUID uuidC = UUID.randomUUID();
		ShipEntity elsewhere = reloaded(OrbitGameTests.nether(helper), ShipEntity.create(OrbitGameTests.nether(helper), cube(), new BlockPos(0, 220, 0)));
		UUID uuidD = elsewhere.getUUID();
		ShipRegistry.get(server).update(elsewhere);
		ShipEntity[] ships = new ShipEntity[3];
		Vec3[] before = new Vec3[3];
		// Bord ouest de A en x = 611, plan est en 616,5 : 5,5 + 32 = 37,5 blocs vers +X.
		Vec3 expected = new Vec3(TEST_EARTH.maxX() + EarthLayout.CLEARANCE_MARGIN - originA.getX(), 0.0, 0.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, originA) && ready(end, originB) && ready(end, originC), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity b = reloaded(end, ShipEntity.create(end, cube(), originB));
				helper.assertTrue(earthDistance(b) > EarthLayout.CLEARANCE_MARGIN, "B hors de la marge");
				helper.assertTrue(end.addFreshEntity(b), "B ajouté");
				helper.assertFalse(EarthClearance.isPending(b), "B non noté");
				ships[1] = b;
				before[1] = position(b);
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity a = reloaded(end, ShipEntity.create(end, cube(), originA));
				a.dock().addLink(new DockLink(DockLink.Kind.CONNECTOR, new BlockPos(2, 1, 1), new Endpoint.ShipEndpoint(ships[1].getUUID()),
					new BlockPos(0, 1, 1), LocalTransform.IDENTITY, true));
				a.dock().addLink(new DockLink(DockLink.Kind.GEAR, new BlockPos(1, 0, 1), new Endpoint.ShipEndpoint(uuidC), new BlockPos(1, 2, 1),
					LocalTransform.IDENTITY, false));
				a.dock().addLink(new DockLink(DockLink.Kind.GEAR, new BlockPos(1, 2, 1), new Endpoint.ShipEndpoint(uuidD), new BlockPos(1, 0, 1),
					LocalTransform.IDENTITY, true));
				before[0] = position(a);
				helper.assertTrue(ships[1].tickCount > 0, "B a déjà tické");
				helper.assertTrue(end.addFreshEntity(a), "A ajouté");
				helper.assertTrue(EarthClearance.isPending(a), "A noté");
				ships[0] = a;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0] != null && !EarthClearance.isPending(ships[0]), "A toujours en attente"))
			.thenExecute(() -> {
				assertVec(helper, before[0].add(expected), position(ships[0]), EPS, "A sorti par la face est");
				assertVec(helper, before[1].add(expected), position(ships[1]), EPS, "B déplacé du même décalage");
				SpaceLayoutData data = SpaceLayoutData.get(server);
				Vec3 pending = data.pendingShifts().get(uuidC);
				helper.assertTrue(pending != null, "décalage en attente pour C");
				assertVec(helper, expected, pending, EPS, "décalage en attente de C");
				helper.assertFalse(data.pendingShifts().containsKey(uuidD), "aucun décalage pour D, noté dans une autre dimension");
				helper.assertTrue(data.wasCleared(ships[0].getUUID()) && data.wasCleared(ships[1].getUUID()), "A et B notés comme sortis");
				ShipRegistry.get(server).remove(uuidD);
				SpaceLayoutData.Relocation ra = relocation(server, ships[0].getUUID());
				SpaceLayoutData.Relocation rb = relocation(server, ships[1].getUUID());
				helper.assertTrue(ra != null && !ra.group() && ra.ticks() == 0, "sortie de A : " + ra);
				helper.assertTrue(rb != null && rb.group() && rb.face() == EarthFace.EAST, "B noté comme membre du groupe : " + rb);
				ShipEntity c = reloaded(end, ShipEntity.create(end, cube(), originC));
				c.setUUID(uuidC);
				helper.assertTrue(earthDistance(c) > EarthLayout.CLEARANCE_MARGIN, "C hors de la marge");
				before[2] = position(c);
				helper.assertTrue(end.addFreshEntity(c), "C ajouté");
				helper.assertTrue(EarthClearance.isPending(c), "C noté pour son décalage en attente");
				ships[2] = c;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[2] != null && !EarthClearance.isPending(ships[2]), "C toujours en attente"))
			.thenExecute(() -> {
				assertVec(helper, before[2].add(expected), position(ships[2]), EPS, "C a reçu le décalage de son groupe");
				helper.assertFalse(SpaceLayoutData.get(server).pendingShifts().containsKey(uuidC), "décalage consommé");
				SpaceLayoutData.Relocation rc = relocation(server, uuidC);
				helper.assertTrue(rc != null && rc.group() && rc.ticks() == 0, "C noté comme membre du groupe : " + rc);
				for (ShipEntity ship : ships) {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Revue de P6c : entités embarquées, place, arrivée d'une autre dimension -----------------------------------------

	/** Étiquette des entités embarquées de {@link #carriedEntitiesLoadedAfterTheShipFollowIt} (les autres tests ne les comptent pas). */
	private static final String CARRIED_TAG = "spacecraft_test_clearance_carried";

	/** Pont de 3 × 1 × {@code length} blocs d'armure légère, le long de z. */
	private static ShipBlockStorage deck(int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < length; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		return storage;
	}

	/**
	 * Entités étiquetées {@link #CARRIED_TAG} de cette classe autour d'une boîte, embarquées sur (ou ancrées à) ce vaisseau : le
	 * monde de test est gardé d'un lancement à l'autre, un essai interrompu peut avoir laissé les siennes.
	 */
	private static <T extends Entity> List<T> tagged(ServerLevel level, Class<T> type, AABB around, UUID ship) {
		return level.getEntitiesOfClass(type, around, entity -> entity.entityTags().contains(CARRIED_TAG) && !entity.isRemoved()
			&& entity.getAttached(ModAttachments.SHIP_CARRIED) instanceof CarriedAnchor anchor && anchor.ship().equals(ship));
	}

	/**
	 * Entités embarquées d'un chunk chargé <em>après</em> le vaisseau (P6c, revue, point 1) : un pont de 118 blocs dans la
	 * Terre, à cheval sur 9 chunks, dont le bout nord (z −714) est hors des chunks forcés du lot ; un objet et une créature
	 * (immobile, sans IA), embarqués sur ce bout, sont rangés avec leur chunk, déchargé. Le vaisseau relu y est retenu sans
	 * tick tant que ce chunk et ceux de son arrivée ne sont pas chargés avec leurs entités ; il sort ensuite par la face nord
	 * (52,5 blocs) avec elles, dans le même tick : les deux sont retrouvées attachées, à leurs pieds locaux, à {@code T(pieds)}
	 * de la nouvelle pose, sans détachement ; sortie notée avec 0 tick vécu.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 600)
	public void carriedEntitiesLoadedAfterTheShipFollowIt(GameTestHelper helper) {
		ServerLevel end = end(helper);
		MinecraftServer server = end.getServer();
		BlockPos origin = new BlockPos(600, 126, -714);
		int length = 118;
		// Bout nord du pont (z de −714 à −705) : chunk (37, −45), à 3 chunks des chunks forcés (aucun ticket du lot ne l'atteint).
		ChunkPos carriedChunk = ChunkPos.containing(origin.offset(1, 1, 2));
		Vec3 itemFeet = new Vec3(1.5, 1.0, 2.5);
		Vec3 sheepFeet = new Vec3(1.5, 1.0, 5.5);
		// Face nord (plan z = −616,5) : bord sud des blocs en z = −596, 20,5 blocs au-delà du plan ; 20,5 + 32 = 52,5 vers −Z.
		double northPlane = TEST_EARTH.centerZ() - TEST_EARTH.halfSize();
		Vec3 shift = new Vec3(0.0, 0.0, -(EarthLayout.CLEARANCE_MARGIN + (origin.getZ() + length) - northPlane));
		ShipEntity[] ships = new ShipEntity[1];
		Entity[] originals = new Entity[2];
		Vec3[] before = new Vec3[1];
		Entity[] found = new Entity[2];
		// Pendant la retenue : plus grand écart à la pose d'avant, ticks simulés (le vaisseau a une vitesse : il bougerait).
		double[] heldDrift = {0.0};
		int[] heldSimulated = {0};
		int[] heldTicks = {0};
		helper.onEachTick(() -> {
			if (ships[0] != null && EarthClearance.isPending(ships[0])) {
				heldDrift[0] = Math.max(heldDrift[0], position(ships[0]).distanceTo(before[0]));
				heldSimulated[0] += ships[0].wasSimulatedLastTick() ? 1 : 0;
				heldTicks[0]++;
			}
		});
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertTrue(carriedChunk.equals(new ChunkPos(37, -45)), "chunk des entités embarquées : " + carriedChunk);
				end.setChunkForced(carriedChunk.x(), carriedChunk.z(), true);
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(end, carriedChunk.getMiddleBlockPosition(127)), "chunk des entités embarquées pas encore chargé"))
			.thenExecute(() -> {
				// Vaisseau d'une sauvegarde, noté au registre à sa place (comme dans le monde du joueur), pas encore chargé, sauvegardé
				// en dérive : 3 m/s vers la Terre (+Z, face nord) et 2 m/s le long de la face.
				ShipEntity fresh = ShipEntity.create(end, deck(length), origin);
				fresh.setVelocity(new Vector3d(2.0, 0.0, 3.0));
				ShipEntity ship = reloaded(end, fresh);
				helper.assertTrue(ship.getVelocity().distance(new Vector3d(2.0, 0.0, 3.0)) < EPS, "vitesse relue : " + ship.getVelocity());
				helper.assertTrue(earthDistance(ship) == 0.0, "pont dans la Terre");
				AABB bounds = ship.getWorldBounds();
				helper.assertTrue(ChunkPos.containing(BlockPos.containing(bounds.maxX, 0, bounds.maxZ)).z() - carriedChunk.z() >= 7,
					"vaisseau à cheval sur plusieurs chunks");
				ShipRegistry.get(server).update(ship);
				ships[0] = ship;
				before[0] = position(ship);
				ShipTransform pose = ship.getTransform();
				ItemEntity item = new ItemEntity(EntityTypes.ITEM, end);
				item.setItem(new ItemStack(Items.IRON_INGOT, 5));
				Sheep sheep = EntityTypes.SHEEP.create(end, EntitySpawnReason.COMMAND);
				helper.assertTrue(sheep != null, "mouton créé");
				sheep.setNoAi(true);
				Entity[] entities = {item, sheep};
				Vec3[] feet = {itemFeet, sheepFeet};
				for (int i = 0; i < 2; i++) {
					Entity entity = entities[i];
					Vec3 world = AttachFrames.worldPosition(pose, feet[i], AttachFrames.anchorHeight(entity));
					entity.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
					entity.setDeltaMovement(Vec3.ZERO);
					entity.addTag(CARRIED_TAG);
					entity.setAttached(ModAttachments.SHIP_CARRIED, new CarriedAnchor(ship.getUUID(), feet[i], 0.0F));
					helper.assertTrue(ChunkPos.containing(entity.blockPosition()).equals(carriedChunk), "entité dans le chunk prévu : " + entity.position());
					helper.assertTrue(end.addFreshEntity(entity), "entité ajoutée");
					helper.assertTrue(CarriedEntities.isWaitingForShip(entity), "entité en attente de son vaisseau");
					originals[i] = entity;
				}
			})
			.thenExecute(() -> end.setChunkForced(carriedChunk.x(), carriedChunk.z(), false))
			.thenWaitUntil(() -> helper.assertTrue(originals[1] != null && originals[0].isRemoved() && originals[1].isRemoved()
				&& !end.areEntitiesLoaded(carriedChunk.pack()), "chunk des entités embarquées pas encore déchargé"))
			.thenExecute(() -> {
				for (Entity original : originals) {
					helper.assertTrue(original.getRemovalReason() == Entity.RemovalReason.UNLOADED_TO_CHUNK, "rangée avec son chunk : " + original);
				}
				ShipEntity ship = ships[0];
				helper.assertTrue(end.addFreshEntity(ship), "vaisseau ajouté");
				helper.assertTrue(EarthClearance.isPending(ship) && ship.isClearanceHeld(), "vaisseau retenu dès son chargement");
				helper.assertFalse(end.areEntitiesLoaded(carriedChunk.pack()), "chunk de ses entités pas encore chargé");
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0] != null && !EarthClearance.isPending(ships[0]), "vaisseau toujours retenu"))
			.thenExecute(() -> {
				ShipEntity ship = ships[0];
				helper.assertFalse(ship.isClearanceHeld(), "vaisseau libéré");
				assertVec(helper, before[0].add(shift), position(ship), EPS, "sorti par la face nord");
				helper.assertTrue(Math.abs(earthDistance(ship) - EarthLayout.CLEARANCE_MARGIN) < EPS, "à 32 blocs de la Terre : " + earthDistance(ship));
				SpaceLayoutData.Relocation relocation = relocation(server, ship.getUUID());
				helper.assertTrue(relocation != null && relocation.face() == EarthFace.NORTH && !relocation.group(), "sortie : " + relocation);
				helper.assertValueEqual(relocation.ticks(), 0, "retenu dès son chargement (aucun tick vécu avant la retenue)");
				// La retenue a duré (chunk des entités à recharger) sans que le vaisseau, lancé à 3,6 m/s, ne bouge ni ne soit simulé.
				helper.assertTrue(heldTicks[0] >= 1, "retenue observée : " + heldTicks[0] + " ticks");
				helper.assertTrue(heldDrift[0] < 1.0e-9 && heldSimulated[0] == 0, "immobile et non simulé pendant la retenue : écart " + heldDrift[0]
					+ ", " + heldSimulated[0] + " ticks simulés sur " + heldTicks[0]);
				helper.assertTrue(ship.getVelocity().lengthSquared() == 0.0 && ship.getAngularVelocity().lengthSquared() == 0.0,
					"personne à bord : arrêté net à la sortie (" + ship.getVelocity() + ")");
				helper.assertTrue(end.areEntitiesLoaded(carriedChunk.pack()), "chunk des entités chargé avant la sortie");
			})
			.thenWaitUntil(() -> {
				AABB around = ships[0].getWorldBounds().inflate(EarthClearance.CARRIED_MARGIN);
				List<ItemEntity> items = tagged(end, ItemEntity.class, around, ships[0].getUUID());
				List<Sheep> sheep = tagged(end, Sheep.class, around, ships[0].getUUID());
				helper.assertTrue(items.size() == 1 && sheep.size() == 1, "entités embarquées introuvables près du vaisseau : " + items + ", " + sheep);
				helper.assertTrue(CarriedEntities.isCarried(items.getFirst()) && CarriedEntities.isCarried(sheep.getFirst()), "pas encore rattachées");
				found[0] = items.getFirst();
				found[1] = sheep.getFirst();
			})
			.thenExecute(() -> {
				ShipEntity ship = ships[0];
				Vec3[] feet = {itemFeet, sheepFeet};
				for (int i = 0; i < 2; i++) {
					Entity entity = found[i];
					ShipAttachment attachment = ShipAttachable.of(entity);
					helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "attachée au vaisseau : " + entity);
					helper.assertTrue(attachment.feet.distanceTo(feet[i]) < 1.0e-6, "mêmes pieds locaux : " + attachment.feet + " au lieu de " + feet[i]);
					Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), attachment.feet, AttachFrames.anchorHeight(entity));
					helper.assertTrue(entity.position().distanceTo(expected) < 1.0e-6, "à T(pieds) de la nouvelle pose : " + entity.position()
						+ " au lieu de " + expected);
					helper.assertTrue(entity.getZ() < before[0].z + shift.z + 1.0, "déplacée avec le vaisseau : " + entity.position());
				}
				SpaceCraft.LOGGER.info("[EarthClearanceTest] pont de {} blocs sorti de {} avec {} et {}", ship.getStorage().blockCount(), shift, found[0],
					found[1]);
				found[0].discard();
				found[1].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Place à l'arrivée (P6c, revue, point 5) : deux vaisseaux empilés le long de la normale de la face est (même y, même z)
	 * auraient la même pose à la marge ; le second examiné est décalé vers l'extérieur d'un pas d'{@code ArrivalFinder}
	 * (8 blocs) : aucun chevauchement, tous deux au moins à la marge.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 300)
	public void stackedShipsDoNotOverlapAfterLeavingTheEarth(GameTestHelper helper) {
		ServerLevel end = end(helper);
		BlockPos near = new BlockPos(613, 118, -594);
		BlockPos deep = new BlockPos(608, 118, -594);
		ShipEntity[] ships = new ShipEntity[2];
		Vec3[] before = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, near) && ready(end, deep), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity a = reloaded(end, ShipEntity.create(end, cube(), near));
				ShipEntity b = reloaded(end, ShipEntity.create(end, cube(), deep));
				// Sans place vérifiée : bord ouest à 32 blocs du plan est pour les deux, poses identiques.
				Vec3 shiftA = EarthMapping.clearanceShift(TEST_EARTH, a.getWorldBounds().getMinPosition(), a.getWorldBounds().getMaxPosition(),
					EarthLayout.CLEARANCE_MARGIN);
				Vec3 shiftB = EarthMapping.clearanceShift(TEST_EARTH, b.getWorldBounds().getMinPosition(), b.getWorldBounds().getMaxPosition(),
					EarthLayout.CLEARANCE_MARGIN);
				helper.assertTrue(shiftA != null && shiftB != null && a.getWorldBounds().move(shiftA).equals(b.getWorldBounds().move(shiftB)),
					"mise en place : même pose à la marge");
				before[0] = position(a);
				before[1] = position(b);
				helper.assertTrue(end.addFreshEntity(a) && end.addFreshEntity(b), "vaisseaux ajoutés");
				helper.assertTrue(EarthClearance.isPending(a) && EarthClearance.isPending(b), "les deux retenus");
				ships[0] = a;
				ships[1] = b;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0] != null && !EarthClearance.isPending(ships[0]) && !EarthClearance.isPending(ships[1]),
				"toujours retenus"))
			.thenExecute(() -> {
				AABB a = ships[0].getWorldBounds();
				AABB b = ships[1].getWorldBounds();
				helper.assertFalse(a.inflate(ArrivalFinder.CLEARANCE).intersects(b), "vaisseaux superposés : " + a + " et " + b);
				helper.assertTrue(earthDistance(ships[0]) >= EarthLayout.CLEARANCE_MARGIN - EPS && earthDistance(ships[1]) >= EarthLayout.CLEARANCE_MARGIN - EPS,
					"tous deux hors de la marge : " + earthDistance(ships[0]) + ", " + earthDistance(ships[1]));
				double atMargin = TEST_EARTH.maxX() + EarthLayout.CLEARANCE_MARGIN;
				double first = Math.min(a.minX, b.minX);
				double second = Math.max(a.minX, b.minX);
				helper.assertTrue(Math.abs(first - atMargin) < EPS && Math.abs(second - atMargin - ArrivalFinder.STEP) < EPS,
					"l'un à la marge, l'autre un pas plus loin : " + first + ", " + second);
				for (int i = 0; i < 2; i++) {
					helper.assertTrue(Math.abs(position(ships[i]).y - before[i].y) < EPS && Math.abs(position(ships[i]).z - before[i].z) < EPS,
						"décalé le long de la normale seulement");
				}
				ships[0].discard();
				ships[1].discard();
			})
			.thenSucceed();
	}

	/**
	 * Arrivée par un changement de dimension (P6c, revue, point 6) : {@code Entity#teleport} vers la tranche 0 recrée le
	 * vaisseau par la relecture de son NBT ({@code loadedFromSave}) ; une copie arrivée dans la marge (14 blocs au-dessus de la
	 * Terre) est retenue puis sortie par le dessus jusqu'à la marge ; une copie arrivée hors de la marge (une arrivée normale :
	 * montée à 48 blocs et plus) n'est pas touchée.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 300)
	public void shipArrivingFromAnotherDimensionIsExaminedLikeALoadedOne(GameTestHelper helper) {
		ServerLevel end = end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		MinecraftServer server = end.getServer();
		BlockPos sourceA = new BlockPos(8, 200, 8);
		BlockPos sourceB = new BlockPos(16, 200, 8);
		// Coin bas des blocs : 14 blocs au-dessus du dessus de la Terre (y 136), puis 48 blocs (arrivée normale d'une montée).
		Vec3 inMargin = new Vec3(590.0, TEST_EARTH.maxY() + 14.0, -590.0);
		Vec3 outside = new Vec3(608.0, TEST_EARTH.maxY() + 48.0, -590.0);
		ShipEntity[] ships = new ShipEntity[2];
		Vec3[] arrived = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, Vec3.atCenterOf(sourceA)) && ready(end, BlockPos.containing(inMargin))
				&& ready(end, BlockPos.containing(outside)), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity a = ShipEntity.create(nether, cube(), sourceA);
				ShipEntity b = ShipEntity.create(nether, cube(), sourceB);
				helper.assertTrue(nether.addFreshEntity(a) && nether.addFreshEntity(b), "vaisseaux ajoutés au Nether (tranche 1)");
				ships[0] = a;
				ships[1] = b;
			})
			.thenExecuteAfter(2, () -> {
				Vec3[] corners = {inMargin, outside};
				for (int i = 0; i < 2; i++) {
					ShipEntity ship = ships[i];
					// Le centre de masse du cube est à (1,5 ; 1,5 ; 1,5) de son coin bas.
					Vec3 target = corners[i].add(ship.getTransform().centerOfMass().x(), ship.getTransform().centerOfMass().y(),
						ship.getTransform().centerOfMass().z());
					Entity moved = ship.teleport(new TeleportTransition(end, target, Vec3.ZERO, 0.0F, 0.0F, Set.of(), TeleportTransition.DO_NOTHING));
					helper.assertTrue(moved instanceof ShipEntity copy && copy.level() == end && copy != ship, "copie recréée dans la tranche 0");
					ShipEntity copy = (ShipEntity) moved;
					helper.assertTrue(copy.loadedFromSave() && copy.tickCount == 0, "copie relue d'un NBT, jamais tickée");
					arrived[i] = position(copy);
					ships[i] = copy;
				}
				helper.assertTrue(EarthClearance.isPending(ships[0]), "copie arrivée dans la marge retenue");
				helper.assertFalse(EarthClearance.isPending(ships[1]), "copie arrivée hors de la marge non retenue");
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0] != null && !EarthClearance.isPending(ships[0]), "copie toujours retenue"))
			.thenExecute(() -> {
				assertVec(helper, arrived[0].add(0.0, EarthLayout.CLEARANCE_MARGIN - 14.0, 0.0), position(ships[0]), EPS, "sortie par le dessus jusqu'à la marge");
				SpaceLayoutData.Relocation relocation = relocation(server, ships[0].getUUID());
				helper.assertTrue(relocation != null && relocation.face() == EarthFace.TOP && relocation.ticks() == 0, "sortie notée : " + relocation);
				assertVec(helper, arrived[1], position(ships[1]), EPS, "arrivée normale laissée en place");
				helper.assertTrue(relocation(server, ships[1].getUUID()) == null, "aucune sortie notée pour l'arrivée normale");
				ships[0].discard();
				ships[1].discard();
				OrbitGameTests.forceNether(nether, Vec3.atCenterOf(sourceA), false);
			})
			.thenSucceed();
	}

	// --- Seconde revue de P6c : vitesse, entités non embarquées, filet de sécurité, vaisseau rétabli ----------------------

	/**
	 * Vitesse à la sortie (seconde revue, point 1) : deux vaisseaux relus dans la Terre, sauvegardés en dérive vers elle
	 * (−4 m/s le long de la normale est). Personne à bord du premier : arrêté net (vitesses linéaire et angulaire nulles). Un
	 * joueur attaché au second : seule la composante vers la Terre est annulée (la composante le long de la face reste). Ni l'un
	 * ni l'autre ne rentre dans la Terre dans les 60 ticks qui suivent (ils y seraient revenus en 8 ticks, puis descendus seuls
	 * dans l'Overworld).
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 400)
	public void shipDriftingTowardTheEarthDoesNotReenterIt(GameTestHelper helper) {
		ServerLevel end = end(helper);
		BlockPos emptyOrigin = new BlockPos(611, 118, -610);
		BlockPos crewedOrigin = new BlockPos(613, 126, -610);
		ShipEntity[] ships = new ShipEntity[2];
		ServerPlayer[] crew = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, emptyOrigin) && ready(end, crewedOrigin), "chunks pas encore prêts"))
			.thenExecute(() -> {
				Vector3d[] velocities = {new Vector3d(-4.0, 0.0, 0.5), new Vector3d(-4.0, 0.0, 1.5)};
				BlockPos[] origins = {emptyOrigin, crewedOrigin};
				for (int i = 0; i < 2; i++) {
					ShipEntity fresh = ShipEntity.create(end, cube(), origins[i]);
					fresh.setVelocity(velocities[i]);
					ShipEntity ship = reloaded(end, fresh);
					helper.assertTrue(end.addFreshEntity(ship) && EarthClearance.isPending(ship), "vaisseau relu retenu");
					ships[i] = ship;
				}
				// Un joueur à bord du second (attaché sur son dessus), avant sa sortie.
				ServerPlayer player = EarthTransitGameTests.playerIn(helper, end, new Vec3(613.5, 200.0, -608.5), 0.0F, 0.0F);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ships[1], new Vec3(1.5, 3.0, 1.5), 0.0F, 0.0F), "joueur attaché");
				crew[0] = player;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[1] != null && !EarthClearance.isPending(ships[0]) && !EarthClearance.isPending(ships[1]),
				"vaisseaux toujours retenus"))
			.thenExecute(() -> {
				helper.assertTrue(ships[0].getVelocity().lengthSquared() == 0.0 && ships[0].getAngularVelocity().lengthSquared() == 0.0,
					"personne à bord : arrêté net (" + ships[0].getVelocity() + ")");
				helper.assertTrue(Math.abs(ships[1].getVelocity().x()) < 1.0e-9 && Math.abs(ships[1].getVelocity().z() - 1.5) < 1.0e-6,
					"à bord : composante vers la Terre annulée, le reste gardé (" + ships[1].getVelocity() + ")");
				helper.assertTrue(ShipAttachable.isAttached(crew[0]), "joueur toujours à bord");
			})
			.thenExecuteFor(60, () -> {
				for (ShipEntity ship : ships) {
					helper.assertTrue(!ship.isRemoved() && earthDistance(ship) >= EarthLayout.CLEARANCE_MARGIN - EPS,
						"vaisseau revenu vers la Terre : " + earthDistance(ship));
				}
			})
			.thenExecute(() -> {
				helper.assertTrue(ships[0].getVelocity().lengthSquared() == 0.0, "toujours immobile");
				end.getServer().getPlayerList().remove(crew[0]);
				ships[0].discard();
				ships[1].discard();
			})
			.thenSucceed();
	}

	/**
	 * Joueur porté par la sortie (audit du 2026-12-05, 1.H2, quatrième passage) : joueur attaché sur le dessus d'un cube relu dans
	 * la Terre, à 0,5 bloc de la face est, et deux blocs de pierre de l'End devant lui, à hauteur de corps, dans le sens de la
	 * sortie. Le cube sort d'un saut de plus de 32 blocs, signalé comme téléportation ({@code ShipEntity#markTeleported}) : seule
	 * l'arrivée du joueur porté est jugée, il reste à bord, sans contact. Balayé sur tout le saut, il serait raclé par la pierre
	 * ({@code OBSTRUCTED}) que le serveur l'a fait franchir.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 400)
	public void crewCarriedByTheExitJumpIsJudgedAtTheArrival(GameTestHelper helper) {
		ServerLevel end = end(helper);
		BlockPos origin = new BlockPos(613, 126, -606);
		Vec3 feet = new Vec3(1.5, 3.0, 1.5);
		List<BlockPos> stones = List.of(new BlockPos(617, 129, -605), new BlockPos(617, 130, -605));
		ShipEntity[] ship = new ShipEntity[1];
		ServerPlayer[] crew = new ServerPlayer[1];
		int[] obstructions = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, origin), "chunks pas encore prêts"))
			.thenExecute(() -> {
				for (BlockPos stone : stones) {
					end.setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
				}
				ShipEntity loaded = reloaded(end, ShipEntity.create(end, cube(), origin));
				helper.assertTrue(end.addFreshEntity(loaded) && EarthClearance.isPending(loaded), "vaisseau relu retenu");
				ship[0] = loaded;
				ServerPlayer player = EarthTransitGameTests.playerIn(helper, end, new Vec3(614.5, 129.0, -604.5), 0.0F, 0.0F);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, loaded, feet, 0.0F, 0.0F), "joueur attaché");
				crew[0] = player;
				obstructions[0] = ServerShipAttachments.session(player).obstructions;
			})
			.thenWaitUntil(() -> helper.assertTrue(!EarthClearance.isPending(ship[0]), "vaisseau toujours retenu"))
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertTrue(earthDistance(ship[0]) >= EarthLayout.CLEARANCE_MARGIN - EPS, "cube sorti : " + earthDistance(ship[0]));
				ShipAttachment attachment = ShipAttachable.of(crew[0]);
				helper.assertTrue(attachment != null && attachment.shipId == ship[0].getId() && attachment.feet.equals(feet),
					"joueur raclé par le saut : " + attachment + ", " + ServerShipAttachments.session(crew[0]).lastForcedReason + " en "
						+ crew[0].position());
				helper.assertTrue(crew[0].getBoundingBox().minX > 618.0, "pierre pas entre le départ et l'arrivée : " + crew[0].position());
				helper.assertValueEqual(ServerShipAttachments.session(crew[0]).obstructions, obstructions[0], "contacts");
			})
			.thenExecute(() -> {
				for (BlockPos stone : stones) {
					end.setBlockAndUpdate(stone, Blocks.AIR.defaultBlockState());
				}
				end.getServer().getPlayerList().remove(crew[0]);
				ship[0].discard();
			})
			.thenSucceed();
	}

	/**
	 * Entités non embarquées (seconde revue, point 2a) : un perroquet (espèce non embarquable, sans IA ni gravité) et un objet
	 * qui flotte sans appui (jamais rattaché) au-dessus d'un vaisseau relu dans la Terre partent avec lui, du même décalage et
	 * dans le même tick (position relative au vaisseau gardée à 1e-6 près) ; le filet de sécurité ne les a pas déplacés avant
	 * (zone d'un vaisseau retenu).
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 300)
	public void looseEntitiesLeaveWithTheShip(GameTestHelper helper) {
		ServerLevel end = end(helper);
		BlockPos origin = new BlockPos(586, 119, -602);
		ShipEntity[] ships = new ShipEntity[1];
		Entity[] loose = new Entity[2];
		Vec3[] offsets = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, origin), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity ship = reloaded(end, ShipEntity.create(end, cube(), origin));
				Parrot parrot = EntityTypes.PARROT.create(end, EntitySpawnReason.COMMAND);
				helper.assertTrue(parrot != null, "perroquet créé");
				parrot.setNoAi(true);
				parrot.setNoGravity(true);
				parrot.snapTo(origin.getX() + 1.5, origin.getY() + 3.5, origin.getZ() + 1.5, 0.0F, 0.0F);
				ItemEntity item = new ItemEntity(end, origin.getX() + 0.5, origin.getY() + 4.5, origin.getZ() + 2.5, new ItemStack(Items.EMERALD, 3));
				item.setDeltaMovement(Vec3.ZERO);
				Entity[] entities = {parrot, item};
				// Ajoutées avant le vaisseau : l'objet ne s'attache pas à son apparition (pas de vaisseau là), et ne touche jamais le pont.
				for (int i = 0; i < 2; i++) {
					helper.assertTrue(end.addFreshEntity(entities[i]), "entité ajoutée");
					offsets[i] = entities[i].position().subtract(position(ship));
					loose[i] = entities[i];
				}
				helper.assertTrue(end.addFreshEntity(ship) && EarthClearance.isPending(ship), "vaisseau retenu");
				// Filet de sécurité pendant la retenue : les entités dans la zone du vaisseau retenu sont laissées.
				EarthClearance.rescue(end);
				for (int i = 0; i < 2; i++) {
					helper.assertTrue(loose[i].position().subtract(position(ship)).distanceTo(offsets[i]) < 1.0e-9, "laissée pendant la retenue");
					helper.assertFalse(ShipAttachable.isAttached(loose[i]), "non embarquée : " + loose[i]);
				}
				ships[0] = ship;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0] != null && !EarthClearance.isPending(ships[0]), "vaisseau toujours retenu"))
			.thenExecute(() -> {
				ShipEntity ship = ships[0];
				helper.assertTrue(earthDistance(ship) >= EarthLayout.CLEARANCE_MARGIN - EPS, "vaisseau sorti par l'ouest : " + earthDistance(ship));
				for (int i = 0; i < 2; i++) {
					Entity entity = loose[i];
					helper.assertTrue(!entity.isRemoved() && entity.position().subtract(position(ship)).distanceTo(offsets[i]) < 1.0e-6,
						"partie avec le vaisseau, même position relative : " + entity.position().subtract(position(ship)) + " au lieu de " + offsets[i]);
				}
				for (Entity entity : loose) {
					entity.discard();
				}
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Filet de sécurité (seconde revue, point 2b) : un objet sans ancre pris dans la Terre (il y flotterait hors d'atteinte) est
	 * sorti par la face la plus proche (le dessus) jusqu'à la marge, sa vitesse vers la Terre annulée ; un objet ancré à un
	 * vaisseau (qui attend son rattachement) est laissé, puis sorti à son tour une fois relâché (ancre retirée, comme à la fin
	 * de son délai).
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 200)
	public void entitiesStrandedInsideTheEarthAreRescued(GameTestHelper helper) {
		ServerLevel end = end(helper);
		Vec3 strayAt = new Vec3(595.5, 128.0, -598.5);
		Vec3 anchoredAt = new Vec3(597.5, 128.0, -598.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, BlockPos.containing(strayAt)), "chunk pas encore prêt"))
			.thenExecute(() -> {
				ItemEntity stray = new ItemEntity(end, strayAt.x, strayAt.y, strayAt.z, new ItemStack(Items.DIAMOND));
				stray.setDeltaMovement(0.0, -0.2, 0.0);
				ItemEntity anchored = new ItemEntity(end, anchoredAt.x, anchoredAt.y, anchoredAt.z, new ItemStack(Items.GOLD_INGOT));
				anchored.setDeltaMovement(Vec3.ZERO);
				anchored.setAttached(ModAttachments.SHIP_CARRIED, new CarriedAnchor(UUID.randomUUID(), new Vec3(1.5, 1.0, 1.5), 0.0F));
				helper.assertTrue(end.addFreshEntity(stray) && end.addFreshEntity(anchored), "objets ajoutés");
				helper.assertTrue(CarriedEntities.isWaitingForShip(anchored), "objet ancré en attente de son vaisseau");
				helper.assertTrue(EarthClearance.rescue(end) >= 1, "au moins un objet sorti");
				AABB box = stray.getBoundingBox();
				helper.assertTrue(Math.abs(box.minY - (TEST_EARTH.maxY() + EarthLayout.CLEARANCE_MARGIN)) < EPS
					&& Math.abs(stray.getX() - strayAt.x) < EPS && Math.abs(stray.getZ() - strayAt.z) < EPS, "objet sorti par le dessus : " + stray.position());
				helper.assertTrue(stray.getDeltaMovement().y >= 0.0, "vitesse vers la Terre annulée : " + stray.getDeltaMovement());
				assertVec(helper, anchoredAt, anchored.position(), EPS, "objet ancré laissé");
				// Relâché (fin de son attente) : ni attache ni ancre ; le filet le sort à son tour.
				ShipAttachable.set(anchored, null);
				anchored.removeAttached(ModAttachments.SHIP_CARRIED);
				helper.assertTrue(EarthClearance.rescue(end) >= 1, "objet relâché sorti");
				helper.assertTrue(EarthMapping.distance(TEST_EARTH, anchored.getBoundingBox().getMinPosition(), anchored.getBoundingBox().getMaxPosition())
					>= EarthLayout.CLEARANCE_MARGIN - EPS, "objet relâché hors de la Terre : " + anchored.position());
				stray.discard();
				anchored.discard();
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau rétabli après une descente ratée (seconde revue, point 1, {@code ShipTransfer#reinstate}) : un vaisseau neuf
	 * entre dans la Terre à −3 m/s ; sa copie est refusée par la destination (une entité du Nether porte déjà son UUID), il est
	 * recréé à son point de départ, dans la Terre : retenu, sorti à la marge et arrêté net (personne à bord). Il ne rentre plus
	 * (pas de boucle de passages) pendant les 60 ticks qui suivent.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 600)
	public void reinstatedShipIsMovedOutAndStopped(GameTestHelper helper) {
		ServerLevel end = end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		BlockPos origin = new BlockPos(612, 128, -594);
		ShipEntity[] ships = new ShipEntity[2];
		Entity[] squatter = new Entity[1];
		Vec3[] arrival = new Vec3[1];
		int[] failures = new int[1];
		helper.startSequence()
			.thenExecute(() -> {
				ShipEntity ship = ShipEntity.create(end, cube(), origin);
				TransitPlan plan = OrbitTransitions.currentPlan(ship);
				helper.assertTrue(plan != null && plan.kind() == TransitPlan.Kind.ORBIT_DOWN, "entrée dans la Terre prévue : " + plan);
				arrival[0] = plan.arrival();
				OrbitGameTests.forceNether(nether, arrival[0], true);
				ships[0] = ship;
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(end, origin) && OrbitGameTests.netherReady(nether, arrival[0]), "chunks pas encore prêts"))
			.thenExecute(() -> {
				// L'UUID du vaisseau est déjà pris dans le Nether, loin de l'arrivée : la copie y sera refusée.
				ArmorStand stand = EntityTypes.ARMOR_STAND.create(nether, EntitySpawnReason.COMMAND);
				helper.assertTrue(stand != null, "porte-armure créé");
				stand.setUUID(ships[0].getUUID());
				stand.snapTo(arrival[0].x, 100.0, arrival[0].z, 0.0F, 0.0F);
				helper.assertTrue(nether.addFreshEntity(stand), "porte-armure ajouté");
				squatter[0] = stand;
				failures[0] = ShipTransfer.failures;
				helper.assertTrue(end.addFreshEntity(ships[0]), "vaisseau ajouté");
				helper.assertFalse(EarthClearance.isPending(ships[0]), "vaisseau neuf non retenu");
				ships[0].setVelocity(new Vector3d(-3.0, 0.0, 0.0));
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(end.getEntity(ships[0].getUUID()) instanceof ShipEntity back && back != ships[0], "pas encore rétabli");
				ships[1] = (ShipEntity) end.getEntity(ships[0].getUUID());
			})
			.thenWaitUntil(() -> helper.assertTrue(!EarthClearance.isPending(ships[1]), "vaisseau rétabli toujours retenu"))
			.thenExecute(() -> {
				ShipEntity back = ships[1];
				helper.assertTrue(ShipTransfer.failures > failures[0], "passage annulé");
				helper.assertTrue(back.loadedFromSave() && earthDistance(back) >= EarthLayout.CLEARANCE_MARGIN - EPS,
					"rétabli puis sorti de la Terre : " + earthDistance(back));
				helper.assertTrue(back.getVelocity().lengthSquared() == 0.0, "arrêté net : " + back.getVelocity());
			})
			.thenExecuteFor(60, () -> helper.assertTrue(!ships[1].isRemoved() && ships[1].level() == end
				&& earthDistance(ships[1]) >= EarthLayout.CLEARANCE_MARGIN - EPS, "vaisseau rentré dans la Terre"))
			.thenExecute(() -> {
				ships[1].discard();
				squatter[0].discard();
				OrbitGameTests.forceNether(nether, arrival[0], false);
			})
			.thenSucceed();
	}

	// --- Joueurs -----------------------------------------------------------------------------------------------------

	/** Joueur fictif placé dans l'End avant sa connexion ({@code placeNewPlayer} : événement {@code JOIN}). */
	private static ServerPlayer connect(MinecraftServer server, ServerLevel level, Vec3 feet, @Nullable ShipAnchor anchor) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "test-earth"), false);
		ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
		player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		if (anchor != null) {
			player.setAttached(ModAttachments.SHIP_ANCHOR, anchor);
		}
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		server.getPlayerList().placeNewPlayer(connection, player, cookie);
		return player;
	}

	/**
	 * Joueur qui se connecte dans la Terre (près du dessus) : téléporté au-dessus, pieds à 32 blocs de la face, x et z
	 * inchangés, sortie notée. Témoin : un joueur sauvegardé à bord (ancre de reconnexion) n'est pas déplacé, sa restauration
	 * le replacera sur son vaisseau.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 200)
	public void playerJoiningInsideTheEarthIsMovedOut(GameTestHelper helper) {
		ServerLevel end = end(helper);
		MinecraftServer server = end.getServer();
		Vec3 feet = new Vec3(596.5, 130.0, -596.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, BlockPos.containing(feet)), "chunk pas encore prêt"))
			.thenExecute(() -> {
				ServerPlayer player = connect(server, end, feet, null);
				ServerPlayer anchored = connect(server, end, feet.add(-4.0, 0.0, 0.0),
					new ShipAnchor(UUID.randomUUID(), new Vec3(1.5, 1.0, 1.5), 0.0F, 0.0F));
				try {
					helper.assertTrue(player.level() == end, "joueur dans l'End");
					assertVec(helper, new Vec3(feet.x, TEST_EARTH.maxY() + EarthLayout.CLEARANCE_MARGIN, feet.z), player.position(), EPS,
						"joueur sorti par le dessus");
					SpaceLayoutData.Relocation relocation = relocation(server, player.getUUID());
					helper.assertTrue(relocation != null && relocation.player() && relocation.face() == EarthFace.TOP, "sortie notée : " + relocation);
					assertVec(helper, feet, relocation.from(), EPS, "position d'avant notée");
					assertVec(helper, feet.add(-4.0, 0.0, 0.0), anchored.position(), EPS, "joueur à bord laissé à sa restauration");
					helper.assertTrue(relocation(server, anchored.getUUID()) == null, "joueur à bord non noté");
				} finally {
					server.getPlayerList().remove(player);
					server.getPlayerList().remove(anchored);
				}
			})
			.thenSucceed();
	}

	// --- Audit -------------------------------------------------------------------------------------------------------

	/**
	 * {@code /spacecraft earth audit} : un vaisseau déchargé dont le registre dit qu'il est dans la Terre (tranche 0) et un autre
	 * dans la tranche 1 (Nether) sont listés, le premier en tête, avec leur tranche, leur Y global et leurs distances ; la
	 * commande renvoie le nombre de vaisseaux dans la Terre ou sa marge et refuse un non-opérateur.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 100)
	public void auditListsShipsOfAllSlices(GameTestHelper helper) {
		ServerLevel end = end(helper);
		MinecraftServer server = end.getServer();
		ServerLevel nether = OrbitGameTests.nether(helper);
		// Vaisseaux jamais ajoutés au niveau : seule leur entrée de registre existe (vaisseaux d'un monde existant, déchargés). Le
		// premier dérive à 2 m/s vers l'intérieur (+X : face ouest la plus proche), noté au registre (seconde revue : vitesse).
		ShipEntity insideFresh = ShipEntity.create(end, cube(), new BlockPos(590, 125, -595));
		insideFresh.setVelocity(new Vector3d(2.0, 0.0, 0.0));
		ShipEntity inside = reloaded(end, insideFresh);
		ShipEntity above = reloaded(nether, ShipEntity.create(nether, cube(), new BlockPos(0, 200, 0)));
		ShipRegistry registry = ShipRegistry.get(server);
		registry.update(inside);
		registry.update(above);
		try {
			EarthClearance.Audit audit = EarthClearance.audit(server);
			EarthClearance.AuditRow insideRow = audit.rows().stream().filter(row -> row.ship().equals(inside.getUUID())).findFirst().orElse(null);
			EarthClearance.AuditRow aboveRow = audit.rows().stream().filter(row -> row.ship().equals(above.getUUID())).findFirst().orElse(null);
			helper.assertTrue(insideRow != null && aboveRow != null, "les deux vaisseaux listés");
			helper.assertTrue(insideRow.inside() && insideRow.inMargin() && insideRow.slice() == 0 && !insideRow.loaded(),
				"vaisseau dans la Terre : " + insideRow);
			helper.assertTrue(insideRow.velocity() != null && insideRow.velocity().distanceTo(new Vec3(2.0, 0.0, 0.0)) < EPS
				&& Math.abs(insideRow.towardEarth() - 2.0) < EPS, "vitesse du registre et composante vers la Terre : " + insideRow);
			helper.assertTrue(audit.rows().getFirst().inside(), "la Terre d'abord");
			double globalY = position(above).y + 4064.0;
			helper.assertTrue(aboveRow.slice() == 1 && Math.abs(aboveRow.globalY() - globalY) < EPS && !aboveRow.inside() && !aboveRow.inMargin(),
				"vaisseau de la tranche 1 : " + aboveRow);
			Vec3 start = new Vec3(0.5, 1100.5, 0.5);
			Vec3 aboveGlobal = new Vec3(position(above).x, globalY, position(above).z);
			helper.assertTrue(Math.abs(aboveRow.startDistance() - start.distanceTo(aboveGlobal)) < EPS, "distance au départ en coordonnées globales");
			helper.assertTrue(Math.abs(aboveRow.earthDistance() - EarthMapping.distanceToSurface(TEST_EARTH, aboveGlobal)) < EPS,
				"distance à la Terre en coordonnées globales");

			List<Component> lines = new ArrayList<>();
			CommandSource capture = new CommandSource() {
				@Override
				public void sendSystemMessage(Component message) {
					lines.add(message);
				}

				@Override
				public boolean acceptsSuccess() {
					return true;
				}

				@Override
				public boolean acceptsFailure() {
					return true;
				}

				@Override
				public boolean shouldInformAdmins() {
					return false;
				}
			};
			CommandSourceStack source = server.createCommandSourceStack().withSource(capture);
			int result;
			try {
				result = server.getCommands().getDispatcher().execute("spacecraft earth audit", source);
			} catch (CommandSyntaxException e) {
				throw helper.assertionException("earth audit refusée : " + e.getMessage());
			}
			helper.assertTrue(result >= 1 && result == audit.nearEarth(), "nombre de vaisseaux dans la Terre : " + result);
			helper.assertTrue(key(lines.getFirst()).equals("message.spacecraft.earth.audit.header"), "en-tête : " + lines);
			String label = inside.getUUID().toString().substring(0, 8);
			boolean listed = lines.stream().anyMatch(line -> key(line).equals("message.spacecraft.earth.audit.ship")
				&& line.getContents() instanceof TranslatableContents contents && label.equals(contents.getArgs()[0])
				&& contents.getArgs()[6] instanceof Component earth && key(earth).equals("message.spacecraft.earth.audit.inside")
				&& contents.getArgs()[9] instanceof Component speed && key(speed).equals("message.spacecraft.earth.audit.speed"));
			helper.assertTrue(listed, "vaisseau dans la Terre absent de la sortie : " + lines);
			boolean denied = false;
			try {
				server.getCommands().getDispatcher().execute("spacecraft earth audit",
					source.withPermission(PermissionSet.NO_PERMISSIONS));
			} catch (CommandSyntaxException e) {
				denied = true;
			}
			helper.assertTrue(denied, "earth audit refusée sans permission");
		} finally {
			registry.remove(inside.getUUID());
			registry.remove(above.getUUID());
		}
		helper.succeed();
	}

	private static String key(Component line) {
		return line.getContents() instanceof TranslatableContents contents ? contents.getKey() : "";
	}

	// --- Migration ---------------------------------------------------------------------------------------------------

	/**
	 * {@code SpaceLayoutData} v2 : le serveur de test a migré au démarrage ; la purge retire les entrées GPS des émetteurs du
	 * monde de l'ancien espace ({@code spacecraft:space}) et garde celles de l'overworld et des vaisseaux ; une seconde migration
	 * ne touche plus rien ; un fichier d'avant P6c (vide) se lit en version 1 ; aller-retour du codec.
	 */
	@GameTest(environment = CLEARANCE, maxTicks = 100)
	public void layoutMigrationPurgesOldSpaceEmittersOnce(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		SpaceLayoutData data = SpaceLayoutData.get(server);
		helper.assertValueEqual(data.version(), SpaceLayoutData.CURRENT_VERSION, "migration faite au démarrage");
		GpsRegistry registry = GpsRegistry.get(server);
		long now = server.overworld().getGameTime();
		BlockPos pos = new BlockPos(123_456, 17, -654_321);
		GpsEntry spaceWorld = new GpsEntry(Optional.empty(), SpaceDimensions.SPACE, pos, TransmitterKind.BEACON, "test", 500, true, Vec3.atCenterOf(pos), now);
		GpsEntry overworld = new GpsEntry(Optional.empty(), Level.OVERWORLD, pos, TransmitterKind.BEACON, "test", 500, true, Vec3.atCenterOf(pos), now);
		GpsEntry onShip = new GpsEntry(Optional.of(UUID.randomUUID()), SpaceDimensions.SPACE, new BlockPos(1, 2, 3), TransmitterKind.ANTENNA, "", 500,
			true, Vec3.atCenterOf(pos), now);
		try {
			registry.update(spaceWorld);
			registry.update(overworld);
			registry.update(onShip);
			int purged = SpaceLayoutData.purgeOldSpaceEmitters(registry);
			helper.assertTrue(purged >= 1, "émetteur du monde de l'ancien espace purgé : " + purged);
			helper.assertTrue(registry.get(spaceWorld.key()) == null, "entrée de l'ancien espace retirée");
			helper.assertTrue(registry.get(overworld.key()) != null && registry.get(onShip.key()) != null, "overworld et vaisseau gardés");
			registry.update(spaceWorld);
			helper.assertValueEqual(SpaceLayoutData.migrate(server), 0, "seconde migration : rien");
			helper.assertTrue(registry.get(spaceWorld.key()) != null, "migration unique : l'entrée ajoutée depuis reste");
		} finally {
			registry.remove(spaceWorld.key());
			registry.remove(overworld.key());
			registry.remove(onShip.key());
		}
		SpaceLayoutData legacy = SpaceLayoutData.TYPE.codec().parse(NbtOps.INSTANCE, new CompoundTag()).getOrThrow();
		helper.assertValueEqual(legacy.version(), SpaceLayoutData.LEGACY_VERSION, "fichier vide : version 1");
		UUID ship = UUID.randomUUID();
		legacy.recordRelocation(new SpaceLayoutData.Relocation(ship, false, true, "Nostromo", SpaceDimensions.SPACE, EarthFace.NORTH,
			new Vec3(1.0, 2.0, 3.0), new Vec3(1.0, 2.0, -40.0), 0, 77L));
		helper.assertTrue(legacy.addPendingShift(ship, new Vec3(0.0, 0.0, -43.0)), "décalage posé");
		// Pas de cumul (revue de P6c : chaîne A–B–C, B absent) : le second décalage ne change rien.
		helper.assertFalse(legacy.addPendingShift(ship, new Vec3(0.0, 0.0, -1.0)), "second décalage refusé");
		UUID cleared = UUID.randomUUID();
		legacy.markCleared(cleared);
		Tag encoded = SpaceLayoutData.TYPE.codec().encodeStart(NbtOps.INSTANCE, legacy).getOrThrow();
		SpaceLayoutData decoded = SpaceLayoutData.TYPE.codec().parse(NbtOps.INSTANCE, encoded).getOrThrow();
		helper.assertValueEqual(decoded.version(), SpaceLayoutData.LEGACY_VERSION, "version relue");
		helper.assertTrue(decoded.relocations().equals(legacy.relocations()), "sorties relues : " + decoded.relocations());
		helper.assertTrue(decoded.pendingShifts().equals(Map.of(ship, new Vec3(0.0, 0.0, -43.0))), "décalage relu, sans cumul : " + decoded.pendingShifts());
		helper.assertTrue(decoded.wasCleared(cleared) && !decoded.wasCleared(ship), "vaisseaux sortis relus");
		helper.succeed();
	}
}
