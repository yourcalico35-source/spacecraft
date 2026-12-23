package com.spacecraft.ship.dock;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.joint.JointEnd;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.util.StringRepresentable;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Lien d'amarrage porté par un vaisseau (P8_DESIGN §5.2) : connecteur verrouillé ({@link Kind#CONNECTOR}), train
 * d'atterrissage / plaque magnétique verrouillé sur un autre vaisseau ({@link Kind#GEAR}) ou articulation entre une base et
 * sa tête ({@link Kind#JOINT}, P9 lot 1). Chaque extrémité porte le sien (D6) : le vaisseau dans son NBT ({@code dock}), un
 * connecteur ou une base d'articulation du monde dans sa block entity.
 *
 * <p>Lien {@code JOINT} (P9_DESIGN §5.3) : {@code joint} porte la géométrie (repère de la base) et le côté ;
 * {@code transform} est la transformation à θ = 0 (« zéro »), et la transformation réelle du tick est
 * {@link #liveTransform}{@code (θ)}, θ étant lu dans la block entity de la base (source unique, D4). Réindexations
 * ({@link #rekeyOther}, {@link #remapSelf}) : la géométrie suit la base.
 *
 * <p>Lien {@code GEAR} (remorquage, P8_DESIGN §5.6) : {@code mode} dit comment il a été posé (verrouillage automatique
 * d'atterrissage, touche P sur un vaisseau de son équipage ou public, saisie d'un vaisseau d'un autre équipage), {@code side}
 * de quel côté de la prise est ce vaisseau (celui qui porte le patin, ou le pont touché). Les liens d'avant le remorquage se
 * relisent {@link LockMode#AUTO} et {@link GearSide#UNKNOWN} (côté deviné d'après le bloc) ; les défauts ne sont pas écrits :
 * un lien d'avant relu puis réécrit garde son NBT d'avant, mais tout lien de patin posé depuis, automatique compris, écrit son
 * côté ({@code side}), et seul le mode {@code auto} reste implicite. Un lien qui n'est pas un patin a toujours les défauts.
 *
 * @param kind      connecteur ou patin
 * @param selfPos   bloc local de ce vaisseau (connecteur, patin ; côté porteur d'un patin : bloc touché)
 * @param other     l'autre extrémité
 * @param otherPos  bloc de l'autre extrémité (local à l'autre vaisseau, ou position monde d'un connecteur du monde)
 * @param transform repère local de ce vaisseau → repère local de l'autre (monde pour un connecteur du monde), en blocs
 * @param axial     {@code transform} est l'une des 24 rotations axiales avec une translation entière (connecteurs alignés)
 * @param joint     données d'articulation (lien {@code JOINT} seulement), sinon null
 * @param mode      pose d'un lien de patin ({@link LockMode#AUTO} pour tout autre lien)
 * @param side      côté d'un lien de patin ({@link GearSide#UNKNOWN} pour tout autre lien, ou un patin d'avant le remorquage)
 */
public record DockLink(Kind kind, BlockPos selfPos, Endpoint other, BlockPos otherPos, LocalTransform transform, boolean axial,
		@Nullable JointEnd joint, LockMode mode, GearSide side) {
	/**
	 * Nature du lien : les connecteurs partagent les réseaux, les patins non (P8_DESIGN §5.6) ; une articulation partage
	 * l'énergie, pas les convoyeurs (P9 D5).
	 */
	public enum Kind implements StringRepresentable {
		CONNECTOR, GEAR, JOINT;

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * Pose d'un lien de patin (P8_DESIGN §5.6) : verrouillage automatique d'atterrissage, qui saute à la première commande du
	 * pilote du vaisseau du patin ; touche P sur un vaisseau de son équipage ou public ({@code MANUAL}) ; saisie d'un vaisseau
	 * d'un autre équipage ({@code GRAB}, la seule qui exempte le remorqueur de la règle 2.C1). Les deux derniers tiennent jusqu'au
	 * prochain P, au patin cassé ou à l'arrachement.
	 */
	public enum LockMode implements StringRepresentable {
		AUTO, MANUAL, GRAB;

		public static final Codec<LockMode> CODEC = StringRepresentable.fromEnum(LockMode::values);

		/** Posé à la main (touche P) : tenu malgré les commandes du pilote. */
		public boolean manual() {
			return this != AUTO;
		}

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** Côté d'un lien de patin : vaisseau qui porte le patin, pont touché, ou inconnu (lien d'avant le remorquage). */
	public enum GearSide implements StringRepresentable {
		UNKNOWN, PAD, DECK;

		public static final Codec<GearSide> CODEC = StringRepresentable.fromEnum(GearSide::values);

		/** Le côté vu de l'autre extrémité. */
		public GearSide flipped() {
			return switch (this) {
				case PAD -> DECK;
				case DECK -> PAD;
				case UNKNOWN -> UNKNOWN;
			};
		}

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** Quaternion sauvegardé (x, y, z, w), fini et non nul. */
	public static final Codec<Quaterniondc> QUATERNION_CODEC = Codec.DOUBLE.listOf().comapFlatMap(list -> {
		if (list.size() != 4) {
			return DataResult.error(() -> "quaternion de " + list.size() + " composantes");
		}
		Quaterniond q = new Quaterniond(list.get(0), list.get(1), list.get(2), list.get(3));
		double length = q.lengthSquared();
		return Double.isFinite(length) && length > 1.0e-12 ? DataResult.success(q.normalize()) : DataResult.error(() -> "quaternion invalide " + list);
	}, q -> List.of(q.x(), q.y(), q.z(), q.w()));

	/** Vecteur sauvegardé (x, y, z), fini. */
	public static final Codec<Vector3dc> VECTOR_CODEC = Codec.DOUBLE.listOf().comapFlatMap(list -> {
		if (list.size() != 3 || !list.stream().allMatch(Double::isFinite)) {
			return DataResult.error(() -> "vecteur invalide " + list);
		}
		return DataResult.success(new Vector3d(list.get(0), list.get(1), list.get(2)));
	}, v -> List.of(v.x(), v.y(), v.z()));

	public static final Codec<DockLink> CODEC = RecordCodecBuilder.<DockLink>create(instance -> instance.group(
		Kind.CODEC.fieldOf("kind").forGetter(DockLink::kind),
		BlockPos.CODEC.fieldOf("self").forGetter(DockLink::selfPos),
		Endpoint.CODEC.fieldOf("other").forGetter(DockLink::other),
		BlockPos.CODEC.fieldOf("other_pos").forGetter(DockLink::otherPos),
		QUATERNION_CODEC.fieldOf("rotation").forGetter((DockLink link) -> link.transform().rotation()),
		VECTOR_CODEC.fieldOf("translation").forGetter((DockLink link) -> link.transform().translation()),
		Codec.BOOL.optionalFieldOf("axial", false).forGetter(DockLink::axial),
		JointEnd.CODEC.optionalFieldOf("joint").forGetter((DockLink link) -> Optional.ofNullable(link.joint())),
		// Remorquage : clés facultatives, défauts non écrits ; une valeur illisible redonne le défaut sans perdre le lien.
		LockMode.CODEC.lenientOptionalFieldOf("mode", LockMode.AUTO).forGetter(DockLink::mode),
		GearSide.CODEC.lenientOptionalFieldOf("side", GearSide.UNKNOWN).forGetter(DockLink::side)
	).apply(instance, (kind, self, other, otherPos, rotation, translation, axial, joint, mode, side) ->
		new DockLink(kind, self, other, otherPos, new LocalTransform(rotation, translation), axial, joint.orElse(null), mode, side)))
		.validate(link -> link.kind() == Kind.JOINT && link.joint() == null
			? DataResult.error(() -> "lien d'articulation sans géométrie") : DataResult.success(link));

	public DockLink {
		selfPos = selfPos.immutable();
		otherPos = otherPos.immutable();
		if (kind != Kind.JOINT) {
			joint = null;
		}
		// Mode et côté n'ont de sens que pour un patin ; null : défaut.
		if (kind != Kind.GEAR || mode == null) {
			mode = LockMode.AUTO;
		}
		if (kind != Kind.GEAR || side == null) {
			side = GearSide.UNKNOWN;
		}
	}

	/** Lien sans articulation (connecteur, patin automatique de côté inconnu). */
	public DockLink(Kind kind, BlockPos selfPos, Endpoint other, BlockPos otherPos, LocalTransform transform, boolean axial) {
		this(kind, selfPos, other, otherPos, transform, axial, null);
	}

	/** Lien d'avant le remorquage (patin automatique de côté inconnu). */
	public DockLink(Kind kind, BlockPos selfPos, Endpoint other, BlockPos otherPos, LocalTransform transform, boolean axial,
			@Nullable JointEnd joint) {
		this(kind, selfPos, other, otherPos, transform, axial, joint, LockMode.AUTO, GearSide.UNKNOWN);
	}

	/** Le même lien vu de l'autre extrémité ({@code self} : endpoint de ce vaisseau) : même mode, côté échangé. */
	public DockLink reversed(Endpoint self) {
		return new DockLink(kind, otherPos, self, selfPos, transform.inverse(), axial, joint == null ? null : joint.flipped(), mode,
			side.flipped());
	}

	/**
	 * Transformation « repère local de ce vaisseau → repère local de l'autre » au tick courant : {@link #transform} pour un
	 * lien rigide, celle de l'articulation à la valeur {@code value} pour un lien {@code JOINT}.
	 */
	public LocalTransform liveTransform(double value) {
		return joint == null ? transform : joint.live(transform, value);
	}

	/** Vrai si {@code other} est le lien réciproque de celui-ci (porté par l'autre extrémité, {@code self} : ce vaisseau). */
	public boolean isReciprocal(DockLink other, Endpoint self) {
		return other.kind == kind && other.selfPos.equals(otherPos) && other.otherPos.equals(selfPos) && other.other.equals(self);
	}

	/**
	 * L'autre extrémité a changé d'identité ({@code to}) et ses positions locales passent par {@code mapping} (identité pour
	 * une scission ; rotation et décalage d'une fusion) : position et transformation réécrites.
	 */
	public DockLink rekeyOther(Endpoint to, LocalMapping mapping) {
		LocalTransform map = continuous(mapping);
		JointEnd mapped = joint == null || joint.base() ? joint : joint.baseMapped(map);
		return new DockLink(kind, selfPos, to, mapping.apply(otherPos), map.compose(transform), axial, mapped, mode, side);
	}

	/**
	 * Ce vaisseau a été réindexé ({@code mapping} : ancien repère local → nouveau) : position et transformation réécrites
	 * (et géométrie de l'articulation s'il en porte la base).
	 */
	public DockLink remapSelf(LocalMapping mapping) {
		LocalTransform map = continuous(mapping);
		JointEnd mapped = joint != null && joint.base() ? joint.baseMapped(map) : joint;
		return new DockLink(kind, mapping.apply(selfPos), other, otherPos, transform.compose(map.inverse()), axial, mapped, mode, side);
	}

	/**
	 * Application continue d'une {@link LocalMapping} (point : {@code p' = M·(p − ½) + t + ½}), soit une transformation
	 * rigide de translation {@code t + ½ − M·½}.
	 */
	public static LocalTransform continuous(LocalMapping mapping) {
		Vector3d half = mapping.rotation().transform(0.5, 0.5, 0.5, new Vector3d());
		Vector3d translation = new Vector3d(mapping.offset().getX() + 0.5 - half.x, mapping.offset().getY() + 0.5 - half.y,
			mapping.offset().getZ() + 0.5 - half.z);
		return new LocalTransform(mapping.rotation().toQuaternion(), translation);
	}
}
