package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.suit.BodyRendering;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.FlightMotion;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.client.suit.look.ClientSuitLooks;
import com.spacecraft.client.suit.look.SuitRender;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.Finish;
import com.spacecraft.survival.look.PieceLook;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitSlot;
import com.spacecraft.survival.look.SuitStatus;
import com.spacecraft.survival.look.VisorLook;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.DoubleUnaryOperator;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Animations des tenues en solo (docs/SUIT_LOOK_DESIGN.md §4 et §5), captures {@code anim_*} :
 * <ul>
 *   <li>pose de vol du joueur local en vue F5, sans puis avec tenue : stationnaire, en avant, montée, descente près du sol, virage ; rien
 *       au sol, une recherche du sol par tick au plus ;</li>
 *   <li>arc bandé et arbalète chargée, dans chaque main, droitier et gaucher : le vol ne bouge aucun bras ; un joueur qui rampe n'a pas la
 *       pose ;</li>
 *   <li>la même vue sur d'autres joueurs, de profil et de face, avec l'étiquette de nom et un objet tenu ; posés, ils la perdent ;</li>
 *   <li>en plein vol : poste, spectateur, mort et changement de dimension ne laissent rien de la pose ;</li>
 *   <li>apesanteur : en orientation libre, seuls les membres prennent la pose ;</li>
 *   <li>casque repliable : cinq étapes du repli de face et de profil, au poste de pilotage, brillant, de loin ; durée et sons.</li>
 * </ul>
 */
public class SuitAnimationClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final int FOLDING = SuitSlot.HELMET.models() - 1;
	private static final int CAMERA_TURN = 14;
	private static final String MATE = "vol-";
	private static final Vec3 STAGE = new Vec3(0.5, GROUND, 30.5);
	/** Du premier joueur fictif au second : on les voit tous les deux de profil comme de face. */
	private static final Vec3 SPACING = new Vec3(0.9, 0.0, -1.9);
	private static final Vec3 PROFILE = new Vec3(-3.4, 0.3, 0.0);
	private static final Vec3 FRONT = new Vec3(-2.6, 0.4, 2.4);
	private static final BlockPos COCKPIT = new BlockPos(24, GROUND, 1);
	/** Assez haut pour voler sans voir le sol. */
	private static final Vec3 SKY = new Vec3(0.5, GROUND + 9, 0.5);
	/** Loin de l'île : le dragon projette qui apparaît près de lui. */
	private static final Vec3 END_SKY = new Vec3(700.5, 130.0, 0.5);

	private static final SuitLook SUIT = SuitLook.DEFAULT.withEnabled(true)
		.withEveryPiece(piece -> new PieceLook(piece.choice(), 0xE8E8E8, 0x2A5CC8, Finish.MATTE))
		.withPiece(SuitSlot.BACKPACK, new PieceLook(3, 0x5A6270, 0xD0A020, Finish.METAL));
	/** Couleurs du casque dans l'addon, sur une tenue sombre. */
	private static final SuitLook FOLDER = SUIT
		.withPiece(SuitSlot.HELMET, new PieceLook(FOLDING, 0x3A404C, 0xA87424, Finish.MATTE));

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			ownFlight(context, server, world, null, "sans_tenue");
			ownFlight(context, server, world, SUIT, "tenue");
			armed(context, server);
			crawling(context, server);
			mates(context, server, world);
			fold(context, server, world);
			transitions(context, server, world);
			weightless(context, server, world);
		} finally {
			context.runOnClient(minecraft -> {
				ClientSuitLooks.heldOpen = Float.NaN;
				HudVisibility.hide(minecraft, false);
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				minecraft.options.mainHand().set(HumanoidArm.RIGHT);
			});
		}
	}

	// --- Pose de vol : soi-même, vue F5 -------------------------------------------------------------------

	private static void ownFlight(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, @Nullable SuitLook look,
		String name) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			if (look != null) {
				self(s).setAttached(ModAttachments.SUIT_LOOK, look);
			}
		});
		server.runCommand("tp @a 0.5 " + GROUND + " 0.5 0 5");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		JetpackClientGameTest.toggleJetpack(context, server, true);
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(20);
		expect(pose(context) == null, "pose de vol au sol, jetpack allumé");
		Shots.take(context, "anim_" + name + "_0_sol");

		// Montée
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(40);
		FlightMotion.Pose climb = shoot(context, name, "1_montee");
		expect(climb.climb() > 0.5F && climb.limbs() > 0.9F, "montée : " + climb);
		context.getInput().releaseKey(options -> options.keyJump);
		context.waitTicks(40);

		// Stationnaire
		FlightMotion.Pose hover = shoot(context, name, "2_stationnaire");
		expect(Math.abs(hover.lean()) < 0.5F && Math.abs(hover.bank()) < 0.5F && hover.limbs() > 0.95F && hover.body() > 0.95F, "stationnaire : " + hover);

		// En avant : le corps penche, la vitesse ne change pas (JetpackClientGameTest la mesure).
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(20);
		FlightMotion.Pose forward = shoot(context, name, "3_avant");
		expect(forward.lean() > 10.0F, "en avant : " + forward);
		// Virage : le regard tourne d'un pas régulier.
		float bank = 0.0F;
		for (int tick = 0; tick < 14; tick++) {
			context.runOnClient(minecraft -> minecraft.player.setYRot(minecraft.player.getYRot() + 6.0F));
			context.waitTick();
			bank = pose(context).bank();
		}
		FlightMotion.Pose turn = pose(context);
		Shots.take(context, "anim_" + name + "_4_virage_dos");
		expect(bank > 3.0F, "virage à droite : " + turn);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(40);

		// Descente en plein ciel, puis atterrissage.
		int checks = context.computeOnClient(minecraft -> JetpackPose.groundChecks);
		int from = context.computeOnClient(minecraft -> minecraft.player.tickCount);
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(8);
		expect(shoot(context, name, "5_descente").climb() < -0.4F, "descente");
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		context.waitTicks(20);
		// Le reste du chemin depuis une hauteur connue : la première descente a pu finir près du sol.
		server.runCommand("tp @a 0.5 " + (GROUND + 7) + " 0.5 0 5");
		context.waitTicks(30);
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitFor(minecraft -> minecraft.player.getY() < GROUND + 1.0, 200);
		FlightMotion.Pose landing = pose(context);
		Shots.take(context, "anim_" + name + "_6_atterrissage_dos");
		expect(landing.landing() > 0.2F, "près du sol : " + landing);
		context.waitFor(minecraft -> minecraft.player.onGround(), 100);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		int searched = context.computeOnClient(minecraft -> JetpackPose.groundChecks) - checks;
		int ticks = context.computeOnClient(minecraft -> minecraft.player.tickCount) - from;
		SpaceCraft.LOGGER.info("[SuitAnimationTest] {} : {} recherches du sol en {} ticks de descente", name, searched, ticks);
		expect(searched > 0 && searched <= ticks + 1, "recherches du sol : " + searched + " en " + ticks + " ticks");
		// Posé, la pose s'efface en moins de deux secondes de temps réel.
		long start = System.nanoTime();
		while (pose(context) != null) {
			context.waitTick();
			expect(System.nanoTime() - start < 5_000_000_000L, "pose de vol encore là au sol : " + pose(context) + ", "
				+ context.computeOnClient(minecraft -> minecraft.player.onGround() + ", y = " + minecraft.player.getY()));
		}
		// Toujours posé, jetpack allumé : les autres joueurs ne reçoivent pas un vol qui va et vient.
		for (int tick = 0; tick < 20; tick++) {
			context.waitTick();
			Byte status = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getAttached(ModAttachments.SUIT_STATUS));
			expect(status == null || !SuitStatus.flying(status), "posé, vol encore annoncé aux autres au tick " + tick + " : " + status);
		}
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		JetpackClientGameTest.toggleJetpack(context, server, false);
	}

	/** De dos puis de face (F5 deux fois), à quelques ticks d'écart ; renvoie la pose de la première. */
	private static FlightMotion.Pose shoot(ClientGameTestContext context, String name, String moment) {
		FlightMotion.Pose pose = pose(context);
		expect(pose != null, "aucune pose de vol : " + moment);
		Shots.take(context, "anim_" + name + "_" + moment + "_dos");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
		// La caméra F5 passe devant en douceur.
		context.waitTicks(CAMERA_TURN);
		Shots.take(context, "anim_" + name + "_" + moment + "_face");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(CAMERA_TURN);
		SpaceCraft.LOGGER.info("[SuitAnimationTest] {} {} : {}", name, moment, pose);
		return pose;
	}

	private static FlightMotion.@Nullable Pose pose(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> LevelRenderStates.create(minecraft, minecraft.player, 1.0F).getData(JetpackPose.KEY));
	}

	// --- Pose de vol : armes, ramper, changements en plein vol ---------------------------------------------

	/** Le joueur local, en survie et réservoir plein, à l'arrêt en plein ciel, jetpack allumé. */
	private static void hover(ClientGameTestContext context, TestServerContext server, Vec3 at) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> SuitService.runtime(self(s)).chargeHydrogen(Double.MAX_VALUE));
		context.waitTicks(3);
		JetpackClientGameTest.toggleJetpack(context, server, true);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f 0 5", at.x, at.y, at.z));
		context.waitTicks(40);
		FlightMotion.Pose pose = pose(context);
		expect(pose != null && pose.limbs() > 0.95F && Math.abs(pose.lean()) < 1.0F && Math.abs(pose.bank()) < 1.0F, "stationnaire : " + pose);
	}

	/** Un arc bandé ou une arbalète chargée occupe les deux bras : le vol n'en bouge aucun, seulement les jambes. */
	private static void armed(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		for (HumanoidArm main : HumanoidArm.values()) {
			context.runOnClient(minecraft -> {
				minecraft.options.mainHand().set(main);
				minecraft.options.broadcastOptions();
			});
			context.waitFor(minecraft -> minecraft.player.getMainArm() == main, 40);
			String side = main == HumanoidArm.RIGHT ? "droitier" : "gaucher";
			server.runCommand("clear @a");
			hover(context, server, SKY);
			// Témoin : mains vides, les bras suivent le vol.
			Limbs free = limbs(context);
			expect(free.armsMoved() && free.legsMoved(), side + ", mains vides : " + free);
			for (String slot : new String[] {"weapon.mainhand", "weapon.offhand"}) {
				server.runCommand("clear @a");
				server.runCommand("item replace entity @a inventory.0 with minecraft:arrow 16");
				server.runCommand("item replace entity @a " + slot + " with minecraft:bow");
				context.waitTicks(5);
				context.getInput().holdKey(options -> options.keyUse);
				context.waitTicks(25);
				String bow = "arc_" + side + "_" + slot.substring(7);
				expectSteady(context, HumanoidModel.ArmPose.BOW_AND_ARROW, bow);
				shoot(context, "arme", bow);
				context.getInput().releaseKey(options -> options.keyUse);
				server.runCommand("item replace entity @a " + slot
					+ " with minecraft:crossbow[minecraft:charged_projectiles=[{id:\"minecraft:arrow\"}]]");
				// La flèche partie, le bras retombe.
				context.waitTicks(15);
				String crossbow = "arbalete_" + side + "_" + slot.substring(7);
				expectSteady(context, HumanoidModel.ArmPose.CROSSBOW_HOLD, crossbow);
				shoot(context, "arme", crossbow);
			}
		}
		server.runCommand("clear @a");
		context.runOnClient(minecraft -> {
			minecraft.options.mainHand().set(HumanoidArm.RIGHT);
			minecraft.options.broadcastOptions();
		});
		context.waitFor(minecraft -> minecraft.player.getMainArm() == HumanoidArm.RIGHT, 40);
	}

	private static void expectSteady(ClientGameTestContext context, HumanoidModel.ArmPose held, String name) {
		Limbs limbs = limbs(context);
		SpaceCraft.LOGGER.info("[SuitAnimationTest] {} : {}", name, limbs);
		expect(limbs.right() == held || limbs.left() == held, name + " : arme non tenue, " + limbs);
		expect(!limbs.armsMoved() && limbs.legsMoved(), name + " : " + limbs);
	}

	/** Ce que la pose de vol change aux membres du modèle, sur le même état de rendu. */
	private record Limbs(HumanoidModel.ArmPose right, HumanoidModel.ArmPose left, boolean armsMoved, boolean legsMoved) {
	}

	private static Limbs limbs(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			AvatarRenderer<?> renderer = (AvatarRenderer<?>) minecraft.getEntityRenderDispatcher().getRenderer(minecraft.player);
			AvatarRenderState state = (AvatarRenderState) LevelRenderStates.create(minecraft, minecraft.player, 1.0F);
			expect(state.getData(JetpackPose.KEY) != null, "pas en vol");
			PlayerModel model = renderer.getModel();
			model.setupAnim(state);
			float[] arms = angles(model.rightArm, model.leftArm);
			float[] legs = angles(model.rightLeg, model.leftLeg);
			state.setData(JetpackPose.KEY, null);
			model.setupAnim(state);
			return new Limbs(state.rightArmPose, state.leftArmPose, !Arrays.equals(arms, angles(model.rightArm, model.leftArm)),
				!Arrays.equals(legs, angles(model.rightLeg, model.leftLeg)));
		});
	}

	private static float[] angles(ModelPart right, ModelPart left) {
		return new float[] {right.xRot, right.yRot, right.zRot, left.xRot, left.yRot, left.zRot};
	}

	/** Un plafond trop bas en plein vol : le joueur rampe, sans la pose de vol ; elle revient avec la place. */
	private static void crawling(ClientGameTestContext context, TestServerContext server) {
		hover(context, server, SKY);
		int ceiling = Mth.floor(context.computeOnClient(minecraft -> minecraft.player.getY()) + 0.3) + 1;
		String slab = "fill -1 " + ceiling + " -1 1 " + ceiling + " 1 minecraft:";
		server.runCommand(slab + "stone");
		context.waitFor(minecraft -> minecraft.player.isVisuallySwimming(), 20);
		context.waitTick();
		expect(context.computeOnClient(minecraft -> !minecraft.player.isSwimming() && ClientSuit.jetpackUsable(minecraft.player)), "il nage, ou ne vole plus");
		expect(pose(context) == null, "pose de vol en rampant : " + pose(context));
		Shots.take(context, "anim_rampe_en_vol");
		server.runCommand(slab + "air");
		context.waitFor(minecraft -> !minecraft.player.isVisuallySwimming(), 20);
		context.waitTicks(20);
		expect(pose(context) != null, "pose de vol perdue après avoir rampé");
	}

	/** Poste, spectateur, mort, autre dimension : pris en plein vol, vers l'avant, le corps ne garde rien de sa pose. */
	private static void transitions(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		server.runCommand("clear @a");
		CockpitGalleryClientGameTest.place(server, COCKPIT, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE);

		rush(context, server);
		server.runOnServer(s -> CockpitGalleryClientGameTest.sit(s.overworld(), self(s), COCKPIT));
		context.waitFor(minecraft -> minecraft.player.isPassenger(), 60);
		expect(pose(context) == null, "pose de vol gardée au poste : " + pose(context));
		server.runOnServer(s -> self(s).stopRiding());
		context.waitFor(minecraft -> !minecraft.player.isPassenger(), 60);

		rush(context, server);
		server.runCommand("gamemode spectator @a");
		context.waitFor(minecraft -> minecraft.player.isSpectator(), 60);
		expect(pose(context) == null, "pose de vol gardée en spectateur : " + pose(context));

		rush(context, server);
		server.runCommand("kill @a");
		context.waitFor(minecraft -> minecraft.player.isDeadOrDying(), 60);
		expect(pose(context) == null, "pose de vol gardée par un mort : " + pose(context));
		context.waitTicks(25);
		context.runOnClient(minecraft -> minecraft.player.respawn());
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isAlive(), 400);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(20);
		expect(pose(context) == null, "pose de vol après la réapparition : " + pose(context));

		rush(context, server);
		travel(context, server, world, "the_end", Level.END);
		rush(context, server);
		travel(context, server, world, "overworld", Level.OVERWORLD);
		JetpackClientGameTest.toggleJetpack(context, server, false);
	}

	/** En plein ciel, le corps penché vers l'avant, dans la dimension où est le joueur. */
	private static void rush(ClientGameTestContext context, TestServerContext server) {
		boolean end = context.computeOnClient(minecraft -> minecraft.level.dimension() == Level.END);
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		hover(context, server, end ? END_SKY : SKY);
		context.getInput().holdKeyFor(options -> options.keyUp, 20);
		FlightMotion.Pose pose = pose(context);
		expect(pose != null && pose.lean() > 8.0F, "vers l'avant : " + pose);
	}

	private static void travel(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, String name, ResourceKey<Level> to) {
		Vec3 at = to == Level.END ? END_SKY : SKY;
		server.runCommand(String.format(Locale.ROOT, "execute in minecraft:%s run tp @a %.2f %.2f %.2f 0 5", name, at.x, at.y, at.z));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == to, 600);
		FlightMotion.Pose arrival = pose(context);
		expect(arrival == null || Math.abs(arrival.lean()) < 20.0F && Math.abs(arrival.bank()) < 15.0F, "arrivée, " + name + " : " + arrival);
		world.getConnection().waitForChunksRender();
		context.waitTicks(60);
		FlightMotion.Pose pose = pose(context);
		SpaceCraft.LOGGER.info("[SuitAnimationTest] {} : à l'arrivée {}, puis {}", name, arrival, pose);
		expect(pose == null || Math.abs(pose.lean()) < 1.0F && Math.abs(pose.bank()) < 1.0F, "le vol d'avant reste, " + name + " : " + pose);
	}

	// --- Pose de vol : les autres joueurs -----------------------------------------------------------------

	private static void mates(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("gamemode spectator @a");
		context.waitTicks(5);
		// Sans tenue, avec une épée et une armure ; en tenue.
		mate(server, 0, STAGE, 0.0F, null, true);
		mate(server, 1, STAGE.add(SPACING), 0.0F, SUIT, true);
		context.waitTicks(10);
		context.runOnClient(minecraft -> {
			// Chez le client : l'équipement d'un joueur fictif, qui n'a pas de vraie connexion, ne part pas.
			Player plain = remote(minecraft, 0);
			plain.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
			plain.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
			plain.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
		});
		expect(remotePose(context, 0) == null && remotePose(context, 1) == null, "pose de vol d'un joueur au sol");
		expect(server.computeOnServer(s -> mates(s).getFirst().getAttached(ModAttachments.SUIT_STATUS)) == null, "état diffusé pour un joueur au sol sans tenue");
		server.runOnServer(s -> mates(s).forEach(mate -> SuitService.runtime(mate).set(SuitState.JETPACK_ON, true)));

		FlightMotion.Pose hover = flight(context, server, "stationnaire", 40, t -> 0.0, t -> 4.0);
		expect(hover.limbs() > 0.9F && Math.abs(hover.lean()) < 1.0F, "stationnaire, autre joueur sans tenue : " + hover);
		Byte status = server.computeOnServer(s -> mates(s).getFirst().getAttached(ModAttachments.SUIT_STATUS));
		expect(status != null && status == SuitStatus.ONLY_FLYING, "état diffusé d'un joueur sans tenue qui vole : " + status);
		FlightMotion.Pose forward = flight(context, server, "avant", 40, t -> t * 0.4, t -> 4.0);
		expect(forward.lean() > 12.0F, "en avant : " + forward);
		FlightMotion.Pose back = flight(context, server, "arriere", 40, t -> -t * 0.3, t -> 4.0);
		expect(back.lean() < -8.0F, "en arrière : " + back);
		FlightMotion.Pose climb = flight(context, server, "montee", 40, t -> 0.0, t -> 2.0 + t * 0.35);
		expect(climb.climb() > 0.9F, "montée : " + climb);
		FlightMotion.Pose descent = flight(context, server, "descente", 40, t -> 0.0, t -> 18.0 - t * 0.35);
		expect(descent.climb() < -0.9F && descent.landing() < 0.1F, "descente : " + descent);
		FlightMotion.Pose landing = flight(context, server, "atterrissage", 40, t -> 0.0, t -> Math.max(0.3, 5.1 - t * 0.12));
		expect(landing.landing() > 0.4F, "près du sol : " + landing);

		// Posés, jetpack encore allumé : le serveur n'annonce plus leur vol et leur pose s'efface.
		server.runOnServer(s -> {
			List<ServerPlayer> mates = mates(s);
			for (int i = 0; i < mates.size(); i++) {
				Vec3 at = STAGE.add(SPACING.scale(i));
				mates.get(i).snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
			}
		});
		long landed = System.nanoTime();
		while (remotePose(context, 0) != null || remotePose(context, 1) != null) {
			context.waitTick();
			expect(System.nanoTime() - landed < 5_000_000_000L, "pose de vol encore là, joueurs posés : " + remotePose(context, 0) + ", "
				+ remotePose(context, 1));
		}
		expect(context.computeOnClient(minecraft -> remote(minecraft, 0) != null && remote(minecraft, 1) != null), "joueurs fictifs disparus");
		expect(server.computeOnServer(s -> mates(s).stream().noneMatch(mate -> {
			Byte sent = mate.getAttached(ModAttachments.SUIT_STATUS);
			return sent != null && SuitStatus.flying(sent);
		})), "posés, vol encore annoncé");

		server.runOnServer(s -> mates(s).forEach(mate -> SuitService.runtime(mate).set(SuitState.JETPACK_ON, false)));
		context.waitTicks(3);
		expect(server.computeOnServer(s -> mates(s).getFirst().getAttached(ModAttachments.SUIT_STATUS)) == null, "jetpack coupé : plus rien à diffuser");
		server.runOnServer(SuitAnimationClientGameTest::removeMates);
		context.waitTicks(3);
	}

	/**
	 * Fait voler les joueurs fictifs, {@code z} et la hauteur données par tick, puis les photographie de profil et de trois quarts face, la
	 * caméra placée d'après leur position chez le client. Renvoie la pose du premier juste avant la photographie, en plein mouvement : ensuite,
	 * elle dépendrait du temps que prennent les captures.
	 */
	private static FlightMotion.Pose flight(ClientGameTestContext context, TestServerContext server, String name, int ticks,
		DoubleUnaryOperator along, DoubleUnaryOperator height) {
		FlightMotion.Pose moving = null;
		for (int tick = 0; tick <= ticks + 2; tick++) {
			int now = tick;
			server.runOnServer(s -> {
				List<ServerPlayer> mates = mates(s);
				for (int i = 0; i < mates.size(); i++) {
					Vec3 at = STAGE.add(SPACING.scale(i)).add(0.0, height.applyAsDouble(now), along.applyAsDouble(now));
					mates.get(i).snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
				}
			});
			follow(context, tick <= ticks ? PROFILE : FRONT);
			context.waitTick();
			if (tick >= ticks) {
				follow(context, tick == ticks ? PROFILE : FRONT);
			}
			if (tick == ticks) {
				moving = remotePose(context, 0);
				Shots.take(context, "anim_autres_" + name + "_profil");
			} else if (tick == ticks + 2) {
				Shots.take(context, "anim_autres_" + name + "_face");
			}
		}
		SpaceCraft.LOGGER.info("[SuitAnimationTest] autres, {} : {} ; serveur : {} ; client : {}", name, moving,
			server.computeOnServer(s -> mates(s).stream().map(mate -> mate.position() + " au sol " + mate.onGround() + ", utilisable "
				+ SuitService.jetpackUsable(mate) + ", vol créatif " + mate.getAbilities().flying + ", état " + mate.getAttached(ModAttachments.SUIT_STATUS)).toList()),
			context.computeOnClient(minecraft -> minecraft.level.players().stream().map(player -> player.getGameProfile().name() + " " + player.position()
				+ ", état " + player.getAttached(ModAttachments.SUIT_STATUS)).toList()));
		expect(moving != null && remotePose(context, 1) != null, name + " : aucune pose de vol des autres joueurs");
		return moving;
	}

	/** Place la caméra (joueur local, spectateur) à cet écart du milieu des joueurs fictifs, tournée vers eux. */
	private static void follow(ClientGameTestContext context, Vec3 offset) {
		context.runOnClient(minecraft -> {
			Player mate = remote(minecraft, 0);
			LocalPlayer self = minecraft.player;
			if (mate == null) {
				return;
			}
			Vec3 target = mate.position().add(SPACING.scale(0.5)).add(0.0, 1.0, 0.0);
			aim(self, target.add(offset), target);
		});
	}

	private static void aim(LocalPlayer self, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		self.snapTo(eye.x, eye.y - self.getEyeHeight(), eye.z, yaw, pitch);
		self.setDeltaMovement(Vec3.ZERO);
	}

	private static @Nullable Player remote(Minecraft minecraft, int index) {
		return minecraft.level.players().stream().filter(player -> player.getGameProfile().name().equals(MATE + index)).findFirst().orElse(null);
	}

	private static @Nullable EntityRenderState remoteState(Minecraft minecraft, int index) {
		Player mate = remote(minecraft, index);
		return mate == null ? null : LevelRenderStates.create(minecraft, mate, 1.0F);
	}

	private static FlightMotion.@Nullable Pose remotePose(ClientGameTestContext context, int index) {
		return context.computeOnClient(minecraft -> {
			EntityRenderState state = remoteState(minecraft, index);
			return state == null ? null : state.getData(JetpackPose.KEY);
		});
	}

	// --- Apesanteur ----------------------------------------------------------------------------------------

	private static void weightless(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("gamemode survival @a");
		context.waitTicks(3);
		FreeOrientationScenario.setUp(context, server, () -> world.getConnection().waitForChunksRender());
		server.runCommand("clear @a");
		context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 12);
		context.waitTicks(3);
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(20);
		weightlessPose(context, "stationnaire");
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(20);
		weightlessPose(context, "avant");
		context.getInput().releaseKey(options -> options.keyUp);
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
	}

	private static void weightlessPose(ClientGameTestContext context, String moment) {
		expect(context.computeOnClient(minecraft -> FreeOrientation.isFree()), "vol libre perdu");
		expect(context.computeOnClient(minecraft -> LevelRenderStates.create(minecraft, minecraft.player, 1.0F).getData(BodyRendering.BODY)) != null,
			"orientation libre non rendue");
		FlightMotion.Pose pose = shoot(context, "apesanteur", moment);
		expect(pose.body() == 0.0F, "le corps penche en plus de l'orientation libre : " + pose);
		expect(pose.limbs() > 0.6F && pose.limbs() < 0.8F, "membres en apesanteur : " + pose);
	}

	// --- Casque repliable ------------------------------------------------------------------------------------

	private static void fold(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("gamemode spectator @a");
		mate(server, 0, STAGE, 180.0F, FOLDER, true);
		context.waitTicks(5);
		Vec3 head = STAGE.add(0.0, 1.62, 0.0);
		for (int step = 0; step <= 4; step++) {
			float open = step / 4.0F;
			context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = open);
			helmet(context, world, head, new Vec3(0.0, 0.1, -2.4), "anim_casque_face_" + step);
			helmet(context, world, head, new Vec3(-2.4, 0.1, -0.25), "anim_casque_profil_" + step);
			helmet(context, world, head, new Vec3(-1.6, 0.5, -1.7), "anim_casque_trois_quarts_" + step);
		}
		context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = 0.0F);
		helmet(context, world, head, new Vec3(1.3, 0.7, 2.0), "anim_casque_dos");
		// Yeux de la couleur de la visière, si elle en a une ; vue de nuit.
		server.runOnServer(s -> mates(s).getFirst().setAttached(ModAttachments.SUIT_LOOK, FOLDER.withVisor(new VisorLook(VisorLook.Type.TINTED, 0x30E0FF, 60))));
		server.runCommand("time set midnight");
		helmet(context, world, head, new Vec3(-0.8, 0.1, -2.2), "anim_casque_nuit");
		context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = 0.45F);
		helmet(context, world, head, new Vec3(-0.8, 0.1, -2.2), "anim_casque_nuit_repli");
		server.runCommand("time set noon");
		server.runOnServer(s -> {
			mates(s).getFirst().setAttached(ModAttachments.SUIT_LOOK, FOLDER);
			mates(s).getFirst().setGlowingTag(true);
		});
		helmet(context, world, head, new Vec3(-1.6, 0.5, -1.7), "anim_casque_contour_repli");
		context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = 0.0F);
		helmet(context, world, head, new Vec3(-1.6, 0.5, -1.7), "anim_casque_contour");
		server.runOnServer(s -> mates(s).getFirst().setGlowingTag(false));
		helmet(context, world, STAGE.add(0.0, 1.0, 0.0), new Vec3(-20.0, 0.5, -45.0), "anim_casque_loin", 6);

		context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = Float.NaN);
		timing(context, server);
		cockpit(context, server, world);
		server.runOnServer(SuitAnimationClientGameTest::removeMates);
		context.waitTicks(3);
	}

	/** Le casque met 1,3 s à se replier comme à se former, et le dit par ses deux sons. */
	private static void timing(ClientGameTestContext context, TestServerContext server) {
		List<Identifier> heard = new CopyOnWriteArrayList<>();
		SoundEventListener listener = (sound, event, range) -> heard.add(((SoundInstance) sound).getIdentifier());
		context.runOnClient(minecraft -> aim(minecraft.player, STAGE.add(0.0, 1.7, -2.4), STAGE.add(0.0, 1.6, 0.0)));
		context.runOnClient(minecraft -> minecraft.getSoundManager().addListener(listener));
		context.waitTicks(5);
		for (boolean closed : new boolean[] {false, true}) {
			heard.clear();
			server.runOnServer(s -> SuitService.runtime(mates(s).getFirst()).set(SuitState.HELMET_CLOSED, closed));
			long start = 0L;
			boolean between = false;
			float target = closed ? 0.0F : 1.0F;
			for (int tick = 0; tick < 400; tick++) {
				context.waitTick();
				float open = context.computeOnClient(minecraft -> remoteState(minecraft, 0).getData(SuitRender.KEY).visorOpen());
				if (open != 1.0F - target && start == 0L) {
					start = System.nanoTime();
				}
				between |= open > 0.2F && open < 0.8F;
				if (open == target) {
					break;
				}
			}
			double seconds = (System.nanoTime() - start) / 1.0E9;
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[SuitAnimationTest] casque %s en %.2f s, sons %s", closed ? "formé" : "replié", seconds, heard));
			expect(start != 0L && between, "le casque n'a pas bougé peu à peu");
			expect(seconds > 0.9 && seconds < 2.0, "durée du repli : " + seconds);
			Identifier expected = (closed ? ModSounds.HELMET_UNFOLD : ModSounds.HELMET_FOLD).location();
			expect(heard.contains(expected), "son " + expected + " non joué : " + heard);
			expect(!heard.contains(ModSounds.VISOR_OPEN.location()) && !heard.contains(ModSounds.VISOR_CLOSE.location()), "souffle de visière en trop : " + heard);
		}
		context.runOnClient(minecraft -> minecraft.getSoundManager().removeListener(listener));
	}

	/** Au poste de pilotage fermé, le casque se tasse et se replie sans traverser la coque. */
	private static void cockpit(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		CockpitGalleryClientGameTest.place(server, COCKPIT, ShapeOrientation.NORTH_UP, BuildStage.COMPLETE);
		server.runOnServer(s -> {
			ServerPlayer mate = mates(s).getFirst();
			mate.teleport(new TeleportTransition(s.overworld(), new Vec3(COCKPIT.getX() - 1.5, GROUND, COCKPIT.getZ() + 0.5), Vec3.ZERO, -90.0F, 0.0F,
				TeleportTransition.DO_NOTHING));
			CockpitGalleryClientGameTest.sit(s.overworld(), mate, COCKPIT);
		});
		Vec3 c = new Vec3(COCKPIT.getX() + 0.5, COCKPIT.getY() + 1.1, COCKPIT.getZ() + 0.5);
		for (int step = 0; step <= 2; step++) {
			float open = step / 2.0F;
			context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = open);
			helmet(context, world, c, new Vec3(-0.5, 0.75, -2.4), "anim_casque_cockpit_" + step, 34);
		}
		context.runOnClient(minecraft -> ClientSuitLooks.heldOpen = Float.NaN);
		server.runOnServer(s -> mates(s).getFirst().stopRiding());
		context.waitTicks(3);
	}

	private static void helmet(ClientGameTestContext context, TestSingleplayerContext world, Vec3 target, Vec3 offset, String name) {
		helmet(context, world, target, offset, name, 30);
	}

	private static void helmet(ClientGameTestContext context, TestSingleplayerContext world, Vec3 target, Vec3 offset, String name, int fov) {
		int before = context.computeOnClient(minecraft -> {
			int normal = minecraft.options.fov().get();
			minecraft.options.fov().set(Math.max(30, fov));
			aim(minecraft.player, target.add(offset), target);
			return normal;
		});
		context.waitTicks(6);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> aim(minecraft.player, target.add(offset), target));
		Shots.take(context, name);
		context.runOnClient(minecraft -> minecraft.options.fov().set(before));
		context.waitTick();
	}

	// --- Aides -----------------------------------------------------------------------------------------------

	/** Joueur fictif (côté serveur), dans le monde principal ; sans tenue si {@code look} est null. */
	private static void mate(TestServerContext server, int index, Vec3 at, float yaw, @Nullable SuitLook look, boolean helmetClosed) {
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(new UUID(8L, index), MATE + index), false);
			ServerPlayer mate = new ServerPlayer(s, level, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			s.getPlayerList().placeNewPlayer(connection, mate, cookie);
			mate.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
			// En survie : le jetpack ne porte pas un joueur en vol créatif.
			mate.setGameMode(GameType.SURVIVAL);
			mate.setInvulnerable(true);
			mate.teleport(new TeleportTransition(level, at, Vec3.ZERO, yaw, 0.0F, TeleportTransition.DO_NOTHING));
			mate.setYHeadRot(yaw);
			mate.setYBodyRot(yaw);
			SuitRuntime suit = SuitService.runtime(mate);
			suit.set(SuitState.HELMET_CLOSED, helmetClosed);
			suit.set(SuitState.JETPACK_ON, false);
			if (look != null) {
				mate.setAttached(ModAttachments.SUIT_LOOK, look);
			}
		});
	}

	private static List<ServerPlayer> mates(MinecraftServer server) {
		return server.getPlayerList().getPlayers().stream().filter(player -> player.getGameProfile().name().startsWith(MATE)).toList();
	}

	private static void removeMates(MinecraftServer server) {
		mates(server).forEach(server.getPlayerList()::remove);
	}

	private static ServerPlayer self(MinecraftServer server) {
		return server.getPlayerList().getPlayers().stream().filter(player -> !player.getGameProfile().name().startsWith(MATE)).findFirst().orElseThrow();
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
