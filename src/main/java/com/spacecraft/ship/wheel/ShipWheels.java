package com.spacecraft.ship.wheel;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Roues d'un vaisseau, état serveur tenu par {@link WheelService} (WHEELS_DESIGN, lot R2). Un par {@code ShipEntity}.
 *
 * <ul>
 *   <li><b>Ses roues</b> : les block entities de suspension de son hôte, relues quand l'ensemble des block entities change
 *       ({@code ShipBlockEntityHost#version}), et leur signature (état du bloc : taille, face de montage, palier ; réglages ;
 *       marche) comparée à chaque lecture : tout changement incrémente {@link #revision()} (compteur de configuration) et refait
 *       l'union de leurs volumes balayés ({@link #localBounds}, repère du vaisseau). La gêne par les blocs du vaisseau (avertissement)
 *       est recalculée quand son stockage change ({@code ShipBlockStorage#modificationCount}), sans toucher à la révision : un
 *       indicateur de charge de batterie ne doit pas refaire les roues.</li>
 *   <li><b>Le corps dont il est le repère</b> : jeu de roues ({@link WheelSet}) posé sur son {@code CollisionBody}, refait quand
 *       les parties du corps, la révision d'une partie ou le membre de commande changent ; commandes du tick ; chevauchement des
 *       volumes balayés entre roues.</li>
 * </ul>
 * Pas d'état sur le client (aucun hôte de block entities) : le client reçoit les roues par {@code ShipWheelsPayload} (lot R3,
 * {@link WheelService#syncPayload}).
 */
public final class ShipWheels {
	private static final BlockState[] NO_STATES = new BlockState[0];
	private static final WheelParams[] NO_PARAMS = new WheelParams[0];

	// --- Roues du vaisseau ---------------------------------------------------------------------------------
	private int hostVersion = Integer.MIN_VALUE;
	private boolean hostLoaded;
	final List<WheelSuspensionBlockEntity> blocks = new ArrayList<>();
	private BlockState[] states = NO_STATES;
	private WheelParams[] params = NO_PARAMS;
	private boolean[] working = new boolean[0];
	/** Roue physique (palier opérationnel) : elle porte, freine et compte dans les bornes ; sinon, simple bloc. */
	boolean[] physical = new boolean[0];
	/** Volume balayé gêné par un bloc du vaisseau (avertissement seulement). */
	boolean[] obstructed = new boolean[0];
	private int revision;
	private @Nullable ShipBlockStorage obstructionStorage;
	private long obstructionModCount = Long.MIN_VALUE;
	private int obstructionRevision = Integer.MIN_VALUE;
	/** Union des volumes balayés des roues physiques (repère du vaisseau), ou null sans roue physique. */
	private double @Nullable [] localBounds;

	// --- Corps dont ce vaisseau est le repère -----------------------------------------------------------------
	List<CollisionBody.Part> bodyParts = List.of();
	int[] bodyRevisions = new int[0];
	@Nullable ShipEntity bodyCommander;
	@Nullable WheelSet bodySet;
	/** Par roue du jeu : block entity, vaisseau qui la porte, indice dans ses roues, chevauchement avec une autre roue. */
	WheelSuspensionBlockEntity[] bodyBlocks = new WheelSuspensionBlockEntity[0];
	ShipWheels[] bodyOwners = new ShipWheels[0];
	int[] bodyOwnIndex = new int[0];
	boolean[] bodyOverlap = new boolean[0];
	/** Commandes posées au tick {@link #preparedTick} sur le jeu {@link #preparedSet}, facteur d'énergie de ce tick. */
	long preparedTick = Long.MIN_VALUE;
	@Nullable WheelSet preparedSet;
	double energy;
	/** Trop de roues pour un corps : signalé une fois. */
	boolean overflowWarned;
	/** Le dernier jeu refait a repris une roue au sol de l'ancien ({@code WheelSet#carryOver}). */
	boolean carriedTouching;

	// --- Diffusion aux clients (lot R3, ShipWheelsPayload) ------------------------------------------------------
	/** Révision diffusée aux joueurs qui suivent le vaisseau (0 : aucune, un vaisseau sans roue n'envoie jamais rien). */
	int sentRevision;
	/** Tick serveur de la dernière diffusion (au plus deux par seconde). */
	long sentTick = Long.MIN_VALUE;

	/**
	 * Relit les roues du vaisseau si besoin (hôte serveur chargé seulement : la lecture ne force jamais le chargement des block
	 * entities) ; renvoie la révision courante.
	 */
	public int refresh(ShipEntity ship) {
		ShipBlockEntityHost host = ship.level().isClientSide() || ship.isUnreadable() ? null : ship.existingBlockEntityHost();
		boolean loaded = host != null && host.isLoaded();
		boolean changed = false;
		if (!loaded) {
			if (!blocks.isEmpty()) {
				blocks.clear();
				resize(0);
				changed = true;
			}
			hostLoaded = false;
			hostVersion = Integer.MIN_VALUE;
		} else if (!hostLoaded || host.version() != hostVersion) {
			hostLoaded = true;
			hostVersion = host.version();
			List<WheelSuspensionBlockEntity> found = new ArrayList<>();
			for (SEBlockEntity blockEntity : host.blockEntities()) {
				if (blockEntity instanceof WheelSuspensionBlockEntity wheel) {
					found.add(wheel);
				}
			}
			// Mêmes block entities (identité) : rien à refaire ; un vaisseau sans roue ne change jamais de révision.
			if (!found.equals(blocks)) {
				blocks.clear();
				blocks.addAll(found);
				resize(blocks.size());
				changed = true;
			}
		}
		for (int i = 0; i < blocks.size(); i++) {
			WheelSuspensionBlockEntity wheel = blocks.get(i);
			BlockState state = wheel.getBlockState();
			WheelParams current = wheel.params();
			boolean on = wheel.isWorking();
			if (state != states[i] || current != params[i] || on != working[i]) {
				states[i] = state;
				params[i] = current;
				working[i] = on;
				physical[i] = BuildStage.isOperational(state);
				changed = true;
			}
		}
		if (changed) {
			revision++;
			localBounds = bounds();
			// Bornes monde du vaisseau changées sans invalidation de sa pose : l'index spatial des vaisseaux les relit (audit 5.H1).
			ShipManager.markMoved(ship);
		}
		refreshObstruction(ship);
		return revision;
	}

	private void resize(int size) {
		states = new BlockState[size];
		params = new WheelParams[size];
		working = new boolean[size];
		physical = new boolean[size];
		obstructed = new boolean[size];
		obstructionRevision = Integer.MIN_VALUE;
	}

	/** Révision des roues (compteur de configuration) à la dernière lecture. */
	public int revision() {
		return revision;
	}

	/** Roues (blocs de suspension) à bord à la dernière lecture, physiques ou non. */
	public int count() {
		return blocks.size();
	}

	/** Union des volumes balayés des roues physiques à la dernière lecture (repère du vaisseau), ou null. Ne pas modifier. */
	public double @Nullable [] localBounds() {
		return localBounds;
	}

	private double @Nullable [] bounds() {
		double[] union = null;
		double[] box = new double[6];
		for (int i = 0; i < blocks.size(); i++) {
			if (!physical[i]) {
				continue;
			}
			WheelGeometry.sweptBox(WheelService.localSpec(blocks.get(i)), box);
			if (union == null) {
				union = box.clone();
			} else {
				for (int k = 0; k < 3; k++) {
					union[k] = Math.min(union[k], box[k]);
					union[k + 3] = Math.max(union[k + 3], box[k + 3]);
				}
			}
		}
		return union;
	}

	/** Gêne de chaque roue par les blocs du vaisseau, refaite quand le stockage ou les roues changent. */
	private void refreshObstruction(ShipEntity ship) {
		ShipBlockStorage storage = ship.getStorage();
		if (storage == obstructionStorage && storage.modificationCount() == obstructionModCount && revision == obstructionRevision) {
			return;
		}
		obstructionStorage = storage;
		obstructionModCount = storage.modificationCount();
		obstructionRevision = revision;
		Arrays.fill(obstructed, false);
		WheelGeometry.Occupancy occupied = (x, y, z) -> {
			BlockState state = storage.getBlockState(x, y, z);
			return !state.isAir() && !ForceFieldBlock.is(state);
		};
		for (int i = 0; i < blocks.size(); i++) {
			if (physical[i]) {
				obstructed[i] = WheelGeometry.obstructed(WheelService.localSpec(blocks.get(i)), occupied);
				if (obstructed[i]) {
					// Avertissement visible tout de suite au terminal et à l'écran (la physique le reprend à chaque tick simulé).
					blocks.get(i).setReportedState(WheelSuspensionBlockEntity.WheelState.OBSTRUCTED);
				}
			}
		}
	}
}
