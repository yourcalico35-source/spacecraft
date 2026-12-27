package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity.Status;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.attach.ShipLocalMotion;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.space.gravity.GravityPull;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Angle de la gravité d'un générateur (P6B_DESIGN §22), sans gravité naturelle : sens de la chute à bord, adhérence au pont jusqu'à 45°,
 * générateur du monde, assemblage et désassemblage tournés, ancienne sauvegarde, boutons de l'écran. Les véhicules à roues sont dans
 * {@link VehicleGravityGameTests}, la fusion dans {@link ShipMergeGameTests}, le calcul dans {@code GravityPullTest}.
 */
public class GravityAngleGameTests {
	private static final String NATURAL_OFF = "spacecraft-test:natural_gravity_off";

	/**
	 * Client honnête d'un joueur à bord : le pas local du jeu ({@link ShipLocalMotion}) sous la gravité que le client calcule, annoncé au
	 * serveur à chaque tick.
	 */
	private static final class Walker {
		private final ServerPlayer player;
		private final ShipEntity ship;
		private final ShipAttachment state;
		private final int corrections;
		private float ahead;
		private boolean jump;

		Walker(GameTestHelper helper, ShipEntity ship, Vec3 feet) {
			this.ship = ship;
			player = ShipAttachGameTests.survivalPlayer(helper);
			helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "attache refusée");
			state = new ShipAttachment(ship.getId(), ship.getUUID(), feet, 0.0F, 0.0F);
			corrections = ServerShipAttachments.session(player).corrections;
		}

		void tick() {
			ShipLocalGravity.Felt felt = ShipLocalGravity.felt(ship, ship.getTransform(), player, state.feet);
			state.jumpRequested = jump && state.onGround;
			jump = false;
			ShipLocalMotion.step(ship.getStorage(), state, new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, felt.gravity(), 0.1F, 0.02F, 0.05F, 0.42F,
				0.0F, false, false, false, 0.0F, -1, false, null).withField(felt.field()), new ShipLocalMotion.Input(0.0F, ahead, false, 0));
			ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(ServerShipAttachments.session(player).lastClientSeq(),
				ServerShipAttachments.session(player).serverSeq(), ship.getId(), player.level().getServer().overworld().getGameTime(), state.feet, state.velocity,
				0.0F, 0.0F, state.onGround ? ShipLocalMovePayload.ON_GROUND : 0));
		}

		/** Le serveur a tout accepté : même place, aucune correction. */
		void assertAccepted(GameTestHelper helper, String label) {
			ShipAttachment held = ShipAttachable.of(player);
			helper.assertTrue(held != null, label + " : joueur détaché par le serveur");
			helper.assertTrue(held.feet.distanceTo(state.feet) < 1.0e-9, label + " : place du serveur " + held.feet + ", du client " + state.feet);
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, corrections, label + " : corrections");
		}

		void leave(GameTestHelper helper) {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
	}

	private static ItemEntity item(GameTestHelper helper, ShipEntity ship, Vec3 local) {
		Vec3 at = ship.getTransform().toWorld(local);
		ItemEntity item = new ItemEntity(helper.getLevel(), at.x, at.y, at.z, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
		item.setPickUpDelay(1000);
		helper.getLevel().addFreshEntity(item);
		return item;
	}

	/** Champ de bord de 1 g vers le bas, incliné de {@code degrees} vers +Z, sans générateur ni énergie : un pont vraiment nu. */
	private static void tiltedField(ShipEntity ship, BlockPos center, int hx, int hy, int hz, int degrees) {
		tiltedField(ship, center, hx, hy, hz, degrees, 1.0F);
	}

	private static void tiltedField(ShipEntity ship, BlockPos center, int hx, int hy, int hz, int degrees, float strength) {
		ship.gravityFields().put(center, new GravityFieldSpec(center, GravityPull.of(Direction.DOWN, Direction.SOUTH, degrees, 0), hx, hy, hz, strength, true));
	}

	/**
	 * Vrai générateur alimenté à bord, à 30°, 45°, 90° et 180° : pendant deux secondes, un objet lâché et un joueur en l'air vont tout droit
	 * dans la direction choisie, et le serveur accepte tous les pas du joueur. À 0,1 g : la même trajectoire, dix fois plus courte, tient
	 * dans la zone de test.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 300)
	public void fallFollowsTheAngle(GameTestHelper helper) {
		// Un mât, pour que les limites du vaisseau contiennent toute la chute.
		for (int y = 2; y <= 6; y++) {
			helper.setBlock(new BlockPos(5, y, 5), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ShipEntity ship = GravityGeneratorGameTests.generatorShip(helper);
		GravityGeneratorBlockEntity generator = GravityGeneratorGameTests.hosted(helper, ship);
		generator.configure(4, 4, 4, 0.1F, true);
		var sequence = helper.startSequence();
		ItemEntity[] item = new ItemEntity[1];
		Walker[] walker = new Walker[1];
		Vec3[] start = new Vec3[1];
		int[] angles = {30, 45, 90, 180};
		// À côté du pont (x de 1 à 6), dans le champ (de −3 à 6), sans rien toucher sur 4,8 blocs.
		Vec3[] places = {new Vec3(0.4, 5.5, 1.0), new Vec3(0.4, 5.5, 1.0), new Vec3(0.4, 3.0, 0.4), new Vec3(0.4, 0.5, 3.0)};
		for (int i = 0; i < angles.length; i++) {
			int degrees = angles[i];
			Vec3 pull = new Vec3(0.0, -Math.cos(Math.toRadians(degrees)), Math.sin(Math.toRadians(degrees)));
			Vec3 from = ship.getTransform().toLocal(helper.absoluteVec(places[i]));
			sequence.thenExecute(() -> generator.configureTilt(degrees, 0))
				.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 1
					&& ship.gravityFields().specs().getFirst().pull().forwardTilt() == degrees
					&& ship.gravityFields().specs().getFirst().strength() == 0.1F, "champ pas encore réglé : " + ship.gravityFields().specs()))
				.thenExecute(() -> {
					item[0] = item(helper, ship, from.add(0.0, 0.5, 0.0));
					start[0] = item[0].position();
					walker[0] = new Walker(helper, ship, from);
					helper.assertTrue(ShipLocalGravity.at(ship, ship.getTransform(), walker[0].player, from).distanceTo(pull.scale(0.008)) < 1.0e-9,
						"gravité du joueur à " + degrees + "° : " + ShipLocalGravity.at(ship, ship.getTransform(), walker[0].player, from));
				})
				.thenExecuteFor(40, () -> walker[0].tick())
				.thenExecute(() -> {
					Vec3 fallen = item[0].position().subtract(start[0]);
					helper.assertTrue(fallen.length() > 2.0 && fallen.normalize().dot(pull) > 0.9999, "objet à " + degrees + "° : " + fallen + ", attendu vers " + pull);
					Vec3 moved = walker[0].state.feet.subtract(from);
					double along = moved.dot(pull);
					helper.assertTrue(along > 4.6 && along < 5.1, "joueur à " + degrees + "° : tombé de " + along + " blocs");
					helper.assertTrue(moved.distanceTo(pull.scale(along)) < 1.0e-6, "joueur à " + degrees + "° : " + moved + " s'écarte de " + pull);
					walker[0].assertAccepted(helper, "chute à " + degrees + "°");
					walker[0].leave(helper);
					item[0].discard();
				});
		}
		sequence.thenExecute(ship::discard).thenSucceed();
	}

	/** Accroché à une échelle, un champ de biais ne change rien : la chute libre seule suit la gravité. */
	@GameTest
	public void aLadderIgnoresTheTiltedFall(GameTestHelper helper) {
		ShipBlockStorage ladders = new ShipBlockStorage();
		for (int y = -6; y <= 6; y++) {
			ladders.setBlockState(new BlockPos(0, y, 0), Blocks.LADDER.defaultBlockState());
		}
		Vec3 pull = GravityPull.of(Direction.DOWN, Direction.SOUTH, 45, 0).vector().scale(0.08);
		ShipLocalMotion.Params params = new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, pull, 0.1F, 0.02F, 0.05F, 0.42F, 0.0F, false, false, false, 0.0F, -1,
			false, null);
		ShipAttachment without = new ShipAttachment(1, UUID.randomUUID(), new Vec3(0.5, 0.5, 0.4), 0.0F, 0.0F);
		ShipAttachment with = new ShipAttachment(1, without.shipUuid, without.feet, 0.0F, 0.0F);
		for (int tick = 0; tick < 4; tick++) {
			ShipLocalMotion.step(ladders, without, params, ShipLocalMotion.Input.NONE);
			ShipLocalMotion.step(ladders, with, params.withField(1.0), ShipLocalMotion.Input.NONE);
			helper.assertTrue(ShipLocalMotion.onClimbable(ladders, with.feet), "plus sur l'échelle : " + with.feet);
			helper.assertValueEqual(with.velocity, without.velocity, "vitesse sur l'échelle au tick " + tick);
		}
		helper.assertTrue(with.feet.y < 0.5, "le joueur descend l'échelle : " + with.feet);
		helper.succeed();
	}

	/** Pont nu penché de 40° dans le monde, la pente vers +Z, au milieu de la zone de test. */
	private static ShipEntity deckAt40Degrees(GameTestHelper helper) {
		ShipEntity ship = CarriedEntitiesGameTests.deck(helper, 5, false);
		ship.setAnchored(true);
		Vec3 middle = helper.absoluteVec(new Vec3(4.5, 4.0, 4.0));
		ship.setPose(new Vector3d(middle.x, middle.y, middle.z), new Quaterniond().rotateX(Math.toRadians(40.0)));
		return ship;
	}

	/** Joueur et objet posés sur ce pont : ils y glissent (adhérence habituelle, 31°), ou y tiennent (champ d'un vaisseau, 46°). */
	private static GameTestSequence onTheSteepDeck(GameTestHelper helper, GameTestSequence sequence, ShipEntity ship, String label, boolean holds) {
		Walker[] walker = new Walker[1];
		ItemEntity[] item = new ItemEntity[1];
		Vec3[] start = new Vec3[2];
		return sequence.thenExecute(() -> {
			walker[0] = new Walker(helper, ship, new Vec3(2.5, 1.0, 1.0));
			item[0] = item(helper, ship, new Vec3(1.5, 1.1, 1.0));
			ShipLocalGravity.Felt felt = ShipLocalGravity.felt(ship, ship.getTransform(), walker[0].player, walker[0].state.feet);
			Vec3 down = new Vec3(0.0, -Math.cos(Math.toRadians(40.0)), Math.sin(Math.toRadians(40.0)));
			helper.assertTrue(felt.gravity().distanceTo(down.scale(0.08)) < 1.0e-9, label + " : gravité " + felt.gravity());
			helper.assertValueEqual(felt.grip(), holds ? AttachSettings.fieldStiction : AttachSettings.stiction, label + " : adhérence");
		})
			.thenExecuteFor(10, () -> walker[0].tick())
			.thenExecute(() -> {
				start[0] = walker[0].state.feet;
				start[1] = feet(helper, item[0]);
			})
			.thenExecuteFor(12, () -> walker[0].tick())
			.thenExecute(() -> {
				double slid = walker[0].state.feet.z - start[0].z;
				double itemSlid = feet(helper, item[0]).z - start[1].z;
				helper.assertTrue(walker[0].state.onGround, label + " : joueur pas sur le pont, " + walker[0].state.feet);
				helper.assertTrue(holds ? Math.abs(slid) < 1.0e-6 : slid > 0.4, label + " : joueur glissé de " + slid);
				helper.assertTrue(holds ? Math.abs(itemSlid) < 0.02 : itemSlid > 0.2, label + " : objet glissé de " + itemSlid);
				walker[0].assertAccepted(helper, label);
				walker[0].leave(helper);
				item[0].discard();
			});
	}

	/** Au sol d'une planète, sans champ de vaisseau : on glisse sur un pont penché de 40°, comme avant le réglage de l'angle. */
	@GameTest(maxTicks = 100)
	public void aDeckAt40DegreesSlidesUnderNaturalGravity(GameTestHelper helper) {
		ShipEntity ship = deckAt40Degrees(helper);
		onTheSteepDeck(helper, helper.startSequence(), ship, "gravité naturelle", false).thenExecute(ship::discard).thenSucceed();
	}

	/**
	 * Le même pont dans une station : on y glisse aussi, que le vaisseau n'ait aucun champ, un générateur réglé à 0 g, ou deux champs opposés.
	 * Témoin : avec un vrai champ de bord, la même pente ressentie est tenue.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 300)
	public void onlyAShipFieldHoldsADeckAt40Degrees(GameTestHelper helper) {
		GravityGeneratorBlockEntity station = GravityGeneratorGameTests.station(helper, 1.0F);
		ShipEntity ship = deckAt40Degrees(helper);
		BlockPos center = new BlockPos(2, 0, 2);
		var sequence = helper.startSequence().thenWaitUntil(() -> helper.assertTrue(station.isActive(), "station pas encore active : " + station.status()));
		onTheSteepDeck(helper, sequence, ship, "station seule", false).thenExecute(() -> tiltedField(ship, center, 3, 4, 4, 0, 0.0F));
		onTheSteepDeck(helper, sequence, ship, "générateur de bord à 0 g", false).thenExecute(() -> {
			tiltedField(ship, center, 3, 4, 4, 35);
			tiltedField(ship, center.above(), 3, 4, 4, -145);
		});
		onTheSteepDeck(helper, sequence, ship, "champs de bord opposés", false).thenExecute(() -> {
			ship.gravityFields().remove(center.above());
			tiltedField(ship, center, 3, 4, 4, 40);
		});
		onTheSteepDeck(helper, sequence, ship, "champ de bord", true).thenExecute(ship::discard).thenSucceed();
	}

	/**
	 * Pont sous un champ incliné : à 30° et à 45°, objet, cochon et joueur tiennent en place, le joueur marche et saute, sans correction ; à
	 * 60°, tous glissent dans le sens de l'inclinaison, puis tombent du bord.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 400)
	public void theDeckHoldsUpTo45Degrees(GameTestHelper helper) {
		ShipEntity ship = CarriedEntitiesGameTests.deck(helper, 5, false);
		ship.setAnchored(true);
		BlockPos center = new BlockPos(2, 0, 2);
		tiltedField(ship, center, 3, 4, 4, 30);
		ItemEntity item = item(helper, ship, new Vec3(1.5, 1.1, 1.5));
		Pig pig = EntityTypes.PIG.create(helper.getLevel(), EntitySpawnReason.COMMAND);
		pig.removeFreeWill();
		Vec3 pigAt = ship.getTransform().toWorld(new Vec3(3.5, 1.1, 1.5));
		pig.setPos(pigAt.x, pigAt.y, pigAt.z);
		helper.getLevel().addFreshEntity(pig);
		Walker walker = new Walker(helper, ship, new Vec3(2.5, 1.0, 1.0));
		Vec3[] start = new Vec3[3];
		Runnable mark = () -> {
			start[0] = feet(helper, item);
			start[1] = feet(helper, pig);
			start[2] = walker.state.feet;
		};
		// Le temps que l'objet finisse sa chute : presque arrêté, il ne fait plus qu'un pas tous les 4 ticks.
		var sequence = helper.startSequence().thenExecuteFor(80, walker::tick);
		for (int degrees : new int[] {30, 45}) {
			sequence.thenExecute(() -> tiltedField(ship, center, 3, 4, 4, degrees))
				.thenExecuteFor(2, walker::tick)
				.thenExecute(mark)
				.thenExecuteFor(40, walker::tick)
				.thenExecute(() -> {
					String label = " à " + degrees + "°";
					helper.assertTrue(feet(helper, item).distanceTo(start[0]) < 1.0e-5, "objet retenu" + label + " : " + start[0] + " → " + feet(helper, item));
					helper.assertTrue(feet(helper, pig).distanceTo(start[1]) < 1.0e-6, "cochon retenu" + label + " : " + start[1] + " → " + feet(helper, pig));
					helper.assertTrue(walker.state.feet.distanceTo(start[2]) < 1.0e-6 && walker.state.onGround, "joueur retenu" + label + " : " + walker.state.feet);
					// Il marche contre la pente ressentie (vers −Z), puis en revient.
					walker.ahead = -0.98F;
				})
				.thenExecuteFor(4, walker::tick)
				.thenExecute(() -> walker.ahead = 0.98F)
				.thenExecuteFor(4, walker::tick)
				.thenExecute(() -> walker.ahead = 0.0F)
				.thenExecuteFor(12, walker::tick)
				.thenExecute(() -> {
					helper.assertTrue(walker.state.feet.distanceTo(start[2]) > 0.001 && walker.state.feet.distanceTo(start[2]) < 0.6 && walker.state.onGround,
						"aller et retour à " + degrees + "° : " + start[2] + " → " + walker.state.feet);
					walker.assertAccepted(helper, "pont à " + degrees + "°");
				});
		}
		sequence.thenExecute(() -> {
			tiltedField(ship, center, 3, 4, 4, 30);
			start[2] = walker.state.feet;
			walker.jump = true;
		})
			.thenExecuteFor(6, walker::tick)
			.thenExecute(() -> helper.assertTrue(walker.state.feet.y > 2.0 && walker.state.feet.z > start[2].z + 0.3, "le saut à 30° part vers le haut du pont et dérive "
				+ "dans le sens de la gravité : " + start[2] + " → " + walker.state.feet))
			.thenExecuteFor(20, walker::tick)
			.thenExecute(() -> {
				helper.assertTrue(walker.state.onGround && walker.state.feet.z > start[2].z + 0.5, "retombé plus loin sur le pont : " + walker.state.feet);
				walker.assertAccepted(helper, "saut à 30°");
				walker.leave(helper);
				mark.run();
				tiltedField(ship, center, 3, 4, 4, 60);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(feet(helper, item).z > start[0].z + 0.2, "à 60°, l'objet glisse : " + start[0] + " → " + feet(helper, item));
				helper.assertTrue(feet(helper, pig).z > start[1].z + 0.2, "à 60°, le cochon glisse : " + start[1] + " → " + feet(helper, pig));
			})
			.thenWaitUntil(() -> {
				for (Entity entity : List.of(item, pig)) {
					Vec3 at = ship.getTransform().toLocal(entity.position());
					helper.assertTrue(at.z > 5.0 && at.y < 0.9, "tombé du bord, dans le sens de la gravité : " + entity + ", local " + at);
				}
			})
			.thenExecute(() -> {
				item.discard();
				pig.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/** Pieds locaux d'une entité embarquée. */
	private static Vec3 feet(GameTestHelper helper, Entity entity) {
		helper.assertTrue(CarriedEntities.isCarried(entity), "pas embarqué : " + entity);
		return ShipAttachable.of(entity).feet;
	}

	/** Sol du monde sous le champ incliné d'un vaisseau : l'objet posé tient à 45°, et glisse à 60°. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 80)
	public void aWorldFloorHoldsUpTo45Degrees(GameTestHelper helper) {
		BlockPos.betweenClosed(new BlockPos(1, 1, 1), new BlockPos(6, 1, 6)).forEach(pos -> helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK));
		ShipEntity ship = GravityGeneratorGameTests.singleBlock(helper, new BlockPos(3, 5, 3), 0.0);
		tiltedField(ship, BlockPos.ZERO, 3, 5, 3, 0);
		ItemEntity item = item(helper, ship, new Vec3(0.5, -2.9, -0.5));
		Vec3[] start = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(item.onGround(), "objet pas posé");
				tiltedField(ship, BlockPos.ZERO, 3, 5, 3, 45);
				start[0] = item.position();
			})
			.thenExecuteAfter(20, () -> {
				helper.assertTrue(item.position().distanceTo(start[0]) < 1.0e-6, "à 45°, l'objet tient : " + start[0] + " → " + item.position());
				tiltedField(ship, BlockPos.ZERO, 3, 5, 3, 60);
			})
			.thenExecuteAfter(12, () -> {
				helper.assertTrue(item.getZ() > start[0].z + 0.5, "à 60°, l'objet glisse : " + start[0] + " → " + item.position());
				item.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/** Dans le monde : seule la part vers le bas agit, sans rien de côté ; nulle dès 90°. L'écran le dit, et la consommation ne change pas. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void aTiltedStationGeneratorOnlyPullsDown(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = GravityGeneratorGameTests.generator(helper, Direction.UP, true);
		double demand = generator.demandWhenOn();
		int[][] tilts = {{0, 0}, {30, 0}, {0, -60}, {30, 60}, {90, 0}, {120, 0}, {180, 0}};
		double[] shares = {1.0, Math.cos(Math.toRadians(30.0)), 0.5, Math.cos(Math.toRadians(30.0)) * 0.5, 0.0, 0.0, 0.0};
		var sequence = helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()));
		for (int i = 0; i < tilts.length; i++) {
			int[] tilt = tilts[i];
			double share = shares[i];
			sequence.thenExecute(() -> generator.configureTilt(tilt[0], tilt[1])).thenExecuteAfter(2, () -> {
				String label = tilt[0] + "°, " + tilt[1] + "°";
				Vec3 at = Vec3.atLowerCornerOf(helper.absolutePos(BlockPos.ZERO)).add(1.5, 4.5, 1.5);
				ItemEntity item = new ItemEntity(helper.getLevel(), at.x, at.y, at.z, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
				helper.getLevel().addFreshEntity(item);
				helper.assertTrue(Math.abs(item.getGravity() - 0.04 * share) < 1.0e-9, "gravité à " + label + " : " + item.getGravity());
				item.tick();
				helper.assertTrue(item.getDeltaMovement().x == 0.0 && item.getDeltaMovement().z == 0.0, "rien de côté à " + label + " : " + item.getDeltaMovement());
				item.discard();
				helper.assertValueEqual(generator.status(), share == 1.0 ? Status.ACTIVE : share > 0.0 ? Status.PARTIAL_OUTSIDE_SHIP : Status.NO_EFFECT_OUTSIDE_SHIP,
					"état affiché à " + label);
				helper.assertValueEqual(generator.demandWhenOn(), demand, "consommation à " + label);
			});
		}
		sequence.thenSucceed();
	}

	/**
	 * L'écran d'un générateur de station penché, au-dessus d'une planète : la part qui agit vraiment, atténuation comprise, et l'atténuation dite
	 * quand elle joue. À 5°, jamais « 100 % ».
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void aTiltedStationGeneratorTellsItsRealShare(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = GravityGeneratorGameTests.generator(helper, Direction.UP, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()))
			.thenExecute(() -> {
				ItemEntity item = item(helper, new Vec3(1.5, 4.5, 1.5));
				try {
					assertShare(helper, generator, item, 0.0, 0, Status.ACTIVE, 100);
					assertShare(helper, generator, item, 0.0, 5, Status.PARTIAL_OUTSIDE_SHIP, 99);
					assertShare(helper, generator, item, 0.0, 30, Status.PARTIAL_OUTSIDE_SHIP, 87);
					assertShare(helper, generator, item, 0.25, 0, Status.ATTENUATED, 50);
					assertShare(helper, generator, item, 0.25, 5, Status.PARTIAL_ATTENUATED, 50);
					assertShare(helper, generator, item, 0.25, 30, Status.PARTIAL_ATTENUATED, 43);
					assertShare(helper, generator, item, 0.49, 85, Status.PARTIAL_ATTENUATED, 1);
					assertShare(helper, generator, item, 0.25, 90, Status.NO_EFFECT_OUTSIDE_SHIP, 0);
					assertShare(helper, generator, item, 0.5, 5, Status.CANCELLED, 0);
				} finally {
					TestHooks.setNaturalGravity(0.0);
				}
				item.discard();
			})
			.thenSucceed();
	}

	/** État et pourcentage lus par l'écran, comparés à ce qu'un objet dans le champ pèse en plus de la gravité naturelle. */
	private static void assertShare(GameTestHelper helper, GravityGeneratorBlockEntity generator, ItemEntity item, double natural, int degrees, Status status,
		int percent) {
		String label = degrees + "° sous " + natural + " g";
		TestHooks.setNaturalGravity(natural);
		generator.configureTilt(degrees, 0);
		// Publié tout de suite : le générateur ne le fait qu'à son prochain tick.
		ArtificialGravityIndex.put(helper.getLevel(), generator.getBlockPos(), generator.spec());
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			GravityGeneratorMenu menu = (GravityGeneratorMenu) generator.createMenu(7, player.getInventory(), player);
			helper.assertValueEqual(menu.status(), status, "état à " + label);
			helper.assertValueEqual(menu.sharePercent(), percent, "pourcentage à " + label);
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
		double felt = 100.0 * (item.getGravity() / 0.04 - natural);
		helper.assertTrue(Math.abs(felt - percent) <= 1.0, "gravité vraiment ajoutée à " + label + " : " + felt + " %, affiché " + percent + " %");
	}

	/** Objet lâché sans vitesse en un point de la zone de test. */
	private static ItemEntity item(GameTestHelper helper, Vec3 relative) {
		Vec3 at = helper.absoluteVec(relative);
		ItemEntity item = new ItemEntity(helper.getLevel(), at.x, at.y, at.z, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
		helper.getLevel().addFreshEntity(item);
		return item;
	}

	/**
	 * Désassemblé après un quart de tour autour de chaque axe, puis réassemblé : les réglages sont gardés, et l'attraction garde sa direction
	 * par rapport aux blocs.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 40)
	public void theAngleFollowsTheShip(GameTestHelper helper) {
		ShipEntity ship = GravityGeneratorGameTests.generatorShip(helper);
		GravityGeneratorBlockEntity generator = GravityGeneratorGameTests.hosted(helper, ship);
		generator.configureTilt(35, -20);
		List<Quaterniond> turns = List.of(new Quaterniond().rotationY(Math.PI / 2.0), new Quaterniond().rotationZ(Math.PI / 2.0),
			new Quaterniond().rotateX(Math.PI / 2.0), new Quaterniond().rotateX(Math.PI));
		for (Quaterniond turn : turns) {
			Vec3 local = generator.spec().pull().vector();
			ship.setAnchored(false);
			// Au milieu de la structure de test, fermée par un plafond.
			Vec3 middle = helper.absoluteVec(new Vec3(4.0, 4.5, 4.0));
			ship.setPose(new Vector3d(middle.x, middle.y, middle.z), turn);
			Vec3 expected = ship.getTransform().toWorldDir(local);
			ShipOperationResult result = ShipDisassembler.disassemble(ship);
			helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			generator = null;
			for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-3, 0, -3)), helper.absolutePos(new BlockPos(10, 24, 10)))) {
				if (helper.getLevel().getBlockEntity(pos) instanceof GravityGeneratorBlockEntity found) {
					generator = found;
				}
			}
			helper.assertTrue(generator != null, "générateur absent après le désassemblage");
			GravityPull placed = generator.spec().pull();
			helper.assertTrue(placed.forwardTilt() == 35 && placed.sideTilt() == -20, "réglages gardés : " + placed);
			helper.assertTrue(placed.vector().distanceTo(expected) < 1.0e-9, "attraction après le tour : " + placed.vector() + ", attendu " + expected);
			result = ShipAssembler.assemble(helper.getLevel(), generator.getBlockPos());
			helper.assertTrue(result.success(), "réassemblage refusé : " + result.message().getString());
			ship = result.ship();
			BlockPos at = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(generator.getBlockPos())));
			generator = (GravityGeneratorBlockEntity) ship.blockEntityHost().get(at);
			helper.assertTrue(ship.getTransform().toWorldDir(generator.spec().pull().vector()).distanceTo(expected) < 1.0e-9, "attraction après l'assemblage : "
				+ generator.spec().pull());
		}
		ship.discard();
		helper.succeed();
	}

	/** Sauvegarde d'avant le réglage : aucune inclinaison, le champ d'avant ; avec le réglage : relu tel quel ; valeurs aberrantes : un tour. */
	@GameTest(environment = NATURAL_OFF)
	public void anOldSaveHasNoTilt(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = GravityGeneratorGameTests.generator(helper, Direction.UP, false);
		GravityFieldSpec before = generator.spec();
		helper.assertValueEqual(before.pull().vector(), new Vec3(0.0, -1.0, 0.0), "sans réglage : droit vers le bas");
		generator.configureTilt(-35, 120);
		GravityFieldSpec tilted = generator.spec();
		CompoundTag saved = generator.saveCustomOnly(helper.getLevel().registryAccess());
		CompoundTag old = saved.copy();
		old.remove("tilt_forward");
		old.remove("tilt_side");
		load(helper, generator, old);
		helper.assertValueEqual(generator.spec(), before, "ancienne sauvegarde");
		load(helper, generator, saved);
		helper.assertValueEqual(generator.spec(), tilted, "sauvegarde relue");
		CompoundTag forged = saved.copy();
		forged.putInt("tilt_forward", 365);
		forged.putInt("tilt_side", -190);
		load(helper, generator, forged);
		helper.assertValueEqual(generator.spec().pull().forwardTilt(), 5, "tour en trop");
		helper.assertValueEqual(generator.spec().pull().sideTilt(), 170, "tour en trop, dans l'autre sens");
		helper.succeed();
	}

	private static void load(GameTestHelper helper, GravityGeneratorBlockEntity generator, CompoundTag tag) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			generator.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), tag));
		}
	}

	/** Boutons de l'écran, par le menu du serveur : pas de 5° et de 15°, tour complet, retour à 0°, identifiants inconnus refusés. */
	@GameTest(environment = NATURAL_OFF)
	public void theScreenButtonsSetTheAngle(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = GravityGeneratorGameTests.generator(helper, Direction.UP, false);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			GravityGeneratorMenu menu = (GravityGeneratorMenu) generator.createMenu(7, player.getInventory(), player);
			int forward = GravityGeneratorMenu.BUTTON_TILT + 1;
			int side = GravityGeneratorMenu.BUTTON_TILT + 3;
			press(helper, menu, player, forward, 2);
			press(helper, menu, player, side - 1, 1);
			assertTilt(helper, menu, generator, 10, -5, "5° par clic");
			press(helper, menu, player, forward + GravityGeneratorMenu.BUTTON_TILT_BIG, 6);
			press(helper, menu, player, side + GravityGeneratorMenu.BUTTON_TILT_BIG, 1);
			assertTilt(helper, menu, generator, 100, 10, "15° avec Maj");
			press(helper, menu, player, forward + GravityGeneratorMenu.BUTTON_TILT_BIG, 6);
			assertTilt(helper, menu, generator, -170, 10, "au-delà de 180°, le tour continue");
			press(helper, menu, player, forward - 1, 2);
			assertTilt(helper, menu, generator, 180, 10, "180° atteint");
			press(helper, menu, player, GravityGeneratorMenu.BUTTON_STRAIGHTEN, 1);
			assertTilt(helper, menu, generator, 0, 0, "redressé");
			helper.assertFalse(menu.clickMenuButton(player, GravityGeneratorMenu.BUTTON_MAX + 1), "identifiant inconnu accepté");
			helper.assertFalse(menu.clickMenuButton(player, -1), "identifiant négatif accepté");
			assertTilt(helper, menu, generator, 0, 0, "identifiants refusés sans effet");
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
		}
		helper.succeed();
	}

	private static void press(GameTestHelper helper, GravityGeneratorMenu menu, ServerPlayer player, int button, int times) {
		for (int i = 0; i < times; i++) {
			helper.assertTrue(menu.clickMenuButton(player, button), "bouton " + button + " refusé");
		}
	}

	private static void assertTilt(GameTestHelper helper, GravityGeneratorMenu menu, GravityGeneratorBlockEntity generator, int forward, int side, String label) {
		GravityPull pull = generator.spec().pull();
		helper.assertTrue(pull.forwardTilt() == forward && pull.sideTilt() == side, label + " : " + pull);
		helper.assertValueEqual(menu.pull(), pull, label + " : attraction lue par l'écran");
	}
}
