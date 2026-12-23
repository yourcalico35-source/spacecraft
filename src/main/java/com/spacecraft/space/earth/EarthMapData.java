package com.spacecraft.space.earth;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Optional;
import java.util.stream.IntStream;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Cache persistant de la carte de la Terre ({@code SavedData} {@code spacecraft:earth_map}, serveur ; P6C_DESIGN §G) :
 * l'ancre de la carte dans l'Overworld (le point d'apparition au premier démarrage, gardé ensuite même si le point
 * d'apparition change, sauf {@code /spacecraft earth regenerate recenter}), l'empreinte du calcul, la palette et les octets
 * compressés ({@link EarthMapFormat}). Au démarrage, une empreinte identique évite le calcul ; sinon la carte est refaite.
 */
public final class EarthMapData extends SavedData {
	private static final Codec<EarthMapData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.DOUBLE.optionalFieldOf("anchor_x").forGetter(data -> data.anchor.map(Anchor::x)),
		Codec.DOUBLE.optionalFieldOf("anchor_z").forGetter(data -> data.anchor.map(Anchor::z)),
		Codec.STRING.optionalFieldOf("fingerprint", "").forGetter(data -> data.fingerprint),
		// Sans valeur par défaut : un IntStream ne se lit qu'une fois, une valeur partagée échouerait au second chargement.
		Codec.INT_STREAM.optionalFieldOf("palette").forGetter(data -> Optional.of(Arrays.stream(data.palette))),
		Codec.BYTE_BUFFER.optionalFieldOf("map").forGetter(data -> Optional.of(ByteBuffer.wrap(data.compressed)))
	).apply(instance, EarthMapData::new));
	public static final SavedDataType<EarthMapData> TYPE = new SavedDataType<>(SpaceCraft.id("earth_map"), EarthMapData::new, CODEC, null);

	/** Ancre de la carte (x, z de l'Overworld). */
	public record Anchor(double x, double z) {
	}

	/** Carte en cache : palette ARGB et octets bruts compressés. */
	public record Cached(int[] palette, byte[] compressed) {
	}

	private Optional<Anchor> anchor = Optional.empty();
	private String fingerprint = "";
	private int[] palette = new int[0];
	private byte[] compressed = new byte[0];

	public EarthMapData() {
	}

	private EarthMapData(Optional<Double> anchorX, Optional<Double> anchorZ, String fingerprint, Optional<IntStream> palette,
		Optional<ByteBuffer> map) {
		if (anchorX.isPresent() && anchorZ.isPresent() && Double.isFinite(anchorX.get()) && Double.isFinite(anchorZ.get())) {
			this.anchor = Optional.of(new Anchor(anchorX.get(), anchorZ.get()));
		}
		this.fingerprint = fingerprint;
		this.palette = palette.map(IntStream::toArray).orElseGet(() -> new int[0]);
		this.compressed = map.map(buffer -> {
			byte[] bytes = new byte[buffer.remaining()];
			buffer.duplicate().get(bytes);
			return bytes;
		}).orElseGet(() -> new byte[0]);
	}

	public static EarthMapData get(MinecraftServer server) {
		return server.getDataStorage().computeIfAbsent(TYPE);
	}

	public Optional<Anchor> anchor() {
		return anchor;
	}

	public void setAnchor(double x, double z) {
		Anchor next = new Anchor(x, z);
		if (!anchor.equals(Optional.of(next))) {
			anchor = Optional.of(next);
			setDirty();
		}
	}

	public String fingerprint() {
		return fingerprint;
	}

	/** Carte en cache pour cette empreinte, si elle existe et n'est pas vide. */
	public Optional<Cached> cached(String expected) {
		if (!fingerprint.equals(expected) || palette.length == 0 || compressed.length == 0) {
			return Optional.empty();
		}
		return Optional.of(new Cached(palette.clone(), compressed.clone()));
	}

	/** Nouvelle carte calculée. */
	public void store(String fingerprint, int[] palette, byte[] compressed) {
		this.fingerprint = fingerprint;
		this.palette = palette.clone();
		this.compressed = compressed.clone();
		setDirty();
	}

	/** Carte oubliée (empreinte vide) : le prochain démarrage la recalcule. */
	public void invalidate() {
		if (!fingerprint.isEmpty() || compressed.length > 0) {
			fingerprint = "";
			palette = new int[0];
			compressed = new byte[0];
			setDirty();
		}
	}
}
