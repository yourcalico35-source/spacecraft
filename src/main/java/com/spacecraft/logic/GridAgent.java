package com.spacecraft.logic;

import com.mojang.authlib.GameProfile;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.grid.GridContext;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Agent serveur des actions automatiques (P9_DESIGN §4.5, D10) : un {@link FakePlayer} Fabric portant l'UUID du
 * propriétaire de la grille (recommandation de Fabric pour les mods de protection), nommé {@code [Grille <nom>]} ; sans
 * propriétaire, l'UUID par défaut de Fabric. Les mods de protection (claims) le consultent comme un joueur : un outil de
 * vaisseau ne fait que ce que son propriétaire pourrait faire. Son équipe vanilla est toujours nulle.
 *
 * <p><b>Sans propriétaire</b> (revue finale de P9) : sur un serveur multijoueur ({@link #ownerRequired}), un bloc sans
 * propriétaire ne fait aucun travail qui touche le monde ou le bien d'autrui (foreuse, meuleuse, soudeuse hors de sa grille,
 * dégâts des armes, actions sur un bloc qui a un propriétaire ; une base d'articulation ne rattache que des têtes sans
 * propriétaire) : l'UUID par défaut de Fabric est celui que bien des mods de protection autorisent en bloc.
 *
 * <p>Fabric réutilise l'instance par niveau et profil et ne la garde que par référence faible. Ne pas la conserver au-delà
 * de son usage : en général le tick courant ; un outil de vaisseau la garde pendant sa session d'utilisation pour éviter de
 * la reconstruire à chaque tick, et la relâche à l'arrêt, au retrait du bloc ou quand le propriétaire, le nom de la grille
 * ou le niveau changent ({@code ShipToolBlockEntity#agent}).
 */
public final class GridAgent {
	/**
	 * Faux joueurs rendus par {@link #fakePlayer} (références faibles : Fabric ne les garde pas non plus). Distingue l'agent du
	 * mod du faux joueur d'un autre mod, qui ne devient poseur de rien (audit du 2026-12-05, 2.B2). Thread du serveur.
	 */
	private static final Set<Player> AGENTS = Collections.newSetFromMap(new WeakHashMap<>());

	private GridAgent() {
	}

	/** Faux joueur du propriétaire {@code owner} (null : UUID par défaut de Fabric) pour une grille nommée {@code gridName}. */
	public static FakePlayer fakePlayer(ServerLevel level, @Nullable UUID owner, String gridName) {
		String clean = GpsNames.sanitize(gridName);
		String name = clean.isEmpty() ? "[Grille]" : "[Grille " + clean + "]";
		FakePlayer player = FakePlayer.get(level, new GameProfile(owner != null ? owner : FakePlayer.DEFAULT_UUID, name));
		AGENTS.add(player);
		return player;
	}

	/** Ce joueur est-il un agent de grille du mod ({@link #fakePlayer}), et pas le faux joueur d'un autre mod ? */
	public static boolean isAgent(Player player) {
		return player instanceof FakePlayer && AGENTS.contains(player);
	}

	/**
	 * Ce joueur peut-il devenir poseur (propriétaire) d'un bloc qu'il pose (audit du 2026-12-05, 2.B2 ; docs/OWNERSHIP.md §1) ?
	 * Un vrai joueur, ou l'agent d'une grille du mod qui a un propriétaire (soudeuse de vaisseau sur une projection : le
	 * propriétaire de la soudeuse). Le faux joueur d'un autre mod (déployeur, automate) et l'agent sans propriétaire (UUID par
	 * défaut de Fabric) ne possèdent rien : le bloc reste public.
	 */
	public static boolean mayOwnPlaced(Player player) {
		if (!(player instanceof FakePlayer)) {
			return true;
		}
		return isAgent(player) && !FakePlayer.DEFAULT_UUID.equals(player.getUUID());
	}

	/**
	 * Faux joueur qui agit pour le bloc {@code blockEntity} de la grille {@code context} : UUID du propriétaire effectif
	 * ({@link GridOwners}), placé au centre du bloc en coordonnées monde (certains mods de protection lisent la position).
	 */
	public static FakePlayer of(GridContext context, SEBlockEntity blockEntity) {
		ServerLevel level = (ServerLevel) context.level();
		FakePlayer player = fakePlayer(level, GridOwners.ownerOf(context, blockEntity), GridOwners.gridName(context));
		Vec3 at = context.toWorld(Vec3.atCenterOf(blockEntity.gridPos()));
		player.setPos(at.x, at.y, at.z);
		return player;
	}

	/**
	 * Un bloc doit-il avoir un propriétaire pour travailler hors de sa grille ? Oui sur un serveur multijoueur (serveur dédié,
	 * partie ouverte au réseau local, ou serveur dédié simulé par les tests) ; non en solo, où un vaisseau ancien ou assemblé
	 * par commande garde ses outils et ses armes. C'est aussi la règle qui réserve au multijoueur l'attribution des dégâts
	 * physiques de l'audit de sécurité du 2026-12-05 (lot A : suites d'un éperonnage, remorquage, coque en mouvement, souffles
	 * filtrés) : le solo garde les dégâts d'avant.
	 */
	public static boolean ownerRequired(@Nullable MinecraftServer server) {
		return server != null && !TestHooks.simulatedSingleplayer()
			&& (ownerRequired(server.isDedicatedServer(), server.isPublished()) || TestHooks.simulatedDedicatedServer());
	}

	/** Règle pure de {@link #ownerRequired(MinecraftServer)} (hors solo et serveur dédié simulés par les tests). */
	public static boolean ownerRequired(boolean dedicated, boolean published) {
		return dedicated || published;
	}

	/** Le bloc peut-il travailler hors de sa grille : il a un propriétaire, ou le serveur n'en exige pas ({@link #ownerRequired}) ? */
	public static boolean mayWorkOutside(GridContext context, SEBlockEntity blockEntity) {
		return GridOwners.ownerOf(context, blockEntity) != null || !ownerRequired(context.level().getServer());
	}
}
