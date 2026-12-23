package com.spacecraft.ship.attach;

import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Formes de collision des blocs du monde, ramenées dans le repère local d'un vaisseau pour une pose donnée : un joueur
 * attaché, qui se déplace dans ce repère ({@link ShipLocalMotion}), ne traverse ni le terrain sur lequel le vaisseau est
 * posé, ni les murs et plafonds du monde voisins de sa grille (correctif du 2026-10-30, P3_DESIGN §19).
 *
 * <p>Chaque boîte de forme du monde devient sa boîte locale englobante ({@link ShipTransform#toLocalAabb}) : exacte pour un
 * vaisseau à plat tourné d'un quart de tour (cas d'une grille tout juste assemblée), plus large sinon (jusqu'à ~0,2 bloc
 * de part et d'autre sous 45° de lacet). Plus large veut dire arrêté un peu tôt, jamais enfoncé. Un lacet pur ne change
 * pas la hauteur des boîtes : sols et plafonds du monde restent exacts.
 *
 * <p>Formes sans contexte d'entité ({@code getBlockCollisions(null, …)}, comme celles du vaisseau) : le client et le serveur
 * rejouent exactement la même règle, avec la même pose (celle du {@code poseTick} annoncé par le client). Seuls les blocs
 * du monde comptent : ni entités, ni bordure du monde, ni autres vaisseaux.
 */
public final class ShipWorldShapes implements ShipLocalCollider.ExtraShapes {
	private final CollisionGetter level;
	private final ShipTransform pose;

	public ShipWorldShapes(CollisionGetter level, ShipTransform pose) {
		this.level = level;
		this.pose = pose;
	}

	@Override
	public void collect(AABB area, List<VoxelShape> out) {
		for (VoxelShape shape : level.getBlockCollisions(null, pose.toWorldAabb(area))) {
			for (AABB part : shape.toAabbs()) {
				AABB local = pose.toLocalAabb(part);
				if (local.intersects(area)) {
					out.add(Shapes.create(local));
				}
			}
		}
	}
}
