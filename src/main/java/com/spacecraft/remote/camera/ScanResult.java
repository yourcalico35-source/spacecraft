package com.spacecraft.remote.camera;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.phys.Vec3;

/**
 * Résultat d'un balayage de caméra (REMOTE_CONTROL_DESIGN, lot 6, étape 1 ; propriétés GS du lot 8) : ce que le rayon a touché en
 * premier ({@link Kind}), à quelle distance de l'œil, le point touché (monde), l'objet touché (UUID du vaisseau ou de l'entité), sa
 * vitesse (m/s), sa relation avec l'observateur (0 sans propriétaire, 1 son équipage, 2 autre), le tick du balayage, la longueur
 * balayée, si le rayon s'est arrêté au bord d'une zone non chargée (Q2 : hors des dimensions spatiales) et, pour un bloc du monde,
 * le bloc touché ({@code block}, revue du lot 7 : le point est sur sa face, partagée avec le bloc voisin). Gardé dans le NBT de la
 * caméra ({@link #CODEC}) : c'est son « dernier résultat ».
 */
public record ScanResult(Kind kind, double distance, Vec3 point, Optional<UUID> target, Vec3 velocity, int relation, long tick,
		double range, boolean unloaded, Optional<BlockPos> block) {
	/** Genres, avec leur code GS ({@code scan_kind}) : ne pas changer l'ordre. */
	public enum Kind implements StringRepresentable {
		/** Rien dans la longueur balayée. */
		NONE("none"),
		/** Bloc du monde ou d'une base (grille statique). */
		BLOCK("block"),
		/** Bloc d'un vaisseau. */
		SHIP("ship"),
		/** Joueur. */
		PLAYER("player"),
		/** Autre créature vivante. */
		CREATURE("creature");

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);
		private final String name;

		Kind(String name) {
			this.name = name;
		}

		/** Code GS ({@code scan_kind}). */
		public int code() {
			return ordinal();
		}

		@Override
		public String getSerializedName() {
			return name;
		}
	}

	/** Sans propriétaire (ou sans objet : bloc, créature). */
	public static final int UNOWNED = 0;
	/** De l'équipage de l'observateur. */
	public static final int CREW = 1;
	/** D'un autre. */
	public static final int OTHER = 2;

	/** Aucun balayage encore. */
	public static final ScanResult NONE = new ScanResult(Kind.NONE, 0.0, Vec3.ZERO, Optional.empty(), Vec3.ZERO, UNOWNED, -1L, 0.0, false,
		Optional.empty());

	public static final Codec<ScanResult> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Kind.CODEC.optionalFieldOf("kind", Kind.NONE).forGetter(ScanResult::kind),
		Codec.DOUBLE.optionalFieldOf("distance", 0.0).forGetter(ScanResult::distance),
		Vec3.CODEC.optionalFieldOf("point", Vec3.ZERO).forGetter(ScanResult::point),
		UUIDUtil.CODEC.optionalFieldOf("target").forGetter(ScanResult::target),
		Vec3.CODEC.optionalFieldOf("velocity", Vec3.ZERO).forGetter(ScanResult::velocity),
		Codec.INT.optionalFieldOf("relation", UNOWNED).forGetter(ScanResult::relation),
		Codec.LONG.optionalFieldOf("tick", -1L).forGetter(ScanResult::tick),
		Codec.DOUBLE.optionalFieldOf("range", 0.0).forGetter(ScanResult::range),
		Codec.BOOL.optionalFieldOf("unloaded", false).forGetter(ScanResult::unloaded),
		BlockPos.CODEC.optionalFieldOf("block").forGetter(ScanResult::block)
	).apply(instance, ScanResult::new));

	public ScanResult {
		distance = Double.isFinite(distance) ? Math.max(0.0, distance) : 0.0;
		range = Double.isFinite(range) ? Math.max(0.0, range) : 0.0;
		relation = Math.clamp(relation, UNOWNED, OTHER);
		if (kind != Kind.BLOCK) {
			block = Optional.empty();
		}
	}

	/** Le rayon a-t-il touché quelque chose ? */
	public boolean hit() {
		return kind != Kind.NONE;
	}
}
