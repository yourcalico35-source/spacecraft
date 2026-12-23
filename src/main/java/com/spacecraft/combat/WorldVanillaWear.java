package com.spacecraft.combat;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Usure des blocs vanilla d'un chunk du monde (valeur de l'attachement {@code spacecraft:vanilla_wear}), indexée par
 * {@code BlockPos#asLong} : fraction de la résistance ({@link VanillaWear}) et tick du dernier coup. La réparation n'est jamais
 * appliquée en place : la fraction effective est calculée à la lecture ({@link VanillaWear#effective}), il n'y a aucune boucle de
 * réparation. <b>Mutable</b> : on la modifie en place, puis on marque le chunk modifié ({@link WorldVanillaWearStore}).
 *
 * <p>NBT : liste de {@code {p, f, t}}, décodée élément par élément : un élément illisible (champ manquant, fraction non finie ou
 * nulle) est ignoré, une fraction au-delà de 1 est ramenée à 1, le reste est conservé ; au-delà de
 * {@link WeaponSettings#maxWornBlocksPerChunk} entrées, seules les plus usées sont gardées. Un seul message par chunk résume ce qui a
 * été écarté (revue du chantier vanilla-armor, M4 : un NBT corrompu ne doit ni inonder le journal ni dépasser le plafond). Au
 * chargement, {@link #sanitize} retire ensuite les entrées hors du chunk et ramène au présent un dernier coup daté du futur.
 */
public final class WorldVanillaWear {
	/** Usure d'un bloc : fraction (0, 1] au dernier coup, tick de ce coup. */
	public record Entry(float fraction, long lastHit) {
	}

	private record Element(long pos, float fraction, long lastHit) {
		static final Codec<Element> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.LONG.fieldOf("p").forGetter(Element::pos),
			Codec.FLOAT.fieldOf("f").forGetter(Element::fraction),
			Codec.LONG.fieldOf("t").forGetter(Element::lastHit)
		).apply(i, Element::new));
	}

	public static final Codec<WorldVanillaWear> CODEC = Codec.of(
		Element.CODEC.listOf().comap(WorldVanillaWear::elements),
		Codec.PASSTHROUGH.listOf().map(WorldVanillaWear::fromElements));

	private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>();

	public @Nullable Entry get(long pos) {
		return entries.get(pos);
	}

	/** Fraction effective du bloc {@code pos} au tick {@code now} (0 s'il n'est pas usé). */
	public float effective(long pos, long now, long delayTicks, long recoveryTicks) {
		Entry entry = entries.get(pos);
		return entry == null ? 0.0F : VanillaWear.effective(entry.fraction(), entry.lastHit(), now, delayTicks, recoveryTicks);
	}

	/**
	 * Écrit l'usure {@code fraction} du bloc {@code pos} (≤ 0 ou NaN : retirée), dernier coup au tick {@code lastHit}. Une nouvelle
	 * entrée dans une carte pleine ({@code cap} entrées) fait d'abord retirer les entrées réparées au tick {@code now}, puis, s'il le
	 * faut, les moins usées : un huitième du plafond d'un coup (au moins une), pour qu'un tir sur du terrain neuf ne parcoure pas toute
	 * la carte à chaque bloc touché. Renvoie vrai si la carte a changé.
	 */
	public boolean put(long pos, float fraction, long lastHit, long now, long delayTicks, long recoveryTicks, int cap) {
		if (!(fraction > 0.0F)) {
			return entries.remove(pos) != null;
		}
		Entry entry = new Entry(Math.min(fraction, 1.0F), lastHit);
		// Une seule recherche dans la table pour un bloc déjà gardé, le cas courant (revue du chantier, M8).
		Entry previous = entries.put(pos, entry);
		if (previous != null) {
			return !entry.equals(previous);
		}
		int limit = Math.max(1, cap);
		if (entries.size() > limit) {
			// Nouvelle entrée dans une carte pleine : mise de côté pendant la place faite, pour ne jamais être elle-même retirée.
			entries.remove(pos);
			prune(now, delayTicks, recoveryTicks);
			if (entries.size() >= limit) {
				evictLeastWorn(entries.size() - limit + Math.max(1, limit / 8),
					worn -> VanillaWear.effective(worn.fraction(), worn.lastHit(), now, delayTicks, recoveryTicks));
			}
			entries.put(pos, entry);
		}
		return true;
	}

	/** Retire l'entrée du bloc {@code pos} ; vrai si elle existait. */
	public boolean remove(long pos) {
		return entries.remove(pos) != null;
	}

	/** Retire les entrées entièrement réparées au tick {@code now} ; vrai si la carte a changé. */
	public boolean prune(long now, long delayTicks, long recoveryTicks) {
		boolean changed = false;
		for (ObjectIterator<Long2ObjectMap.Entry<Entry>> it = entries.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
			Entry entry = it.next().getValue();
			if (VanillaWear.effective(entry.fraction(), entry.lastHit(), now, delayTicks, recoveryTicks) <= 0.0F) {
				it.remove();
				changed = true;
			}
		}
		return changed;
	}

	/**
	 * Chunk {@code (chunkX, chunkZ)} chargé ou déchargé au tick {@code now} : retire les entrées dont la position n'est pas dans ce
	 * chunk (NBT copié ou modifié) et ramène à {@code now} un dernier coup daté du futur (horloge du monde reculée, NBT modifié : sans
	 * cela, le bloc ne se réparerait jamais). Vrai si la carte a changé.
	 */
	public boolean sanitize(int chunkX, int chunkZ, long now) {
		boolean changed = false;
		for (ObjectIterator<Long2ObjectMap.Entry<Entry>> it = entries.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
			Long2ObjectMap.Entry<Entry> element = it.next();
			long pos = element.getLongKey();
			if (BlockPos.getX(pos) >> 4 != chunkX || BlockPos.getZ(pos) >> 4 != chunkZ) {
				it.remove();
				changed = true;
			} else if (element.getValue().lastHit() > now) {
				element.setValue(new Entry(element.getValue().fraction(), now));
				changed = true;
			}
		}
		return changed;
	}

	/** Usure d'une entrée, pour choisir les moins usées. */
	@FunctionalInterface
	private interface WearOf {
		float of(Entry entry);
	}

	/**
	 * Retire les {@code count} entrées les moins usées selon {@code wearOf} (un parcours et un tri de la carte : seulement quand elle
	 * est pleine) ; à usure égale, l'ordre de la table décide.
	 */
	private void evictLeastWorn(int count, WearOf wearOf) {
		int size = entries.size();
		if (count <= 0) {
			return;
		}
		if (count >= size) {
			entries.clear();
			return;
		}
		long[] keys = new long[size];
		float[] fractions = new float[size];
		int index = 0;
		for (ObjectIterator<Long2ObjectMap.Entry<Entry>> it = entries.long2ObjectEntrySet().fastIterator(); it.hasNext(); index++) {
			Long2ObjectMap.Entry<Entry> element = it.next();
			Entry entry = element.getValue();
			keys[index] = element.getLongKey();
			fractions[index] = wearOf.of(entry);
		}
		float[] sorted = fractions.clone();
		Arrays.sort(sorted);
		float threshold = sorted[count - 1];
		int equal = 0;
		for (int i = 0; i < count; i++) {
			equal += sorted[i] == threshold ? 1 : 0;
		}
		for (int i = 0; i < size; i++) {
			if (fractions[i] < threshold) {
				entries.remove(keys[i]);
			} else if (fractions[i] == threshold && equal > 0) {
				entries.remove(keys[i]);
				equal--;
			}
		}
	}

	public boolean isEmpty() {
		return entries.isEmpty();
	}

	public int size() {
		return entries.size();
	}

	/** Copie des entrées (tests, commandes). */
	public Long2ObjectMap<Entry> snapshot() {
		return new Long2ObjectOpenHashMap<>(entries);
	}

	private List<Element> elements() {
		List<Element> elements = new ArrayList<>(entries.size());
		for (Long2ObjectMap.Entry<Entry> entry : entries.long2ObjectEntrySet()) {
			elements.add(new Element(entry.getLongKey(), entry.getValue().fraction(), entry.getValue().lastHit()));
		}
		return elements;
	}

	private static WorldVanillaWear fromElements(List<Dynamic<?>> elements) {
		WorldVanillaWear result = new WorldVanillaWear();
		int unreadable = 0;
		int invalid = 0;
		@Nullable String first = null;
		for (int index = 0; index < elements.size(); index++) {
			DataResult<Element> parsed = Element.CODEC.parse(elements.get(index));
			if (parsed.result().isEmpty()) {
				unreadable++;
				if (first == null) {
					first = "élément " + index + " : " + parsed.error().map(DataResult.Error::message).orElse("?");
				}
				continue;
			}
			Element element = parsed.result().get();
			if (!(element.fraction() > 0.0F) || Float.isInfinite(element.fraction())) {
				invalid++;
				if (first == null) {
					first = "élément " + index + " : fraction " + element.fraction();
				}
				continue;
			}
			result.entries.put(element.pos(), new Entry(Math.min(element.fraction(), 1.0F), element.lastHit()));
		}
		int cap = Math.max(1, WeaponSettings.maxWornBlocksPerChunk);
		int excess = result.entries.size() - cap;
		if (excess > 0) {
			// Sans horloge au décodage : usure enregistrée, réparation non comptée.
			result.evictLeastWorn(excess, Entry::fraction);
		}
		if (unreadable > 0 || invalid > 0 || excess > 0) {
			SpaceCraft.LOGGER.warn("Usure de blocs vanilla d'un chunk : {} élément(s) illisible(s) et {} invalide(s) ignoré(s), "
				+ "{} entrée(s) au-delà du plafond de {} retirée(s) (les moins usées){}", unreadable, invalid, Math.max(0, excess), cap,
				first == null ? "" : " ; premier écarté, " + first);
		}
		return result;
	}
}
