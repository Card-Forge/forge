package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.AbilityKey;
import forge.game.CardTraitBase;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.Map;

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

    /** What the player's graveyard is for, read once from the zones where each kind of payoff does its work. */
    private static final class Payoffs {
        boolean spellCount;
        boolean delve;
        boolean libraryEnabler;
        boolean escape;
        boolean delirium;
        boolean threshold;

        Payoffs(final Player player, final boolean includePrivateZones) {
            final ZoneType[] zones = includePrivateZones
                    ? new ZoneType[] { ZoneType.Hand, ZoneType.Library, ZoneType.Battlefield }
                    : new ZoneType[] { ZoneType.Battlefield };
            for (ZoneType zone : zones) {
                for (Card card : player.getCardsIn(zone)) {
                    if (zone != ZoneType.Battlefield) {
                        spellCount = spellCount || countsOwnSpells(card);
                        delve = delve || card.hasKeyword(Keyword.DELVE);
                        libraryEnabler = libraryEnabler || zone == ZoneType.Library && (card.hasKeyword(Keyword.DREDGE)
                                || card.hasKeyword(Keyword.FLASHBACK) || card.hasKeyword(Keyword.ESCAPE));
                    }
                    delirium = delirium || hasCondition(card, "Delirium");
                    threshold = threshold || hasCondition(card, "Threshold");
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

    /** Whether the player has a payoff that can benefit from more cards in the graveyard. */
    public static boolean wantsFuel(final Player ai) {
        return new Payoffs(ai, true).any(ai);
    }

    /** Whether visible cards give an opponent a reason to want a larger graveyard. */
    public static boolean hasVisibleFuelPayoff(final Player player) {
        final Payoffs payoffs = new Payoffs(player, false);
        return payoffs.escape || payoffs.delirium && !player.hasDelirium()
                || payoffs.threshold && !player.hasThreshold();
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
            final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(card);
            params.put(AbilityKey.CardLKI, card);
            params.put(AbilityKey.Origin, ZoneType.Library);
            params.put(AbilityKey.Destination, ZoneType.Graveyard);
            params.put(AbilityKey.EffectOnly, true);
            boolean redirected = false;
            for (ReplacementEffect re : player.getGame().getReplacementHandler()
                    .getReplacementList(ReplacementType.Moved, params, ReplacementLayer.Other)) {
                final SpellAbility redirect = re.ensureAbility();
                if (redirect != null && redirect.getApi() == ApiType.ChangeZone
                        && !"Graveyard".equals(redirect.getParam("Destination"))) {
                    redirected = true;
                    break;
                }
            }
            if (!redirected) {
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
        return (payoffs.spellCount ? Math.min(spells, 6) * 20 : 0)
                + (payoffs.delve ? Math.min(cards, 6) * 15 : 0)
                + (payoffs.escape ? Math.min(Math.max(cards - 1, 0), 4) * 12 : 0)
                + (payoffs.threshold ? Math.min(cards, 7) * 5 : 0)
                + (payoffs.delirium ? Math.min(AbilityUtils.countCardTypesFromList(ai.getCardsIn(ZoneType.Graveyard), false), 4) * 10 : 0)
                + Math.min(reusable, 3) * 12;
    }
}
