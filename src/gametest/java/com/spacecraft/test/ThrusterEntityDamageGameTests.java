package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.test.ThrusterDamageGameTests.Layout;
import com.spacecraft.test.ThrusterDamageGameTests.Rig;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Dégâts des flammes aux entités (THRUSTER_DAMAGE_DESIGN §3.4, critères 8 à 12, 15 et variante entités de D19 de §8.2), sur les
 * bancs de {@link ThrusterDamageGameTests} : vaisseau plaqué au mur de barrières par sa poussée, flamme au sud. Les entités sont
 * placées sur l'axe de la bouche 0, leur face nord (côté bouche) à une distance {@code d} donnée du fond de bouche : le contact est
 * alors {@code d}, la chaleur {@code h(D', d − s0)} (distances depuis la face avant, relecture des lots B). Attentes calculées par
 * les oracles de {@link ThrusterDamageGameTests} ({@code expectedDanger}, {@code expectedHeat}) et des valeurs relevées à la main,
 * jamais par les formules de production.
 *
 * <p>Écarts de montage avec §8.2, à cause de la géométrie réelle :
 * <ul>
 *   <li>chaleur 1 : seulement à la face avant d'une zone de 4 blocs (gros hydrogène à pleine poussée, D19) ; le joueur du critère 9
 *       est donc devant un gros hydrogène, à 0,2 bloc de la face ({@code h = 0,9625}), le husk du critère 8 devant un petit
 *       ({@code h = 0,764}) : perte en 20 ticks {@code 8 × h ± 1} ;</li>
 *   <li>un husk (zombie du désert, NoAI, sans gravité) plutôt qu'un zombie : il ne brûle pas au soleil, qui fausserait la
 *       mesure ;</li>
 *   <li>présentoir, mouton et autres entités passives dans le lot {@code thruster_damage_passive} : le serveur de test se déclare
 *       dédié, où les armes (et donc les flammes) épargnent les entités passives sauf règle {@code damage_passive_entities}.</li>
 * </ul>
 * Les joueurs fictifs ne sont pas tickés par le serveur (canal factice) : {@code doTick} est appelé ici chaque tick, sans quoi leur
 * délai d'invulnérabilité ne retomberait jamais.
 */
public class ThrusterEntityDamageGameTests {
	static final String DAMAGE = ThrusterDamageGameTests.DAMAGE;
	static final String PASSIVE = "spacecraft-test:thruster_damage_passive";
	static final String VACUUM = ThrusterDamageGameTests.DAMAGE_VACUUM;
	static final String PVP_OFF = "spacecraft-test:thruster_damage_pvp_off";
	/** Comme {@link #PASSIVE}, règle {@code spacecraft:claims_protect_terrain} vraie (D1, audit du 2026-12-05). */
	static final String PASSIVE_CLAIMS = "spacecraft-test:thruster_damage_claims";
	/** Recul de la face nord d'une entité devant la face avant de la tuyère (bloc) : pas de contact avec le vaisseau. */
	static final double GAP = 0.2;
	/** Ticks de la fenêtre de mesure de la perte de PV (critère 8). */
	static final int WINDOW = 20;

	/** « Mod de protection » de test : positions monde dont la casse est refusée (critère 11). */
	static final Set<BlockPos> DENIED = ConcurrentHashMap.newKeySet();
	/** Morts relevées au moment du coup fatal : clé du message de mort et UUID du joueur crédité, par victime. */
	private static final Map<UUID, Death> DEATHS = new ConcurrentHashMap<>();

	record Death(String key, @org.jspecify.annotations.Nullable UUID credit, long tick) {
	}

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED.contains(pos));
		ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
			String key = source.getLocalizedDeathMessage(entity).getContents() instanceof TranslatableContents contents ? contents.getKey() : "";
			LivingEntity credit = entity.getKillCredit();
			DEATHS.put(entity.getUUID(), new Death(key, credit == null ? null : credit.getUUID(), entity.level().getGameTime()));
			return true;
		});
	}

	// --- Aides --------------------------------------------------------------------------------------------------------------

	/**
	 * Place {@code entity} sur l'axe de la bouche 0 du banc (centre de sa boîte sur l'axe), sa face nord à {@code d} du fond de
	 * bouche, sans gravité ni vitesse.
	 */
	static <E extends Entity> E onAxis(Rig rig, E entity, double d) {
		ThrusterAnchors.Mouth mouth = rig.layout.mouth();
		Vec3 relative = new Vec3(rig.origin.getX() + mouth.x(), rig.origin.getY() + mouth.y() - entity.getBbHeight() / 2.0,
			rig.origin.getZ() + mouth.z() + d + entity.getBbWidth() / 2.0);
		Vec3 at = rig.helper.absoluteVec(relative);
		entity.setNoGravity(true);
		entity.setDeltaMovement(Vec3.ZERO);
		entity.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		return entity;
	}

	/** Husk (NoAI, sans gravité, gardé) sur l'axe du banc, face nord à {@code d}. */
	static Husk husk(Rig rig, double d) {
		Husk husk = rig.helper.spawnWithNoFreeWill(EntityTypes.HUSK, new Vec3(0.5, 1.0, 0.5));
		husk.setPersistenceRequired();
		return onAxis(rig, husk, d);
	}

	/** Joueur fictif connecté dans le mode {@code mode}, sur l'axe du banc, face nord à {@code d}, sans régénération par la faim. */
	static ServerPlayer player(Rig rig, GameType mode, double d, String name) {
		ServerPlayer player = ConstructionTests.player(rig.helper, mode, new BlockPos(0, 1, 7), name + "-" + UUID.randomUUID().toString().substring(0, 6));
		// Moins de 18 points de faim : ni régénération naturelle ni famine pendant le test.
		player.getFoodData().setFoodLevel(17);
		player.getFoodData().setSaturation(0.0F);
		return onAxis(rig, player, d);
	}

	/** Distance d'une entité placée devant la face avant, avec {@link #GAP}. */
	static double nearFront(Rig rig) {
		return rig.layout.start + GAP;
	}

	/** Chaleur attendue (oracle de la conception) à la distance {@code d} du fond de bouche, à la poussée de ce tick. */
	static double heat(Rig rig, double d) {
		return ThrusterDamageGameTests.expectedHeat(rig.danger(), d - rig.layout.start);
	}

	static String health(LivingEntity entity) {
		return String.format(Locale.ROOT, "%.2f/%.1f", entity.getHealth(), entity.getMaxHealth());
	}

	/**
	 * Suivi d'une entité vivante : PV au premier coup et {@link #WINDOW} ticks plus tard (perte sur deux impulsions entières), tick
	 * du premier coup et de la mort.
	 */
	static final class Watch {
		final LivingEntity entity;
		final float max;
		long firstHit = -1L;
		float atFirstHit = Float.NaN;
		float afterWindow = Float.NaN;
		long death = -1L;

		Watch(LivingEntity entity) {
			this.entity = entity;
			this.max = entity.getHealth();
		}

		void tick(long now) {
			if (firstHit < 0L && entity.getHealth() < max) {
				firstHit = now;
				atFirstHit = entity.getHealth();
			}
			if (firstHit >= 0L && now == firstHit + WINDOW) {
				afterWindow = entity.getHealth();
			}
			if (death < 0L && (entity.isDeadOrDying() || entity.isRemoved())) {
				death = now;
			}
		}

		/** PV perdus entre le premier coup et {@link #WINDOW} ticks plus tard (NaN si la fenêtre n'est pas close). */
		float windowLoss() {
			return atFirstHit - afterWindow;
		}

		boolean untouched() {
			return firstHit < 0L && entity.getHealth() >= max;
		}
	}

	// --- Critère 8 : husk -----------------------------------------------------------------------------------------------------

	/**
	 * Critère 8 : trois husks devant trois petits hydrogènes à fond, à 0,2 bloc de la face avant : sans armure, perte en 20 ticks
	 * {@code 8 × h ± 1} (deux impulsions de {@code 4 × h}) ; sous Résistance au feu, aucune ; en armure de diamant complète, au plus
	 * 30 % de la perte sans armure.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 140)
	public void huskBurnsAtEightTimesHeatPerSecond(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig[] rigs = {ThrusterDamageGameTests.rig(helper, layout, 0, 2), ThrusterDamageGameTests.rig(helper, layout, 3, 2),
			ThrusterDamageGameTests.rig(helper, layout, 6, 2)};
		double d = nearFront(rigs[0]);
		Husk bare = husk(rigs[0], d);
		Husk resistant = husk(rigs[1], d);
		resistant.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 20 * 60));
		Husk armored = husk(rigs[2], d);
		armored.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
		armored.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
		armored.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
		armored.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
		Watch[] watches = {new Watch(bare), new Watch(resistant), new Watch(armored)};
		double[] expected = {Double.NaN};
		double[] intensity = {Double.NaN};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			for (Rig rig : rigs) {
				rig.tick();
			}
			for (Watch watch : watches) {
				watch.tick(now);
			}
			if (Double.isNaN(expected[0]) && rigs[0].burning()) {
				expected[0] = 8.0 * heat(rigs[0], d) * WINDOW / 20.0;
				intensity[0] = rigs[0].intensity();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(!Float.isNaN(watches[0].afterWindow) && !Float.isNaN(watches[2].afterWindow),
				"fenêtres de mesure closes : husk nu " + health(bare) + ", en diamant " + health(armored) + " ; " + rigs[0].describe()))
			.thenExecute(() -> {
				try {
					float loss = watches[0].windowLoss();
					float armoredLoss = watches[2].windowLoss();
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] husk à d = %.3f : %.2f PV en %d ticks (prévu %.2f, h = %.3f) ; "
						+ "en diamant %.2f (%.0f %%) ; Résistance au feu %s", d, loss, WINDOW, expected[0], heat(rigs[0], d), armoredLoss,
						100.0 * armoredLoss / loss, health(resistant)));
					if (Math.abs(intensity[0] - 1.0) < 1.0e-6) {
						// Petit hydrogène à fond : D' = 2,94375, h(0,2) = 0,764453125 (relevé à la main).
						helper.assertTrue(Math.abs(expected[0] - 8.0 * 0.764453125) < 1.0e-9, "oracle à pleine poussée : " + expected[0]);
					}
					helper.assertTrue(Math.abs(loss - expected[0]) <= 1.0, "perte du husk nu en " + WINDOW + " ticks : " + loss + " PV, prévu "
						+ String.format(Locale.ROOT, "%.2f", expected[0]) + " ± 1");
					helper.assertTrue(watches[1].untouched(), "husk sous Résistance au feu intact : " + health(resistant));
					helper.assertTrue(armoredLoss <= 0.3F * loss, "husk en diamant : " + armoredLoss + " PV, plus de 30 % de " + loss);
					helper.assertTrue(armoredLoss > 0.0F, "husk en diamant tout de même touché");
				} finally {
					for (Rig rig : rigs) {
						rig.discard();
					}
					bare.discard();
					resistant.discard();
					armored.discard();
				}
			})
			.thenSucceed();
	}

	// --- Critère 9 : joueurs ----------------------------------------------------------------------------------------------------

	/**
	 * Critère 9 et D6 (PvP actif), distances depuis la face avant (relecture des lots B) : devant un gros hydrogène piloté à pleine
	 * poussée (zone de 4 blocs au-delà de la face, chaleur 1 à la sortie), un joueur en survie sans armure, sa face nord à 0,2 bloc de
	 * la face avant ({@code h = 0,9625}), perd 7,7 PV sur deux impulsions entières et meurt entre 2,0 et 3,0 s après son premier coup
	 * (environ 2,5 s), message {@code death.attack.spacecraft.thruster_flame.player} crédité au pilote ; un joueur en créatif dans la même
	 * flamme, un bloc plus loin, n'a aucun dégât. Zone large (16 × 16).
	 */
	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 200)
	public void playerDiesCreditedToThePilotAndCreativeIsSpared(GameTestHelper helper) {
		helper.assertTrue(helper.getLevel().isPvpAllowed(), "PvP actif dans le lot thruster_damage");
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		Rig piloted = ThrusterDamageGameTests.rig(helper, layout, 2, 2);
		// Pilote distinct du propriétaire du banc (crédit au pilote, pas au propriétaire) : un opérateur, seul admis au poste d'autrui
		// depuis le 2026-12-05 (postes réservés à l'équipage, docs/OWNERSHIP.md §2.6).
		ServerPlayer pilot = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(12, 1, 2), "flame-pilot-" + UUID.randomUUID().toString()
			.substring(0, 6), true);
		helper.assertTrue(piloted.ship.trySeat(pilot, layout.seat) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		double d = nearFront(piloted);
		ServerPlayer victim = player(piloted, GameType.SURVIVAL, d, "flame-victim");
		ServerPlayer creative = player(piloted, GameType.CREATIVE, d + 1.0, "flame-creative");
		List<ServerPlayer> players = List.of(pilot, victim, creative);
		Watch watch = new Watch(victim);
		Watch spared = new Watch(creative);
		double[] intensity = {Double.NaN};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			if (piloted.tick() && Double.isNaN(intensity[0])) {
				intensity[0] = piloted.intensity();
			}
			for (ServerPlayer player : List.of(victim, creative)) {
				if (!player.isRemoved() && player.isAlive()) {
					player.doTick();
				}
			}
			watch.tick(now);
			spared.tick(now);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(watch.death >= 0L, "joueur en survie mort : " + health(victim) + " ; " + piloted.describe()))
			.thenExecute(() -> {
				try {
					double seconds = (watch.death - watch.firstHit) / 20.0;
					Death death = DEATHS.get(victim.getUUID());
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] joueur à %.2f de la face d'un gros hydrogène (I = %.3f) : %.2f PV en "
						+ "%d ticks, mort %.2f s après le premier coup ; message %s, crédit %s (pilote %s) ; créatif %s", d - layout.start, intensity[0],
						watch.windowLoss(), WINDOW, seconds, death == null ? "?" : death.key(), death == null ? "?" : death.credit(), pilot.getUUID(),
						health(creative)));
					helper.assertTrue(Math.abs(intensity[0] - 1.0) < 1.0e-6, "pleine poussée : I = " + intensity[0]);
					helper.assertTrue(Math.abs(layout.start - 0.84375) < 1.0e-9, "face avant du gros hydrogène : s0 = " + layout.start);
					// 8 PV/s × 0,9625 × 1 s (deux impulsions de 10 ticks).
					helper.assertTrue(Math.abs(watch.windowLoss() - 7.7F) <= 0.5F, "perte en " + WINDOW + " ticks : " + watch.windowLoss()
						+ " PV, attendu 7,7 ± 0,5 (h = 0,9625)");
					helper.assertTrue(seconds >= 2.0 && seconds <= 3.0, "mort " + seconds + " s après le premier coup, attendue entre 2,0 et 3,0");
					helper.assertTrue(death != null, "mort relevée par ALLOW_DEATH");
					helper.assertValueEqual(death.key(), "death.attack.spacecraft.thruster_flame.player", "clé du message de mort");
					helper.assertValueEqual(death.credit(), pilot.getUUID(), "mort créditée au pilote");
					helper.assertTrue(spared.untouched(), "joueur en créatif intact : " + health(creative));
					helper.assertTrue(pilot.isAlive() && pilot.getHealth() >= pilot.getMaxHealth(), "pilote assis intact : " + health(pilot));
				} finally {
					piloted.discard();
					for (ServerPlayer player : players) {
						DEATHS.remove(player.getUUID());
						ConstructionTests.remove(helper, player);
					}
				}
			})
			.thenSucceed();
	}

	// --- Critère 10 : présentoir, objets au sol, boîte de Shulker ------------------------------------------------------------------

	/**
	 * Critère 10 (révisé, relecture des lots B) : un présentoir devant un petit hydrogène est détruit entre 2 et 3 s après son premier
	 * coup (4 par impulsion, {@code burns_armor_stands}, sans s'allumer : cinq impulsions, 40 ticks) ; devant un second banc, un objet
	 * au sol (pierre taillée) reste intact dans la flamme (D2 : les flammes ne détruisent plus les objets au sol) ; devant un troisième,
	 * une boîte de Shulker pleine, détruite par la flamme, tombe en objet avec son contenu (sans butin pour le reste, D3), et cet objet
	 * n'est pas brûlé. Compté depuis le premier coup, comme la mort du joueur : le service peut voir la flamme un tick avant le banc.
	 */
	@GameTest(environment = PASSIVE, maxTicks = 360)
	public void armorStandBurnsGroundItemsAndShulkerContentsSurvive(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig standRig = ThrusterDamageGameTests.rig(helper, layout, 0, 2);
		Rig itemRig = ThrusterDamageGameTests.rig(helper, layout, 3, 2);
		Rig shulkerRig = ThrusterDamageGameTests.rig(helper, layout, 6, 2);
		Rig[] rigs = {standRig, itemRig, shulkerRig};
		ArmorStand stand = onAxis(standRig, helper.spawn(EntityTypes.ARMOR_STAND, new Vec3(0.5, 1.0, 0.5)), nearFront(standRig));
		ItemEntity cobble = onAxis(itemRig, helper.spawnItem(Items.COBBLESTONE, new Vec3(3.5, 1.0, 6.5)), nearFront(itemRig));
		cobble.setPickUpDelay(Integer.MAX_VALUE);
		cobble.setUnlimitedLifetime();
		BlockPos shulker = shulkerRig.world(layout.ahead(1));
		helper.setBlock(shulker, Blocks.SHULKER_BOX);
		helper.getBlockEntity(shulker, ShulkerBoxBlockEntity.class).setItem(0, new ItemStack(Items.DIAMOND, 7));
		long[] standGone = {-1L};
		long[] shulkerGone = {-1L};
		long[] shulkerLit = {-1L};
		boolean[] lit = {false};
		int[] cobbleInFlame = {0};
		Watch standWatch = new Watch(stand);
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			for (Rig rig : rigs) {
				rig.tick();
			}
			standWatch.tick(now);
			lit[0] |= stand.isOnFire();
			if (standGone[0] < 0L && (stand.isRemoved() || !stand.isAlive())) {
				standGone[0] = now;
			}
			if (shulkerLit[0] < 0L && shulkerRig.burning()) {
				shulkerLit[0] = now;
			}
			if (!cobble.isRemoved() && itemRig.burning()) {
				cobbleInFlame[0]++;
			}
			if (shulkerGone[0] < 0L && !helper.getBlockState(shulker).is(Blocks.SHULKER_BOX)) {
				shulkerGone[0] = now;
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(standGone[0] >= 0L && shulkerGone[0] >= 0L, "présentoir " + health(stand) + ", boîte de Shulker "
				+ (shulkerGone[0] >= 0L ? "détruite" : String.format(Locale.ROOT, "%.1f points", ThrusterDamageGameTests.points(helper, shulker)))
				+ " ; " + shulkerRig.describe()))
			.thenIdle(20)
			.thenExecute(() -> {
				try {
					double seconds = (standGone[0] - standWatch.firstHit) / 20.0;
					List<ItemEntity> boxes = helper.getLevel().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(
						helper.absolutePos(shulker)).inflate(3.0), item -> item.getItem().is(Items.SHULKER_BOX));
					int diamonds = boxes.stream().mapToInt(item -> item.getItem().getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
						.nonEmptyItemCopyStream().filter(stack -> stack.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum()).sum();
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] présentoir détruit %.2f s après son premier coup ; pierre taillée "
						+ "%s après %d ticks dans la flamme ; boîte de Shulker détruite après %d ticks : %d objet(s) boîte, %d diamants dedans",
						seconds, cobble.isRemoved() ? "brûlée" : "intacte", cobbleInFlame[0], shulkerGone[0] - shulkerLit[0], boxes.size(), diamonds));
					helper.assertTrue(standWatch.firstHit >= 0L, "présentoir touché avant sa destruction");
					helper.assertTrue(seconds >= 2.0 && seconds <= 3.0, "présentoir détruit " + seconds + " s après son premier coup, attendu entre 2 et 3");
					helper.assertFalse(lit[0], "le présentoir ne s'allume pas (pas ignites_armor_stands)");
					helper.assertFalse(cobble.isRemoved(), "objet au sol intact dans la flamme");
					helper.assertTrue(cobbleInFlame[0] >= 100, "l'objet au sol est resté dans la flamme : " + cobbleInFlame[0] + " ticks");
					helper.assertValueEqual(boxes.size(), 1, "boîte de Shulker tombée en objet");
					helper.assertValueEqual(diamonds, 7, "contenu de la boîte de Shulker gardé");
				} finally {
					for (Rig rig : rigs) {
						rig.discard();
					}
					stand.discard();
					cobble.discard();
					helper.getLevel().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(helper.absolutePos(shulker)).inflate(4.0))
						.forEach(ItemEntity::discard);
				}
			})
			.thenSucceed();
	}

	/**
	 * Relecture finale (mineur 5) : boîte de Shulker pleine à bord du porteur, contre la tuyère d'un petit hydrogène : détruite par la
	 * flamme, elle tombe en objet avec son contenu, comme dans le monde ({@link #armorStandBurnsGroundItemsAndShulkerContentsSurvive}) ;
	 * aucun diamant ne tombe à part (avant, la branche des conteneurs la vidait : boîte vide, contenu à côté).
	 */
	@GameTest(environment = DAMAGE, maxTicks = 360)
	public void shulkerBoxAboardFallsWithItsContents(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		BlockPos local = layout.ahead(0);
		layout.set(local, Blocks.SHULKER_BOX.defaultBlockState());
		Rig rig = ThrusterDamageGameTests.rig(helper, layout, 3, 2);
		BlockPos world = ShipProtection.worldPos(rig.ship, local);
		helper.assertTrue(rig.ship.blockEntityAt(local) instanceof ShulkerBoxBlockEntity, "boîte de Shulker à bord : " + rig.ship.blockEntityAt(local));
		// Block entity vanilla inerte à bord : son NBT vit dans le stockage du vaisseau.
		ShulkerBoxBlockEntity box = (ShulkerBoxBlockEntity) rig.ship.blockEntityAt(local);
		box.setItem(0, new ItemStack(Items.DIAMOND, 7));
		rig.ship.storeInertBlockEntity(box);
		helper.assertTrue(rig.ship.blockEntityAt(local) instanceof ShulkerBoxBlockEntity stored && stored.getItem(0).getCount() == 7,
			"contenu de la boîte de Shulker enregistré à bord");
		long[] gone = {-1L};
		helper.onEachTick(() -> {
			rig.tick();
			if (gone[0] < 0L && !rig.ship.getBlockState(local).is(Blocks.SHULKER_BOX)) {
				gone[0] = helper.getLevel().getGameTime();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gone[0] >= 0L, "boîte de Shulker à bord pas encore détruite ; " + rig.describe()))
			.thenIdle(20)
			.thenExecute(() -> {
				try {
					net.minecraft.world.phys.AABB around = new net.minecraft.world.phys.AABB(world).inflate(4.0);
					List<ItemEntity> boxes = helper.getLevel().getEntitiesOfClass(ItemEntity.class, around, item -> item.getItem().is(Items.SHULKER_BOX));
					int inside = boxes.stream().mapToInt(item -> item.getItem().getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
						.nonEmptyItemCopyStream().filter(stack -> stack.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum()).sum();
					int loose = helper.getLevel().getEntitiesOfClass(ItemEntity.class, around, item -> item.getItem().is(Items.DIAMOND)).stream()
						.mapToInt(item -> item.getItem().getCount()).sum();
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] boîte de Shulker à bord détruite : %d objet(s) boîte, %d diamants "
						+ "dedans, %d à part", boxes.size(), inside, loose));
					helper.assertValueEqual(boxes.size(), 1, "boîte de Shulker tombée en objet");
					helper.assertValueEqual(inside, 7, "contenu gardé dans la boîte");
					helper.assertValueEqual(loose, 0, "aucun diamant tombé à part");
				} finally {
					rig.discard();
					helper.getLevel().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(world).inflate(5.0)).forEach(ItemEntity::discard);
				}
			})
			.thenSucceed();
	}

	// --- Critère 11 : protections et responsabilité ------------------------------------------------------------------------------

	/**
	 * Critère 11 : flamme d'un vaisseau sans propriétaire (tireur non responsable, serveur dédié) : la pierre devant n'a aucun dégât
	 * et le husk est intact ; flamme d'un vaisseau possédé dans une zone protégée (refus de casse aux positions de la pierre et du
	 * mouton) : le mouton (passif, soumis aux protections) est intact, mais D1 (audit du 2026-12-05) : la pierre, du terrain, brûle
	 * (abîmée ou détruite), les protections ne gardant plus le terrain des flammes.
	 */
	@GameTest(environment = PASSIVE, maxTicks = 120)
	public void protectedOrUnaccountableFlameHurtsNothing(GameTestHelper helper) {
		protectedOrUnaccountableFlame(helper, false);
	}

	/**
	 * D1, règle {@code spacecraft:claims_protect_terrain} vraie : comme {@link #protectedOrUnaccountableFlameHurtsNothing}, mais la
	 * pierre de la zone protégée n'a aucun dégât.
	 */
	@GameTest(environment = PASSIVE_CLAIMS, maxTicks = 120)
	public void terrainClaimsRuleSparesProtectedStone(GameTestHelper helper) {
		protectedOrUnaccountableFlame(helper, true);
	}

	private static void protectedOrUnaccountableFlame(GameTestHelper helper, boolean terrainClaims) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig ownerless = ThrusterDamageGameTests.rig(helper, layout, 0, 2);
		ownerless.ship.setOwner(null, null);
		Rig owned = ThrusterDamageGameTests.rig(helper, layout, 4, 2);
		BlockPos ownerlessStone = ownerless.world(layout.ahead(1));
		BlockPos protectedStone = owned.world(layout.ahead(2));
		helper.setBlock(ownerlessStone, Blocks.STONE);
		helper.setBlock(protectedStone, Blocks.STONE);
		Husk husk = husk(ownerless, nearFront(ownerless));
		Sheep sheep = onAxis(owned, helper.spawnWithNoFreeWill(EntityTypes.SHEEP, new Vec3(4.5, 1.0, 6.5)), nearFront(owned));
		sheep.setPersistenceRequired();
		List<BlockPos> denied = List.of(helper.absolutePos(protectedStone), sheep.blockPosition());
		DENIED.addAll(denied);
		Watch huskWatch = new Watch(husk);
		Watch sheepWatch = new Watch(sheep);
		int[] burning = {0, 0};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			if (ownerless.tick()) {
				burning[0]++;
			}
			if (owned.tick()) {
				burning[1]++;
			}
			huskWatch.tick(now);
			sheepWatch.tick(now);
		});
		helper.startSequence()
			.thenIdle(100)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] sans propriétaire (%d ticks de flamme) : pierre %.1f points, husk %s ; "
						+ "zone protégée (%d ticks) : pierre %.1f points, mouton %s", burning[0], ThrusterDamageGameTests.points(helper, ownerlessStone),
						health(husk), burning[1], ThrusterDamageGameTests.points(helper, protectedStone), health(sheep)));
					helper.assertTrue(burning[0] >= 80 && burning[1] >= 80, "les deux flammes brûlent : " + burning[0] + " et " + burning[1] + " ticks");
					helper.assertValueEqual(ThrusterDamageGameTests.points(helper, ownerlessStone), 0.0F, "pierre devant le vaisseau sans propriétaire");
					helper.assertTrue(huskWatch.untouched(), "husk devant le vaisseau sans propriétaire : " + health(husk));
					if (terrainClaims) {
						helper.assertValueEqual(ThrusterDamageGameTests.points(helper, protectedStone), 0.0F, "pierre de la zone protégée");
						helper.assertBlockPresent(Blocks.STONE, protectedStone);
					} else {
						helper.assertTrue(ThrusterDamageGameTests.points(helper, protectedStone) > 0.0F || !helper.getBlockState(protectedStone).is(Blocks.STONE),
							"D1 : pierre de la zone protégée ni abîmée ni détruite");
					}
					helper.assertTrue(sheepWatch.untouched(), "mouton de la zone protégée : " + health(sheep));
				} finally {
					DENIED.removeAll(denied);
					ownerless.discard();
					owned.discard();
					husk.discard();
					sheep.discard();
				}
			})
			.thenSucceed();
	}

	// --- Critère 12 : pas de flamme, pas de dégât ----------------------------------------------------------------------------------

	/**
	 * Critère 12 : petit hydrogène coupé (poussée nulle), petit ionique sans énergie (aucune batterie), petit hydrogène sans
	 * carburant (réservoir vide) : en 5 s, aucun dégât à la pierre ni au husk devant chacun, aucune case lue ni évaluation pour leurs
	 * vaisseaux.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 140)
	public void noFlameNoDamage(GameTestHelper helper) {
		Layout hydrogen = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Layout unpowered = new Layout(ModBlocks.ION_THRUSTER, 0);
		Rig off = ThrusterDamageGameTests.rig(helper, hydrogen, 0, 2);
		off.throttle = 0.0F;
		Rig dark = ThrusterDamageGameTests.rig(helper, unpowered, 3, 2);
		Rig dry = ThrusterDamageGameTests.rig(helper, hydrogen, 6, 2);
		GasTankBlockEntity tank = TopologyTests.hosted(helper, dry.ship, hydrogen.tank, GasTankBlockEntity.class);
		tank.setGasAmount(GasType.HYDROGEN, 0.0);
		Rig[] rigs = {off, dark, dry};
		String[] names = {"coupé", "sans énergie", "sans carburant"};
		List<BlockPos> stones = new ArrayList<>();
		List<Watch> husks = new ArrayList<>();
		for (Rig rig : rigs) {
			BlockPos stone = rig.world(rig.layout.ahead(1));
			helper.setBlock(stone, Blocks.STONE);
			stones.add(stone);
			husks.add(new Watch(husk(rig, nearFront(rig))));
		}
		int[] burning = {0};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			for (Rig rig : rigs) {
				if (rig.tick()) {
					burning[0]++;
				}
			}
			for (Watch watch : husks) {
				watch.tick(now);
			}
		});
		helper.startSequence()
			.thenIdle(100)
			.thenExecute(() -> {
				try {
					for (int i = 0; i < rigs.length; i++) {
						helper.assertValueEqual(ThrusterDamageGameTests.points(helper, stones.get(i)), 0.0F, "pierre devant le propulseur " + names[i]);
						helper.assertTrue(husks.get(i).untouched(), "husk devant le propulseur " + names[i] + " : " + health(husks.get(i).entity));
						helper.assertValueEqual(ThrusterFlames.shipCellVisits(rigs[i].ship), 0L, "cases lues pour le propulseur " + names[i]);
						helper.assertValueEqual(ThrusterFlames.shipEvaluations(rigs[i].ship), 0L, "évaluations du propulseur " + names[i]);
					}
					helper.assertValueEqual(burning[0], 0, "ticks de flamme des trois bancs");
				} finally {
					for (Rig rig : rigs) {
						rig.discard();
					}
					for (Watch watch : husks) {
						watch.entity.discard();
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Critère 12, lot {@code thruster_damage_vacuum} : l'ionique brûle dans le vide (husk blessé, pierre abîmée) ; l'atmosphérique n'y
	 * pousse pas (efficacité nulle) : ni la pierre ni le husk devant lui n'ont de dégât, aucune évaluation pour son vaisseau.
	 */
	@GameTest(environment = VACUUM, maxTicks = 140)
	public void ionBurnsInVacuumWhereTheAtmosphericIsIdle(GameTestHelper helper) {
		Layout ion = new Layout(ModBlocks.ION_THRUSTER, 1);
		Layout atmospheric = new Layout(ModBlocks.ATMOSPHERIC_THRUSTER, 1);
		Rig ionRig = ThrusterDamageGameTests.rig(helper, ion, 0, 2);
		Rig atmoRig = ThrusterDamageGameTests.rig(helper, atmospheric, 4, 2);
		BlockPos ionStone = ionRig.world(ion.ahead(1));
		// Atmosphérique retourné (lot D) : sur l'axe de sa bouche, comme l'ionique.
		BlockPos atmoStone = atmoRig.world(atmospheric.ahead(1));
		helper.setBlock(ionStone, Blocks.STONE);
		helper.setBlock(atmoStone, Blocks.STONE);
		Watch ionHusk = new Watch(husk(ionRig, nearFront(ionRig)));
		Husk atmoTarget = husk(atmoRig, nearFront(atmoRig));
		Watch atmoHusk = new Watch(atmoTarget);
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			ionRig.tick();
			atmoRig.tick();
			ionHusk.tick(now);
			atmoHusk.tick(now);
		});
		helper.startSequence()
			.thenIdle(100)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] vide : ionique %d ticks de flamme, husk %s, pierre %.1f points ; "
						+ "atmosphérique : husk %s, pierre %.1f points, %d évaluations", ionRig.active, health(ionHusk.entity),
						ThrusterDamageGameTests.points(helper, ionStone), health(atmoTarget), ThrusterDamageGameTests.points(helper, atmoStone),
						ThrusterFlames.shipEvaluations(atmoRig.ship)));
					helper.assertTrue(ionHusk.firstHit >= 0L, "husk blessé par l'ionique dans le vide : " + health(ionHusk.entity) + " ; "
						+ ionRig.describe());
					helper.assertTrue(ThrusterDamageGameTests.points(helper, ionStone) > 0.0F, "pierre abîmée par l'ionique dans le vide");
					helper.assertTrue(atmoHusk.untouched(), "husk devant l'atmosphérique dans le vide : " + health(atmoTarget));
					helper.assertValueEqual(ThrusterDamageGameTests.points(helper, atmoStone), 0.0F, "pierre devant l'atmosphérique dans le vide");
					helper.assertValueEqual(ThrusterFlames.shipEvaluations(atmoRig.ship), 0L, "évaluations de l'atmosphérique dans le vide");
				} finally {
					ionRig.discard();
					atmoRig.discard();
					ionHusk.entity.discard();
					atmoTarget.discard();
				}
			})
			.thenSucceed();
	}

	// --- Critère 15 : PvP coupé -----------------------------------------------------------------------------------------------

	/** Critère 15, lot {@code thruster_damage_pvp_off} : le joueur en survie devant une flamme est intact, le husk brûle. */
	@GameTest(environment = PVP_OFF, maxTicks = 120)
	public void pvpOffSparesPlayersButNotMobs(GameTestHelper helper) {
		helper.assertFalse(helper.getLevel().isPvpAllowed(), "PvP coupé dans le lot thruster_damage_pvp_off");
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig playerRig = ThrusterDamageGameTests.rig(helper, layout, 0, 2);
		Rig huskRig = ThrusterDamageGameTests.rig(helper, layout, 4, 2);
		ServerPlayer player = player(playerRig, GameType.SURVIVAL, nearFront(playerRig), "flame-pvp-off");
		Husk husk = husk(huskRig, nearFront(huskRig));
		Watch playerWatch = new Watch(player);
		Watch huskWatch = new Watch(husk);
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			playerRig.tick();
			huskRig.tick();
			if (player.isAlive()) {
				player.doTick();
			}
			playerWatch.tick(now);
			huskWatch.tick(now);
		});
		helper.startSequence()
			.thenIdle(60)
			.thenExecute(() -> {
				try {
					helper.assertTrue(playerWatch.untouched(), "joueur intact sans PvP : " + health(player) + " ; " + playerRig.describe());
					helper.assertTrue(huskWatch.firstHit >= 0L, "husk brûlé sans PvP : " + health(husk) + " ; " + huskRig.describe());
				} finally {
					playerRig.discard();
					huskRig.discard();
					husk.discard();
					ConstructionTests.remove(helper, player);
				}
			})
			.thenSucceed();
	}

	// --- Revue du lot A (audit de sécurité du 2026-12-05) : crédit au pilote seul ---------------------------------------------------

	/**
	 * Un vaisseau sans pilote dont le propriétaire est connecté brûle un husk sans donner ce crédit de mort au propriétaire : le
	 * crédit va au pilote seul. Un temps, les flammes prenaient le propriétaire connecté pour attaquant (butin et expérience « tué
	 * par un joueur » sans auteur réel : une ferme sans personne aux commandes).
	 */
	@GameTest(environment = DAMAGE, maxTicks = 120)
	public void unpilotedFlameCreditsNobody(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		Rig rig = ThrusterDamageGameTests.rig(helper, layout, 0, 2);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), "flame-owner-" + UUID.randomUUID().toString()
			.substring(0, 6));
		rig.ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		Husk husk = husk(rig, nearFront(rig));
		Watch watch = new Watch(husk);
		helper.onEachTick(() -> {
			rig.tick();
			watch.tick(helper.getLevel().getGameTime());
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(watch.firstHit >= 0L, "husk pas encore brûlé : " + health(husk) + " ; " + rig.describe()))
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info("[ThrusterDamage] flamme sans pilote, propriétaire connecté : husk {}, crédit {}", health(husk),
						husk.getLastHurtByPlayer());
					helper.assertTrue(husk.getLastHurtByPlayer() == null, "crédit de mort donné au propriétaire connecté d'un vaisseau sans pilote : "
						+ husk.getLastHurtByPlayer());
				} finally {
					rig.discard();
					husk.discard();
					ConstructionTests.remove(helper, owner);
				}
			})
			.thenSucceed();
	}

	// --- D19 : entités au-delà de la zone dangereuse ----------------------------------------------------------------------------

	/**
	 * D19, variante entités, distances depuis la face avant : devant un gros hydrogène à fond (zone dangereuse plafonnée à 4 blocs
	 * au-delà de la face), un husk à 3,5 blocs de la face est touché, un husk à 5 blocs ne l'est pas (la flamme dessinée, elle, fait
	 * 10,5 blocs depuis le fond de bouche).
	 */
	@GameTest(environment = DAMAGE, structure = TopologyTests.WIDE, maxTicks = 120)
	public void largeHydrogenSparesEntitiesBeyondFourBlocks(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		Rig rig = ThrusterDamageGameTests.rig(helper, layout, 2, 2);
		Husk near = husk(rig, layout.start + 3.5);
		Husk far = husk(rig, layout.start + 5.0);
		Watch nearWatch = new Watch(near);
		Watch farWatch = new Watch(far);
		double[] danger = {Double.NaN};
		helper.onEachTick(() -> {
			long now = helper.getLevel().getGameTime();
			rig.tick();
			nearWatch.tick(now);
			farWatch.tick(now);
			if (rig.burning()) {
				danger[0] = rig.danger();
			}
		});
		helper.startSequence()
			.thenIdle(80)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] gros hydrogène, D' = %.3f au-delà de la face, L = %.3f : husk à "
						+ "3,5 blocs de la face %s, à 5 blocs %s", danger[0], rig.length(), health(near), health(far)));
					helper.assertTrue(Math.abs(danger[0] - 4.0) < 0.05, "zone dangereuse du gros hydrogène à fond : " + danger[0]);
					helper.assertTrue(nearWatch.firstHit >= 0L, "husk à 3,5 blocs de la face touché : " + health(near) + " ; " + rig.describe());
					helper.assertTrue(farWatch.untouched(), "husk à 5 blocs de la face intact : " + health(far));
				} finally {
					rig.discard();
					near.discard();
					far.discard();
				}
			})
			.thenSucceed();
	}
}
