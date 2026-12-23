package com.spacecraft.test;

import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.GpsService;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.GpsShares;
import com.spacecraft.gps.personal.PendingShare;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupRules;
import com.spacecraft.group.GroupService;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsPointDeletePayload;
import com.spacecraft.network.payload.GpsPointUpdatePayload;
import com.spacecraft.network.payload.GpsShareAnswerPayload;
import com.spacecraft.network.payload.GpsShareSendPayload;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Points GPS personnels (docs/SOCIAL_DESIGN.md §3), côté serveur :
 * <ul>
 *   <li>« ici » dans l'Overworld : point à la position du joueur, au HUD dans sa couleur (genre « personnel »), jamais chez
 *       un autre joueur ; masqué : absent du HUD ;</li>
 *   <li>noms filtrés, limites (128 points : le 129e refusé), modification, suppression, point d'autrui intouchable,
 *       persistance ;</li>
 *   <li>espace (tranches de test : End 0, Nether 1) : « ici » rangé dans la tranche qui possède le Y global ; coordonnées en Y
 *       global ; tranche absente et bornes refusées ; vu à travers une frontière et par la boucle verticale.</li>
 * </ul>
 */
public class PersonalGpsGameTests {
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";

	private static GpsPointCreatePayload.Draft here(String name, int color, boolean show) {
		return new GpsPointCreatePayload.Draft(name, "", color, show, GpsPointCreatePayload.Mode.HERE, 0.0, 0.0, 0.0);
	}

	private static GpsPointCreatePayload.Draft at(String name, double x, double y, double z) {
		return new GpsPointCreatePayload.Draft(name, "", 0x75C9F1, true, GpsPointCreatePayload.Mode.COORDS, x, y, z);
	}

	private static void create(ServerPlayer player, GpsPointCreatePayload.Draft... drafts) {
		PersonalGpsService.resetLimits(player.getUUID());
		PersonalGpsService.create(player, new GpsPointCreatePayload(List.of(drafts)));
	}

	private static List<PersonalGps> points(GameTestHelper helper, ServerPlayer player) {
		return List.copyOf(PersonalGpsData.get(helper.getLevel().getServer()).of(player.getUUID()).points());
	}

	private static PersonalGps named(GameTestHelper helper, ServerPlayer player, String name) {
		return points(helper, player).stream().filter(point -> point.name().equals(name)).findFirst()
			.orElseThrow(() -> new AssertionError("point « " + name + " » absent : " + points(helper, player)));
	}

	private static List<GpsMarkersPayload.Marker> personalMarkers(GameTestHelper helper, ServerPlayer player) {
		return GpsService.update(player, GpsRegistry.get(helper.getLevel().getServer()), helper.getLevel().getGameTime(), true).stream()
			.filter(marker -> marker.kind() == GpsMarkersPayload.MarkerKind.PERSONAL).toList();
	}

	/** Retire les points et la boîte des joueurs, puis les déconnecte. */
	private static void cleanup(GameTestHelper helper, ServerPlayer... players) {
		PersonalGpsData data = PersonalGpsData.get(helper.getLevel().getServer());
		for (ServerPlayer player : players) {
			data.remove(player.getUUID(), points(helper, player).stream().map(PersonalGps::id).toList());
			TestPlayers.disconnect(helper, player);
		}
	}

	@GameTest(maxTicks = 20)
	public void herePointIsPrivateAndShownInItsColor(GameTestHelper helper) {
		Probe owner = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 2), TestPlayers.uniqueName("owner"), false);
		Probe other = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(5, 1, 5), TestPlayers.uniqueName("other"), false);
		try {
			create(owner, here("Base", 0xFF7700, true), here("Cachée", 0x00FF00, false));
			PersonalGps base = named(helper, owner, "Base");
			Vec3 expected = owner.position();
			helper.assertTrue(base.dimension() == Level.OVERWORLD, "dimension du point « ici »");
			helper.assertTrue(base.position().distanceTo(expected) < 0.02, "position du point « ici » : " + base.position() + " / " + expected);
			helper.assertValueEqual(base.color(), 0xFF7700, "couleur");
			List<GpsMarkersPayload.Marker> markers = personalMarkers(helper, owner);
			helper.assertTrue(markers.size() == 1 && markers.getFirst().label().equals("Base") && markers.getFirst().color() == 0xFF7700,
				"HUD du propriétaire : " + markers);
			helper.assertTrue(personalMarkers(helper, other).isEmpty(), "point personnel montré à un autre joueur");
			helper.assertTrue(PersonalGpsService.stateFor(other).points().isEmpty(), "points d'autrui dans l'instantané");
			helper.assertValueEqual(PersonalGpsService.stateFor(owner).points().size(), 2, "instantané du propriétaire");
			// Masqué : absent du HUD, gardé dans la liste.
			PersonalGpsService.resetLimits(owner.getUUID());
			PersonalGpsService.update(owner, new GpsPointUpdatePayload(base.id(), "Base", "", 0xFF7700, false, false, 0, 0, 0));
			helper.assertTrue(personalMarkers(helper, owner).isEmpty(), "point masqué au HUD");
			// Un autre joueur ne peut ni modifier ni supprimer le point.
			PersonalGpsService.resetLimits(other.getUUID());
			PersonalGpsService.update(other, new GpsPointUpdatePayload(base.id(), "Volé", "", 0, true, false, 0, 0, 0));
			PersonalGpsService.delete(other, new GpsPointDeletePayload(List.of(base.id())));
			helper.assertTrue(named(helper, owner, "Base").color() == 0xFF7700, "point d'autrui modifié");
			helper.assertTrue(other.shown("message.spacecraft.gps.refused.unknown_point"), "refus non annoncé : " + other.overlays);
		} finally {
			cleanup(helper, owner, other);
		}
		helper.succeed();
	}

	@GameTest(maxTicks = 20)
	public void pointsAreFilteredBoundedEditableAndPersisted(GameTestHelper helper) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 2), TestPlayers.uniqueName("limits"), false);
		try {
			create(player, new GpsPointCreatePayload.Draft("§lBase:nord\u0007", "d".repeat(300), 0xAB123456, true, GpsPointCreatePayload.Mode.COORDS,
				100.004, 64.0, -20.0));
			PersonalGps base = points(helper, player).getFirst();
			helper.assertValueEqual(base.name(), "lBase-nord", "nom filtré");
			helper.assertValueEqual(base.description().length(), GpsCoordinates.DESCRIPTION_MAX, "description bornée");
			helper.assertValueEqual(base.color(), 0x123456, "couleur bornée à 0xRRGGBB");
			helper.assertTrue(base.position().equals(new Vec3(100.0, 64.0, -20.0)), "coordonnées au centième : " + base.position());
			create(player, at("Loin", 40_000_000.0, 64.0, 0.0));
			helper.assertTrue(player.shown("message.spacecraft.gps.refused.out_of_bounds"), "hors bornes accepté");
			helper.assertValueEqual(points(helper, player).size(), 1, "point hors bornes créé");
			// Jusqu'à 128 : par collages de 16, le 129e est refusé.
			for (int batch = 0; points(helper, player).size() < PersonalGpsData.MAX_POINTS; batch++) {
				List<GpsPointCreatePayload.Draft> drafts = new ArrayList<>();
				for (int i = 0; i < GpsCoordinates.MAX_PASTE; i++) {
					drafts.add(at("", batch, 70.0, i));
				}
				create(player, drafts.toArray(GpsPointCreatePayload.Draft[]::new));
			}
			helper.assertValueEqual(points(helper, player).size(), PersonalGpsData.MAX_POINTS, "128 points");
			player.clearMessages();
			create(player, at("De trop", 1.0, 2.0, 3.0));
			helper.assertValueEqual(points(helper, player).size(), PersonalGpsData.MAX_POINTS, "129e point créé");
			helper.assertTrue(player.shown("message.spacecraft.gps.refused.full"), "129e point : refus non annoncé (" + player.overlays + ")");
			helper.assertTrue(points(helper, player).get(5).name().startsWith("Point "), "nom par défaut");
			// Modification (nom, couleur, coordonnées), suppression.
			PersonalGpsService.resetLimits(player.getUUID());
			PersonalGpsService.update(player, new GpsPointUpdatePayload(base.id(), "Base sud", "note", 0x00FF00, true, true, 1.0, 2.0, 3.0));
			PersonalGps edited = named(helper, player, "Base sud");
			helper.assertTrue(edited.position().equals(new Vec3(1.0, 2.0, 3.0)) && edited.color() == 0x00FF00 && edited.description().equals("note"),
				"modification : " + edited);
			PersonalGpsService.resetLimits(player.getUUID());
			PersonalGpsService.delete(player, new GpsPointDeletePayload(List.of(edited.id(), UUID.randomUUID())));
			helper.assertValueEqual(points(helper, player).size(), PersonalGpsData.MAX_POINTS - 1, "suppression");
			// Persistance : aller-retour des données (NBT, comme la sauvegarde du monde).
			PersonalGpsData data = PersonalGpsData.get(helper.getLevel().getServer());
			Tag saved = PersonalGpsData.TYPE.codec().encodeStart(NbtOps.INSTANCE, data).getOrThrow();
			PersonalGpsData reread = PersonalGpsData.TYPE.codec().parse(NbtOps.INSTANCE, saved).getOrThrow();
			helper.assertValueEqual(reread.of(player.getUUID()).size(), PersonalGpsData.MAX_POINTS - 1, "points relus");
		} finally {
			cleanup(helper, player);
		}
		helper.succeed();
	}

	// --- Partage ---------------------------------------------------------------------------------------------------------------

	private static void groupAction(ServerPlayer player, GroupActionPayload payload) {
		GroupService.resetLimits(player.getUUID());
		GroupService.handle(player, payload);
	}

	private static void share(ServerPlayer sender, PersonalGps point, @Nullable ServerPlayer recipient) {
		// Avis bornés à 8 par seconde : le test en déclenche davantage dans le même tick.
		PersonalGpsService.resetNotices(sender.getUUID());
		GpsShares.send(sender, new GpsShareSendPayload(point.id(), recipient == null ? Optional.empty() : Optional.of(recipient.getUUID())));
	}

	private static List<PendingShare> inbox(GameTestHelper helper, UUID player) {
		return List.copyOf(PersonalGpsData.get(helper.getLevel().getServer()).of(player).inbox());
	}

	/**
	 * Partage au groupe (membre hors ligne compris, reçu à la reconnexion) ou à un membre précis ; non-membre et joueur sans
	 * groupe refusés ; « Garder » (copie avec l'auteur d'origine, au HUD) et « Refuser » (lien de commande) ; débit de 10 envois
	 * par minute ; 8 partages en attente d'un même expéditeur ; boîte pleine annoncée ; un exclu ne reçoit plus ; expiration à
	 * 7 jours.
	 */
	@GameTest(maxTicks = 40)
	public void sharingGoesThroughTheGroupOnly(GameTestHelper helper) {
		Probe a = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("sender"), false);
		Probe b = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), TestPlayers.uniqueName("member"), false);
		Probe c = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), TestPlayers.uniqueName("outsider"), false);
		Probe d = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(4, 1, 1), TestPlayers.uniqueName("offline"), false);
		List<ServerPlayer> everyone = new ArrayList<>(List.of(a, b, c, d));
		PersonalGpsData data = PersonalGpsData.get(helper.getLevel().getServer());
		try {
			groupAction(a, GroupActionPayload.of(GroupActionPayload.Action.CREATE, "Partage " + UUID.randomUUID().toString().substring(0, 4)));
			Group group = GroupRegistry.get(helper.getLevel().getServer()).book().groupOf(a.getUUID());
			helper.assertTrue(group != null, "groupe non créé");
			for (Probe member : List.of(b, d)) {
				groupAction(a, GroupActionPayload.of(GroupActionPayload.Action.INVITE, member.getUUID()));
				groupAction(member, GroupActionPayload.of(GroupActionPayload.Action.ACCEPT, group.id()));
			}
			TestPlayers.disconnect(helper, d);
			create(a, here("Base", 0xFF0000, true));
			PersonalGps base = named(helper, a, "Base");
			GpsShares.resetLimits(a.getUUID());

			// Au groupe : B (en ligne, message cliquable) et D (hors ligne) le reçoivent.
			share(a, base, null);
			helper.assertValueEqual(inbox(helper, b.getUUID()).size(), 1, "boîte de B");
			helper.assertTrue(b.told("message.spacecraft.gps.received"), "partage non annoncé à B (" + b.messages + ")");
			helper.assertValueEqual(inbox(helper, d.getUUID()).size(), 1, "boîte du membre hors ligne");
			helper.assertTrue(inbox(helper, c.getUUID()).isEmpty(), "partage reçu par un non-membre");
			helper.assertValueEqual(PersonalGpsService.stateFor(b).inbox().size(), 1, "instantané de B");
			Probe back = TestPlayers.reconnect(helper, d, new BlockPos(4, 1, 1));
			everyone.add(back);
			helper.assertTrue(back.told("message.spacecraft.gps.pending_header") && back.told("message.spacecraft.gps.received"),
				"partage non annoncé à la connexion (" + back.messages + ")");

			// Non-membre, joueur sans groupe : refusés.
			share(a, base, c);
			helper.assertTrue(a.shown("message.spacecraft.gps.refused.not_member"), "partage à un non-membre accepté");
			create(c, here("Mine", 0x00FF00, true));
			share(c, named(helper, c, "Mine"), null);
			helper.assertTrue(c.shown("message.spacecraft.gps.refused.no_group"), "partage sans groupe accepté");

			// Garder : copie avec l'auteur d'origine, au HUD ; refuser par la commande du lien.
			PendingShare received = inbox(helper, b.getUUID()).getFirst();
			GpsShares.resetLimits(b.getUUID());
			GpsShares.answer(b, new GpsShareAnswerPayload(received.id(), true));
			PersonalGps kept = named(helper, b, "Base");
			helper.assertTrue(kept.author().equals(Optional.of(a.getUUID())) && kept.authorName().equals(Optional.of(a.getScoreboardName()))
				&& kept.showOnHud() && !kept.id().equals(base.id()), "copie gardée : " + kept);
			helper.assertTrue(inbox(helper, b.getUUID()).isEmpty(), "partage gardé resté dans la boîte");
			helper.assertTrue(GpsShares.answerByCommand(back, inbox(helper, back.getUUID()).getFirst().id(), false), "refus par la commande");
			helper.assertTrue(inbox(helper, back.getUUID()).isEmpty() && points(helper, back).isEmpty(), "partage refusé gardé");
			// Repartage par B : l'auteur d'origine reste A.
			share(b, kept, back);
			helper.assertTrue(inbox(helper, back.getUUID()).getFirst().point().author().equals(Optional.of(a.getUUID())), "auteur d'origine perdu");

			// 8 partages en attente d'un même expéditeur ; débit de 10 envois par minute.
			GpsShares.resetLimits(a.getUUID());
			for (int i = 0; i < GpsShares.MAX_FROM_ONE_SENDER; i++) {
				share(a, base, b);
			}
			helper.assertValueEqual(inbox(helper, b.getUUID()).size(), GpsShares.MAX_FROM_ONE_SENDER, "8 partages de A chez B");
			a.clearMessages();
			share(a, base, b);
			helper.assertValueEqual(inbox(helper, b.getUUID()).size(), GpsShares.MAX_FROM_ONE_SENDER, "9e partage de A chez B accepté");
			helper.assertTrue(a.shown("message.spacecraft.gps.refused.inbox_full"), "9e partage : refus non annoncé (" + a.overlays + ")");
			share(a, base, b);
			a.clearMessages();
			share(a, base, b);
			helper.assertTrue(a.shown("message.spacecraft.gps.refused.too_fast"), "11e envoi de la minute accepté (" + a.overlays + ")");

			// Boîte pleine (32) : refus annoncé.
			while (data.of(back.getUUID()).inbox().size() < PersonalGpsData.MAX_INBOX) {
				data.deliver(back.getUUID(), new PendingShare(UUID.randomUUID(), UUID.randomUUID(), "x", base, PersonalGpsService.now(),
					PersonalGpsService.now() + PendingShare.TTL_MS));
			}
			GpsShares.resetLimits(a.getUUID());
			a.clearMessages();
			share(a, base, back);
			helper.assertTrue(a.shown("message.spacecraft.gps.refused.inbox_full"), "boîte pleine : refus non annoncé");

			// Un exclu ne reçoit plus les partages au groupe.
			groupAction(a, GroupActionPayload.of(GroupActionPayload.Action.KICK, b.getUUID()));
			int before = inbox(helper, b.getUUID()).size();
			share(a, base, null);
			helper.assertValueEqual(inbox(helper, b.getUUID()).size(), before, "un exclu reçoit encore les partages du groupe");

			// 7 jours plus tard : partage expiré.
			try {
				PersonalGpsService.clockOffsetMs = PendingShare.TTL_MS + 1_000L;
				GpsShares.resetLimits(b.getUUID());
				b.clearMessages();
				GpsShares.answer(b, new GpsShareAnswerPayload(inbox(helper, b.getUUID()).getFirst().id(), true));
				helper.assertTrue(b.shown("message.spacecraft.gps.refused.unknown_share"), "partage de plus de 7 jours gardé");
			} finally {
				PersonalGpsService.clockOffsetMs = 0L;
			}
		} finally {
			for (ServerPlayer player : everyone) {
				Group group = GroupRegistry.get(helper.getLevel().getServer()).book().groupOf(player.getUUID());
				if (group != null) {
					GroupService.operator(helper.getLevel().getServer(), GroupRules.dissolveGroup(GroupRegistry.get(helper.getLevel().getServer()).book(), group));
				}
				for (PendingShare share : inbox(helper, player.getUUID())) {
					data.take(player.getUUID(), share.id());
				}
			}
			cleanup(helper, everyone.toArray(ServerPlayer[]::new));
		}
		helper.succeed();
	}

	/**
	 * Tranches de test (End 0, Nether 1 ; Y global = y local + 4 064·n, la tranche 1 possède [2 032 ; 6 096[) : « ici » au
	 * y local 2 040 de l'End est rangé dans le Nether (y local −2 024) ; coordonnées en Y global ; tranche 2 absente et
	 * hauteur hors bornes refusées ; vus de l'End, un point au haut du Nether l'est par la boucle verticale, un point juste
	 * après la frontière à travers elle.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 40)
	public void spacePointsUseTheGlobalHeight(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		helper.assertTrue(end != null, "End chargé");
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 2), TestPlayers.uniqueName("space"), false);
		try {
			player.teleport(new TeleportTransition(end, new Vec3(9000.5, 2040.0, 9000.5), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
			helper.assertTrue(player.level() == end, "joueur dans l'End");
			create(player, here("Frontière", 0xFFFFFF, true));
			PersonalGps border = named(helper, player, "Frontière");
			helper.assertTrue(border.dimension() == Level.NETHER && Math.abs(border.position().y - (-2024.0)) < 1.0e-9,
				"« ici » au-delà de la frontière : " + border.dimension().identifier() + " " + border.position());
			create(player, at("Haut", 9000.0, 4064.0 + 2000.0, 9000.0), at("Milieu", 9000.0, 4164.0, 9000.0));
			PersonalGps high = named(helper, player, "Haut");
			helper.assertTrue(high.dimension() == Level.NETHER && Math.abs(high.position().y - 2000.0) < 1.0e-9, "Y global 6 064 : " + high.position());
			helper.assertTrue(Math.abs(named(helper, player, "Milieu").position().y - 100.0) < 1.0e-9, "Y global 4 164");
			player.clearMessages();
			create(player, at("Tranche absente", 9000.0, 10_000.0, 9000.0));
			helper.assertTrue(player.shown("message.spacecraft.gps.refused.no_slice"), "tranche 2 absente acceptée (" + player.overlays + ")");
			player.clearMessages();
			create(player, at("Trop haut", 9000.0, 200_000.0, 9000.0));
			helper.assertTrue(player.shown("message.spacecraft.gps.refused.out_of_bounds"), "hauteur hors bornes acceptée");

			// Vu du bas de l'End (y −2 000) : « Haut » (Y global 6 064) à 64 blocs sous le joueur, par la boucle de 8 128 blocs.
			player.teleport(new TeleportTransition(end, new Vec3(9000.5, -2000.0, 9000.5), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
			GpsMarkersPayload.Marker seenHigh = personalMarkers(helper, player).stream().filter(marker -> marker.label().equals("Haut")).findFirst()
				.orElseThrow(() -> new AssertionError("point « Haut » absent du HUD"));
			helper.assertTrue(Math.abs(seenHigh.position().y - (-2064.0)) < 1.0e-6, "par la boucle : " + seenHigh.position());
			// Vu du haut de l'End (y 2 000) : « Frontière » (Y global 2 040) 40 blocs au-dessus, à travers la frontière.
			player.teleport(new TeleportTransition(end, new Vec3(9000.5, 2000.0, 9000.5), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
			GpsMarkersPayload.Marker seenBorder = personalMarkers(helper, player).stream().filter(marker -> marker.label().equals("Frontière"))
				.findFirst().orElseThrow(() -> new AssertionError("point « Frontière » absent du HUD"));
			helper.assertTrue(Math.abs(seenBorder.position().y - 2040.0) < 1.0e-6, "à travers la frontière : " + seenBorder.position());
			// Hors de l'espace (Overworld) : aucun point des tranches.
			player.teleport(new TeleportTransition(helper.getLevel(), helper.absoluteVec(new Vec3(2.5, 1.0, 2.5)), Vec3.ZERO, 0.0F, 0.0F,
				TeleportTransition.DO_NOTHING));
			helper.assertTrue(personalMarkers(helper, player).isEmpty(), "points de l'espace montrés dans l'Overworld");
		} finally {
			cleanup(helper, player);
		}
		helper.succeed();
	}
}
