package com.spacecraft.test;

import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Combinaison côté serveur (P5) avec un joueur fictif en survie : casque automatique, respiration et asphyxie, recycleur
 * sous l'eau, créatif, bascules par séquence, persistance et réapparition ; puis la comptabilité du jetpack (poussée
 * annoncée, plancher physique, apesanteur, panne sèche, dégâts de chute annulés juste après l'usage).
 *
 * <p>Le joueur fictif n'est jamais déplacé (sa connexion n'est pas tickée) : on le place à l'altitude voulue.
 */
public class SurvivalGameTests {
	private static final double BREATH = SuitSettings.breathPerTick;

	private static ServerPlayer player(GameTestHelper helper, double y) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos base = helper.absolutePos(new BlockPos(1, 1, 1));
		player.snapTo(base.getX() + 0.5, y, base.getZ() + 0.5, 0.0F, 0.0F);
		return player;
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	private static SuitRuntime suit(ServerPlayer player) {
		return SuitService.runtime(player);
	}

	/** La clé figure dans les traductions françaises et anglaises du mod. */
	private static boolean translated(String key) {
		for (String language : new String[] {"fr_fr", "en_us"}) {
			try (InputStream stream = SurvivalGameTests.class.getResourceAsStream("/assets/spacecraft/lang/" + language + ".json")) {
				if (stream == null || !new String(stream.readAllBytes(), StandardCharsets.UTF_8).contains("\"" + key + "\"")) {
					return false;
				}
			} catch (IOException e) {
				return false;
			}
		}
		return true;
	}

	private static boolean hasStatus(ServerPlayer player, byte flag) {
		return (suit(player).status() & flag) != 0;
	}

	// --- Respiration --------------------------------------------------------------------------------

	/** Dans un air irrespirable (y = 700), le casque se ferme au premier tick et l'oxygène baisse d'une respiration par tick. */
	@GameTest(maxTicks = 60)
	public void helmetClosesAndOxygenIsBreathedAtAltitude(GameTestHelper helper) {
		ServerPlayer player = player(helper, 700.0);
		double[] start = new double[1];
		helper.runAfterDelay(1, () -> {
			helper.assertTrue(suit(player).has(SuitState.HELMET_CLOSED), "casque fermé automatiquement");
			start[0] = suit(player).oxygen();
		});
		helper.runAfterDelay(41, () -> {
			try {
				double drop = start[0] - suit(player).oxygen();
				helper.assertTrue(Math.abs(drop - 40 * BREATH) < 1.0e-6, String.format(Locale.ROOT, "O2 consommé en 40 ticks : %.6f", drop));
				helper.assertTrue(!hasStatus(player, SuitState.BREATHABLE), "air irrespirable signalé");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Sans oxygène, casque fermé, à y = 700 : asphyxie, 2 PV toutes les 20 ticks, mort en 200 ± 20 ticks, message traduit. */
	@GameTest(maxTicks = 300)
	public void asphyxiationKillsInAboutTenSeconds(GameTestHelper helper) {
		ServerPlayer player = player(helper, 700.0);
		suit(player).setOxygen(0.0);
		suit(player).set(SuitState.HELMET_CLOSED, true);
		float health = player.getHealth();
		int[] ticks = {0};
		int[] diedAt = {-1};
		Component[] deathMessage = new Component[1];
		helper.onEachTick(() -> {
			ticks[0]++;
			if (diedAt[0] < 0 && player.isDeadOrDying()) {
				diedAt[0] = ticks[0];
				deathMessage[0] = player.getLastDamageSource() != null ? player.getLastDamageSource().getLocalizedDeathMessage(player) : null;
			}
			if (ticks[0] == 21) {
				helper.assertTrue(Math.abs(health - player.getHealth() - SuitSettings.asphyxiaDamage) < 1.0e-4,
					"2 PV au bout de 20 ticks : " + player.getHealth());
				helper.assertTrue(player.getLastDamageSource() != null && player.getLastDamageSource().is(ModDamageTypes.ASPHYXIATION),
					"dégâts d'asphyxie");
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(diedAt[0] > 0, "le joueur doit mourir d'asphyxie");
			try {
				helper.assertTrue(Math.abs(diedAt[0] - 200) <= 20, "mort après " + diedAt[0] + " ticks");
				Component message = deathMessage[0];
				helper.assertTrue(message != null, "message de mort");
				helper.assertTrue(message.getContents() instanceof TranslatableContents translatable
					&& translatable.getKey().startsWith("death.attack.spacecraft.asphyxiation"), "message de mort : " + message);
				helper.assertTrue(translated("death.attack.spacecraft.asphyxiation"), "message de mort traduit");
			} finally {
				remove(helper, player);
			}
		});
	}

	/** Sans oxygène, casque fermé, dans un air respirable : le casque s'ouvre et rien ne blesse. */
	@GameTest(maxTicks = 60)
	public void emptyHelmetOpensInBreathableAir(GameTestHelper helper) {
		ServerPlayer player = player(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY());
		suit(player).setOxygen(0.0);
		suit(player).set(SuitState.HELMET_CLOSED, true);
		float health = player.getHealth();
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertTrue(!suit(player).has(SuitState.HELMET_CLOSED), "casque rouvert");
				helper.assertTrue(player.getHealth() == health, "aucun dégât : " + player.getHealth());
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Casque fermé sous l'eau : la réserve d'air vanilla reste pleine 400 ticks (le tick de base vanilla, appelé ici à la
	 * main car le joueur fictif n'est pas simulé, la fait baisser, le recycleur la remplit) et l'oxygène est consommé.
	 */
	@GameTest(maxTicks = 460)
	public void recyclerKeepsAirUnderwater(GameTestHelper helper) {
		BlockPos feet = new BlockPos(2, 1, 2);
		helper.setBlock(feet, Blocks.WATER);
		helper.setBlock(feet.above(), Blocks.WATER);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos absolute = helper.absolutePos(feet);
		player.snapTo(absolute.getX() + 0.5, absolute.getY(), absolute.getZ() + 0.5, 0.0F, 0.0F);
		suit(player).set(SuitState.HELMET_CLOSED, true);
		double start = suit(player).oxygen();
		int[] ticks = {0};
		helper.onEachTick(() -> {
			if (ticks[0]++ > 400 || player.isRemoved()) {
				return;
			}
			if (ticks[0] > 2) {
				helper.assertTrue(player.getAirSupply() >= player.getMaxAirSupply() - 1, "air vanilla : " + player.getAirSupply());
			}
			player.baseTick();
		});
		helper.runAfterDelay(405, () -> {
			try {
				helper.assertTrue(player.isEyeInFluid(FluidTags.WATER), "l'œil est sous l'eau");
				helper.assertTrue(start - suit(player).oxygen() > 300 * BREATH, "le recycleur consomme l'oxygène de la combinaison");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Créatif : aucune consommation ni aucun dégât dans le vide (le casque se ferme quand même). */
	@GameTest(maxTicks = 60)
	public void creativePlayersDoNotConsume(GameTestHelper helper) {
		ServerPlayer player = player(helper, 700.0);
		player.setGameMode(GameType.CREATIVE);
		suit(player).set(SuitState.HELMET_CLOSED, false);
		float health = player.getHealth();
		helper.runAfterDelay(45, () -> {
			try {
				helper.assertValueEqual(suit(player).oxygen(), SuitSettings.oxygenCapacity, "oxygène intact");
				helper.assertTrue(player.getHealth() == health, "aucune asphyxie en créatif");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Un paquet de bascule rejoué deux fois avec la même séquence n'est appliqué qu'une fois ; la séquence est acquittée. */
	@GameTest(maxTicks = 40)
	public void togglePayloadAppliesOncePerSequence(GameTestHelper helper) {
		ServerPlayer player = player(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY());
		SuitControlPayload toggle = new SuitControlPayload(1, SuitState.JETPACK_ON, (byte) 0, (byte) 0);
		SuitService.onControl(player, toggle);
		SuitService.onControl(player, toggle);
		helper.assertTrue(suit(player).has(SuitState.JETPACK_ON), "jetpack allumé une seule fois");
		helper.runAfterDelay(2, () -> {
			try {
				SuitState snapshot = player.getAttached(ModAttachments.SUIT);
				helper.assertTrue(snapshot != null && snapshot.ackSeq() == 1 && snapshot.has(SuitState.JETPACK_ON),
					"instantané : séquence 1 acquittée, jetpack allumé : " + snapshot);
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * La combinaison est persistante (sauvegarde puis relecture du joueur) ; à la réapparition après une mort (Fabric copie
	 * les attachements dans {@code AFTER_RESPAWN}), elle n'est pas copiée : combinaison pleine. Le lien de réapparition,
	 * lui, est copié à la mort.
	 */
	@GameTest(maxTicks = 40)
	public void suitPersistsButIsNotCopiedOnDeath(GameTestHelper helper) {
		ServerPlayer player = player(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY());
		suit(player).setOxygen(42.0);
		suit(player).set(SuitState.HELMET_CLOSED, true);
		SuitService.syncNow(player);
		ServerPlayer copy = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer respawned = ShipAttachGameTests.survivalPlayer(helper);
		try {
			TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
			player.saveWithoutId(output);
			CompoundTag tag = output.buildResult();
			copy.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), tag));
			SuitState loaded = copy.getAttached(ModAttachments.SUIT);
			helper.assertTrue(loaded != null && Math.abs(loaded.oxygen() - 42.0F) < 1.0e-4 && loaded.has(SuitState.HELMET_CLOSED),
				"combinaison relue : " + loaded);

			ServerPlayerEvents.AFTER_RESPAWN.invoker().afterRespawn(player, respawned, false);
			helper.assertTrue(!respawned.hasAttached(ModAttachments.SUIT), "combinaison non copiée à la mort");
			helper.assertTrue(!ModAttachments.SUIT.copyOnDeath() && ModAttachments.RESPAWN_LINK.copyOnDeath(),
				"seul le lien de réapparition est copié à la mort");
			helper.assertValueEqual(SuitService.runtime(respawned).oxygen(), SuitSettings.oxygenCapacity, "réapparition avec une combinaison pleine");
		} finally {
			remove(helper, player);
			remove(helper, copy);
			remove(helper, respawned);
		}
		helper.succeed();
	}

	// --- Jetpack (comptabilité serveur) -------------------------------------------------------------

	private static ServerPlayer jetpackPlayer(GameTestHelper helper, double y, boolean onGround) {
		ServerPlayer player = player(helper, y);
		suit(player).set(SuitState.JETPACK_ON, true);
		if (onGround) {
			// Un vrai appui sous les pieds : le serveur établit lui-même si le joueur est porté.
			helper.setBlock(new BlockPos(1, 0, 1), Blocks.STONE);
		}
		player.setOnGround(onGround);
		return player;
	}

	/** Poussée annoncée à 1,0 pendant 100 ticks, au sol : 4,0 L d'H2 et 100/12 000 d'énergie. */
	@GameTest(maxTicks = 140)
	public void announcedThrottleBurnsHydrogenAndEnergy(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY(), true);
		int[] ticks = {0};
		helper.onEachTick(() -> {
			if (ticks[0]++ < 100) {
				SuitService.onControl(player, new SuitControlPayload(0, (byte) 0, SuitControlPayload.encodeThrottle(1.0F), SuitControlPayload.ENGAGED));
			}
		});
		helper.runAfterDelay(110, () -> {
			try {
				double hydrogen = SuitSettings.hydrogenCapacity - suit(player).hydrogen();
				double energy = 1.0 - suit(player).energy();
				// Le dernier paquet vaut encore quelques ticks (validité de 5 ticks).
				helper.assertTrue(hydrogen >= 4.0 - 0.01 && hydrogen <= 4.0 + 6 * 0.04, String.format(Locale.ROOT, "H2 brûlé : %.4f L", hydrogen));
				helper.assertTrue(energy >= 100.0 / 12_000.0 - 1.0e-6, String.format(Locale.ROOT, "énergie : %.6f", energy));
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** En l'air dans l'overworld, sans poussée annoncée : le plancher de maintien (0,0267 L/tick) est facturé. */
	@GameTest(maxTicks = 60)
	public void airborneJetpackPaysTheHoverFloor(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY() + 5.0, false);
		double[] start = new double[1];
		helper.runAfterDelay(1, () -> start[0] = suit(player).hydrogen());
		helper.runAfterDelay(31, () -> {
			try {
				double burnt = start[0] - suit(player).hydrogen();
				double floor = 0.08 / SuitSettings.jetpackAcceleration * SuitSettings.jetpackHydrogenPerTick;
				helper.assertTrue(Math.abs(burnt - 30 * floor) < 1.0e-6, String.format(Locale.ROOT, "plancher : %.6f L en 30 ticks", burnt));
				helper.assertTrue(SuitService.jetpackEngagedRecently(player, 1), "le jetpack porte le joueur");
				helper.assertTrue(player.fallDistance == 0.0, "chute remise à zéro");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Client qui s'annonce « au sol » en plein vol (paquet de position vanilla, chaque tick), sans poussée : vanilla accepte
	 * le drapeau, mais le serveur constate qu'aucun bloc ne le porte et facture le plancher de maintien ; pas de vol
	 * stationnaire gratuit.
	 */
	@GameTest(maxTicks = 60)
	public void groundClaimInTheAirStillPaysTheFloor(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY() + 5.0, false);
		double[] start = new double[1];
		helper.onEachTick(() -> {
			if (!player.hasDisconnected()) {
				player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(player.position(), true, false));
			}
		});
		helper.runAfterDelay(1, () -> start[0] = suit(player).hydrogen());
		helper.runAfterDelay(31, () -> {
			try {
				helper.assertTrue(player.onGround(), "le drapeau « au sol » du client est bien reçu");
				double burnt = start[0] - suit(player).hydrogen();
				double floor = 0.08 / SuitSettings.jetpackAcceleration * SuitSettings.jetpackHydrogenPerTick;
				helper.assertTrue(Math.abs(burnt - 30 * floor) < 1.0e-6, String.format(Locale.ROOT, "plancher malgré « au sol » : %.6f L", burnt));
				helper.assertTrue(SuitService.jetpackEngagedRecently(player, 1), "le jetpack porte le joueur");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Sur un vrai appui, sans poussée annoncée : rien n'est brûlé (le plancher ne s'applique qu'en l'air). */
	@GameTest(maxTicks = 40)
	public void supportedJetpackPaysNothing(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY(), true);
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertValueEqual(suit(player).hydrogen(), SuitSettings.hydrogenCapacity, "hydrogène brûlé au sol");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * À bord : un joueur attaché dont l'attache se dit « au sol » à 2,5 blocs au-dessus du pont (client mensonger) paie le
	 * plancher ; reposé sur le pont, plus rien.
	 */
	@GameTest(environment = "spacecraft-test:ship_gravity_off", maxTicks = 80)
	public void attachedGroundClaimInTheAirStillPaysTheFloor(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 5, new BlockPos(1, 2, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		for (int y = 3; y <= 5; y++) {
			ship.setBlockState(ShipInteractGameTests.local(helper, ship, new BlockPos(1, y, 2)), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 deck = Vec3.atBottomCenterOf(ShipInteractGameTests.local(helper, ship, new BlockPos(3, 2, 3)));
		ShipInteractGameTests.attach(helper, ship, player, deck, 0.0F, 0.0F);
		suit(player).set(SuitState.JETPACK_ON, true);
		double[] start = new double[1];
		helper.runAfterDelay(1, () -> {
			ShipAttachment attachment = ShipAttachable.of(player);
			attachment.feet = deck.add(0.0, 2.5, 0.0);
			attachment.onGround = true;
			start[0] = suit(player).hydrogen();
		});
		helper.runAfterDelay(21, () -> {
			double burnt = start[0] - suit(player).hydrogen();
			double floor = 0.08 / SuitSettings.jetpackAcceleration * SuitSettings.jetpackHydrogenPerTick;
			helper.assertTrue(Math.abs(burnt - 20 * floor) < 1.0e-6, String.format(Locale.ROOT, "plancher à bord : %.6f L", burnt));
			ShipAttachment attachment = ShipAttachable.of(player);
			helper.assertTrue(attachment != null, "joueur détaché");
			attachment.feet = deck;
			start[0] = suit(player).hydrogen();
		});
		helper.runAfterDelay(41, () -> {
			try {
				helper.assertValueEqual(suit(player).hydrogen(), start[0], "hydrogène brûlé sur le pont");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** En apesanteur (orbite de l'overworld), le plancher est nul. */
	@GameTest(maxTicks = 40)
	public void weightlessJetpackHasNoFloor(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, 1300.0, false);
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertValueEqual(suit(player).hydrogen(), SuitSettings.hydrogenCapacity, "aucun hydrogène brûlé en apesanteur");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** À court d'hydrogène : panne signalée, plus aucune remise à zéro de l'anticheat. */
	@GameTest(maxTicks = 40)
	public void starvedJetpackStopsResettingTheAnticheat(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY() + 5.0, false);
		suit(player).setHydrogen(0.05);
		int[] resets = new int[1];
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(hasStatus(player, SuitState.JET_STARVED), "panne sèche signalée");
			resets[0] = suit(player).flyingResets;
		});
		helper.runAfterDelay(25, () -> {
			try {
				helper.assertValueEqual(suit(player).flyingResets, resets[0], "plus aucune remise à zéro");
				helper.assertValueEqual(suit(player).hydrogen(), 0.0, "réservoir vide");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Dégâts de chute vanilla annulés dans les 2 ticks qui suivent l'usage du jetpack ; jetpack coupé en l'air, le joueur
	 * redevient un joueur ordinaire (COLLISION_DAMAGE.md §8.2) : la chute vanilla s'applique ensuite, même en l'air.
	 */
	@GameTest(maxTicks = 40)
	public void fallDamageIsCancelledRightAfterJetpackUse(GameTestHelper helper) {
		ServerPlayer player = jetpackPlayer(helper, helper.absolutePos(new BlockPos(1, 1, 1)).getY() + 5.0, false);
		helper.runAfterDelay(3, () -> {
			float health = player.getHealth();
			player.hurtServer(helper.getLevel(), player.damageSources().fall(), 6.0F);
			helper.assertTrue(player.getHealth() == health, "chute annulée juste après le jetpack");
			suit(player).set(SuitState.JETPACK_ON, false);
		});
		helper.runAfterDelay(8, () -> {
			try {
				float health = player.getHealth();
				player.hurtServer(helper.getLevel(), player.damageSources().fall(), 6.0F);
				helper.assertTrue(player.getHealth() < health, "chute appliquée une fois le jetpack éteint");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}
}
