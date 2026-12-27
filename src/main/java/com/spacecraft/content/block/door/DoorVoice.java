package com.spacecraft.content.block.door;

import com.spacecraft.grid.GridContext;
import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * Bloc de porte qui peut porter le son de son groupe : <b>un seul par groupe</b>, sinon une porte de soixante blocs jouerait soixante
 * fois le même fichier au même tick (autant de paquets, de canaux audio, et un son bien trop fort). Élu à chaque ordre
 * ({@link DoorGroups#setTarget}, {@link HangarShutterGroups}), ou à la première annonce d'un bloc que personne n'a commandé depuis sa
 * création : rechargé, assemblé ou désassemblé en pleine course.
 */
public interface DoorVoice {
	/** Résultat d'une élection : ce bloc joue-t-il les sons de son groupe ? */
	void setVoice(boolean voice);

	BlockPos gridPos();

	/** Un bloc hors service ne bouge pas : il ne parle pas pour les autres. */
	boolean isWorking();

	/** Ce bloc a-t-il annoncé la course en cours ? */
	boolean speaking();

	/** Ce bloc est-il loin de sa cible ? Un bloc déjà arrivé ne parle pas pour ceux qui bougent. */
	boolean moving(GridContext context);

	/**
	 * Élit le bloc qui parle parmi ceux qui bougent : celui qui parlait déjà s'il y en a un (un ordre donné en route ne change pas de
	 * bouche : le client suit la porte par le bloc annoncé), sinon le plus proche du centre du groupe, sinon la plus petite position. Le
	 * résultat ne dépend pas de l'ordre de la liste, donc pas du bloc d'où part l'ordre.
	 */
	static void elect(GridContext context, List<? extends DoorVoice> doors) {
		long x = 0;
		long y = 0;
		long z = 0;
		for (DoorVoice door : doors) {
			x += door.gridPos().getX();
			y += door.gridPos().getY();
			z += door.gridPos().getZ();
		}
		DoorVoice best = null;
		int bestRank = 0;
		long bestDistance = 0;
		for (DoorVoice door : doors) {
			BlockPos pos = door.gridPos();
			int rank = !door.isWorking() || !door.moving(context) ? 2 : door.speaking() ? 0 : 1;
			// Distance au centre multipliée par le nombre de blocs : des entiers, donc des égalités exactes.
			long dx = (long) pos.getX() * doors.size() - x;
			long dy = (long) pos.getY() * doors.size() - y;
			long dz = (long) pos.getZ() * doors.size() - z;
			long distance = dx * dx + dy * dy + dz * dz;
			if (best == null || rank < bestRank || rank == bestRank
				&& (distance < bestDistance || distance == bestDistance && pos.compareTo(best.gridPos()) < 0)) {
				best = door;
				bestRank = rank;
				bestDistance = distance;
			}
		}
		for (DoorVoice door : doors) {
			door.setVoice(door == best);
		}
	}
}
