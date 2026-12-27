package com.spacecraft.client.suit.look;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.suit.look.model.Material;
import com.spacecraft.client.suit.look.model.PieceModel;
import com.spacecraft.client.suit.look.model.Quad;
import com.spacecraft.client.suit.look.model.SuitModels;
import com.spacecraft.survival.look.Finish;
import com.spacecraft.survival.look.PieceLook;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitSlot;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Petite image d'une pièce ou d'une tenue pour l'écran de personnalisation, dessinée par le processeur dans une texture et gardée tant
 * que rien ne change : Minecraft ne sait afficher qu'un seul aperçu 3D de chaque sorte à la fois dans un écran, pas une grille de
 * vignettes. Libérées à la fermeture de l'écran ({@link #releaseAll}). Thread de rendu.
 */
public final class Thumbnail {
	/** Ce que montre une vignette. Deux sujets égaux donnent la même image. */
	public sealed interface Subject {
	}

	/** Un modèle précis, peint comme la tenue. Pour un accessoire, {@code choice} est son numéro. */
	public record Piece(SuitLook look, SuitSlot slot, int choice) implements Subject {
		public Piece {
			// On ne garde que ce qui se voit : inutile de redessiner un casque quand les bottes changent de couleur.
			SuitLook kept = SuitLook.DEFAULT.withPiece(slot, look.piece(slot).withChoice(0)).withLights(look.lights());
			look = slot == SuitSlot.HELMET ? kept.withVisor(look.visor()) : kept;
		}
	}

	public record Outfit(SuitLook look) implements Subject {
	}

	private record Face(Vector3f[] corners, Quad quad, int color, Finish finish, float light) {
		boolean glass() {
			return quad.material() == Material.GLASS;
		}
	}

	private static final Map<String, Thumbnail> ALL = new HashMap<>();
	private static final int WIDTH = 96;
	private static final long FRAME_BUDGET = 4_000_000L;
	private static long spent;

	private final Identifier id;
	private final int height;
	private final DynamicTexture texture;
	private final float[] depth;
	private @Nullable Subject drawn;

	private Thumbnail(String name, int height) {
		this.id = SpaceCraft.id("dynamic/suit_thumbnail_" + name);
		this.height = height;
		this.texture = new DynamicTexture(() -> "SpaceCraft suit " + name, WIDTH, height, true);
		this.depth = new float[WIDTH * height];
		Minecraft.getInstance().getTextureManager().register(id, texture);
	}

	/** À appeler une fois par image de jeu : remet le temps de dessin à zéro. */
	public static void newFrame() {
		spent = 0L;
	}

	/** Écran fermé : textures rendues. */
	public static void releaseAll() {
		ALL.values().forEach(thumbnail -> Minecraft.getInstance().getTextureManager().release(thumbnail.id));
		ALL.clear();
	}

	/**
	 * L'image à jour pour cet emplacement de l'écran, ou null si elle n'est pas encore dessinée : au-delà de quelques millisecondes par
	 * image de jeu, les vignettes en retard attendent la suivante plutôt que de la ralentir.
	 */
	public static @Nullable Identifier get(String place, Subject subject, int widthRatio, int heightRatio) {
		Thumbnail thumbnail = ALL.computeIfAbsent(place, name -> new Thumbnail(name, WIDTH * heightRatio / widthRatio));
		if (!subject.equals(thumbnail.drawn) && spent < FRAME_BUDGET) {
			long start = System.nanoTime();
			thumbnail.draw(subject);
			thumbnail.drawn = subject;
			spent += System.nanoTime() - start;
		}
		return thumbnail.drawn == null ? null : thumbnail.id;
	}

	private void draw(Subject subject) {
		List<Face> faces = new ArrayList<>();
		switch (subject) {
			case Piece piece -> addPiece(piece, faces);
			case Outfit outfit -> addOutfit(outfit.look, faces);
		}
		NativeImage image = texture.getPixels();
		image.fillRect(0, 0, WIDTH, height, 0);
		Arrays.fill(depth, Float.MAX_VALUE);
		fit(faces);
		for (boolean glass : new boolean[] {false, true}) {
			for (Face face : faces) {
				if (face.glass() == glass) {
					fill(face, image);
				}
			}
		}
		texture.upload();
	}

	private static void addPiece(Piece piece, List<Face> faces) {
		SuitSlot slot = piece.slot;
		float yaw = switch (slot) {
			case BACKPACK -> 212.0F;
			case LEFT_ARM, LEFT_LEG, LEFT_BOOT -> -32.0F;
			case ACCESSORY -> switch (piece.choice) {
				case 5, 11, 12 -> -48.0F;
				case 6 -> 12.0F;
				default -> 32.0F;
			};
			default -> 32.0F;
		};
		PieceModel model = SuitModels.get(slot, slot == SuitSlot.ACCESSORY ? piece.choice : slot.modelOf(piece.choice));
		add(model, piece.look.piece(slot), SuitRender.State.still(piece.look), view(yaw, 20.0F), faces);
	}

	private static void addOutfit(SuitLook look, List<Face> faces) {
		SuitRender.State state = SuitRender.State.still(look);
		SuitBones bones = SuitBones.STANDING;
		PoseStack pose = view(24.0F, 8.0F);
		for (SuitSlot slot : SuitSlot.ALL) {
			int index = slot.modelOf(look.piece(slot).choice());
			if (slot != SuitSlot.ACCESSORY && index >= 0) {
				addOn(bones.of(slot), SuitModels.get(slot, index), look.piece(slot), state, pose, faces);
			}
		}
		PieceLook accessories = look.piece(SuitSlot.ACCESSORY);
		for (int i = 0; i < SuitSlot.ACCESSORY.models(); i++) {
			if (look.wears(i)) {
				addOn(bones.ofAccessory(i), SuitModels.get(SuitSlot.ACCESSORY, i), accessories, state, pose, faces);
			}
		}
		addOn(bones.head(), SuitModels.head(), accessories, state, pose, faces);
	}

	private static void addOn(ModelPart bone, PieceModel model, PieceLook piece, SuitRender.State state, PoseStack pose, List<Face> faces) {
		pose.pushPose();
		bone.translateAndRotate(pose);
		add(model, piece, state, pose, faces);
		pose.popPose();
	}

	/** Regard légèrement plongeant ; à 0°, on voit la pièce de face. */
	private static PoseStack view(float yaw, float pitch) {
		float cy = Mth.cos(yaw * Mth.DEG_TO_RAD);
		float sy = Mth.sin(yaw * Mth.DEG_TO_RAD);
		float cp = Mth.cos(pitch * Mth.DEG_TO_RAD);
		float sp = Mth.sin(pitch * Mth.DEG_TO_RAD);
		PoseStack pose = new PoseStack();
		// JOML remplit colonne par colonne.
		pose.mulPose(new Matrix4f(
			cy, -sp * sy, cp * sy, 0,
			0, cp, sp, 0,
			-sy, -sp * cy, cp * cy, 0,
			0, 0, 0, 1));
		return pose;
	}

	private static void add(PieceModel model, PieceLook piece, SuitRender.State state, PoseStack pose, List<Face> faces) {
		Matrix4f matrix = pose.last().pose();
		for (PieceModel.Part part : List.of(model.fixed(), model.moving(), model.folding().formed())) {
			for (List<Quad> quads : List.of(part.solid(), part.glass())) {
				for (Quad quad : quads) {
					Vector3f normal = matrix.transformDirection(new Vector3f(quad.normalX(), quad.normalY(), quad.normalZ())).normalize();
					if (normal.z >= 0.0F) {
						continue;
					}
					Vector3f[] corners = new Vector3f[4];
					for (int i = 0; i < 4; i++) {
						corners[i] = matrix.transformPosition(new Vector3f(quad.x(i), quad.y(i), quad.z(i)));
					}
					float light = quad.material().shines() ? 1.0F
						: 0.62F + 0.38F * Math.max(0.0F, -normal.y * 0.7F - normal.z * 0.6F - normal.x * 0.3F);
					faces.add(new Face(corners, quad, SuitRender.color(quad.material(), piece, state), piece.finish(), Math.min(light, 1.0F)));
				}
			}
		}
	}

	/** Centre le tout et l'agrandit au maximum. */
	private void fit(List<Face> faces) {
		float x0 = Float.MAX_VALUE;
		float y0 = Float.MAX_VALUE;
		float x1 = -Float.MAX_VALUE;
		float y1 = -Float.MAX_VALUE;
		for (Face face : faces) {
			for (Vector3f p : face.corners) {
				x0 = Math.min(x0, p.x);
				x1 = Math.max(x1, p.x);
				y0 = Math.min(y0, p.y);
				y1 = Math.max(y1, p.y);
			}
		}
		float scale = 0.90F * Math.min(WIDTH / (x1 - x0), height / (y1 - y0));
		for (Face face : faces) {
			for (Vector3f p : face.corners) {
				p.x = (p.x - (x0 + x1) / 2.0F) * scale + WIDTH / 2.0F;
				p.y = (p.y - (y0 + y1) / 2.0F) * scale + height / 2.0F;
			}
		}
	}

	/** Chaque face est un parallélogramme : la position dans l'image donne directement celle dans la texture. */
	private void fill(Face face, NativeImage image) {
		Vector3f o = face.corners[0];
		float ax = face.corners[1].x - o.x;
		float ay = face.corners[1].y - o.y;
		float bx = face.corners[3].x - o.x;
		float by = face.corners[3].y - o.y;
		float area = ax * by - ay * bx;
		if (Math.abs(area) < 0.01F) {
			return;
		}
		int x0 = WIDTH;
		int y0 = height;
		int x1 = 0;
		int y1 = 0;
		for (Vector3f p : face.corners) {
			x0 = Math.min(x0, Mth.floor(p.x));
			x1 = Math.max(x1, Mth.ceil(p.x));
			y0 = Math.min(y0, Mth.floor(p.y));
			y1 = Math.max(y1, Mth.ceil(p.y));
		}
		Quad quad = face.quad;
		boolean blended = face.glass() && ARGB.alpha(face.color) < 255;
		NativeImage skin = SuitTextures.pixels(face.finish);
		for (int y = Math.max(0, y0); y < Math.min(height, y1); y++) {
			for (int x = Math.max(0, x0); x < Math.min(WIDTH, x1); x++) {
				float px = x + 0.5F - o.x;
				float py = y + 0.5F - o.y;
				float s = (px * by - py * bx) / area;
				float t = (ax * py - ay * px) / area;
				if (s < 0.0F || s > 1.0F || t < 0.0F || t > 1.0F) {
					continue;
				}
				float z = o.z + s * (face.corners[1].z - o.z) + t * (face.corners[3].z - o.z);
				int i = y * WIDTH + x;
				if (z >= depth[i]) {
					continue;
				}
				float u = quad.u(0) + s * (quad.u(1) - quad.u(0)) + t * (quad.u(3) - quad.u(0));
				float v = quad.v(0) + s * (quad.v(1) - quad.v(0)) + t * (quad.v(3) - quad.v(0));
				int tx = Math.min(skin.getWidth() - 1, (int) (u * skin.getWidth()));
				int ty = Math.min(skin.getHeight() - 1, (int) (v * skin.getHeight()));
				float shade = (skin.getPixel(tx, ty) & 255) / 255.0F * face.light;
				int color = face.color;
				int pixel = ARGB.color(255, (int) (ARGB.red(color) * shade), (int) (ARGB.green(color) * shade), (int) (ARGB.blue(color) * shade));
				if (blended) {
					int behind = image.getPixel(x, y);
					pixel = behind == 0 ? ARGB.color(ARGB.alpha(color), pixel) : ARGB.srgbLerp(ARGB.alpha(color) / 255.0F, behind, pixel);
				} else {
					depth[i] = z;
				}
				image.setPixel(x, y, pixel);
			}
		}
	}
}
