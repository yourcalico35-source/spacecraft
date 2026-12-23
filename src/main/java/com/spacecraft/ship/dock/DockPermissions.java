package com.spacecraft.ship.dock;

import com.spacecraft.access.AccessRules;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Droits d'amarrage (propriétaire des vaisseaux, {@link ShipOwnership}, et mods de protection, {@link ShipProtection}).
 * Verrouiller lie deux grilles et partage leurs réseaux (objets, gaz, énergie) : c'est une modification des deux.
 * <ul>
 *   <li><b>Verrouiller</b> (clic, touche) : le joueur doit pouvoir modifier chaque vaisseau concerné ; pour un connecteur
 *       du monde, avoir accès à son poseur ({@link AccessRules#mayAccess} : allié ou opérateur ; connecteur public : tous) et
 *       l'accord des mods de protection à sa position (audit du 2026-12-05, 2.M1).</li>
 *   <li><b>Patins, touche P</b> ({@link #manualGearLock}) : droit de modifier le vaisseau du patin ; construction touchée d'un
 *       autre équipage : saisie (remorquage), par la touche d'un vrai pilote seulement, sous la règle « casser les biens
 *       d'autrui », si le vaisseau touché n'est ni la tête d'une articulation, ni ancré, ni amarré, si le remorqueur n'est pas
 *       lui-même saisi, sans étranger à bord hors PvP, et si les protections du monde le permettent.</li>
 *   <li><b>Déverrouiller</b> : il suffit de pouvoir modifier l'un des deux vaisseaux (on libère toujours le sien) ; pour un
 *       lien avec un connecteur du monde, avoir accès à ce connecteur suffit aussi (son poseur libère son connecteur). Verrou de
 *       patin posé à la main, vu du pont touché : seul qui peut modifier le vaisseau du patin le libère (le vaisseau saisi
 *       s'arrache par la force, {@link GearBreakaway}).</li>
 *   <li><b>Verrouillage automatique</b> (connecteurs, patins) : chaque grille doit y consentir ; un vaisseau saisi ne consent à
 *       rien ({@link #grabbed}).
 *     <ul>
 *       <li>Vaisseau : son propre connecteur en verrouillage automatique (connecteurs seulement), ou {@link #crewConsents} : sans
 *           propriétaire, il consent ; deux propriétaires, alliés ; l'autre vaisseau sans propriétaire, seulement si un pilote
 *           aux commandes du groupe de ce vaisseau public pourrait le verrouiller à la main ({@link ShipOwnership#mayModify}) —
 *           un vaisseau public piloté par un étranger ne s'accroche plus à un vaisseau possédé, et le pilote du vaisseau possédé
 *           ne consent pas pour autant à tout vaisseau public qui le touche (audit du 2026-12-05, 2.C1).</li>
 *       <li>Connecteur du monde ({@link #worldConsents}) : public, il consent si les mods de protection laissent l'agent du
 *           propriétaire du vaisseau s'en servir ; sinon seulement envers un allié de son poseur (vaisseau d'un allié, ou
 *           vaisseau public piloté par un allié), même en verrouillage automatique (2.M1, 4.M5).</li>
 *     </ul></li>
 * </ul>
 * Protection inactive ({@link ShipOwnership#protectionActive}) : tout est permis (mods de protection mis à part).
 *
 * <p><b>Partage des réseaux</b> (docs/OWNERSHIP.md) : deux connecteurs verrouillés, ou une base et une tête d'articulation, ne
 * partagent leurs convoyeurs et leur gaz ({@code GridLinkTable.Pair#conveyors}) que si les deux côtés sont alliés ou que l'un est
 * public ({@link #sharesNetworks}) ; l'amarrage d'un non-allié tient physiquement et partage l'énergie, mais aucun objet ni
 * aucun gaz ne passe (le transfert Vider/Recevoir a ses propres droits, {@code ConnectorTransfer}).
 */
final class DockPermissions {
	private DockPermissions() {
	}

	/** Le joueur peut-il verrouiller ces deux connecteurs ? */
	static boolean mayLock(ServerPlayer player, ConnectorEnd a, ConnectorEnd b) {
		return mayLockGrid(player, a) && mayLockGrid(player, b);
	}

	private static boolean mayLockGrid(ServerPlayer player, ConnectorEnd end) {
		if (end.ship() != null) {
			return ShipOwnership.mayModify(player, end.ship());
		}
		return mayUseWorldConnector(player, end.blockEntity()) && allowWorldUse(player, end.pos());
	}

	/**
	 * Le joueur a-t-il droit au connecteur du monde {@code connector} : accès à son poseur (allié, opérateur ; connecteur public
	 * ou protection inactive : tout le monde) ? Un automate (faux joueur : agent d'une grille, programme, minuterie) n'a pas
	 * d'équipe vanilla : son UUID, celui du propriétaire de sa grille, est comparé à celui du poseur
	 * ({@link AccessRules#ownersAllied}) — l'automate d'un allié du poseur garde l'accès.
	 */
	static boolean mayUseWorldConnector(ServerPlayer player, ConnectorBlockEntity connector) {
		if (player instanceof FakePlayer && connector.getLevel() != null) {
			return AccessRules.ownersAllied(connector.getLevel(), player.getUUID(), null, connector.placer(), connector.placerName());
		}
		return AccessRules.mayAccess(player, connector.placer(), connector.placerName());
	}

	/** Verrou de patin posé avec P : mode accordé, ou refus (message de la barre d'action). */
	record GearGrant(DockLink.@Nullable LockMode mode, @Nullable Component refusal) {
		static GearGrant refused(Component refusal) {
			return new GearGrant(null, refusal);
		}
	}

	/**
	 * Touche P sur un patin de {@code gearShip} au contact du bloc local {@code touched} de {@code carrier} (remorquage, P8_DESIGN
	 * §5.6, §5.10). Il faut toujours le droit de modifier le vaisseau du patin. Le vaisseau touché vient avec sa construction
	 * articulée ({@link GrabScope}).
	 * <ul>
	 *   <li>Le joueur peut modifier toute la construction touchée : verrou posé à la main ({@link DockLink.LockMode#MANUAL}), sans
	 *       autre condition (sa station, une station publique, un vaisseau public), claims mis à part.</li>
	 *   <li>Sinon, saisie ({@link DockLink.LockMode#GRAB}), refusée dans l'ordre : demande qui n'est pas la touche P d'un vrai pilote
	 *       ({@code mayGrab} faux : automate, action {@code lock_toggle} ; revue I2) ; vaisseau touché tête d'une articulation, ou
	 *       construction qui n'est pas un arbre de têtes sous lui ({@link GrabScope#carried} ; revue C1) ; un membre possédé que
	 *       la règle « casser les biens d'autrui » protège ({@link AccessRules#mayBreakShip}, chacun) ; remorqueur lui-même tenu
	 *       par une prise qu'il ne peut pas libérer ({@link #captiveFor} ; revue I1) ; membre ancré, groupe statique, autre lien
	 *       que les patins de ce remorqueur ({@link #grabbable}) ; joueur à bord hors de l'équipage du remorqueur sans PvP
	 *       ({@link #occupiedRefusal} ; revue I4). La propriété ne change pas.</li>
	 *   <li>{@code checkClaims} : vaisseau qui deviendrait mobile ({@link #movable}) avec un membre dont le joueur n'est pas de
	 *       l'équipage (public compris) : mode aventure, protection du point d'apparition, bordure et mods de protection
	 *       ({@link #claimsAllow}) au bloc touché et au centre de masse de chaque membre emporté ; saisie : aussi comme une casse
	 *       ({@code PlayerBlockBreakEvents.BEFORE} ; revue I3).</li>
	 * </ul>
	 * Le tri des contacts de la touche se fait sans {@code checkClaims} ; ils ne sont vérifiés qu'au moment de saisir.
	 */
	static GearGrant manualGearLock(ServerPlayer player, ShipEntity gearShip, ShipEntity carrier, BlockPos touched, boolean mayGrab,
			boolean checkClaims) {
		if (!ShipOwnership.mayModify(player, gearShip)) {
			return GearGrant.refused(Component.translatable(DENIED, ShipOwnership.ownerLabel(gearShip)));
		}
		Function<UUID, @Nullable ShipEntity> resolve = GrabScope.resolver(carrier);
		List<ShipEntity> joined = GrabScope.joined(carrier, resolve);
		ShipEntity foreign = null;
		for (ShipEntity member : joined) {
			if (!ShipOwnership.mayModify(player, member)) {
				foreign = member;
				break;
			}
		}
		if (foreign == null) {
			if (grabbedApart(gearShip, carrier)) {
				// Verrou à la main entre une construction saisie et un vaisseau qui n'en est pas (contre-revue) : le remorqueur
				// l'emporterait sans les contrôles de la saisie.
				return GearGrant.refused(Component.translatable(GRAB_NO_DOCK));
			}
			if (checkClaims && movable(carrier) && joined.stream().anyMatch(member -> !ShipOwnership.isCrew(player, member))
				&& !claimsAllow(player, carrier, touched, joined, false)) {
				return GearGrant.refused(Component.translatable("message.spacecraft.dock.grab_protected"));
			}
			return new GearGrant(DockLink.LockMode.MANUAL, null);
		}
		if (!mayGrab) {
			return GearGrant.refused(Component.translatable(DENIED, ShipOwnership.ownerLabel(foreign)));
		}
		List<ShipEntity> carried = GrabScope.carried(carrier, resolve);
		if (carried == null) {
			return GearGrant.refused(Component.translatable("message.spacecraft.dock.grab_joint"));
		}
		for (ShipEntity member : carried) {
			if (!ShipOwnership.mayModify(player, member) && !AccessRules.mayBreakShip(player, member)) {
				return GearGrant.refused(Component.translatable(DENIED, ShipOwnership.ownerLabel(member)));
			}
		}
		List<ShipEntity> tow = GrabScope.joined(gearShip, resolve);
		if (captiveFor(player, tow, resolve)) {
			return GearGrant.refused(Component.translatable("message.spacecraft.dock.grab_captive"));
		}
		if (!grabbable(carried, tow)) {
			return GearGrant.refused(Component.translatable("message.spacecraft.dock.grab_docked"));
		}
		Component occupied = occupiedRefusal(carried, gearShip);
		if (occupied != null) {
			return GearGrant.refused(occupied);
		}
		if (checkClaims && !claimsAllow(player, carrier, touched, carried, true)) {
			return GearGrant.refused(Component.translatable("message.spacecraft.dock.grab_protected"));
		}
		return new GearGrant(DockLink.LockMode.GRAB, null);
	}

	/**
	 * Construction du remorqueur ({@code tow}) tenue par un verrou de patin posé à la main que {@code player} ne peut pas libérer
	 * (vaisseau du patin qu'il ne peut pas modifier, ou pas chargé) ? Le vaisseau saisi ne saisit pas son remorqueur en retour, ni au
	 * même tick (groupes pas encore recomposés), ni après (revue I1).
	 */
	static boolean captiveFor(ServerPlayer player, List<ShipEntity> tow, Function<UUID, @Nullable ShipEntity> resolve) {
		for (ShipEntity member : tow) {
			for (DockLink link : member.dock().links()) {
				if (GearLinks.isHeldDeck(member, link)) {
					ShipEntity pad = resolve.apply(link.other().shipOrNull());
					if (pad == null || !ShipOwnership.mayModify(player, pad)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * La construction {@code carried} (vaisseau touché et ses têtes) peut-elle être emportée par le remorqueur de construction
	 * {@code tow} ? Aucun membre dans le remorqueur, ancré ou dans un groupe statique (station, retenu, relié au monde) ; leurs
	 * seuls liens : leurs articulations (déjà vues par {@link GrabScope#carried}) et, côté pont, les patins de ce remorqueur
	 * (plusieurs patins posés du même appui, ou un patin ajouté à la prise). Un lien de patin côté patin (le vaisseau touché tient
	 * lui-même quelque chose), un connecteur, ou le patin d'un autre vaisseau : refus (revue I1).
	 */
	static boolean grabbable(List<ShipEntity> carried, List<ShipEntity> tow) {
		for (ShipEntity member : carried) {
			if (tow.contains(member) || member.isAnchored()) {
				return false;
			}
			ShipCluster cluster = member.dock().cluster();
			if (cluster != null && !cluster.isDynamic()) {
				return false;
			}
			for (DockLink link : member.dock().links()) {
				if (link.kind() == DockLink.Kind.JOINT) {
					continue;
				}
				UUID other = link.other().shipOrNull();
				boolean ownTow = link.kind() == DockLink.Kind.GEAR && !GearLinks.isPadSide(member, link) && other != null
					&& tow.stream().anyMatch(ship -> ship.getUUID().equals(other));
				if (!ownTow) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Joueur à bord de la construction saisie hors de l'équipage du remorqueur ({@link #strangerAboard}), alors que le PvP est
	 * coupé ({@link #pvpAllowed}) : refus « occupé » (revue I4) ; sinon null. Une épave vide se saisit toujours ; avec le PvP, un
	 * vaisseau occupé aussi (l'équipage saisi est prévenu et peut s'arracher). Après la saisie, la même règle relâche la prise dès
	 * qu'un tel joueur monte à bord ({@link GearBreakaway}, contre-revue).
	 */
	static @Nullable Component occupiedRefusal(List<ShipEntity> carried, ShipEntity gearShip) {
		if (!(gearShip.level() instanceof ServerLevel level) || pvpAllowed(level)) {
			return null;
		}
		return strangerAboard(level, carried, aboard -> ShipOwnership.isCrew(aboard, gearShip)) == null ? null
			: Component.translatable("message.spacecraft.dock.grab_occupied");
	}

	/** PvP possible : règle de jeu {@code pvp} et règle des armes {@link WeaponSettings#damagePlayers}. */
	static boolean pvpAllowed(ServerLevel level) {
		return level.isPvpAllowed() && WeaponSettings.damagePlayers;
	}

	/**
	 * Premier joueur vivant à bord d'un des vaisseaux {@code members} (assis à l'un de leurs postes, ou attaché à leur coque : debout,
	 * marchant, sauf restauration en cours) que {@code crew} n'accepte pas, ou null ; un seul parcours des joueurs du niveau. Un
	 * joueur n'est jamais « porté » : {@code CarriedEntities} n'embarque ni joueur ni créature montée (motif {@code PASSENGER}).
	 */
	static @Nullable ServerPlayer strangerAboard(ServerLevel level, List<ShipEntity> members, Predicate<ServerPlayer> crew) {
		Set<Integer> ids = new HashSet<>();
		for (ShipEntity member : members) {
			ids.add(member.getId());
		}
		for (ServerPlayer player : level.players()) {
			if (!player.isAlive()) {
				continue;
			}
			boolean aboard = player.getVehicle() instanceof ShipEntity seat && ids.contains(seat.getId())
				|| ServerShipAttachments.shipOf(player) instanceof ShipEntity hull && ids.contains(hull.getId());
			if (aboard && !crew.test(player)) {
				return player;
			}
		}
		return null;
	}

	/** Le vaisseau touché deviendrait-il mobile en étant verrouillé : ni ancré ni membre d'un groupe statique ? */
	static boolean movable(ShipEntity carrier) {
		if (carrier.isAnchored()) {
			return false;
		}
		ShipCluster cluster = carrier.dock().cluster();
		return cluster == null || cluster.isDynamic();
	}

	/**
	 * Claims : le joueur peut-il emporter ces vaisseaux d'où ils sont ? Pas en mode aventure ({@code mayBuild}) ; protection du point
	 * d'apparition et bordure du monde ({@code Level#mayInteract}) et mods de protection ({@link #allowWorldUse}) à la position monde
	 * du bloc touché de {@code carrier}, puis, pour chaque membre de {@code members}, à son centre de masse et une fois par colonne
	 * de chunk de son emprise ({@link #samplePositions}) ; {@code breaking} (saisie) : aussi l'accord des mods de protection à une
	 * casse du bloc touché à chacune de ces positions ({@link ShipProtection#allowBreakAt}).
	 */
	static boolean claimsAllow(ServerPlayer player, ShipEntity carrier, BlockPos touched, List<ShipEntity> members, boolean breaking) {
		if (!player.mayBuild() || !(carrier.level() instanceof ServerLevel level)) {
			return false;
		}
		Set<BlockPos> positions = new LinkedHashSet<>();
		positions.add(ShipProtection.worldPos(carrier, touched));
		LongSet columns = new LongOpenHashSet();
		for (ShipEntity member : members) {
			samplePositions(member, positions, columns);
		}
		BlockState state = carrier.getBlockState(touched);
		for (BlockPos pos : positions) {
			if (!level.mayInteract(player, pos) || !allowWorldUse(player, pos)) {
				return false;
			}
			if (breaking && !ShipProtection.allowBreakAt(player, level, pos, state, null)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Positions monde sondées pour les claims d'un vaisseau emporté (contre-revue finale, M3) : le bloc de son centre de masse, puis
	 * un bloc par colonne de chunk où il a des blocs, à la hauteur de son centre (les claims sont des colonnes de chunks). Les
	 * colonnes viennent des sections non vides de son stockage (cubes de 16 blocs locaux, rognés à la boîte de ses blocs) : la
	 * boîte monde de chaque section (ses huit coins transformés) donne les colonnes qu'elle recouvre ; chaque colonne n'est sondée
	 * qu'une fois pour tous les vaisseaux emportés ({@code columns}), au point le plus proche du centre. Coût : un calcul par
	 * section, et au plus une sonde par colonne recouverte (surface / 256). Limites : à la section près, une colonne qu'effleure la
	 * boîte d'une section tournée sans y avoir de bloc est sondée aussi (refus possible en trop au bord d'un claim) ; une zone
	 * protégée en volume (pas une colonne) n'est vue qu'à la hauteur du centre.
	 */
	private static void samplePositions(ShipEntity ship, Set<BlockPos> positions, LongSet columns) {
		ShipTransform transform = ship.getTransform();
		var position = transform.position();
		BlockPos center = BlockPos.containing(position.x(), position.y(), position.z());
		positions.add(center);
		ShipBlockStorage storage = ship.getStorage();
		BoundingBox bounds = storage.bounds();
		if (bounds == null) {
			return;
		}
		Vector3d corner = new Vector3d();
		LongIterator sections = storage.sectionKeys().iterator();
		while (sections.hasNext()) {
			long key = sections.nextLong();
			int minX = Math.max(SectionPos.x(key) << 4, bounds.minX());
			int minY = Math.max(SectionPos.y(key) << 4, bounds.minY());
			int minZ = Math.max(SectionPos.z(key) << 4, bounds.minZ());
			int maxX = Math.min((SectionPos.x(key) << 4) + 16, bounds.maxX() + 1);
			int maxY = Math.min((SectionPos.y(key) << 4) + 16, bounds.maxY() + 1);
			int maxZ = Math.min((SectionPos.z(key) << 4) + 16, bounds.maxZ() + 1);
			double worldMinX = Double.POSITIVE_INFINITY;
			double worldMaxX = Double.NEGATIVE_INFINITY;
			double worldMinZ = Double.POSITIVE_INFINITY;
			double worldMaxZ = Double.NEGATIVE_INFINITY;
			for (int index = 0; index < 8; index++) {
				transform.localToWorld((index & 1) == 0 ? minX : maxX, (index & 2) == 0 ? minY : maxY, (index & 4) == 0 ? minZ : maxZ,
					corner);
				worldMinX = Math.min(worldMinX, corner.x);
				worldMaxX = Math.max(worldMaxX, corner.x);
				worldMinZ = Math.min(worldMinZ, corner.z);
				worldMaxZ = Math.max(worldMaxZ, corner.z);
			}
			int blockMinX = Mth.floor(worldMinX);
			int blockMaxX = Math.max(blockMinX, Mth.ceil(worldMaxX) - 1);
			int blockMinZ = Mth.floor(worldMinZ);
			int blockMaxZ = Math.max(blockMinZ, Mth.ceil(worldMaxZ) - 1);
			for (int chunkX = blockMinX >> 4; chunkX <= blockMaxX >> 4; chunkX++) {
				for (int chunkZ = blockMinZ >> 4; chunkZ <= blockMaxZ >> 4; chunkZ++) {
					if (columns.add(ChunkPos.pack(chunkX, chunkZ))) {
						int x = Mth.clamp(center.getX(), Math.max(chunkX << 4, blockMinX), Math.min((chunkX << 4) + 15, blockMaxX));
						int z = Mth.clamp(center.getZ(), Math.max(chunkZ << 4, blockMinZ), Math.min((chunkZ << 4) + 15, blockMaxZ));
						positions.add(new BlockPos(x, center.getY(), z));
					}
				}
			}
		}
	}

	/** Refus de verrouiller ou de déverrouiller (argument : propriétaire du vaisseau en cause). */
	static final String DENIED = "message.spacecraft.dock.denied";
	/** Refus d'amarrer une construction saisie à ce qui n'en fait pas partie ({@link #grabbedApart}). */
	static final String GRAB_NO_DOCK = "message.spacecraft.dock.grab_no_dock";

	/** Le joueur peut-il déverrouiller un lien entre {@code a} et {@code b} (deux vaisseaux, ou un seul relié au monde) ? */
	static boolean mayUnlock(ServerPlayer player, @Nullable ShipEntity a, @Nullable ShipEntity b) {
		return a != null && ShipOwnership.mayModify(player, a) || b != null && ShipOwnership.mayModify(player, b)
			|| a == null && b == null;
	}

	/**
	 * Le joueur peut-il déverrouiller le connecteur du monde {@code connector}, verrouillé au vaisseau {@code ship} (null : non
	 * chargé) ? Droit de modifier le vaisseau, ou droit au connecteur ({@link #mayUseWorldConnector}) : le poseur libère son
	 * connecteur d'un vaisseau qui s'y est accroché (audit du 2026-12-05, 2.M1).
	 */
	static boolean mayUnlockWorld(ServerPlayer player, @Nullable ShipEntity ship, ConnectorBlockEntity connector) {
		return ship != null && ShipOwnership.mayModify(player, ship) || mayUseWorldConnector(player, connector);
	}

	/** Mods de protection : utilisation du bloc du monde à cette position (clic droit simulé, face du dessus). */
	static boolean allowWorldUse(ServerPlayer player, BlockPos pos) {
		return ShipProtection.allowUseAt(player, player.level(), InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
	}

	/** Verrouillage automatique de deux connecteurs : chaque grille y consent ({@link DockPermissions}). */
	static boolean autoLockAllowed(ConnectorEnd a, ConnectorEnd b) {
		if (!a.blockEntity().autoLock() && !b.blockEntity().autoLock()) {
			return false;
		}
		return consents(a, b) && consents(b, a);
	}

	private static boolean consents(ConnectorEnd end, ConnectorEnd other) {
		if (end.ship() == null) {
			return worldConsents(end.blockEntity(), other.ship());
		}
		if (!protectionActive(end.ship())) {
			return true;
		}
		if (grabbed(end.ship())) {
			// Vaisseau saisi (revue M1) : son propre verrouillage automatique ne vaut plus, il ne s'amarre pas en route à un tiers.
			return false;
		}
		if (end.blockEntity().autoLock()) {
			return true;
		}
		return other.ship() != null && crewConsents(end.ship(), other.ship());
	}

	/**
	 * Verrouillage automatique d'un patin de {@code gearShip} sur {@code carrier} : chaque vaisseau y consent, et aucun des deux
	 * n'est saisi ({@link #grabbed}).
	 */
	static boolean gearAutoLockAllowed(ShipEntity gearShip, ShipEntity carrier) {
		return !protectionActive(gearShip) ? !grabbedApart(gearShip, carrier)
			: !grabbed(gearShip) && !grabbed(carrier) && crewConsents(gearShip, carrier) && crewConsents(carrier, gearShip);
	}

	/**
	 * La construction articulée du vaisseau est-elle saisie (lien de patin {@link DockLink.LockMode#GRAB} côté pont) ? Elle ne
	 * consent alors à aucun verrouillage automatique, connecteur ou patin (revue M1) : le pilote saisi ne s'accroche pas en route
	 * à un tiers pour retenir ou embarquer le remorqueur ; les verrous posés à la main gardent leurs propres règles.
	 */
	static boolean grabbed(ShipEntity ship) {
		return holdsGrab(GrabScope.joined(ship, GrabScope.resolver(ship)));
	}

	/**
	 * Nouveau verrou, par connecteur ou par patin, entre {@code a} et {@code b} (null : le monde) dont l'un est dans une construction
	 * saisie ({@link #grabbed}) dont l'autre ne fait pas partie (contre-revue) ? Refusé alors, dans les deux sens et quel que soit
	 * l'auteur (pilote, automate, verrouillage automatique) : un vaisseau amarré ainsi n'est pas dans la construction articulée
	 * ({@link GrabScope#joined}), le remorqueur l'emporterait sans les contrôles de la saisie (occupants, claims, règle de casse).
	 * Les verrous internes à la construction saisie restent permis ; ceux du remorqueur et de ses alliés aussi (il n'est pas saisi).
	 */
	static boolean grabbedApart(@Nullable ShipEntity a, @Nullable ShipEntity b) {
		return grabbedWithout(a, b) || grabbedWithout(b, a);
	}

	/** {@code ship} est dans une construction saisie, sans {@code other}. */
	private static boolean grabbedWithout(@Nullable ShipEntity ship, @Nullable ShipEntity other) {
		if (ship == null) {
			return false;
		}
		List<ShipEntity> construction = GrabScope.joined(ship, GrabScope.resolver(ship));
		return (other == null || !construction.contains(other)) && holdsGrab(construction);
	}

	/** Un membre porte-t-il, côté pont, un lien de patin {@link DockLink.LockMode#GRAB} ? */
	private static boolean holdsGrab(List<ShipEntity> construction) {
		for (ShipEntity member : construction) {
			for (DockLink link : member.dock().links()) {
				if (link.kind() == DockLink.Kind.GEAR && link.mode() == DockLink.LockMode.GRAB && !GearLinks.isPadSide(member, link)) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Le vaisseau {@code self} consent-il à un verrouillage automatique avec {@code other} (protection active) ? Sans
	 * propriétaire : oui (rien à protéger). Deux propriétaires : alliés ({@link ShipOwnership#sameCrew}). {@code other} sans
	 * propriétaire : seulement si un pilote aux commandes du groupe de {@code other} pourrait modifier {@code self} (il le
	 * verrouillerait à la main, {@link ShipOwnership#pilotMayModify}) — sinon un vaisseau public, que tout le monde pilote,
	 * servirait à s'accrocher au vaisseau d'autrui (audit du 2026-12-05, 2.C1). Le pilote de {@code self} ne compte pas : piloter
	 * son vaisseau ne vaut pas accord pour tout vaisseau public qu'un autre lui amène (son propre verrouillage automatique, si).
	 * Le sens de {@code sameCrew} (l'un sans propriétaire = allié) ne change pas pour ses autres usages (capteurs).
	 */
	static boolean crewConsents(ShipEntity self, ShipEntity other) {
		if (self.owner() == null) {
			return true;
		}
		if (other.owner() != null) {
			return ShipOwnership.sameCrew(self, other);
		}
		return ShipOwnership.pilotMayModify(other, self);
	}

	/**
	 * Le connecteur du monde {@code connector} consent-il à un verrouillage automatique avec le vaisseau {@code ship} ? Protection
	 * inactive (solo) : oui. Public : si les mods de protection laissent l'agent du propriétaire du vaisseau s'en servir (comme
	 * le clic d'un joueur sur le connecteur). Sinon seulement envers un allié de son poseur (audit du 2026-12-05, 2.M1, 4.M5) : vaisseau
	 * d'un allié, ou vaisseau public dont un pilote aux commandes (de son groupe) a droit au connecteur. Son propre
	 * verrouillage automatique n'ouvre pas le connecteur aux étrangers (il sert aux vaisseaux de son équipe).
	 */
	static boolean worldConsents(ConnectorBlockEntity connector, @Nullable ShipEntity ship) {
		UUID placer = connector.placer();
		Level level = connector.getLevel();
		if (ship == null || !(level instanceof ServerLevel serverLevel) || !AccessRules.active(level.getServer())) {
			return true;
		}
		if (placer == null) {
			// Connecteur public : les mods de protection décident, au nom de l'agent du propriétaire du vaisseau (4.M5), placé au
			// connecteur (certains mods lisent la position) ; vaisseau public : l'agent par défaut.
			FakePlayer agent = GridAgent.fakePlayer(serverLevel, ship.owner(), "");
			Vec3 at = Vec3.atCenterOf(connector.getBlockPos());
			agent.setPos(at.x, at.y, at.z);
			return allowWorldUse(agent, connector.getBlockPos());
		}
		if (ship.owner() != null) {
			return AccessRules.ownersAllied(level, ship.owner(), ship.ownerName(), placer, connector.placerName());
		}
		for (ShipEntity member : groupOf(ship)) {
			if (member.commander() instanceof ServerPlayer pilot && pilot.isAlive() && mayUseWorldConnector(pilot, connector)) {
				return true;
			}
		}
		return false;
	}

	/** Groupe amarré du vaisseau (ses membres), ou le vaisseau seul. */
	private static List<ShipEntity> groupOf(ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		return cluster != null ? cluster.members() : List.of(ship);
	}

	private static boolean protectionActive(ShipEntity ship) {
		MinecraftServer server = ship.level().getServer();
		return server != null && ShipOwnership.protectionActive(server);
	}

	/**
	 * Deux vaisseaux reliés (connecteurs, articulation) partagent-ils convoyeurs et gaz ? Oui si l'un des deux est public (sans
	 * propriétaire : le filtre des convoyeurs par extrémité garde déjà les cargos possédés de l'autre), si les propriétaires
	 * sont alliés (même joueur, même équipe), ou si la protection est inactive. Revu à chaque tick avec la table des liens :
	 * quitter l'équipe coupe le partage.
	 */
	static boolean sharesNetworks(ShipEntity a, ShipEntity b) {
		return shares(a.level(), a.owner(), a.ownerName(), b.owner(), b.ownerName());
	}

	/** Vaisseau relié à un bloc du monde ({@code block} : connecteur, base d'articulation) : même règle, avec son poseur. */
	static boolean sharesNetworks(ShipEntity ship, SEBlockEntity block) {
		return shares(ship.level(), ship.owner(), ship.ownerName(), block.placer(), block.placerName());
	}

	private static boolean shares(Level level, @Nullable UUID a, @Nullable String aName, @Nullable UUID b, @Nullable String bName) {
		return a == null || b == null || AccessRules.ownersAllied(level, a, aName, b, bName);
	}
}
