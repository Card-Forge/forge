package forge.ai.simulation;

import forge.ai.ComputerUtilMana;
import forge.ai.RunawayLoop;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostTap;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

/**
 * Panoptic Mirror and every permanent like it, with an extra-turn spell in the hand.
 * <p>
 * Recognised by what the cards do, not by their names:
 * <ul>
 * <li>the <b>imprinter</b> is an activated ability of a permanent of the AI's that exiles an instant or sorcery card with mana
 * value X from the hand, imprinting it, for X and a tap, and nothing else;</li>
 * <li>the permanent also has an upkeep trigger of its controller that casts a copy of the imprinted card without paying its
 * mana cost;</li>
 * <li>the <b>spell</b> is an instant or sorcery in the AI's hand whose only effect is an extra turn after this one (Time Walk,
 * Time Warp, Temporal Manipulation, Nexus of Fate; not one that skips the untap step, sets up a delayed trigger (Final Fortune loses the
 * game) or costs more than
 * mana).</li>
 * </ul>
 * The imprint costs what the spell would cost to cast, and every upkeep that follows is a free copy of it: an extra turn, with
 * its own upkeep, so another copy. The cheapest such spell the mana can pay is imprinted, once, in the AI's main phase; the
 * imprint is then steered to it (the other spells of the same mana value stay in the hand).
 */
public final class ImprintTurnPlan {
    private ImprintTurnPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty()
                || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        if (ph.is(PhaseType.MAIN2)) {
            final SpellAbility copy = copy(ai, candidates, approve);
            if (copy != null) {
                return copy;
            }
        }
        for (final SpellAbility sa : candidates) {
            if (sa == null || !isImprinter(ai, sa)) {
                continue;
            }
            final Card host = sa.getHostCard();
            if (host.isTapped() || holdsATurn(host)) {
                continue;
            }
            final Card spell = cheapestTurn(ai, ComputerUtilMana.getAvailableManaEstimate(ai));
            if (spell == null) {
                continue;
            }
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            sa.setXManaCostPaid(spell.getCMC());
            if (approve.test(sa)) {
                VetoLog.note(ai, "imprint-turn | " + host.getName() + " imprints " + spell.getName() + " for " + spell.getCMC());
                return sa;
            }
            sa.setXManaCostPaid(null);
        }
        return null;
    }

    // the copy ability of a permanent with an extra turn exiled (Elite Arcanist), used in the second main phase
    private static SpellAbility copy(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        for (final SpellAbility sa : candidates) {
            if (sa == null || !isCopier(ai, sa)) {
                continue;
            }
            final Card host = sa.getHostCard();
            if (!exilesATurn(host) || RunawayLoop.exceeded(sa, 4)) {
                continue;
            }
            if (!tapReady(sa)) {
                continue; // this one cannot be tapped yet, another copier may be ready
            }
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            if (approve.test(sa)) {
                VetoLog.note(ai, "imprint-turn | " + host.getName() + " copies the extra turn it holds");
                return sa;
            }
        }
        return null;
    }

    // a tap in the cost needs the permanent untapped and, for a creature, not summoning sick
    private static boolean tapReady(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostTap && (host.isTapped() || host.isCreature() && host.isSick())) {
                return false;
            }
        }
        return true;
    }

    // an extra-turn spell exiled with the permanent, imprinted on it or remembered by it
    private static boolean exilesATurn(final Card host) {
        for (final Card c : host.getImprintedCards()) {
            if (c.isInZone(ZoneType.Exile) && isTurnSpell(c)) {
                return true;
            }
        }
        for (final Object o : host.getRemembered()) {
            if (o instanceof Card && ((Card) o).isInZone(ZoneType.Exile) && isTurnSpell((Card) o)) {
                return true;
            }
        }
        return false;
    }

    // an ability that casts a copy of the card exiled with the permanent for free, paid with mana and a tap alone (Elite Arcanist)
    static boolean isCopier(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null || !ai.equals(host.getController()) || !host.isInZone(ZoneType.Battlefield) || !sa.isActivatedAbility()
                || sa.getApi() != ApiType.Play || !"True".equals(sa.getParam("CopyCard"))
                || !"True".equals(sa.getParam("WithoutManaCost")) || sa.getPayCosts() == null) {
            return false;
        }
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (!(part instanceof CostPartMana) && !(part instanceof CostTap)) {
                return false;
            }
        }
        return true;
    }

    /** Whether the permanent has a copy ability of the kind that {@link #isCopier} describes. */
    private static boolean hasCopier(final Player ai, final Card host) {
        for (final SpellAbility sa : host.getSpellAbilities()) {
            if (isCopier(ai, sa)) {
                return true;
            }
        }
        return false;
    }

    /** The card for the imprint, when the ability is one of the imprinters and an extra-turn spell is among the cards offered. */
    public static Card pick(final Player ai, final SpellAbility sa, final List<ZoneType> origin, final ZoneType destination,
                            final Iterable<Card> options) {
        if (ai == null || sa == null || destination != ZoneType.Exile || !origin.contains(ZoneType.Hand)
                || !isImprinter(ai, sa) && !exilesOnEntry(ai, sa)) {
            return null;
        }
        for (final Card c : options) {
            if (isTurnSpell(c)) {
                return c;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ recognition

    /**
     * "When this enters, you may exile an instant card from your hand" on a permanent of the AI's with a copy ability: the
     * card it keeps is the one copied every turn.
     */
    private static boolean exilesOnEntry(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return host != null && ai.equals(host.getController()) && sa.getApi() == ApiType.ChangeZone
                && "Hand".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination"))
                && String.valueOf(sa.getParam("ChangeType")).contains("Instant") && hasCopier(ai, host);
    }

    /** Whether an extra-turn spell is imprinted on the permanent already. */
    private static boolean holdsATurn(final Card host) {
        for (final Card c : host.getImprintedCards()) {
            if (isTurnSpell(c)) {
                return true;
            }
        }
        return false;
    }

    /** The cheapest extra-turn spell in the hand that the mana can pay, or null. */
    private static Card cheapestTurn(final Player ai, final int mana) {
        Card best = null;
        for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
            if (isTurnSpell(c) && c.getCMC() >= 1 && c.getCMC() <= mana && (best == null || c.getCMC() < best.getCMC())) {
                best = c;
            }
        }
        return best;
    }

    /** An instant or sorcery whose only effect is an extra turn for its caster (the exile of itself is allowed). */
    static boolean isTurnSpell(final Card c) {
        if (c == null || !(c.isInstant() || c.isSorcery())) {
            return false;
        }
        try {
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (!sa.isSpell() || sa.getApi() != ApiType.AddTurn) {
                    continue;
                }
                if (sa.hasParam("SkipUntap") || sa.hasParam("ExtraTurnDelayedTrigger") || sa.costHasManaX() || sa.getPayCosts() == null) {
                    return false;
                }
                for (final String key : sa.getMapParams().keySet()) {
                    if (key.startsWith("Condition")) {
                        return false; // Seedtime: an extra turn only if an opponent cast a blue spell
                    }
                }
                for (final CostPart part : sa.getPayCosts().getCostParts()) {
                    if (!(part instanceof CostPartMana)) {
                        return false; // a life payment or a sacrifice
                    }
                }
                for (SpellAbility sub = sa.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
                    if (sub.getApi() != ApiType.ChangeZone || !"Stack".equals(sub.getParam("Origin"))) {
                        return false; // anything else it does is not looked at: the spell is not a plain extra turn
                    }
                }
                return true;
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }

    /**
     * An activated ability of a permanent of the AI's that imprints an instant or sorcery with mana value X from the hand for X
     * and a tap, on a permanent that copies the imprinted card for free at its controller's upkeep.
     */
    static boolean isImprinter(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null || !ai.equals(host.getController()) || !host.isInZone(ZoneType.Battlefield) || !sa.isActivatedAbility()
                || sa.getApi() != ApiType.ChangeZone || !"True".equals(sa.getParam("Imprint"))
                || !"Hand".equals(sa.getParam("Origin")) || !"Exile".equals(sa.getParam("Destination"))
                || sa.getPayCosts() == null || !sa.costHasManaX()) {
            return false;
        }
        final String type = String.valueOf(sa.getParam("ChangeType"));
        if (!type.contains("Instant") && !type.contains("Sorcery") || !type.contains("cmcEQX")) {
            return false;
        }
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (!(part instanceof CostPartMana) && !(part instanceof CostTap)) {
                return false;
            }
        }
        return copiesAtUpkeep(host);
    }

    private static boolean copiesAtUpkeep(final Card host) {
        try {
            for (final Trigger t : host.getTriggers()) {
                if (!"Phase".equals(t.getParam("Mode")) || !"Upkeep".equals(t.getParam("Phase"))
                        || !"You".equals(t.getParam("ValidPlayer"))) {
                    continue;
                }
                for (SpellAbility sa = t.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
                    if (sa.getApi() == ApiType.Play && "True".equals(sa.getParam("CopyCard"))
                            && "True".equals(sa.getParam("WithoutManaCost"))) {
                        return true;
                    }
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }
}
