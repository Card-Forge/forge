package forge.game.staticability;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

public class StaticAbilityCantDraw {

    public static boolean canDrawThisAmount(final Player player, int startAmount) {
        if (startAmount <= 0) {
            return true;
        }
        return startAmount <= canDrawAmount(player, startAmount);
    }
    public static int canDrawAmount(final Player player, int startAmount) {
        return canDrawAmount(player, startAmount, player.getNumDrawnThisTurn());
    }

    /** Estimate a draw with an explicit turn count without modifying the player. */
    public static int canDrawAmount(final Player player, int startAmount, int alreadyDrawn) {
        int amount = startAmount;
        if (startAmount <= 0)
            return 0;
        final Game game = player.getGame();
        for (final Card ca : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final StaticAbility stAb : ca.getStaticAbilities()) {
                if (!stAb.checkConditions(StaticAbilityMode.CantDraw)) {
                    continue;
                }
                amount = applyCantDrawAmountAbility(stAb, player, amount, alreadyDrawn);
            }
        }
        return amount;
    }

    public static int applyCantDrawAmountAbility(final StaticAbility stAb, final Player player, int amount) {
        return applyCantDrawAmountAbility(stAb, player, amount, player.getNumDrawnThisTurn());
    }

    private static int applyCantDrawAmountAbility(final StaticAbility stAb, final Player player, int amount,
            int alreadyDrawn) {
        if (!stAb.matchesValidParam("ValidPlayer", player)) {
            return amount;
        }
        int limit = Integer.parseInt(stAb.getParamOrDefault("DrawLimit", "0"));
        return Math.min(Math.max(limit - alreadyDrawn, 0), amount);
    }
}
