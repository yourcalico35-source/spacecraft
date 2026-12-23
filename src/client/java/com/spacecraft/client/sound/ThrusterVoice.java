package com.spacecraft.client.sound;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.thrust.sound.ThrusterAcoustics;
import com.spacecraft.ship.thrust.sound.ThrusterSoundGate;
import net.minecraft.client.sounds.SoundEngine;
import org.jspecify.annotations.Nullable;

/**
 * Une voix du mixeur des propulseurs (THRUSTER_SOUNDS_DESIGN §4.2 à §4.5) : un vaisseau, une famille, une taille. Elle porte sa porte de
 * démarrage et d'arrêt, l'évaluation du tick (S, régime, barycentre), les volumes visés, les valeurs lissées que recopient ses
 * instances et ses instances de boucle :
 * <ul>
 *   <li>la normale, placée au proxy de panoramique ;</li>
 *   <li>la coque ({@code _vacuum}), relative à l'auditeur, en (0, 0, 0), seulement pour une voix d'appartenance ;</li>
 *   <li>l'ancienne normale d'un recalage, qui fond vers 0 en {@code RESYNC_TICKS} ticks.</li>
 * </ul>
 * Écrite par {@link ThrusterSounds} au tick du niveau, lue par les instances à leur tick, plus tard dans le même tick client (même fil).
 * Privée au paquet.
 */
final class ThrusterVoice {
	/** Indice de la voix ({@link ThrusterAcoustics#voice}). */
	final int index;
	final ThrusterType type;
	final boolean large;
	final ThrusterSoundGate gate;

	// --- Évaluation du tick -----------------------------------------------------------------------------------------
	/** Poussée S en petits propulseurs et régime des directions actives. */
	double sum;
	double regime;
	/** Barycentre des bouches, repère local du vaisseau. */
	double localX;
	double localY;
	double localZ;
	/** Barycentre en monde : pose courante avant la sélection, pose de mi-tick pour un vaisseau retenu (lu par les tests). */
	double worldX;
	double worldY;
	double worldZ;
	/** Vraie distance à l'auditeur (blocs), celle du volume ; +∞ si elle n'a pas été calculée à ce tick. */
	double distance = Double.POSITIVE_INFINITY;
	/** Volume de la poussée, {@code V(S)}, avant distance et poids. */
	double volume;
	/** Poids de l'air des deux variantes (§4.3), communs aux voix du vaisseau, à chaque tick ; suivis par les sons ponctuels. */
	double normalWeight;
	double hullWeight;
	/** Volumes visés des deux variantes. */
	double normalTarget;
	double hullTarget;
	double pitchTarget = 1.0;
	/** La voix a reçu ses instances de boucle à ce tick (sélection et budget). */
	boolean allocated;
	/** Son ponctuel signalé par la porte à ce tick. */
	ThrusterSoundGate.Event event = ThrusterSoundGate.Event.NONE;

	// --- Valeurs lissées, recopiées par les instances --------------------------------------------------------------------
	double normalVolume;
	double hullVolume;
	double pitch = 1.0;
	/** Proxy de panoramique (monde) : même direction que le barycentre, à 16 blocs au moins de l'auditeur. */
	double panX;
	double panY;
	double panZ;

	// --- Instances de boucle ---------------------------------------------------------------------------------------------
	@Nullable ThrusterLoopSound normal;
	@Nullable ThrusterLoopSound hull;
	/** Ancienne normale d'un recalage, qui fond vers 0 (null hors recalage). */
	@Nullable ThrusterLoopSound fading;
	/** Ticks écoulés du recalage en cours (0 : aucun). */
	int resyncTicks;
	/** Ticks consécutifs sous le niveau de relâche. */
	int quietTicks;
	/** Premier tick d'un nouvel essai après un démarrage refusé. */
	long retryAt = Long.MIN_VALUE;
	/** Dernier résultat du moteur pour un démarrage de boucle (normale, ou paire), et pour un son ponctuel (lectures des tests). */
	SoundEngine.@Nullable PlayResult lastLoopResult;
	SoundEngine.@Nullable PlayResult lastOneShotResult;
	/** La voix n'existe plus (vaisseau absent, nettoyage) : toutes ses instances, ponctuelles comprises, s'arrêtent à leur tick. */
	boolean dropped;

	ThrusterVoice(int index) {
		this.index = index;
		this.type = ThrusterAcoustics.type(index);
		this.large = ThrusterAcoustics.large(index);
		this.gate = new ThrusterSoundGate(type);
	}

	/** La voix a au moins une instance de boucle vivante. */
	boolean hasLoops() {
		return normal != null || hull != null || fading != null;
	}
}
