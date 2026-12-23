package com.spacecraft.paint;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.registry.FabricRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Mondes, vaisseaux et plans peints avec le mod SC Painter (0.7 à 0.9.1) : relus avec leurs couleurs et leurs finitions
 * (docs/PAINT_DESIGN.md). Ses « marques » sont une liste de positions et d'entiers, rangée sous {@value #KEY} ; ses vitres, des blocs à
 * part, redeviennent les nôtres par des alias de registre. Lecture seule : à la sauvegarde suivante, tout est écrit à notre format.
 *
 * <p>Sans effet si son module commun ({@value #KEY}) est installé : les deux mods ne peuvent pas marcher ensemble ({@code breaks} de
 * {@code fabric.mod.json}).
 */
public final class LegacyPainter {
	/** Module commun des mods de g0shtj0sh : clé de ses données dans un vaisseau et dans un plan, espace de noms de son attachement. */
	public static final String KEY = "sc_addons_core";
	private static final int COLOR_MASK = 0x1F;
	/** Valeur du champ de couleur à partir de laquelle la couleur est libre, écrite à part, et la finition codée ici. */
	private static final int FREE_COLOR = 17;
	private static final int FINISHES_PER_BIT = 15;

	/** Marques telles qu'elles sont écrites : positions ({@link BlockPos#asLong}) et valeurs, deux tableaux de même longueur. */
	public record Marks(long[] positions, int[] values) {
		public static final Codec<Marks> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.LONG_STREAM.fieldOf("p").forGetter(marks -> LongStream.of(marks.positions())),
			Codec.INT_STREAM.fieldOf("v").forGetter(marks -> IntStream.of(marks.values()))
		).apply(i, (positions, values) -> new Marks(positions.toArray(), values.toArray())));

		/** Peint les blocs de {@code storage}, positions dans son repère ; celles sans bloc à peindre sont ignorées. */
		public void applyTo(ShipBlockStorage storage) {
			for (int i = 0; i < Math.min(positions.length, values.length); i++) {
				storage.setPaint(BlockPos.getX(positions[i]), BlockPos.getY(positions[i]), BlockPos.getZ(positions[i]), convert(values[i]));
			}
		}
	}

	private static @Nullable AttachmentType<Marks> chunkMarks;

	private LegacyPainter() {
	}

	/** Après l'enregistrement des blocs et des objets. */
	public static void initialize() {
		if (FabricLoader.getInstance().isModLoaded(KEY)) {
			return;
		}
		alias("sc_painter", "glass", BuiltInRegistries.BLOCK.getKey(ModBlocks.WINDOW_BLOCK));
		for (ArmorShape shape : ArmorShape.values()) {
			Identifier window = BuiltInRegistries.BLOCK.getKey(ModBlocks.armorShape(ArmorMaterial.WINDOW, shape));
			String glass = window.getPath().replaceFirst("^window_", "glass_");
			alias("sc_painter", glass, window);
			alias("sc_glass", glass, window);
		}
		((FabricRegistry) BuiltInRegistries.ITEM).addAlias(Identifier.fromNamespaceAndPath("sc_painter", "paint_gun"),
			BuiltInRegistries.ITEM.getKey(ModItems.PAINT_GUN));
		chunkMarks = AttachmentRegistry.create(Identifier.fromNamespaceAndPath(KEY, "marques"), builder -> builder.persistent(Marks.CODEC));
		ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> convert(chunk));
	}

	private static void alias(String namespace, String path, Identifier current) {
		Identifier old = Identifier.fromNamespaceAndPath(namespace, path);
		for (Registry<?> registry : new Registry<?>[] {BuiltInRegistries.BLOCK, BuiltInRegistries.ITEM}) {
			((FabricRegistry) registry).addAlias(old, current);
		}
	}

	/** Attachement de chunk des marques, null si le module commun de SC Painter est installé (tests). */
	@VisibleForTesting
	public static @Nullable AttachmentType<Marks> chunkMarks() {
		return chunkMarks;
	}

	/** Convertit les marques d'un chunk qui en porte encore ; un bloc déjà peint chez nous garde sa peinture. */
	@VisibleForTesting
	public static void convert(LevelChunk chunk) {
		Marks marks = chunkMarks == null ? null : chunk.removeAttached(chunkMarks);
		if (marks == null) {
			return;
		}
		ChunkPaint known = chunk.getAttached(ModAttachments.CHUNK_PAINT);
		ChunkPaint.Editor editor = new ChunkPaint.Editor(known == null ? ChunkPaint.Snapshot.EMPTY : known.snapshot());
		int converted = 0;
		for (int i = 0; i < Math.min(marks.positions().length, marks.values().length); i++) {
			BlockPos pos = BlockPos.of(marks.positions()[i]);
			if (pos.getX() >> 4 != chunk.getPos().x() || pos.getZ() >> 4 != chunk.getPos().z()) {
				continue;
			}
			int paint = Paintable.fit(chunk.getBlockState(pos), convert(marks.values()[i]));
			if (Paint.isPainted(paint) && !Paint.isPainted(editor.get(pos.getX(), pos.getY(), pos.getZ()))
				&& editor.set(pos.getX(), pos.getY(), pos.getZ(), paint)) {
				converted++;
			}
		}
		WorldPaintStore.replace(chunk, editor);
		SpaceCraft.LOGGER.info("Peinture de SC Painter convertie dans le chunk {} : {} bloc(s)", chunk.getPos(), converted);
	}

	/**
	 * Peinture d'une marque : bits 0 à 4, 0 (rien), 1 à 16 (teintures vanilla, sans finition) ou 17 + finition modulo 15 ; bits 6 à 29,
	 * couleur libre ; bit 30, finition divisée par 15. Le bit 5 appartient à un autre mod.
	 */
	public static int convert(int mark) {
		int color = mark & COLOR_MASK;
		if (color == 0) {
			return Paint.NONE;
		}
		if (color < FREE_COLOR) {
			return Paint.of(DyeColor.byId(color - 1).getTextureDiffuseColor(), PaintFinish.STANDARD);
		}
		return Paint.of(mark >>> 6, PaintFinish.byIndex(color - FREE_COLOR + FINISHES_PER_BIT * (mark >>> 30 & 1)));
	}
}
