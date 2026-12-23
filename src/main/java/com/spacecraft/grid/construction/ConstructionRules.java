package com.spacecraft.grid.construction;

import com.spacecraft.core.definition.ConstructionDefinition;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import org.jspecify.annotations.Nullable;

/**
 * Règles pures de la construction (P4_DESIGN §2.3), sans accès au monde : toute transition d'un bloc constructible passe
 * par ici (règle A1). Conservation en unités entières (I4) : {@code pris − rendus − détruits − récupérés = montées}.
 *
 * <ul>
 *   <li>Souder : l'intégrité monte jusqu'au seuil de l'unité payée, puis l'unité suivante est prélevée (progression 0).</li>
 *   <li>Meuler : l'intégrité descend jusqu'au seuil précédent, puis l'unité est démontée et rendue entière ; la progression
 *       partielle d'une unité est perdue (règle SE, A3). Inventaire plein : arrêt, rien n'est retiré (A7).</li>
 *   <li>Endommager : les unités au-dessus de la nouvelle intégrité sont détruites ; à 0, le bloc est détruit et rend une
 *       récupération tirée des premières unités de la liste (A4).</li>
 * </ul>
 */
public final class ConstructionRules {
	/** Tolérance sur les intégrités (flottants) ; une valeur à moins de ceci d'un seuil y est recalée. */
	public static final float EPSILON = 1.0e-4F;

	public enum WeldOutcome {
		/** De la soudure a été appliquée (ou rien à faire ce tick). */
		PROGRESS,
		/** Il manque l'unité suivante dans l'inventaire. */
		MISSING,
		/** Le bloc est complet. */
		COMPLETE
	}

	/** @param taken unités prélevées ce tick */
	public record WeldResult(ConstructionState state, WeldOutcome outcome, @Nullable Item missing, int taken) {
	}

	public enum GrindOutcome {
		PROGRESS,
		/** L'unité à démonter ne trouve pas de place : le meulage s'arrête. */
		INVENTORY_FULL,
		/** La dernière unité est démontée : le bloc doit être retiré. */
		REMOVED
	}

	/** @param state nouvel état, null si le bloc est retiré ; {@code released} : unités démontées (réservées dans la source) */
	public record GrindResult(@Nullable ConstructionState state, GrindOutcome outcome, List<Item> released) {
	}

	/**
	 * @param state          nouvel état, null si le bloc est détruit
	 * @param destroyedUnits unités perdues (détruites par le choc, ou non récupérées à la destruction)
	 * @param salvage        unités récupérées à la destruction (premières unités de la liste)
	 */
	public record DamageResult(@Nullable ConstructionState state, int destroyedUnits, List<Item> salvage) {
		public boolean destroyed() {
			return state == null;
		}
	}

	private ConstructionRules() {
	}

	/** État d'un bloc complet et intact (aucune entrée stockée). */
	public static ConstructionState full(ConstructionDefinition def) {
		return new ConstructionState(def.unitCount(), def.maxIntegrity());
	}

	/** Squelette tout juste posé : la première unité est payée (prélevée par l'appelant), 1 point d'intégrité. */
	public static ConstructionState frame(ConstructionDefinition def) {
		return new ConstructionState(1, Math.min(def.weight(0), 1.0F));
	}

	public static boolean isComplete(ConstructionDefinition def, ConstructionState state) {
		return state.mounted() >= def.unitCount() && state.integrity() >= def.maxIntegrity() - EPSILON;
	}

	/**
	 * Invariant I3 : fonctionnel au-delà du seuil critique, ou endommagé avec toutes ses unités en place (palier
	 * {@link BuildStage#DAMAGED} : un choc qui n'a détruit aucun composant ne coupe pas la fonction). Pour un bloc avec block
	 * entity, le second cas est inclus dans le premier (unité critique avant la dernière) ; pour un bloc sans block entity
	 * (unité critique = la dernière), c'est la règle « complet ou endommagé » lisible dans l'état de bloc.
	 */
	public static boolean isFunctional(ConstructionDefinition def, ConstructionState state, BuildStage stage) {
		return stage == BuildStage.COMPLETE || stage == BuildStage.DAMAGED || state.integrity() >= def.criticalIntegrity() - EPSILON;
	}

	/** Vrai si l'état respecte l'invariant I1. */
	public static boolean isValid(ConstructionDefinition def, ConstructionState state) {
		int m = state.mounted();
		float integrity = state.integrity();
		return m >= 1 && m <= def.unitCount() && Float.isFinite(integrity)
			&& integrity >= def.cumulative(m - 1) - EPSILON && integrity <= def.cumulative(m) + EPSILON;
	}

	/**
	 * Ramène une entrée relue (liste modifiée entre deux versions, NBT édité) dans l'invariant I1 : unités bornées à
	 * {@code [1, N]}, intégrité à {@code [c[m−1], c[m]]}. Ne crée jamais plus d'unités que n'en annonçait l'entrée.
	 */
	public static ConstructionState sanitize(ConstructionDefinition def, ConstructionState state) {
		int m = Math.clamp(state.mounted(), 1, def.unitCount());
		float low = def.cumulative(m - 1);
		float high = def.cumulative(m);
		float integrity = state.integrity();
		if (!Float.isFinite(integrity)) {
			integrity = low;
		}
		return new ConstructionState(m, Math.clamp(integrity, low, high));
	}

	/**
	 * Soude {@code amount} points : répare ou avance l'unité payée sans rien consommer, puis prélève l'unité suivante
	 * dans {@code source} ; s'arrête sur un composant manquant ou quand le bloc est complet.
	 */
	public static WeldResult weld(ConstructionDefinition def, ConstructionState state, float amount, ComponentSource source) {
		int m = state.mounted();
		float integrity = state.integrity();
		float remaining = amount;
		int taken = 0;
		Item missing = null;
		while (remaining > 0.0F) {
			float ceiling = def.cumulative(m);
			if (integrity < ceiling - EPSILON) {
				float step = Math.min(remaining, ceiling - integrity);
				integrity += step;
				remaining -= step;
				if (ceiling - integrity < EPSILON) {
					integrity = ceiling;
				}
			} else if (m < def.unitCount()) {
				integrity = ceiling;
				if (source.tryTake(def.unit(m))) {
					m++;
					taken++;
				} else {
					missing = def.unit(m);
					break;
				}
			} else {
				break;
			}
		}
		ConstructionState result = new ConstructionState(m, integrity);
		if (isComplete(def, result)) {
			return new WeldResult(full(def), WeldOutcome.COMPLETE, null, taken);
		}
		return new WeldResult(result, missing != null ? WeldOutcome.MISSING : WeldOutcome.PROGRESS, missing, taken);
	}

	/**
	 * Meule {@code amount} points : l'intégrité descend jusqu'au seuil de l'unité précédente, puis l'unité est démontée et
	 * réservée dans {@code source} (donnée par l'appelant après l'écriture de l'état). Inventaire plein : arrêt avant tout
	 * démontage. La dernière unité démontée retire le bloc.
	 */
	public static GrindResult grind(ConstructionDefinition def, ConstructionState state, float amount, ComponentSource source) {
		int m = state.mounted();
		float integrity = state.integrity();
		float remaining = amount;
		List<Item> released = new ArrayList<>();
		GrindOutcome outcome = GrindOutcome.PROGRESS;
		while (remaining > 0.0F) {
			float floor = def.cumulative(m - 1);
			if (integrity > floor + EPSILON) {
				float step = Math.min(remaining, integrity - floor);
				integrity -= step;
				remaining -= step;
				if (integrity - floor < EPSILON) {
					integrity = floor;
				}
			} else {
				Item unit = def.unit(m - 1);
				if (!source.canAccept(unit)) {
					integrity = floor;
					outcome = GrindOutcome.INVENTORY_FULL;
					break;
				}
				m--;
				source.reserve(unit);
				released.add(unit);
				integrity = floor;
				if (m == 0) {
					outcome = GrindOutcome.REMOVED;
					break;
				}
			}
		}
		if (outcome == GrindOutcome.REMOVED) {
			return new GrindResult(null, outcome, released);
		}
		return new GrindResult(new ConstructionState(m, integrity), outcome, released);
	}

	/**
	 * {@code points} détruisent-ils le bloc d'état {@code state} ? Même comparaison que {@link #damage} (intégrité restante au plus
	 * {@link #EPSILON}) : c'est elle que doit suivre quiconque prévoit la destruction (armement d'un volatil, coût prévu d'une cible).
	 */
	public static boolean destroys(ConstructionState state, float points) {
		return points > 0.0F && state.integrity() - points <= EPSILON;
	}

	/**
	 * Retire {@code points} d'intégrité. Les unités au-dessus de la nouvelle intégrité sont détruites ; à 0, le bloc est
	 * détruit et rend {@code arrondiStochastique(salvageRatio × montées)} unités prises au début de la liste.
	 */
	public static DamageResult damage(ConstructionDefinition def, ConstructionState state, float points, double salvageRatio, RandomSource random) {
		if (!(points > 0.0F)) {
			return new DamageResult(state, 0, List.of());
		}
		float integrity = state.integrity() - points;
		int mounted = state.mounted();
		if (destroys(state, points)) {
			int salvage = Math.min(mounted, stochasticRound(salvageRatio * mounted, random));
			List<Item> recovered = new ArrayList<>(salvage);
			for (int i = 0; i < salvage; i++) {
				recovered.add(def.unit(i));
			}
			return new DamageResult(null, mounted - salvage, recovered);
		}
		int kept = 1;
		while (kept < mounted && def.cumulative(kept) < integrity - EPSILON) {
			kept++;
		}
		return new DamageResult(new ConstructionState(kept, integrity), mounted - kept, List.of());
	}

	/**
	 * Palier affiché : complet à 100 %, squelette sous {@link ConstructionSettings#frameRatio} de l'intégrité maximale, sinon
	 * endommagé si le bloc l'était déjà ou vient d'être abîmé <b>et</b> a toutes ses unités, partiel autrement (unités
	 * manquantes : en construction, meulé, ou composants détruits par un choc).
	 */
	public static BuildStage stage(ConstructionDefinition def, ConstructionState state, boolean damaged) {
		if (isComplete(def, state)) {
			return BuildStage.COMPLETE;
		}
		if (state.integrity() / def.maxIntegrity() < ConstructionSettings.frameRatio) {
			return BuildStage.FRAME;
		}
		return damaged && state.mounted() == def.unitCount() ? BuildStage.DAMAGED : BuildStage.PARTIAL;
	}

	/** Partie entière, plus 1 avec une probabilité égale à la partie fractionnaire (espérance exacte). */
	public static int stochasticRound(double value, RandomSource random) {
		if (!(value > 0.0)) {
			return 0;
		}
		double floor = Math.floor(value);
		return (int) floor + (random.nextDouble() < value - floor ? 1 : 0);
	}
}
