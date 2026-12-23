package com.spacecraft.combat;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.core.TestHooks;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.StringRepresentable;
import org.jspecify.annotations.Nullable;

/**
 * Réglages serveur des armes (P9_DESIGN §8.1, D11, lot 4), posés au lot S. Statiques comme {@code ShipSettings} ; les règles de
 * jeu ({@link Rules} : mode et interrupteurs) se changent en jeu par {@code /spacecraft weapons} (administrateurs) et sont
 * gardées avec le monde ({@link WeaponSettingsData}) ; revenues aux valeurs par défaut à l'arrêt du serveur.
 * Par défaut ({@link Mode#AUTO}) les armes tirent en solo et sont inactives sur un serveur dédié ou une partie ouverte au
 * réseau local.
 */
public final class WeaponSettings {
	public enum Mode implements StringRepresentable {
		/** Actives en solo, inactives sur serveur dédié ou partie ouverte au réseau local. */
		AUTO,
		ON,
		OFF;

		public static final Codec<Mode> CODEC = StringRepresentable.fromEnum(Mode::values);

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	public static Mode mode = Mode.AUTO;
	/** Dégâts aux blocs de grille : vaisseaux et grilles statiques (stations). */
	public static boolean damageShips = true;
	/** Dégâts aux joueurs (en plus de la règle de jeu {@code pvp}). */
	public static boolean damagePlayers = true;
	/** L'équipage du tireur est touché. */
	public static boolean friendlyFire = true;
	/** Les missiles creusent le terrain. */
	public static boolean damageTerrain = false;
	public static boolean turretsTargetPlayers = false;
	public static boolean turretsTargetShips = false;
	/**
	 * Revue finale (I5) : sur un serveur multijoueur, les armes blessent les entités vivantes qui ne sont ni des monstres ni
	 * des joueurs (animaux, villageois, présentoirs). Faux par défaut ; en solo, toujours (sous les protections du monde).
	 */
	public static boolean damagePassiveEntities = false;
	/** Plafonds par niveau. */
	public static int maxBullets = 2_048;
	public static int maxMissiles = 128;
	/** Remplissage de l'emplacement de munitions depuis les convoyeurs (ticks). */
	public static int ammoPullInterval = 10;
	/** Recherche de cible d'une tourelle (ticks, étalée par bloc). */
	public static int turretSearchInterval = 10;
	/** Tirs envoyés aux clients : rayon autour de la bouche (blocs) et nombre au plus par paquet. */
	public static double fireBroadcastRange = 128.0;
	public static int fireBroadcastMax = 64;
	/** Orientation des tourelles du monde envoyée aux joueurs à moins de ce rayon (blocs). */
	public static double turretBroadcastRange = 96.0;
	/**
	 * Dégâts des armes aux blocs vanilla ({@link VanillaBlockDamage}) : points d'arme par point de dureté vanilla jusqu'au coude
	 * {@link #blockHardnessKnee}, puis {@link #blockPointsBeyondKnee} par point au-delà, au moins {@link #blockMinPoints}. Avec la
	 * gatling (30 points, 10 coups/s) : terre 85 points (0,2 s), pierre 255 (0,8 s), planches 340 (1,1 s), ardoise des abîmes
	 * 510 (1,6 s), bloc de fer 850, obsidienne 3 325 (11 s) ; armures légère 200 et lourde 660. Blocs du monde seulement : à bord, la
	 * résistance est de plus plafonnée ({@link VanillaBlockSettings#SHIP_MAX_POINTS}, {@link #shipVanillaReferenceMassKg}).
	 */
	public static double blockPointsPerHardness = 170.0;
	public static double blockHardnessKnee = 5.0;
	public static double blockPointsBeyondKnee = 55.0;
	public static double blockMinPoints = 1.0;
	/**
	 * Sans coup pendant ce délai (ticks), l'usure d'un bloc vanilla <b>du monde</b> commence à se réparer, jusqu'à zéro en
	 * {@link VanillaBlockSettings#WORLD_RECOVERY_SECONDS} (réglage serveur, 1 h par défaut). À bord, jamais de réparation.
	 */
	public static int blockRecoveryDelayTicks = 60;
	/**
	 * Masse de l'armure légère (kg), référence du plafond à bord ({@link VanillaResistance#shipPoints}) : un bloc vanilla embarqué de
	 * cette masse ou plus lourd reçoit au plus {@link VanillaBlockSettings#SHIP_MAX_POINTS}, un plus léger d'autant moins.
	 */
	public static double shipVanillaReferenceMassKg = 500.0;
	/**
	 * Blocs vanilla à détruire gardés au plus par niveau : autant pour le monde que pour les blocs de bord (plafonds séparés, revue du
	 * chantier vanilla-armor M2) ; au-delà, le bloc reste usé à fond et cède au coup suivant.
	 */
	public static int maxDamagedBlocks = 4_096;
	/**
	 * Blocs vanilla usés gardés au plus par chunk du monde (attachement {@code spacecraft:vanilla_wear}) ; au-delà, les entrées réparées
	 * sont retirées d'abord, puis les moins usées, un huitième du plafond d'un coup.
	 */
	public static int maxWornBlocksPerChunk = 512;
	/**
	 * Fissures envoyées au plus à un joueur qui commence à suivre un vaisseau (les blocs les plus usés d'abord) : le plafond par vaisseau
	 * du client ({@link ShipCrackCache#DEFAULT_MAX_PER_SHIP}), qui ne garderait pas les autres.
	 */
	public static int maxCracksSentPerShip = 256;
	/** Ces fissures partent par lots : au plus ce nombre par joueur et par tick (256 fissures : 4 ticks). */
	public static int crackSendsPerTick = 64;
	/** Blocs vanilla détruits par les armes au plus par niveau et par tick ; les autres attendent le tick suivant. */
	public static int maxBlockBreaksPerTick = 16;
	/** Explosions de blocs volatils détruits par les armes ({@link WeaponBlasts}), au plus par niveau et par tick. */
	public static int maxBlastsPerTick = 4;

	private WeaponSettings() {
	}

	/** Les armes peuvent-elles tirer sur ce serveur ? */
	public static boolean active(MinecraftServer server) {
		return active(server.isDedicatedServer() || TestHooks.simulatedDedicatedServer(), server.isPublished());
	}

	/** Règle pure de {@link #active(MinecraftServer)} selon le réglage courant. */
	public static boolean active(boolean dedicated, boolean published) {
		return switch (mode) {
			case ON -> true;
			case OFF -> false;
			case AUTO -> !dedicated && !published;
		};
	}

	/** Règles de jeu des armes (mode et interrupteurs) : instantané, sauvegarde avec le monde, commandes. */
	public record Rules(Mode mode, boolean damageShips, boolean damagePlayers, boolean friendlyFire, boolean damageTerrain,
		boolean turretsTargetPlayers, boolean turretsTargetShips, boolean damagePassiveEntities) {
		public static final Rules DEFAULTS = new Rules(Mode.AUTO, true, true, true, false, false, false, false);
		public static final Codec<Rules> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Mode.CODEC.optionalFieldOf("mode", DEFAULTS.mode()).forGetter(Rules::mode),
			Codec.BOOL.optionalFieldOf("damage_ships", DEFAULTS.damageShips()).forGetter(Rules::damageShips),
			Codec.BOOL.optionalFieldOf("damage_players", DEFAULTS.damagePlayers()).forGetter(Rules::damagePlayers),
			Codec.BOOL.optionalFieldOf("friendly_fire", DEFAULTS.friendlyFire()).forGetter(Rules::friendlyFire),
			Codec.BOOL.optionalFieldOf("damage_terrain", DEFAULTS.damageTerrain()).forGetter(Rules::damageTerrain),
			Codec.BOOL.optionalFieldOf("turrets_target_players", DEFAULTS.turretsTargetPlayers()).forGetter(Rules::turretsTargetPlayers),
			Codec.BOOL.optionalFieldOf("turrets_target_ships", DEFAULTS.turretsTargetShips()).forGetter(Rules::turretsTargetShips),
			Codec.BOOL.optionalFieldOf("damage_passive_entities", DEFAULTS.damagePassiveEntities()).forGetter(Rules::damagePassiveEntities)
		).apply(instance, Rules::new));

		/*
		 * Ancienne règle « respect_ship_protection » (retirée le 2026-10-21 : la propriété ne protège plus contre la destruction,
		 * docs/OWNERSHIP.md) : un monde qui l'a gardée la relit sans erreur, le champ inconnu est ignoré par le codec.
		 */

		/** Règle {@code name} (nom de commande) changée, ou null si le nom est inconnu. */
		public @Nullable Rules with(String name, boolean value) {
			return switch (name) {
				case "damage_ships" -> new Rules(mode, value, damagePlayers, friendlyFire, damageTerrain, turretsTargetPlayers, turretsTargetShips,
					damagePassiveEntities);
				case "damage_players" -> new Rules(mode, damageShips, value, friendlyFire, damageTerrain, turretsTargetPlayers, turretsTargetShips,
					damagePassiveEntities);
				case "friendly_fire" -> new Rules(mode, damageShips, damagePlayers, value, damageTerrain, turretsTargetPlayers, turretsTargetShips,
					damagePassiveEntities);
				case "damage_terrain" -> new Rules(mode, damageShips, damagePlayers, friendlyFire, value, turretsTargetPlayers, turretsTargetShips,
					damagePassiveEntities);
				case "turrets_target_players" -> new Rules(mode, damageShips, damagePlayers, friendlyFire, damageTerrain, value, turretsTargetShips,
					damagePassiveEntities);
				case "turrets_target_ships" -> new Rules(mode, damageShips, damagePlayers, friendlyFire, damageTerrain, turretsTargetPlayers, value,
					damagePassiveEntities);
				case "damage_passive_entities" -> new Rules(mode, damageShips, damagePlayers, friendlyFire, damageTerrain, turretsTargetPlayers,
					turretsTargetShips, value);
				default -> null;
			};
		}

		public Rules withMode(Mode mode) {
			return new Rules(mode, damageShips, damagePlayers, friendlyFire, damageTerrain, turretsTargetPlayers, turretsTargetShips,
				damagePassiveEntities);
		}

		/** Valeur de la règle {@code name}, ou null si le nom est inconnu. */
		public @Nullable Boolean get(String name) {
			return switch (name) {
				case "damage_ships" -> damageShips;
				case "damage_players" -> damagePlayers;
				case "friendly_fire" -> friendlyFire;
				case "damage_terrain" -> damageTerrain;
				case "turrets_target_players" -> turretsTargetPlayers;
				case "turrets_target_ships" -> turretsTargetShips;
				case "damage_passive_entities" -> damagePassiveEntities;
				default -> null;
			};
		}

		/** Noms des interrupteurs, dans l'ordre d'affichage. */
		public static final List<String> NAMES = List.of("damage_ships", "damage_players", "friendly_fire", "damage_terrain",
			"turrets_target_players", "turrets_target_ships", "damage_passive_entities");
	}

	/** Règles courantes. */
	public static Rules rules() {
		return new Rules(mode, damageShips, damagePlayers, friendlyFire, damageTerrain, turretsTargetPlayers, turretsTargetShips,
			damagePassiveEntities);
	}

	/** Applique des règles (chargement du monde, commande, tests). */
	public static void apply(Rules rules) {
		mode = rules.mode();
		damageShips = rules.damageShips();
		damagePlayers = rules.damagePlayers();
		friendlyFire = rules.friendlyFire();
		damageTerrain = rules.damageTerrain();
		turretsTargetPlayers = rules.turretsTargetPlayers();
		turretsTargetShips = rules.turretsTargetShips();
		damagePassiveEntities = rules.damagePassiveEntities();
	}
}
