package com.spacecraft.client.render.ship;

import it.unimi.dsi.fastutil.longs.LongArrayList;

/**
 * Mesures du rendu des vaisseaux par image (P8 lot F, banc F0), thread de rendu uniquement. Trois postes, cumulés sur tous
 * les vaisseaux d'une image :
 * <ul>
 *   <li><b>extraction</b> : {@code ShipEntityRenderer#extractRenderState} et {@code #submit} (pose, élagage des sections,
 *       préparation du maillage compris) ;</li>
 *   <li><b>maillage</b> : la part de l'extraction consacrée au maillage (instantanés et installation en asynchrone,
 *       reconstruction complète en synchrone, lumière interne) ;</li>
 *   <li><b>émission</b> : les rappels de {@code submitCustomGeometry} (écriture des sommets), et le nombre de quads écrits.</li>
 * </ul>
 * L'image est close à la fin de la passe principale ({@code LevelRenderEvents.END_MAIN}), après les rappels de géométrie.
 * Un enregistrement (tests, banc) garde les mesures de chaque image jusqu'à {@link #stopRecording()}.
 */
public final class ShipRenderStats {
	/** Mesures d'une suite d'images (ns), dans l'ordre. */
	public record Recording(long[] extract, long[] mesh, long[] emit, long[] quads) {
		public int frames() {
			return extract.length;
		}
	}

	private static long extractNanos;
	private static long meshNanos;
	private static long emitNanos;
	private static long emittedQuads;
	private static long lastExtractNanos;
	private static long lastMeshNanos;
	private static long lastEmitNanos;
	private static boolean recording;
	private static final LongArrayList RECORDED_EXTRACT = new LongArrayList();
	private static final LongArrayList RECORDED_MESH = new LongArrayList();
	private static final LongArrayList RECORDED_EMIT = new LongArrayList();
	private static final LongArrayList RECORDED_QUADS = new LongArrayList();

	private ShipRenderStats() {
	}

	public static void addExtract(long nanos) {
		extractNanos += nanos;
	}

	public static void addMesh(long nanos) {
		meshNanos += nanos;
	}

	public static void addEmit(long nanos, int quads) {
		emitNanos += nanos;
		emittedQuads += quads;
	}

	/** Fin de l'image : les cumuls deviennent les mesures de la dernière image. */
	public static void endFrame() {
		lastExtractNanos = extractNanos;
		lastMeshNanos = meshNanos;
		lastEmitNanos = emitNanos;
		if (recording) {
			RECORDED_EXTRACT.add(extractNanos);
			RECORDED_MESH.add(meshNanos);
			RECORDED_EMIT.add(emitNanos);
			RECORDED_QUADS.add(emittedQuads);
		}
		extractNanos = 0L;
		meshNanos = 0L;
		emitNanos = 0L;
		emittedQuads = 0L;
	}

	public static long lastExtractNanos() {
		return lastExtractNanos;
	}

	public static long lastMeshNanos() {
		return lastMeshNanos;
	}

	public static long lastEmitNanos() {
		return lastEmitNanos;
	}

	/** Commence à garder les mesures de chaque image (efface un enregistrement précédent). */
	public static void startRecording() {
		RECORDED_EXTRACT.clear();
		RECORDED_MESH.clear();
		RECORDED_EMIT.clear();
		RECORDED_QUADS.clear();
		recording = true;
	}

	/** Arrête l'enregistrement et renvoie les mesures des images closes depuis {@link #startRecording()}. */
	public static Recording stopRecording() {
		recording = false;
		return new Recording(RECORDED_EXTRACT.toLongArray(), RECORDED_MESH.toLongArray(), RECORDED_EMIT.toLongArray(), RECORDED_QUADS.toLongArray());
	}
}
