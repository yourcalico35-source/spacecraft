package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointEnd;
import com.spacecraft.ship.joint.JointKey;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointKinematics;
import com.spacecraft.ship.math.AxisRotation;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Liens d'articulation (P9_DESIGN §5.3, §5.4, étape L1.3) : codec du lien {@code JOINT} (géométrie et côté), transformation
 * vivante des deux côtés, réindexation d'une base ou d'une tête (scission, fusion avec rotation) cohérente avec la
 * cinématique, et arbre des groupes : arête articulée, conflit d'une boucle, repère tête d'une base du monde.
 */
class JointLinkTest {
	private static final UUID BASE = UUID.fromString("00000000-0000-0000-0000-0000000000ba");
	private static final UUID HEAD = UUID.fromString("00000000-0000-0000-0000-0000000000ae");
	private static final double EPS = 1.0e-11;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Lien côté tête d'un rotor dont la base est en (2, 0, 1) face au sud (+z), tête au bloc local (0, 0, 0). */
	private static DockLink headLink() {
		BlockPos base = new BlockPos(2, 0, 1);
		JointAxis axis = JointAxis.spawn(JointKind.ROTOR, base, Direction.SOUTH);
		LocalTransform zero = JointKinematics.spawnZero(base.relative(Direction.SOUTH), BlockPos.ZERO);
		return new DockLink(DockLink.Kind.JOINT, BlockPos.ZERO, new Endpoint.ShipEndpoint(BASE), base, zero, false, new JointEnd(axis, false));
	}

	private static double distance(LocalTransform a, LocalTransform b) {
		return a.maxDeviation(b, new Vector3d(-3.0), new Vector3d(3.0));
	}

	@Test
	void jointLinkRoundTripsThroughTheCodec() {
		DockLink link = headLink();
		Tag encoded = DockLink.CODEC.encodeStart(NbtOps.INSTANCE, link).getOrThrow();
		DockLink decoded = DockLink.CODEC.parse(NbtOps.INSTANCE, encoded).getOrThrow();
		assertEquals(DockLink.Kind.JOINT, decoded.kind());
		assertNotNull(decoded.joint());
		assertFalse(decoded.joint().base());
		assertEquals(JointKind.ROTOR, decoded.joint().axis().kind());
		assertEquals(0.0, decoded.joint().axis().origin().distance(link.joint().axis().origin()), EPS);
		assertEquals(0.0, distance(decoded.liveTransform(0.8), link.liveTransform(0.8)), EPS);
		// Un lien d'articulation sans géométrie est écarté à la lecture (lien de connecteur relu tel quel).
		DockLink rigid = new DockLink(DockLink.Kind.CONNECTOR, BlockPos.ZERO, new Endpoint.ShipEndpoint(BASE), BlockPos.ZERO, LocalTransform.IDENTITY, true);
		Tag rigidTag = DockLink.CODEC.encodeStart(NbtOps.INSTANCE, rigid).getOrThrow();
		assertTrue(DockLink.CODEC.parse(NbtOps.INSTANCE, rigidTag).getOrThrow().joint() == null);
		Tag broken = ((net.minecraft.nbt.CompoundTag) rigidTag).copy();
		((net.minecraft.nbt.CompoundTag) broken).putString("kind", "joint");
		assertTrue(DockLink.CODEC.parse(NbtOps.INSTANCE, broken).result().isEmpty(), "articulation sans géométrie refusée");
	}

	@Test
	void bothSidesAreInverseAtEveryValue() {
		DockLink head = headLink();
		DockLink base = head.reversed(new Endpoint.ShipEndpoint(HEAD));
		assertTrue(base.joint().base());
		for (double theta : new double[] {0.0, 0.4, -2.0, 7.0}) {
			LocalTransform composed = base.liveTransform(theta).compose(head.liveTransform(theta));
			assertEquals(0.0, distance(composed, LocalTransform.IDENTITY), EPS, "θ = " + theta);
			LocalTransform expected = JointKinematics.headToBase(head.joint().axis(), head.transform(), theta);
			assertEquals(0.0, distance(head.liveTransform(theta), expected), EPS);
		}
	}

	@Test
	void reindexingFollowsTheKinematics() {
		DockLink head = headLink();
		DockLink base = head.reversed(new Endpoint.ShipEndpoint(HEAD));
		UUID merged = UUID.randomUUID();
		double theta = 1.3;
		for (AxisRotation rotation : List.of(AxisRotation.IDENTITY, AxisRotation.byIndex(5), AxisRotation.byIndex(17))) {
			LocalMapping mapping = new LocalMapping(rotation, new BlockPos(3, -1, 2));
			LocalTransform m = DockLink.continuous(mapping);
			// Base fusionnée dans un autre vaisseau : côté tête, l'autre extrémité est réindexée (T' = m ∘ T).
			DockLink headAfter = head.rekeyOther(new Endpoint.ShipEndpoint(merged), mapping);
			assertEquals(0.0, distance(headAfter.liveTransform(theta), m.compose(head.liveTransform(theta))), EPS, "tête : " + rotation);
			// Même fusion vue du côté de la base (remapSelf) : toujours l'inverse du côté tête.
			DockLink baseAfter = base.remapSelf(mapping);
			assertEquals(0.0, distance(baseAfter.liveTransform(theta).compose(headAfter.liveTransform(theta)), LocalTransform.IDENTITY), EPS);
			// Tête réindexée (sa propre fusion) : T' = T ∘ m⁻¹.
			DockLink headRemapped = head.remapSelf(mapping);
			assertEquals(0.0, distance(headRemapped.liveTransform(theta), head.liveTransform(theta).compose(m.inverse())), EPS);
		}
	}

	@Test
	void clusterTreeCarriesJointsAndFlagsLoops() {
		JointKey joint = new JointKey(BASE, new BlockPos(2, 0, 1));
		LocalTransform t = new LocalTransform(new Quaterniond().rotationY(0.3), new Vector3d(0, 1, 0));
		List<ClusterGraph.Node<String>> nodes = List.of(new ClusterGraph.Node<>("base", 5000, false, false, false),
			new ClusterGraph.Node<>("head", 600, false, false, false));
		// Les deux côtés d'une même articulation : arbre, pas de boucle.
		ClusterGraph.Component<String> group = ClusterGraph.build(nodes,
			List.of(new ClusterGraph.Edge<>("head", "base", t, joint), new ClusterGraph.Edge<>("base", "head", t.inverse(), joint))).getFirst();
		assertEquals("base", group.frame());
		assertEquals(joint, group.tree().get("head").joint());
		assertEquals("base", group.tree().get("head").parent());
		assertEquals(0.0, distance(group.tree().get("head").toParent(), t), EPS);
		assertTrue(group.conflicts().isEmpty());
		// Un connecteur rigide en parallèle ferme une boucle à travers l'articulation : elle est en conflit.
		ClusterGraph.Component<String> loop = ClusterGraph.build(nodes,
			List.of(new ClusterGraph.Edge<>("head", "base", t, joint), new ClusterGraph.Edge<>("head", "base", t))).getFirst();
		assertEquals(java.util.Set.of(joint), loop.conflicts());
		// Tête d'une articulation dont la base est dans le monde : repère du groupe (avant un membre plus lourd relié au monde).
		ClusterGraph.Component<String> world = ClusterGraph.build(
			List.of(new ClusterGraph.Node<>("heavy", 9000, false, true, false), new ClusterGraph.Node<>("head", 600, false, true, false, true)),
			List.of(new ClusterGraph.Edge<>("heavy", "head", t))).getFirst();
		assertEquals("head", world.frame());
		assertTrue(world.isStatic());
	}
}
