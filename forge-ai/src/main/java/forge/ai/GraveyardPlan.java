package forge.ai;

import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import forge.card.CardType;
import forge.game.ability.AbilityUtils;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.ability.AbilityKey;
import forge.game.CardTraitBase;
import forge.game.GameActionUtil;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CardUtil;
import forge.game.cost.Cost;
import forge.game.cost.CostExile;
import forge.game.cost.CostCollectEvidence;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.keyword.KeywordWithCostInterface;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityCondition;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Graveyard resources relevant to inexpensive self-mill. Evaluated from the current position so that
 * cards leaving the library or graveyard, including in simulated games, immediately change the result.
 */
public final class GraveyardPlan {
    private static final int VARIABLE_EVIDENCE_FUEL_CAP = 12;
    private static final int RESERVE_FUEL = 1;

    private GraveyardPlan() {}

    public static boolean isSafeSelfMillCantrip(final Player ai, final SpellAbility sa) {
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

    /** What the player's graveyard is for, read once from the zones where each kind of payoff does its work. */
    private static final class Payoffs {
        boolean spellCount;
        boolean delve;
        int spellThreshold;
        int delveThreshold;
        boolean escape;
        boolean delirium;
        boolean threshold;
        boolean spellMastery;
        boolean undergrowth;
        boolean descend;
        int descendThreshold;
        boolean scalingDescend;
        boolean graveyardReanimation;
        boolean leavingGraveyard;
        final List<EvidencePayoff> collectEvidence = new ArrayList<>();

        Payoffs(final Player player, final boolean includePrivateZones) {
            final ZoneType[] zones = includePrivateZones
                    ? new ZoneType[] { ZoneType.Hand, ZoneType.Library, ZoneType.Battlefield }
                    : new ZoneType[] { ZoneType.Battlefield };
            for (ZoneType zone : zones) {
                for (Card card : player.getCardsIn(zone)) {
                    addCollectEvidencePayoffs(card, collectEvidence);
                    if (zone != ZoneType.Battlefield) {
                        final boolean countsSpells = countsOwnSpells(card);
                        spellCount = spellCount || countsSpells;
                        delve = delve || card.hasKeyword(Keyword.DELVE);
                        if (countsSpells) {
                            spellThreshold = Math.max(spellThreshold, card.getManaCost().getGenericCost());
                        }
                        if (card.hasKeyword(Keyword.DELVE)) {
                            delveThreshold = Math.max(delveThreshold, card.getManaCost().getGenericCost());
                        }
                        graveyardReanimation = graveyardReanimation || hasReanimationEffect(card);
                    }
                    if (zone == ZoneType.Battlefield) {
                        delirium = delirium || hasLiveBattlefieldCondition(card, "Delirium");
                        threshold = threshold || hasLiveBattlefieldCondition(card, "Threshold");
                        leavingGraveyard = leavingGraveyard || hasLeavingGraveyardTrigger(card);
                        graveyardReanimation = graveyardReanimation || hasReanimationEffect(card);
                    } else {
                        delirium = delirium || hasCondition(card, "Delirium");
                        threshold = threshold || hasCondition(card, "Threshold");
                    }
                    spellMastery = spellMastery || hasSpellMastery(card);
                    undergrowth = undergrowth || hasUndergrowth(card);
                    descend = descend || hasDescend(card);
                    final int threshold = descendThreshold(card);
                    descendThreshold = Math.max(descendThreshold, threshold);
                    scalingDescend |= threshold == 0 && hasDescend(card);
                }
            }
            for (Card card : player.getCardsIn(ZoneType.Graveyard)) {
                if (card.hasKeyword(Keyword.FLASHBACK) || card.hasKeyword(Keyword.ESCAPE)
                        || card.hasKeyword(Keyword.JUMP_START) || card.hasKeyword(Keyword.RETRACE)) {
                    delirium = delirium || hasCondition(card, "Delirium");
                    threshold = threshold || hasCondition(card, "Threshold");
                }
                for (Trigger trigger : card.getTriggers()) {
                    if (trigger.getActiveZone() != null && trigger.getActiveZone().contains(ZoneType.Graveyard)) {
                        delirium = delirium || hasCondition(trigger, "Delirium");
                        threshold = threshold || hasCondition(trigger, "Threshold");
                    }
                }
                for (SpellAbility ability : card.getSpellAbilities()) {
                    if (ability.isActivatedAbility() && ability.getRestrictions() != null
                            && (ability.getRestrictions().getZone() == ZoneType.Graveyard
                            || "Graveyard".equals(ability.getParam("AdditionalActivationZone")))) {
                        delirium = delirium || hasCondition(ability, "Delirium");
                        threshold = threshold || hasCondition(ability, "Threshold");
                    }
                }
            }
            escape = hasEscapeFuelPayoff(player);
        }

        boolean any(final Player player, final CardCollectionView reachable, final SpellAbility mill) {
            if (reachable.isEmpty()) {
                return false;
            }
            final boolean hasSpells = reachable.stream().anyMatch(card -> card.isInstant() || card.isSorcery());
            final boolean hasCreatures = CardLists.count(reachable, CardPredicates.CREATURES) > 0;
            final Card spell = mill.getHostCard();
            final boolean spellReaches = spell.getOwner() == player
                    && canReachGraveyard(player, spell, ZoneType.Stack, false);
            final int spellCountNow = CardLists.filter(player.getCardsIn(ZoneType.Graveyard),
                    card -> card.isInstant() || card.isSorcery()).size()
                    + (spellReaches && (spell.isInstant() || spell.isSorcery()) ? 1 : 0);
            final int cardsNow = player.getCardsIn(ZoneType.Graveyard).size() + (spellReaches ? 1 : 0);
            return spellCount && hasSpells && spellCountNow < spellThreshold + RESERVE_FUEL
                    || delve && cardsNow < delveThreshold + RESERVE_FUEL
                    || escape && canAdvanceEscape(player, reachable, spellReaches ? spell : null)
                    || reachable.stream().anyMatch(card -> hasReusableGraveyardValue(player, card, () -> reachable))
                    || spellMastery && hasSpells && canAdvanceSpellMastery(player)
                    || undergrowth && hasCreatures
                    || descend && canAdvanceDescend(player, reachable, descendThreshold, scalingDescend)
                    || graveyardReanimation && hasCreatures
                    || canAdvanceEvidence(player, reachable, mill, collectEvidence)
                    || leavingGraveyard && canUseLeavingGraveyardPayoff(player, true)
                    || delirium && canAdvanceDelirium(player, reachable) || threshold && !player.hasThreshold();
        }
    }

    private static boolean canAdvanceDelirium(final Player player, final CardCollectionView reachable) {
        final CardCollection cards = new CardCollection(player.getCardsIn(ZoneType.Graveyard));
        final int currentValue = cardTypeFuelValue(cards, 4, 10);
        for (Card card : reachable) {
            cards.add(card);
            final int newValue = cardTypeFuelValue(cards, 4, 10);
            cards.remove(card);
            if (newValue > currentValue) {
                return true;
            }
        }
        return false;
    }

    private static boolean canAdvanceSpellMastery(final Player player) {
        final int current = CardLists.filter(player.getCardsIn(ZoneType.Graveyard),
                card -> card.isInstant() || card.isSorcery()).size();
        return current < 2;
    }

    private static boolean canAdvanceDescend(final Player player, final CardCollectionView reachable,
            final int threshold, final boolean scaling) {
        final int current = CardLists.filter(player.getCardsIn(ZoneType.Graveyard),
                CardPredicates.PERMANENTS).size();
        final int cap = descendCap(threshold, scaling);
        if (current >= cap + RESERVE_FUEL) {
            return false;
        }
        for (Card card : reachable) {
            if (card.isPermanent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean canUseLeavingGraveyardPayoff(final Player player, final boolean includePrivateZones) {
        if (player.getCardsIn(ZoneType.Graveyard).isEmpty()) {
            return false;
        }
        final ZoneType[] zones = includePrivateZones
                ? new ZoneType[] { ZoneType.Hand, ZoneType.Battlefield }
                : new ZoneType[] { ZoneType.Battlefield };
        for (ZoneType zone : zones) {
            for (Card card : player.getCardsIn(zone)) {
                for (SpellAbility ability : card.getSpellAbilities()) {
                    if (zone == ZoneType.Hand && !ability.isSpell()
                            || zone == ZoneType.Battlefield && !ability.isActivatedAbility()) {
                        continue;
                    }
                    for (SpellAbility sub = ability; sub != null; sub = sub.getSubAbility()) {
                        if (ComputerUtilAbility.isZoneChange(sub, ZoneType.Graveyard, ZoneType.Exile)
                                || ComputerUtilAbility.isZoneChange(sub, ZoneType.Graveyard, ZoneType.Hand)
                                || ComputerUtilAbility.isZoneChange(sub, ZoneType.Graveyard, ZoneType.Battlefield)) {
                            SpellAbility copy = sub.copy(player);
                            if (!copy.usesTargeting() || player.getCardsIn(ZoneType.Graveyard).stream()
                                    .anyMatch(copy::canTarget)) {
                                return true;
                            }
                        }
                    }
                    if (ability.getPayCosts() != null) {
                        for (CostPart part : ability.getPayCosts().getCostParts()) {
                            if (part instanceof CostCollectEvidence
                                    || part instanceof CostExile
                                    && ((CostExile) part).getFrom().contains(ZoneType.Graveyard)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Whether the player has a payoff that can benefit from more cards in the graveyard. */
    public static boolean wantsFuel(final Player ai, final SpellAbility mill) {
        return new Payoffs(ai, true).any(ai, reachableLibrary(ai), mill);
    }

    private static CardCollection reachableLibrary(final Player ai) {
        final CardCollection reachable = new CardCollection();
        for (Card card : ai.getCardsIn(ZoneType.Library)) {
            if (canReachGraveyard(ai, card, ZoneType.Library, false)) {
                reachable.add(card);
            }
        }
        return reachable;
    }

    /** Whether visible cards give an opponent a reason to want a larger graveyard. */
    public static boolean hasVisibleFuelPayoff(final Player player) {
        final Payoffs payoffs = new Payoffs(player, false);
        return (payoffs.escape && escapeNeedsFuel(player)
                || payoffs.delirium && cardTypeFuelValue(player.getCardsIn(ZoneType.Graveyard), 4, 10) < 4 * 10 + 10 / 4
                || payoffs.threshold && !player.hasThreshold()
                || payoffs.spellMastery || payoffs.undergrowth
                || payoffs.descend && CardLists.count(player.getCardsIn(ZoneType.Graveyard),
                        CardPredicates.PERMANENTS) < descendCap(payoffs.descendThreshold, payoffs.scalingDescend)
                        + RESERVE_FUEL
                || payoffs.graveyardReanimation || evidenceNeedsFuel(player, payoffs.collectEvidence)
                || payoffs.leavingGraveyard && canUseLeavingGraveyardPayoff(player, false))
                && opponentMillCanReachGraveyard(player);
    }

    /** An Escape card in the graveyard consumes other graveyard cards; visible to opponents, unlike hand payoffs. */
    public static boolean hasEscapeFuelPayoff(final Player player) {
        for (Card card : player.getCardsIn(ZoneType.Graveyard)) {
            if (card.hasKeyword(Keyword.ESCAPE)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether any card in the library can reach the graveyard. Do not inspect the hidden library order.
     */
    public static boolean wouldReachGraveyard(final Player player) {
        final CardCollectionView library = player.getCardsIn(ZoneType.Library);
        for (Card card : library) {
            if (canReachGraveyard(player, card, ZoneType.Library, false)) {
                return true;
            }
        }
        return false;
    }

    private static boolean canReachGraveyard(final Player player, final Card card, final ZoneType origin,
            final boolean ignoreOptional) {
        final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(card);
        params.put(AbilityKey.CardLKI, card);
        params.put(AbilityKey.Origin, origin);
        params.put(AbilityKey.Destination, ZoneType.Graveyard);
        params.put(AbilityKey.EffectOnly, origin == ZoneType.Library);
        for (ReplacementEffect re : player.getGame().getReplacementHandler()
                .getReplacementList(ReplacementType.Moved, params, ReplacementLayer.Other)) {
            final SpellAbility redirect = re.ensureAbility();
            if ((!ignoreOptional || !re.hasParam("Optional")) && redirect != null
                    && redirect.getApi() == ApiType.ChangeZone && redirect.hasParam("Destination")
                    && !"Graveyard".equals(redirect.getParam("Destination"))) {
                return false;
            }
        }
        return true;
    }

    /** Avoid a self-mill that can cause lethal life loss or damage from visible opposing graveyard triggers. */
    public static boolean selfMillRisksLethalLifeLoss(final Player player, final SpellAbility mill) {
        if (!player.canLoseLife() || player.cantLoseForZeroOrLessLife() || !wouldReachGraveyard(player)) {
            return false;
        }
        final List<Trigger> hazards = new ArrayList<>();
        for (Player opponent : player.getOpponents()) {
            for (ZoneType zone : new ZoneType[] { ZoneType.Battlefield, ZoneType.Command }) {
                for (Card source : opponent.getCardsIn(zone)) {
                    for (Trigger trigger : source.getTriggers()) {
                        if (trigger.getMode() == TriggerType.ChangesZone && !trigger.isSuppressed()
                                && (trigger.getActiveZone() == null && zone == ZoneType.Battlefield
                                || trigger.getActiveZone() != null && trigger.getActiveZone().contains(zone))
                                && trigger.requirementsCheck(player.getGame())) {
                            SpellAbility effect = trigger.ensureAbility();
                            if (effect != null && (effect.getApi() == ApiType.LoseLife
                                    && ("TriggeredCardOwner".equals(effect.getParam("Defined"))
                                    || "Player.Opponent".equals(effect.getParam("Defined"))
                                    && source.getController().isOpponentOf(player))
                                    && effect.getParamOrDefault("LifeAmount", "").matches("[0-9]+")
                                    || effect.getApi() == ApiType.DealDamage
                                    && "Player.Opponent".equals(effect.getParam("Defined"))
                                    && source.getController().isOpponentOf(player)
                                    && effect.getParamOrDefault("NumDmg", "").matches("[0-9]+"))) {
                                hazards.add(trigger);
                            }
                        }
                    }
                }
            }
        }
        if (hazards.isEmpty()) {
            return false;
        }
        final List<Integer> losses = new ArrayList<>();
        for (Card card : player.getCardsIn(ZoneType.Library)) {
            if (canReachGraveyard(player, card, ZoneType.Library, true)) {
                losses.add(graveyardTriggerLoss(card, ZoneType.Library, mill, hazards));
            }
        }
        losses.sort(Collections.reverseOrder());
        final Card spell = mill.getHostCard();
        int loss = (spell.isInstant() || spell.isSorcery())
                && canReachGraveyard(player, spell, ZoneType.Stack, true)
                ? graveyardTriggerLoss(spell, ZoneType.Stack, mill, hazards) : 0;
        final int count = Math.min(losses.size(), AbilityUtils.calculateAmount(mill.getHostCard(), mill.getParam("NumCards"), mill));
        for (int i = 0; i < count; i++) {
            loss += losses.get(i);
        }
        return loss >= player.getLife();
    }

    private static int graveyardTriggerLoss(final Card card, final ZoneType origin, final SpellAbility cause,
            final List<Trigger> hazards) {
        final Map<AbilityKey, Object> params = AbilityKey.mapFromCard(card);
        params.put(AbilityKey.CardLKI, card);
        params.put(AbilityKey.Cause, cause);
        params.put(AbilityKey.Origin, origin.name());
        params.put(AbilityKey.Destination, ZoneType.Graveyard.name());
        int loss = 0;
        for (Trigger trigger : hazards) {
            if (card.getGame().getTriggerHandler().canRunTrigger(trigger, TriggerType.ChangesZone, params)) {
                final SpellAbility effect = trigger.ensureAbility();
                loss += Integer.parseInt(effect.getParam(effect.getApi() == ApiType.DealDamage ? "NumDmg" : "LifeAmount"));
            }
        }
        return loss;
    }

    /**
     * Only infer a universal redirection from public cards and an effect that applies regardless of card type.
     * A type-specific replacement does not justify inspecting an opponent's hidden library.
     */
    private static boolean opponentMillCanReachGraveyard(final Player player) {
        for (ZoneType zone : new ZoneType[] { ZoneType.Graveyard, ZoneType.Battlefield }) {
            for (Card card : player.getCardsIn(zone)) {
                if (card.getOwner() != player || card.isToken()) {
                    continue;
                }
                final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(card);
                params.put(AbilityKey.CardLKI, card);
                params.put(AbilityKey.Origin, ZoneType.Library);
                params.put(AbilityKey.Destination, ZoneType.Graveyard);
                params.put(AbilityKey.EffectOnly, true);
                for (ReplacementEffect re : player.getGame().getReplacementHandler()
                        .getReplacementList(ReplacementType.Moved, params, ReplacementLayer.Other)) {
                    final String valid = re.getParamOrDefault("ValidCard", "Card");
                    final Card source = re.getHostCard();
                    if (source.isFaceDown() || !(source.isInZone(ZoneType.Battlefield) || source.isInZone(ZoneType.Graveyard)
                            || source.isInZone(ZoneType.Exile) || source.isInZone(ZoneType.Command))
                            || re.hasParam("Optional") || re.hasParam("ValidLKI")
                            || !(valid.equals("Card") || valid.equals("Card.!token")
                            || valid.equals("Card.OppOwn") || valid.equals("Card.YouOwn")
                            || valid.equals("Card.!token+OppOwn") || valid.equals("Card.!token+YouOwn")
                            || valid.equals("Card.!token+OwnedBy Player.EnchantedBy"))) {
                        continue;
                    }
                    final SpellAbility redirect = re.ensureAbility();
                    if (redirect != null && redirect.getApi() == ApiType.ChangeZone
                            && "ReplacedCard".equals(redirect.getParam("Defined"))
                            && redirect.hasParam("Destination")
                            && !"Graveyard".equals(redirect.getParam("Destination"))) {
                        return false;
                    }
                }
                return true;
            }
        }
        return true;
    }

    private static boolean hasLiveBattlefieldCondition(final Card card, final String condition) {
        if ("Threshold".equals(condition)) {
            for (String value : card.getSVars().values()) {
                if (comparesThresholdCount(card, value)) {
                    return true;
                }
            }
        }
        for (StaticAbility ability : card.getStaticAbilities()) {
            if (hasCondition(ability, condition)) {
                return true;
            }
        }
        for (Trigger trigger : card.getTriggers()) {
            if (trigger.getMode() == TriggerType.ChangesZone
                    && "Battlefield".equals(trigger.getParam("Destination"))) {
                continue;
            }
            if (hasCondition(trigger, condition)) {
                return true;
            }
        }
        for (ReplacementEffect effect : card.getReplacementEffects()) {
            if (effect.getActiveZone() != null
                    && effect.getActiveZone().contains(ZoneType.Battlefield)
                    && hasCondition(effect, condition)) {
                return true;
            }
        }
        for (SpellAbility ability : card.getSpellAbilities()) {
            if (ability.isActivatedAbility()
                    && ability.getRestrictions() != null
                    && ability.getRestrictions().getZone() == ZoneType.Battlefield
                    && hasCondition(ability, condition)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasLeavingGraveyardTrigger(final Card card) {
        for (Trigger trigger : card.getTriggers()) {
            if ((trigger.getMode() == TriggerType.ChangesZone || trigger.getMode() == TriggerType.ChangesZoneAll)
                    && trigger.hasParam("Origin") && !"Any".equals(trigger.getParam("Origin"))
                    && ZoneType.listValueOf(trigger.getParam("Origin")).contains(ZoneType.Graveyard)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSpellMastery(final Card card) {
        for (String value : card.getSVars().values()) {
            if (value.contains("Instant.YouOwn,Sorcery.YouOwn")
                    && (value.contains("GE2") || value.contains("PresentCompare$ GE2"))) {
                return true;
            }
        }
        for (CardTraitBase trait : card.getTriggers()) {
            if (hasGraveyardCount(trait, "Instant.YouOwn,Sorcery.YouOwn", 2)) {
                return true;
            }
        }
        for (CardTraitBase trait : card.getStaticAbilities()) {
            if (hasGraveyardCount(trait, "Instant.YouOwn,Sorcery.YouOwn", 2)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasUndergrowth(final Card card) {
        for (String value : card.getSVars().values()) {
            if (value.contains("Count$ValidGraveyard Creature.YouOwn")
                    || value.contains("Creature.YouOwn") && value.contains("PresentZone$ Graveyard")) {
                return true;
            }
        }
        return hasGraveyardCount(card, "Creature.YouOwn", 1);
    }

    private static boolean hasDescend(final Card card) {
        for (String value : card.getSVars().values()) {
            if (value.contains("Count$ValidGraveyard Permanent.YouOwn")
                    || value.contains("Permanent.YouOwn") && value.contains("PresentZone$ Graveyard")) {
                return true;
            }
        }
        return hasGraveyardCount(card, "Permanent.YouOwn", 4);
    }

    private static int descendThreshold(final Card card) {
        int threshold = 0;
        for (Trigger trigger : card.getTriggers()) {
            threshold = Math.max(threshold, descendThreshold(trigger));
        }
        for (StaticAbility ability : card.getStaticAbilities()) {
            threshold = Math.max(threshold, descendThreshold(ability));
        }
        for (SpellAbility ability : card.getSpellAbilities()) {
            threshold = Math.max(threshold, descendThreshold(ability));
        }
        return threshold;
    }

    private static int descendThreshold(final CardTraitBase trait) {
        String comparison = null;
        if (trait.hasParam("PresentZone") && trait.hasParam("IsPresent")
                && ZoneType.listValueOf(trait.getParam("PresentZone")).contains(ZoneType.Graveyard)
                && trait.getParam("IsPresent").contains("Permanent.YouOwn")) {
            comparison = trait.getParam("PresentCompare");
        } else if (trait.hasParam("CheckSVar")
                && trait.getSVar(trait.getParam("CheckSVar")).startsWith("Count$ValidGraveyard Permanent.YouOwn")) {
            comparison = trait.getParam("SVarCompare");
        }
        return comparison != null && comparison.matches("GE[0-9]+")
                ? Integer.parseInt(comparison.substring(2)) : 0;
    }

    private static boolean hasGraveyardCount(final CardTraitBase trait, final String valid, final int minimum) {
        final String isPresent = trait.getParam("IsPresent");
        final String presentCompare = trait.getParam("PresentCompare");
        if (isPresent != null && presentCompare != null
                && trait.hasParam("PresentZone")
                && ZoneType.listValueOf(trait.getParam("PresentZone")).contains(ZoneType.Graveyard)
                && isPresent.contains(valid)
                && presentCompare.matches("GE[0-9]+")
                && Integer.parseInt(presentCompare.substring(2)) >= minimum) {
            return true;
        }
        return false;
    }

    private static boolean hasGraveyardCount(final Card card, final String valid, final int minimum) {
        for (Trigger trigger : card.getTriggers()) {
            if (hasGraveyardCount(trigger, valid, minimum)) {
                return true;
            }
        }
        for (StaticAbility ability : card.getStaticAbilities()) {
            if (hasGraveyardCount(ability, valid, minimum)) {
                return true;
            }
        }
        return false;
    }

    private static final class EvidencePayoff {
        final SpellAbility ability;
        final CostCollectEvidence cost;

        EvidencePayoff(final SpellAbility ability, final CostCollectEvidence cost) {
            this.ability = ability;
            this.cost = cost;
        }
    }

    private static void addCollectEvidenceCosts(final SpellAbility ability, final Cost cost,
            final List<EvidencePayoff> payoffs) {
        if (cost != null) {
            for (CostPart part : cost.getCostParts()) {
                if (part instanceof CostCollectEvidence) {
                    payoffs.add(new EvidencePayoff(ability, (CostCollectEvidence) part));
                }
            }
        }
    }

    private static void addCollectEvidencePayoffs(final Card card, final List<EvidencePayoff> payoffs) {
        for (SpellAbility ability : card.getSpellAbilities()) {
            addCollectEvidenceCosts(ability, ability.getPayCosts(), payoffs);
            if (ability.isSpell() && !card.isInZone(ZoneType.Battlefield)) {
                for (StaticAbility staticAbility : card.getStaticAbilities()) {
                    if (!staticAbility.getMode().contains(StaticAbilityMode.OptionalCost)) {
                        continue;
                    }
                    final Cost optional = GameActionUtil.getOptionalStaticCost(
                            staticAbility, card, ability.copy(card.getController()));
                    addCollectEvidenceCosts(ability, optional, payoffs);
                }
            }
        }
        for (Trigger trigger : card.getTriggers()) {
            if (card.isInZone(ZoneType.Battlefield) && trigger.getMode() == TriggerType.ChangesZone
                    && "Battlefield".equals(trigger.getParam("Destination"))) {
                continue;
            }
            final SpellAbility ability = trigger.ensureAbility();
            if (ability != null) {
                addCollectEvidenceCosts(ability, ability.getPayCosts(), payoffs);
            }
        }
    }

    private static int evidenceManaValue(final Player player, final EvidencePayoff payoff) {
        return CardLists.getTotalCMC(CardLists.filter(player.getCardsIn(ZoneType.Graveyard),
                CardPredicates.canExiledBy(payoff.ability, false)));
    }

    private static int fuelProgressValue(final int fuel, final int required, final int weight) {
        return Math.min(fuel, required) * weight
                + Math.min(Math.max(0, fuel - required), RESERVE_FUEL) * weight / 4;
    }

    private static int descendCap(final int threshold, final boolean scaling) {
        return scaling ? Math.max(threshold, 8) : threshold;
    }

    private static boolean canAdvanceEvidence(final Player player, final CardCollectionView reachable,
            final SpellAbility mill, final List<EvidencePayoff> payoffs) {
        for (EvidencePayoff payoff : payoffs) {
            final List<Integer> values = new ArrayList<>();
            for (Card card : reachable) {
                if (card != payoff.ability.getHostCard()) {
                    values.add(Math.max(0, card.getCMC()));
                }
            }
            values.sort(Collections.reverseOrder());
            final int count = Math.min(values.size(), AbilityUtils.calculateAmount(
                    mill.getHostCard(), mill.getParam("NumCards"), mill));
            int additional = 0;
            for (int i = 0; i < count; i++) {
                additional += values.get(i);
            }
            if (additional == 0) {
                continue;
            }
            final Integer amount = payoff.cost.convertAmount();
            int current = evidenceManaValue(player, payoff);
            final Card spell = mill.getHostCard();
            if (spell != payoff.ability.getHostCard() && spell.getOwner() == player
                    && canReachGraveyard(player, spell, ZoneType.Stack, false)) {
                current += Math.max(0, spell.getCMC());
            }
            final int target = amount == null ? VARIABLE_EVIDENCE_FUEL_CAP : amount;
            final int potential = values.stream().mapToInt(Integer::intValue).sum();
            if ((amount == null || current + potential >= amount)
                    && fuelProgressValue(current, target, 5) < fuelProgressValue(current + additional, target, 5)) {
                return true;
            }
        }
        return false;
    }

    private static int evidenceFuelValue(final Player player, final List<EvidencePayoff> payoffs) {
        int best = 0;
        for (EvidencePayoff payoff : payoffs) {
            final Integer amount = payoff.cost.convertAmount();
            final int cap = amount == null ? VARIABLE_EVIDENCE_FUEL_CAP : amount;
            best = Math.max(best, fuelProgressValue(evidenceManaValue(player, payoff), cap, 5));
        }
        return best;
    }

    private static boolean evidenceNeedsFuel(final Player player, final List<EvidencePayoff> payoffs) {
        for (EvidencePayoff payoff : payoffs) {
            final Integer amount = payoff.cost.convertAmount();
            final int cap = amount == null ? VARIABLE_EVIDENCE_FUEL_CAP : amount;
            if (evidenceManaValue(player, payoff) < cap + RESERVE_FUEL) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasReanimationEffect(final Card card) {
        return hasGraveyardReturn(card, ZoneType.Battlefield, false)
                || hasGraveyardReturn(card, ZoneType.Hand, false);
    }

    private static boolean hasReusableGraveyardValue(final Player player, final Card card,
            final Supplier<CardCollectionView> reachable) {
        return ComputerUtilAbility.hasGraveyardReuseKeyword(card)
                || hasPlausibleSelfReturn(player, card, reachable, false);
    }

    private static boolean hasPlausibleSelfReturn(final Player player, final Card card,
            final Supplier<CardCollectionView> reachable, final boolean futureTurn) {
        if (card.isLand()) {
            return false;
        }
        for (Trigger trigger : card.getTriggers()) {
            if ((trigger.getMode() != TriggerType.Phase && trigger.getMode() != TriggerType.SpellCast
                    && trigger.getMode() != TriggerType.Drawn) || trigger.getActiveZone() == null
                    || !trigger.getActiveZone().contains(ZoneType.Graveyard)) {
                continue;
            }
            final SpellAbility ability = trigger.ensureAbility();
            if (ability != null && hasPlausibleConditions(player, card, trigger, futureTurn)
                    && hasPlausibleReturn(player, ability, reachable)
                    && hasPlausibleEvent(player, card, trigger, futureTurn)) {
                return true;
            }
        }
        if (futureTurn) {
            return false;
        }
        for (SpellAbility ability : card.getSpellAbilities()) {
            if (ability.isActivatedAbility() && ability.getRestrictions() != null
                    && ability.getRestrictions().getZone() == ZoneType.Graveyard
                    && hasPlausibleReturn(player, ability, reachable)) {
                return true;
            }
        }
        return false;
    }

    /** Future event counts and exile fuel are estimated separately; other return requirements must already hold. */
    private static boolean hasPlausibleReturn(final Player player, final SpellAbility ability,
            final Supplier<CardCollectionView> reachable) {
        if (ability.usesTargeting() || !"Self".equals(ability.getParamOrDefault("Defined", "Self"))
                || !(ComputerUtilAbility.isZoneChange(ability, ZoneType.Graveyard, ZoneType.Battlefield)
                || ComputerUtilAbility.isZoneChange(ability, ZoneType.Graveyard, ZoneType.Hand))) {
            return false;
        }
        final SpellAbility copy = ability.copy(player);
        // Do not require the future return's zone, activation timing or mana.
        return copy.getConditions().areMet(copy)
                && (copy.getRestrictions() == null
                || copy.getRestrictions().checkOtherRestrictions(copy.getHostCard(), copy, player))
                && hasPlausibleReturnCost(player, copy.getHostCard(), copy, reachable);
    }

    private static boolean hasPlausibleConditions(final Player player, final Card card, final Trigger trigger,
            final boolean futureTurn) {
        for (String param : CardTraitBase.OPTIONAL_PARAMS) {
            if (trigger.hasParam(param) && !param.equals("CheckSVar") && !param.equals("SVarCompare")
                    && !param.equals("Secondary")) {
                return false;
            }
        }
        if (!trigger.hasParam("CheckSVar")) {
            return !trigger.hasParam("SVarCompare");
        }
        final String expression = trigger.getSVar(trigger.getParam("CheckSVar"));
        final String castPrefix = "Count$ThisTurnCast_";
        final String deathPrefix = "Count$ThisTurnEntered_Graveyard_from_Battlefield_";
        final String comparison = trigger.getParamOrDefault("SVarCompare", "");
        final boolean casts = expression.startsWith(castPrefix);
        if ((!casts && !expression.startsWith(deathPrefix)) || !comparison.matches("(GE|EQ)[0-9]+")) {
            return false;
        }
        final String valid = expression.substring((casts ? castPrefix : deathPrefix).length());
        for (String restriction : valid.split(",")) {
            final String[] parts = restriction.split("\\.", -1);
            if (parts.length > 2 || (parts.length == 2 && !"YouCtrl".equals(parts[1])
                    && !"YouOwn".equals(parts[1]))
                    || !("Card".equals(parts[0]) || CardType.isACardType(parts[0]))) {
                return false;
            }
        }
        final boolean ownTurn = player.equals(player.getGame().getPhaseHandler().getPlayerTurn());
        final List<Card> previous = !ownTurn && trigger.getMode() != TriggerType.SpellCast
                ? Collections.emptyList() : casts
                ? CardUtil.getThisTurnCast(valid, card, trigger, player)
                : CardUtil.getThisTurnEntered(ZoneType.Graveyard, ZoneType.Battlefield, valid, card, trigger, player);
        final int required = Integer.parseInt(comparison.substring(2));
        final int minimum = previous.size() + (trigger.getMode() == TriggerType.SpellCast ? 1 : 0);
        if (futureTurn && (!comparison.startsWith("EQ") || minimum <= required)) {
            return false;
        }
        final CardCollection available = futureSpells(player, card);
        if (!casts) {
            available.addAll(player.getGame().getCardsIn(ZoneType.Battlefield));
            available.remove(card);
            available.removeIf(candidate -> !candidate.isCreature()
                    || !canReachGraveyard(player, candidate, ZoneType.Battlefield, false));
        }
        final int potential = CardLists.getValidCardCount(available, valid, player, card, trigger);
        final int past = futureTurn ? 0 : previous.size();
        final int nextEventCount = past + (trigger.getMode() == TriggerType.SpellCast ? 1 : 0);
        // EQ asks whether a prefix of the available events can meet the count, not whether all of them do.
        return past + potential >= required
                && (!comparison.startsWith("EQ") || nextEventCount <= required);
    }

    private static CardCollection futureSpells(final Player player, final Card card) {
        final CardCollection available = new CardCollection(player.getCardsIn(ZoneType.Hand));
        available.addAll(player.getCardsIn(ZoneType.Library));
        for (Card candidate : player.getCardsIn(ZoneType.Graveyard)) {
            if (!candidate.equals(card) && !graveyardSpells(player, candidate).isEmpty()) {
                available.add(candidate);
            }
        }
        available.remove(card);
        available.removeIf(candidate -> candidate.isLand()
                || candidate.getSpellAbilities().stream().noneMatch(SpellAbility::isSpell));
        return available;
    }

    private static List<SpellAbility> graveyardSpells(final Player player, final Card card) {
        final List<SpellAbility> spells = new ArrayList<>();
        for (SpellAbility ability : card.getSpellAbilities()) {
            if (!ability.isSpell()) {
                continue;
            }
            final SpellAbility copy = ability.copy(player);
            if (copy.getRestrictions() != null && copy.getRestrictions().getZone() == ZoneType.Graveyard) {
                spells.add(copy);
            }
            if (card.hasKeyword(Keyword.FLASHBACK) || card.hasKeyword(Keyword.ESCAPE)
                    || card.hasKeyword(Keyword.HARMONIZE)) {
                for (SpellAbility alternative : GameActionUtil.getAlternativeCosts(copy, player, false)) {
                    if (alternative.getRestrictions() != null
                            && alternative.getRestrictions().getZone() == ZoneType.Graveyard) {
                        spells.add(alternative);
                    }
                }
            }
            if (card.hasKeyword(Keyword.RETRACE) || card.hasKeyword(Keyword.JUMP_START)) {
                for (OptionalCostValue optional : GameActionUtil.getOptionalCostValues(copy)) {
                    if (optional.getType() == OptionalCost.Retrace || optional.getType() == OptionalCost.Jumpstart) {
                        spells.add(GameActionUtil.addOptionalCosts(copy, Collections.singletonList(optional)));
                    }
                }
            }
        }
        spells.removeIf(spell -> !spell.getConditions().areMet(spell)
                || !spell.getRestrictions().checkOtherRestrictions(card, spell, player)
                || spell.getPayCosts() != null && spell.getPayCosts().getCostParts().stream()
                .anyMatch(part -> !(part instanceof CostPartMana) && !part.canPay(spell, player, false)));
        return spells;
    }

    private static Iterable<SpellAbility> futureSpellAbilities(final Player player, final Card candidate) {
        return candidate.isInZone(ZoneType.Graveyard)
                ? graveyardSpells(player, candidate) : candidate.getSpellAbilities();
    }

    private static boolean hasPlausibleEvent(final Player player, final Card card, final Trigger trigger,
            final boolean futureTurn) {
        final Map<AbilityKey, Object> event = AbilityKey.mapFromPlayer(player);
        if (trigger.getMode() == TriggerType.Phase) {
            return trigger.performTest(event);
        }
        if (trigger.getMode() == TriggerType.SpellCast) {
            event.put(AbilityKey.Activator, player);
            for (Card candidate : futureSpells(player, card)) {
                for (SpellAbility spell : futureSpellAbilities(player, candidate)) {
                    if (spell.isSpell()) {
                        event.put(AbilityKey.SpellAbility, spell.copy(player));
                        if (trigger.performTest(event)) {
                            return true;
                        }
                    }
                }
            }
        }
        if (trigger.getMode() != TriggerType.Drawn || trigger.hasParam("FirstCardInDrawStep")
                || trigger.hasParam("ForReveal") || !trigger.getParamOrDefault("Number", "1").matches("[0-9]+")) {
            return false;
        }
        final int required = Integer.parseInt(trigger.getParamOrDefault("Number", "1"));
        // At most one ordinary draw; each available draw spell is counted once, without assuming library order.
        final int drawnThisTurn = player.getNumDrawnThisTurn();
        final int drawn = futureTurn ? 0 : drawnThisTurn;
        int possible = Math.max(1, drawn);
        for (Card candidate : futureSpells(player, card)) {
            int best = 0;
            for (SpellAbility spell : futureSpellAbilities(player, candidate)) {
                if (!spell.isSpell()) {
                    continue;
                }
                int draws = 0;
                for (SpellAbility node = spell.copy(player); node != null; node = node.getSubAbility()) {
                    boolean conditional = false;
                    for (String param : SpellAbilityCondition.OPTIONAL_PARAMS) {
                        if (node.hasParam(param)) {
                            conditional = true;
                            break;
                        }
                    }
                    if (conditional || !node.getConditions().areMet(node) || node.hasParam("UnlessCost")) {
                        break;
                    }
                    if (node.getApi() == ApiType.Draw && !node.usesTargeting()
                            && "You".equals(node.getParamOrDefault("Defined", "You"))
                            && node.getParamOrDefault("NumCards", "1").matches("[0-9]+")) {
                        draws += Integer.parseInt(node.getParamOrDefault("NumCards", "1"));
                    }
                }
                best = Math.max(best, draws);
            }
            possible += best;
        }
        final int remaining = player.getCardsIn(ZoneType.Library).size() - (card.isInZone(ZoneType.Library) ? 1 : 0);
        if (required <= drawn || required > possible || required - drawn > remaining
                || !futureTurn && !player.canDraw(required - drawn)) {
            return false;
        }
        event.put(AbilityKey.Number, required);
        for (Card candidate : player.getCardsIn(ZoneType.Library)) {
            if (!candidate.equals(card)) {
                event.put(AbilityKey.Card, candidate);
                if (trigger.performTest(event)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasPlausibleReturnCost(final Player player, final Card card, final SpellAbility ability,
            final Supplier<CardCollectionView> reachable) {
        final Cost cost = ability.getPayCosts();
        if (cost == null) {
            return true;
        }
        for (CostPart part : cost.getCostParts()) {
            if (part instanceof CostPartMana) {
                continue;
            }
            if (!(part instanceof CostExile)) {
                return false;
            }
            final CostExile exile = (CostExile) part;
            final Integer amount = exile.convertAmount();
            if (amount == null || exile.zoneRestriction != 1 || exile.getFrom().size() != 1
                    || !exile.getFrom().contains(ZoneType.Graveyard)
                    || exile.getType().contains("+with")) {
                return false;
            }
            final CardCollection eligible = eligibleExileFuel(player, card, ability, exile,
                    player.getCardsIn(ZoneType.Graveyard));
            final CardCollection prospective = CardLists.getValidCards(reachable.get(),
                    exile.getType().split(";"), player, card, ability);
            prospective.remove(card);
            eligible.addAll(prospective);
            if (eligible.size() < amount) {
                return false;
            }
        }
        return true;
    }

    private static CardCollection eligibleExileFuel(final Player player, final Card card, final SpellAbility ability,
            final CostExile exile, final CardCollectionView graveyard) {
        return CardLists.filter(CardLists.getValidCards(graveyard, exile.getTypeWithoutCardTypeCount().split(";"),
                player, card, ability), CardPredicates.canExiledBy(ability, false));
    }

    public static boolean hasBattlefieldReanimation(final Card card) {
        return hasGraveyardReturn(card, ZoneType.Battlefield, true);
    }

    private static boolean hasGraveyardReturn(final Card card, final ZoneType destination, final boolean castOnly) {
        for (SpellAbility ability : card.getSpellAbilities()) {
            final boolean available = card.isInZone(ZoneType.Battlefield)
                    ? !castOnly && ability.isActivatedAbility() && ability.getRestrictions() != null
                            && (ability.getRestrictions().getZone() == ZoneType.Battlefield
                            || "Battlefield".equals(ability.getParam("AdditionalActivationZone")))
                    : ability.isSpell();
            if (available && hasGraveyardReturn(ability, destination)) {
                return true;
            }
        }
        if (!card.isInZone(ZoneType.Battlefield)) {
            for (Trigger trigger : card.getTriggers()) {
                if (trigger.getMode() == TriggerType.ChangesZone
                        && "Battlefield".equals(trigger.getParam("Destination"))
                        && "Card.Self".equals(trigger.getParam("ValidCard"))
                        && hasGraveyardReturn(trigger.ensureAbility(), destination)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasGraveyardReturn(final SpellAbility ability, final ZoneType destination) {
        for (SpellAbility sub = ability; sub != null; sub = sub.getSubAbility()) {
            if (ComputerUtilAbility.isZoneChange(sub, ZoneType.Graveyard, destination)
                    && !"Self".equals(sub.getParam("Defined"))) {
                return true;
            }
        }
        return false;
    }

    private static int cardTypeFuelValue(final CardCollectionView cards, final int required, final int weight) {
        final Map<CardType.CoreType, Integer> counts = new EnumMap<>(CardType.CoreType.class);
        for (Card card : cards) {
            for (CardType.CoreType type : card.getType().getCoreTypes()) {
                counts.merge(type, 1, Integer::sum);
            }
        }
        final int types = counts.size();
        int value = Math.min(types, required) * weight;
        if (types >= required) {
            for (Card card : cards) {
                int lostTypes = 0;
                for (CardType.CoreType type : card.getType().getCoreTypes()) {
                    if (counts.get(type) == 1) {
                        lostTypes++;
                    }
                }
                if (types - lostTypes >= required) {
                    return value + weight / 4;
                }
            }
        }
        return value;
    }

    private static int escapeFuelValue(final Player player, final CardCollectionView graveyard) {
        int best = 0;
        int second = 0;
        for (Card card : player.getCardsIn(ZoneType.Graveyard)) {
            final SpellAbility spell = card.getFirstSpellAbility();
            if (spell == null) {
                continue;
            }
            for (KeywordInterface keyword : card.getKeywords(Keyword.ESCAPE)) {
                if (!(keyword instanceof KeywordWithCostInterface)) {
                    continue;
                }
                final Cost cost = ((KeywordWithCostInterface) keyword).getCost();
                if (cost == null) {
                    continue;
                }
                int value = 0;
                for (CostPart part : cost.getCostParts()) {
                    if (!(part instanceof CostExile) || !((CostExile) part).getFrom().contains(ZoneType.Graveyard)) {
                        continue;
                    }
                    final CostExile exile = (CostExile) part;
                    final Integer amount = exile.convertAmount();
                    final int types = exile.getMinimumCardTypes();
                    if (amount == null && types < 0) {
                        continue;
                    }
                    final CardCollection eligible = eligibleExileFuel(player, card, spell, exile, graveyard);
                    value += types >= 0 ? cardTypeFuelValue(eligible, types, 12)
                            : fuelProgressValue(eligible.size(), amount, 12);
                }
                if (value > best) {
                    second = best;
                    best = value;
                } else {
                    second = Math.max(second, value);
                }
            }
        }
        return best + second / 4;
    }

    private static boolean canAdvanceEscape(final Player player, final CardCollectionView reachable,
            final Card spell) {
        final CardCollection cards = new CardCollection(player.getCardsIn(ZoneType.Graveyard));
        if (spell != null) {
            cards.add(spell);
        }
        final int current = escapeFuelValue(player, cards);
        for (Card card : reachable) {
            cards.add(card);
            final int next = escapeFuelValue(player, cards);
            cards.remove(card);
            if (next > current) {
                return true;
            }
        }
        return false;
    }

    private static boolean escapeNeedsFuel(final Player player) {
        for (Card card : player.getCardsIn(ZoneType.Graveyard)) {
            final SpellAbility spell = card.getFirstSpellAbility();
            if (spell == null) {
                continue;
            }
            for (KeywordInterface keyword : card.getKeywords(Keyword.ESCAPE)) {
                if (!(keyword instanceof KeywordWithCostInterface)) {
                    continue;
                }
                final Cost cost = ((KeywordWithCostInterface) keyword).getCost();
                if (cost == null) {
                    continue;
                }
                for (CostPart part : cost.getCostParts()) {
                    if (!(part instanceof CostExile) || !((CostExile) part).getFrom().contains(ZoneType.Graveyard)) {
                        continue;
                    }
                    final CostExile exile = (CostExile) part;
                    final Integer amount = exile.convertAmount();
                    final int types = exile.getMinimumCardTypes();
                    if (amount == null && types < 0) {
                        return true;
                    }
                    final CardCollection eligible = eligibleExileFuel(player, card, spell, exile,
                            player.getCardsIn(ZoneType.Graveyard));
                    if (types >= 0 ? cardTypeFuelValue(eligible, types, 12) < types * 12 + 3
                            : eligible.size() < amount + RESERVE_FUEL) {
                        return true;
                    }
                }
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

    private static boolean hasCondition(final Card card, final String condition) {
        for (String value : card.getSVars().values()) {
            if (value.startsWith("Count$" + condition + ".")) {
                return true;
            }
            if ("Delirium".equals(condition) && comparesDeliriumTypes(card, value)) {
                return true;
            }
            if ("Threshold".equals(condition) && comparesThresholdCount(card, value)) {
                return true;
            }
            if (value.contains(condition) && isAbilityScript(value)) {
                if (hasCondition(AbilityFactory.getMapParams(value), condition, true)) {
                    return true;
                }
            }
        }
        for (CardTraitBase trait : card.getTriggers()) {
            if (hasCondition(trait, condition)) {
                return true;
            }
        }
        for (CardTraitBase trait : card.getStaticAbilities()) {
            if (hasCondition(trait, condition)) {
                return true;
            }
        }
        for (CardTraitBase trait : card.getReplacementEffects()) {
            if (hasCondition(trait, condition)) {
                return true;
            }
        }
        for (CardTraitBase trait : card.getSpellAbilities()) {
            if (hasCondition(trait, condition)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCondition(final CardTraitBase trait, final String condition) {
        return trait.getMapParams().values().stream().anyMatch(value -> value.startsWith("Count$" + condition + "."))
                || hasCondition(trait.getMapParams(), condition, trait instanceof SpellAbility)
                || "Threshold".equals(condition) && comparesThresholdCount(trait);
    }

    private static boolean hasCondition(final Map<String, String> params, final String condition,
            final boolean ability) {
        return "True".equalsIgnoreCase(params.get(condition))
                || condition.equals(params.get("Condition")) || condition.equals(params.get("Activation"))
                || ability && "Count".equals(params.get("Type"))
                && params.getOrDefault("Expression", "").startsWith(condition + ".");
    }

    private static boolean comparesDeliriumTypes(final Card card, final String value) {
        if (!value.startsWith("Count$Compare ")) {
            return false;
        }
        final String[] parts = value.split(" ", 3);
        return parts.length == 3 && "Count$Compare".equals(parts[0])
                && (parts[2].startsWith("GE4.") || parts[2].startsWith("GT3."))
                && "Count$ValidGraveyard Card.YouOwn$CardTypes".equals(card.getSVar(parts[1]));
    }

    private static boolean comparesThresholdCount(final CardTraitBase trait) {
        final String[][] params = {
                { "BranchConditionSVar", "BranchConditionSVarCompare" },
                { "ConditionCheckSVar", "ConditionSVarCompare" },
                { "CheckSVar", "SVarCompare" }
        };
        for (String[] pair : params) {
            final String name = trait.getParam(pair[0]);
            final String comparison = trait.getParam(pair[1]);
            if (name == null || comparison == null) {
                continue;
            }
            if (isThresholdCount(trait.getSVar(name), comparison)) {
                return true;
            }
        }
        return false;
    }

    private static boolean comparesThresholdCount(final Card card, final String script) {
        if (!script.contains("SVarCompare$") || !isAbilityScript(script)) {
            return false;
        }
        final Map<String, String> params = AbilityFactory.getMapParams(script);
        final String[][] pairs = {
                { "BranchConditionSVar", "BranchConditionSVarCompare" },
                { "ConditionCheckSVar", "ConditionSVarCompare" },
                { "CheckSVar", "SVarCompare" }
        };
        for (String[] pair : pairs) {
            String name = params.get(pair[0]);
            if (name != null && isThresholdCount(card.getSVar(name), params.get(pair[1]))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAbilityScript(final String value) {
        return value.startsWith("AB$") || value.startsWith("DB$") || value.startsWith("SP$")
                || value.startsWith("Mode$");
    }

    private static boolean isThresholdCount(final String count, final String comparison) {
        return ("Count$ValidGraveyard Card.YouOwn".equals(count) || "Count$ValidGraveyard Card.YouCtrl".equals(count))
                && ("GE7".equals(comparison) || "GT6".equals(comparison)
                || "LT7".equals(comparison) || "LE6".equals(comparison));
    }

    /**
     * Bounded score of the graveyard: fuel only counts with a payoff to use it, while a card that can be played
     * again from the graveyard (Flashback, Dredge, Escape) is worth something on its own.
     */
    public static int fuelValue(final Player ai) {
        final Payoffs payoffs = new Payoffs(ai, true);
        final Supplier<CardCollectionView> reachable = Suppliers.memoize(() -> reachableLibrary(ai));
        int spells = 0;
        int cards = 0;
        int reusable = 0;
        int futureReusable = 0;
        int creatures = 0;
        int permanents = 0;
        for (Card card : ai.getCardsIn(ZoneType.Graveyard)) {
            cards++;
            if (card.isInstant() || card.isSorcery()) {
                spells++;
            }
            if (card.isCreature()) {
                creatures++;
            }
            if (card.isPermanent()) {
                permanents++;
            }
            if (hasReusableGraveyardValue(ai, card, reachable)) {
                reusable++;
            } else if (hasPlausibleSelfReturn(ai, card, reachable, true)) {
                futureReusable++;
            }
        }
        return (payoffs.spellCount ? fuelProgressValue(spells, payoffs.spellThreshold, 20) : 0)
                + (payoffs.delve ? fuelProgressValue(cards, payoffs.delveThreshold, 15) : 0)
                + (payoffs.escape ? escapeFuelValue(ai, ai.getCardsIn(ZoneType.Graveyard)) : 0)
                + (payoffs.spellMastery ? Math.min(spells, 2) * 10 : 0)
                + (payoffs.undergrowth ? Math.min(creatures, 6) * 15 : 0)
                + (payoffs.descend ? fuelProgressValue(permanents,
                        descendCap(payoffs.descendThreshold, payoffs.scalingDescend), 10) : 0)
                + evidenceFuelValue(ai, payoffs.collectEvidence)
                + (payoffs.leavingGraveyard && canUseLeavingGraveyardPayoff(ai, true) ? Math.min(cards, 6) * 10 : 0)
                + (payoffs.threshold ? Math.min(cards, 7) * 5 : 0)
                + (payoffs.delirium ? cardTypeFuelValue(ai.getCardsIn(ZoneType.Graveyard), 4, 10) : 0)
                + Math.min(reusable, 3) * 12
                + Math.min(futureReusable, Math.max(0, 3 - reusable)) * 6;
    }
}
