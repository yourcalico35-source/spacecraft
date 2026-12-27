package com.spacecraft.combat;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.BlockExperience;
import com.spacecraft.content.VanillaBlastResistance;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.network.payload.ShipBreakProgressPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipFurnace;
import com.spacecraft.ship.interact.HeldContents;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.level.gamerules.GameRules;
import org.jspecify.annotations.Nullable;

/**
 * Dégâts aux blocs qui ne sont pas des blocs constructibles du mod (blocs vanilla et blocs simples des autres mods), <b>dans le monde
 * comme à bord des vaisseaux</b> : armes (balles, missiles), flammes des propulseurs et, à bord, chocs (retour du joueur du
 * 2026-10-21 : « les armes ne font des dégâts que sur les armures » ; chantier vanilla-armor du 2026-12-16 : à bord, un bloc vanilla ne
 * protège jamais mieux que l'armure du mod à poids égal). Sur le modèle du minage vanilla :
 * <ul>
 *   <li><b>Résistance</b> : points d'arme qu'encaisse le bloc. Dans le monde ({@link #resistance}, {@link VanillaResistance#points}),
 *       tirée de sa dureté vanilla et calibrée contre l'armure : avec la gatling (30 points, 10 coups/s), terre 85 points (0,2 s),
 *       pierre 255 (0,8 s), planches 340 (1,1 s), bloc de fer 850, obsidienne 510 (comptée comme la pierre de l'End). À bord
 *       ({@link #shipResistance}, {@link VanillaResistance#shipPoints}), plafonnée à {@link VanillaBlockSettings#SHIP_MAX_POINTS}
 *       (180) et réduite pour un bloc plus léger que l'armure légère : planche, pierre ou bloc de fer cèdent à la 6e balle (armure
 *       légère : 7e). <b>Immunisés</b> ({@link #immune}) : air, fluides, blocs constructibles, blocs incassables (bedrock, barrière,
 *       cadre de l'End, blocs de commande…), tag {@code minecraft:wither_immune} et blocs d'opérateur.</li>
 *   <li><b>Usure</b> : fraction de la résistance courante ({@link VanillaWear}), persistante. À bord : gardée dans le stockage du
 *       vaisseau ({@link ShipEntity#setVanillaWear}), sauvegardée avec lui, jamais réparée ; elle suit la scission, la fusion, le
 *       changement de dimension et l'assemblage. Dans le monde : gardée par chunk ({@link WorldVanillaWearStore}, au plus
 *       {@link WeaponSettings#maxWornBlocksPerChunk} blocs), réparée lentement à la lecture (après
 *       {@link WeaponSettings#blockRecoveryDelayTicks} ticks sans coup, en {@link VanillaBlockSettings#WORLD_RECOVERY_SECONDS} :
 *       1 h). L'usure disparaît quand le bloc change de type (un autre état du même bloc la garde).</li>
 *   <li><b>Fissures</b> : étape {@code ⌊10 × usure⌋} (0 à 9), envoyée quand elle change, avec un identifiant déterministe par bloc
 *       ({@link VanillaWear#crackId}) : paquet vanilla {@code destroyBlockProgress} dans le monde (joueurs à moins de 32 blocs ; renvoyé
 *       au coup suivant quand son dernier envoi date de {@value #WORLD_CRACK_REFRESH_TICKS} ticks, le client vanilla l'effaçant à 400),
 *       {@link ShipBreakProgressPayload} à bord (joueurs qui suivent le vaisseau ; un joueur qui commence à le suivre reçoit les
 *       {@link WeaponSettings#maxCracksSentPerShip} plus usées, {@link WeaponSettings#crackSendsPerTick} par tick).</li>
 *   <li><b>Destruction par les armes</b>, usure complète, comme un minage vanilla sans outil : butin de la table du bloc
 *       ({@code destroyBlock} dans le monde, contenu des conteneurs compris ; à bord, contenu puis butin lâchés au bloc, comme la
 *       casse à la main sur un vaisseau), particules et son de casse, puis {@code PlayerBlockBreakEvents.AFTER} au nom de l'agent
 *       du tireur. Jamais d'expérience. Retrait à bord : scission P8 éventuelle.</li>
 *   <li><b>Chocs à bord</b> ({@link #crashShip}, appelé par {@code GridDamage}) : le bloc absorbe {@code résistance à bord × (1 −
 *       usure)} points à {@code impactEnergyPerPoint} (5 kJ) le point, 0,9 MJ au plus ; il cède dans le budget du choc, sans
 *       particules ni {@code AFTER} : contenu des conteneurs toujours lâché, butin du bloc à
 *       {@link ConstructionSettings#destroySalvageRatio} (30 %, comme les blocs du mod).</li>
 *   <li><b>Règles</b> : vérifiées par l'appelant à chaque coup d'arme ({@link WeaponRules#mayDamageVanillaWorldBlock},
 *       {@link WeaponRules#mayDamageVanillaShipBlock}), règle de jeu {@link #RULE} comprise ; les chocs n'y sont pas soumis.</li>
 *   <li><b>Coût</b> : un coup coûte une recherche dans le chunk (ou le stockage du vaisseau) ; aucune boucle de réparation. Au plus
 *       {@link WeaponSettings#maxDamagedBlocks} blocs du monde en attente de destruction par niveau, et autant de blocs de bord
 *       (au-delà, le bloc reste usé à fond et cède au coup suivant), au plus {@link WeaponSettings#maxBlockBreaksPerTick} destructions
 *       par niveau et par tick, blocs de bord d'abord.</li>
 * </ul>
 * Thread du serveur ; fin de tick du niveau, après les armes ({@link WeaponService}).
 */
public final class VanillaBlockDamage {
	/** Règle de jeu : les armes abîment les blocs vanilla (vrai par défaut). Identifiant {@code spacecraft:weapon_block_damage}. */
	public static final GameRule<Boolean> RULE = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("weapon_block_damage"));
	/** Propriétaire « monde » d'une clé et d'un identifiant de fissure (pas de vaisseau). */
	private static final int WORLD = Integer.MIN_VALUE;
	/** Dans le monde, un coup renvoie la fissure si son dernier envoi date d'au moins ce nombre de ticks (le client l'efface à 400). */
	static final long WORLD_CRACK_REFRESH_TICKS = 300L;
	/** Intervalle du nettoyage des envois de fissures du monde trop anciens pour compter ({@link Memory#worldCrackSent}). */
	private static final long CRACK_SENT_PRUNE_TICKS = 100L;
	/** Usure à partir de laquelle le bloc cède (sommes de fractions en flottants : 6 × 30 / 180 ne fait pas toujours 1). */
	private static final float BREAK_AT = 1.0F - 1.0e-4F;

	private static final Map<ServerLevel, Memory> LEVELS = new IdentityHashMap<>();
	/**
	 * Fissures de bord à envoyer aux joueurs qui viennent de commencer à suivre un vaisseau, les plus usées d'abord, par lots
	 * ({@link #sendPendingCracks}) ; l'étape est relue à l'envoi (un bloc remplacé entre-temps est sauté).
	 */
	private static final Map<ServerPlayer, ArrayDeque<PendingCrack>> PENDING_CRACKS = new IdentityHashMap<>();
	/** Blocs détruits par les armes depuis le démarrage (tous niveaux ; tests, mesures). */
	private static long broken;

	/** Bloc : vaisseau (son identifiant) ou monde, position (locale ou monde). */
	private record Key(int ship, BlockPos pos) {
	}

	/** Bloc usé à fond, à détruire par les armes : le dernier coup décide du tireur et du butin. */
	private static final class Doomed {
		final @Nullable ShipEntity ship;
		final BlockPos pos;
		final Block block;
		Shooter shooter;
		/** Butin à la destruction (faux : flammes de propulseur, THRUSTER_DAMAGE_DESIGN D3). */
		boolean drops;

		Doomed(@Nullable ShipEntity ship, BlockPos pos, Block block, Shooter shooter, boolean drops) {
			this.ship = ship;
			this.pos = pos;
			this.block = block;
			this.shooter = shooter;
			this.drops = drops;
		}
	}

	/**
	 * Destructions en attente d'un niveau et derniers envois des fissures du monde (seule mémoire transitoire : l'usure est dans les
	 * chunks et les vaisseaux).
	 */
	private static final class Memory {
		/**
		 * Blocs du monde, puis blocs de bord, en attente de destruction : plafonds séparés, pour qu'un tir sur du terrain ne prive
		 * jamais un combat de vaisseaux de ses destructions (revue du chantier vanilla-armor, M2).
		 */
		final Map<Key, Doomed> worldDoomed = new HashMap<>();
		final Map<Key, Doomed> shipDoomed = new HashMap<>();
		/** Ordre des destructions ; une clé retirée entre-temps de sa table (bloc changé) est sautée. */
		final ArrayDeque<Key> worldQueue = new ArrayDeque<>();
		final ArrayDeque<Key> shipQueue = new ArrayDeque<>();
		/**
		 * Tick du dernier envoi de la fissure de chaque bloc du monde ({@code BlockPos#asLong}) ; une entrée plus vieille que
		 * {@link #WORLD_CRACK_REFRESH_TICKS} compte comme absente et est retirée par {@link #pruneCrackSent} (revue M1).
		 */
		final Long2LongOpenHashMap worldCrackSent = new Long2LongOpenHashMap();
		long crackSentPrunedAt = Long.MIN_VALUE;
		long lastTickNanos;

		Memory() {
			worldCrackSent.defaultReturnValue(Long.MIN_VALUE);
		}

		Map<Key, Doomed> doomed(Key key) {
			return key.ship() == WORLD ? worldDoomed : shipDoomed;
		}

		boolean nothingDoomed() {
			return worldDoomed.isEmpty() && shipDoomed.isEmpty();
		}
	}

	/** Butin d'un bloc de vaisseau détruit : complet (armes), aucun (flammes), récupération partielle (chocs). */
	private enum LootMode {
		FULL, NONE, SALVAGE
	}

	/** Fissure d'un bloc de vaisseau : position locale, étape (0 à 9). */
	public record ShipCrack(BlockPos local, int stage) {
	}

	/** Fissure en attente d'envoi à un joueur : vaisseau, bloc local. */
	private record PendingCrack(ShipEntity ship, BlockPos local) {
	}

	private VanillaBlockDamage() {
	}

	/**
	 * Charge la règle de jeu (enregistrée au chargement de la classe), branche la fin de tick des niveaux, le nettoyage de l'usure des
	 * chunks chargés et l'envoi des fissures d'un vaisseau aux joueurs qui commencent à le suivre.
	 */
	public static void initialize() {
		ServerTickEvents.END_LEVEL_TICK.register(VanillaBlockDamage::endLevelTick);
		ServerTickEvents.END_SERVER_TICK.register(server -> sendPendingCracks());
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			LEVELS.clear();
			PENDING_CRACKS.clear();
		});
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> WorldVanillaWearStore.prune(level, chunk));
		// Avant la sauvegarde du chunk déchargé (revue M5) : les blocs réparés ne sont pas écrits sur le disque.
		ServerChunkEvents.CHUNK_UNLOAD.register(WorldVanillaWearStore::prune);
		EntityTrackingEvents.START_TRACKING.register((entity, player) -> {
			if (entity instanceof ShipEntity ship) {
				queueTrackingCracks(ship, player);
			}
		});
		EntityTrackingEvents.STOP_TRACKING.register((entity, player) -> {
			if (entity instanceof ShipEntity ship) {
				dropTrackingCracks(ship, player);
			}
		});
	}

	/** La règle de jeu permet-elle aux armes d'abîmer les blocs vanilla dans ce niveau ? */
	public static boolean enabled(ServerLevel level) {
		return level.getGameRules().get(RULE);
	}

	// --- Résistance -------------------------------------------------------------------------------------------------------

	/** Points d'arme qu'encaisse un bloc du monde de dureté vanilla {@code hardness} ({@link VanillaResistance#points}). */
	public static float resistanceOf(float hardness) {
		return VanillaResistance.points(hardness);
	}

	/**
	 * Résistance du bloc <b>du monde</b> {@code state} lu dans {@code getter} en {@code pos} (négative s'il est immunisé) ; obsidienne,
	 * obsidienne pleureuse et coffre de l'Ender comptent comme de la pierre de l'End ({@link VanillaBlastResistance#weaponHardness}).
	 */
	public static float resistance(BlockState state, BlockGetter getter, BlockPos pos) {
		return immune(state, getter, pos) ? -1.0F : resistanceOf(VanillaBlastResistance.weaponHardness(state, getter, pos));
	}

	/**
	 * Résistance du bloc {@code state} <b>embarqué</b> (lu dans le stockage du vaisseau par {@code getter}) : celle du monde, plafonnée à
	 * {@link VanillaBlockSettings#SHIP_MAX_POINTS} et réduite selon sa masse ({@link VanillaResistance#shipPoints}, référence
	 * {@link WeaponSettings#shipVanillaReferenceMassKg}) ; négative s'il est immunisé.
	 */
	public static float shipResistance(BlockState state, BlockGetter getter, BlockPos pos) {
		if (immune(state, getter, pos)) {
			return -1.0F;
		}
		return VanillaResistance.shipPoints(VanillaBlastResistance.weaponHardness(state, getter, pos), BlockMass.of(state),
			VanillaBlockSettings.SHIP_MAX_POINTS.get(), WeaponSettings.shipVanillaReferenceMassKg);
	}

	/**
	 * Bloc hors de portée des armes : air, fluide, bloc constructible du mod (intégrité P4), bloc incassable (dureté négative),
	 * tag {@code minecraft:wither_immune} (bedrock, barrière, portails et cadre de l'End, blocs de commande, de structure, de
	 * lumière, ardoise renforcée…) ou bloc d'opérateur.
	 */
	public static boolean immune(BlockState state, BlockGetter getter, BlockPos pos) {
		Block block = state.getBlock();
		return state.isAir() || block instanceof LiquidBlock || block instanceof BubbleColumnBlock || Constructible.is(state)
			|| state.is(BlockTags.WITHER_IMMUNE) || block instanceof GameMasterBlock || state.getDestroySpeed(getter, pos) < 0.0F;
	}

	// --- Coups --------------------------------------------------------------------------------------------------------------

	/** {@code points} au bloc du monde {@code pos} (état {@code state}, règles déjà vérifiées par l'appelant), butin à la destruction. */
	public static void damageWorld(ServerLevel level, BlockPos pos, BlockState state, float points, Shooter shooter) {
		damageWorld(level, pos, state, points, shooter, true);
	}

	/**
	 * {@code points} au bloc du monde {@code pos} (règles déjà vérifiées par l'appelant) ; {@code drops} faux : détruit sans butin (le
	 * contenu d'un conteneur se répand quand même, une boîte de Shulker tombe en objet avec son contenu, le fluide d'un bloc noyé reste),
	 * le dernier coup décide.
	 */
	public static void damageWorld(ServerLevel level, BlockPos pos, BlockState state, float points, Shooter shooter, boolean drops) {
		damage(level, null, pos.immutable(), state, level, points, shooter, drops);
	}

	/** {@code points} au bloc local {@code local} du vaisseau {@code ship} (règles déjà vérifiées par l'appelant), butin à la destruction. */
	public static void damageShip(ServerLevel level, ShipEntity ship, BlockPos local, BlockState state, float points, Shooter shooter) {
		damageShip(level, ship, local, state, points, shooter, true);
	}

	/**
	 * {@code points} au bloc local {@code local} du vaisseau {@code ship} (règles déjà vérifiées par l'appelant) ; {@code drops} faux :
	 * détruit sans butin (sauf une boîte de Shulker, qui tombe en objet avec son contenu, comme dans le monde), le contenu d'un autre
	 * conteneur est toujours lâché ; le dernier coup décide.
	 */
	public static void damageShip(ServerLevel level, ShipEntity ship, BlockPos local, BlockState state, float points, Shooter shooter,
		boolean drops) {
		if (ship.isRemoved() || ship.isUnreadable()) {
			return;
		}
		damage(level, ship, local.immutable(), state, new ShipBlockGetter(ship.getStorage()), points, shooter, drops);
	}

	private static void damage(ServerLevel level, @Nullable ShipEntity ship, BlockPos pos, BlockState state, BlockGetter getter, float points,
		Shooter shooter, boolean drops) {
		if (!(points > 0.0F)) {
			return;
		}
		float resistance = ship == null ? resistance(state, getter, pos) : shipResistance(state, getter, pos);
		if (resistance <= 0.0F) {
			return;
		}
		Key key = new Key(ship == null ? WORLD : ship.getId(), pos);
		Memory memory = LEVELS.get(level);
		Doomed doomed = memory == null ? null : memory.doomed(key).get(key);
		if (doomed != null) {
			if (doomed.ship == ship && state.is(doomed.block)) {
				// Déjà condamné : le dernier coup décide du tireur et du butin.
				doomed.shooter = shooter;
				doomed.drops = drops;
				return;
			}
			// Entrée d'un autre bloc ou d'un autre vaisseau du même identifiant : oubliée.
			memory.doomed(key).remove(key);
		}
		float delta = points / resistance;
		float before;
		float after;
		if (ship == null) {
			WorldVanillaWearStore.Hit hit = WorldVanillaWearStore.hit(level, pos, delta);
			if (hit == null) {
				return;
			}
			before = hit.before();
			after = hit.after();
		} else {
			before = ship.getVanillaWear(pos);
			after = Math.min(1.0F, before + delta);
			ship.setVanillaWear(pos, after);
		}
		if (after >= BREAK_AT) {
			doom(level, ship, key, state.getBlock(), shooter, drops);
			return;
		}
		int stage = VanillaWear.stage(after);
		if (ship != null) {
			if (stage != VanillaWear.stage(before)) {
				sendShipCrack(ship, pos, stage);
			}
			return;
		}
		// Monde : renvoyée aussi quand son dernier envoi est assez vieux pour que le client l'efface bientôt (revue M1 : un tir lent
		// mais continu, à étape constante, la laissait disparaître).
		long now = level.getGameTime();
		long sent = memory == null ? Long.MIN_VALUE : memory.worldCrackSent.get(pos.asLong());
		if (stage != VanillaWear.stage(before) || sent == Long.MIN_VALUE || now - sent >= WORLD_CRACK_REFRESH_TICKS) {
			sendWorldCrack(level, pos, stage);
			(memory == null ? LEVELS.computeIfAbsent(level, k -> new Memory()) : memory).worldCrackSent.put(pos.asLong(), now);
		}
	}

	/**
	 * Bloc usé à fond : en file des destructions (monde ou vaisseaux, plafonds séparés) ; file pleine, il reste usé à fond et cède au
	 * coup suivant.
	 */
	private static void doom(ServerLevel level, @Nullable ShipEntity ship, Key key, Block block, Shooter shooter, boolean drops) {
		Memory memory = LEVELS.computeIfAbsent(level, k -> new Memory());
		Map<Key, Doomed> doomed = memory.doomed(key);
		if (doomed.size() >= Math.max(1, WeaponSettings.maxDamagedBlocks)) {
			return;
		}
		doomed.put(key, new Doomed(ship, key.pos(), block, shooter, drops));
		(ship == null ? memory.worldQueue : memory.shipQueue).add(key);
	}

	// --- Chocs ----------------------------------------------------------------------------------------------------------------

	/**
	 * Choc à bord (vidange de la propagation, {@code GridDamage}) : {@code points} nouvellement décidés pour le bloc vanilla local
	 * {@code local} du vaisseau {@code ship}, qui cède si {@code willBreak} (ou s'il est usé à fond). Usure ajoutée ({@code points /
	 * résistance à bord}) et fissure envoyée si son étape change ; destruction tout de suite, dans le budget du choc : contenu toujours
	 * lâché, butin du bloc à {@link ConstructionSettings#destroySalvageRatio} ({@code random}), sans particules ni {@code AFTER}, comme
	 * un bloc du mod écrasé ; le retrait passe par {@link ShipEntity#setBlockState} (scission éventuelle). Ni règle de jeu ni règle des
	 * armes : les protections sont celles vérifiées au premier bloc touché. Renvoie vrai si le bloc a été détruit.
	 */
	public static boolean crashShip(ServerLevel level, ShipEntity ship, BlockPos local, BlockState state, double points, boolean willBreak,
		RandomSource random) {
		if (ship.isRemoved() || ship.isUnreadable() || !(points > 0.0)) {
			return false;
		}
		float resistance = shipResistance(state, new ShipBlockGetter(ship.getStorage()), local);
		if (resistance <= 0.0F) {
			return false;
		}
		float before = ship.getVanillaWear(local);
		float after = willBreak ? 1.0F : (float) Math.min(1.0, before + points / resistance);
		if (after >= BREAK_AT) {
			return destroyShipBlock(level, ship, local.immutable(), state, null, LootMode.SALVAGE, random);
		}
		ship.setVanillaWear(local, after);
		int stage = VanillaWear.stage(after);
		if (stage != VanillaWear.stage(before)) {
			sendShipCrack(ship, local.immutable(), stage);
		}
		return false;
	}

	/**
	 * Intégrité restante au choc du bloc vanilla local {@code local} : {@code résistance à bord × (1 − usure)}, au moins 1e-3 ; négative
	 * s'il est immunisé (il transmet alors tout le choc).
	 */
	public static double crashIntegrity(ShipEntity ship, BlockGetter getter, BlockPos local, BlockState state) {
		float resistance = shipResistance(state, getter, local);
		if (resistance <= 0.0F) {
			return -1.0;
		}
		return Math.max(resistance * (1.0 - ship.getVanillaWear(local)), 1.0e-3);
	}

	// --- Fin de tick ----------------------------------------------------------------------------------------------------------

	static void endLevelTick(ServerLevel level) {
		Memory memory = LEVELS.get(level);
		if (memory == null) {
			return;
		}
		long start = System.nanoTime();
		pruneCrackSent(memory, level.getGameTime());
		if (memory.nothingDoomed()) {
			memory.worldQueue.clear();
			memory.shipQueue.clear();
			memory.lastTickNanos = System.nanoTime() - start;
			if (memory.worldCrackSent.isEmpty()) {
				// Plus rien à détruire ni à renvoyer : la mémoire du niveau est rendue.
				LEVELS.remove(level);
			}
			return;
		}
		// Blocs de bord d'abord (combat de vaisseaux), puis ceux du monde, dans le même budget.
		int budget = destroy(level, memory.shipDoomed, memory.shipQueue, Math.max(1, WeaponSettings.maxBlockBreaksPerTick));
		destroy(level, memory.worldDoomed, memory.worldQueue, budget);
		memory.lastTickNanos = System.nanoTime() - start;
	}

	/** Détruit au plus {@code budget} blocs de la file {@code queue} ; renvoie le budget restant. */
	private static int destroy(ServerLevel level, Map<Key, Doomed> doomedByKey, ArrayDeque<Key> queue, int budget) {
		while (budget > 0 && !queue.isEmpty()) {
			Doomed doomed = doomedByKey.remove(queue.poll());
			if (doomed == null) {
				continue;
			}
			budget--;
			if (doomed.ship == null ? destroyWorld(level, doomed) : destroyShipByWeapon(level, doomed)) {
				broken++;
			}
		}
		return budget;
	}

	/** Retire, toutes les {@value #CRACK_SENT_PRUNE_TICKS} ticks, les envois de fissures du monde trop vieux pour compter. */
	private static void pruneCrackSent(Memory memory, long now) {
		if (memory.worldCrackSent.isEmpty() || now - memory.crackSentPrunedAt < CRACK_SENT_PRUNE_TICKS) {
			return;
		}
		memory.crackSentPrunedAt = now;
		for (ObjectIterator<Long2LongMap.Entry> it = memory.worldCrackSent.long2LongEntrySet().fastIterator(); it.hasNext(); ) {
			if (now - it.next().getLongValue() >= WORLD_CRACK_REFRESH_TICKS) {
				it.remove();
			}
		}
	}

	/**
	 * Le bloc est-il toujours là, du même type (un autre état du même bloc, porte ouverte puis fermée, compte : sinon l'usure se
	 * remettrait à zéro), chunk chargé, vaisseau présent ?
	 */
	private static boolean stillThere(ServerLevel level, Doomed doomed) {
		if (doomed.ship != null) {
			return !doomed.ship.isRemoved() && !doomed.ship.isUnreadable() && doomed.ship.getBlockState(doomed.pos).is(doomed.block);
		}
		LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(doomed.pos.getX()),
			SectionPos.blockToSectionCoord(doomed.pos.getZ()));
		return chunk != null && chunk.getBlockState(doomed.pos).is(doomed.block);
	}

	// --- Destruction ------------------------------------------------------------------------------------------------------------

	/**
	 * Bloc du monde détruit comme un minage sans outil : butin (sauf {@code drops} faux), contenu des conteneurs, particules, son,
	 * {@code AFTER}. Sans expérience (minerais, 2026-10-28) : les armes n'en donnent pas, comme une explosion sans joueur
	 * ({@link BlockExperience}). Le retrait efface l'usure du chunk et la fissure (mixin M11).
	 */
	private static boolean destroyWorld(ServerLevel level, Doomed doomed) {
		if (!stillThere(level, doomed)) {
			return false;
		}
		BlockPos pos = doomed.pos;
		BlockState state = level.getBlockState(pos);
		BlockEntity blockEntity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
		sendWorldCrack(level, pos, -1);
		boolean drops = doomed.drops || state.is(BlockTags.SHULKER_BOXES);
		if (!BlockExperience.withoutExperience(() -> level.destroyBlock(pos, drops, doomed.shooter.attacker(level)))) {
			return false;
		}
		PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(level, doomed.shooter.agent(level), pos, state, blockEntity);
		return true;
	}

	/**
	 * Bloc de vaisseau détruit par les armes, comme la casse à la main d'un bloc de bord : butin complet, sauf {@code drops} faux
	 * (flammes) pour un autre bloc qu'une boîte de Shulker, qui le lâche toujours (relecture des lots B) : son contenu n'existe que
	 * dans son objet, qu'une flamme sans butin ferait disparaître.
	 */
	private static boolean destroyShipByWeapon(ServerLevel level, Doomed doomed) {
		ShipEntity ship = doomed.ship;
		if (ship == null || !stillThere(level, doomed)) {
			return false;
		}
		BlockState state = ship.getBlockState(doomed.pos);
		LootMode mode = doomed.drops || state.is(BlockTags.SHULKER_BOXES) ? LootMode.FULL : LootMode.NONE;
		return destroyShipBlock(level, ship, doomed.pos, state, doomed.shooter, mode, level.getRandom());
	}

	/**
	 * Retire le bloc vanilla local {@code local} du vaisseau : contenu d'un conteneur, puis livre d'un pupitre et aliments d'un feu de
	 * camp ({@link HeldContents}), toujours lâchés au bloc ; puis butin selon {@code mode}, calculé avec la block entity vidée, comme
	 * {@code ShipInteractionService} (pas de double contenu) :
	 * <ul>
	 *   <li>{@link LootMode#FULL} : la table du bloc ;</li>
	 *   <li>{@link LootMode#SALVAGE} (choc) : chaque pile à {@link ConstructionSettings#destroySalvageRatio} en moyenne
	 *       ({@link ConstructionRules#stochasticRound}) ; une boîte de Shulker est gardée entière à ce taux (elle tombe avec son
	 *       contenu), sinon vidée : son contenu tombe, rien n'est perdu ; de même pour toute pile du butin qui porte un contenu
	 *       ({@link HeldContents#salvage}) ;</li>
	 *   <li>{@link LootMode#NONE}, ou règle {@code doTileDrops} fausse : contenu seulement (une boîte de Shulker est vidée).</li>
	 * </ul>
	 * Retrait par {@link ShipEntity#setBlockState} (usure et fissure effacées, scission éventuelle). Avec un tireur (armes) : particules
	 * et son de casse à la position monde, puis {@code AFTER} ; sans (choc) : rien de plus.
	 */
	private static boolean destroyShipBlock(ServerLevel level, ShipEntity ship, BlockPos local, BlockState state, @Nullable Shooter shooter,
		LootMode mode, RandomSource random) {
		GridContext context = ship.gridContext();
		if (context == null || state.isAir()) {
			return false;
		}
		BlockPos worldPos = ShipProtection.worldPos(ship, local);
		BlockEntity blockEntity = ship.blockEntityAt(local);
		boolean loot = mode != LootMode.NONE && level.getGameRules().get(GameRules.BLOCK_DROPS);
		boolean shulker = state.is(BlockTags.SHULKER_BOXES);
		double ratio = ConstructionSettings.destroySalvageRatio;
		// Boîte de Shulker : son contenu part dans son objet (butin) ; vidée seulement si l'objet ne tombe pas, pour ne rien perdre.
		boolean keepShulker = loot && shulker && (mode != LootMode.SALVAGE || random.nextDouble() < ratio);
		if (blockEntity instanceof Container container && !keepShulker) {
			// Jamais removeItem sur une block entity sans niveau (tourne-disque qui joue : plantage du tick ; HeldContents).
			for (ItemStack stack : HeldContents.takeContainer(container)) {
				context.dropOrGive(local, stack, null);
			}
		}
		if (blockEntity != null) {
			// Livre d'un pupitre, aliments d'un feu de camp (audit du 2026-12-05, 3.B1) : lâchés comme un contenu, et non plus perdus.
			for (ItemStack stack : HeldContents.take(blockEntity)) {
				context.dropOrGive(local, stack, null);
			}
			if (blockEntity instanceof ShipFurnace furnace) {
				furnace.releaseExperience(level, null);
			}
		}
		if (loot && (!shulker || keepShulker)) {
			for (ItemStack drop : Block.getDrops(state, level, worldPos, blockEntity, shooter == null ? null : shooter.attacker(level), ItemStack.EMPTY)) {
				if (mode == LootMode.SALVAGE && !shulker) {
					// Pile qui porte un contenu (objet d'un bloc d'un autre mod, sac) : comme une boîte de Shulker (revue M3).
					HeldContents.salvage(drop, ratio, random, stack -> context.dropOrGive(local, stack, null));
				} else {
					context.dropOrGive(local, drop, null);
				}
			}
		}
		ship.setBlockState(local, Blocks.AIR.defaultBlockState());
		if (shooter != null) {
			level.levelEvent(LevelEvent.PARTICLES_DESTROY_BLOCK, worldPos, Block.getId(state));
			ShipProtection.afterBreak(shooter.agent(level), ship, local, state, blockEntity);
		}
		return true;
	}

	// --- Fissures ---------------------------------------------------------------------------------------------------------------

	private static void sendCrack(ServerLevel level, @Nullable ShipEntity ship, BlockPos pos, int stage) {
		if (ship == null) {
			sendWorldCrack(level, pos, stage);
		} else {
			sendShipCrack(ship, pos, stage);
		}
	}

	/** Étape de fissure {@code stage} (−1 : effacée) du bloc du monde {@code pos}, aux joueurs proches (paquet vanilla). */
	private static void sendWorldCrack(ServerLevel level, BlockPos pos, int stage) {
		level.destroyBlockProgress(VanillaWear.crackId(WORLD, pos.asLong()), pos.immutable(), stage);
	}

	/** Étape de fissure {@code stage} (−1 : effacée) du bloc local {@code local}, aux joueurs qui suivent le vaisseau. */
	private static void sendShipCrack(ShipEntity ship, BlockPos local, int stage) {
		if (ship.isRemoved()) {
			return;
		}
		ShipBreakProgressPayload payload = new ShipBreakProgressPayload(ship.getId(), VanillaWear.crackId(ship.getId(), local.asLong()),
			local.immutable(), stage);
		for (ServerPlayer observer : PlayerLookup.tracking(ship)) {
			if (ServerPlayNetworking.canSend(observer, ShipBreakProgressPayload.TYPE)) {
				ServerPlayNetworking.send(observer, payload);
			}
		}
	}

	/**
	 * Le bloc local {@code local} du vaisseau a perdu son usure (autre bloc, retrait, départ vers un autre vaisseau) : sa destruction
	 * en attente est oubliée et sa fissure effacée chez les joueurs ({@code ShipEntity}).
	 */
	public static void clearShipCrack(ShipEntity ship, BlockPos local) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return;
		}
		Memory memory = LEVELS.get(level);
		if (memory != null) {
			memory.shipDoomed.remove(new Key(ship.getId(), local));
		}
		sendShipCrack(ship, local, -1);
	}

	/** Fissures des blocs usés {@code positions} du vaisseau (blocs arrivés par une fusion), aux joueurs qui le suivent. */
	public static void sendShipCracks(ShipEntity ship, Collection<BlockPos> positions) {
		for (BlockPos local : positions) {
			int stage = VanillaWear.stage(ship.getVanillaWear(local));
			if (stage >= 0) {
				sendShipCrack(ship, local, stage);
			}
		}
	}

	/** Mixin M11 : l'usure du bloc du monde {@code pos} vient d'être retirée (bloc changé) ; destruction en attente oubliée, fissure effacée. */
	public static void onWorldWearPurged(ServerLevel level, BlockPos pos) {
		Memory memory = LEVELS.get(level);
		if (memory != null) {
			memory.worldDoomed.remove(new Key(WORLD, pos));
			memory.worldCrackSent.remove(pos.asLong());
		}
		sendWorldCrack(level, pos, -1);
	}

	/**
	 * Début du suivi d'un vaisseau par un joueur : les fissures de ses blocs usés ({@link #trackingCracks}) sont mises en file, envoyées
	 * par lots en fin de tick du serveur ({@link #sendPendingCracks}).
	 */
	public static void queueTrackingCracks(ShipEntity ship, ServerPlayer player) {
		if (ship.getStorage().vanillaWearCount() == 0) {
			return;
		}
		List<ShipCrack> cracks = trackingCracks(ship);
		if (cracks.isEmpty()) {
			return;
		}
		ArrayDeque<PendingCrack> queue = PENDING_CRACKS.computeIfAbsent(player, key -> new ArrayDeque<>());
		for (ShipCrack crack : cracks) {
			queue.add(new PendingCrack(ship, crack.local()));
		}
	}

	/** Fin du suivi (vaisseau hors de vue, retiré, joueur parti) : ses fissures encore en file pour ce joueur sont oubliées. */
	public static void dropTrackingCracks(ShipEntity ship, ServerPlayer player) {
		ArrayDeque<PendingCrack> queue = PENDING_CRACKS.get(player);
		if (queue != null && queue.removeIf(pending -> pending.ship() == ship) && queue.isEmpty()) {
			PENDING_CRACKS.remove(player);
		}
	}

	/** Fin de tick du serveur : au plus {@link WeaponSettings#crackSendsPerTick} fissures en file par joueur, étape relue à l'envoi. */
	private static void sendPendingCracks() {
		if (PENDING_CRACKS.isEmpty()) {
			return;
		}
		int perTick = Math.max(1, WeaponSettings.crackSendsPerTick);
		for (Iterator<Map.Entry<ServerPlayer, ArrayDeque<PendingCrack>>> it = PENDING_CRACKS.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<ServerPlayer, ArrayDeque<PendingCrack>> entry = it.next();
			ServerPlayer player = entry.getKey();
			ArrayDeque<PendingCrack> queue = entry.getValue();
			if (player.isRemoved() || player.hasDisconnected()) {
				it.remove();
				continue;
			}
			boolean canSend = ServerPlayNetworking.canSend(player, ShipBreakProgressPayload.TYPE);
			for (int sent = 0; sent < perTick && !queue.isEmpty(); sent++) {
				PendingCrack pending = queue.poll();
				ShipEntity ship = pending.ship();
				int stage = ship.isRemoved() ? -1 : VanillaWear.stage(ship.getVanillaWear(pending.local()));
				if (canSend && stage >= 0) {
					ServerPlayNetworking.send(player, new ShipBreakProgressPayload(ship.getId(), VanillaWear.crackId(ship.getId(),
						pending.local().asLong()), pending.local(), stage));
				}
			}
			if (queue.isEmpty()) {
				it.remove();
			}
		}
	}

	/** Tests : fissures encore en file pour le joueur {@code player}. */
	public static int pendingTrackingCracks(ServerPlayer player) {
		ArrayDeque<PendingCrack> queue = PENDING_CRACKS.get(player);
		return queue == null ? 0 : queue.size();
	}

	/**
	 * Fissures envoyées à un joueur qui commence à suivre le vaisseau : ses blocs usés, au plus {@link WeaponSettings#maxCracksSentPerShip},
	 * les plus usés d'abord.
	 */
	public static List<ShipCrack> trackingCracks(ShipEntity ship) {
		ShipBlockStorage storage = ship.getStorage();
		if (storage.vanillaWearCount() == 0) {
			return List.of();
		}
		record Worn(BlockPos local, float wear) {
		}
		List<Worn> worn = new ArrayList<>(storage.vanillaWearCount());
		storage.forEachVanillaWear((local, wear) -> worn.add(new Worn(local, wear)));
		int max = Math.max(0, WeaponSettings.maxCracksSentPerShip);
		if (worn.size() > max) {
			worn.sort(Comparator.comparingDouble((Worn entry) -> entry.wear()).reversed());
		}
		List<ShipCrack> cracks = new ArrayList<>(Math.min(max, worn.size()));
		for (int i = 0; i < worn.size() && cracks.size() < max; i++) {
			int stage = VanillaWear.stage(worn.get(i).wear());
			if (stage >= 0) {
				cracks.add(new ShipCrack(worn.get(i).local(), stage));
			}
		}
		return cracks;
	}

	// --- Mesures et tests -------------------------------------------------------------------------------------------------------

	/** Destructions en attente gardées dans ce niveau (monde et vaisseaux). */
	public static int tracked(ServerLevel level) {
		Memory memory = LEVELS.get(level);
		return memory == null ? 0 : memory.worldDoomed.size() + memory.shipDoomed.size();
	}

	/** Destructions en attente gardées dans ce niveau pour les blocs du vaisseau {@code ship}. */
	public static int tracked(ServerLevel level, ShipEntity ship) {
		Memory memory = LEVELS.get(level);
		if (memory == null) {
			return 0;
		}
		int count = 0;
		for (Doomed doomed : memory.shipDoomed.values()) {
			count += doomed.ship == ship ? 1 : 0;
		}
		return count;
	}

	/** Files des destructions de ce niveau (monde et vaisseaux). */
	public static int pending(ServerLevel level) {
		Memory memory = LEVELS.get(level);
		return memory == null ? 0 : memory.worldQueue.size() + memory.shipQueue.size();
	}

	/** Tick du dernier envoi de la fissure du bloc du monde {@code pos} encore retenu ({@code Long.MIN_VALUE} : aucun). */
	public static long worldCrackSentTick(ServerLevel level, BlockPos pos) {
		Memory memory = LEVELS.get(level);
		return memory == null ? Long.MIN_VALUE : memory.worldCrackSent.get(pos.asLong());
	}

	/** Points d'usure effectifs du bloc du monde {@code pos} : fraction (réparation comprise) × résistance du monde ; 0 s'il est intact. */
	public static float worldPoints(ServerLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		float resistance = resistance(state, level, pos);
		return resistance <= 0.0F ? 0.0F : WorldVanillaWearStore.effective(level, pos) * resistance;
	}

	/** Points d'usure du bloc local {@code local} du vaisseau {@code ship} : fraction × résistance à bord ; 0 s'il est intact. */
	public static float shipPoints(ServerLevel level, ShipEntity ship, BlockPos local) {
		BlockState state = ship.getBlockState(local);
		float resistance = shipResistance(state, new ShipBlockGetter(ship.getStorage()), local);
		return resistance <= 0.0F ? 0.0F : ship.getVanillaWear(local) * resistance;
	}

	/** Étape de fissure du bloc du monde {@code pos}, d'après son usure effective (−1 : aucune). */
	public static int worldStage(ServerLevel level, BlockPos pos) {
		return VanillaWear.stage(WorldVanillaWearStore.effective(level, pos));
	}

	/** Étape de fissure du bloc local {@code local} du vaisseau {@code ship}, d'après son usure (−1 : aucune). */
	public static int shipStage(ServerLevel level, ShipEntity ship, BlockPos local) {
		return VanillaWear.stage(ship.getVanillaWear(local));
	}

	/** Blocs usés gardés dans le chunk {@code chunk} (attachement {@code spacecraft:vanilla_wear} ; 0 s'il n'est pas chargé). */
	public static int worldWearCount(ServerLevel level, ChunkPos chunk) {
		return WorldVanillaWearStore.count(level, chunk.x(), chunk.z());
	}

	/** Tests : recule de {@code ticks} le dernier coup du bloc du monde {@code pos} (temps écoulé simulé) ; faux s'il n'est pas usé. */
	public static boolean backdateWorldWear(ServerLevel level, BlockPos pos, long ticks) {
		return WorldVanillaWearStore.backdate(level, pos, ticks);
	}

	/** Durée du dernier passage de fin de tick (ns : destructions) dans ce niveau. */
	public static long lastTickNanos(ServerLevel level) {
		Memory memory = LEVELS.get(level);
		return memory == null ? 0L : memory.lastTickNanos;
	}

	/** Blocs détruits par les armes depuis le démarrage du serveur (tous niveaux). */
	public static long broken() {
		return broken;
	}
}
