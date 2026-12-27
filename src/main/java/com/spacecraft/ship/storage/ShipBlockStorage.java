package com.spacecraft.ship.storage;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.blockentity.LegacyBlockEntityData;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintSection;
import com.spacecraft.paint.PaintSections;
import com.spacecraft.paint.Paintable;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.longs.Long2FloatMap;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Blocs d'un vaisseau en coordonnées locales entières, par sections 16³ ({@link PalettedContainer}, comme les
 * chunks). Les block entities embarquées ne sont pas instanciées : on garde leur NBT complet
 * ({@code saveWithFullMetadata}) indexé par position locale, côté serveur uniquement (règle R4). Ce NBT suit son bloc :
 * il est effacé dès que le bloc de sa position change ou ne porte plus de block entity.
 *
 * <p>Construction (P4) : les entrées des blocs incomplets ou endommagés ({@link ConstructionState}) sont gardées de même,
 * côté serveur seulement, sauvegardées avec les blocs (clé {@code construction}) et effacées quand le bloc change ou que
 * son nouvel état n'a plus de palier de construction. Jamais envoyées au client : le palier passe par l'état de bloc.
 *
 * <p>Usure des blocs vanilla (chantier vanilla-armor) : fraction de la résistance cumulée par les armes et les chocs, côté serveur
 * seulement, jamais pour un bloc constructible ni pour l'air ; effacée quand le bloc change de type (un autre état du même bloc la
 * garde : une porte ouverte puis fermée reste usée). Elle n'entre <b>pas</b> dans {@link #CODEC} ni sur le réseau (plans, contenu
 * envoyé aux clients et HDV inchangés : un plan imprimé donne un vaisseau neuf) : le vaisseau la sauvegarde à part
 * ({@code ShipEntity}, clé {@code vanilla_wear}).
 *
 * <p>Peinture (docs/PAINT_DESIGN.md) : couleur et finition d'un bloc ({@link Paint}), des deux côtés, rangées dans les sections. Même règle
 * d'effacement que l'usure. Envoyée au client avec les blocs ; hors de {@link #CODEC} : le vaisseau et le plan la sauvegardent à part
 * ({@link #paintSections}, clé {@code paint}). Elle a son propre journal : peindre ne change pas {@link #modificationCount}, donc ni la
 * coque ni une scission en attente ne sont revues.
 *
 * <p>Pas thread-safe : utilisé sur le thread serveur ou sur le thread de rendu client.
 */
public final class ShipBlockStorage {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	/** Même stratégie et même codec que les sections de chunk ({@code PalettedContainerFactory}). */
	public static final Strategy<BlockState> STATE_STRATEGY = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
	public static final Codec<PalettedContainer<BlockState>> STATES_CODEC = PalettedContainer.codecRW(BlockState.CODEC, STATE_STRATEGY, AIR);

	private record SectionEntry(BlockPos pos, PalettedContainer<BlockState> states) {
		static final Codec<SectionEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
			BlockPos.CODEC.fieldOf("pos").forGetter(SectionEntry::pos),
			STATES_CODEC.fieldOf("states").forGetter(SectionEntry::states)
		).apply(i, SectionEntry::new));
	}

	private record BlockEntityEntry(BlockPos pos, CompoundTag data) {
		static final Codec<BlockEntityEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
			BlockPos.CODEC.fieldOf("pos").forGetter(BlockEntityEntry::pos),
			CompoundTag.CODEC.fieldOf("data").forGetter(BlockEntityEntry::data)
		).apply(i, BlockEntityEntry::new));
	}

	private record ConstructionEntry(BlockPos pos, int mounted, float integrity) {
		static final Codec<ConstructionEntry> CODEC = RecordCodecBuilder.create(i -> i.group(
			BlockPos.CODEC.fieldOf("pos").forGetter(ConstructionEntry::pos),
			Codec.INT.fieldOf("m").forGetter(ConstructionEntry::mounted),
			Codec.FLOAT.fieldOf("i").forGetter(ConstructionEntry::integrity)
		).apply(i, ConstructionEntry::new));
	}

	private static final String SECTIONS_KEY = "sections";
	private static final String BLOCK_ENTITIES_KEY = "block_entities";
	private static final String CONSTRUCTION_KEY = "construction";

	/**
	 * Codec disque (NBT de l'entité vaisseau), block entities comprises. Pour relire une sauvegarde, préférer
	 * {@link #decode(Tag)} : ce codec renverrait un résultat partiel (sections illisibles omises) sans dire lesquelles.
	 */
	public static final Codec<ShipBlockStorage> CODEC = RecordCodecBuilder.create(i -> i.group(
		SectionEntry.CODEC.listOf().optionalFieldOf(SECTIONS_KEY, List.of()).forGetter(ShipBlockStorage::sectionEntries),
		BlockEntityEntry.CODEC.listOf().optionalFieldOf(BLOCK_ENTITIES_KEY, List.of()).forGetter(ShipBlockStorage::blockEntityEntries),
		ConstructionEntry.CODEC.listOf().optionalFieldOf(CONSTRUCTION_KEY, List.of()).forGetter(ShipBlockStorage::constructionEntries)
	).apply(i, ShipBlockStorage::fromEntries));

	/** Taille minimale d'une section sur le réseau : clé (8 octets), nombre de bits (1), palette à valeur unique (1), « peinte » (1). */
	private static final int MIN_NETWORK_SECTION_BYTES = 11;

	/**
	 * Résultat de {@link #decode(Tag)} : stockage (partiel si des problèmes ont été rencontrés) et description de
	 * chaque élément illisible.
	 */
	public record DecodeResult(ShipBlockStorage storage, List<String> problems) {
		/** Vrai si tout le NBT a été compris : réécrire {@link #storage()} ne perd rien. */
		public boolean isComplete() {
			return problems.isEmpty();
		}
	}

	@FunctionalInterface
	public interface BlockVisitor {
		void accept(int x, int y, int z, BlockState state);
	}

	@FunctionalInterface
	public interface VanillaWearVisitor {
		void accept(BlockPos pos, float wear);
	}

	private final Long2ObjectOpenHashMap<ShipSection> sections = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<CompoundTag> blockEntities = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<ConstructionState> construction = new Long2ObjectOpenHashMap<>();
	/** Usure des blocs vanilla (fraction de la résistance, ]0, 1]), creuse ; hors du codec. */
	private final Long2FloatOpenHashMap wear = new Long2FloatOpenHashMap();
	private int blockCount;
	private @Nullable BoundingBox bounds;
	private boolean boundsDirty;

	/**
	 * Journal des modifications de blocs (P8, lot A) : la coque de collision ({@code ShipHull}) se tient à jour en ne
	 * rééchantillonnant que les blocs changés, quel que soit le chemin de la modification (vaisseau, client, tests). Taille
	 * bornée : au-delà, le lecteur refait tout.
	 */
	private final ChangeJournal blockJournal = new ChangeJournal();
	/** Même journal pour les peintures. */
	private final ChangeJournal paintJournal = new ChangeJournal();

	// --- Blocs --------------------------------------------------------------------------------

	public BlockState getBlockState(int x, int y, int z) {
		ShipSection section = sections.get(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
		return section == null ? AIR : section.get(x & 15, y & 15, z & 15);
	}

	public BlockState getBlockState(BlockPos pos) {
		return getBlockState(pos.getX(), pos.getY(), pos.getZ());
	}

	/**
	 * Pose un bloc (air = retrait) et renvoie l'ancien. Les fluides ne sont pas gérés : l'appelant
	 * doit fournir un état sans fluide. Le NBT de block entity de la position est effacé si le bloc change
	 * (autre bloc) ou si le nouvel état n'a pas de block entity : un tonneau retiré puis reposé est vide. De même,
	 * l'entrée de construction est effacée si le bloc change ou si le nouvel état n'a pas de palier de construction, et l'usure
	 * vanilla et la peinture si le bloc change (air compris).
	 */
	public BlockState setBlockState(int x, int y, int z, BlockState state) {
		if (!blockEntities.isEmpty() && (!state.hasBlockEntity() || !getBlockState(x, y, z).is(state.getBlock()))) {
			blockEntities.remove(BlockPos.asLong(x, y, z));
		}
		if (!construction.isEmpty() && (!state.hasProperty(BuildStage.PROPERTY) || !getBlockState(x, y, z).is(state.getBlock()))) {
			construction.remove(BlockPos.asLong(x, y, z));
		}
		if (!wear.isEmpty() && !getBlockState(x, y, z).is(state.getBlock())) {
			wear.remove(BlockPos.asLong(x, y, z));
		}
		long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
		ShipSection section = sections.get(key);
		if (section == null) {
			if (state.isAir()) {
				return AIR;
			}
			section = new ShipSection();
			sections.put(key, section);
		}
		BlockState previous = section.set(x & 15, y & 15, z & 15, state);
		if (section.hasPaint() && !previous.is(state.getBlock())) {
			writePaint(section, x, y, z, Paint.NONE);
		}
		if (previous.isAir() != state.isAir()) {
			blockCount += state.isAir() ? -1 : 1;
			boundsDirty = true;
		}
		if (previous != state) {
			blockJournal.record(BlockPos.asLong(x, y, z));
		}
		if (section.isEmpty()) {
			sections.remove(key);
		}
		return previous;
	}

	public BlockState setBlockState(BlockPos pos, BlockState state) {
		return setBlockState(pos.getX(), pos.getY(), pos.getZ(), state);
	}

	public int blockCount() {
		return blockCount;
	}

	/**
	 * Blocs construits : {@link #blockCount} sans le voile des champs de force, qui ne compte ni dans la taille permise ni dans la réserve
	 * d'un bouclier. Un compteur par section.
	 */
	public int builtCount() {
		int count = blockCount;
		for (ShipSection section : sections.values()) {
			count -= section.veilCount();
		}
		return count;
	}

	// --- Journal des modifications ------------------------------------------------------------

	/** Nombre de modifications de blocs (changements d'état effectifs) depuis la création : version du contenu. */
	public long modificationCount() {
		return blockJournal.count();
	}

	/**
	 * Rejoue les positions modifiées depuis la version {@code since} ({@link #modificationCount()} lu plus tôt), dans l'ordre,
	 * éventuellement plusieurs fois la même. Renvoie faux, sans rien rejouer, si le journal ne remonte pas si loin (trop de
	 * modifications depuis) : le lecteur doit alors tout relire.
	 */
	public boolean replayChangesSince(long since, LongConsumer positions) {
		return blockJournal.replaySince(since, positions);
	}

	/** Nombre de modifications de peinture depuis la création. */
	public long paintModificationCount() {
		return paintJournal.count();
	}

	/** Comme {@link #replayChangesSince}, pour les peintures. */
	public boolean replayPaintsSince(long since, LongConsumer positions) {
		return paintJournal.replaySince(since, positions);
	}

	/** Version de tout ce que le client reçoit, blocs et peintures : change dès que l'un des deux change. */
	public long contentVersion() {
		return blockJournal.count() + paintJournal.count();
	}

	public boolean isEmpty() {
		return blockCount == 0;
	}

	/** Parcourt tous les blocs non vides (ordre non spécifié). */
	public void forEachBlock(BlockVisitor visitor) {
		for (Long2ObjectMap.Entry<ShipSection> entry : sections.long2ObjectEntrySet()) {
			long key = entry.getLongKey();
			ShipSection section = entry.getValue();
			int ox = SectionPos.x(key) << 4;
			int oy = SectionPos.y(key) << 4;
			int oz = SectionPos.z(key) << 4;
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						BlockState state = section.get(x, y, z);
						if (!state.isAir()) {
							visitor.accept(ox + x, oy + y, oz + z, state);
						}
					}
				}
			}
		}
	}

	/** Clés des sections non vides ({@link SectionPos#asLong(int, int, int)} en coordonnées de section locales). */
	public LongSet sectionKeys() {
		return LongSets.unmodifiable(sections.keySet());
	}

	public @Nullable ShipSection section(long key) {
		return sections.get(key);
	}

	/** Boîte englobante des blocs (bornes incluses), ou null si le vaisseau est vide. */
	public @Nullable BoundingBox bounds() {
		if (boundsDirty) {
			bounds = computeBounds();
			boundsDirty = false;
		}
		return bounds;
	}

	private @Nullable BoundingBox computeBounds() {
		if (blockCount == 0) {
			return null;
		}
		int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		forEachBlock((x, y, z, state) -> {
			b[0] = Math.min(b[0], x);
			b[1] = Math.min(b[1], y);
			b[2] = Math.min(b[2], z);
			b[3] = Math.max(b[3], x);
			b[4] = Math.max(b[4], y);
			b[5] = Math.max(b[5], z);
		});
		return new BoundingBox(b[0], b[1], b[2], b[3], b[4], b[5]);
	}

	// --- Block entities (NBT) -----------------------------------------------------------------

	public @Nullable CompoundTag getBlockEntityData(BlockPos pos) {
		return blockEntities.get(pos.asLong());
	}

	/** Enregistre une copie du NBT ; {@code null} retire l'entrée. */
	public void setBlockEntityData(BlockPos pos, @Nullable CompoundTag data) {
		if (data == null) {
			blockEntities.remove(pos.asLong());
		} else {
			blockEntities.put(pos.asLong(), data.copy());
		}
	}

	public int blockEntityCount() {
		return blockEntities.size();
	}

	/** Parcourt les NBT de block entities (position locale, NBT non copié : ne pas le modifier). */
	public void forEachBlockEntity(java.util.function.BiConsumer<BlockPos, CompoundTag> consumer) {
		for (Long2ObjectMap.Entry<CompoundTag> entry : blockEntities.long2ObjectEntrySet()) {
			consumer.accept(BlockPos.of(entry.getLongKey()), entry.getValue());
		}
	}

	// --- Construction (P4) ----------------------------------------------------------------------

	/** Entrée de construction du bloc local (incomplet ou endommagé), ou null. */
	public @Nullable ConstructionState getConstructionState(BlockPos pos) {
		return construction.get(pos.asLong());
	}

	/** Écrit ({@code null} : retire) l'entrée de construction d'un bloc local. */
	public void setConstructionState(BlockPos pos, @Nullable ConstructionState state) {
		if (state == null) {
			construction.remove(pos.asLong());
		} else {
			construction.put(pos.asLong(), state);
		}
	}

	public int constructionCount() {
		return construction.size();
	}

	/** Parcourt les entrées de construction (position locale, entrée). */
	public void forEachConstructionState(BiConsumer<BlockPos, ConstructionState> consumer) {
		for (Long2ObjectMap.Entry<ConstructionState> entry : construction.long2ObjectEntrySet()) {
			consumer.accept(BlockPos.of(entry.getLongKey()), entry.getValue());
		}
	}

	// --- Usure des blocs vanilla ------------------------------------------------------------------

	/** Usure du bloc local (fraction de sa résistance, 0 s'il n'est pas usé). */
	public float getVanillaWear(BlockPos pos) {
		return wear.isEmpty() ? 0.0F : wear.get(pos.asLong());
	}

	/**
	 * Écrit l'usure {@code fraction} du bloc local (≤ 0 ou NaN : retirée ; au-delà de 1 : 1). Ignorée, et l'entrée retirée, sur l'air
	 * ou un bloc constructible (son intégrité est l'entrée de construction). Renvoie vrai si une usure est gardée.
	 */
	public boolean setVanillaWear(BlockPos pos, float fraction) {
		long key = pos.asLong();
		if (!(fraction > 0.0F)) {
			wear.remove(key);
			return false;
		}
		BlockState state = getBlockState(pos);
		if (state.isAir() || BuildStage.isConstructible(state)) {
			wear.remove(key);
			return false;
		}
		wear.put(key, Math.min(fraction, 1.0F));
		return true;
	}

	public int vanillaWearCount() {
		return wear.size();
	}

	/** Parcourt les usures (position locale, fraction). */
	public void forEachVanillaWear(VanillaWearVisitor visitor) {
		for (Long2FloatMap.Entry entry : wear.long2FloatEntrySet()) {
			visitor.accept(BlockPos.of(entry.getLongKey()), entry.getFloatValue());
		}
	}

	// --- Peinture ---------------------------------------------------------------------------------

	/** Peinture du bloc local ({@link Paint#NONE} s'il n'est pas peint). */
	public int getPaint(int x, int y, int z) {
		ShipSection section = sections.get(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
		return section == null ? Paint.NONE : section.getPaint(x & 15, y & 15, z & 15);
	}

	public int getPaint(BlockPos pos) {
		return getPaint(pos.getX(), pos.getY(), pos.getZ());
	}

	/**
	 * Peint le bloc local ({@link Paint#NONE} : retire la peinture). La valeur est ramenée à ce que le bloc accepte
	 * ({@link Paintable#fit}). Renvoie vrai si sa peinture a changé.
	 */
	public boolean setPaint(int x, int y, int z, int paint) {
		ShipSection section = sections.get(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
		if (section == null || !Paint.isPainted(paint) && !section.hasPaint()) {
			return false;
		}
		return writePaint(section, x, y, z, Paint.isPainted(paint) ? Paintable.fit(section.get(x & 15, y & 15, z & 15), paint) : Paint.NONE);
	}

	public boolean setPaint(BlockPos pos, int paint) {
		return setPaint(pos.getX(), pos.getY(), pos.getZ(), paint);
	}

	private boolean writePaint(ShipSection section, int x, int y, int z, int paint) {
		if (section.setPaint(x & 15, y & 15, z & 15, paint) == paint) {
			return false;
		}
		paintJournal.record(BlockPos.asLong(x, y, z));
		return true;
	}

	/** Un bloc au moins est-il peint ? */
	public boolean hasPaint() {
		for (ShipSection section : sections.values()) {
			if (section.hasPaint()) {
				return true;
			}
		}
		return false;
	}

	/** Peintures par section, pour la sauvegarde ({@link PaintSections#CODEC}) ; à ne pas modifier. */
	public Long2ObjectMap<PaintSection> paintSections() {
		Long2ObjectOpenHashMap<PaintSection> painted = new Long2ObjectOpenHashMap<>();
		for (Long2ObjectMap.Entry<ShipSection> entry : sections.long2ObjectEntrySet()) {
			PaintSection paint = entry.getValue().paint();
			if (paint != null) {
				painted.put(entry.getLongKey(), paint);
			}
		}
		return painted;
	}

	/** Peint les blocs présents d'après des peintures sauvegardées ; celles qui visent une case sans bloc à peindre sont ignorées. */
	public void applyPaint(Long2ObjectMap<PaintSection> painted) {
		for (Long2ObjectMap.Entry<PaintSection> entry : painted.long2ObjectEntrySet()) {
			long key = entry.getLongKey();
			ShipSection section = sections.get(key);
			if (section == null) {
				continue;
			}
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						section.setPaint(x, y, z, Paintable.fit(section.get(x, y, z), entry.getValue().get(x, y, z)));
					}
				}
			}
		}
		paintJournal.invalidate();
	}

	// --- Sérialisation ------------------------------------------------------------------------

	private List<SectionEntry> sectionEntries() {
		List<SectionEntry> entries = new ArrayList<>(sections.size());
		for (Long2ObjectMap.Entry<ShipSection> entry : sections.long2ObjectEntrySet()) {
			long key = entry.getLongKey();
			entries.add(new SectionEntry(new BlockPos(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)), entry.getValue().states()));
		}
		return entries;
	}

	private List<BlockEntityEntry> blockEntityEntries() {
		List<BlockEntityEntry> entries = new ArrayList<>(blockEntities.size());
		forEachBlockEntity((pos, data) -> entries.add(new BlockEntityEntry(pos, data)));
		return entries;
	}

	private List<ConstructionEntry> constructionEntries() {
		List<ConstructionEntry> entries = new ArrayList<>(construction.size());
		forEachConstructionState((pos, state) -> entries.add(new ConstructionEntry(pos, state.mounted(), state.integrity())));
		return entries;
	}

	private static ShipBlockStorage fromEntries(List<SectionEntry> sectionEntries, List<BlockEntityEntry> blockEntityEntries,
			List<ConstructionEntry> constructionEntries) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (SectionEntry entry : sectionEntries) {
			storage.putSection(SectionPos.asLong(entry.pos().getX(), entry.pos().getY(), entry.pos().getZ()), new ShipSection(entry.states()));
		}
		for (BlockEntityEntry entry : blockEntityEntries) {
			storage.blockEntities.put(entry.pos().asLong(), entry.data());
		}
		for (ConstructionEntry entry : constructionEntries) {
			storage.construction.put(entry.pos().asLong(), new ConstructionState(entry.mounted(), entry.integrity()));
		}
		storage.upgradeLegacyBlockEntities();
		return storage;
	}

	/**
	 * NBT brut d'avant une conversion de format (repère du capteur, FACING_ROLL_DESIGN) mis à niveau au décodage, avec l'état où il a
	 * été sauvegardé ({@link LegacyBlockEntityData}) : relu plus tard avec un état tourné (désassemblage, fusion), il serait mal converti.
	 */
	private void upgradeLegacyBlockEntities() {
		Long2ObjectOpenHashMap<CompoundTag> upgraded = new Long2ObjectOpenHashMap<>();
		for (Long2ObjectMap.Entry<CompoundTag> entry : blockEntities.long2ObjectEntrySet()) {
			CompoundTag data = LegacyBlockEntityData.upgrade(getBlockState(BlockPos.of(entry.getLongKey())), entry.getValue());
			if (data != entry.getValue()) {
				upgraded.put(entry.getLongKey(), data);
			}
		}
		blockEntities.putAll(upgraded);
	}

	/**
	 * Décodage tolérant du NBT disque ({@link #CODEC}) : chaque section et chaque block entity est décodée
	 * séparément. Tout ce qui ne peut pas l'être (bloc inconnu, donnée corrompue, champ inattendu, doublon) est
	 * décrit dans {@link DecodeResult#problems()} et absent du stockage renvoyé.
	 */
	public static DecodeResult decode(Tag tag) {
		ShipBlockStorage storage = new ShipBlockStorage();
		List<String> problems = new ArrayList<>();
		if (!(tag instanceof CompoundTag compound)) {
			problems.add("données de blocs de type inattendu (" + tag.getType().getName() + ")");
			return new DecodeResult(storage, problems);
		}
		for (String key : compound.keySet()) {
			if (!key.equals(SECTIONS_KEY) && !key.equals(BLOCK_ENTITIES_KEY) && !key.equals(CONSTRUCTION_KEY)) {
				problems.add("champ inconnu « " + key + " »");
			}
		}
		decodeEntries(compound, SECTIONS_KEY, SectionEntry.CODEC, problems::add, (index, entry) -> {
			long key = SectionPos.asLong(entry.pos().getX(), entry.pos().getY(), entry.pos().getZ());
			if (storage.sections.containsKey(key)) {
				problems.add("section " + entry.pos().toShortString() + " en double (élément " + index + ")");
			} else {
				storage.putSection(key, new ShipSection(entry.states()));
			}
		});
		decodeEntries(compound, BLOCK_ENTITIES_KEY, BlockEntityEntry.CODEC, problems::add, (index, entry) -> {
			if (storage.blockEntities.putIfAbsent(entry.pos().asLong(), entry.data()) != null) {
				problems.add("block entity en double en " + entry.pos().toShortString() + " (élément " + index + ")");
			}
		});
		decodeEntries(compound, CONSTRUCTION_KEY, ConstructionEntry.CODEC, problems::add, (index, entry) -> {
			if (storage.construction.putIfAbsent(entry.pos().asLong(), new ConstructionState(entry.mounted(), entry.integrity())) != null) {
				problems.add("entrée de construction en double en " + entry.pos().toShortString() + " (élément " + index + ")");
			}
		});
		storage.upgradeLegacyBlockEntities();
		return new DecodeResult(storage, problems);
	}

	private static <E> void decodeEntries(CompoundTag compound, String name, Codec<E> codec, Consumer<String> problems,
			BiConsumer<Integer, E> consumer) {
		Tag value = compound.get(name);
		if (value == null) {
			return;
		}
		if (!(value instanceof ListTag list)) {
			problems.accept("« " + name + " » n'est pas une liste (" + value.getType().getName() + ")");
			return;
		}
		for (int index = 0; index < list.size(); index++) {
			Tag element = list.get(index);
			DataResult<E> result = codec.parse(NbtOps.INSTANCE, element);
			if (result.result().isPresent()) {
				consumer.accept(index, result.result().get());
			} else {
				String message = result.error().map(DataResult.Error::message).orElse("erreur inconnue");
				problems.accept(name + "[" + index + "]" + describePosition(element) + " illisible : " + message);
			}
		}
	}

	/** Position déclarée par un élément illisible ({@code pos}), si elle-même est lisible : aide au diagnostic. */
	private static String describePosition(Tag element) {
		if (element instanceof CompoundTag compound && compound.get("pos") != null) {
			return BlockPos.CODEC.parse(NbtOps.INSTANCE, compound.get("pos")).result().map(p -> " (pos " + p.toShortString() + ")").orElse("");
		}
		return "";
	}

	private void putSection(long key, ShipSection section) {
		if (section.isEmpty()) {
			return;
		}
		ShipSection previous = sections.put(key, section);
		if (previous != null) {
			blockCount -= previous.nonAirCount();
		}
		blockCount += section.nonAirCount();
		boundsDirty = true;
		// Section entière remplacée (lecture) : hors journal, les lecteurs refont tout.
		blockJournal.invalidate();
	}

	/** Réseau : blocs et peintures (le client ne reçoit jamais le NBT des block entities, règle R4). */
	public void writeBlocks(FriendlyByteBuf buf) {
		buf.writeVarInt(sections.size());
		for (Long2ObjectMap.Entry<ShipSection> entry : sections.long2ObjectEntrySet()) {
			buf.writeLong(entry.getLongKey());
			entry.getValue().write(buf);
		}
	}

	/**
	 * Taille exacte de {@link #writeBlocks} en octets, calculée sans rien encoder ({@link PalettedContainer#getSerializedSize}) : un
	 * contenu trop gros pour le réseau est écarté avant d'être encodé ({@code ShipContentsSync}).
	 */
	public long networkSize() {
		long size = VarInt.getByteSize(sections.size());
		for (ShipSection section : sections.values()) {
			size += Long.BYTES + section.networkSize();
		}
		return size;
	}

	/** Lit des blocs écrits par {@link #writeBlocks}, sans autre borne de sections que la taille du tampon (vaisseaux). */
	public static ShipBlockStorage readBlocks(FriendlyByteBuf buf) {
		return readBlocks(buf, Integer.MAX_VALUE);
	}

	/**
	 * Comme {@link #readBlocks(FriendlyByteBuf)}, au plus {@code maxSections} sections : refusé avant d'allouer la moindre section
	 * (plans : {@code BlueprintData#HARD_MAX_SECTIONS}).
	 */
	public static ShipBlockStorage readBlocks(FriendlyByteBuf buf, int maxSections) {
		ShipBlockStorage storage = new ShipBlockStorage();
		int count = buf.readVarInt();
		if (count < 0 || count > maxSections || count > buf.readableBytes() / MIN_NETWORK_SECTION_BYTES) {
			throw new DecoderException("Nombre de sections de vaisseau invalide : " + count);
		}
		for (int i = 0; i < count; i++) {
			long key = buf.readLong();
			storage.putSection(key, ShipSection.read(buf));
		}
		return storage;
	}
}
