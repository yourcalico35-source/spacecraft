package com.spacecraft.client.render.space;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.spacecraft.SpaceCraft;
import com.spacecraft.space.earth.EarthFace;
import java.util.Optional;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Masque de profondeur de la Terre (P6C_DESIGN, « Masque de profondeur de la Terre », 2026-10-15), côté client. La Terre est un
 * imposteur dessiné dans la passe du ciel, sans profondeur : sans masque, un bloc, un vaisseau ou une entité situé derrière elle
 * serait dessiné par-dessus. Le vrai cube de la Terre, à sa vraie place dans le repère de la tranche courante
 * ({@code EarthMapping#maskOffset}, décalage de tranche compris), est donc dessiné à la fin de la passe du ciel, avant la passe
 * principale (terrain opaque, Sodium compris, entités, vaisseaux, fantômes, particules), en <b>profondeur seulement</b> : aucune
 * écriture de couleur, écriture de profondeur. Tout ce qui est derrière la Terre échoue au test de profondeur, au pixel près, et
 * l'imposteur reste visible ; tout ce qui est devant passe. Le plan lointain de la projection rogne ce qui est hors de portée (rien
 * n'y est dessiné). Rien quand la caméra est dans le cube fermé, ni hors de l'espace.
 *
 * <p>Ordre vérifié dans {@code LevelRenderer#renderLevel} (26.2) : passe {@code clear} (couleur, et profondeur à 0 : depuis 26.2,
 * la profondeur est inversée, plan lointain à 0, plan proche à 1, test ≥ ; en 26.1, effacée à 1), passe {@code sky} (pipelines du
 * ciel sans état de profondeur : la profondeur reste à 0 ; le masque s'y ajoute par M13c), puis passe {@code main}. Le masque suit
 * l'inversion par l'état de profondeur par défaut de blaze3d. Avec le repli {@code START_MAIN}, le masque est dessiné au début de la passe principale, toujours avant le
 * terrain. Les LOD de Distant Horizons ne le respectent pas (tampon de profondeur à part) ; avec un pack de shaders Iris, non
 * vérifié.
 *
 * <p>Pipeline dédié, précompilé au chargement des ressources ({@code SpaceSkyRenderer#registerPipelines} ; shader vanilla
 * {@code core/position}) ; 6 quads (12 triangles), faces arrière éliminées : seules les faces tournées vers la caméra écrivent leur
 * profondeur.
 */
public final class EarthDepthMask {
	/** Position seule, aucune écriture de couleur, test et écriture de profondeur (par défaut : ≥ en 26.2), faces arrière éliminées. */
	public static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
		.withLocation(SpaceCraft.id("pipeline/earth_depth_mask"))
		.withVertexShader("core/position")
		.withFragmentShader("core/position")
		.withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_NONE))
		.withVertexBinding(0, DefaultVertexFormat.POSITION)
		.withPrimitiveTopology(PrimitiveTopology.QUADS)
		.withDepthStencilState(DepthStencilState.DEFAULT)
		.build();
	/** Indices du cube entier (6 quads de 2 triangles). */
	public static final int INDEX_COUNT = 36;

	/** Images où le masque a été dessiné depuis le lancement (tests, mesures). */
	public static long frames;
	/** Le masque a été dessiné à la dernière image du ciel de l'espace. */
	public static boolean lastFrame;
	/** Décalage du vrai cube depuis la caméra à la dernière image dessinée (tests). */
	public static @Nullable Vec3 lastOffset;

	private static @Nullable GpuBuffer cube;

	private EarthDepthMask() {
	}

	/**
	 * Cube unité {@code [−1 ; 1]³} en position seule, 4 sommets par face dans l'ordre d'{@link EarthFace} ({@link EarthFace#corner}),
	 * tournés dans le sens direct vu de l'extérieur (comme le cube de l'imposteur) : les faces arrière sont éliminées par le pipeline.
	 */
	static GpuBuffer cube() {
		if (cube == null) {
			VertexFormat format = DefaultVertexFormat.POSITION;
			try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(24 * format.getVertexSize())) {
				BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, format);
				for (EarthFace face : EarthFace.values()) {
					for (int corner = 0; corner < EarthFace.CORNERS; corner++) {
						Vector3fc position = face.corner(corner);
						builder.addVertex(position.x(), position.y(), position.z());
					}
				}
				try (MeshData mesh = builder.buildOrThrow()) {
					cube = RenderSystem.getDevice().createBuffer(() -> "Space earth depth mask", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
				}
			}
		}
		return cube;
	}

	/** Bilan de l'image : masque dessiné ou non (caméra dans la Terre), et son décalage. */
	static void frame(@Nullable Vec3 offset) {
		lastFrame = offset != null;
		lastOffset = offset;
		if (offset != null) {
			frames++;
		}
	}
}
