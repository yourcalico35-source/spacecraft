package com.spacecraft.client.suit.look.model;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Construit une pièce à partir de pavés, comme dans Blockbench : coin, taille, matière. Repère des modèles de Minecraft, 16 unités par
 * bloc : y vers le bas, l'avant du joueur en -z, sa droite en -x.
 *
 * <p>Une face entièrement enfermée dans un autre pavé opaque de la même partie ne peut jamais se voir : {@link #build} l'ôte. Les pavés
 * sont convexes, il suffit donc que les quatre coins soient à l'intérieur.
 */
final class PieceBuilder {
	private static final Direction[] SIDES = Direction.values();
	/** Un coin compte comme enfermé à partir de cette profondeur (unités) : deux faces au même niveau restent toutes les deux. */
	private static final float BURIED = 0.005F;
	/** Surface (unités²) de la plus grande face d'un pavé à partir de laquelle il se dessine encore de loin. */
	private static final float FAR_AREA = 21.0F;

	/** Pavé posé, dans son repère droit ; {@code tilt} le mène au repère de l'os. */
	private record Box(Material material, float x0, float y0, float z0, float x1, float y1, float z1, @Nullable Matrix4f tilt, @Nullable Matrix4f untilt) {
		boolean hides() {
			return material != Material.GLASS && material != Material.FLAME;
		}

		/** Ce point du repère de l'os est-il à l'intérieur ? {@code work} est un vecteur de travail. */
		boolean encloses(Vector3f point, Vector3f work) {
			work.set(point);
			if (untilt != null) {
				untilt.transformPosition(work);
			}
			return work.x > x0 + BURIED && work.x < x1 - BURIED && work.y > y0 + BURIED && work.y < y1 - BURIED
				&& work.z > z0 + BURIED && work.z < z1 - BURIED;
		}

		float largestFace() {
			float w = x1 - x0;
			float h = y1 - y0;
			float d = z1 - z0;
			return Math.max(w * h, Math.max(w * d, h * d));
		}
	}

	private final AtlasPlan atlas;
	private final boolean mirrored;
	private final List<Box> fixed = new ArrayList<>();
	private final List<Box> moving = new ArrayList<>();
	private final List<Box> flames = new ArrayList<>();
	private List<Box> target = fixed;
	private @Nullable Matrix4f tilt;
	private @Nullable Matrix4f untilt;

	PieceBuilder(AtlasPlan atlas, boolean mirrored) {
		this.atlas = atlas;
		this.mirrored = mirrored;
	}

	/** Les pavés suivants bougent avec la visière, ou avec la cape. */
	PieceBuilder moving() {
		target = moving;
		return this;
	}

	/** Incline les pavés suivants autour d'un point ; angles en degrés. */
	PieceBuilder tilt(float px, float py, float pz, float rx, float ry, float rz) {
		tilt = new Matrix4f().translate(px, py, pz)
			.rotateZYX((float) Math.toRadians(rz), (float) Math.toRadians(ry), (float) Math.toRadians(rx))
			.translate(-px, -py, -pz);
		untilt = new Matrix4f(tilt).invert();
		return this;
	}

	PieceBuilder straight() {
		tilt = null;
		untilt = null;
		return this;
	}

	/** Flammes sous deux tuyères symétriques ; (x, y, z) est le coin haut de celle de droite. */
	PieceBuilder flames(float x, float y, float z, float w, float d) {
		target = flames;
		pair(Material.FLAME, x, y, z, w, 5.0F, d);
		pair(Material.FLAME, x + w * 0.22F, y, z + d * 0.22F, w * 0.56F, 8.0F, d * 0.56F);
		target = fixed;
		return this;
	}

	/** Disque à huit pans, vu de face ou de dos ; (cx, cy) est son centre. */
	PieceBuilder disc(Material material, float cx, float cy, float z, float radius, float depth) {
		float half = radius * 0.4142F;
		for (int i = 0; i < 4; i++) {
			// Un cheveu d'écart entre les barres : au même niveau, leurs faces scintilleraient.
			float grow = i * 0.012F;
			tilt(cx, cy, 0, 0, 0, i * 45);
			box(material, cx - radius, cy - half, z - grow, radius * 2, half * 2, depth + grow * 2);
		}
		return straight();
	}

	/** Le même pavé des deux côtés du corps. */
	PieceBuilder pair(Material material, float x, float y, float z, float w, float h, float d) {
		return box(material, x, y, z, w, h, d).box(material, -x - w, y, z, w, h, d);
	}

	PieceBuilder box(Material material, float x, float y, float z, float w, float h, float d) {
		target.add(new Box(material, x, y, z, x + w, y + h, z + d, tilt, untilt));
		return this;
	}

	PieceModel build() {
		return new PieceModel(part(fixed), part(moving), List.copyOf(quads(flames)));
	}

	private PieceModel.Part part(List<Box> boxes) {
		List<Quad> solid = new ArrayList<>();
		List<Quad> glass = new ArrayList<>();
		int farSolid = 0;
		int farGlass = 0;
		for (boolean far : new boolean[] {true, false}) {
			for (Box box : boxes) {
				if (box.largestFace() >= FAR_AREA == far) {
					addVisible(box, boxes, box.material == Material.GLASS ? glass : solid);
				}
			}
			if (far) {
				farSolid = solid.size();
				farGlass = glass.size();
			}
		}
		return new PieceModel.Part(List.copyOf(solid), farSolid, List.copyOf(glass), farGlass);
	}

	private List<Quad> quads(List<Box> boxes) {
		List<Quad> quads = new ArrayList<>();
		boxes.forEach(box -> addVisible(box, boxes, quads));
		return quads;
	}

	private void addVisible(Box box, List<Box> all, List<Quad> quads) {
		Direction only = box.material == Material.GLASS ? outward(box) : null;
		Vector3f work = new Vector3f();
		for (Direction side : SIDES) {
			// Une flamme n'a pas de bout net : ni dessus ni dessous.
			if (only != null && only != side || box.material == Material.FLAME && side.getAxis() == Direction.Axis.Y) {
				continue;
			}
			Vector3f[] corners = corners(box, side);
			if (!buried(box, corners, all, work)) {
				quads.add(face(box, side, corners));
			}
		}
	}

	private static boolean buried(Box box, Vector3f[] corners, List<Box> all, Vector3f work) {
		for (Box other : all) {
			if (other != box && other.hides() && other.encloses(corners[0], work) && other.encloses(corners[1], work)
				&& other.encloses(corners[2], work) && other.encloses(corners[3], work)) {
				return true;
			}
		}
		return false;
	}

	/** Une vitre n'a qu'une face, celle du dehors : deux faces transparentes superposées doubleraient la teinte. */
	private static Direction outward(Box box) {
		float w = box.x1 - box.x0;
		float h = box.y1 - box.y0;
		float d = box.z1 - box.z0;
		if (w <= h && w <= d) {
			return box.x0 + box.x1 < 0 ? Direction.WEST : Direction.EAST;
		}
		if (h <= w && h <= d) {
			return (box.y0 + box.y1) / 2 < -4 ? Direction.DOWN : Direction.UP;
		}
		return box.z0 + box.z1 < 0 ? Direction.NORTH : Direction.SOUTH;
	}

	/** Coins d'une face dans l'ordre haut-gauche, haut-droite, bas-droite, bas-gauche, vus du dehors, dans le repère de l'os. */
	private static Vector3f[] corners(Box b, Direction side) {
		Vector3f[] corners = switch (side) {
			case NORTH -> new Vector3f[] {at(b.x1, b.y0, b.z0), at(b.x0, b.y0, b.z0), at(b.x0, b.y1, b.z0), at(b.x1, b.y1, b.z0)};
			case SOUTH -> new Vector3f[] {at(b.x0, b.y0, b.z1), at(b.x1, b.y0, b.z1), at(b.x1, b.y1, b.z1), at(b.x0, b.y1, b.z1)};
			case WEST -> new Vector3f[] {at(b.x0, b.y0, b.z0), at(b.x0, b.y0, b.z1), at(b.x0, b.y1, b.z1), at(b.x0, b.y1, b.z0)};
			case EAST -> new Vector3f[] {at(b.x1, b.y0, b.z1), at(b.x1, b.y0, b.z0), at(b.x1, b.y1, b.z0), at(b.x1, b.y1, b.z1)};
			case DOWN -> new Vector3f[] {at(b.x1, b.y0, b.z1), at(b.x0, b.y0, b.z1), at(b.x0, b.y0, b.z0), at(b.x1, b.y0, b.z0)};
			case UP -> new Vector3f[] {at(b.x1, b.y1, b.z0), at(b.x0, b.y1, b.z0), at(b.x0, b.y1, b.z1), at(b.x1, b.y1, b.z1)};
		};
		if (b.tilt != null) {
			for (Vector3f corner : corners) {
				b.tilt.transformPosition(corner);
			}
		}
		return corners;
	}

	private static Vector3f at(float x, float y, float z) {
		return new Vector3f(x, y, z);
	}

	private Quad face(Box box, Direction side, Vector3f[] corners) {
		float w = box.x1 - box.x0;
		float h = box.y1 - box.y0;
		float d = box.z1 - box.z0;
		AtlasPlan.Tile tile = atlas.tile(box.material, side.getAxis() == Direction.Axis.X ? d : w, side.getAxis() == Direction.Axis.Y ? d : h,
			side == Direction.UP);
		Vector3f normal = new Vector3f(side.getStepX(), side.getStepY(), side.getStepZ());
		if (box.tilt != null) {
			box.tilt.transformDirection(normal);
		}
		float[] packed = new float[12];
		for (int i = 0; i < 4; i++) {
			// Le miroir inverse le sens des faces : on inverse aussi l'ordre des coins. Le léger décalage en z évite que les jambes
			// gauche et droite scintillent là où elles se touchent.
			Vector3f corner = corners[mirrored ? 3 - i : i];
			packed[i * 3] = (mirrored ? -corner.x : corner.x) / 16.0F;
			packed[i * 3 + 1] = corner.y / 16.0F;
			packed[i * 3 + 2] = (mirrored ? corner.z * 1.008F : corner.z) / 16.0F;
		}
		return new Quad(packed, mirrored ? -normal.x : normal.x, normal.y, normal.z, box.material, tile, mirrored);
	}
}
