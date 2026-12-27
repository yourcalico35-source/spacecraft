package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.dock.DockingService.LinkKey;
import com.spacecraft.ship.dock.LinkSignature.State;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Relevé des liens d'amarrage ({@link LinkSignature}) : changement vu quand un lien apparaît, disparaît, est retenu puis revient, ou change
 * de partenaire, jamais pour un autre ordre ; vaisseau déchargé ; clés resservies. Mêmes réponses que les ensembles de textes d'avant
 * ({@link Texts}) sur des milliers de relevés tirés au sort. Ordre des connecteurs d'une paire : celui des textes d'avant.
 */
class LinkSignatureTest {
	private record Link(UUID ship, DockLink.Kind kind, BlockPos pos, State state, @Nullable UUID partner) {
	}

	private static UUID id(int n) {
		return new UUID(0x8000_0000_0000_0000L * (n & 1) + n, 0x8000_0000_0000_0000L * (n >> 1 & 1) + n);
	}

	private static Link link(int ship, int x, State state, int partner) {
		return new Link(id(ship), DockLink.Kind.CONNECTOR, new BlockPos(x, 0, 0), state, state == State.SHIP ? id(partner) : null);
	}

	private static boolean survey(LinkSignature signature, List<Link> links) {
		signature.begin();
		for (Link link : links) {
			signature.add(signature.key(link.ship, link.kind, link.pos), link.state, link.partner);
		}
		return signature.end();
	}

	private static LinkKey key(Link link) {
		return new LinkKey(link.ship, link.kind, link.pos);
	}

	@Test
	void changesAreSeenOnce() {
		LinkSignature signature = new LinkSignature();
		Link a = link(1, 0, State.SHIP, 2);
		Link b = link(2, 0, State.SHIP, 1);
		assertFalse(survey(signature, List.of()), "aucun lien au départ");
		assertTrue(survey(signature, List.of(a, b)), "lien créé");
		assertFalse(survey(signature, List.of(a, b)), "rien de changé");
		assertTrue(signature.isActive(key(a)) && signature.isActive(key(b)), "actifs");
		assertFalse(survey(signature, List.of(b, a)), "autre ordre, mêmes liens");
		assertFalse(survey(signature, List.of(b, a)), "l'ordre nouveau est gardé");
		assertTrue(survey(signature, List.of(b)), "lien rompu");
		assertFalse(signature.isActive(key(a)), "le lien rompu n'est plus actif");
		assertTrue(survey(signature, List.of()), "dernier lien rompu");
	}

	@Test
	void absentPartnerHoldsThenComesBack() {
		LinkSignature signature = new LinkSignature();
		Link linked = link(1, 0, State.SHIP, 2);
		Link held = link(1, 0, State.HELD, 0);
		assertTrue(survey(signature, List.of(linked)));
		assertTrue(survey(signature, List.of(held)), "partenaire absent : lien retenu");
		assertFalse(signature.isActive(key(linked)), "un lien retenu n'est pas actif : son écart de pose sera contrôlé au retour");
		assertFalse(survey(signature, List.of(held)), "toujours absent");
		assertTrue(survey(signature, List.of(linked)), "partenaire revenu");
		assertTrue(signature.isActive(key(linked)));
		assertTrue(survey(signature, List.of(link(1, 0, State.SHIP, 3))), "même connecteur, autre partenaire");
		assertTrue(survey(signature, List.of(link(1, 0, State.WORLD, 0))), "puis un connecteur du monde");
		assertTrue(survey(signature, List.of(link(1, 0, State.WORLD_JOINT, 0))), "puis une base du monde");
	}

	@Test
	void unloadedShipIsForgottenWithoutChange() {
		LinkSignature signature = new LinkSignature();
		List<Link> links = List.of(link(1, 0, State.SHIP, 2), link(2, 0, State.SHIP, 1));
		survey(signature, links);
		signature.forget(id(1));
		assertFalse(signature.isActive(key(links.getFirst())), "déchargé : à contrôler de nouveau");
		assertTrue(signature.isActive(key(links.getLast())));
		assertFalse(survey(signature, links), "revenu avant la validation suivante : rien à recomposer");
		assertTrue(signature.isActive(key(links.getFirst())), "actif de nouveau");
	}

	@Test
	void unchangedLinksKeepTheirKeys() {
		LinkSignature signature = new LinkSignature();
		survey(signature, List.of(link(1, 0, State.SHIP, 2)));
		signature.begin();
		LinkKey first = signature.key(id(1), DockLink.Kind.CONNECTOR, new BlockPos(0, 0, 0));
		signature.add(first, State.SHIP, id(2));
		signature.end();
		signature.begin();
		assertSame(first, signature.key(id(1), DockLink.Kind.CONNECTOR, new BlockPos(0, 0, 0)), "clé resservie");
		assertNotSame(first, signature.key(id(1), DockLink.Kind.GEAR, new BlockPos(0, 0, 0)), "autre nature, autre clé");
	}

	/** Relevé interrompu (exception pendant une validation) : le suivant est comparé au dernier relevé fini. */
	@Test
	void interruptedSurveyIsDropped() {
		LinkSignature signature = new LinkSignature();
		List<Link> links = List.of(link(1, 0, State.SHIP, 2), link(2, 0, State.SHIP, 1));
		survey(signature, links);
		signature.begin();
		signature.add(signature.key(id(5), DockLink.Kind.GEAR, BlockPos.ZERO), State.HELD, null);
		assertFalse(survey(signature, links));
	}

	/** Les ensembles d'avant : textes pour la signature, clés pour les liens actifs, refaits à chaque validation. */
	private static final class Texts {
		private Set<String> last = Set.of();
		private Set<LinkKey> active = new HashSet<>();

		boolean survey(List<Link> links) {
			Set<String> signature = new HashSet<>();
			active = new HashSet<>();
			for (Link link : links) {
				LinkKey key = key(link);
				signature.add(key + switch (link.state) {
					case HELD -> ":held";
					case SHIP -> ":" + link.partner;
					case WORLD -> ":world";
					case WORLD_JOINT -> ":worldjoint";
				});
				if (link.state != State.HELD) {
					active.add(key);
				}
			}
			boolean changed = !signature.equals(last);
			last = signature;
			return changed;
		}
	}

	@Test
	void sameAnswersAsTheFormerTexts() {
		Random random = new Random(20261225L);
		LinkSignature signature = new LinkSignature();
		Texts texts = new Texts();
		List<Link> links = new ArrayList<>();
		int changes = 0;
		for (int round = 0; round < 20_000; round++) {
			// Un tick sur deux sans rien ; sinon une ou deux modifications, parfois annulées par la suivante.
			for (int edits = random.nextInt(2) * (1 + random.nextInt(2)); edits > 0; edits--) {
				int index = links.isEmpty() ? 0 : random.nextInt(links.size());
				State state = State.values()[random.nextInt(State.values().length)];
				Link drawn = new Link(id(random.nextInt(4)), DockLink.Kind.values()[random.nextInt(3)], new BlockPos(random.nextInt(2), 0, 0), state,
					state == State.SHIP ? id(random.nextInt(4)) : null);
				switch (random.nextInt(5)) {
					case 0 -> links.add(index, drawn);
					case 1 -> {
						if (!links.isEmpty()) {
							links.remove(index);
						}
					}
					case 2 -> {
						if (!links.isEmpty()) {
							Link old = links.get(index);
							links.set(index, new Link(old.ship, old.kind, old.pos, state, drawn.partner));
						}
					}
					case 3 -> Collections.shuffle(links, random);
					default -> {
						UUID ship = id(random.nextInt(4));
						signature.forget(ship);
						texts.active.removeIf(key -> key.ship().equals(ship));
					}
				}
			}
			while (links.size() > 12) {
				links.removeLast();
			}
			for (Link link : links) {
				assertEquals(texts.active.contains(key(link)), signature.isActive(key(link)), "actif avant le relevé " + round);
			}
			boolean changed = texts.survey(links);
			assertEquals(changed, survey(signature, links), "changement au relevé " + round);
			changes += changed ? 1 : 0;
			for (int ship = 0; ship < 4; ship++) {
				for (DockLink.Kind kind : DockLink.Kind.values()) {
					for (int x = 0; x < 2; x++) {
						LinkKey key = new LinkKey(id(ship), kind, new BlockPos(x, 0, 0));
						assertEquals(texts.active.contains(key), signature.isActive(key), "actif après le relevé " + round);
					}
				}
			}
		}
		assertTrue(changes > 2_000 && changes < 18_000, "le tirage alterne changements et relevés identiques : " + changes);
	}

	@Test
	void pairOrderIsTheFormerTextOrder() {
		Random random = new Random(7L);
		for (int round = 0; round < 20_000; round++) {
			ConnectorEnd.Key a = connector(random);
			ConnectorEnd.Key b = connector(random);
			assertEquals(Integer.signum(text(a).compareTo(text(b))), Integer.signum(DockingService.compareKeys(a, b)), a + " / " + b);
		}
	}

	private static ConnectorEnd.Key connector(Random random) {
		// Peu de valeurs pour la première moitié : l'égalité, et la seconde moitié, sont essayées aussi.
		UUID ship = random.nextInt(5) == 0 ? null : new UUID((random.nextInt(4) - 2) * 0x4000_0000_0000_0001L, random.nextInt(3) == 0 ? 5L : random.nextLong());
		return new ConnectorEnd.Key(ship, new BlockPos(random.nextInt(40) - 20, random.nextInt(8) - 4, random.nextInt(40) - 20));
	}

	private static String text(ConnectorEnd.Key key) {
		return (key.ship() == null ? "" : key.ship().toString()) + key.pos().asLong();
	}
}
