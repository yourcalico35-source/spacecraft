package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.combat.WorldVanillaWear;
import com.spacecraft.grid.construction.ChunkConstruction;
import com.spacecraft.paint.ChunkPaint;
import com.spacecraft.pressure.RoomAirStatus;
import com.spacecraft.pressure.world.ChunkRoomOxygen;
import com.spacecraft.projectile.StuckAnchor;
import com.spacecraft.ship.attach.CarriedAnchor;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.orientation.BodyOrientationState;
import com.spacecraft.survival.respawn.RespawnLink;
import java.util.List;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.network.codec.ByteBufCodecs;

/**
 * Données attachées (API Fabric) : ancre persistante d'un joueur attaché à un vaisseau, combinaison et lien de
 * réapparition d'un joueur (P5), entrées de construction des blocs incomplets d'un chunk (P4), usure des blocs vanilla d'un chunk
 * (armes et flammes, chantier vanilla-armor), peintures des blocs d'un chunk, O2 des pièces d'un chunk
 * et état de pièce d'un joueur (P7), ancre d'une entité embarquée (P8), ancre d'une flèche plantée dans un vaisseau
 * (docs/PROJECTILES_DESIGN.md), orientation libre d'un joueur (P6, point 7), tenue d'un joueur (docs/SUIT_LOOK_DESIGN.md), poseur d'un conteneur vanilla et d'un
 * wagonnet-entonnoir (docs/OWNERSHIP.md).
 */
public final class ModAttachments {
	/** Joueur : point local du vaisseau où le restaurer à la reconnexion. Persistant, non copié à la mort. */
	public static final AttachmentType<ShipAnchor> SHIP_ANCHOR = AttachmentRegistry.createPersistent(SpaceCraft.id("ship_anchor"), ShipAnchor.CODEC);
	/**
	 * Chunk : construction des blocs incomplets ou endommagés (P4). Persistant (NBT du chunk), <b>non synchronisé</b> : le
	 * palier passe par l'état de bloc, le détail par {@code ConstructionInfoPayload} au seul joueur qui vise le bloc.
	 */
	public static final AttachmentType<ChunkConstruction> CHUNK_CONSTRUCTION = AttachmentRegistry.create(SpaceCraft.id("construction"),
		builder -> builder.persistent(ChunkConstruction.CODEC));
	/**
	 * Chunk : O2 des pièces dont la graine (plus petite case) est dans ce chunk (P7). Persistant, <b>non synchronisé</b> :
	 * sauvegardé avec les blocs du chunk.
	 */
	public static final AttachmentType<ChunkRoomOxygen> CHUNK_ROOM_OXYGEN = AttachmentRegistry.create(SpaceCraft.id("room_oxygen"),
		builder -> builder.persistent(ChunkRoomOxygen.CODEC));
	/**
	 * Chunk : usure des blocs vanilla du monde abîmés par les armes et les flammes ({@link WorldVanillaWear}), réparée lentement (1 h
	 * par défaut), calculée à la lecture. Persistant (NBT du chunk), <b>non synchronisé</b> : les fissures passent par le paquet vanilla
	 * de casse. Au plus 512 blocs par chunk.
	 */
	public static final AttachmentType<WorldVanillaWear> CHUNK_VANILLA_WEAR = AttachmentRegistry.create(SpaceCraft.id("vanilla_wear"),
		builder -> builder.persistent(WorldVanillaWear.CODEC));
	/**
	 * Chunk : peintures de ses blocs ({@link ChunkPaint}, docs/PAINT_DESIGN.md). Persistant (NBT du chunk) et envoyé avec le chunk à tous
	 * ceux qui le voient ; ensuite, seuls les changements partent ({@code WorldPaintDeltaPayload}), l'attachement n'étant renvoyé qu'à sa
	 * création et à son retrait.
	 */
	public static final AttachmentType<ChunkPaint> CHUNK_PAINT = AttachmentRegistry.create(SpaceCraft.id("paint"), builder -> builder
		.persistent(ChunkPaint.CODEC)
		.syncWith(ChunkPaint.STREAM_CODEC, AttachmentSyncPredicate.all(), 1 << 20));
	/**
	 * Joueur : état de la pièce où il respire, pour son HUD (P7). Synchronisé à lui seul, <b>non persistant</b> (recalculé
	 * toutes les {@code hudSyncTicks}).
	 */
	public static final AttachmentType<RoomAirStatus> ROOM_AIR = AttachmentRegistry.create(SpaceCraft.id("room_air"),
		builder -> builder.syncWith(RoomAirStatus.STREAM_CODEC, AttachmentSyncPredicate.targetOnly()));

	/**
	 * Joueur : instantané de la combinaison. Persistant, synchronisé au seul propriétaire (Fabric n'envoie que si la valeur
	 * change), non copié à la mort : on réapparaît avec une combinaison pleine (initialiseur).
	 */
	public static final AttachmentType<SuitState> SUIT = AttachmentRegistry.create(SpaceCraft.id("suit"), builder -> builder
		.persistent(SuitState.CODEC)
		.syncWith(SuitState.STREAM_CODEC, AttachmentSyncPredicate.targetOnly())
		.initializer(SuitState::full));

	/** Joueur : lien vers la station de réapparition choisie. Persistant, copié à la mort, jamais synchronisé. */
	public static final AttachmentType<RespawnLink> RESPAWN_LINK = AttachmentRegistry.create(SpaceCraft.id("respawn_link"), builder -> builder
		.persistent(RespawnLink.CODEC)
		.copyOnDeath());

	/**
	 * Entité embarquée (P8, lot D : objet au sol, créature) : vaisseau, pieds et lacet locaux, pour la rattacher au
	 * chargement. Persistant, <b>non synchronisé</b> (les clients reçoivent {@code EntityShipAttachPayload}).
	 */
	public static final AttachmentType<CarriedAnchor> SHIP_CARRIED = AttachmentRegistry.createPersistent(SpaceCraft.id("ship_carried"),
		CarriedAnchor.CODEC);

	/**
	 * Flèche ou trident planté dans un vaisseau (docs/PROJECTILES_DESIGN.md §4) : vaisseau, point et direction locaux, bloc qui le
	 * tient, pour le rattacher au chargement. Persistant, <b>non synchronisé</b> (les clients reçoivent {@code EntityShipAttachPayload},
	 * drapeau {@code STUCK}).
	 */
	public static final AttachmentType<StuckAnchor> SHIP_STUCK = AttachmentRegistry.createPersistent(SpaceCraft.id("ship_stuck"), StuckAnchor.CODEC);

	/**
	 * Joueur en vol libre (P6, point 7) : orientation de son corps, posée par {@code ServerBodyOrientation} en fin de tick
	 * du niveau, synchronisée à tous les autres joueurs qui le suivent (jamais à lui-même, source de vérité), <b>non
	 * persistante</b> et non copiée à la mort. Fabric l'envoie au début du suivi et à chaque changement.
	 */
	public static final AttachmentType<BodyOrientationState> BODY_ORIENTATION = AttachmentRegistry.create(SpaceCraft.id("body_orientation"),
		builder -> builder.syncWith(BodyOrientationState.STREAM_CODEC, AttachmentSyncPredicate.allButTarget()));

	/**
	 * Joueur : apparence de sa combinaison (docs/SUIT_LOOK_DESIGN.md), choisie à une salle médicale. Persistante, copiée à la mort,
	 * synchronisée à lui et à tous ceux qui le voient ; absente tant qu'il n'en a pas composé. Changée par {@code SuitLookService} seul.
	 */
	public static final AttachmentType<SuitLook> SUIT_LOOK = AttachmentRegistry.create(SpaceCraft.id("suit_look"), builder -> builder
		.persistent(SuitLook.CODEC)
		.copyOnDeath()
		.syncWith(SuitLook.STREAM_CODEC, AttachmentSyncPredicate.all()));

	/**
	 * Joueur en tenue, ou porté par son jetpack : ce que les autres en voient (visière, voyants, flammes, vol : {@code SuitStatus}, un
	 * octet). Non persistant, posé par {@code SuitLookService} quand il change, jamais envoyé au joueur lui-même, qui a son propre
	 * instantané.
	 */
	public static final AttachmentType<Byte> SUIT_STATUS = AttachmentRegistry.create(SpaceCraft.id("suit_status"),
		builder -> builder.syncWith(ByteBufCodecs.BYTE, AttachmentSyncPredicate.allButTarget()));

	/**
	 * Block entity d'un conteneur vanilla (coffre, tonneau, four, entonnoir…) : joueur qui l'a posé (docs/OWNERSHIP.md).
	 * Persistant (NBT de la block entity : il suit l'assemblage en vaisseau et le désassemblage), <b>non synchronisé</b>. Absent :
	 * conteneur public (généré, ou posé avant cette règle).
	 */
	public static final AttachmentType<BlockOwner> CONTAINER_OWNER = AttachmentRegistry.createPersistent(SpaceCraft.id("container_owner"),
		BlockOwner.CODEC);

	/**
	 * Wagonnet-entonnoir : joueur qui l'a posé, pour l'aspiration depuis un conteneur possédé (docs/OWNERSHIP.md). Persistant,
	 * non synchronisé.
	 */
	public static final AttachmentType<BlockOwner> ENTITY_OWNER = AttachmentRegistry.createPersistent(SpaceCraft.id("entity_owner"), BlockOwner.CODEC);

	/**
	 * Attachements synchronisés avec les clients, tenus à la main : leurs ids entrent dans l'empreinte de compatibilité du contrôle
	 * de version (docs/ARCHITECTURE.md §5), car Fabric les range dans son propre registre, hors de {@code BuiltInRegistries}. Tout
	 * attachement créé avec {@code syncWith} s'ajoute ici ; {@code VersionCheckGameTests} compare la liste à celle de Fabric.
	 */
	public static final List<AttachmentType<?>> SYNCED = List.of(CHUNK_PAINT, ROOM_AIR, SUIT, BODY_ORIENTATION, SUIT_LOOK, SUIT_STATUS);

	private ModAttachments() {
	}

	/** Force le chargement de la classe (enregistrement) à l'initialisation du mod. */
	public static void initialize() {
	}
}
