package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.remote.RemoteEnd;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraViewEnd;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Paquets de la commande à distance (REMOTE_CONTROL_DESIGN, lots 2 et 3) : aller-retour de la demande (prise en main, fin, liste,
 * liaison) et de la vue (début, fin et raison), tampon entièrement lu, opération ou genre inconnu refusé, raison inconnue ramenée à
 * « main rendue » ; liste des drones (lot 3) : aller-retour, au plus 32 lignes, noms coupés. Caméra (lot 6) : désignation
 * {@link CameraRef} (monde, vaisseau), demande de vue (toutes les opérations), état de la vue (début, mise à jour, fin), genres
 * inconnus refusés, noms coupés, ordre des raisons de fin stable.
 */
class RemotePayloadsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, payload);
			T decoded = codec.decode(buf);
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
			return decoded;
		} finally {
			buf.release();
		}
	}

	private static RegistryFriendlyByteBuf bytes(int... values) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		for (int value : values) {
			buf.writeByte(value);
		}
		return buf;
	}

	@Test
	void requestRoundTrips() {
		RemoteRequestPayload take = RemoteRequestPayload.take(4242, new BlockPos(-3, 17, 250));
		assertEquals(take, roundTrip(RemoteRequestPayload.CODEC, take));
		RemoteRequestPayload release = RemoteRequestPayload.release();
		assertEquals(release, roundTrip(RemoteRequestPayload.CODEC, release));
		assertEquals(RemoteRequestPayload.Op.RELEASE, release.op());
		RemoteRequestPayload list = RemoteRequestPayload.list();
		assertEquals(list, roundTrip(RemoteRequestPayload.CODEC, list));
		RemoteRequestPayload join = RemoteRequestPayload.join(UUID.fromString("0f3c6a1e-1d2b-4c5d-8e9f-a0b1c2d3e4f5"));
		assertEquals(join, roundTrip(RemoteRequestPayload.CODEC, join));
		// Ordre du réseau : lot 3 ajouté à la fin.
		assertEquals(2, RemoteRequestPayload.Op.LIST.ordinal());
		assertEquals(3, RemoteRequestPayload.Op.JOIN.ordinal());
	}

	@Test
	void listRoundTripsLoadedAndUnloadedLines() {
		UUID drone = UUID.fromString("7a1b2c3d-4e5f-4061-8273-94a5b6c7d8e9");
		RemoteListPayload list = new RemoteListPayload(List.of(
			new RemoteListPayload.Line(drone, 812, new BlockPos(2, -1, 30), "Faucon", "Poste avant", 140, 2000),
			new RemoteListPayload.Line(UUID.randomUUID(), -1, BlockPos.ZERO, "", "", 1650, 2000)));
		RemoteListPayload decoded = roundTrip(RemoteListPayload.CODEC, list);
		assertEquals(list, decoded);
		assertTrue(decoded.lines().get(0).loaded());
		assertFalse(decoded.lines().get(1).loaded());
		assertEquals(BlockPos.ZERO, decoded.lines().get(1).control(), "hors zone : pas de commande");
	}

	@Test
	void listIsBoundedAndNamesAreClipped() {
		List<RemoteListPayload.Line> lines = new ArrayList<>();
		for (int i = 0; i <= RemoteListPayload.MAX_LINES; i++) {
			lines.add(new RemoteListPayload.Line(UUID.randomUUID(), -1, BlockPos.ZERO, "", "", i, 2000));
		}
		assertThrows(IllegalArgumentException.class, () -> new RemoteListPayload(lines), "33 lignes refusées à l'envoi");
		RegistryFriendlyByteBuf tooMany = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			tooMany.writeVarInt(RemoteListPayload.MAX_LINES + 1);
			assertThrows(DecoderException.class, () -> RemoteListPayload.CODEC.decode(tooMany), "33 lignes refusées à la lecture");
		} finally {
			tooMany.release();
		}
		String longName = "é".repeat(RemoteListPayload.MAX_NAME + 10);
		RemoteListPayload.Line line = new RemoteListPayload.Line(UUID.randomUUID(), 3, BlockPos.ZERO, longName, longName, 1, 1);
		assertEquals(RemoteListPayload.MAX_NAME, line.shipName().length(), "nom coupé");
		// Paire de substitution jamais coupée : un emoji à cheval sur la limite est retiré entier.
		String pairs = "a".repeat(RemoteListPayload.MAX_NAME - 1) + "\uD83D\uDE80";
		assertEquals(RemoteListPayload.MAX_NAME - 1, new RemoteListPayload.Line(UUID.randomUUID(), 3, BlockPos.ZERO, pairs, "", 1, 1).shipName().length());
		assertEquals(new RemoteListPayload(List.of(line)), roundTrip(RemoteListPayload.CODEC, new RemoteListPayload(List.of(line))));
	}

	@Test
	void viewRoundTripsWithEveryReason() {
		RemoteViewPayload start = RemoteViewPayload.start(77, new BlockPos(1, -2, 3), 1650, 412.5F);
		assertEquals(start, roundTrip(RemoteViewPayload.CODEC, start));
		assertEquals(1650, roundTrip(RemoteViewPayload.CODEC, start).range(), "portée de l'antenne au début");
		// Revue du lot 4 : la distance du corps à l'antenne qui le couvre, mesurée par le serveur.
		assertEquals(412.5F, roundTrip(RemoteViewPayload.CODEC, start).distance(), "distance à l'antenne au début");
		// Lot 4 : la portée change en cours de session (antenne réglée, autre antenne de la construction).
		RemoteViewPayload update = RemoteViewPayload.update(77, new BlockPos(1, -2, 3), 2000, 1999.25F);
		assertEquals(update, roundTrip(RemoteViewPayload.CODEC, update));
		assertEquals(1999.25F, roundTrip(RemoteViewPayload.CODEC, update).distance(), "distance à l'antenne mise à jour");
		for (RemoteEnd reason : RemoteEnd.values()) {
			RemoteViewPayload end = RemoteViewPayload.end(77, new BlockPos(1, -2, 3), reason);
			assertEquals(end, roundTrip(RemoteViewPayload.CODEC, end), reason.name());
		}
		assertEquals(0, RemoteViewPayload.start(1, BlockPos.ZERO, -5, 0.0F).range(), "portée négative ramenée à 0");
		assertEquals(0.0F, RemoteViewPayload.start(1, BlockPos.ZERO, 10, Float.NaN).distance(), "distance invalide ramenée à 0");
		assertEquals(0.0F, RemoteViewPayload.update(1, BlockPos.ZERO, 10, -3.0F).distance(), "distance négative ramenée à 0");
	}

	@Test
	void networkOrderOfViewKindsIsStable() {
		// Ordre du réseau : START et END d'abord (lot 2), UPDATE ajouté à la fin (lot 4).
		assertEquals(0, RemoteViewPayload.Kind.START.ordinal());
		assertEquals(1, RemoteViewPayload.Kind.END.ordinal());
		assertEquals(2, RemoteViewPayload.Kind.UPDATE.ordinal());
	}

	@Test
	void unknownOperationOrKindIsRefused() {
		RegistryFriendlyByteBuf request = bytes(RemoteRequestPayload.Op.values().length);
		try {
			assertThrows(DecoderException.class, () -> RemoteRequestPayload.CODEC.decode(request));
		} finally {
			request.release();
		}
		RegistryFriendlyByteBuf view = bytes(RemoteViewPayload.Kind.values().length);
		try {
			assertThrows(DecoderException.class, () -> RemoteViewPayload.CODEC.decode(view));
		} finally {
			view.release();
		}
	}

	@Test
	void networkOrderOfReasonsIsStable() {
		// Ordre du réseau (RemoteViewPayload) : ne change pas, on n'ajoute qu'à la fin.
		assertEquals(0, RemoteEnd.RELEASED.ordinal());
		assertEquals(5, RemoteEnd.SIGNAL_LOST.ordinal());
		assertEquals(13, RemoteEnd.SWITCHED.ordinal());
		// Revue du lot 2 (I-1) : ajoutées à la fin.
		assertEquals(14, RemoteEnd.ATTACHED.ordinal());
		assertEquals(15, RemoteEnd.MOUNT_CHANGED.ordinal());
		// Lot 3 : repli sans vue déportée.
		assertEquals(16, RemoteEnd.OUT_OF_VIEW.ordinal());
		// Revue du lot 3 (M-f) : corps à pied déplacé.
		assertEquals(17, RemoteEnd.BODY_MOVED.ordinal());
		assertEquals(RemoteEnd.RELEASED, RemoteEnd.byOrdinal(200));
		assertEquals(RemoteEnd.RELEASED, RemoteEnd.byOrdinal(-1));
		assertEquals("message.spacecraft.remote.end.signal_lost", RemoteEnd.SIGNAL_LOST.messageKey());
	}

	// --- Lot 6 : caméra --------------------------------------------------------------------------------------------

	@Test
	void cameraRefRoundTripsWorldAndShip() {
		CameraRef world = new CameraRef.World(Level.END, new BlockPos(-4000, 200, 12));
		CameraRef ship = new CameraRef.Ship(UUID.fromString("1b2c3d4e-5f60-4172-8394-a5b6c7d8e9f0"), new BlockPos(1, -2, 3));
		for (CameraRef ref : List.of(world, ship)) {
			assertEquals(CameraViewRequestPayload.enter(ref), roundTrip(CameraViewRequestPayload.CODEC, CameraViewRequestPayload.enter(ref)));
		}
		RegistryFriendlyByteBuf unknown = bytes(CameraViewRequestPayload.Op.ENTER.ordinal(), 7);
		try {
			assertThrows(DecoderException.class, () -> CameraViewRequestPayload.CODEC.decode(unknown));
		} finally {
			unknown.release();
		}
	}

	@Test
	void cameraRequestRoundTripsEveryOp() {
		for (CameraViewRequestPayload.Op op : CameraViewRequestPayload.Op.values()) {
			if (op.takesCamera()) {
				assertThrows(IllegalArgumentException.class, () -> CameraViewRequestPayload.of(op));
				continue;
			}
			CameraViewRequestPayload request = CameraViewRequestPayload.of(op);
			assertEquals(request, roundTrip(CameraViewRequestPayload.CODEC, request));
		}
		// Ordre du réseau : LIST et ENTER dès la création (complément D13 §5), puis le parcours et le verrouillage.
		assertEquals(0, CameraViewRequestPayload.Op.LIST.ordinal());
		assertEquals(1, CameraViewRequestPayload.Op.ENTER.ordinal());
		assertEquals(5, CameraViewRequestPayload.Op.LOCK.ordinal());
		// Lot 6B : JOIN ajouté à la fin.
		assertEquals(6, CameraViewRequestPayload.Op.JOIN.ordinal());
		RegistryFriendlyByteBuf unknown = bytes(CameraViewRequestPayload.Op.values().length);
		try {
			assertThrows(DecoderException.class, () -> CameraViewRequestPayload.CODEC.decode(unknown));
		} finally {
			unknown.release();
		}
	}

	@Test
	void cameraViewRoundTripsStartUpdateAndEnd() {
		CameraRef ref = new CameraRef.Ship(UUID.fromString("2c3d4e5f-6071-4283-94a5-b6c7d8e9f0a1"), new BlockPos(4, 1, -1));
		CameraViewPayload.Target ship = new CameraViewPayload.Target(CameraViewPayload.Target.SHIP, 77, new Vec3(10.5, -3.25, 400.0), 1180,
			"Cible");
		CameraViewPayload start = CameraViewPayload.start(ref, 812, "Proue", 1500, 2000, 0, 1, ship);
		assertEquals(start, roundTrip(CameraViewPayload.CODEC, start));
		CameraViewPayload.Target point = new CameraViewPayload.Target(CameraViewPayload.Target.POINT, 5, new Vec3(1.0, 2.0, 3.0), 40, "");
		assertEquals(-1, point.shipId(), "un point fixe n'a pas de vaisseau");
		CameraViewPayload update = CameraViewPayload.update(new CameraRef.World(Level.OVERWORLD, BlockPos.ZERO), -1, "Toit", 0, 2000, 0, 2, point);
		assertEquals(update, roundTrip(CameraViewPayload.CODEC, update));
		CameraViewPayload none = CameraViewPayload.update(ref, 812, "Proue", 10, 2000, 0, 1, CameraViewPayload.Target.EMPTY);
		assertEquals(none, roundTrip(CameraViewPayload.CODEC, none));
		for (CameraViewEnd reason : CameraViewEnd.values()) {
			CameraViewPayload end = CameraViewPayload.end(ref, reason);
			assertEquals(end, roundTrip(CameraViewPayload.CODEC, end));
		}
		String longName = "x".repeat(CameraViewPayload.MAX_NAME + 20);
		CameraViewPayload clipped = roundTrip(CameraViewPayload.CODEC, CameraViewPayload.start(ref, 1, longName, 1, 1, 0, 1,
			new CameraViewPayload.Target(CameraViewPayload.Target.SHIP, 1, Vec3.ZERO, 1, longName)));
		assertEquals(CameraViewPayload.MAX_NAME, clipped.name().length());
		assertEquals(CameraViewPayload.MAX_NAME, clipped.target().name().length());
		RegistryFriendlyByteBuf unknown = bytes(CameraViewPayload.Kind.values().length);
		try {
			assertThrows(DecoderException.class, () -> CameraViewPayload.CODEC.decode(unknown));
		} finally {
			unknown.release();
		}
	}

	@Test
	void networkOrderOfCameraEndsIsStable() {
		assertEquals(0, CameraViewEnd.EXITED.ordinal());
		assertEquals(1, CameraViewEnd.CYCLED.ordinal());
		assertEquals(9, CameraViewEnd.SERVER_STOPPING.ordinal());
		// Lot 6B : fins des vues liées, ajoutées à la fin.
		assertEquals(10, CameraViewEnd.LINK_LOST.ordinal());
		assertEquals(11, CameraViewEnd.BODY_HURT.ordinal());
		assertEquals(12, CameraViewEnd.LINKED_DISABLED.ordinal());
		assertEquals(13, CameraViewEnd.OUT_OF_VIEW.ordinal());
		assertTrue(CameraViewEnd.LINK_LOST.announced() && CameraViewEnd.BODY_HURT.announced());
		assertEquals(CameraViewEnd.EXITED, CameraViewEnd.byOrdinal(200));
		assertFalse(CameraViewEnd.EXITED.announced() || CameraViewEnd.CYCLED.announced());
		assertTrue(CameraViewEnd.CAMERA_OFF.announced());
		assertEquals("message.spacecraft.camera.end.camera_off", CameraViewEnd.CAMERA_OFF.messageKey());
	}

	/** Lot 6B : JOIN désigne la station hors zone par son antenne (dimension, position monde), aller-retour ; sans désignation, refus. */
	@Test
	void cameraJoinRoundTrips() {
		CameraRef antenna = new CameraRef.World(Level.OVERWORLD, new BlockPos(120, 64, -600));
		CameraViewRequestPayload join = CameraViewRequestPayload.join(antenna);
		assertEquals(join, roundTrip(CameraViewRequestPayload.CODEC, join));
		assertEquals(antenna, join.camera());
		assertThrows(IllegalArgumentException.class, () -> CameraViewRequestPayload.of(CameraViewRequestPayload.Op.JOIN));
		assertTrue(CameraViewRequestPayload.Op.JOIN.takesCamera() && CameraViewRequestPayload.Op.ENTER.takesCamera());
		assertFalse(CameraViewRequestPayload.Op.LIST.takesCamera());
	}

	/**
	 * Lot 6B : liste des caméras (locales, liées chargées, station hors zone), aller-retour ; au plus
	 * {@value CameraListPayload#MAX_ENTRIES} entrées, noms coupés, distances et portées jamais négatives.
	 */
	@Test
	void cameraListRoundTripsAndIsBounded() {
		UUID ship = UUID.fromString("3d4e5f60-7182-4394-a5b6-c7d8e9f0a1b2");
		List<CameraListPayload.Entry> entries = List.of(
			new CameraListPayload.Entry(new CameraRef.Ship(ship, new BlockPos(0, 1, -2)), "Proue", "Faucon", 3, 0, true, true),
			new CameraListPayload.Entry(new CameraRef.World(Level.OVERWORLD, new BlockPos(5, 70, -600)), "Toit", "Station Alpha", 1650, 2000, false,
				true),
			new CameraListPayload.Entry(new CameraRef.World(Level.OVERWORLD, new BlockPos(900, 64, 12)), "", "Dépôt", 1900, 2000, false, false));
		CameraListPayload list = new CameraListPayload(entries);
		assertEquals(list, roundTrip(CameraListPayload.CODEC, list));
		assertTrue(list.entries().get(0).local() && list.entries().get(0).loaded());
		assertFalse(list.entries().get(2).loaded(), "station hors zone : une ligne à joindre");
		List<CameraListPayload.Entry> many = new ArrayList<>();
		String longName = "y".repeat(CameraListPayload.MAX_NAME + 9);
		for (int i = 0; i < CameraListPayload.MAX_ENTRIES + 10; i++) {
			many.add(new CameraListPayload.Entry(new CameraRef.World(Level.OVERWORLD, new BlockPos(i, 0, 0)), longName, longName, -5, -1, false, true));
		}
		CameraListPayload bounded = roundTrip(CameraListPayload.CODEC, new CameraListPayload(many));
		assertEquals(CameraListPayload.MAX_ENTRIES, bounded.entries().size());
		CameraListPayload.Entry first = bounded.entries().getFirst();
		assertEquals(CameraListPayload.MAX_NAME, first.name().length());
		assertEquals(CameraListPayload.MAX_NAME, first.construction().length());
		assertEquals(0, first.distance());
		assertEquals(0, first.range());
	}

	/** Lot 6B : la vue liée porte sa liaison (construction, distance du corps à l'antenne, portée), aller-retour ; la vue locale n'en a pas. */
	@Test
	void linkedCameraViewCarriesItsLink() {
		CameraRef ref = new CameraRef.World(Level.OVERWORLD, new BlockPos(5, 70, -600));
		CameraViewPayload.Link link = new CameraViewPayload.Link("Station Alpha", 1650.5F, 2000);
		CameraViewPayload start = CameraViewPayload.start(ref, -1, "Toit", 2000, 2000, 1, 0, CameraViewPayload.Target.EMPTY, link);
		CameraViewPayload decoded = roundTrip(CameraViewPayload.CODEC, start);
		assertEquals(start, decoded);
		assertEquals(link, decoded.link());
		CameraViewPayload update = CameraViewPayload.update(ref, -1, "Toit", 10, 2000, 1, 2, CameraViewPayload.Target.EMPTY, link);
		assertEquals(update, roundTrip(CameraViewPayload.CODEC, update));
		CameraViewPayload local = CameraViewPayload.start(ref, -1, "Toit", 10, 2000, 0, 1, CameraViewPayload.Target.EMPTY);
		assertEquals(CameraViewPayload.Link.NONE, roundTrip(CameraViewPayload.CODEC, local).link(), "vue locale : pas de liaison");
		String longName = "z".repeat(CameraViewPayload.MAX_NAME + 3);
		CameraViewPayload.Link clipped = new CameraViewPayload.Link(longName, -4.0F, -2);
		assertEquals(CameraViewPayload.MAX_NAME, clipped.construction().length());
		assertEquals(0.0F, clipped.distance());
		assertEquals(0, clipped.range());
	}
}
