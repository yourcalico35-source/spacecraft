package com.spacecraft.client.ship;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.client.suit.ZeroGravityDrift;
import com.spacecraft.network.payload.ShipAttachStatePayload;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipFieldSum;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.AttachmentHooks;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.attach.ShipLocalMotion;
import com.spacecraft.ship.attach.ShipPusher;
import com.spacecraft.ship.attach.ShipWorldShapes;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.jetpack.JetpackMotion;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.jspecify.annotations.Nullable;

/**
 * Vie à bord, côté client : le joueur local s'attache à un vaisseau, y marche dans son repère local
 * ({@link ShipLocalMotion}, contre le stockage client du vaisseau, indépendamment du retard de sa pose), s'en détache en
 * gardant son élan, et annonce sa position locale au serveur à chaque tick ({@link ShipLocalMovePayload}).
 *
 * <p>Ordre d'un tick client : les poses des vaisseaux avancent ({@code START_LEVEL_TICK}), puis, dans le tick du joueur
 * : absorption des impulsions reçues (mixin K1a), saut intercepté (K2a), {@link #travel} à la place de
 * {@code Player#travel} (C2a), puis {@link #sendPosition} (K1b).
 *
 * <p>Convention : pendant l'attache, {@code deltaMovement} vaut la vitesse <em>relative</em> au vaisseau exprimée dans
 * les axes monde ({@code R·v_local}) ; recul, explosions et balancement de vue fonctionnent donc sans changement.
 *
 * <p>Collisions : blocs du vaisseau et blocs du monde ramenés dans son repère par la pose courante
 * ({@link ShipWorldShapes}), la même règle que le rejeu du serveur (P3_DESIGN §19).
 *
 * <p>Orientation libre (P6, point 7) : attache, détachement et attache imposée sont signalés à {@link FreeOrientation}
 * (changements de repère) ; la base du jetpack local en vient ({@code FreeOrientation#basis(shipId)}).
 *
 * <p>Tout s'exécute sur le thread client.
 */
public final class ClientAttachment {
	/** Payload de détachement à envoyer par {@code sendPosition} au tick du détachement, avant la position vanilla. */
	private static @Nullable ShipLocalMovePayload pendingDetach;
	/** Une imposition ne répondait pas à notre séquence : réémettre notre état au prochain envoi. */
	private static boolean resendState;
	private static int clientSeq;
	private static int serverSeqSeen;
	/** Pas de ré-attache au vaisseau quitté pendant quelques ticks (sauf contact par le dessus). */
	private static int cooldownShipId = -1;
	private static long cooldownUntil;
	/** Contact par le dessus enregistré par les collisions des entités non attachées (mixin M1). */
	private static int contactShipId = -1;
	/**
	 * Mémoire de l'écrasement par vaisseau (neuvième passage, BL-A) : d'où venait chaque coque que la boîte du joueur recoupe, comme
	 * le serveur ({@code HullGuard}). Classée effacée quand la boîte en est libre ou sortie ; gardée (avec la boîte du contrôle,
	 * {@link HullPath.Crush#lastBox}, dixième passage) tant que la boîte touche l'emprise du vaisseau ; oubliée hors de la poussée
	 * (attaché, passager) : le serveur efface aussi la sienne à l'attache.
	 */
	private static final Int2ObjectMap<HullPath.Crush> crushes = new Int2ObjectOpenHashMap<>();
	/** Boîte du joueur après la dernière poussée (dixième passage) : boîte du contrôle précédent d'un vaisseau qu'il touche à peine. */
	private static @Nullable AABB previousBox;
	private static long contactTick = Long.MIN_VALUE;
	/** Dernière pose et vitesses du vaisseau porteur : élan d'un détachement si le vaisseau disparaît. */
	private static @Nullable LastShip lastShip;
	/** Restauration en attente (reconnexion) : mouvement gelé. */
	private static boolean frozen;
	/** Attache imposée visant un vaisseau pas encore connu du client (son contenu arrive). */
	private static @Nullable ShipAttachStatePayload pendingServerAttach;
	private static long pendingServerAttachTick;
	/** Le préchargement orbital réduit l'attente d'un vaisseau qui change de dimension sans la supprimer (P6b). */
	private static final int PENDING_SERVER_ATTACH_TICKS = 200;

	/** Compteurs (tests, {@code /spacecraft debug attach}). */
	public static int correctionsReceived;
	public static int rejectionsReceived;
	public static int forcedDetachesReceived;
	/** Restaurations en attente reçues (reconnexion, réapparition à bord d'un vaisseau déchargé). */
	public static int restoresReceived;

	private record LastShip(int shipId, ShipTransform pose, double poseTick, Vec3 velocity, Vec3 angularVelocity) {
	}

	private ClientAttachment() {
	}

	public static void initialize() {
		// Le déplacement du joueur local passe par le répartiteur ClientMotion (vie à bord puis jetpack), installé ensuite.
		AttachmentHooks.contact = (entity, ship) -> {
			if (entity.level().isClientSide() && entity == Minecraft.getInstance().player) {
				recordContact(ship, entity.level().getGameTime());
			}
		};
		ClientPlayNetworking.registerGlobalReceiver(ShipAttachStatePayload.TYPE, (payload, context) -> onState(context.client(), payload));
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> reset(true));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> reset(true)));
		// Nouveau niveau (dimension, réapparition) : nouvelle instance du joueur, sans attache ; les séquences continuent.
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset(false));
	}

	private static void reset(boolean sequences) {
		pendingDetach = null;
		resendState = false;
		cooldownShipId = -1;
		contactShipId = -1;
		crushes.clear();
		previousBox = null;
		lastShip = null;
		frozen = false;
		pendingServerAttach = null;
		if (sequences) {
			clientSeq = 0;
			serverSeqSeen = 0;
			correctionsReceived = 0;
			rejectionsReceived = 0;
			forcedDetachesReceived = 0;
			restoresReceived = 0;
		}
	}

	// --- Accès ----------------------------------------------------------------------------------

	public static @Nullable ShipAttachment of(@Nullable Player player) {
		return player == null ? null : ShipAttachable.of(player);
	}

	/** Vaisseau porteur du joueur et son état client, ou null. */
	public static @Nullable ShipEntity shipOf(Player player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment == null) {
			return null;
		}
		ShipEntity ship = ShipManager.get(player.level()).byId(attachment.shipId);
		return ship == null || ship.isRemoved() || !(ship.getClientExtension() instanceof ClientShipState) ? null : ship;
	}

	public static int clientSeq() {
		return clientSeq;
	}

	public static int serverSeqSeen() {
		return serverSeqSeen;
	}

	public static boolean isFrozen() {
		return frozen;
	}

	/** Contact par le dessus avec un vaisseau (collisions des entités non attachées) : autorise l'attache ce tick. */
	public static void recordContact(ShipEntity ship, long gameTime) {
		contactShipId = ship.getId();
		contactTick = gameTime;
	}

	// --- Mouvement ------------------------------------------------------------------------------

	/**
	 * Remplace {@code Player#travel} du joueur local (mixin C2a, via {@code ClientMotion}) ; vrai si le déplacement vanilla
	 * est annulé. Faux pour laisser la suite (jetpack dans le monde, puis vanilla), y compris au tick d'un détachement.
	 */
	public static boolean travel(Player player, Vec3 input) {
		if (!(player instanceof LocalPlayer local)) {
			return false;
		}
		ShipManager ships = ShipManager.get(local.level());
		ShipAttachment attachment = ShipAttachable.of(local);
		if (attachment == null) {
			if (frozen) {
				// Restauration en attente : immobile jusqu'à la décision du serveur.
				local.setDeltaMovement(Vec3.ZERO);
				return true;
			}
			if (pendingServerAttach != null) {
				applyServerAttach(local, pendingServerAttach);
				attachment = ShipAttachable.of(local);
			}
			if (attachment == null) {
				if (ships.size() == 0 || !isEligible(local) || !local.connection.hasClientLoaded()) {
					forgetCrushes();
					return false;
				}
				// Poussé hors des coques même en planant (le serveur rejoue cette poussée, HullGuard) ; attache seulement si permise.
				boolean attachable = canAttach(local);
				List<Lift> lifts = pushOutOfShips(local, ships, attachable);
				attachment = attachable ? tryAttach(local, ships) : null;
				if (attachment == null) {
					// Soulevé sans attache possible : posé sur le pont au lieu de rester dedans.
					for (Lift lift : lifts) {
						ShipPusher.apply(local, lift.ship(), lift.pose(), lift.exit());
					}
					return false;
				}
			}
		}
		// Attaché : hors de la poussée, mémoires oubliées (le serveur efface les siennes à l'attache).
		forgetCrushes();
		ShipEntity ship = ships.byId(attachment.shipId);
		ClientShipState state = ship != null && !ship.isRemoved() && ship.getClientExtension() instanceof ClientShipState s ? s : null;
		if (state == null || Double.isNaN(state.playbackTick()) || !isEligible(local)) {
			LastShip last = lastShip != null && lastShip.shipId == attachment.shipId ? lastShip : null;
			detach(local, attachment, last, true);
			return false;
		}
		ShipTransform pose = state.currentTransform();
		lastShip = new LastShip(ship.getId(), pose, state.playbackTick(), AttachFrames.toVec3(ship.getVelocity()),
			AttachFrames.toVec3(ship.getAngularVelocity()));
		if (!attachment.onGround) {
			ShipEntity other = transferTarget(local, ships, ship, attachment);
			if (other != null) {
				// Transfert : élan absolu repris du vaisseau quitté, puis revendication auprès du nouveau (le serveur la
				// valide comme une attache et remplace l'ancienne).
				detach(local, attachment, lastShip, false);
				ClientShipState otherState = (ClientShipState) other.getClientExtension();
				attachment = attach(local, other, otherState.currentTransform());
				if (attachment == null) {
					return false;
				}
				ship = other;
				pose = otherState.currentTransform();
				lastShip = new LastShip(ship.getId(), pose, otherState.playbackTick(), AttachFrames.toVec3(ship.getVelocity()),
					AttachFrames.toVec3(ship.getAngularVelocity()));
			}
		}

		if (local.isFallFlying()) {
			local.stopFallFlying();
		}
		attachment.prevFeet = attachment.curFeet;
		ShipLocalMotion.Params params = params(local, ShipLocalGravity.at(ship, pose, local, attachment.feet));
		// Testé aussi au sol : le joueur peut être posé sur un bloc du monde (sous un pont surélevé), pas sur le vaisseau.
		if (shouldDetach(local, ship, attachment, params, pose)) {
			detach(local, attachment, lastShip, true);
			return false;
		}
		Vec3 before = attachment.feet;
		// Le jetpack porte le joueur en l'air, ou au sol quand il monte ou en vol libre (même règle que ShipLocalMotion).
		JetpackMotion.Command jet = params.jet();
		boolean carried = jet != null && (!attachment.onGround || jet.vertical() > 0 || jet.basis() != null);
		// Blocs du monde dans le repère du vaisseau, à la pose annoncée au serveur (son rejeu utilise la même).
		ShipLocalMotion.step(ship.getStorage(), new ShipWorldShapes(local.level(), pose), attachment, params, input(local));
		ClientSuit.recordThrottle(attachment.jetThrottle, carried);
		place(local, attachment, pose, true);
		attachment.curFeet = attachment.feet;
		AttachedAvatarAnimator.tick(attachment, attachment.yaw, attachment.pitch);
		local.avatarState().addWalkDistance(attachment.walkDistance * 0.6F);
		playStepSound(local, ship.getStorage(), attachment, params, attachment.feet.subtract(before));
		return true;
	}

	/** Paramètres du pas local, lus sur le joueur (recopie de ce que vanilla lit dans {@code travelInAir}). */
	private static ShipLocalMotion.Params params(LocalPlayer local, Vec3 gravity) {
		Abilities abilities = local.getAbilities();
		boolean flying = abilities.flying;
		float flyingSpeed = flying
			? (local.isSprinting() ? abilities.getFlyingSpeed() * 2.0F : abilities.getFlyingSpeed())
			: (local.isSprinting() ? 0.025999999F : 0.02F);
		MobEffectInstance levitation = local.getEffect(MobEffects.LEVITATION);
		// Jetpack utilisable : commande dans le repère local (amortisseurs relatifs au vaisseau), axes du corps si
		// l'orientation libre est exprimée dans le repère de ce vaisseau (sinon base du lacet local).
		ShipAttachment attachment = ShipAttachable.of(local);
		JetpackMotion.Command jet = ClientSuit.jetpackUsable(local)
			? ClientSuit.command(local, Vec3.ZERO, FreeOrientation.basis(attachment != null ? attachment.shipId : -1))
			: null;
		// Dérive en apesanteur sans jetpack (joueur seulement) : vitesse locale conservée, collisions seules.
		boolean drift = ZeroGravityDrift.update(local, gravity.length());
		return new ShipLocalMotion.Params(local.getBbWidth(), local.getBbHeight(), local.maxUpStep(), gravity, local.getSpeed(), flyingSpeed,
			abilities.getFlyingSpeed(), (float) local.getAttributeValue(Attributes.JUMP_STRENGTH), local.getJumpBoostPower(), local.isSprinting(),
			local.isShiftKeyDown(), flying, (float) local.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY),
			levitation == null ? -1 : levitation.getAmplifier(), local.hasEffect(MobEffects.SLOW_FALLING), jet, drift);
	}

	private static ShipLocalMotion.Input input(LocalPlayer local) {
		int flyVertical = 0;
		if (local.getAbilities().flying && Minecraft.getInstance().getCameraEntity() == local) {
			flyVertical = (local.input.keyPresses.jump() ? 1 : 0) - (local.input.keyPresses.shift() ? 1 : 0);
		}
		return new ShipLocalMotion.Input(local.xxa, local.zza, local.input.keyPresses.jump(), flyVertical);
	}

	/**
	 * Détachement avant de bouger, si aucun bloc du vaisseau ne porte plus la boîte prévue du joueur (rien à moins de
	 * {@link AttachSettings#detachSupportDistance} dessous) et qu'elle : sort des limites élargies (bord franchi, saut ou
	 * vol trop haut, marche sur le sol du monde hors du vaisseau), ou descend hors des limites exactes contre un bloc du
	 * monde (chute le long de la coque, sol du monde sous un pont surélevé quitté). Hors du vaisseau, le monde reprend la
	 * main (collisions vanilla). Sur le pont, ou en sautant au-dessus, le vaisseau porte le joueur : un mur du monde frôlé
	 * au sommet d'un saut (boîte au-dessus des limites d'un pont d'une couche) ne le détache pas.
	 */
	private static boolean shouldDetach(LocalPlayer local, ShipEntity ship, ShipAttachment attachment, ShipLocalMotion.Params params, ShipTransform pose) {
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return true;
		}
		AABB predicted = params.box(attachment.feet.add(attachment.velocity));
		boolean inMargin = predicted.intersects(bounds.inflate(AttachSettings.detachMargin));
		boolean fallingOutside = attachment.velocity.y < 0.0 && !predicted.intersects(bounds);
		if (inMargin && !fallingOutside) {
			return false;
		}
		if (ShipLocalCollider.supportDistance(ship.getStorage(), predicted, AttachSettings.detachSupportDistance) < AttachSettings.detachSupportDistance) {
			return false;
		}
		return !inMargin || !local.level().noCollision(local, pose.toWorldAabb(predicted));
	}

	/**
	 * Place le joueur dans le monde (ancrage à l'œil), recopie les drapeaux de collision et la vitesse relative, et
	 * dérive son regard monde (lacet, tangage) du regard local et de la pose.
	 */
	private static void place(LocalPlayer local, ShipAttachment attachment, ShipTransform pose, boolean writeDelta) {
		double eyeHeight = local.getEyeHeight();
		Vec3 eye = AttachFrames.eyeWorld(pose, attachment.feet, eyeHeight);
		local.setPos(eye.x, eye.y - eyeHeight, eye.z);
		local.setOnGroundWithMovement(attachment.onGround, attachment.horizontalCollision, Vec3.ZERO);
		local.verticalCollision = attachment.verticalCollision;
		local.verticalCollisionBelow = attachment.verticalCollision && attachment.onGround;
		local.minorHorizontalCollision = attachment.minorHorizontalCollision;
		if (writeDelta) {
			Vec3 relative = pose.toWorldDir(attachment.velocity);
			local.setDeltaMovement(relative);
			attachment.lastWrittenDelta = relative;
		}
		local.resetFallDistance();
		applyWorldAngles(local, attachment, pose.rotation());
	}

	/** Regard monde (lacet, tangage, tête) dérivé du regard local : les lancers de rayon vanilla restent justes. */
	public static void applyWorldAngles(LocalPlayer local, ShipAttachment attachment, Quaterniondc rotation) {
		Vec3 view = AttachFrames.worldView(rotation, attachment.yaw, attachment.pitch);
		float yaw = AttachFrames.continuousYaw(local.getYRot(), AttachFrames.yawOf(view));
		float pitch = AttachFrames.pitchOf(view);
		local.setYRot(yaw);
		local.setXRot(pitch);
		local.setYHeadRot(yaw);
	}

	/** Souris (mixin M6) : le regard local tourne ; le regard monde est recalculé à l'image suivante. */
	public static boolean turn(LocalPlayer local, double dx, double dy) {
		ShipAttachment attachment = ShipAttachable.of(local);
		if (attachment == null) {
			return false;
		}
		attachment.yaw += (float) dx * 0.15F;
		attachment.pitch = Mth.clamp(attachment.pitch + (float) dy * 0.15F, -90.0F, 90.0F);
		return true;
	}

	/** Bruits de pas sur les blocs du vaisseau (vanilla les cherche dans le monde). */
	private static void playStepSound(LocalPlayer local, ShipBlockStorage storage, ShipAttachment attachment, ShipLocalMotion.Params params, Vec3 moved) {
		if (!attachment.onGround || local.isSilent() || local.isShiftKeyDown()) {
			return;
		}
		attachment.stepDistance += (float) moved.horizontalDistance() * 0.6F;
		if (attachment.stepDistance < attachment.nextStep) {
			return;
		}
		attachment.nextStep = attachment.stepDistance + 1.0F;
		BlockPos support = ShipLocalMotion.supportingBlock(storage, attachment.feet, params);
		if (support == null) {
			return;
		}
		BlockState state = storage.getBlockState(support);
		SoundType sound = state.getSoundType();
		local.playSound(sound.getStepSound(), sound.getVolume() * 0.15F, sound.getPitch());
	}

	// --- Attache ---------------------------------------------------------------------------------

	private static boolean canAttach(LocalPlayer local) {
		return isEligible(local) && !local.isFallFlying() && local.connection.hasClientLoaded()
			&& ClientPlayNetworking.canSend(ShipLocalMovePayload.TYPE);
	}

	/** Coque qui soulève le joueur par en dessous (contact par le dessus enregistré), et la sortie qui le poserait dessus. */
	private record Lift(ShipEntity ship, ShipTransform pose, HullPath.Exit exit) {
	}

	private static boolean isEligible(LocalPlayer local) {
		return local.isAlive() && !local.isSpectator() && !local.isPassenger() && !local.isSleeping();
	}

	/**
	 * Un vaisseau qui bouge chevauche le joueur local non attaché : poussé hors de la coque (au plus 2 blocs), par la sortie la plus
	 * courte qui n'entre dans aucun bloc du monde ni d'un vaisseau au repos et ne traverse pas la coque ({@link ShipPusher#exit} : la
	 * même qu'avant quand elle est libre ; coincé entre la coque et un mur, il sort par un côté libre, ou reste écrasé : huitième
	 * passage, comme le serveur). Si la coque le soulève par en dessous sur un vaisseau presque à plat et que
	 * l'attache est permise ({@code attachable}), compté comme un contact par le dessus (il s'y attache) : la poussée est rendue
	 * ({@link Lift}) et appliquée par l'appelant si l'attache échoue. Vaisseaux à la pose courante du client, celle qu'il annonce au
	 * serveur ({@link ClientHullView}), qui rejoue cette poussée.
	 */
	private static List<Lift> pushOutOfShips(LocalPlayer local, ShipManager ships, boolean attachable) {
		AABB box = local.getBoundingBox();
		if (!ships.anyIntersecting(box)) {
			crushes.clear();
			previousBox = box;
			return List.of();
		}
		List<Lift> lifts = List.of();
		List<ShipEntity> touched = ships.intersecting(box);
		// Ordre des identifiants, celui du rejeu du serveur (HullGuard#candidates) : deux coques qui poussent dans le même tick, même
		// résultat des deux côtés (neuvième passage, I-C).
		touched.sort(Comparator.comparingInt(ShipEntity::getId));
		crushes.keySet().removeIf(id -> touched.stream().noneMatch(ship -> ship.getId() == id));
		for (ShipEntity ship : touched) {
			if (ship.isUnreadable() || !(ship.getClientExtension() instanceof ClientShipState state)) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			// Apparu depuis moins d'une seconde chez ce client (imprimé, restauré, chargé), comme l'historique du serveur.
			boolean young = ship.tickCount < AttachSettings.hullAppearTicks;
			HullPath.Crush memory = crushes.get(ship.getId());
			if (memory == null) {
				// Touché à peine : la boîte d'avant la poussée précédente (aucune pour un vaisseau tout juste apparu : coincé).
				memory = new HullPath.Crush();
				memory.lastBox = young ? null : previousBox;
				crushes.put(ship.getId(), memory);
			}
			memory.appeared = young;
			// Preuve des formes changées (dixième passage, B-1) : cases agrandies depuis moins d'une seconde chez ce client.
			long now = local.level().getGameTime();
			memory.proof(ship.shapeChanges(), now - AttachSettings.hullChangeTicks, now);
			HullPath.Exit exit = ShipPusher.exit(local, ship, pose, state.previousTransform(), ClientHullView::poseOf, memory);
			if (exit == null) {
				continue;
			}
			if (attachable && exit.lifted() && pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y > AttachSettings.attachMaxTiltCos) {
				recordContact(ship, local.level().getGameTime());
				if (lifts.isEmpty()) {
					lifts = new ArrayList<>(1);
				}
				lifts.add(new Lift(ship, pose, exit));
			} else {
				ShipPusher.apply(local, ship, pose, exit);
			}
		}
		previousBox = local.getBoundingBox();
		return lifts;
	}

	/** Hors de la poussée (attaché, passager, aucun vaisseau) : mémoires de l'écrasement oubliées (dixième passage). */
	private static void forgetCrushes() {
		crushes.clear();
		previousBox = null;
	}

	/**
	 * Cherche un vaisseau qui porte le joueur : contact par le dessus (collisions), ou zone (pieds dans les limites
	 * locales, un bloc à moins de 2 blocs sous la boîte, inclinaison admise : {@link ShipLocalGravity#tiltAllowsAttach}). Le
	 * plus proche appui l'emporte. En jetpack, sans contact, la vitesse relative au vaisseau doit rester sous
	 * {@link SuitSettings#jetpackAttachMaxRelativeSpeed} : un vaisseau rapide qui traverse un joueur en vol stationnaire le
	 * pousse au lieu de l'avaler.
	 */
	private static @Nullable ShipAttachment tryAttach(LocalPlayer local, ShipManager ships) {
		long now = local.level().getGameTime();
		boolean jetpack = ClientSuit.jetpackEngaged(local);
		AABB search = searchBox(local, local.getDeltaMovement(), jetpack);
		ShipEntity best = null;
		double bestSupport = Double.MAX_VALUE;
		for (ShipEntity ship : ships.intersecting(search)) {
			if (ship.isUnreadable() || !(ship.getClientExtension() instanceof ClientShipState state) || Double.isNaN(state.playbackTick())) {
				continue;
			}
			boolean contact = ship.getId() == contactShipId && now - contactTick <= 1;
			if (!contact && ship.getId() == cooldownShipId && now < cooldownUntil) {
				continue;
			}
			if (!contact && jetpack) {
				Vec3 point = AttachFrames.pointVelocityPerTick(ship, state.currentTransform(), local.getEyePosition());
				double limit = SuitSettings.jetpackAttachMaxRelativeSpeed;
				if (local.getDeltaMovement().subtract(point).lengthSqr() > limit * limit) {
					continue;
				}
			}
			double support = contact ? 0.0 : zoneSupport(local, ship, state.currentTransform(), local.getDeltaMovement());
			if (support < bestSupport) {
				best = ship;
				bestSupport = support;
			}
		}
		return best == null ? null : attach(local, best, ((ClientShipState) best.getClientExtension()).currentTransform());
	}

	/**
	 * Vaisseau vers lequel transférer un joueur en l'air : il n'a plus d'appui sur le sien (rien à moins de 2 blocs
	 * dessous) et un autre vaisseau le porte selon le critère de zone. Null sinon.
	 */
	private static @Nullable ShipEntity transferTarget(LocalPlayer local, ShipManager ships, ShipEntity current, ShipAttachment attachment) {
		if (ships.size() < 2) {
			return null;
		}
		AABB box = AttachFrames.localBox(local, attachment.feet);
		if (ShipLocalCollider.supportDistance(current.getStorage(), box, AttachSettings.supportDistance) < AttachSettings.supportDistance) {
			return null;
		}
		// Vitesse monde : celle du vaisseau porteur, plus la vitesse relative.
		Vec3 velocity = local.getDeltaMovement();
		if (lastShip != null && lastShip.shipId == current.getId()) {
			velocity = velocity.add(AttachFrames.pointVelocityPerTick(lastShip.pose, lastShip.velocity, lastShip.angularVelocity, local.getEyePosition()));
		}
		ShipEntity best = null;
		double bestSupport = Double.MAX_VALUE;
		for (ShipEntity ship : ships.intersecting(searchBox(local, velocity, ClientSuit.jetpackEngaged(local)))) {
			if (ship == current || ship.isUnreadable() || !(ship.getClientExtension() instanceof ClientShipState state) || Double.isNaN(state.playbackTick())) {
				continue;
			}
			double support = zoneSupport(local, ship, state.currentTransform(), velocity);
			if (support < bestSupport) {
				best = ship;
				bestSupport = support;
			}
		}
		return best;
	}

	/**
	 * Où chercher un vaisseau qui porterait le joueur, de vitesse monde {@code velocity}. Le pont vers lequel le champ d'un vaisseau le fait
	 * tomber peut être de côté ou au-dessus : cherché aussi loin que sous lui, plus son pas de chute du tick ({@link #zoneSupport}).
	 */
	private static AABB searchBox(LocalPlayer local, Vec3 velocity, boolean jetpack) {
		AABB box = local.getBoundingBox().inflate(0.5, 2.0, 0.5);
		ShipFieldSum fields = jetpack ? null : EntityGravity.shipFields(local);
		ShipEntity puller = fields == null ? null : fields.strongest();
		if (puller == null) {
			return box;
		}
		Vec3 relative = velocity.subtract(AttachFrames.pointVelocityPerTick(puller, puller.getTransform(), local.getEyePosition()));
		Vec3 down = EntityGravity.felt(local).normalize();
		return box.expandTowards(down.scale(AttachSettings.supportDistance + Math.max(0.0, relative.dot(down))));
	}

	/**
	 * Distance d'appui si le joueur est dans la zone du vaisseau, sinon {@code Double.MAX_VALUE}. La zone s'arrête au bloc le plus haut,
	 * sauf au-dessus d'un pont très penché vers lequel le champ du vaisseau fait tomber le joueur (vitesse monde {@code velocity}) : il
	 * s'y attache au tick dont le pas l'amène à moins de {@link AttachSettings#fieldAttachReach} du pont, sans que l'œil bouge. Plus
	 * tard, debout dans le monde contre ce pont, ses pieds à bord seraient de l'autre côté : il devrait se redresser d'un coup.
	 */
	private static double zoneSupport(LocalPlayer local, ShipEntity ship, ShipTransform pose, Vec3 velocity) {
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return Double.MAX_VALUE;
		}
		Vec3 feet = AttachFrames.feetFromEye(pose, local.getEyePosition(), local.getEyeHeight());
		if (feet.x < bounds.minX || feet.x > bounds.maxX || feet.z < bounds.minZ || feet.z > bounds.maxZ
			|| feet.y < bounds.minY - 0.01) {
			return Double.MAX_VALUE;
		}
		boolean jetpack = ClientSuit.jetpackEngaged(local);
		double reach = AttachSettings.supportDistance;
		if (feet.y > bounds.maxY) {
			if (jetpack || local.getAbilities().flying || !ShipLocalGravity.pullsOntoDeck(ship, pose, local, feet)) {
				return Double.MAX_VALUE;
			}
			double fall = Math.max(0.0, -pose.toLocalDir(velocity.subtract(AttachFrames.pointVelocityPerTick(ship, pose, local.getEyePosition()))).y);
			if (feet.y - fall >= bounds.maxY + AttachSettings.fieldAttachReach) {
				return Double.MAX_VALUE;
			}
			reach += fall;
		}
		if (!jetpack && !ShipLocalGravity.tiltAllowsAttach(ship, pose, local, feet)) {
			return Double.MAX_VALUE;
		}
		if (local.getAbilities().flying || jetpack) {
			// Vol créatif ou jetpack : la zone suffit, sans appui (et, en jetpack, quelle que soit l'inclinaison).
			return AttachSettings.supportDistance;
		}
		// Pieds relevés jusqu'à une place libre, comme à l'attache : un joueur qui passe d'un vaisseau à l'autre peut avoir
		// les pieds légèrement enfoncés dans le pont d'arrivée, que la mesure d'appui ignorerait.
		Vec3 free = freeFeet(local, ship.getStorage(), feet);
		if (free == null) {
			return Double.MAX_VALUE;
		}
		double support = ShipLocalCollider.supportDistance(ship.getStorage(), AttachFrames.localBox(local, free), reach);
		return support < reach ? support + (free.y - feet.y) : Double.MAX_VALUE;
	}

	/**
	 * Attache le joueur : pieds locaux par ancrage à l'œil, relevés jusqu'à 0,6 bloc si la boîte est bloquée ; à défaut sous
	 * l'œil, au bas de la boîte qui touche le pont (joueur debout dans le monde contre un pont retourné : l'œil recule de
	 * 1,44 bloc) ; à défaut par ancrage aux pieds. Vitesse relative au point du vaisseau ; regard local. Null si aucune place libre.
	 */
	private static @Nullable ShipAttachment attach(LocalPlayer local, ShipEntity ship, ShipTransform pose) {
		ShipBlockStorage storage = ship.getStorage();
		double eyeHeight = local.getEyeHeight();
		Vec3 anchored = AttachFrames.feetFromEye(pose, local.getEyePosition(), eyeHeight);
		Vec3 feet = freeFeet(local, storage, anchored);
		if (feet == null) {
			feet = freeFeet(local, storage, AttachFrames.uprightFeet(local, pose, anchored));
		}
		if (feet == null) {
			feet = freeFeet(local, storage, pose.toLocal(local.position()));
		}
		if (feet == null) {
			return null;
		}
		Vec3 eye = AttachFrames.eyeWorld(pose, feet, eyeHeight);
		Vec3 relative = local.getDeltaMovement().subtract(AttachFrames.pointVelocityPerTick(ship, pose, eye));
		Vec3 look = AttachFrames.localView(pose.rotation(), local.getLookAngle());
		ShipAttachment attachment = new ShipAttachment(ship.getId(), ship.getUUID(), feet, AttachFrames.yawOf(look), AttachFrames.pitchOf(look));
		attachment.velocity = pose.toLocalDir(relative);
		attachment.onGround = ShipLocalCollider.supportDistance(storage, AttachFrames.localBox(local, feet), 0.01) < 1.0E-6;
		ShipAttachable.set(local, attachment);
		clientSeq++;
		cooldownShipId = -1;
		ClientSuit.clearReference();
		FreeOrientation.onAttached(ship.getId(), pose.rotation());
		SpaceCraft.LOGGER.debug("Attaché au vaisseau {} en {} (vitesse locale {})", ship.getId(), feet, attachment.velocity);
		return attachment;
	}

	private static @Nullable Vec3 freeFeet(LocalPlayer local, ShipBlockStorage storage, Vec3 feet) {
		for (int step = 0; step <= 12; step++) {
			Vec3 candidate = feet.add(0.0, step * 0.05, 0.0);
			if (ShipLocalCollider.isFree(storage, AttachFrames.localBox(local, candidate))) {
				return candidate;
			}
		}
		return null;
	}

	/**
	 * Détache le joueur en gardant son élan : position monde au point de la dernière pose, vitesse = vitesse du point
	 * du vaisseau + vitesse locale tournée. {@code announce} : détachement décidé par le client (annoncé au serveur au
	 * prochain envoi de position), sinon imposé par le serveur.
	 */
	private static void detach(LocalPlayer local, ShipAttachment attachment, @Nullable LastShip last, boolean announce) {
		ShipAttachable.set(local, null);
		FreeOrientation.onDetached(attachment.shipId, last != null ? last.pose.rotation() : null, local);
		double poseTick = Double.NaN;
		if (last != null) {
			double eyeHeight = local.getEyeHeight();
			Vec3 eye = AttachFrames.eyeWorld(last.pose, attachment.feet, eyeHeight);
			Vec3 pointVelocity = AttachFrames.pointVelocityPerTick(last.pose, last.velocity, last.angularVelocity, eye);
			local.setPos(eye.x, eye.y - eyeHeight, eye.z);
			local.setDeltaMovement(pointVelocity.add(last.pose.toWorldDir(attachment.velocity)));
			poseTick = last.poseTick;
			// En jetpack, les amortisseurs suivent désormais le vaisseau quitté s'il bouge (amortisseurs relatifs).
			ClientSuit.onDetached(local, attachment.shipId, pointVelocity);
		}
		local.setOnGround(false);
		cooldownShipId = attachment.shipId;
		cooldownUntil = local.level().getGameTime() + AttachSettings.reattachCooldown;
		if (announce) {
			clientSeq++;
			// Sans pose connue (vaisseau disparu côté client), la date courante : le serveur prendra sa pose la plus récente.
			double announcedTick = Double.isNaN(poseTick) ? local.level().getGameTime() : poseTick;
			pendingDetach = new ShipLocalMovePayload(clientSeq, serverSeqSeen, -1, announcedTick, attachment.feet,
				attachment.velocity, attachment.yaw, attachment.pitch, flags(local, attachment));
		}
		SpaceCraft.LOGGER.debug("Détaché du vaisseau {} ({}) en {}, vitesse {}", attachment.shipId, announce ? "client" : "serveur",
			local.position(), local.getDeltaMovement());
	}

	// --- Réseau ----------------------------------------------------------------------------------

	/** Mixin K1a, en tête de {@code LocalPlayer#aiStep} : une impulsion reçue (recul, explosion) entre dans la vitesse locale. */
	public static void absorbImpulses(LocalPlayer local) {
		ShipAttachment attachment = ShipAttachable.of(local);
		if (attachment == null) {
			return;
		}
		Vec3 delta = local.getDeltaMovement().subtract(attachment.lastWrittenDelta);
		ShipEntity ship = shipOf(local);
		if (delta.lengthSqr() > 1.0E-10 && ship != null) {
			ShipTransform pose = ((ClientShipState) ship.getClientExtension()).currentTransform();
			attachment.velocity = attachment.velocity.add(pose.toLocalDir(delta));
			attachment.lastWrittenDelta = local.getDeltaMovement();
		}
	}

	/** Résultat de {@link #sendPosition} pour le mixin K1b. */
	public enum Send {
		/** Laisser vanilla envoyer la position (non attaché, ou tick de détachement). */
		VANILLA,
		/** Attaché : position locale envoyée, vanilla annulé (le mixin envoie le sprint et la rotation). */
		ATTACHED
	}

	/** Mixin K1b, en tête de {@code LocalPlayer#sendPosition}. */
	public static Send sendPosition(LocalPlayer local) {
		ShipLocalMovePayload detach = pendingDetach;
		if (detach != null) {
			pendingDetach = null;
			send(new ShipLocalMovePayload(detach.clientSeq(), serverSeqSeen, -1, detach.poseTick(), detach.feet(), detach.velocity(), detach.yaw(),
				detach.pitch(), detach.flags()));
			// Poses vues des vaisseaux proches, juste avant la position vanilla (l'ordre de la connexion est garanti).
			ClientHullView.send(local);
			return Send.VANILLA;
		}
		ShipAttachment attachment = ShipAttachable.of(local);
		if (attachment == null) {
			if (resendState) {
				resendState = false;
				send(new ShipLocalMovePayload(clientSeq, serverSeqSeen, -1, 0.0, Vec3.ZERO, Vec3.ZERO, local.getYRot(), local.getXRot(), 0));
			}
			ClientHullView.send(local);
			return Send.VANILLA;
		}
		resendState = false;
		ShipEntity ship = shipOf(local);
		double poseTick = ship != null ? ((ClientShipState) ship.getClientExtension()).playbackTick() : 0.0;
		send(new ShipLocalMovePayload(clientSeq, serverSeqSeen, attachment.shipId, poseTick, attachment.feet, attachment.velocity, attachment.yaw,
			attachment.pitch, flags(local, attachment)));
		attachment.jumped = false;
		return Send.ATTACHED;
	}

	private static int flags(LocalPlayer local, ShipAttachment attachment) {
		int flags = 0;
		flags |= attachment.onGround ? ShipLocalMovePayload.ON_GROUND : 0;
		flags |= attachment.horizontalCollision ? ShipLocalMovePayload.HORIZONTAL_COLLISION : 0;
		flags |= attachment.minorHorizontalCollision ? ShipLocalMovePayload.MINOR_HORIZONTAL_COLLISION : 0;
		flags |= attachment.jumped ? ShipLocalMovePayload.JUMPED : 0;
		flags |= local.getAbilities().flying ? ShipLocalMovePayload.FLYING : 0;
		flags |= local.isShiftKeyDown() ? ShipLocalMovePayload.CROUCHING : 0;
		return flags;
	}

	private static void send(ShipLocalMovePayload payload) {
		if (ClientPlayNetworking.canSend(ShipLocalMovePayload.TYPE)) {
			ClientPlayNetworking.send(payload);
		}
	}

	/** Décision du serveur ; appliquée seulement si elle répond à notre séquence courante. */
	static void onState(Minecraft minecraft, ShipAttachStatePayload payload) {
		serverSeqSeen = Math.max(serverSeqSeen, payload.serverSeq());
		LocalPlayer local = minecraft.player;
		if (local == null) {
			return;
		}
		if (payload.ackClientSeq() != clientSeq) {
			// Nous avons changé d'état depuis : le serveur jugeait un état périmé. On lui réémet l'état courant.
			resendState = true;
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(local);
		switch (payload.kind()) {
			case CONFIRM -> {
			}
			case REJECT, FORCED_DETACH -> {
				if (payload.kind() == ShipAttachStatePayload.Kind.REJECT) {
					rejectionsReceived++;
				} else {
					forcedDetachesReceived++;
				}
				frozen = false;
				pendingServerAttach = null;
				if (attachment != null) {
					LastShip last = lastShip != null && lastShip.shipId == attachment.shipId ? lastShip : null;
					detach(local, attachment, last, false);
				}
			}
			case CORRECTION -> {
				correctionsReceived++;
				if (attachment != null && attachment.shipId == payload.shipId()) {
					attachment.feet = payload.feet();
					attachment.prevFeet = payload.feet();
					attachment.curFeet = payload.feet();
					attachment.velocity = Vec3.ZERO;
				}
			}
			case SERVER_ATTACH -> {
				frozen = false;
				applyServerAttach(local, payload);
			}
			case PENDING -> {
				frozen = true;
				restoresReceived++;
			}
			case RELEASE -> frozen = false;
		}
	}

	/** Attache imposée par le serveur ; mise en attente si le vaisseau n'est pas encore connu (contenu en route). */
	private static void applyServerAttach(LocalPlayer local, ShipAttachStatePayload payload) {
		ShipEntity ship = ShipManager.get(local.level()).byId(payload.shipId());
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state) || Double.isNaN(state.playbackTick())) {
			if (pendingServerAttach != payload) {
				pendingServerAttach = payload;
				pendingServerAttachTick = local.level().getGameTime();
			} else if (local.level().getGameTime() - pendingServerAttachTick > PENDING_SERVER_ATTACH_TICKS) {
				SpaceCraft.LOGGER.warn("Attache imposée au vaisseau {} abandonnée : vaisseau inconnu du client", payload.shipId());
				pendingServerAttach = null;
			}
			return;
		}
		pendingServerAttach = null;
		ShipAttachment attachment = new ShipAttachment(ship.getId(), ship.getUUID(), payload.feet(), payload.yaw(), payload.pitch());
		ShipAttachable.set(local, attachment);
		FreeOrientation.onServerAttach(ship.getId(), payload.yaw(), payload.pitch());
		place(local, attachment, state.currentTransform(), true);
		local.setOldPosAndRot();
	}
}
