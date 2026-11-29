package forge.ai;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import forge.card.MagicColor;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Which lands are worth most to an AI that holds or controls a card that counts the basic land types among its lands
 * (Domain: Leyline Binding, Tribal Flames), see #13125.
 * <p>
 * A new basic land type is worth something, but not everything: a land that makes the colour that a spell in hand is
 * waiting for is worth more than a land that only adds a type, and a land that does both is worth the most. So a land is
 * scored on both, and the lands that score less are left out.
 */
public final class DomainLands {
    /** What a new basic land type is worth to the AI. */
    private static final int TYPE = 2;
    /** What a colour is worth that a spell in hand needs and that no land of the AI makes, if the spell could be cast soon. */
    private static final int COLOUR_NOW = 4;
    /** The same for a spell that is too expensive for now. */
    private static final int COLOUR_LATER = 1;
    /** The most spells that count for one colour, so that a hand full of one colour does not outweigh everything. */
    private static final int MAX_SPELLS = 2;

    private DomainLands() {
    }

    /** Whether the card counts the basic land types among its controller's lands. */
    public static boolean usesDomain(final Card c) {
        for (final String value : c.getSVars().values()) {
            if (value.startsWith("Count$Domain")) {
                return true;
            }
        }
        return false;
    }

    /** Whether the AI holds or controls a card that wants basic land types it does not have yet. */
    public static boolean wantsNewBasicLandTypes(final Player ai) {
        for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
            if (!c.isLand() && usesDomain(c)) {
                return true;
            }
        }
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (usesDomain(c)) {
                return true;
            }
        }
        return false;
    }

    /** The basic land types of the lands the AI controls and, if asked, of those it holds (it is about to play them). */
    public static Set<String> basicLandTypes(final Player ai, final boolean includeHand) {
        final Set<String> types = new HashSet<>();
        for (final Card land : includeHand ? ai.getCardsIn(ZoneType.Battlefield, ZoneType.Hand) : ai.getCardsIn(ZoneType.Battlefield)) {
            if (land.isLand()) {
                addBasicLandTypes(land, types);
            }
        }
        return types;
    }

    private static void addBasicLandTypes(final Card land, final Set<String> types) {
        for (final String type : land.getType().getLandTypes()) {
            if (MagicColor.Constant.BASIC_LANDS.contains(type)) {
                types.add(type);
            }
        }
    }

    /** How many basic land types the land adds to those given. */
    public static int newBasicLandTypes(final Card land, final Set<String> have) {
        final Set<String> types = new HashSet<>();
        addBasicLandTypes(land, types);
        types.removeAll(have);
        return types.size();
    }

    /** The colours the land makes, as a colour mask. */
    private static byte coloursOf(final Card land) {
        byte colours = 0;
        for (final SpellAbility m : land.getManaAbilities()) {
            for (final byte colour : MagicColor.WUBRG) {
                if (m.canProduce(MagicColor.toShortString(colour))) {
                    colours |= colour;
                }
            }
        }
        return colours;
    }

    /**
     * With a Domain card in hand or in play, only the best of the lands stay on the list, the best being the ones that add
     * the most basic land types and make the colours that the spells in hand need. Lands in hand count as lands the AI
     * makes mana with, they are about to be played. The list is returned as it is when it holds more than lands, when the
     * AI has no use for Domain or when no land is better than the others: the usual choice (the colour it has the least
     * of, a dual land before a basic) is then made among what is left.
     */
    public static List<Card> bestFetch(final Player ai, final List<Card> candidates) {
        if (candidates.size() < 2 || !wantsNewBasicLandTypes(ai)) {
            return candidates;
        }
        for (final Card c : candidates) {
            if (!c.isLand()) {
                return candidates;
            }
        }
        final Set<String> have = basicLandTypes(ai, true);
        byte produced = 0;
        for (final Card land : ai.getCardsIn(ZoneType.Battlefield, ZoneType.Hand)) {
            if (land.isLand()) {
                produced |= coloursOf(land);
            }
        }
        final int soon = ai.getLandsInPlay().size() + 2; // the mana value of a spell that is within reach
        final int[] now = new int[MagicColor.WUBRG.length], later = new int[MagicColor.WUBRG.length];
        for (final Card spell : ai.getCardsIn(ZoneType.Hand)) {
            final ManaCost cost = spell.getManaCost();
            if (spell.isLand() || cost == null || cost.isNoCost()) {
                continue;
            }
            for (final ManaCostShard shard : cost) {
                final byte mask = shard.getColorMask();
                if (Integer.bitCount(mask) != 1) {
                    continue; // generic, or hybrid: any of its colours will do
                }
                for (int i = 0; i < MagicColor.WUBRG.length; i++) {
                    if ((mask & MagicColor.WUBRG[i]) != 0 && (produced & MagicColor.WUBRG[i]) == 0) {
                        (cost.getCMC() <= soon ? now : later)[i]++;
                    }
                }
            }
        }
        int best = Integer.MIN_VALUE;
        int worst = Integer.MAX_VALUE;
        final int[] scores = new int[candidates.size()];
        for (int k = 0; k < scores.length; k++) {
            final Card land = candidates.get(k);
            int score = TYPE * newBasicLandTypes(land, have);
            final byte colours = coloursOf(land);
            for (int i = 0; i < MagicColor.WUBRG.length; i++) {
                if ((colours & MagicColor.WUBRG[i]) != 0) {
                    score += COLOUR_NOW * Math.min(now[i], MAX_SPELLS) + COLOUR_LATER * Math.min(later[i], MAX_SPELLS);
                }
            }
            scores[k] = score;
            best = Math.max(best, score);
            worst = Math.min(worst, score);
        }
        if (best == worst) {
            return candidates;
        }
        final List<Card> narrowed = new ArrayList<>();
        for (int k = 0; k < scores.length; k++) {
            if (scores[k] == best) {
                narrowed.add(candidates.get(k));
            }
        }
        return narrowed;
    }
}
