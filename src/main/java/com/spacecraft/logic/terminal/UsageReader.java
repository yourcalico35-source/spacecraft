package com.spacecraft.logic.terminal;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.grid.power.PowerReading;
import com.spacecraft.grid.power.PowerStorage;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.network.payload.TerminalUsagePayload;
import com.spacecraft.ship.grid.ShipSuitSupport;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Lit l'énergie d'une construction pour un terminal de grille ({@link TerminalUsage}, 2026-12-22), en deux temps : {@link #request}
 * demande un relevé aux réseaux des membres, la résolution du tick suivant le fait, {@link #read} le lit au tick d'après
 * ({@link PowerReading}). Rien n'est donc noté tant qu'aucun terminal n'est ouvert.
 *
 * <p>Seuls comptent les blocs que le joueur peut commander, comme dans la liste ({@link TargetRights}) : tous les totaux sont des
 * sommes sur ces blocs. Jamais un total de {@code PowerReport} : il compte les blocs d'autrui, et ceux de toutes les grilles
 * reliées. Parcours des nœuds électriques des membres seulement, pas de tous leurs blocs. Thread du serveur.
 */
public final class UsageReader {
	private static final double WATTS_PER_MEGAWATT = 1.0e6;

	/** Consommation d'un type de bloc sur un membre, en cours de somme. */
	private static final class Tally {
		private int count;
		private int active;
		private long nowW;
		private long maxW;
	}

	private final @Nullable TargetRights rights;
	private final LongPredicate listed;
	private final int checkBudget;
	/** Questions déjà posées aux protections par ces droits (celles de la liste) : le budget compte les nouvelles. */
	private final int checksBefore;
	private final long now;
	private final List<TerminalUsage.MemberPower> members = new ArrayList<>();
	private final List<TerminalUsage.TypeUsage> types = new ArrayList<>();
	private final List<TerminalUsage.BlockUsage> blocks = new ArrayList<>();
	private boolean partial;

	private UsageReader(@Nullable TargetRights rights, LongPredicate listed, int checkBudget, long now) {
		this.rights = rights;
		this.listed = listed;
		this.checkBudget = checkBudget;
		this.checksBefore = rights == null ? 0 : rights.claimChecks();
		this.now = now;
	}

	/** Demande un relevé à chaque réseau de la construction, et l'ajoute à {@code asked} (un réseau vide n'a rien à relever). */
	public static void request(Construct construct, List<PowerNetwork> asked) {
		for (Construct.Member member : construct.members()) {
			PowerNetwork network = member.grid().power();
			if (!network.isEmpty()) {
				network.requestReading();
				asked.add(network);
			}
		}
	}

	/**
	 * Un membre a-t-il un réseau actif sans relevé à lire (premier passage, réseau reconstruit depuis la demande) ? Le lire maintenant
	 * afficherait 0 à tort. Un réseau de {@code asked} dont la demande attend toujours n'a pas été résolu depuis (grille figée, vaisseau
	 * qui ne tique pas) : lui ne tire vraiment rien, et n'est pas attendu.
	 */
	public static boolean waiting(Construct construct, List<PowerNetwork> asked, long now) {
		for (Construct.Member member : construct.members()) {
			PowerNetwork network = member.grid().power();
			if (network.isEmpty() || network.reading(now) != null) {
				continue;
			}
			// Identité : PowerNetwork ne redéfinit pas equals.
			if (!network.readingRequested() || !asked.contains(network)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Énergie de la construction au tick de jeu {@code now}.
	 *
	 * @param rights      droits du spectateur (ceux de la liste : leurs réponses gardées ne coûtent rien) ; null : tous les blocs (tests)
	 * @param listed      identifiants des blocs de la liste, seuls détaillés un par un ; les types comptent aussi les autres
	 * @param checkBudget questions nouvelles aux protections du monde, au plus ({@code LogicSettings#terminalPowerChecks})
	 */
	public static TerminalUsage read(Construct construct, @Nullable TargetRights rights, LongPredicate listed, int checkBudget, long now) {
		UsageReader reader = new UsageReader(rights, listed, checkBudget, now);
		for (int i = 0; i < construct.members().size(); i++) {
			reader.readMember(i, construct.members().get(i).context());
		}
		return new TerminalUsage(reader.partial, reader.members, reader.types, reader.blocks);
	}

	private void readMember(int member, GridContext context) {
		if (rights != null && !rights.allowsGrid(context)) {
			// Vaisseau d'autrui : aucun de ses blocs, sans les parcourir.
			members.add(TerminalUsage.MemberPower.NONE);
			return;
		}
		PowerNetwork network = context.grid().power();
		PowerReading reading = network.reading(now);
		long producedW = 0;
		long availableW = 0;
		for (PowerProducer producer : network.producers()) {
			if (reading != null && producer instanceof SEBlockEntity block && allows(context, block)) {
				producedW += watts(reading.produced(producer));
				availableW += watts(reading.available(producer));
			}
		}
		long chargeW = 0;
		long dischargeW = 0;
		long storedWh = 0;
		long capacityWh = 0;
		for (PowerStorage storage : network.storages()) {
			if (storage instanceof SEBlockEntity block && allows(context, block)) {
				storedWh += watts(storage.stored());
				capacityWh += watts(storage.capacity());
				double flow = reading == null ? 0.0 : reading.flow(storage);
				if (flow > 0.0) {
					chargeW += watts(flow);
				} else {
					dischargeW += watts(-flow);
				}
			}
		}
		long suitsW = 0;
		long suitsMaxW = 0;
		Reference2ObjectLinkedOpenHashMap<Block, Tally> tallies = new Reference2ObjectLinkedOpenHashMap<>();
		for (PowerConsumer consumer : network.consumers()) {
			long nowW = reading == null ? 0 : watts(reading.drawn(consumer));
			if (consumer instanceof ShipSuitSupport) {
				suitsW += nowW;
				suitsMaxW += watts(consumer.maxDemand());
			} else if (consumer.usesPower() && consumer instanceof SEBlockEntity block && allows(context, block)) {
				addBlock(tallies, block, nowW, Math.max(nowW, watts(consumer.maxDemand())));
			}
		}
		members.add(new TerminalUsage.MemberPower(producedW, availableW, chargeW, dischargeW, storedWh, capacityWh, suitsW, suitsMaxW));
		tallies.forEach((block, tally) -> {
			if (types.size() < TerminalUsagePayload.MAX_TYPES) {
				types.add(new TerminalUsage.TypeUsage(member, block, tally.count, tally.active, tally.nowW, tally.maxW));
			} else {
				partial = true;
			}
		});
	}

	/** Compte un appareil, même réglé pour ne rien tirer (propulseur à 0 %, trieur sans filtre) : il reste connecté. */
	private void addBlock(Reference2ObjectLinkedOpenHashMap<Block, Tally> tallies, SEBlockEntity block, long nowW, long maxW) {
		Tally tally = tallies.computeIfAbsent(block.getBlockState().getBlock(), key -> new Tally());
		tally.count++;
		tally.active += nowW > 0 ? 1 : 0;
		tally.nowW += nowW;
		tally.maxW += maxW;
		// Identifiant déjà tiré seulement : un bloc de la liste en a un, et cette lecture ne marque aucun bloc modifié.
		long id = block.assignedBlockId();
		if (id != 0L && listed.test(id)) {
			if (blocks.size() < TerminalUsagePayload.MAX_BLOCKS) {
				blocks.add(new TerminalUsage.BlockUsage(id, nowW, maxW));
			} else {
				partial = true;
			}
		}
	}

	/**
	 * Le bloc compte-t-il : encore en place, et le spectateur peut le commander. Budget de questions épuisé : un bloc du monde dont la
	 * réponse n'est pas gardée est laissé de côté, et le relevé dit partiel, sauf si la seule règle de propriété l'exclut déjà.
	 */
	private boolean allows(GridContext context, SEBlockEntity block) {
		if (block.isRemoved()) {
			return false;
		}
		if (rights == null) {
			return true;
		}
		if (rights.claimChecks() - checksBefore >= checkBudget && !rights.answered(context, block)) {
			partial |= rights.mayOwn(context, block.placer(), block);
			return false;
		}
		return rights.allows(context, block);
	}

	/** MW en watts entiers, ou MWh en wattheures : arrondi par bloc, pour que les sommes tombent juste. */
	private static long watts(double megawatts) {
		return Math.round(megawatts * WATTS_PER_MEGAWATT);
	}
}
