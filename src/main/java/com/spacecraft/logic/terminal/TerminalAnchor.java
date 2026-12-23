package com.spacecraft.logic.terminal;

import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.GridKey;
import com.spacecraft.seat.SeatSession;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Point d'accès d'un terminal de grille (P9_DESIGN §6.8) : bloc de grille visé à l'ouverture (valide tant qu'il est à
 * portée), ou siège de commande où le joueur est assis, à bord ou sur une grille du monde (valide tant qu'il y reste). La
 * construction affichée est celle de la grille de l'ancre, résolue à chaque usage.
 *
 * <p>{@code remote} : ancre assise d'une session distante (commande à distance d'un drone, REMOTE_CONTROL_DESIGN), valide tant
 * que la session dure sur ce drone. Comme dans Space Engineers (D13) : pas d'inventaire à distance. Depuis une telle ancre,
 * « Configurer… » n'ouvre que l'écran de configuration générique, et l'accès du terminal ne vaut pas pour le menu propre d'un
 * bloc (conteneur, machine : {@code RemoteAccess#allowsOwnMenu}) ; réglages, noms, marche/arrêt et barre d'outils restent
 * permis (revue du lot 2, B-1).
 */
public record TerminalAnchor(GridKey grid, BlockPos pos, boolean seated, boolean remote) {
	public TerminalAnchor {
		pos = pos.immutable();
	}

	/** Ancre d'un joueur sur place (bloc visé, ou siège où son corps est assis). */
	public TerminalAnchor(GridKey grid, BlockPos pos, boolean seated) {
		this(grid, pos, seated, false);
	}

	/** Contexte courant de la grille de l'ancre, ou null. */
	public @Nullable GridContext resolve(ServerLevel level) {
		return grid.resolve(level);
	}

	/** L'accès est-il encore valide pour ce joueur (assis au même siège, ou ancre à portée) ? */
	public boolean isValid(ServerPlayer player) {
		if (!player.isAlive() || !(player.level() instanceof ServerLevel level)) {
			return false;
		}
		if (seated) {
			return matches(SeatSession.of(player));
		}
		GridContext context = resolve(level);
		return context != null && !context.getBlockState(pos).isAir() && context.canInteract(player, pos);
	}

	/**
	 * Ancre assise de ce siège occupé ? À bord : même vaisseau (le joueur peut changer de poste, la barre suit) ; sur une grille du
	 * monde : même siège. Une ancre distante ne vaut que pour un poste distant, et inversement.
	 */
	public boolean matches(@Nullable SeatSession session) {
		if (!seated || session == null || session.remote() != remote) {
			return false;
		}
		return session.onShip() ? session.gridKey().equals(grid) : grid instanceof GridKey.World world
			&& world.dimension().equals(session.context().level().dimension()) && pos.equals(session.seat());
	}
}
