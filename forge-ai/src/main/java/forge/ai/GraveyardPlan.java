package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.AbilityKey;
import forge.game.CardTraitBase;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.cost.Cost;
import forge.game.cost.CostExile;
import forge.game.cost.CostCollectEvidence;
import forge.game.cost.CostPart;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.keyword.KeywordWithCostInterface;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Graveyard resources relevant to inexpensive self-mill. Evaluated from the current position so that
 * cards leaving the library or graveyard, including in simulated games, immediately change the result.
 */
public final class GraveyardPlan {
    private static final Pattern TYPE_COUNT_COST = Pattern.compile("\\+withTypesGE(\\d+)");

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

    /** What the player's graveyard is for, read once from the zones where each kind of payoff does its work. */
    private static final class Payoffs {
        boolean spellCount;
        boolean delve;
        boolean libraryEnabler;
        boolean escape;
        boolean delirium;
        boolean threshold;
        boolean spellMastery;
        boolean undergrowth;
        boolean descend;
        boolean graveyardReanimation;
        boolean leavingGraveyard;
        boolean collectEvidence;

        Payoffs(final Player player, final boolean includePrivateZones) {
            final ZoneType[] zones = includePrivateZones
                    ? new ZoneType[] { ZoneType.Hand, ZoneType.Library, ZoneType.Battlefield }
                    : new ZoneType[] { ZoneType.Battlefield };
            for (ZoneType zone : zones) {
                for (Card card : player.getCardsIn(zone)) {
                    if (zone != ZoneType.Battlefield) {
                        spellCount = spellCount || countsOwnSpells(card);
                        delve = delve || card.hasKeyword(Keyword.DELVE);
                        libraryEnabler = libraryEnabler || zone == ZoneType.Library && isReusable(card);
                        collectEvidence = collectEvidence || hasCollectEvidence(card);
                        graveyardReanimation = graveyardReanimation || hasReanimationEffect(card);
                    }
                    if (zone == ZoneType.Battlefield) {
                        delirium = delirium || hasLiveBattlefieldCondition(card, "Delirium");
                        threshold = threshold || hasLiveBattlefieldCondition(card, "Threshold");
                        leavingGraveyard = leavingGraveyard || hasLeavingGraveyardTrigger(card);
                        collectEvidence = collectEvidence || hasCollectEvidence(card);
                        graveyardReanimation = graveyardReanimation || hasReanimationEffect(card);
                    } else {
                        delirium = delirium || hasCondition(card, "Delirium");
                        threshold = threshold || hasCondition(card, "Threshold");
                    }
                    spellMastery = spellMastery || hasSpellMastery(card);
                    undergrowth = undergrowth || hasUndergrowth(card);
                    descend = descend || hasDescend(card);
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

        boolean any(final Player player) {
            return spellCount || delve || libraryEnabler || escape
                    || spellMastery && canAdvanceSpellMastery(player)
                    || undergrowth && canAdvanceUndergrowth(player)
                    || descend && canAdvanceDescend(player)
                    || graveyardReanimation && canAdvanceReanimation(player)
                    || collectEvidence && canAdvanceCollectEvidence(player)
                    || leavingGraveyard && !player.getCardsIn(ZoneType.Graveyard).isEmpty()
                    || delirium && canAdvanceDelirium(player) || threshold && !player.hasThreshold();
        }
    }

    private static boolean canAdvanceDelirium(final Player player) {
        final CardCollection cards = new CardCollection(player.getCardsIn(ZoneType.Graveyard));
        final int currentTypes = AbilityUtils.countCardTypesFromList(cards, false);
        if (currentTypes >= 4) {
            return false;
        }
        cards.addAll(player.getCardsIn(ZoneType.Library));
        return AbilityUtils.countCardTypesFromList(cards, false) > currentTypes;
    }

    private static boolean canAdvanceSpellMastery(final Player player) {
        final int current = CardLists.filter(player.getCardsIn(ZoneType.Graveyard),
                card -> card.isInstant() || card.isSorcery()).size();
        if (current >= 2) {
            return false;
        }
        for (Card card : player.getCardsIn(ZoneType.Library)) {
            if (card.isInstant() || card.isSorcery()) {
                return true;
            }
        }
        return false;
    }

    private static boolean canAdvanceUndergrowth(final Player player) {
        return CardLists.count(player.getCardsIn(ZoneType.Library), CardPredicates.CREATURES) > 0;
    }

    private static boolean canAdvanceDescend(final Player player) {
        final int current = CardLists.filter(player.getCardsIn(ZoneType.Graveyard),
                CardPredicates.PERMANENTS).size();
        if (current >= 8) {
            return false;
        }
        for (Card card : player.getCardsIn(ZoneType.Library)) {
            if (card.isPermanent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean canAdvanceReanimation(final Player player) {
        return CardLists.count(player.getCardsIn(ZoneType.Library), CardPredicates.CREATURES) > 0;
    }

    private static boolean canAdvanceCollectEvidence(final Player player) {
        return CardLists.getTotalCMC(player.getCardsIn(ZoneType.Library)) > 0
                || !player.getCardsIn(ZoneType.Graveyard).isEmpty();
    }

    /** Whether the player has a payoff that can benefit from more cards in the graveyard. */
    public static boolean wantsFuel(final Player ai) {
        return new Payoffs(ai, true).any(ai);
    }

    /** Whether visible cards give an opponent a reason to want a larger graveyard. */
    public static boolean hasVisibleFuelPayoff(final Player player) {
        final Payoffs payoffs = new Payoffs(player, false);
        return (payoffs.escape || payoffs.delirium && !player.hasDelirium()
                || payoffs.threshold && !player.hasThreshold()
                || payoffs.spellMastery || payoffs.undergrowth || payoffs.descend
                || payoffs.graveyardReanimation || payoffs.collectEvidence || payoffs.leavingGraveyard)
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

    /** Avoid a self-mill that can cause lethal life loss from visible opposing graveyard triggers. */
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
                            if (effect != null && effect.getApi() == ApiType.LoseLife
                                    && "TriggeredCardOwner".equals(effect.getParam("Defined"))
                                    && effect.getParamOrDefault("LifeAmount", "").matches("[0-9]+")) {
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
            if (trigger.performTest(params)) {
                loss += Integer.parseInt(trigger.ensureAbility().getParam("LifeAmount"));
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

    private static boolean isReusable(final Card card) {
        return card.hasKeyword(Keyword.FLASHBACK) || card.hasKeyword(Keyword.DREDGE)
                || card.hasKeyword(Keyword.ESCAPE) || card.hasKeyword(Keyword.JUMP_START)
                || card.hasKeyword(Keyword.RETRACE) || card.hasKeyword(Keyword.AFTERMATH)
                || card.hasKeyword(Keyword.UNEARTH) || card.hasKeyword(Keyword.ENCORE)
                || card.hasKeyword(Keyword.EMBALM) || card.hasKeyword(Keyword.ETERNALIZE)
                || card.hasKeyword(Keyword.DISTURB);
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
            if (trigger.getMode() == TriggerType.ChangesZone
                    && ("Graveyard".equals(trigger.getParam("Origin"))
                    || trigger.getParam("Origin") != null && trigger.getParam("Origin").contains("Graveyard"))) {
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

    private static boolean hasGraveyardCount(final CardTraitBase trait, final String valid, final int minimum) {
        for (String value : trait.getMapParams().values()) {
            if (value.contains(valid) && (value.contains("GE" + minimum)
                    || value.contains("GE" + (minimum == 2 ? 2 : minimum)))) {
                return true;
            }
        }
        final String isPresent = trait.getParam("IsPresent");
        final String presentCompare = trait.getParam("PresentCompare");
        if (isPresent != null && presentCompare != null
                && isPresent.contains(valid)
                && presentCompare.startsWith("GE")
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

    private static boolean hasCollectEvidence(final Card card) {
        for (SpellAbility ability : card.getSpellAbilities()) {
            if (ability.getPayCosts() != null
                    && ability.getPayCosts().hasSpecificCostType(CostCollectEvidence.class)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasReanimationEffect(final Card card) {
        for (SpellAbility ability : card.getSpellAbilities()) {
            for (SpellAbility sub = ability; sub != null; sub = sub.getSubAbility()) {
                if (sub.getApi() == ApiType.ChangeZone
                        && "Graveyard".equals(sub.getParam("Origin"))
                        && ("Battlefield".equals(sub.getParam("Destination"))
                        || "Hand".equals(sub.getParam("Destination")))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int escapeFuelValue(final Player player) {
        int best = 0;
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
                    final Matcher types = TYPE_COUNT_COST.matcher(exile.getType());
                    final boolean needsTypes = types.find();
                    final int requiredTypes = needsTypes ? Integer.parseInt(types.group(1)) : 0;
                    final String valid = needsTypes ? types.replaceFirst("") : exile.getType();
                    CardCollection eligible = CardLists.getValidCards(player.getCardsIn(ZoneType.Graveyard),
                            valid.split(";"), player, card, spell);
                    eligible = CardLists.filter(eligible, CardPredicates.canExiledBy(spell, false));
                    final Integer amount = exile.convertAmount();
                    if (amount != null) {
                        value += Math.min(amount, eligible.size()) * 12;
                    } else if (needsTypes && "X".equals(exile.getAmount())) {
                        value += Math.min(requiredTypes, AbilityUtils.countCardTypesFromList(eligible, false)) * 12;
                    }
                }
                best = Math.max(best, value);
            }
        }
        return best;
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
            if (value.contains(condition)) {
                for (String param : value.split("\\|")) {
                    final String trimmed = param.trim();
                    if (trimmed.equals("Condition$ " + condition) || trimmed.equals("Activation$ " + condition)
                            || trimmed.equals(condition + "$ True")
                            || value.contains("Type$ Count")
                            && trimmed.startsWith("Expression$ " + condition + ".")) {
                        return true;
                    }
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
                || "True".equalsIgnoreCase(trait.getParam(condition))
                || condition.equals(trait.getParam("Condition"))
                || condition.equals(trait.getParam("Activation"))
                || trait instanceof SpellAbility
                && "Count".equals(((SpellAbility) trait).getParam("Type"))
                && ((SpellAbility) trait).getParamOrDefault("Expression", "").startsWith(condition + ".")
                || "Threshold".equals(condition) && comparesThresholdCount(trait);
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
        if (!script.contains("SVarCompare$")) {
            return false;
        }
        String name = null;
        String comparison = null;
        for (String param : script.split("\\|")) {
            final String[] pair = param.trim().split("\\$ ", 2);
            if (pair.length != 2) {
                continue;
            }
            if ("BranchConditionSVar".equals(pair[0]) || "ConditionCheckSVar".equals(pair[0])
                    || "CheckSVar".equals(pair[0])) {
                name = pair[1];
            } else if ("BranchConditionSVarCompare".equals(pair[0]) || "ConditionSVarCompare".equals(pair[0])
                    || "SVarCompare".equals(pair[0])) {
                comparison = pair[1];
            }
        }
        return name != null && isThresholdCount(card.getSVar(name), comparison);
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
        int spells = 0;
        int cards = 0;
        int reusable = 0;
        int creatures = 0;
        int permanents = 0;
        int totalCmc = 0;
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
            totalCmc += card.getCMC();
            if (isReusable(card)) {
                reusable++;
            }
        }
        return (payoffs.spellCount ? Math.min(spells, 6) * 20 : 0)
                + (payoffs.delve ? Math.min(cards, 6) * 15 : 0)
                + (payoffs.escape ? escapeFuelValue(ai) : 0)
                + (payoffs.spellMastery ? Math.min(spells, 2) * 10 : 0)
                + (payoffs.undergrowth ? Math.min(creatures, 6) * 15 : 0)
                + (payoffs.descend ? Math.min(permanents, 8) * 10 : 0)
                + (payoffs.graveyardReanimation ? Math.min(creatures, 4) * 20 : 0)
                + (payoffs.collectEvidence ? Math.min(totalCmc, 12) * 5 : 0)
                + (payoffs.leavingGraveyard ? Math.min(cards, 6) * 10 : 0)
                + (payoffs.threshold ? Math.min(cards, 7) * 5 : 0)
                + (payoffs.delirium ? Math.min(AbilityUtils.countCardTypesFromList(ai.getCardsIn(ZoneType.Graveyard), false), 4) * 10 : 0)
                + Math.min(reusable, 3) * 12;
    }
}
