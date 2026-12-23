package com.spacecraft.survival;

import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.impact.PlayerImpacts;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

/**
 * Vitesse serveur d'un joueur dont le client calcule le mouvement hors de la physique vanilla (jetpack, dérive en apesanteur,
 * chute dans le champ d'un vaisseau penché ou lancé), et recul qu'il reçoit, comme dans Space Engineers : touché en vol, on est seulement poussé, le jetpack reste allumé et les
 * amortisseurs freinent la poussée.
 *
 * <p><b>Le défaut corrigé.</b> Vanilla simule aussi chaque joueur côté serveur ({@code Player#canSimulateMovement} : vrai sur le
 * serveur ; {@code tickPlayer} → {@code doTick} → {@code travel}, position remise ensuite au dernier point reçu). Cette vitesse
 * simulée ne sert qu'aux dégâts et aux poussées : le recul ({@code LivingEntity#knockback}) part d'elle, et tout dégât qui
 * n'est pas {@code no_impact} ({@code markHurt}) l'envoie au client, qui la prend comme sa vitesse
 * ({@code ClientboundSetEntityMotionPacket}). Or le serveur ignore le jetpack : pour lui, un joueur en vol stationnaire tombe,
 * jusqu'à la vitesse limite (−3,92 blocs/tick, −2,75 après 3 s). Le moindre coup, une flèche, le feu, {@code /damage}, une
 * explosion ou un choc du personnage renvoyaient cette chute au client : les amortisseurs, qui ne freinent que de
 * 0,04 bloc/tick² en gravité, ne la rattrapaient pas avant le sol, où le choc pouvait tuer. En apesanteur, la simulation
 * freine la dérive (×0,91 par tick) : un coup effaçait la vitesse de dérive.
 *
 * <p><b>Le correctif.</b> Tant que le client mène le mouvement ({@link #clientDriven}), le serveur ne simule rien : sa vitesse
 * est le dernier mouvement accepté du client ({@code getKnownMovement}, un tick client, nul s'il n'a pas bougé), mise à jour
 * à chaque tick du joueur à la place du {@code travel} vanilla (mixin C2a). Le recul y est ajouté tel quel ({@link #knockback},
 * mixin C4c), sans la division par deux de la vitesse horizontale que vanilla applique : le client reçoit sa propre vitesse plus
 * la poussée, que ses amortisseurs annulent ensuite (ou qui le fait dériver, amortisseurs coupés). Les autres poussées serveur
 * envoyées au client (souffle d'une explosion, par exemple) partent elles aussi de cette vitesse. Aucun paquet nouveau ;
 * l'anticheat vanilla (« moved too quickly » compare au carré de cette vitesse) n'y perd rien : c'est la vitesse réelle du
 * client.
 *
 * <p>Hors de ce régime (marche, jetpack éteint en gravité, chute après une coupure du jetpack, joueur attaché à un vaisseau,
 * qui a son propre chemin), vanilla est inchangé.
 */
public final class SuitMotion {
	private SuitMotion() {
	}

	/**
	 * Le client calcule le mouvement de ce joueur hors de la physique vanilla : non attaché à un vaisseau, et porté par son
	 * jetpack (utilisable, en l'air d'après le serveur ou en apesanteur, comme {@code ClientSuit#jetpackEngaged}), en dérive
	 * en apesanteur sans jetpack (mêmes conditions que les chocs du personnage, {@link PlayerImpacts#drifting}), ou en l'air dans le champ
	 * d'un vaisseau vers lequel vanilla ne sait pas tomber ({@link FieldFallRules#frame}).
	 */
	public static boolean clientDriven(ServerPlayer player) {
		if (ShipAttachable.isAttached(player)) {
			return false;
		}
		if (SuitService.jetpackUsable(player)) {
			return EntityGravity.feltStrength(player) <= SuitSettings.freeOrientationExitGravity || !SuitTicker.supported(player, null, null);
		}
		if (!player.isAlive() || player.isSpectator()) {
			return false;
		}
		return PlayerImpacts.drifting(player, null, null)
			|| FieldFallRules.frame(player, EntityGravity.felt(player)) != null && !SuitTicker.supported(player, null, null);
	}

	/**
	 * Mixin C2a, tick serveur du joueur ({@code Player#travel}) : dans le régime, la vitesse serveur devient le dernier mouvement
	 * connu du client et le déplacement vanilla simulé est annulé (vrai) ; sinon vanilla (faux).
	 *
	 * <p>Une vitesse pas encore envoyée ({@code hurtMarked}) est gardée : un coup porté pendant le tick des entités (flèche,
	 * créature) n'est envoyé qu'au tick suivant, par le suivi des entités ({@code ServerEntity#sendChanges}, en tête du tick du
	 * niveau), et le tick du joueur ({@code tickPlayer}, après les niveaux) passe entre les deux.
	 */
	public static boolean travel(ServerPlayer player) {
		if (!clientDriven(player)) {
			return false;
		}
		Vec3 known = player.getKnownMovement();
		if (!player.hurtMarked) {
			player.setDeltaMovement(Double.isFinite(known.lengthSqr()) ? known : Vec3.ZERO);
		}
		return true;
	}

	/**
	 * Mixin C4c, {@code LivingEntity#knockback} : dans le régime, la poussée horizontale vanilla (même force, même résistance au
	 * recul, même direction) s'ajoute à la vitesse, sans en diviser la composante horizontale par deux ni donner d'élan vertical
	 * (vrai : vanilla annulé). Hors du régime, faux.
	 */
	public static boolean knockback(ServerPlayer player, double power, double xd, double zd) {
		if (!clientDriven(player)) {
			return false;
		}
		double strength = power * (1.0 - player.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
		if (strength <= 0.0) {
			return true;
		}
		RandomSource random = player.getRandom();
		// Direction indéterminée (source sur le joueur) : un hasard minuscule, comme vanilla.
		while (xd * xd + zd * zd < 1.0E-5F) {
			xd = (random.nextDouble() - random.nextDouble()) * 0.01;
			zd = (random.nextDouble() - random.nextDouble()) * 0.01;
		}
		Vec3 push = new Vec3(xd, 0.0, zd).normalize().scale(strength);
		player.needsSync = true;
		player.setDeltaMovement(player.getDeltaMovement().subtract(push));
		return true;
	}
}
