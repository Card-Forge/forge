package forge.ai.simulation;

import forge.ai.RunawayLoop;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.keyword.Keyword;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

/**
 * Flicker loops that go round a creature which untaps lands as it enters (Peregrine Drake: five, Palinchron: seven).
 * <ul>
 * <li><b>Deadeye Navigator.</b> Paired with such a creature, both have "{1}{U}: exile this creature, then return it".
 * Every flicker costs two and gives back up to five lands.</li>
 * <li><b>Ghostly Flicker.</b> With a creature that returns an instant from the graveyard as it enters (Archaeomancer,
 * Mnemonic Wall) next to the untapper, Ghostly Flicker ({2}{U}) flickers both, and the Archaeomancer brings the
 * Flicker back to the hand: three for up to five lands, round and round.</li>
 * </ul>
 * <b>Net.</b> The loop is gone round only when the lands it untaps are more than what the flicker costs, with every land
 * tapped for mana before: so the lands are floated one by one into the pool first, then the flicker is paid from the pool,
 * and the lands that come back are tapped again. Only with something to spend the mana on, and only until the pool holds
 * what the hand costs (the Flicker itself is not counted: it is part of the loop).
 */
public final class FlickerLoopPlan {
    private static final int LIMIT = 80;

    private FlickerLoopPlan() {
    }

    /** The mana a permanent makes for a tap alone, if that is two or more and it is no creature or land (a Gilded Lotus), else 0. */
    private static int manaOf(final Card c) {
        if (c.isCreature() || c.isLand()) {
            return 0;
        }
        int best = 0;
        try {
            for (final SpellAbility sa : c.getManaAbilities()) {
                if (sa.getPayCosts() == null || !sa.getPayCosts().hasTapCost() || sa.getPayCosts().hasManaCost()
                        || sa.getPayCosts().getCostParts().size() != 1) {
                    continue;
                }
                best = Math.max(best, Integer.parseInt(sa.getParamOrDefault("Amount", "1")));
            }
        } catch (final RuntimeException e) {
            return 0;
        }
        return best >= 2 ? best : 0;
    }

    /** The AI's permanent that makes several mana for a tap alone (a Gilded Lotus): what an untapping creature untaps, or null. */
    public static Card lotus(final Player ai) {
        Card best = null;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (manaOf(c) > (best == null ? 0 : manaOf(best))) {
                best = c;
            }
        }
        return best;
    }

    /** Whether the creature untaps a permanent of its controller's as it enters (the mode of a Deceiver Exarch or a Pestermite). */
    public static boolean untapsAPermanent(final Card c) {
        try {
            for (final Trigger t : c.getTriggers()) {
                if (!"ChangesZone".equals(t.getParam("Mode")) || !"Battlefield".equals(t.getParam("Destination"))
                        || !"Card.Self".equals(t.getParam("ValidCard"))) {
                    continue;
                }
                final SpellAbility sa = t.ensureAbility();
                if (sa == null) {
                    continue;
                }
                if (sa.getApi() == ApiType.Untap && untapsNonLand(sa.getParam("UntapType"), sa.getParam("ValidTgts"))) {
                    return true;
                }
                if (sa.getApi() == ApiType.TapOrUntap && untapsNonLand(null, sa.getParam("ValidTgts"))) {
                    return true; // Pestermite: tap or untap target permanent
                }
                if (sa.getApi() == ApiType.GainControl && sa.hasParam("Untap") && untapsNonLand(null, sa.getParam("ValidTgts"))) {
                    return true; // Zealous Conscripts: untap target permanent and gain control of it
                }
                if (sa.getApi() == ApiType.Charm && sa.hasParam("Choices")) {
                    for (final String name : sa.getParam("Choices").split(",")) {
                        final String sv = c.getSVar(name.trim());
                        if (sv.startsWith("DB$ Untap") && sv.contains("ValidTgts$") && !sv.contains("ValidTgts$ Land")) {
                            return true;
                        }
                    }
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }

    private static boolean untapsNonLand(final String type, final String tgts) {
        return tgts != null && !"Land".equals(type) && !tgts.startsWith("Land");
    }

    /** The mana of the AI's big mana source that this creature untaps as it enters, or 0 (three for an Exarch next to a Gilded Lotus). */
    public static int untapsMana(final Card c) {
        if (c == null || c.getController() == null || !c.isCreature()) {
            return 0;
        }
        final Card source = lotus(c.getController());
        return source != null && untapsAPermanent(c) ? manaOf(source) : 0;
    }

    /** The creature's ability that exiles it and returns it ("{1}{U}: exile this creature, then return it" of a Deadeye Navigator pair). */
    private static SpellAbility selfFlicker(final Card c) {
        for (final SpellAbility sa : c.getSpellAbilities()) {
            if (sa.isActivatedAbility() && sa.getApi() == ApiType.ChangeZone && "Exile".equals(sa.getParam("Destination"))
                    && !sa.usesTargeting() && "Self".equals(sa.getParam("Defined"))) {
                return sa;
            }
        }
        return null;
    }

    /** Whether a creature that untaps a big mana source as it enters can flicker itself: more mana back than the flicker costs, round and round. */
    public static boolean lotusLoop(final Player ai) {
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            final SpellAbility flick = untapsMana(c) > 0 ? selfFlicker(c) : null;
            if (flick != null && flick.getPayCosts().getTotalMana().getCMC() < untapsMana(c)) {
                return true;
            }
        }
        return false;
    }

    /** The first colour (a MagicColor mask) that the flicker costs, or 0 when it costs only generic mana. */
    private static byte colorOf(final SpellAbility flick) {
        if (flick == null || flick.getPayCosts() == null) {
            return 0;
        }
        for (final forge.card.mana.ManaCostShard shard : flick.getPayCosts().getTotalMana()) {
            if (shard.getColorMask() != 0) {
                return (byte) shard.getColorMask();
            }
        }
        return 0;
    }

    /** The colour (a MagicColor mask) of the flicker's cost, which the big mana source should make, or 0. */
    public static byte flickerColor(final Player ai) {
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            final SpellAbility flick = untapsMana(c) > 0 ? selfFlicker(c) : null;
            if (flick != null) {
                return colorOf(flick);
            }
        }
        return 0;
    }

    /** The lands the creature untaps as it enters (three mana for a Deceiver Exarch with a Gilded Lotus), or 0. */
    static int untaps(final Card c) {
        if (untapsMana(c) > 0) {
            return untapsMana(c);
        }
        int best = 0;
        try {
            for (final Trigger t : c.getTriggers()) {
                if (!"ChangesZone".equals(t.getParam("Mode")) || !"Battlefield".equals(t.getParam("Destination"))
                        || !"Card.Self".equals(t.getParam("ValidCard"))) {
                    continue;
                }
                final SpellAbility sa = t.ensureAbility();
                if (sa != null && sa.getApi() == ApiType.Untap && "Land".equals(sa.getParam("UntapType"))) {
                    best = Math.max(best, Integer.parseInt(sa.getParamOrDefault("Amount", "1")));
                }
            }
        } catch (final RuntimeException e) {
            return 0;
        }
        return best;
    }

    private static boolean returnsInstant(final Card c) {
        return c.getName().equals("Archaeomancer") || c.getName().equals("Mnemonic Wall");
    }

    /**
     * What the enter trigger of a creature (a Pestermite, an Exarch, a Breaching Hippocamp...) should untap: the big mana
     * source when the creature can flicker itself (the Lotus loop), or else a tapped permanent of the AI's that makes hasty
     * copies of a creature (Kiki-Jiki, a creature with Splinter Twin): each copy that enters untaps it, and it copies
     * again. Null when the creature untaps nothing, or there is nothing worth it.
     */
    public static Card untapGoal(final Player ai, final Card host) {
        if (ai == null || host == null) {
            return null;
        }
        if (untapsMana(host) > 0 && (lotusLoop(ai) || pairsAgain(ai, host))) {
            return lotus(ai);
        }
        if (untapsAPermanent(host)) {
            for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
                if (c.isTapped() && forge.ai.ability.TapOrUntapAi.isCopyEngine(c)) {
                    return c;
                }
            }
        }
        return null;
    }

    /** The permanent that the trigger of a creature that has just entered should untap (see {@link #untapGoal}), or null. */
    public static Card untapTarget(final Player ai, final SpellAbility sa) {
        return untapGoal(ai, sa == null ? null : sa.getHostCard());
    }

    /**
     * Whether the card makes a hasty copy of a creature for a tap: Kiki-Jiki's own ability, or the ability that Splinter
     * Twin gives to the creature it enchants (the card in the library has only the static ability that grants it).
     */
    public static boolean hastyCopier(final Card c) {
        if (c == null) {
            return false;
        }
        for (final SpellAbility sa : c.getSpellAbilities()) {
            if (sa.isActivatedAbility() && sa.getApi() == ApiType.CopyPermanent && sa.hasParam("AtEOT")
                    && sa.getParamOrDefault("AddKeywords", "").contains("Haste")
                    && sa.getPayCosts() != null && sa.getPayCosts().hasTapCost()) {
                return true;
            }
        }
        try {
            for (final forge.game.staticability.StaticAbility st : c.getStaticAbilities()) {
                final String granted = st.getParamOrDefault("AddAbility", "");
                for (final String name : granted.split(" & ")) {
                    final String sv = c.getSVar(name.trim());
                    if (sv.startsWith("AB$ CopyPermanent") && sv.contains("AddKeywords$ Haste") && sv.contains("AtEOT$")
                            && sv.contains("Cost$ T")) {
                        return true;
                    }
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }

    /** Whether the creature's enter trigger exiles another creature of its controller's and returns it (Restoration Angel, Felidar Guardian). */
    public static boolean flickersAnother(final Card c) {
        try {
            for (final Trigger t : c.getTriggers()) {
                if (!"ChangesZone".equals(t.getParam("Mode")) || !"Battlefield".equals(t.getParam("Destination"))
                        || !"Card.Self".equals(t.getParam("ValidCard"))) {
                    continue;
                }
                boolean exiles = false;
                boolean returns = false;
                for (SpellAbility sa = t.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
                    if (sa.getApi() != ApiType.ChangeZone) {
                        continue;
                    }
                    exiles |= "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination"))
                            && String.valueOf(sa.getParam("ValidTgts")).contains("YouCtrl");
                    returns |= "Battlefield".equals(sa.getParam("Destination"));
                }
                if (exiles && returns) {
                    return true;
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }

    /**
     * Whether the creature, which has just come back and is not paired yet, can be paired again with a creature that gives both
     * a flicker cheaper than what the untap gets back. Its enters trigger is aimed, and may resolve, before the soulbond one.
     */
    private static boolean pairsAgain(final Player ai, final Card host) {
        if (!host.isInPlay() || host.isPaired()) {
            return false;
        }
        for (final Card c : ai.getCreaturesInPlay()) {
            if (c.equals(host) || c.isPaired() || !c.hasKeyword(Keyword.SOULBOND)) {
                continue;
            }
            for (final StaticAbility st : c.getStaticAbilities()) {
                final String name = st.getParam("AddAbility");
                final String sv = name == null ? "" : c.getSVar(name);
                if (sv.startsWith("AB$ ChangeZone") && sv.contains("Defined$ Self") && sv.contains("Destination$ Exile")
                        && cmc(AbilityFactory.getAbility(sv, c)) < untapsMana(host)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int cmc(final SpellAbility sa) {
        return sa.getPayCosts() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty()
                || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        Card untapper = null;
        int lands = 0;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c.isCreature() && untaps(c) > lands) {
                untapper = c;
                lands = untaps(c);
            }
        }
        if (untapper == null) {
            return null;
        }
        final SpellAbility finish = fireball(ai, candidates, approve);
        if (finish != null) {
            return finish;
        }
        final boolean flickerSpell = LoopRunner.inHand(ai, "Ghostly Flicker");
        final int goal = ManaLoopPlan.goal(ai, flickerSpell ? "Ghostly Flicker" : null);
        if (goal <= 0 || ai.getManaPool().totalMana() >= goal) {
            return null;
        }
        final SpellAbility flick = flicker(ai, candidates, untapper, flickerSpell);
        if (flick == null) {
            return null;
        }
        final int cost = cmc(flick);
        if (lands <= cost) {
            return null; // the lands that come back do not pay for the flicker
        }
        final byte color = colorOf(flick);
        final SpellAbility float1 = float1(ai, candidates, approve, color);
        if (float1 != null) {
            return float1;
        }
        if (ai.getManaPool().totalMana() >= cost && (color == 0 || ai.getManaPool().getAmountOfColor(color) >= 1)
                && !RunawayLoop.exceeded(flick, LIMIT)) {
            flick.setActivatingPlayer(ai);
            if (approve.test(flick)) {
                VetoLog.note(ai, "flicker-loop | " + untapper.getName() + " back for " + lands + " lands, pool "
                        + ai.getManaPool().totalMana() + " of " + goal);
                return flick;
            }
        }
        return null;
    }

    /** The flicker: Deadeye's ability on the untapper, or Ghostly Flicker aimed at the untapper and its partner. */
    private static SpellAbility flicker(final Player ai, final List<SpellAbility> candidates, final Card untapper,
                                        final boolean spell) {
        if (!spell) {
            for (final SpellAbility sa : candidates) {
                if (sa != null && sa.getHostCard() == untapper && sa.isActivatedAbility() && sa.getApi() == ApiType.ChangeZone
                        && "Exile".equals(sa.getParam("Destination")) && !sa.usesTargeting()) {
                    return sa;
                }
            }
            return null;
        }
        Card partner = null;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c != untapper && c.isCreature() && returnsInstant(c)) {
                partner = c;
            }
        }
        final SpellAbility sa = LoopRunner.castFromHand(ai, candidates, "Ghostly Flicker");
        if (partner == null || sa == null) {
            return null;
        }
        sa.setActivatingPlayer(ai);
        sa.resetTargets();
        if (!sa.canTarget(untapper) || !sa.canTarget(partner)) {
            return null;
        }
        sa.getTargets().add(untapper);
        sa.getTargets().add(partner);
        return sa;
    }

    /** A spell of X damage from hand (a Fireball), the pool paying for X, once the pool is enough to finish an opponent. */
    private static SpellAbility fireball(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final int pool = ai.getManaPool().totalMana();
        if (pool < 1) {
            return null;
        }
        for (final Player opp : ai.getOpponents()) {
            if (opp.getLife() <= 0 || opp.getLife() > pool) {
                continue;
            }
            final SpellAbility sa = xDamageSpell(ai, candidates);
            if (sa == null) {
                return null;
            }
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            if (LoopRunner.aimedAtPlayer(ai, sa, opp) == null) {
                return null;
            }
            sa.setXManaCostPaid(Math.min(pool, opp.getLife()));
            if (!approve.test(sa)) {
                return null;
            }
            VetoLog.note(ai, "flicker-loop | X damage spell for " + opp.getLife() + " from a pool of " + pool);
            return sa;
        }
        return null;
    }

    private static SpellAbility xDamageSpell(final Player ai, final List<SpellAbility> candidates) {
        for (final SpellAbility sa : candidates) {
            final Card host = sa == null ? null : sa.getHostCard();
            if (host != null && sa.isSpell() && !sa.isLandAbility() && host.isInZone(ZoneType.Hand) && ai.equals(host.getController())
                    && sa.getApi() == ApiType.DealDamage && sa.costHasManaX() && sa.usesTargeting()) {
                return sa;
            }
        }
        return null;
    }

    /** One untapped land into the pool, the flicker's colour first while the pool has none of it. */
    private static SpellAbility float1(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve,
                                       final byte color) {
        final boolean needBlue = color != 0 && ai.getManaPool().getAmountOfColor(color) < 1;
        if (lotusLoop(ai) && !lotus(ai).isTapped()) {
            for (final SpellAbility sa : candidates) {
                if (sa != null && sa.getHostCard() == lotus(ai) && sa.isManaAbility()) {
                    sa.setActivatingPlayer(ai);
                    if (approve.test(sa)) {
                        return sa;
                    }
                }
            }
        }
        SpellAbility any = null;
        for (final SpellAbility sa : candidates) {
            final Card host = sa == null ? null : sa.getHostCard();
            if (host == null || !sa.isManaAbility() || !host.isLand() || host.isTapped() || !ai.equals(host.getController())
                    || !host.isInZone(ZoneType.Battlefield)) {
                continue;
            }
            sa.setActivatingPlayer(ai);
            if (!approve.test(sa)) {
                continue;
            }
            if (needBlue && (ManaConversion.producedColors(sa) & color) != 0) {
                return sa;
            }
            if (any == null) {
                any = sa;
            }
        }
        return any;
    }
}
