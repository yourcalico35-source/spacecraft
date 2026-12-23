package com.spacecraft.ship.grid;

import com.spacecraft.space.gravity.ArtificialGravity;
import com.spacecraft.space.gravity.GravityFieldSpec;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Champs de gravité artificielle à bord d'un vaisseau (P6B_DESIGN §6.3), dans son repère local : position locale du
 * générateur → spécification. Commun au client et au serveur, chacun sur son thread : côté serveur, rempli par les
 * générateurs hébergés et diffusé quand il change ({@code ShipGravityFieldsPayload}) ; côté client, remplacé à réception.
 * Ils agissent sur toute entité dont le centre est dans leur boîte, à bord ({@code ShipLocalGravity}) ou non ({@code EntityGravity}, par
 * l'index de {@code ShipManager}), et sur les véhicules à roues des autres groupes ({@code VehicleGravity}).
 *
 * <p>Plafond : au plus {@link #MAX_FIELDS} champs <em>actifs</em> par vaisseau, imposé par le serveur ({@link #admitsActive},
 * les générateurs au-delà restent inactifs et le disent dans leur écran) ; la table diffusée ({@link #synced}) en compte
 * au plus autant, actifs d'abord : le client calcule avec exactement les mêmes champs actifs que le serveur.
 */
public final class ShipGravityFields {
	/** Champs actifs au plus par vaisseau, et entrées au plus par payload (bien plus de générateurs qu'un vaisseau n'en porte). */
	public static final int MAX_FIELDS = 64;

	private final Long2ObjectLinkedOpenHashMap<GravityFieldSpec> fields = new Long2ObjectLinkedOpenHashMap<>();
	/** Copie immuable lue par la physique locale à chaque pas (sans allocation). */
	private List<GravityFieldSpec> snapshot = List.of();
	private int activeCount;
	/** Union des boîtes des champs actifs, ou null. */
	private @Nullable AABB activeBounds;
	private boolean dirty;
	/** Appelé après chaque changement : l'index des champs du niveau suit. */
	private final Runnable onChange;

	/** Table à part, qu'aucun index ne suit. */
	public ShipGravityFields() {
		this(() -> {
		});
	}

	public ShipGravityFields(Runnable onChange) {
		this.onChange = onChange;
	}

	/** Champs courants (liste immuable). */
	public List<GravityFieldSpec> specs() {
		return snapshot;
	}

	public boolean isEmpty() {
		return snapshot.isEmpty();
	}

	/** Nombre de champs actifs. */
	public int activeCount() {
		return activeCount;
	}

	/** Union des boîtes des champs actifs (repère local), ou null sans champ actif. */
	public @Nullable AABB activeBounds() {
		return activeBounds;
	}

	/**
	 * Ajoute à {@code out} la somme des champs actifs au point local ({@link ArtificialGravity#addLocalSum}). Faux hors de tout champ,
	 * après un seul test de boîte pour la plupart des points.
	 */
	public boolean addSum(double x, double y, double z, Vector3d out) {
		AABB box = activeBounds;
		return box != null && x >= box.minX && x <= box.maxX && y >= box.minY && y <= box.maxY && z >= box.minZ && z <= box.maxZ
			&& ArtificialGravity.addLocalSum(snapshot, x, y, z, out);
	}

	/**
	 * Le générateur {@code local} peut-il avoir un champ actif ? Oui s'il en a déjà un (pas de va-et-vient), ou s'il reste
	 * de la place sous {@link #MAX_FIELDS} (serveur).
	 */
	public boolean admitsActive(BlockPos local) {
		GravityFieldSpec current = fields.get(local.asLong());
		return current != null && current.active() || activeCount < MAX_FIELDS;
	}

	/**
	 * Pose ou met à jour le champ du générateur {@code local} (serveur). Un champ actif au-delà du plafond est noté
	 * inactif ; renvoie faux dans ce cas.
	 */
	public boolean put(BlockPos local, GravityFieldSpec spec) {
		boolean admitted = !spec.active() || admitsActive(local);
		GravityFieldSpec stored = admitted ? spec : spec.withActive(false);
		if (!stored.equals(fields.put(local.asLong(), stored))) {
			changed();
		}
		return admitted;
	}

	/**
	 * Table diffusée aux clients : au plus {@link #MAX_FIELDS} entrées, tous les champs actifs d'abord (ils y tiennent, par
	 * le plafond), puis des champs inactifs (aperçu du contour à l'outil de construction).
	 */
	public List<GravityFieldSpec> synced() {
		if (snapshot.size() <= MAX_FIELDS) {
			return snapshot;
		}
		List<GravityFieldSpec> list = new ArrayList<>(MAX_FIELDS);
		for (GravityFieldSpec spec : snapshot) {
			if (spec.active() && list.size() < MAX_FIELDS) {
				list.add(spec);
			}
		}
		for (GravityFieldSpec spec : snapshot) {
			if (!spec.active() && list.size() < MAX_FIELDS) {
				list.add(spec);
			}
		}
		return List.copyOf(list);
	}

	/** Retire le champ du générateur {@code local} (bloc retiré, block entity déchargée). */
	public void remove(BlockPos local) {
		if (fields.remove(local.asLong()) != null) {
			changed();
		}
	}

	/** Remplace toute la table (client, à réception du payload). */
	public void replaceAll(List<GravityFieldSpec> specs) {
		fields.clear();
		for (GravityFieldSpec spec : specs) {
			fields.put(spec.center().asLong(), spec);
		}
		refresh();
		dirty = false;
	}

	/** Vrai (une fois) si la table a changé depuis le dernier appel : diffusion en fin de tick. */
	public boolean takeDirty() {
		boolean was = dirty;
		dirty = false;
		return was;
	}

	private void changed() {
		refresh();
		dirty = true;
	}

	/** Refait ce qui se déduit de la table, puis prévient l'index du niveau. */
	private void refresh() {
		snapshot = List.copyOf(fields.values());
		activeCount = 0;
		activeBounds = null;
		for (GravityFieldSpec spec : snapshot) {
			if (spec.active()) {
				activeCount++;
				AABB box = new AABB(spec.center()).inflate(spec.hx(), spec.hy(), spec.hz());
				activeBounds = activeBounds == null ? box : activeBounds.minmax(box);
			}
		}
		onChange.run();
	}
}
