package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.compat.ShaderPacks;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.thrust.PlumeGeometry;
import com.spacecraft.ship.thrust.PlumeStyle;
import com.spacecraft.ship.thrust.ThrustSmoothing;
import com.spacecraft.ship.thrust.ThrusterIndex;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Panaches des propulseurs ionique et hydrogène (THRUSTER_EFFECTS_DESIGN §4.1) et flamme blanche de l'atmosphérique retourné
 * (THRUSTER_DAMAGE_DESIGN §4.5) : géométrie additive procédurale
 * ({@link PlumeGeometry}) soumise dans le repère local du vaisseau déjà poussé par {@code ShipEntityRenderer}, avec le type de rendu
 * {@link FlameRenderType} (additif {@code SRC_ALPHA, ONE}, test de profondeur sans écriture, brouillard, faces arrière éliminées) : le
 * {@code dragonRays} vanilla de 26.1 recopié (celui de 26.2 écrit la profondeur), shader vanilla. Le panache suit exactement la coque
 * (même pose interpolée ou prédite), sans aucun remaillage quand la poussée change.
 *
 * <p>Extraction : paramètres immuables de chaque bouche visible (intensité lissée et interpolée de {@link ClientThrust}, scintillement
 * de l'image), sans celles au-delà de {@value PlumeGeometry#MAX_DISTANCE} blocs ou de rayon apparent trop petit ; les sommets sont
 * générés dans le rappel de géométrie, où la caméra locale vaut {@code pose⁻¹ · 0} (la caméra est à l'origine de l'espace où
 * dessine le rappel). Plafond de {@value #MAX_MOUTHS} bouches par image, servies par distance croissante à la caméra une fois tous
 * les vaisseaux extraits, celles du vaisseau piloté d'abord, les égalités au seuil départagées par l'ordre d'extraction : une flotte
 * lointaine ne prive pas le pilote, les bouches écartées sont les plus lointaines, et le voile et la flamme admettent exactement les
 * mêmes bouches (décision qui ne dépend pas de l'ordre des rappels). Occultation (THRUSTER_DAMAGE_DESIGN D14, lot F) : flamme et voile
 * coupés à la longueur libre {@code F} de la bouche, calculée au tick par {@link ClientThrust} ({@link ClientThrust.Ship#freeLength}) et
 * seulement lue ici. Coupé dans la passe d'ombre d'un pack Iris ({@link ShaderPacks#renderingShadowPass}) ; non inscrit avec
 * {@code -Dspacecraft.thrusterEffects=false}. Le masque de profondeur laissé à faux est rendu à {@code AFTER_TRANSLUCENT_FEATURES}
 * ({@link ThrusterEffects}).
 */
public final class ThrusterPlumeRenderer implements ShipPartRenderers.ShipPartRenderer<ThrusterPlumeRenderer.Frame> {
	/** Plafond de bouches dessinées par image, tous vaisseaux confondus. */
	public static final int MAX_MOUTHS = 256;

	/**
	 * Une bouche d'une image : ancre locale, style, intensité et scintillement de l'image, graine, rang au plafond (distance à la
	 * caméra, 0 pour le vaisseau piloté), ordre d'extraction dans l'image (départage des égalités au seuil) et longueur libre
	 * {@code F} du tick (infinie sans obstacle).
	 */
	public record Mouth(double x, double y, double z, Direction axis, Direction up, double radius, ThrusterVisual.Shape shape, PlumeStyle style,
			double intensity, double flicker, float seed, float rank, int sequence, double maxLength) {
	}

	/**
	 * Bouches d'un vaisseau pour une image ; {@code expected} (mesure de solidarité) : origine attendue de la première bouche, repère
	 * relatif à la caméra, d'après la pose de rendu en double précision, et son axe ; identifiant du vaisseau (sonde de longueur).
	 */
	public record Frame(List<Mouth> mouths, double time, @Nullable Vector3d expectedOrigin, @Nullable Vector3d expectedAxis, int shipId) {
	}

	/** Compteurs d'une image (tests). */
	public record FrameStats(int extractedMouths, int drawnMouths, int triangles, long extractNanos, long emitNanos, int cappedMouths) {
		static final FrameStats EMPTY = new FrameStats(0, 0, 0, 0L, 0L, 0);
	}

	/**
	 * Rangs des bouches extraites de l'image (tous vaisseaux, dans l'ordre d'extraction) : seuil du plafond calculé au premier rappel
	 * de géométrie ; au seuil, seules les bouches d'ordre inférieur à {@link #tieLimit} entrent.
	 */
	private static final FloatArrayList RANKS = new FloatArrayList();
	private static float rankCutoff = Float.POSITIVE_INFINITY;
	private static int tieLimit = Integer.MAX_VALUE;
	private static boolean cutoffKnown;
	/** Une extraction d'entités s'est terminée ({@code END_EXTRACTION}) : la prochaine extraction ouvre une nouvelle image. */
	private static boolean extractionClosed = true;
	/** Les compteurs ont été remis à zéro au début de l'image en cours (sinon {@code END_MAIN} ne relève rien). */
	private static boolean countersFresh;
	private static int frameExtracted;
	private static int frameDrawn;
	private static int frameTriangles;
	private static long frameExtractNanos;
	private static long frameEmitNanos;
	private static int frameCapped;
	private static FrameStats lastFrame = FrameStats.EMPTY;
	/** Un panache ou une lueur d'hélice a été soumis à l'image courante (masque de profondeur à rendre à {@code AFTER_TRANSLUCENT_FEATURES}). */
	private static boolean submittedThisFrame;
	/** Mesure de solidarité : écarts maximaux (bloc, rad) entre l'origine et l'axe dessinés et attendus, depuis la remise à zéro. */
	private static double maxOriginError;
	private static double maxAxisError;
	private static int solidityFrames;

	@Override
	public @Nullable Frame extract(ShipEntity ship, ShipRenderState state, float partialTicks) {
		// La passe d'ombre d'Iris réextrait les entités après END_EXTRACTION : rien pour elle, et elle n'ouvre pas d'image.
		if (ShaderPacks.renderingShadowPass()) {
			return null;
		}
		if (extractionClosed) {
			beginFrame();
		}
		ClientThrust.Ship thrust = ClientThrust.of(ship.getId());
		if (thrust == null || thrust.index.isEmpty() || thrust.plumeMax() <= 0.0 && !fadingOut(thrust, partialTicks)
			|| !(ship.getClientExtension() instanceof ClientShipState client)) {
			return null;
		}
		long start = System.nanoTime();
		double time = (ship.level().getGameTime() + partialTicks) / 20.0;
		ShipTransform pose = client.renderTransform(partialTicks);
		Vec3 camera = Minecraft.getInstance().gameRenderer.mainCamera().position();
		// Vaisseau du poste, ou drone d'une session distante (lot 4) : ses panaches passent en premier.
		boolean piloted = PilotView.commandedShip() == ship;
		Vector3d world = new Vector3d();
		List<Mouth> mouths = null;
		for (ThrusterIndex.Entry entry : thrust.index.entries()) {
			PlumeStyle style = PlumeStyle.of(entry.type());
			if (style == null || entry.anchors().mouths().isEmpty()) {
				continue;
			}
			double intensity = thrust.intensity(entry, partialTicks);
			if (intensity < PlumeGeometry.MIN_INTENSITY) {
				continue;
			}
			List<ThrusterAnchors.Mouth> anchors = entry.anchors().mouths();
			for (int m = 0; m < anchors.size(); m++) {
				ThrusterAnchors.Mouth anchor = anchors.get(m);
				// Distance à la caméra de la bouche portée par la pose de rendu : trop loin ou trop petite, elle n'entre pas au plafond.
				pose.rotation().transform(anchor.x() - pose.centerOfMass().x(), anchor.y() - pose.centerOfMass().y(),
					anchor.z() - pose.centerOfMass().z(), world).add(pose.position());
				double distance = world.distance(camera.x, camera.y, camera.z);
				if (distance > PlumeGeometry.MAX_DISTANCE || distance > 0.0 && anchor.radius() / distance < PlumeGeometry.MIN_APPARENT_RADIUS) {
					continue;
				}
				float rank = piloted ? 0.0F : (float) distance;
				float seed = entry.seed() + m * 3.7F;
				if (mouths == null) {
					mouths = new ArrayList<>();
				}
				mouths.add(new Mouth(anchor.x(), anchor.y(), anchor.z(), anchor.axis(), anchor.up(), anchor.radius(), anchor.shape(), style, intensity,
					ThrustSmoothing.flicker(style, time, seed), seed, rank, RANKS.size(), thrust.freeLength(entry, m)));
				RANKS.add(rank);
				frameExtracted++;
			}
		}
		frameExtractNanos += System.nanoTime() - start;
		if (mouths == null) {
			return null;
		}
		Vector3d expectedOrigin = null;
		Vector3d expectedAxis = null;
		if (solidityProbe) {
			// Solidarité (critère 6) : la première bouche portée dans le monde par la pose de rendu (double précision), moins la caméra.
			Mouth first = mouths.getFirst();
			Vec3 firstWorld = pose.toWorld(new Vec3(first.x(), first.y(), first.z()));
			expectedOrigin = new Vector3d(firstWorld.x - camera.x, firstWorld.y - camera.y, firstWorld.z - camera.z);
			expectedAxis = pose.rotation().transform(new Vector3d(first.axis().getStepX(), first.axis().getStepY(), first.axis().getStepZ()));
		}
		return new Frame(List.copyOf(mouths), time, expectedOrigin, expectedAxis, ship.getId());
	}

	/** Début d'une image (première extraction après la fin de la précédente) : compteurs et plafond remis à zéro. */
	private static void beginFrame() {
		extractionClosed = false;
		countersFresh = true;
		RANKS.clear();
		cutoffKnown = false;
		rankCutoff = Float.POSITIVE_INFINITY;
		tieLimit = Integer.MAX_VALUE;
		frameExtracted = 0;
		frameDrawn = 0;
		frameTriangles = 0;
		frameExtractNanos = 0L;
		frameEmitNanos = 0L;
		frameCapped = 0;
	}

	/** Fin de l'extraction des entités ({@code END_EXTRACTION}) : la prochaine extraction ouvrira une nouvelle image. */
	static void extractionEnded() {
		extractionClosed = true;
	}

	/**
	 * Seuil du plafond pour l'image (calculé une fois, au premier rappel de géométrie, qui suit toute l'extraction) : rang de la
	 * {@value #MAX_MOUTHS}-ième bouche la plus proche, tous vaisseaux extraits, et ordre d'extraction de la première bouche au seuil
	 * qui n'a plus de place ; infini sous le plafond.
	 */
	private static void computeCutoff() {
		if (cutoffKnown) {
			return;
		}
		cutoffKnown = true;
		rankCutoff = Float.POSITIVE_INFINITY;
		tieLimit = Integer.MAX_VALUE;
		if (RANKS.size() <= MAX_MOUTHS) {
			return;
		}
		float[] ranks = RANKS.toFloatArray();
		Arrays.sort(ranks);
		float cutoff = ranks[MAX_MOUTHS - 1];
		int below = 0;
		while (ranks[below] < cutoff) {
			below++;
		}
		// Places au seuil : les premières bouches au seuil dans l'ordre d'extraction, jusqu'au plafond exactement.
		int places = MAX_MOUTHS - below;
		int ties = 0;
		for (int i = 0; i < RANKS.size(); i++) {
			if (RANKS.getFloat(i) == cutoff && ties++ == places) {
				tieLimit = i;
				break;
			}
		}
		rankCutoff = cutoff;
	}

	/**
	 * La bouche entre-t-elle au plafond de l'image ? Même décision pour le voile et la flamme, quel que soit l'ordre de leurs rappels :
	 * rang sous le seuil, ou au seuil et extraite avant la première bouche sans place. Au plus {@value #MAX_MOUTHS} bouches admises.
	 */
	private static boolean admitted(Mouth mouth) {
		computeCutoff();
		return mouth.rank() < rankCutoff || mouth.rank() == rankCutoff && mouth.sequence() < tieLimit;
	}

	/** Le panache le plus fort du tick précédent n'est pas encore éteint à l'image (descente interpolée). */
	private static boolean fadingOut(ClientThrust.Ship thrust, float partialTicks) {
		for (ThrusterIndex.Entry entry : thrust.index.entries()) {
			if (PlumeStyle.of(entry.type()) != null && thrust.intensity(entry, partialTicks) >= PlumeGeometry.MIN_INTENSITY) {
				return true;
			}
		}
		return false;
	}

	@Override
	public void submit(Frame frame, ShipRenderState state, PoseStack poseStack, SubmitNodeCollector collector) {
		submittedThisFrame = true;
		if (frame.mouths().stream().anyMatch(mouth -> mouth.style().tinted())) {
			// Voile (mélange alpha, sous la flamme ; tout style à voile : hydrogène, atmosphérique) : ordre 0, dessiné avant la flamme
			// additive de l'ordre 1 (les collections d'ordre sont rendues dans l'ordre croissant, et le changement de type de rendu
			// partagé vide le lot précédent).
			collector.submitCustomGeometry(poseStack, RenderTypes.debugQuads(), (pose, buffer) -> {
				long start = System.nanoTime();
				Matrix4f matrix = pose.pose();
				Vector3f camera = new Matrix4f(matrix).invert().transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
				PlumeGeometry.Sink sink = transformed(matrix, buffer);
				// Brouillard de l'image (eau, brouillard épais, Cécité, distance de vue) : debugQuads n'en a pas, on l'applique à l'alpha.
				FogData fog = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState.fogData;
				Vector3f relative = new Vector3f();
				for (Mouth mouth : frame.mouths()) {
					if (!mouth.style().tinted() || !admitted(mouth)) {
						continue;
					}
					matrix.transformPosition((float) mouth.x(), (float) mouth.y(), (float) mouth.z(), relative);
					double visibility = 1.0 - PlumeGeometry.fogValue(relative.x, relative.y, relative.z, fog.environmentalStart, fog.environmentalEnd,
						fog.renderDistanceStart, fog.renderDistanceEnd);
					PlumeGeometry.emitTint(sink, mouth.style(), mouth.x(), mouth.y(), mouth.z(), mouth.axis(), mouth.radius(), mouth.intensity(),
						mouth.flicker(), visibility, camera.x, camera.y, camera.z, mouth.maxLength());
				}
				frameEmitNanos += System.nanoTime() - start;
			});
		}
		collector.order(1).submitCustomGeometry(poseStack, FlameRenderType.TYPE, (pose, buffer) -> {
			long start = System.nanoTime();
			Matrix4f matrix = pose.pose();
			// Caméra dans le repère local : origine de l'espace où dessine le rappel, ramenée par l'inverse de la pose.
			Vector3f camera = new Matrix4f(matrix).invert().transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
			PlumeGeometry.Sink sink = transformed(matrix, buffer);
			int triangles = 0;
			for (Mouth mouth : frame.mouths()) {
				if (!admitted(mouth)) {
					frameCapped++;
					continue;
				}
				LengthProbe probe = lengthProbeShip == frame.shipId() ? LENGTH_PROBE.begin(sink, mouth) : null;
				int written = PlumeGeometry.emit(probe == null ? sink : probe, mouth.style(), mouth.x(), mouth.y(), mouth.z(), mouth.axis(), mouth.up(),
					mouth.radius(), mouth.shape(), mouth.intensity(), mouth.flicker(), frame.time(), mouth.seed(), camera.x, camera.y, camera.z,
					mouth.maxLength());
				if (probe != null && written > 0) {
					probe.end(mouth);
				}
				if (written > 0) {
					frameDrawn++;
					triangles += written;
				}
			}
			if (frame.expectedOrigin() != null && !frame.mouths().isEmpty()) {
				Mouth first = frame.mouths().getFirst();
				Vector3f drawnOrigin = matrix.transformPosition((float) first.x(), (float) first.y(), (float) first.z(), new Vector3f());
				Vector3f drawnAxis = matrix.transformDirection(first.axis().getStepX(), first.axis().getStepY(), first.axis().getStepZ(), new Vector3f())
					.normalize();
				maxOriginError = Math.max(maxOriginError, frame.expectedOrigin().distance(drawnOrigin.x, drawnOrigin.y, drawnOrigin.z));
				// Angle par atan2(|e × d|, e · d) : stable pour des vecteurs presque confondus (acos d'un produit scalaire proche de 1
				// amplifierait l'arrondi du flottant jusqu'à 3e-4 rad).
				Vector3d expectedAxis = frame.expectedAxis();
				Vector3d drawnDirection = new Vector3d(drawnAxis.x, drawnAxis.y, drawnAxis.z);
				double dot = expectedAxis.dot(drawnDirection);
				double cross = new Vector3d(expectedAxis).cross(drawnDirection).length();
				maxAxisError = Math.max(maxAxisError, Math.atan2(cross, dot));
				solidityFrames++;
			}
			frameTriangles += triangles;
			frameEmitNanos += System.nanoTime() - start;
		});
	}

	/** Destination des sommets : pose appliquée à la main (sans objet par sommet), x' = M·(x, y, z, 1), matrice JOML en colonnes. */
	private static PlumeGeometry.Sink transformed(Matrix4f matrix, com.mojang.blaze3d.vertex.VertexConsumer buffer) {
		float m00 = matrix.m00();
		float m01 = matrix.m01();
		float m02 = matrix.m02();
		float m10 = matrix.m10();
		float m11 = matrix.m11();
		float m12 = matrix.m12();
		float m20 = matrix.m20();
		float m21 = matrix.m21();
		float m22 = matrix.m22();
		float m30 = matrix.m30();
		float m31 = matrix.m31();
		float m32 = matrix.m32();
		return (x, y, z, argb) -> buffer.addVertex(m00 * x + m10 * y + m20 * z + m30, m01 * x + m11 * y + m21 * z + m31, m02 * x + m12 * y + m22 * z + m32)
			.setColor(argb);
	}

	// --- Image et mesures --------------------------------------------------------------------------------------

	/** Un effet additif ou translucide (lueur d'hélice) a été soumis : masque de profondeur à rendre à {@code AFTER_TRANSLUCENT_FEATURES}. */
	static void markSubmitted() {
		submittedThisFrame = true;
	}

	/** Un panache a-t-il été soumis depuis la dernière clôture d'image (lu à {@code AFTER_TRANSLUCENT_FEATURES}) ? */
	static boolean takeSubmitted() {
		boolean submitted = submittedThisFrame;
		submittedThisFrame = false;
		return submitted;
	}

	/**
	 * Clôture de l'image ({@code END_MAIN}, après les rappels de géométrie) : relevé des compteurs, remis à zéro au début de l'image
	 * suivante ({@link #beginFrame}) ; une image sans extraction de vaisseau relève des compteurs nuls. L'extraction est close ici
	 * aussi (au cas où {@code END_EXTRACTION} manquerait) et les rangs relâchés : aucune image ne reprend ceux d'une autre.
	 */
	static void endFrame() {
		lastFrame = countersFresh ? new FrameStats(frameExtracted, frameDrawn, frameTriangles, frameExtractNanos, frameEmitNanos, frameCapped)
			: FrameStats.EMPTY;
		countersFresh = false;
		extractionClosed = true;
		RANKS.clear();
		if (recording != null) {
			recording.add(lastFrame);
		}
	}

	/** Compteurs de la dernière image close. */
	public static FrameStats lastFrame() {
		return lastFrame;
	}

	private static @Nullable List<FrameStats> recording;

	/** Commence à garder les compteurs de chaque image (mesures des tests). */
	public static void startRecording() {
		recording = new ArrayList<>();
	}

	/** Images gardées depuis {@link #startRecording} (0 sans enregistrement). */
	public static int recordedFrames() {
		return recording == null ? 0 : recording.size();
	}

	/** Compteurs des images depuis {@link #startRecording}, dans l'ordre ; arrête l'enregistrement. */
	public static List<FrameStats> stopRecording() {
		List<FrameStats> frames = recording == null ? List.of() : List.copyOf(recording);
		recording = null;
		return frames;
	}

	private static boolean solidityProbe;

	/**
	 * Sonde de longueur dessinée (tests du lot F) : pour chaque bouche dessinée du vaisseau sondé, étendue le long de l'axe des sommets
	 * posés sur l'axe (colonne centrale des rubans, dont le bout de la gaine), comparée à la longueur libre et à la longueur entière.
	 */
	private static final class LengthProbe implements PlumeGeometry.Sink {
		private static final PlumeGeometry.Sink NOWHERE = (x, y, z, argb) -> {
		};
		private PlumeGeometry.Sink target = NOWHERE;
		private double ox;
		private double oy;
		private double oz;
		private double ax;
		private double ay;
		private double az;
		private double extent;
		int mouths;
		double maxDrawn;
		double maxOverFree = Double.NEGATIVE_INFINITY;
		double maxError;
		double maxShortfall;

		LengthProbe begin(PlumeGeometry.Sink sink, Mouth mouth) {
			target = sink;
			ox = mouth.x();
			oy = mouth.y();
			oz = mouth.z();
			ax = mouth.axis().getStepX();
			ay = mouth.axis().getStepY();
			az = mouth.axis().getStepZ();
			extent = 0.0;
			return this;
		}

		@Override
		public void vertex(float x, float y, float z, int argb) {
			double dx = x - ox;
			double dy = y - oy;
			double dz = z - oz;
			double along = dx * ax + dy * ay + dz * az;
			double across = dx * dx + dy * dy + dz * dz - along * along;
			if (across < 1.0e-6) {
				extent = Math.max(extent, along);
			}
			target.vertex(x, y, z, argb);
		}

		/** Bouche émise : longueur mesurée contre {@code F} et contre la longueur entière de l'image ({@code min(L, F)} attendue). */
		void end(Mouth mouth) {
			double whole = PlumeGeometry.length(mouth.style(), mouth.radius(), Math.min(1.0, mouth.intensity()), mouth.flicker());
			double expected = PlumeGeometry.drawnLength(whole, mouth.maxLength());
			mouths++;
			maxDrawn = Math.max(maxDrawn, extent);
			if (Double.isFinite(mouth.maxLength())) {
				maxOverFree = Math.max(maxOverFree, extent - mouth.maxLength());
			}
			maxError = Math.max(maxError, Math.abs(extent - expected));
			maxShortfall = Math.max(maxShortfall, whole - extent);
			target = NOWHERE;
		}
	}

	/**
	 * Mesures de la sonde de longueur : bouches mesurées, plus longue flamme dessinée, plus grand dépassement de {@code F} (−∞ : F
	 * jamais finie), plus grand écart à {@code min(L, F)}, plus grand raccourcissement par rapport à la longueur entière {@code L}.
	 */
	public record LengthStats(int mouths, double maxDrawn, double maxOverFree, double maxError, double maxShortfall) {
	}

	private static final LengthProbe LENGTH_PROBE = new LengthProbe();
	private static int lengthProbeShip = Integer.MIN_VALUE;

	/** Sonde de longueur sur le vaisseau {@code shipId} ({@link Integer#MIN_VALUE} : coupée), mesures remises à zéro. */
	public static void setLengthProbe(int shipId) {
		lengthProbeShip = shipId;
		LENGTH_PROBE.mouths = 0;
		LENGTH_PROBE.maxDrawn = 0.0;
		LENGTH_PROBE.maxOverFree = Double.NEGATIVE_INFINITY;
		LENGTH_PROBE.maxError = 0.0;
		LENGTH_PROBE.maxShortfall = 0.0;
	}

	/** Mesures de la sonde de longueur depuis {@link #setLengthProbe}. */
	public static LengthStats lengthStats() {
		return new LengthStats(LENGTH_PROBE.mouths, LENGTH_PROBE.maxDrawn, LENGTH_PROBE.maxOverFree, LENGTH_PROBE.maxError, LENGTH_PROBE.maxShortfall);
	}

	/** Active la mesure de solidarité (tests) et remet ses écarts à zéro. */
	public static void setSolidityProbe(boolean enabled) {
		solidityProbe = enabled;
		maxOriginError = 0.0;
		maxAxisError = 0.0;
		solidityFrames = 0;
	}

	/** Écart maximal (bloc) entre l'origine dessinée et l'origine attendue de la première bouche, images mesurées. */
	public static double maxOriginError() {
		return maxOriginError;
	}

	/** Écart maximal (rad) entre l'axe dessiné et l'axe attendu. */
	public static double maxAxisError() {
		return maxAxisError;
	}

	public static int solidityFrames() {
		return solidityFrames;
	}
}
