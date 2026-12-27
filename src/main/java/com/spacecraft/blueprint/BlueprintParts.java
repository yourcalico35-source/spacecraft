package com.spacecraft.blueprint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.paint.PaintSection;
import com.spacecraft.paint.PaintSections;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointKinematics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Parties mobiles d'un plan ({@link BlueprintPart}, P9_DESIGN §9.12) : règle de cohérence unique ({@link #admit}), relecture du disque, réseau.
 * Pur (JUnit {@code BlueprintPartsTest}).
 *
 * <p>Sur le disque, une partie incohérente est retirée avec toutes celles qu'elle porte, et le plan est signalé comme réparé. Sur le réseau, où
 * le serveur n'envoie que des plans déjà relus, elle fait refuser le paquet. Les tailles sont contrôlées avant, sur le total du plan
 * ({@link BlueprintShape}).
 */
final class BlueprintParts {
	private BlueprintParts() {
	}

	// --- Cohérence ------------------------------------------------------------------------------------------------

	/**
	 * La partie, si elle peut s'ajouter après {@code before} (parties déjà admises d'un plan de grille principale {@code main}), sa valeur
	 * ramenée dans les bornes de l'articulation ; null sinon. Les deux cases sont aussi cherchées dans les boîtes : une position démesurée
	 * retomberait, une fois ramenée à sa section, sur une case réelle.
	 */
	static @Nullable BlueprintPart admit(PlanGrid main, List<BlueprintPart> before, BlueprintPart part) {
		if (before.size() >= BlueprintSettings.MAX_PARTS || part.parent() < 0 || part.parent() > before.size()) {
			return null;
		}
		PlanGrid parent = grid(main, before, part.parent());
		BlockState baseState = parent.getBlockState(part.base());
		if (!parent.bounds().isInside(part.base()) || !(baseState.getBlock() instanceof JointBase base) || MultiCellBlock.isSecondary(baseState)) {
			return null;
		}
		for (BlueprintPart other : before) {
			if (other.parent() == part.parent() && other.base().equals(part.base())) {
				return null;
			}
		}
		BlockState headState = part.grid().getBlockState(part.head());
		if (!part.grid().bounds().isInside(part.head()) || !(headState.getBlock() instanceof JointHeadBlock head) || head.kind() != base.kind()
			|| FacingRollBlock.orientation(headState) != FacingRollBlock.orientation(baseState)) {
			return null;
		}
		BlockPos offset = headOffset(restOffset(main, before, part.parent()), baseState, part);
		if (geometryProblem(part.grid().bounds(), offset, BlueprintData.HARD_MAX_SPAN) != null) {
			return null;
		}
		return new BlueprintPart(part.parent(), part.base(), part.head(), boundedValue(base.kind(), part.value()), part.grid());
	}

	/** Grille {@code index} : 0 pour la principale, k pour la k-ième partie. */
	static PlanGrid grid(PlanGrid main, List<BlueprintPart> parts, int index) {
		return index == 0 ? main : parts.get(index - 1).grid();
	}

	/** Voir {@link BlueprintData#restOffset}. */
	static BlockPos restOffset(PlanGrid main, List<BlueprintPart> parts, int index) {
		if (index == 0) {
			return BlockPos.ZERO;
		}
		BlueprintPart part = parts.get(index - 1);
		return headOffset(restOffset(main, parts, part.parent()), grid(main, parts, part.parent()).getBlockState(part.base()), part);
	}

	/** Au repos, la tête est dans la case devant la base, comme à son apparition ({@code JointHeads}). */
	private static BlockPos headOffset(BlockPos parentOffset, BlockState baseState, BlueprintPart part) {
		return parentOffset.offset(part.base()).relative(SEBlock.facing(baseState)).subtract(part.head());
	}

	/** Voir {@link BlueprintData#overlapsAtRest}. Seules les cases de la plus petite de deux grilles aux boîtes sécantes sont parcourues. */
	static boolean overlapAtRest(PlanGrid main, List<BlueprintPart> parts) {
		List<BlockPos> offsets = new ArrayList<>(parts.size() + 1);
		for (int index = 0; index <= parts.size(); index++) {
			offsets.add(restOffset(main, parts, index));
			for (int other = 0; other < index; other++) {
				if (overlap(grid(main, parts, index), offsets.get(index), grid(main, parts, other), offsets.get(other))) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean overlap(PlanGrid a, BlockPos offsetA, PlanGrid b, BlockPos offsetB) {
		if (a.blockCount() > b.blockCount()) {
			return overlap(b, offsetB, a, offsetA);
		}
		BlockPos shift = offsetA.subtract(offsetB);
		BoundingBox box = b.bounds();
		if (!a.bounds().moved(shift.getX(), shift.getY(), shift.getZ()).intersects(box)) {
			return false;
		}
		boolean[] found = new boolean[1];
		a.forEachBlock((x, y, z, state) -> found[0] = found[0]
			|| !b.getBlockState(x + shift.getX(), y + shift.getY(), z + shift.getZ()).isAir());
		return found[0];
	}

	/** Valeur finie, dans les bornes de l'articulation ; angle d'un rotor ramené dans un tour. Zéro (repos) pour une valeur qui n'est pas finie. */
	private static double boundedValue(JointKind kind, double value) {
		if (!Double.isFinite(value)) {
			return 0.0;
		}
		BlockDefinitions.JointDefinition definition = BlockDefinitions.joint(kind);
		return Double.isFinite(definition.minValue()) ? Math.clamp(value, definition.minValue(), definition.maxValue()) : JointKinematics.wrapAngle(value);
	}

	/**
	 * Géométrie impossible d'une partie de boîte {@code box}, décalée de {@code offset} au repos, ou null. Comme la grille principale, elle
	 * tient dans [0, {@code maxSpan}[ dans son propre repère. Au repos, le plan entier est d'un seul tenant et la grille principale touche les
	 * trois plans de coordonnée nulle : aucune case n'en est à {@code maxSpan} ou plus, d'un côté comme de l'autre.
	 */
	static @Nullable String geometryProblem(BoundingBox box, BlockPos offset, int maxSpan) {
		BoundingBox rest = box.moved(offset.getX(), offset.getY(), offset.getZ());
		if (Math.min(box.minX(), Math.min(box.minY(), box.minZ())) >= 0 && Math.max(box.maxX(), Math.max(box.maxY(), box.maxZ())) < maxSpan
			&& Math.min(rest.minX(), Math.min(rest.minY(), rest.minZ())) > -maxSpan && Math.max(rest.maxX(), Math.max(rest.maxY(), rest.maxZ())) < maxSpan) {
			return null;
		}
		return BlueprintData.IMPOSSIBLE_GEOMETRY + " : partie mobile de " + box.minX() + ", " + box.minY() + ", " + box.minZ() + " à " + box.maxX() + ", "
			+ box.maxY() + ", " + box.maxZ() + ", décalée de " + offset.toShortString() + " (moins de " + maxSpan + " par axe)";
	}

	static boolean same(List<BlueprintPart> mine, List<BlueprintPart> theirs) {
		if (mine.size() != theirs.size()) {
			return false;
		}
		for (int i = 0; i < mine.size(); i++) {
			if (!mine.get(i).sameAs(theirs.get(i))) {
				return false;
			}
		}
		return true;
	}

	// --- Disque ---------------------------------------------------------------------------------------------------

	/** Forme brute d'une partie, comme {@code BlueprintData.Raw} pour la grille principale. */
	private record Raw(int parent, BlockPos base, BlockPos head, double value, ShipBlockStorage blocks, Optional<Long2ObjectMap<PaintSection>> paint) {
		static final Codec<Raw> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("parent").forGetter(Raw::parent),
			BlockPos.CODEC.fieldOf("base").forGetter(Raw::base),
			BlockPos.CODEC.fieldOf("head").forGetter(Raw::head),
			Codec.DOUBLE.lenientOptionalFieldOf("value", 0.0).forGetter(Raw::value),
			ShipBlockStorage.CODEC.fieldOf("blocks").forGetter(Raw::blocks),
			PaintSections.CODEC.lenientOptionalFieldOf("paint").forGetter(Raw::paint)
		).apply(instance, Raw::new));
	}

	/**
	 * Élément de la liste {@code parts}. Un élément illisible garde sa place ({@code raw} null) : les autres désignent leur parent par son rang.
	 *
	 * @param intact faux si des blocs inconnus y ont été changés en air, ou s'il est illisible
	 */
	record Element(@Nullable Raw raw, boolean intact) {
		private static Element of(BlueprintPart part) {
			return new Element(new Raw(part.parent(), part.base(), part.head(), part.value(), part.grid().storage(), part.grid().paint()), true);
		}

		private static Element parse(Dynamic<?> dynamic) {
			// Message jamais assemblé : il citerait l'élément en entier.
			DataResult<Raw> parsed = Raw.CODEC.parse(dynamic);
			return new Element(parsed.resultOrPartial().orElse(null), parsed.isSuccess());
		}

		int blockCount() {
			return raw == null ? 0 : raw.blocks().blockCount();
		}

		int sectionCount() {
			return raw == null ? 0 : raw.blocks().sectionKeys().size();
		}
	}

	/** Liste {@code parts} d'un plan ; chaque élément est lu à part, un seul illisible n'emporte pas les autres. */
	static final Codec<List<Element>> CODEC = Codec.of(Raw.CODEC.listOf().comap(elements -> elements.stream().map(Element::raw).toList()),
		Codec.PASSTHROUGH.listOf().map(elements -> elements.stream().<Element>map(Element::parse).toList()));

	static List<Element> elements(List<BlueprintPart> parts) {
		return parts.stream().map(Element::of).toList();
	}

	/**
	 * Parties gardées à la relecture.
	 *
	 * @param dropped parties retirées : illisibles ou incohérentes, et celles qu'elles portaient
	 * @param intact  rien n'a été retiré et aucun bloc inconnu n'a été changé en air
	 */
	record Kept(List<BlueprintPart> parts, int dropped, boolean intact) {
	}

	/**
	 * Parties cohérentes de {@code elements}, blocs nettoyés comme ceux de la grille principale ({@link BlueprintData#cleaned}, qui compte dans
	 * {@code removed}), tête remise à l'orientation de sa base. Les rangs des parents suivent les retraits.
	 */
	static Kept keep(PlanGrid main, List<Element> elements, int[] removed) {
		List<BlueprintPart> parts = new ArrayList<>(elements.size());
		// Rang écrit → rang gardé (−1 : retirée) ; la grille principale garde 0.
		int[] ranks = new int[elements.size() + 1];
		boolean intact = true;
		for (int rank = 1; rank <= elements.size(); rank++) {
			Element element = elements.get(rank - 1);
			Raw raw = element.raw();
			intact &= element.intact();
			ranks[rank] = -1;
			if (raw == null || raw.parent() < 0 || raw.parent() >= rank || ranks[raw.parent()] < 0) {
				continue;
			}
			// Boîte vérifiée avant le nettoyage, comme pour la grille principale : il cherche les cases voisines.
			BoundingBox box = raw.blocks().bounds();
			if (box == null || geometryProblem(box, BlockPos.ZERO, BlueprintData.HARD_MAX_SPAN) != null) {
				continue;
			}
			int parent = ranks[raw.parent()];
			ShipBlockStorage blocks = BlueprintData.cleaned(raw.blocks(), removed);
			BlockState baseState = grid(main, parts, parent).getBlockState(raw.base());
			BlockState headState = blocks.getBlockState(raw.head());
			if (baseState.getBlock() instanceof JointBase && headState.getBlock() instanceof JointHeadBlock) {
				blocks.setBlockState(raw.head(), FacingRollBlock.withOrientation(headState, FacingRollBlock.orientation(baseState)));
			}
			raw.paint().ifPresent(blocks::applyPaint);
			BlueprintPart part = admit(main, parts, new BlueprintPart(parent, raw.base(), raw.head(), raw.value(), new PlanGrid(blocks)));
			if (part != null) {
				parts.add(part);
				ranks[rank] = parts.size();
			}
		}
		int dropped = elements.size() - parts.size();
		return new Kept(List.copyOf(parts), dropped, intact && dropped == 0);
	}

	// --- Réseau ---------------------------------------------------------------------------------------------------

	static void write(FriendlyByteBuf buf, List<BlueprintPart> parts) {
		buf.writeVarInt(parts.size());
		for (BlueprintPart part : parts) {
			buf.writeVarInt(part.parent());
			writeCell(buf, part.base());
			writeCell(buf, part.head());
			buf.writeDouble(part.value());
			part.grid().storage().writeBlocks(buf);
		}
	}

	/** Parties écrites par {@link #write} ; {@link DecoderException} si l'une est incohérente ou si le total passe les plafonds absolus. */
	static List<BlueprintPart> read(FriendlyByteBuf buf, PlanGrid main) {
		int count = buf.readVarInt();
		if (count < 0 || count > BlueprintSettings.MAX_PARTS) {
			throw new DecoderException("Plan invalide : " + count + " parties mobiles");
		}
		List<BlueprintPart> parts = new ArrayList<>(count);
		int blocks = main.blockCount();
		int sections = main.sectionCount();
		for (int i = 0; i < count; i++) {
			int parent = buf.readVarInt();
			BlockPos base = readCell(buf);
			BlockPos head = readCell(buf);
			double value = buf.readDouble();
			PlanGrid grid = new PlanGrid(ShipBlockStorage.readBlocks(buf, BlueprintData.HARD_MAX_SECTIONS - sections));
			blocks += grid.blockCount();
			sections += grid.sectionCount();
			if (blocks > BlueprintData.HARD_MAX_BLOCKS) {
				throw new DecoderException("Plan invalide : " + blocks + " blocs");
			}
			BlueprintPart part = admit(main, parts, new BlueprintPart(parent, base, head, value, grid));
			if (part == null) {
				throw new DecoderException("Plan invalide : partie mobile " + (i + 1) + " incohérente");
			}
			parts.add(part);
		}
		return List.copyOf(parts);
	}

	/** En entiers variables, comme l'ancre du plan : {@code writeBlockPos} tronquerait une case haute. */
	private static void writeCell(FriendlyByteBuf buf, BlockPos pos) {
		buf.writeVarInt(pos.getX());
		buf.writeVarInt(pos.getY());
		buf.writeVarInt(pos.getZ());
	}

	private static BlockPos readCell(FriendlyByteBuf buf) {
		return new BlockPos(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
	}
}
