package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.remote.camera.CameraRef;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (REMOTE_CONTROL_DESIGN, complément D13 §2, lot 6B) : caméras que le joueur peut regarder, en réponse à
 * {@link CameraViewRequestPayload.Op#LIST} ({@code CameraDirectory}) : caméras locales (construction du poste ou du drone) d'abord, puis
 * celles des constructions liées par antenne, de la plus proche à la plus lointaine, au plus {@value #MAX_ENTRIES} entrées. Une station
 * hors zone tient en une ligne, désignée par son antenne, à joindre ({@link CameraViewRequestPayload#join}). Rien d'une construction que
 * le joueur n'a pas le droit de commander n'y figure.
 *
 * @param entries entrées de la liste (copie non modifiable, coupée à {@value #MAX_ENTRIES})
 */
public record CameraListPayload(List<Entry> entries) implements CustomPacketPayload {
	public static final Type<CameraListPayload> TYPE = new Type<>(SpaceCraft.id("camera_list"));
	public static final StreamCodec<RegistryFriendlyByteBuf, CameraListPayload> CODEC = CustomPacketPayload.codec(
		CameraListPayload::write, CameraListPayload::read);
	/** Entrées au plus par réponse. */
	public static final int MAX_ENTRIES = 64;
	/** Longueur au plus d'un nom (caractères UTF-16), coupé au-delà sans couper une paire de substitution. */
	public static final int MAX_NAME = RemoteListPayload.MAX_NAME;

	/**
	 * Une entrée : une caméra chargée ({@code loaded}, ouverte par {@link CameraViewRequestPayload#enter}), ou une station hors zone
	 * ({@code loaded} faux : {@code ref} désigne son antenne, jointe par {@link CameraViewRequestPayload#join}).
	 *
	 * @param ref          caméra, ou antenne de la station hors zone
	 * @param name         nom de la caméra (vide : nom du bloc, traduit par le client ; vide hors zone)
	 * @param construction nom de la construction : vaisseau nommé, sinon libellé de l'antenne qui relie (vide : nom par défaut)
	 * @param distance     distance du corps (m, arrondie) : à la caméra pour une locale, à l'antenne qui relie sinon
	 * @param range        portée de l'antenne qui relie (m) ; 0 pour une caméra locale
	 * @param local        caméra de la construction du poste ou du drone (sans antenne)
	 * @param loaded       construction chargée (faux : station hors zone)
	 */
	public record Entry(CameraRef ref, String name, String construction, int distance, int range, boolean local, boolean loaded) {
		public Entry {
			name = RemoteListPayload.clip(name);
			construction = RemoteListPayload.clip(construction);
			distance = Math.max(0, distance);
			range = Math.max(0, range);
		}
	}

	public CameraListPayload {
		entries = List.copyOf(entries.size() > MAX_ENTRIES ? entries.subList(0, MAX_ENTRIES) : entries);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			CameraRef.write(buf, entry.ref());
			buf.writeUtf(entry.name(), MAX_NAME);
			buf.writeUtf(entry.construction(), MAX_NAME);
			buf.writeVarInt(entry.distance());
			buf.writeVarInt(entry.range());
			buf.writeByte((entry.local() ? 1 : 0) | (entry.loaded() ? 2 : 0));
		}
	}

	private static CameraListPayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			throw new DecoderException("Liste de caméras invalide : " + count + " entrées");
		}
		List<Entry> entries = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			CameraRef ref = CameraRef.read(buf);
			String name = buf.readUtf(MAX_NAME);
			String construction = buf.readUtf(MAX_NAME);
			int distance = buf.readVarInt();
			int range = buf.readVarInt();
			int flags = buf.readUnsignedByte();
			entries.add(new Entry(ref, name, construction, distance, range, (flags & 1) != 0, (flags & 2) != 0));
		}
		return new CameraListPayload(entries);
	}

	@Override
	public Type<CameraListPayload> type() {
		return TYPE;
	}
}
