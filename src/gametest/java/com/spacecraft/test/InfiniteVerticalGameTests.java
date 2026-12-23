package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.AbstractArrowAccessor;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomAir;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.CarriedAnchor;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.VoidDrift;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Pas de fond du monde dans les tranches de l'espace (P6C_DESIGN §D.1 à §D.3, étape 4 ; « verticale infinie » d'origine, la pile
 * se refermant depuis en boucle verticale). Le serveur de GameTest n'a pas l'espace : lot isolé {@code space_slices}, où l'End
 * joue la tranche 0 (et le Nether la tranche 1) ; l'overworld garde la règle vanilla et sert de témoin dans chaque test. Avec la
 * boucle, l'End a une voisine sous elle (le Nether) : les joueurs et vaisseaux sont placés sous son monde (y &lt; −64) mais au-dessus
 * du seuil de passage (−2 048), là où vanilla les blesserait, les retirerait ou les figerait ; les autres entités ne passent pas.
 * <ul>
 *   <li>C6 ({@code Entity#checkBelowWorld}) : un joueur fictif à {@code minY − 2000} reste vivant et intact 200 ticks (son
 *       {@code doTick}, que le serveur appelle depuis la connexion, est appelé ici chaque tick : le canal factice n'est pas
 *       tické) ; témoin : le même appel le blesse sous l'overworld ;</li>
 *   <li>C6 : un objet à {@code minY − 2000} n'est pas retiré (tické, il flotte en apesanteur) ; témoin retiré sous
 *       l'overworld ;</li>
 *   <li>{@code ShipEntity#updateBelowWorld} : un vaisseau à {@code minY − 1500} est simulé, jamais {@code BELOW_WORLD}, sa
 *       vitesse est gardée ; témoin arrêté sous l'overworld (la non-régression complète reste
 *       {@code ShipTicketGameTests#shipBelowTheWorldIsStoppedAndFrozen}, hors de ce lot) ;</li>
 *   <li>vide des tranches (revue de P6c) : projectiles en vol libre en apesanteur retirés, objet au-delà de la borne verticale
 *       retiré, créature, objet embarqué et vaisseau gardés ({@code VoidDrift}) ;</li>
 *   <li>clé de case sur 12 bits (revue de P6c), dans l'overworld : un joueur 4 096 blocs au-dessus d'une pièce étanche ne la
 *       respire pas.</li>
 * </ul>
 */
public class InfiniteVerticalGameTests {
	/** Lot isolé : End = tranche 0, Nether = tranche 1 ({@code SettingEnvironment}, réglage {@code space_slices}). */
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	/**
	 * Colonnes de l'End, une par test (les tests d'un lot tournent ensemble : le joueur ramasserait l'objet d'un autre test),
	 * loin de l'île centrale.
	 */
	private static final int END_X = 4000;
	private static final int PLAYER_Z = 4000;
	private static final int ITEM_Z = 4256;
	private static final int SHIP_Z = 4512;
	private static final int DRIFT_Z = 4768;

	private static ServerLevel end(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		if (end == null) {
			throw helper.assertionException("le serveur de test n'a pas d'End");
		}
		helper.assertTrue(SpaceRules.isSpaceLike(end) && !SpaceRules.isSpaceLike(helper.getLevel()), "End en tranche, overworld intact");
		return end;
	}

	/** Force (ou rend) les 3 × 3 chunks autour de la colonne et les génère tout de suite (mise en place de test seulement). */
	private static void force(ServerLevel level, BlockPos column, boolean force) {
		ChunkPos chunk = ChunkPos.containing(column);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				level.setChunkForced(chunk.x() + dx, chunk.z() + dz, force);
				if (force) {
					level.getChunk(chunk.x() + dx, chunk.z() + dz);
				}
			}
		}
	}

	/** Chunks de la colonne chargés avec leurs entités et tickés ; sinon, laisse travailler les fils de chargement. */
	private static boolean ready(ServerLevel level, BlockPos column) {
		ChunkPos chunk = ChunkPos.containing(column);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (level.getChunkSource().getChunkNow(chunk.x() + dx, chunk.z() + dz) == null
					|| !level.areEntitiesLoaded(ChunkPos.pack(chunk.x() + dx, chunk.z() + dz))) {
					java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L);
					return false;
				}
			}
		}
		return level.isPositionEntityTicking(column);
	}

	/**
	 * Joueur fictif en survie à {@code minY − 2000} dans une tranche : vivant et sans dégât après 200 ticks (oxygène de la
	 * combinaison plein, casque fermé d'office dans le vide : aucune asphyxie possible). Témoin : sous l'overworld, le même
	 * {@code doTick} le blesse (dégâts « hors du monde »).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 400)
	public void playerFarBelowASliceSurvives(GameTestHelper helper) {
		ServerLevel end = end(helper);
		ServerLevel overworld = helper.getLevel();
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer witness = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 below = new Vec3(END_X + 0.5, end.getMinY() - 2000.0, PLAYER_Z + 0.5);
		player.teleport(new TeleportTransition(end, below, Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
		// Le client confirme la téléportation : sans cela, le joueur « en changement de dimension » serait invulnérable.
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(ServerShipAttachments.session(player).teleports));
		helper.assertTrue(player.level() == end && !player.isChangingDimension() && player.connection.hasClientLoaded(), "joueur arrivé dans la tranche");
		helper.assertFalse(player.isInvulnerableTo(end, player.damageSources().fellOutOfWorld()), "joueur vulnérable aux dégâts hors du monde");
		SuitService.runtime(player).setOxygen(SuitSettings.oxygenCapacity);
		BlockPos witnessColumn = helper.absolutePos(new BlockPos(1, 0, 1));
		witness.teleportTo(witnessColumn.getX() + 0.5, overworld.getMinY() - 100.0, witnessColumn.getZ() + 0.5);
		float maxHealth = player.getMaxHealth();
		int[] ticks = {0};
		helper.startSequence()
			.thenExecuteFor(200, () -> {
				player.doTick();
				ticks[0]++;
				helper.assertTrue(player.isAlive() && !player.isRemoved(), "joueur mort ou retiré sous la tranche au tick " + ticks[0]);
			})
			.thenExecute(() -> {
				helper.assertTrue(ticks[0] >= 200, "ticks du joueur : " + ticks[0]);
				helper.assertTrue(player.level() == end, "joueur resté dans la tranche");
				helper.assertTrue(Math.abs(player.getY() - below.y) < 1.0, "joueur resté sous la tranche : y = " + player.getY());
				helper.assertValueEqual(player.getHealth(), maxHealth, "vie du joueur sous la tranche");
				witness.doTick();
				helper.assertTrue(witness.getHealth() < witness.getMaxHealth(), "témoin : sous l'overworld, le joueur est blessé ("
					+ witness.getHealth() + ")");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[InfiniteVerticalTest] joueur à y = %.0f dans la tranche : %d ticks, vie %.1f/%.1f ;"
					+ " témoin sous l'overworld : vie %.1f", player.getY(), ticks[0], player.getHealth(), maxHealth, witness.getHealth()));
			})
			.thenExecute(() -> {
				overworld.getServer().getPlayerList().remove(player);
				overworld.getServer().getPlayerList().remove(witness);
			})
			.thenSucceed();
	}

	/**
	 * Objet lâché à {@code minY − 2000} dans une tranche (chunk forcé : l'objet est tické) : jamais retiré en 100 ticks, il
	 * flotte en apesanteur. Témoin : un objet sous l'overworld est retiré dès ses premiers ticks.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 2000)
	public void itemFarBelowASliceIsKept(GameTestHelper helper) {
		ServerLevel end = end(helper);
		ServerLevel overworld = helper.getLevel();
		BlockPos column = new BlockPos(END_X, 0, ITEM_Z);
		Vec3 below = new Vec3(END_X + 0.5, end.getMinY() - 2000.0, ITEM_Z + 0.5);
		force(end, column, true);
		ItemEntity[] items = new ItemEntity[2];
		int[] startAge = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, column), "chunks de l'End pas encore chargés"))
			.thenExecute(() -> {
				ItemEntity item = new ItemEntity(end, below.x, below.y, below.z, new ItemStack(Items.IRON_INGOT, 3));
				item.setDeltaMovement(Vec3.ZERO);
				helper.assertTrue(end.addFreshEntity(item), "objet ajouté dans la tranche");
				BlockPos witnessColumn = helper.absolutePos(new BlockPos(1, 0, 1));
				ItemEntity witness = new ItemEntity(overworld, witnessColumn.getX() + 0.5, overworld.getMinY() - 100.0, witnessColumn.getZ() + 0.5,
					new ItemStack(Items.IRON_INGOT, 3));
				witness.setDeltaMovement(Vec3.ZERO);
				helper.assertTrue(overworld.addFreshEntity(witness), "objet témoin ajouté");
				items[0] = item;
				items[1] = witness;
				startAge[0] = item.getAge();
			})
			.thenExecuteAfter(5, () -> helper.assertTrue(items[1].isRemoved(), "témoin : un objet sous l'overworld est retiré"))
			.thenExecuteFor(100, () -> helper.assertTrue(!items[0].isRemoved(), "objet retiré sous la tranche"))
			.thenExecute(() -> {
				ItemEntity item = items[0];
				int ticked = item.getAge() - startAge[0];
				helper.assertTrue(ticked >= 100, "l'objet doit être tické : " + ticked + " ticks");
				helper.assertTrue(item.position().distanceTo(below) < 0.5, "l'objet flotte en apesanteur : " + item.position());
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[InfiniteVerticalTest] objet à y = %.1f dans la tranche : %d ticks, gardé ; témoin"
					+ " retiré sous l'overworld", item.getY(), ticked));
				item.discard();
				force(end, column, false);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau inoccupé à {@code minY − 1500} dans une tranche (1 436 blocs sous le fond vanilla, au-dessus du seuil de passage
	 * vers la tranche du dessous, boucle verticale comprise), lancé à (0,5 ; −10 ; 0,25) m/s : simulé à chaque tick, jamais
	 * {@code BELOW_WORLD}, vitesse gardée à 1e-9 près et déplacement v·t. Témoin : sous l'overworld, un vaisseau est
	 * {@code BELOW_WORLD} et arrêté.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 2000)
	public void shipFarBelowASliceIsSimulated(GameTestHelper helper) {
		ServerLevel end = end(helper);
		ServerLevel overworld = helper.getLevel();
		BlockPos column = new BlockPos(END_X, 0, SHIP_Z);
		force(end, column, true);
		Vector3d velocity = new Vector3d(0.5, -10.0, 0.25);
		ShipEntity[] ships = new ShipEntity[2];
		Vector3d[] start = new Vector3d[1];
		long[] startTick = new long[1];
		int[] simulated = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, column), "chunks de l'End pas encore chargés"))
			.thenExecute(() -> {
				ShipEntity ship = ShipEntity.create(end, box(), column.atY(end.getMinY() - 1500));
				helper.assertTrue(end.addFreshEntity(ship), "vaisseau ajouté dans la tranche");
				ship.setVelocity(velocity);
				ShipEntity witness = ShipEntity.create(overworld, box(), helper.absolutePos(new BlockPos(3, 0, 3))
					.atY(overworld.getMinY() - ShipEntity.BELOW_WORLD_MARGIN - 10));
				helper.assertTrue(overworld.addFreshEntity(witness), "vaisseau témoin ajouté");
				witness.setVelocity(new Vector3d(1.0, -20.0, 0.0));
				ships[0] = ship;
				ships[1] = witness;
			})
			.thenWaitUntil(() -> helper.assertTrue(ships[0].wasSimulatedLastTick(), "vaisseau pas encore simulé"))
			.thenExecute(() -> {
				start[0] = new Vector3d(ships[0].getTransform().position());
				startTick[0] = end.getGameTime();
			})
			.thenExecuteFor(40, () -> {
				ShipEntity ship = ships[0];
				helper.assertTrue(!ship.isBelowWorld() && ship.getMotionState() != ShipEntity.MotionState.BELOW_WORLD,
					"vaisseau BELOW_WORLD dans une tranche : " + ship.getMotionState());
				helper.assertTrue(!ship.isRemoved(), "vaisseau retiré");
				simulated[0] += ship.wasSimulatedLastTick() ? 1 : 0;
			})
			.thenExecute(() -> {
				ShipEntity ship = ships[0];
				long elapsed = end.getGameTime() - startTick[0];
				Vector3d moved = new Vector3d(ship.getTransform().position()).sub(start[0]);
				Vector3d expected = new Vector3d(velocity).mul(elapsed / 20.0);
				helper.assertTrue(new Vector3d(ship.getVelocity()).distance(velocity) < 1.0e-9, "vitesse gardée : " + ship.getVelocity());
				helper.assertTrue(moved.distance(expected) < 1.0e-6, "déplacement " + moved + " au lieu de " + expected + " en " + elapsed + " ticks");
				helper.assertTrue(simulated[0] >= 38, "simulé à chaque tick : " + simulated[0] + " sur 40");
				helper.assertTrue(ships[1].isBelowWorld() && ships[1].getMotionState() == ShipEntity.MotionState.BELOW_WORLD,
					"témoin : sous l'overworld, le vaisseau est BELOW_WORLD (" + ships[1].getMotionState() + ")");
				helper.assertTrue(ships[1].getVelocity().length() == 0.0, "témoin arrêté : " + ships[1].getVelocity());
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[InfiniteVerticalTest] vaisseau à y = %.1f dans la tranche : %d ticks simulés sur 40,"
						+ " état %s, déplacement %.4f %.4f %.4f en %d ticks", ship.getY(), simulated[0], ship.getMotionState(), moved.x, moved.y,
					moved.z, elapsed));
				ship.discard();
				ships[1].discard();
				force(end, column, false);
			})
			.thenSucceed();
	}

	/**
	 * Vide des tranches (revues de P6c, point 3) : C6 retire la règle vanilla du fond du monde ; {@link VoidDrift} borne ce qui
	 * dérive. Dans la tranche (chunks forcés : tout tique) :
	 * <ul>
	 *   <li>une flèche, une boule de neige et une perle de l'Ender en vol libre en apesanteur sont suivies, puis retirées une
	 *       fois {@value VoidDrift#FREE_FLIGHT_TICKS} ticks de vol écoulés (leur {@code tickCount} est avancé d'autant : le test ne
	 *       dure pas une minute) ; un trident ramassable n'est pas supprimé : il tombe en objet (la même pile), sans vitesse ;</li>
	 *   <li>remise à zéro : une flèche plantée dans un bloc et une boule de neige entrée dans un champ de gravité ne sont plus
	 *       suivies, et restent après le même délai ;</li>
	 *   <li>au-delà de {@value VoidDrift#DRIFT_LIMIT_Y} blocs, une entité éphémère (boule de neige) est retirée ; un objet (âge
	 *       vanilla : celui d'un joueur mort près d'un vaisseau trop grand pour passer reste ramassable), un bateau, un mouton, un objet embarqué
	 *       et un vaisseau restent ; au-delà de {@value VoidDrift#LIVING_LIMIT_Y}, un objet est retiré ;</li>
	 *   <li>les 15 tranches balaient chacune à un tick différent.</li>
	 * </ul>
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 400)
	public void driftingEntitiesAreBoundedInSlices(GameTestHelper helper) {
		ServerLevel end = end(helper);
		BlockPos column = new BlockPos(END_X, 0, DRIFT_Z);
		force(end, column, true);
		double x = END_X + 0.5;
		double z = DRIFT_Z + 0.5;
		BlockPos target = new BlockPos(END_X + 6, 64, DRIFT_Z + 6);
		BlockPos generator = new BlockPos(END_X + 10, 64, DRIFT_Z);
		List<Projectile> free = new ArrayList<>();
		Projectile[] reset = new Projectile[2];
		ThrownTrident[] trident = new ThrownTrident[1];
		List<Entity> kept = new ArrayList<>();
		List<Entity> removed = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, column), "chunks de l'End pas encore chargés"))
			.thenExecute(() -> {
				Projectile[] launched = {new Arrow(EntityTypes.ARROW, end), new Snowball(EntityTypes.SNOWBALL, end),
					new ThrownEnderpearl(EntityTypes.ENDER_PEARL, end)};
				for (int i = 0; i < launched.length; i++) {
					launched[i].snapTo(x + 2.0 * i, 64.0, z, 0.0F, 0.0F);
					launched[i].setDeltaMovement(0.0, 0.0, 0.02);
					helper.assertTrue(end.addFreshEntity(launched[i]), "projectile ajouté : " + launched[i]);
					free.add(launched[i]);
				}
				ThrownTrident thrown = new ThrownTrident(end, x - 2.0, 64.0, z, new ItemStack(Items.TRIDENT));
				thrown.pickup = AbstractArrow.Pickup.ALLOWED;
				thrown.setDeltaMovement(0.0, 0.0, 0.02);
				helper.assertTrue(end.addFreshEntity(thrown), "trident ajouté");
				trident[0] = thrown;
				// Remise à zéro : une flèche lancée vers un bloc (elle s'y plantera), une boule de neige (champ de gravité ensuite).
				end.setBlock(target, Blocks.OBSIDIAN.defaultBlockState(), 3);
				Arrow planted = new Arrow(EntityTypes.ARROW, end);
				planted.snapTo(target.getX() + 0.5, target.getY() + 0.5, target.getZ() - 1.5, 0.0F, 0.0F);
				planted.setDeltaMovement(0.0, 0.0, 0.5);
				Snowball weighed = new Snowball(EntityTypes.SNOWBALL, end);
				weighed.snapTo(generator.getX() + 0.5, generator.getY() + 0.5, generator.getZ() + 0.5, 0.0F, 0.0F);
				weighed.setDeltaMovement(Vec3.ZERO);
				helper.assertTrue(end.addFreshEntity(planted) && end.addFreshEntity(weighed), "projectiles de la remise à zéro ajoutés");
				reset[0] = planted;
				reset[1] = weighed;
				double far = VoidDrift.DRIFT_LIMIT_Y + 10.0;
				Snowball lostSnowball = new Snowball(EntityTypes.SNOWBALL, end);
				lostSnowball.snapTo(x, far, z + 2.0, 0.0F, 0.0F);
				lostSnowball.setDeltaMovement(Vec3.ZERO);
				ItemEntity farItem = new ItemEntity(end, x, far, z, new ItemStack(Items.IRON_INGOT));
				farItem.setDeltaMovement(Vec3.ZERO);
				Boat boat = EntityTypes.OAK_BOAT.create(end, EntitySpawnReason.COMMAND);
				Sheep sheep = EntityTypes.SHEEP.create(end, EntitySpawnReason.COMMAND);
				helper.assertTrue(boat != null && sheep != null, "bateau et mouton créés");
				boat.snapTo(x + 2.0, far, z, 0.0F, 0.0F);
				sheep.setNoAi(true);
				sheep.snapTo(x + 4.0, far, z, 0.0F, 0.0F);
				ItemEntity carried = new ItemEntity(end, x + 8.0, far, z, new ItemStack(Items.GOLD_INGOT));
				carried.setDeltaMovement(Vec3.ZERO);
				carried.setAttached(ModAttachments.SHIP_CARRIED, new CarriedAnchor(UUID.randomUUID(), new Vec3(0.5, 1.0, 0.5), 0.0F));
				ShipEntity ship = ShipEntity.create(end, box(), column.atY((int) far + 20));
				ItemEntity near = new ItemEntity(end, x, 70.0, z + 4.0, new ItemStack(Items.COPPER_INGOT));
				near.setDeltaMovement(Vec3.ZERO);
				ItemEntity extreme = new ItemEntity(end, x, VoidDrift.LIVING_LIMIT_Y + 100.0, z, new ItemStack(Items.FLINT));
				extreme.setDeltaMovement(Vec3.ZERO);
				for (Entity entity : new Entity[] {lostSnowball, farItem, boat, sheep, carried, ship, near, extreme}) {
					helper.assertTrue(end.addFreshEntity(entity), "entité ajoutée : " + entity);
				}
				kept.addAll(List.of(farItem, boat, sheep, carried, ship, near));
				removed.addAll(List.of(lostSnowball, extreme));
			})
			.thenWaitUntil(() -> helper.assertTrue(((AbstractArrowAccessor) reset[0]).spacecraft$isInGround(), "flèche pas encore plantée"))
			.thenExecute(() -> {
				for (Projectile projectile : free) {
					helper.assertTrue(!projectile.isRemoved() && projectile.tickCount >= 2 && projectile.getGravity() == 0.0,
						"projectile qui tique en apesanteur : " + projectile);
				}
				VoidDrift.sweep(end);
				for (Entity entity : removed) {
					helper.assertTrue(entity.isRemoved(), "retiré hors de sa borne : " + entity + " à y = " + entity.getY());
				}
				for (Entity entity : kept) {
					helper.assertFalse(entity.isRemoved(), "jamais retiré : " + entity);
				}
				for (Projectile projectile : free) {
					helper.assertTrue(!projectile.isRemoved() && VoidDrift.isTracked(end, projectile), "vol libre suivi : " + projectile);
				}
				helper.assertTrue(VoidDrift.isTracked(end, trident[0]) && VoidDrift.isTracked(end, reset[1]), "trident et boule de neige suivis");
				helper.assertFalse(VoidDrift.isTracked(end, reset[0]), "flèche plantée : pas de vol libre");
				// Le champ d'un générateur de gravité (posé directement dans l'index) atteint la boule de neige : remise à zéro.
				ArtificialGravityIndex.put(end, generator, new GravityFieldSpec(generator, Direction.DOWN, 3, 3, 3, 1.0F, true));
				helper.assertTrue(reset[1].getGravity() > 0.0, "boule de neige dans le champ : gravité " + reset[1].getGravity());
				VoidDrift.sweep(end);
				helper.assertFalse(VoidDrift.isTracked(end, reset[1]), "boule de neige sous gravité : plus suivie");
				// Une minute de vol libre plus tard (tickCount avancé : le vol se compte en ticks vécus par le projectile).
				for (Projectile projectile : List.of(free.get(0), free.get(1), free.get(2), trident[0], reset[0], reset[1])) {
					projectile.tickCount += VoidDrift.FREE_FLIGHT_TICKS;
				}
				Vec3 tridentAt = trident[0].position();
				VoidDrift.sweep(end);
				ArtificialGravityIndex.remove(end, generator);
				for (Projectile projectile : free) {
					helper.assertTrue(projectile.isRemoved(), "projectile toujours là après son vol libre : " + projectile);
				}
				helper.assertTrue(!reset[0].isRemoved() && !reset[1].isRemoved(), "remis à zéro : flèche plantée et boule de neige sous gravité gardées");
				helper.assertTrue(trident[0].isRemoved(), "trident retiré du vol libre");
				List<ItemEntity> dropped = end.getEntitiesOfClass(ItemEntity.class, AABB.ofSize(tridentAt, 1.0, 1.0, 1.0),
					item -> item.getItem().is(Items.TRIDENT));
				helper.assertTrue(dropped.size() == 1 && dropped.getFirst().getDeltaMovement().lengthSqr() == 0.0, "trident tombé en objet : " + dropped);
				for (Entity entity : kept) {
					helper.assertFalse(entity.isRemoved(), "jamais retiré (second balayage) : " + entity);
				}
				// Phase du balayage : un tick propre à chacune des 15 tranches.
				Set<Integer> phases = new HashSet<>();
				for (int slice = -SpaceSlices.SLICES_PER_SIDE; slice <= SpaceSlices.SLICES_PER_SIDE; slice++) {
					phases.add(VoidDrift.phase(slice));
				}
				helper.assertValueEqual(phases.size(), 2 * SpaceSlices.SLICES_PER_SIDE + 1, "phases distinctes");
				SpaceCraft.LOGGER.info("[InfiniteVerticalTest] vide : {} projectiles retirés après leur vol libre, trident tombé en objet, {} entités "
					+ "éphémère et lointaine retirées, {} gardées", free.size(), removed.size(), kept.size());
				dropped.forEach(Entity::discard);
				kept.forEach(Entity::discard);
				reset[0].discard();
				reset[1].discard();
				end.setBlock(target, Blocks.AIR.defaultBlockState(), 3);
				force(end, column, false);
			})
			.thenSucceed();
	}

	/**
	 * Clé de case sur 12 bits (revue de P6c, point 2) : {@code BlockPos#asLong} code y sur 12 bits ; un joueur dont l'œil est
	 * 4 096 blocs au-dessus d'une pièce étanche pleine (même x et z) tombait sur la même clé et respirait son air. Il est
	 * désormais dans le vide (aucune pièce) ; à l'œil dans la pièce, il la respire. Le serveur de test n'a pas de tranche où
	 * y 2 200 − 4 096 serait dans la hauteur de construction (l'End, qui en joue une, s'arrête à 0) : même repli, dans
	 * l'overworld.
	 */
	@GameTest(maxTicks = 40)
	public void playerFarAboveARoomBreathesVacuum(GameTestHelper helper) {
		BlockPos center = new BlockPos(3, 3, 3);
		PressureTests.shell(helper, new BlockPos(1, 1, 1), new BlockPos(5, 5, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
		Room room = PressureTests.compute(helper, center);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce : " + room);
		PressureTests.fill(helper, PressureTests.world(helper), room);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, center);
		try {
			BlockPos cell = helper.absolutePos(center);
			double feetY = cell.getY() + 0.5 - player.getEyeHeight();
			player.snapTo(cell.getX() + 0.5, feetY, cell.getZ() + 0.5, 0.0F, 0.0F);
			PressureService.Located inside = PressureService.locate(player);
			helper.assertTrue(inside != null && inside.room() == room, "témoin : dans la pièce, il la respire (" + inside + ")");
			player.snapTo(cell.getX() + 0.5, feetY + 4096.0, cell.getZ() + 0.5, 0.0F, 0.0F);
			BlockPos eye = BlockPos.containing(player.getEyePosition());
			helper.assertTrue(eye.getY() == cell.getY() + 4096 && eye.asLong() == cell.asLong(), "même clé 4 096 blocs plus haut");
			helper.assertTrue(PressureTests.world(helper).roomAt(eye) == null, "aucune pièce à une case sans clé exacte");
			helper.assertTrue(PressureService.locate(player) == null, "4 096 blocs au-dessus : aucune pièce");
			helper.assertValueEqual(PressureService.airAt(player).kind(), RoomAir.Kind.NONE, "air au-dessus de la pièce");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Pavé de 2 × 1 × 2 blocs d'armure légère. */
	private static ShipBlockStorage box() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 1, 0, 1)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		return storage;
	}
}
