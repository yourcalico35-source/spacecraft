package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.thrust.ThrusterIndex;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Hélices des propulseurs à bord (THRUSTER_EFFECTS_DESIGN §4.2) : le moyeu et les pales sont des quads marqués
 * {@link ThrusterVisual#ROTOR_TINT} dans les gabarits ; {@link ShipMeshBuilder} les saute pour un propulseur qui déclare une hélice
 * ({@code visual().rotor() != null}, même critère qu'ici), et cette pièce les reprend des modèles des cases du propulseur (empreinte,
 * ou sa seule case), les tourne de l'angle {@code θ} de {@link ClientThrust} autour de l'axe de l'avant passant par l'ancre de
 * l'hélice, et les soumet en {@link RenderTypes#cutoutMovingBlock()} (lumière monde de la section de la case, émission propre des
 * quads, ombrage directionnel du vaisseau comme le maillage). Pièce inscrite seulement si les effets sont actifs : sinon les quads
 * restent dans le maillage (hélice fixe).
 *
 * <p>Coût : quads marqués de chaque case relevés une fois par jeu de blocs (graine de variante du maillage,
 * {@code state.getSeed(seedOrigin + case)}), en cache par vaisseau ; une seule soumission par vaisseau et par image, aucune par case ;
 * hélice dont aucune section de case ne coupe le champ de vision (boîte de section bornée au vaisseau, même test que l'élagage des
 * maillages, mais indépendant d'eux : une section au maillage vide ou encore héritée compte) sautée. Angles, visibilité et lumière
 * recalculés à chaque image (quelques tableaux par vaisseau), jamais resservis.
 *
 * <p>Lueur facultative ({@code -Dspacecraft.rotorGlow=true}, désactivée par défaut) : disque additif ambré derrière les pales, alpha
 * {@code 0,25·I}.
 */
public final class AtmosphericRotorRenderer implements ShipPartRenderers.ShipPartRenderer<AtmosphericRotorRenderer.Frame> {
	/** Propriété système : {@code true} allume la lueur ambrée du conduit. */
	public static final String GLOW_PROPERTY = "spacecraft.rotorGlow";
	private static final boolean GLOW = "true".equalsIgnoreCase(System.getProperty(GLOW_PROPERTY, "false"));
	/** Couleur de la lueur (RGB) et son alpha à pleine intensité. */
	private static final int GLOW_RGB = 0xFFA040;
	private static final double GLOW_ALPHA = 0.25;

	/** Une hélice en cache : propulseur, ancre, axe, rayon, cases et leurs quads marqués, clés de section des cases. */
	record Rotor(long entry, double x, double y, double z, Direction axis, double radius, BlockPos[] cells, List<List<BakedQuad>> quads,
			long[] sections) {
	}

	/** Hélices d'un vaisseau en cache, valables pour une version de l'index, un état du stockage et un jeu de modèles. */
	static final class ShipRotors {
		final int indexVersion;
		final long modifications;
		final BlockStateModelSet models;
		final List<Rotor> rotors;
		final int quadCount;
		/** Quads d'hélice de la dernière image (hélices des sections vues ; tests). */
		int lastDrawn;
		/** Durée de la dernière extraction (ns, cache compris ; tests). */
		long lastExtractNanos;

		ShipRotors(int indexVersion, long modifications, BlockStateModelSet models, List<Rotor> rotors) {
			this.indexVersion = indexVersion;
			this.modifications = modifications;
			this.models = models;
			this.rotors = rotors;
			int quads = 0;
			for (Rotor rotor : rotors) {
				for (List<BakedQuad> cell : rotor.quads()) {
					quads += cell.size();
				}
			}
			this.quadCount = quads;
		}
	}

	/** Hélices d'une image : angle et visibilité par hélice, lumière par case (dans l'ordre des cases), intensité (lueur). */
	public record Frame(ShipRotors data, float[] angles, boolean[] visible, int[][] lights, double[] intensities) {
	}

	/** Cache par vaisseau côté client : suit la vie de son état {@link ClientThrust.Ship} (retiré au déchargement). */
	private static final Map<ClientThrust.Ship, ShipRotors> CACHE = new WeakHashMap<>();

	@Override
	public @Nullable Frame extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		ClientThrust.Ship thrust = ClientThrust.of(ship.getId());
		if (thrust == null || thrust.index.isEmpty() || !(ship.getClientExtension() instanceof ClientShipState client)) {
			return null;
		}
		long start = System.nanoTime();
		ShipRotors data = rotors(ship, thrust);
		if (data.rotors.isEmpty()) {
			return null;
		}
		int count = data.rotors.size();
		Frustum frustum = state.frustum;
		ShipTransform pose = state.renderPose;
		BoundingBox bounds = ship.getStorage().bounds();
		boolean cull = frustum != null && pose != null && bounds != null;
		float[] angles = new float[count];
		boolean[] visible = new boolean[count];
		int[][] lights = new int[count][];
		double[] intensities = new double[count];
		for (int i = 0; i < count; i++) {
			Rotor rotor = data.rotors.get(i);
			ThrusterIndex.Entry entry = thrust.index.get(rotor.entry());
			angles[i] = entry == null ? 0.0F : (float) thrust.rotorAngle(entry, partialTicks);
			intensities[i] = entry == null ? 0.0 : thrust.rotorSpeed(entry);
			// Vue si la boîte d'une des sections de ses cases coupe le champ (sections voisines d'une même hélice testées une fois).
			long[] sections = rotor.sections();
			for (int c = 0; c < sections.length && !visible[i]; c++) {
				if (c > 0 && sections[c] == sections[c - 1]) {
					continue;
				}
				visible[i] = !cull || frustum.isVisible(ShipMeshSubmitter.sectionBounds(pose, sections[c], bounds));
			}
			lights[i] = new int[rotor.cells().length];
			for (int c = 0; c < rotor.cells().length; c++) {
				lights[i][c] = client.sectionLight(sections[c]);
			}
		}
		Frame frame = new Frame(data, angles, visible, lights, intensities);
		data.lastDrawn = drawnQuads(frame);
		data.lastExtractNanos = System.nanoTime() - start;
		return frame;
	}

	private static int drawnQuads(Frame frame) {
		int quads = 0;
		for (int i = 0; i < frame.visible().length; i++) {
			if (frame.visible()[i]) {
				for (List<BakedQuad> cell : frame.data().rotors.get(i).quads()) {
					quads += cell.size();
				}
			}
		}
		return quads;
	}

	/** Hélices du vaisseau en cache, refaites si l'index, les blocs ou les modèles ont changé. */
	private ShipRotors rotors(ShipEntity ship, ClientThrust.Ship thrust) {
		BlockStateModelSet models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
		long modifications = ship.getStorage().modificationCount();
		ShipRotors cached = CACHE.get(thrust);
		if (cached != null && cached.indexVersion == thrust.index.version() && cached.modifications == modifications && cached.models == models) {
			return cached;
		}
		List<Rotor> rotors = new ArrayList<>();
		BlockPos seedOrigin = ship.getSeedOrigin();
		for (ThrusterIndex.Entry entry : thrust.index.entries()) {
			ThrusterAnchors.RotorAnchor anchor = entry.anchors().rotor();
			if (anchor == null) {
				continue;
			}
			BlockPos main = BlockPos.of(entry.pos());
			BlockState mainState = ship.getStorage().getBlockState(main);
			List<BlockPos> footprint = mainState.getBlock() instanceof FootprintBlock ? FootprintBlock.cells(mainState, main) : List.of(main);
			List<BlockPos> cells = new ArrayList<>(footprint.size());
			List<List<BakedQuad>> quads = new ArrayList<>(footprint.size());
			for (BlockPos cell : footprint) {
				BlockState cellState = ship.getStorage().getBlockState(cell);
				if (cellState.getBlock() != mainState.getBlock()) {
					continue;
				}
				// Même graine de variante que le maillage (ShipBlockAndTintGetter#toGetterPos : origine de la graine + position locale).
				long seed = cellState.getSeed(seedOrigin.offset(cell));
				List<BakedQuad> marked = markedQuads(models.get(cellState), seed);
				if (!marked.isEmpty()) {
					cells.add(cell);
					quads.add(marked);
				}
			}
			if (cells.isEmpty()) {
				continue;
			}
			long[] sections = new long[cells.size()];
			for (int c = 0; c < cells.size(); c++) {
				BlockPos cell = cells.get(c);
				sections[c] = SectionPos.asLong(cell.getX() >> 4, cell.getY() >> 4, cell.getZ() >> 4);
			}
			rotors.add(new Rotor(entry.pos(), anchor.x(), anchor.y(), anchor.z(), anchor.axis(), anchor.radius(), cells.toArray(BlockPos[]::new),
				List.copyOf(quads), sections));
		}
		ShipRotors data = new ShipRotors(thrust.index.version(), modifications, models, List.copyOf(rotors));
		CACHE.put(thrust, data);
		return data;
	}

	/** Quads d'un modèle de case qui portent {@link ThrusterVisual#ROTOR_TINT} (toutes faces), variante de la graine donnée. */
	private static List<BakedQuad> markedQuads(BlockStateModel model, long seed) {
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(seed), parts);
		List<BakedQuad> marked = new ArrayList<>();
		for (BlockStateModelPart part : parts) {
			collect(part.getQuads(null), marked);
			for (Direction face : Direction.values()) {
				collect(part.getQuads(face), marked);
			}
		}
		return marked.isEmpty() ? List.of() : List.copyOf(marked);
	}

	private static void collect(List<BakedQuad> quads, List<BakedQuad> marked) {
		for (BakedQuad quad : quads) {
			if (quad.materialInfo().tintIndex() == ThrusterVisual.ROTOR_TINT) {
				marked.add(quad);
			}
		}
	}

	@Override
	public void submit(Frame frame, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		float[] shades = state.shades;
		List<Rotor> rotors = frame.data().rotors;
		// Une seule soumission pour toutes les hélices du vaisseau : poses de travail réutilisées, aucune allocation par case.
		collector.submitCustomGeometry(poseStack, RenderTypes.cutoutMovingBlock(), (pose, buffer) -> {
			PoseStack.Pose rotorPose = pose.copy();
			PoseStack.Pose cellPose = pose.copy();
			Quaternionf rotation = new Quaternionf();
			QuadInstance instance = new QuadInstance();
			for (int i = 0; i < rotors.size(); i++) {
				if (!frame.visible()[i]) {
					continue;
				}
				Rotor rotor = rotors.get(i);
				rotorPose.set(pose);
				rotation.rotationAxis(frame.angles()[i], rotor.axis().getStepX(), rotor.axis().getStepY(), rotor.axis().getStepZ());
				rotorPose.rotateAround(rotation, (float) rotor.x(), (float) rotor.y(), (float) rotor.z());
				for (int c = 0; c < rotor.cells().length; c++) {
					BlockPos cell = rotor.cells()[c];
					cellPose.set(rotorPose);
					cellPose.translate(cell.getX(), cell.getY(), cell.getZ());
					instance.setLightCoords(frame.lights()[i][c]);
					for (BakedQuad quad : rotor.quads().get(c)) {
						// Ombrage directionnel du vaisseau, comme le maillage (direction cuite du quad, pales à θ = 0).
						float shade = quad.materialInfo().shade() && shades.length > quad.direction().ordinal() ? shades[quad.direction().ordinal()] : 1.0F;
						int grey = Math.round(Math.clamp(shade, 0.0F, 1.0F) * 255.0F);
						instance.setColor(0xFF000000 | grey << 16 | grey << 8 | grey);
						buffer.putBakedQuad(cellPose, quad, instance);
					}
				}
			}
		});
		if (GLOW) {
			for (int i = 0; i < rotors.size(); i++) {
				if (frame.visible()[i] && frame.intensities()[i] > 0.01) {
					submitGlow(rotors.get(i), frame.intensities()[i], poseStack, collector);
				}
			}
		}
	}

	/** Lueur ambrée : disque additif dans le plan de l'hélice, tourné vers l'extérieur, du centre lumineux au bord transparent. */
	private static void submitGlow(Rotor rotor, double intensity, PoseStack poseStack, SubmitNodeCollector collector) {
		// Pipeline additif sans écriture de profondeur : masque de profondeur à rendre à AFTER_TRANSLUCENT_FEATURES, comme les panaches.
		ThrusterPlumeRenderer.markSubmitted();
		int center = (int) Math.round(GLOW_ALPHA * Math.min(1.0, intensity) * 255.0) << 24 | GLOW_RGB;
		int rim = GLOW_RGB;
		Direction axis = rotor.axis();
		Direction u = axis.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
		// E = A × U : le disque (U, E) est vu de face depuis +A pour un enroulement direct.
		float ex = axis.getStepY() * u.getStepZ() - axis.getStepZ() * u.getStepY();
		float ey = axis.getStepZ() * u.getStepX() - axis.getStepX() * u.getStepZ();
		float ez = axis.getStepX() * u.getStepY() - axis.getStepY() * u.getStepX();
		float r = (float) rotor.radius();
		float cx = (float) rotor.x();
		float cy = (float) rotor.y();
		float cz = (float) rotor.z();
		collector.order(1).submitCustomGeometry(poseStack, FlameRenderType.TYPE, (pose, buffer) -> {
			int segments = 12;
			for (int k = 0; k < segments; k++) {
				double a0 = 2.0 * Math.PI * k / segments;
				double a1 = 2.0 * Math.PI * (k + 1) / segments;
				float c0 = (float) Math.cos(a0) * r;
				float s0 = (float) Math.sin(a0) * r;
				float c1 = (float) Math.cos(a1) * r;
				float s1 = (float) Math.sin(a1) * r;
				buffer.addVertex(pose, cx, cy, cz).setColor(center);
				buffer.addVertex(pose, cx + u.getStepX() * c0 + ex * s0, cy + u.getStepY() * c0 + ey * s0, cz + u.getStepZ() * c0 + ez * s0).setColor(rim);
				buffer.addVertex(pose, cx + u.getStepX() * c1 + ex * s1, cy + u.getStepY() * c1 + ey * s1, cz + u.getStepZ() * c1 + ez * s1).setColor(rim);
			}
		});
	}

	/** Quads d'hélice extraits pour ce vaisseau à la dernière image où il a été dessiné (hélices des sections vues), ou 0 (tests). */
	public static int drawnQuads(int shipId) {
		ClientThrust.Ship thrust = ClientThrust.of(shipId);
		ShipRotors data = thrust == null ? null : CACHE.get(thrust);
		return data == null ? 0 : data.lastDrawn;
	}

	/** Durée de la dernière extraction des hélices de ce vaisseau (ns), ou 0 (tests). */
	public static long lastExtractNanos(int shipId) {
		ClientThrust.Ship thrust = ClientThrust.of(shipId);
		ShipRotors data = thrust == null ? null : CACHE.get(thrust);
		return data == null ? 0L : data.lastExtractNanos;
	}

	/** Quads marqués de toutes les hélices du vaisseau en cache (vues ou non), ou 0 (tests). */
	public static int cachedQuads(int shipId) {
		ClientThrust.Ship thrust = ClientThrust.of(shipId);
		ShipRotors data = thrust == null ? null : CACHE.get(thrust);
		return data == null ? 0 : data.quadCount;
	}
}
