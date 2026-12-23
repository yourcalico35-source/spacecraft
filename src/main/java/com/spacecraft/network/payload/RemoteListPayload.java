package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (REMOTE_CONTROL_DESIGN, lot 3) : drones joignables par le joueur ({@code RemoteCandidates}), en réponse à
 * {@link RemoteRequestPayload.Op#LIST}, triés par distance, au plus {@value #MAX_LINES} lignes. Rien d'un drone que le joueur n'a pas
 * le droit de commander n'y figure, pas même son nom.
 *
 * @param lines lignes de la liste (copie non modifiable)
 */
public record RemoteListPayload(List<Line> lines) implements CustomPacketPayload {
	public static final Type<RemoteListPayload> TYPE = new Type<>(SpaceCraft.id("remote_list"));
	public static final StreamCodec<RegistryFriendlyByteBuf, RemoteListPayload> CODEC = CustomPacketPayload.codec(
		RemoteListPayload::write, RemoteListPayload::read);
	/** Lignes au plus par liste. */
	public static final int MAX_LINES = 32;
	/** Longueur au plus d'un nom (caractères UTF-16), coupé au-delà sans couper une paire de substitution. */
	public static final int MAX_NAME = 64;

	/**
	 * Une ligne : une commande à distance d'un drone chargé ({@code shipId ≥ 0}, prise en main par
	 * {@link RemoteRequestPayload#take}), ou un drone hors zone ({@code shipId = -1}, joint par {@link RemoteRequestPayload#join}).
	 *
	 * @param ship        UUID du drone
	 * @param shipId      identifiant d'entité du drone chargé, -1 hors zone
	 * @param control     position locale de la commande à distance (drone chargé), {@link BlockPos#ZERO} hors zone
	 * @param shipName    nom du drone, vide : nom par défaut (traduit par le client)
	 * @param controlName nom donné à la commande à distance, vide : nom du bloc (drone chargé seulement)
	 * @param distance    distance du corps au drone (m, arrondie ; dernière position connue hors zone)
	 * @param range       portée de l'antenne du drone qui couvre le corps (m)
	 */
	public record Line(UUID ship, int shipId, BlockPos control, String shipName, String controlName, int distance, int range) {
		public Line {
			control = control.immutable();
			shipName = clip(shipName);
			controlName = clip(controlName);
			distance = Math.max(0, distance);
			range = Math.max(0, range);
		}

		/** Drone chargé (prise en main directe) ? */
		public boolean loaded() {
			return shipId >= 0;
		}
	}

	public RemoteListPayload {
		if (lines.size() > MAX_LINES) {
			throw new IllegalArgumentException("Liste de drones trop longue : " + lines.size());
		}
		lines = List.copyOf(lines);
	}

	/** {@code name} coupé à {@value #MAX_NAME} caractères (jamais au milieu d'une paire de substitution). */
	static String clip(String name) {
		if (name.length() <= MAX_NAME) {
			return name;
		}
		int end = Character.isHighSurrogate(name.charAt(MAX_NAME - 1)) ? MAX_NAME - 1 : MAX_NAME;
		return name.substring(0, end);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(lines.size());
		for (Line line : lines) {
			buf.writeUUID(line.ship());
			buf.writeVarInt(line.shipId() + 1);
			if (line.loaded()) {
				buf.writeBlockPos(line.control());
			}
			buf.writeUtf(line.shipName(), MAX_NAME);
			buf.writeUtf(line.controlName(), MAX_NAME);
			buf.writeVarInt(line.distance());
			buf.writeVarInt(line.range());
		}
	}

	private static RemoteListPayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_LINES) {
			throw new DecoderException("Liste de drones invalide : " + count + " lignes");
		}
		List<Line> lines = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			UUID ship = buf.readUUID();
			int shipId = buf.readVarInt() - 1;
			BlockPos control = shipId >= 0 ? buf.readBlockPos() : BlockPos.ZERO;
			String shipName = buf.readUtf(MAX_NAME);
			String controlName = buf.readUtf(MAX_NAME);
			int distance = buf.readVarInt();
			int range = buf.readVarInt();
			lines.add(new Line(ship, shipId, control, shipName, controlName, distance, range));
		}
		return new RemoteListPayload(lines);
	}

	@Override
	public Type<RemoteListPayload> type() {
		return TYPE;
	}
}
