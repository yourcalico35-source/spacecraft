package com.spacecraft.client.pressure;

import com.spacecraft.network.payload.RoomDebugPayload;
import com.spacecraft.pressure.RoomStatus;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Collection;
import java.util.Collections;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Superposition de débogage des pièces, côté client (P7_DESIGN §11.2) : pièces reçues par {@link RoomDebugPayload}, par hôte
 * (monde, ou vaisseau en coordonnées locales), avec leur maillage précalculé à la réception : une face translucide, rentrée
 * de {@value #INSET}, entre chaque case de la pièce et chaque case voisine hors pièce, plus un petit cube à chaque brèche.
 * Aucun calcul de pièce ici. Vidée au changement de niveau et à la déconnexion.
 */
public final class ClientRoomDebug {
	/** Retrait des faces vers l'intérieur de la case (évite le scintillement contre les blocs). */
	static final float INSET = 0.002F;
	private static final float BREACH_HALF = 0.22F;
	private static final int ALPHA = 0x40;
	private static final int BREACH_COLOR = 0xD0FF6A1A;

	/**
	 * Pièce prête à dessiner.
	 *
	 * @param faces   quadrilatères (4 sommets × xyz) des parois de la pièce
	 * @param breach  quadrilatères des marqueurs de brèche
	 * @param center  point de l'étiquette, au-dessus de la boîte (repère de l'hôte)
	 */
	public record ClientRoom(RoomDebugPayload.RoomView view, float[] faces, float[] breach, int color, Vec3 center) {
		public RoomStatus status() {
			return RoomStatus.byOrdinal(view.status());
		}
	}

	private static final Int2ObjectOpenHashMap<Int2ObjectOpenHashMap<ClientRoom>> HOSTS = new Int2ObjectOpenHashMap<>();

	private ClientRoomDebug() {
	}

	public static void accept(RoomDebugPayload payload) {
		if (payload.clearAll()) {
			HOSTS.clear();
		}
		Int2ObjectOpenHashMap<ClientRoom> rooms = HOSTS.computeIfAbsent(payload.hostId(), host -> new Int2ObjectOpenHashMap<>());
		for (int id : payload.removed()) {
			rooms.remove(id);
		}
		for (RoomDebugPayload.RoomView view : payload.rooms()) {
			rooms.put(view.id(), build(view));
		}
		if (rooms.isEmpty()) {
			HOSTS.remove(payload.hostId());
		}
	}

	public static void clear() {
		HOSTS.clear();
	}

	public static boolean isEmpty() {
		return HOSTS.isEmpty();
	}

	/** Pièces par hôte ({@link RoomDebugPayload#WORLD} ou identifiant de vaisseau). */
	public static Collection<Int2ObjectMap.Entry<Int2ObjectOpenHashMap<ClientRoom>>> hosts() {
		return Collections.unmodifiableCollection(HOSTS.int2ObjectEntrySet());
	}

	/** Nombre de pièces affichées (tests). */
	public static int roomCount() {
		int count = 0;
		for (Int2ObjectOpenHashMap<ClientRoom> rooms : HOSTS.values()) {
			count += rooms.size();
		}
		return count;
	}

	private static ClientRoom build(RoomDebugPayload.RoomView view) {
		LongOpenHashSet cells = new LongOpenHashSet(view.cells());
		FloatArrayList faces = new FloatArrayList();
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxY = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (long cell : view.cells()) {
			int x = BlockPos.getX(cell);
			int y = BlockPos.getY(cell);
			int z = BlockPos.getZ(cell);
			minX = Math.min(minX, x);
			minZ = Math.min(minZ, z);
			maxX = Math.max(maxX, x);
			maxY = Math.max(maxY, y);
			maxZ = Math.max(maxZ, z);
			for (Direction direction : Direction.values()) {
				if (!cells.contains(BlockPos.offset(cell, direction))) {
					face(faces, x, y, z, direction, INSET);
				}
			}
		}
		FloatArrayList breach = new FloatArrayList();
		long[] breaches = view.breaches();
		for (int i = 0; i + 1 < breaches.length; i += 2) {
			BlockPos inner = BlockPos.of(breaches[i]);
			BlockPos outer = BlockPos.of(breaches[i + 1]);
			Vec3 middle = Vec3.atCenterOf(inner).add(Vec3.atCenterOf(outer)).scale(0.5);
			cube(breach, (float) middle.x, (float) middle.y, (float) middle.z, BREACH_HALF);
		}
		// Étiquette au-dessus du plafond de la pièce (la plus haute case + le bloc du plafond), lisible de l'extérieur.
		Vec3 center = view.cells().length == 0 ? Vec3.ZERO : new Vec3((minX + maxX + 1) / 2.0, maxY + 2.4, (minZ + maxZ + 1) / 2.0);
		return new ClientRoom(view, faces.toFloatArray(), breach.toFloatArray(), color(view), center);
	}

	/** Étanche : du rouge (0 %) au cyan (100 %) ; qui fuit : rouge ; en attente : gris. */
	static int color(RoomDebugPayload.RoomView view) {
		return switch (RoomStatus.byOrdinal(view.status())) {
			case SEALED -> {
				float level = Mth.clamp(view.level(), 0.0F, 1.0F);
				yield ARGB.color(ALPHA, Mth.lerpInt(level, 0xFF, 0x30), Mth.lerpInt(level, 0x30, 0xE0), Mth.lerpInt(level, 0x30, 0xFF));
			}
			case LEAKING -> ARGB.color(ALPHA, 0xFF, 0x28, 0x28);
			case PENDING -> ARGB.color(ALPHA, 0xA0, 0xA0, 0xA0);
		};
	}

	/** Couleur opaque de l'étiquette d'une pièce. */
	static int labelColor(ClientRoom room) {
		return ARGB.opaque(room.color());
	}

	static int breachColor() {
		return BREACH_COLOR;
	}

	/** Face {@code direction} de la case {@code (x, y, z)}, rentrée de {@code inset} vers l'intérieur. */
	private static void face(FloatArrayList out, int x, int y, int z, Direction direction, float inset) {
		float x0 = x + inset;
		float y0 = y + inset;
		float z0 = z + inset;
		float x1 = x + 1 - inset;
		float y1 = y + 1 - inset;
		float z1 = z + 1 - inset;
		switch (direction) {
			case DOWN -> quad(out, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
			case UP -> quad(out, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
			case NORTH -> quad(out, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0);
			case SOUTH -> quad(out, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
			case WEST -> quad(out, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
			case EAST -> quad(out, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);
		}
	}

	private static void cube(FloatArrayList out, float cx, float cy, float cz, float half) {
		float x0 = cx - half;
		float y0 = cy - half;
		float z0 = cz - half;
		float x1 = cx + half;
		float y1 = cy + half;
		float z1 = cz + half;
		quad(out, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
		quad(out, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
		quad(out, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0);
		quad(out, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
		quad(out, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
		quad(out, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);
	}

	private static void quad(FloatArrayList out, float... vertices) {
		out.addElements(out.size(), vertices);
	}
}
