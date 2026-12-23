package com.spacecraft.paint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;

/**
 * Sections peintes sur le disque (vaisseau, chunk, plan) : liste de {@code {pos, colors, runs}}, indexées par
 * {@link SectionPos#asLong(int, int, int)}. Décodage <b>indulgent</b>, élément par élément : une peinture abîmée est ignorée avec un seul
 * avertissement, elle n'empêche jamais de charger les blocs (un plan aux tailles impossibles est refusé avant, {@code BlueprintShape}).
 */
public final class PaintSections {
	private static final Codec<byte[]> BYTES = Codec.BYTE_BUFFER.xmap(PaintSections::bytes, ByteBuffer::wrap);
	private static final Codec<int[]> INTS = Codec.INT_STREAM.xmap(IntStream::toArray, IntStream::of);
	private static final int MAX_MESSAGE = 200;

	private record Element(BlockPos pos, PaintSection section) {
		static final Codec<Element> CODEC = RecordCodecBuilder.create(i -> i.group(
			BlockPos.CODEC.fieldOf("pos").forGetter(Element::pos),
			RecordCodecBuilder.<PaintSection.Packed>mapCodec(p -> p.group(
				INTS.fieldOf("colors").forGetter(PaintSection.Packed::palette),
				BYTES.fieldOf("runs").forGetter(PaintSection.Packed::runs)
			).apply(p, PaintSection.Packed::new)).flatXmap(PaintSections::unpack, section -> DataResult.success(section.pack())).forGetter(Element::section)
		).apply(i, Element::new));
	}

	public static final Codec<Long2ObjectMap<PaintSection>> CODEC = Codec.of(
		Element.CODEC.listOf().comap(PaintSections::elements),
		Codec.PASSTHROUGH.listOf().map(PaintSections::fromElements));

	private PaintSections() {
	}

	private static byte[] bytes(ByteBuffer buffer) {
		byte[] bytes = new byte[buffer.remaining()];
		buffer.duplicate().get(bytes);
		return bytes;
	}

	private static DataResult<PaintSection> unpack(PaintSection.Packed packed) {
		try {
			return DataResult.success(PaintSection.unpack(packed));
		} catch (IllegalArgumentException e) {
			return DataResult.error(e::getMessage);
		}
	}

	private static List<Element> elements(Long2ObjectMap<PaintSection> sections) {
		List<Element> elements = new ArrayList<>(sections.size());
		for (Long2ObjectMap.Entry<PaintSection> entry : sections.long2ObjectEntrySet()) {
			long key = entry.getLongKey();
			elements.add(new Element(new BlockPos(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)), entry.getValue()));
		}
		return elements;
	}

	private static Long2ObjectMap<PaintSection> fromElements(List<Dynamic<?>> elements) {
		Long2ObjectMap<PaintSection> sections = new Long2ObjectOpenHashMap<>();
		int ignored = 0;
		@Nullable String first = null;
		for (int index = 0; index < elements.size(); index++) {
			DataResult<Element> parsed = Element.CODEC.parse(elements.get(index));
			if (parsed.result().isEmpty()) {
				ignored++;
				if (first == null) {
					String message = parsed.error().map(DataResult.Error::message).orElse("?");
					// Le message cite l'élément en entier.
					first = "élément " + index + " : " + (message.length() > MAX_MESSAGE ? message.substring(0, MAX_MESSAGE) + "…" : message);
				}
				continue;
			}
			Element element = parsed.result().get();
			if (!element.section().isEmpty()) {
				sections.put(SectionPos.asLong(element.pos().getX(), element.pos().getY(), element.pos().getZ()), element.section());
			}
		}
		if (ignored > 0) {
			SpaceCraft.LOGGER.warn("Peinture : {} section(s) illisible(s) ignorée(s) ({})", ignored, first);
		}
		return sections;
	}
}
