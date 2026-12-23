package com.spacecraft.content.block.ship;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Points d'ancrage d'un propulseur posé, dans le repère de la grille (THRUSTER_EFFECTS_DESIGN §5.3) : pour un vaisseau, c'est son
 * repère local, celui du stockage des blocs. Fonction pure, commune au client et aux tests.
 *
 * <p>Bouche : origine {@code O} = point de la maquette {@code (x, y, z)/16} porté dans la grille comme
 * {@link FootprintBlock#toGrid(BlockState, BlockPos, net.minecraft.world.phys.Vec3)} (même formule, sans lire le bloc), axe
 * {@code A} = avant tourné ({@link FootprintBlock#front}, direction de sortie, la poussée vaut {@code −A}), haut {@code U}
 * ({@link FootprintBlock#up}, qui oriente une bouche carrée), rayon {@code r/16} blocs. Tous les propulseurs sont des blocs à
 * empreinte ({@link FootprintThrusterBlock}).
 */
public final class ThrusterAnchors {
	/** Bouche dans le repère de la grille : origine (fond de bouche), axe de sortie, haut, rayon (blocs) et forme. */
	public record Mouth(double x, double y, double z, Direction axis, Direction up, double radius, ThrusterVisual.Shape shape) {
	}

	/** Hélice dans le repère de la grille : point de l'axe (à la profondeur de la lueur), axe, rayon (blocs), ωmax. */
	public record RotorAnchor(double x, double y, double z, Direction axis, double radius, float maxOmega) {
	}

	/** Ancres d'un propulseur. */
	public record Resolved(List<Mouth> mouths, @Nullable RotorAnchor rotor) {
		public Resolved {
			mouths = List.copyOf(mouths);
		}
	}

	private ThrusterAnchors() {
	}

	/** Ancres du propulseur dont la case principale, d'état {@code state}, est en {@code mainPos} ; null si ce n'est pas un propulseur. */
	public static @Nullable Resolved resolve(BlockState state, BlockPos mainPos) {
		if (!(state.getBlock() instanceof FootprintThrusterBlock thruster)) {
			return null;
		}
		return resolve(thruster.visual(), thruster.spec().footprint(), FootprintBlock.orientation(state), mainPos);
	}

	/** Ancres d'un bloc d'empreinte {@code footprint}, orientation {@code orientation}, case principale en {@code main}. */
	public static Resolved resolve(ThrusterVisual visual, Footprint footprint, ShapeOrientation orientation, BlockPos main) {
		List<Mouth> mouths = new ArrayList<>(visual.nozzles().size());
		Vector3d point = new Vector3d();
		for (ThrusterVisual.Nozzle nozzle : visual.nozzles()) {
			toGrid(footprint, orientation, main, nozzle.x() / 16.0, nozzle.y() / 16.0, nozzle.z() / 16.0, point);
			mouths.add(new Mouth(point.x, point.y, point.z, orientation.north(), orientation.up(), nozzle.radius() / 16.0, nozzle.shape()));
		}
		RotorAnchor rotor = null;
		ThrusterVisual.Rotor spec = visual.rotor();
		if (spec != null) {
			toGrid(footprint, orientation, main, spec.x() / 16.0, spec.y() / 16.0, spec.z() / 16.0, point);
			rotor = new RotorAnchor(point.x, point.y, point.z, orientation.north(), spec.radius() / 16.0, spec.maxOmega());
		}
		return new Resolved(mouths, rotor);
	}

	/**
	 * Point du modèle (blocs, origine au coin ouest-bas-nord de l'empreinte) dans le repère de la grille, pour une case principale en
	 * {@code main} : repère centré sur le centre de la case principale, tourné, ramené au coin de la case principale (comme
	 * {@link FootprintBlock#toGrid(BlockState, BlockPos, net.minecraft.world.phys.Vec3)}).
	 */
	public static Vector3d toGrid(Footprint footprint, ShapeOrientation orientation, BlockPos main, double mx, double my, double mz, Vector3d dest) {
		int m = footprint.mainPart();
		orientation.rotation().transform(mx - footprint.x(m) - 0.5, my - footprint.y(m) - 0.5, mz - footprint.z(m) - 0.5, dest);
		return dest.add(main.getX() + 0.5, main.getY() + 0.5, main.getZ() + 0.5);
	}
}
