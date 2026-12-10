package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.zone.ZoneType;

/**
 * Graveyard resources relevant to inexpensive self-mill. Evaluated from the current position so that
 * cards leaving the library or graveyard, including in simulated games, immediately change the result.
 */
public final class GraveyardPlan {
    private GraveyardPlan() {}

    public static boolean isSafeCantrip(final Player ai, final SpellAbility sa) {
        final SpellAbility draw = sa.getSubAbility();
        if (!sa.isSpell() || sa.getMaxTargets() != 1 || !sa.canTarget(ai)
                || draw == null || draw.getApi() != ApiType.Draw || draw.usesTargeting()
                || draw.getSubAbility() != null
                || draw.hasParam("Defined") && !"You".equals(draw.getParam("Defined"))
                || sa.hasParam("Destination") && !"Graveyard".equals(sa.getParam("Destination"))
                || !sa.hasParam("NumCards") || !sa.getParam("NumCards").matches("[0-9]+")
                || !draw.getParamOrDefault("NumCards", "1").matches("[0-9]+")) {
            return false;
        }
        final int amount = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("NumCards"), sa);
        final int draws = AbilityUtils.calculateAmount(sa.getHostCard(), draw.getParamOrDefault("NumCards", "1"), draw);
        return amount > 0 && draws > 0
                && (long) ai.getCardsIn(ZoneType.Library).size() - amount - draws >= 10;
    }

    public static boolean wantsFuel(final Player ai) {
        for (ZoneType zone : new ZoneType[] { ZoneType.Hand, ZoneType.Library }) {
            for (Card card : ai.getCardsIn(zone)) {
                if (card.hasKeyword(Keyword.DELVE) || countsOwnSpells(card)
                        || zone == ZoneType.Library && (card.hasKeyword(Keyword.DREDGE)
                        || card.hasKeyword(Keyword.FLASHBACK) || card.hasKeyword(Keyword.ESCAPE))) {
                    return true;
                }
            }
        }
        return hasEscapeFuelPayoff(ai);
    }

    public static boolean hasEscapeFuelPayoff(final Player player) {
        for (Card card : player.getCardsIn(ZoneType.Graveyard)) {
            if (card.hasKeyword(Keyword.ESCAPE)) {
                return true;
            }
        }
        return false;
    }

    private static boolean countsOwnSpells(final Card card) {
        for (StaticAbility ability : card.getStaticAbilities()) {
            if (ability.getMode().contains(StaticAbilityMode.ReduceCost) && ability.hasParam("Amount")) {
                final String count = ability.getSVar(ability.getParam("Amount"));
                if (count.startsWith("Count$ValidGraveyard ") && count.contains("Instant.YouOwn")
                        && count.contains("Sorcery.YouOwn")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Bounded score for fuel with a usable payoff, not the value of the graveyard in isolation. */
    public static int fuelValue(final Player ai) {
        boolean spellsMatter = false;
        boolean delve = false;
        for (ZoneType zone : new ZoneType[] { ZoneType.Hand, ZoneType.Library }) {
            for (Card card : ai.getCardsIn(zone)) {
                spellsMatter |= countsOwnSpells(card);
                delve |= card.hasKeyword(Keyword.DELVE);
            }
        }
        int spells = 0;
        int cards = 0;
        int reusable = 0;
        for (Card card : ai.getCardsIn(ZoneType.Graveyard)) {
            cards++;
            if (card.isInstant() || card.isSorcery()) {
                spells++;
            }
            if (card.hasKeyword(Keyword.FLASHBACK) || card.hasKeyword(Keyword.DREDGE)
                    || card.hasKeyword(Keyword.ESCAPE)) {
                reusable++;
            }
        }
        return (spellsMatter ? Math.min(spells, 6) * 20 : 0)
                + (delve ? Math.min(cards, 6) * 15 : 0) + Math.min(reusable, 3) * 12;
    }
}
