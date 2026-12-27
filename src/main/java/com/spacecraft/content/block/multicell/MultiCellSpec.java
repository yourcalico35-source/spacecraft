package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Définition d'un bloc de plusieurs cases (MULTICELL_DESIGN, décision 7) : empreinte et case principale, orientation automatique,
 * ports de convoyeur dessinés, boîtes de collision, cases qui laissent passer la lumière et cases qui montrent les états visuels.
 * Construite pas à pas ({@link #box}, puis {@link Builder}), validée à {@link Builder#build} ; tables précalculées (masques de
 * convoyeur et formes par orientation et par case) : aucune allocation sur les chemins chauds. Toutes les tables sont indexées par
 * l'indice compact des cases présentes ({@link Footprint}) : une case absente ({@link Builder#absent}) n'en a aucune.
 *
 * <p>Convoyeurs (décision 4) : une case ne se relie qu'à ses <b>ports</b> déclarés (faces de l'enveloppe) et à ses <b>faces
 * internes</b> (invisibles), qui relient les cases entre elles pour que le parcours du réseau atteigne la block entity de la case
 * principale et relie les ports.
 */
public final class MultiCellSpec {
	private static final int ORIENTATIONS = ShapeOrientation.values().length;

	private final Footprint footprint;
	private final AutoOrientation auto;
	/** Ports dessinés, repère du modèle, par case (bits {@code Direction#ordinal}). */
	private final int[] ports;
	/** Masque de convoyeur (ports et faces internes), repère de la grille, {@code [orientation][case]}. */
	private final int[][] conveyorMasks;
	/** Case voisine par chaque face de la grille ({@code -1} : face de l'enveloppe), {@code [orientation][case][face]}. */
	private final byte[][][] neighbours;
	private final boolean[] lightPassing;
	private final boolean[] visualCells;
	private final boolean visualCellsDeclared;
	private final List<double[]> boxes;
	private final VoxelShape[][] shapes;
	private final @Nullable VoxelShape[] unions = new VoxelShape[ORIENTATIONS];

	private MultiCellSpec(Builder builder, Footprint footprint, int[] ports, boolean[] lightPassing, boolean[] visualCells) {
		this.footprint = footprint;
		this.auto = builder.auto;
		int parts = footprint.parts();
		this.ports = ports;
		this.lightPassing = lightPassing;
		this.visualCells = visualCells;
		this.visualCellsDeclared = builder.anyVisual;
		this.boxes = List.copyOf(builder.boxes);
		this.conveyorMasks = new int[ORIENTATIONS][parts];
		this.neighbours = new byte[ORIENTATIONS][parts][6];
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			for (int part = 0; part < parts; part++) {
				conveyorMasks[orientation.ordinal()][part] = Footprint.rotateMask(ports[part] | footprint.internalMask(part), orientation);
				java.util.Arrays.fill(neighbours[orientation.ordinal()][part], (byte) -1);
				for (Direction face : Direction.values()) {
					int nx = footprint.x(part) + face.getStepX();
					int ny = footprint.y(part) + face.getStepY();
					int nz = footprint.z(part) + face.getStepZ();
					if (footprint.inside(nx, ny, nz)) {
						neighbours[orientation.ordinal()][part][orientation.rotation().apply(face).ordinal()] = (byte) footprint.part(nx, ny, nz);
					}
				}
			}
		}
		this.shapes = MultiCellShapes.build(footprint, boxes);
	}

	/** Début d'une définition : pavé de {@code sx × sy × sz} cases (largeur, hauteur, profondeur SE). */
	public static Builder box(int sx, int sy, int sz) {
		return new Builder(sx, sy, sz);
	}

	public Footprint footprint() {
		return footprint;
	}

	public int parts() {
		return footprint.parts();
	}

	public AutoOrientation autoOrientation() {
		return auto;
	}

	/** Ports dessinés de la case {@code part}, repère du modèle (bits {@code Direction#ordinal}). */
	public int portMask(int part) {
		return ports[part];
	}

	/** La case {@code part} a-t-elle un port sur sa face {@code face} (repère du modèle) ? */
	public boolean hasPort(int part, Direction face) {
		return (ports[part] & 1 << face.ordinal()) != 0;
	}

	/** Nombre de ports dessinés. */
	public int portCount() {
		int count = 0;
		for (int mask : ports) {
			count += Integer.bitCount(mask);
		}
		return count;
	}

	/** Faces (repère de la grille) par où la case {@code part} se relie aux convoyeurs : ports et faces internes. */
	public int conveyorMask(ShapeOrientation orientation, int part) {
		return conveyorMasks[orientation.ordinal()][part];
	}

	/**
	 * Case du même bloc derrière la face {@code side} (grille) de la case {@code part} posée dans l'orientation donnée, ou {@code -1}
	 * si cette face est sur l'enveloppe.
	 */
	public int neighbour(ShapeOrientation orientation, int part, Direction side) {
		return neighbours[orientation.ordinal()][part][side.ordinal()];
	}

	/** La case {@code part} se relie-t-elle aux convoyeurs par la face {@code side} de la grille ? */
	public boolean connectsConveyor(ShapeOrientation orientation, int part, Direction side) {
		return (conveyorMasks[orientation.ordinal()][part] & 1 << side.ordinal()) != 0;
	}

	/** Case qui laisse passer la lumière (case ouverte ou qui contient un élément tourné) : atténuation 1 au lieu de 15. */
	public boolean lightPassing(int part) {
		return lightPassing[part];
	}

	/** Case dont le modèle montre les états visuels (actif, allumé…) : seules ces cases reçoivent l'état. */
	public boolean visualCell(int part) {
		return visualCells[part];
	}

	/**
	 * {@code visualCells} déclaré ; sans déclaration, toutes les cases sont visuelles. Un bloc de plusieurs cases à état visible doit
	 * le déclarer (le datagen l'exige) : sinon l'état serait écrit sur toute l'empreinte.
	 */
	public boolean visualCellsDeclared() {
		return visualCellsDeclared;
	}

	/** Boîtes de collision déclarées (seizièmes, repère de l'empreinte) ; vide : cubes pleins. */
	public List<double[]> boxes() {
		return boxes;
	}

	/** La collision de la case {@code part} est-elle réduite (pas un cube plein) dans le repère du modèle ? */
	public boolean reducedCollision(int part) {
		return shapes[ShapeOrientation.NORTH_UP.ordinal()][part] != net.minecraft.world.phys.shapes.Shapes.block();
	}

	/** Forme (collision, contour, étanchéité) de la case {@code part} posée dans l'orientation donnée ; même instance à tous les paliers. */
	public VoxelShape shape(ShapeOrientation orientation, int part) {
		return shapes[orientation.ordinal()][part];
	}

	/** Union des formes de toutes les cases, repère de la case principale (contour), en cache par orientation. */
	public VoxelShape union(ShapeOrientation orientation) {
		VoxelShape union = unions[orientation.ordinal()];
		if (union == null) {
			union = MultiCellShapes.union(footprint, shapes[orientation.ordinal()], orientation);
			unions[orientation.ordinal()] = union;
		}
		return union;
	}

	@Override
	public String toString() {
		return "MultiCellSpec[" + footprint + ", " + auto + ", " + portCount() + " ports]";
	}

	/**
	 * Constructeur pas à pas d'une définition, validée à {@link #build}. Les appels se font dans n'importe quel ordre : ce qui dépend
	 * des cases absentes et de la case principale (ports, faces internes, cases déclarées, boîtes de collision) est vérifié à
	 * {@link #build}, une fois l'empreinte connue.
	 */
	public static final class Builder {
		private final int sx;
		private final int sy;
		private final int sz;
		private int mx;
		private int my;
		private int mz;
		private AutoOrientation auto = AutoOrientation.UPRIGHT;
		/** Cases absentes, un bit par indice dense de la boîte. */
		private long absent;
		/** Tables par indice dense de la boîte (ramenées aux indices compacts des cases présentes à {@link #build}). */
		private final int[] ports;
		private final boolean[] lightPassing;
		private final boolean[] visualCells;
		private boolean allLightPassing;
		private final List<double[]> boxes = new ArrayList<>();
		private final List<Supplier<String>> errors = new ArrayList<>();
		private boolean anyVisual;

		private Builder(int sx, int sy, int sz) {
			// Taille vérifiée par l'empreinte ; tableaux dimensionnés à la boîte pour signaler les erreurs à build.
			Footprint.of(sx, sy, sz);
			this.sx = sx;
			this.sy = sy;
			this.sz = sz;
			this.mx = (sx - 1) / 2;
			this.my = (sy - 1) / 2;
			this.mz = (sz - 1) / 2;
			int box = sx * sy * sz;
			this.ports = new int[box];
			this.lightPassing = new boolean[box];
			this.visualCells = new boolean[box];
		}

		private boolean inBox(int x, int y, int z) {
			return x >= 0 && y >= 0 && z >= 0 && x < sx && y < sy && z < sz;
		}

		private int index(int x, int y, int z) {
			return x + sx * (y + sy * z);
		}

		private boolean isAbsent(int x, int y, int z) {
			return (absent & 1L << index(x, y, z)) != 0;
		}

		private String cell(int dense) {
			return "(" + dense % sx + ", " + (dense / sx) % sy + ", " + dense / (sx * sy) + ")";
		}

		/** Machines, conteneurs, réservoirs… : haut du modèle = haut de la grille, avant vers le joueur (défaut). */
		public Builder upright() {
			this.auto = AutoOrientation.UPRIGHT;
			return this;
		}

		/** Postes de pilotage (cockpit) : haut du modèle = haut de la grille, avant dans le sens du regard du joueur qui pose. */
		public Builder uprightForward() {
			this.auto = AutoOrientation.UPRIGHT_FORWARD;
			return this;
		}

		/** Propulseurs, outils, armes : avant vers l'extérieur de la face visée. */
		public Builder faceOut() {
			this.auto = AutoOrientation.FACE_OUT;
			return this;
		}

		/** Tourelles : bas du modèle contre la face cliquée, avant dans le sens du regard (vers le haut sur un mur). */
		public Builder mountOut() {
			this.auto = AutoOrientation.MOUNT_OUT;
			return this;
		}

		/** Case principale (block entity, entrée de construction) ; par défaut la centrale, ⌊(s − 1)/2⌋ par axe. Jamais absente. */
		public Builder main(int x, int y, int z) {
			if (!inBox(x, y, z)) {
				errors.add(() -> "case principale hors de l'empreinte : (" + x + ", " + y + ", " + z + ")");
				return this;
			}
			this.mx = x;
			this.my = y;
			this.mz = z;
			return this;
		}

		/**
		 * Case absente (empreinte creuse, COCKPIT_L_DESIGN §4.1) : la case {@code (x, y, z)} de la boîte n'appartient pas au bloc (ni
		 * état, ni modèle, ni collision). Refusée hors de la boîte, deux fois, ou sur la case principale (vérifié à {@link #build}) ;
		 * les cases présentes doivent rester connexes par faces et occuper chaque tranche de la boîte ({@link Footprint}).
		 */
		public Builder absent(int x, int y, int z) {
			if (!inBox(x, y, z)) {
				errors.add(() -> "case absente hors de l'empreinte : (" + x + ", " + y + ", " + z + ")");
				return this;
			}
			if (isAbsent(x, y, z)) {
				errors.add(() -> "case déjà absente : (" + x + ", " + y + ", " + z + ")");
				return this;
			}
			absent |= 1L << index(x, y, z);
			return this;
		}

		/**
		 * Port de convoyeur dessiné sur la face {@code face} (repère du modèle) de la case {@code (x, y, z)}, sur l'enveloppe : bord de
		 * la boîte, ou face tournée vers une case absente (vérifié à {@link #build}).
		 */
		public Builder conveyorPort(int x, int y, int z, Direction face) {
			if (!inBox(x, y, z)) {
				errors.add(() -> "port hors de l'empreinte : (" + x + ", " + y + ", " + z + ") " + face);
				return this;
			}
			int part = index(x, y, z);
			int bit = 1 << face.ordinal();
			if ((ports[part] & bit) != 0) {
				errors.add(() -> "deux ports sur la même face : (" + x + ", " + y + ", " + z + ") " + face);
				return this;
			}
			ports[part] |= bit;
			return this;
		}

		/**
		 * Boîtes de collision, en seizièmes dans le repère de l'empreinte entière ({@code x0, y0, z0, x1, y1, z1} à la suite). Sans
		 * appel : cubes pleins. Une boîte ne doit entrer dans aucune case absente (vérifié à {@link #build}).
		 */
		public Builder collision(double... coordinates) {
			if (coordinates.length == 0 || coordinates.length % 6 != 0) {
				errors.add(() -> "boîtes de collision : " + coordinates.length + " nombres (multiple de 6 attendu)");
				return this;
			}
			for (int i = 0; i < coordinates.length; i += 6) {
				double[] box = {coordinates[i], coordinates[i + 1], coordinates[i + 2], coordinates[i + 3], coordinates[i + 4], coordinates[i + 5]};
				double[] limit = {16.0 * sx, 16.0 * sy, 16.0 * sz};
				boolean valid = true;
				for (int k = 0; k < 3; k++) {
					valid &= box[k] >= 0.0 && box[k + 3] <= limit[k] && box[k] < box[k + 3];
				}
				if (!valid) {
					errors.add(() -> "boîte de collision hors de l'empreinte ou vide : " + java.util.Arrays.toString(box));
					continue;
				}
				boxes.add(box);
			}
			return this;
		}

		/** Case ouverte (ou contenant un élément tourné) : la lumière la traverse (atténuation 1). */
		public Builder lightPassing(int x, int y, int z) {
			if (!inBox(x, y, z)) {
				errors.add(() -> "case lightPassing hors de l'empreinte : (" + x + ", " + y + ", " + z + ")");
				return this;
			}
			lightPassing[index(x, y, z)] = true;
			return this;
		}

		/** Toutes les cases présentes laissent passer la lumière (gros blocs ajourés, éléments en saillie). */
		public Builder allLightPassing() {
			this.allLightPassing = true;
			return this;
		}

		/** Case dont le modèle montre les états visuels ; sans appel : toutes. */
		public Builder visualCells(int... xyz) {
			if (xyz.length % 3 != 0) {
				errors.add(() -> "visualCells : " + xyz.length + " nombres (multiple de 3 attendu)");
				return this;
			}
			for (int i = 0; i < xyz.length; i += 3) {
				int x = xyz[i];
				int y = xyz[i + 1];
				int z = xyz[i + 2];
				if (!inBox(x, y, z)) {
					errors.add(() -> "case visuelle hors de l'empreinte : (" + x + ", " + y + ", " + z + ")");
					continue;
				}
				visualCells[index(x, y, z)] = true;
				anyVisual = true;
			}
			return this;
		}

		/**
		 * Vérifications qui dépendent des cases absentes et de la case principale finale : case principale présente ; ni port, ni
		 * {@code lightPassing}, ni case visuelle, ni boîte de collision sur une case absente ; ports sur l'enveloppe.
		 */
		private void validateCells() {
			int mainDense = index(mx, my, mz);
			if ((absent & 1L << mainDense) != 0) {
				errors.add(() -> "case principale sur une case absente : " + cell(mainDense));
			}
			for (int dense = 0; dense < ports.length; dense++) {
				int d = dense;
				int x = dense % sx;
				int y = (dense / sx) % sy;
				int z = dense / (sx * sy);
				if ((absent & 1L << dense) != 0) {
					if (ports[dense] != 0) {
						errors.add(() -> "port hors de l'empreinte (case absente) : " + cell(d));
					}
					if (lightPassing[dense]) {
						errors.add(() -> "case lightPassing hors de l'empreinte (case absente) : " + cell(d));
					}
					if (visualCells[dense]) {
						errors.add(() -> "case visuelle hors de l'empreinte (case absente) : " + cell(d));
					}
					for (double[] collision : boxes) {
						if (collision[0] < 16.0 * (x + 1) && collision[3] > 16.0 * x && collision[1] < 16.0 * (y + 1) && collision[4] > 16.0 * y
							&& collision[2] < 16.0 * (z + 1) && collision[5] > 16.0 * z) {
							errors.add(() -> "boîte de collision hors de l'empreinte (case absente " + cell(d) + ") : "
								+ java.util.Arrays.toString(collision));
						}
					}
					continue;
				}
				for (Direction face : Direction.values()) {
					if ((ports[dense] & 1 << face.ordinal()) == 0) {
						continue;
					}
					int nx = x + face.getStepX();
					int ny = y + face.getStepY();
					int nz = z + face.getStepZ();
					if (inBox(nx, ny, nz) && !isAbsent(nx, ny, nz)) {
						errors.add(() -> "port sur une face interne : " + cell(d) + " " + face);
					}
				}
			}
		}

		/**
		 * Définition validée.
		 *
		 * @throws IllegalStateException la définition est incohérente (toutes les erreurs dans le message)
		 */
		public MultiCellSpec build() {
			validateCells();
			Footprint footprint = null;
			if (errors.isEmpty()) {
				try {
					footprint = Footprint.of(sx, sy, sz, mx, my, mz, absent);
				} catch (IllegalArgumentException e) {
					String reason = e.getMessage();
					errors.add(() -> reason);
				}
			}
			if (footprint == null) {
				StringBuilder message = new StringBuilder("définition de bloc multi-cases invalide :");
				for (Supplier<String> error : errors) {
					message.append("\n  - ").append(error.get());
				}
				throw new IllegalStateException(message.toString());
			}
			// Tables par case présente (indice compact) ; sans visualCells déclaré, toutes les cases sont visuelles.
			int parts = footprint.parts();
			int[] partPorts = new int[parts];
			boolean[] partLight = new boolean[parts];
			boolean[] partVisual = new boolean[parts];
			for (int part = 0; part < parts; part++) {
				int dense = index(footprint.x(part), footprint.y(part), footprint.z(part));
				partPorts[part] = ports[dense];
				partLight[part] = allLightPassing || lightPassing[dense];
				partVisual[part] = !anyVisual || visualCells[dense];
			}
			return new MultiCellSpec(this, footprint, partPorts, partLight, partVisual);
		}
	}
}
