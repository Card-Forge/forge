package forge.game.ability.effects;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import forge.game.ability.AbilityKey;
import forge.game.trigger.TriggerType;
import forge.util.Expressions;
import org.apache.commons.lang3.StringUtils;

import com.google.common.collect.Lists;

import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.util.Aggregates;
import forge.util.Lang;
import forge.util.Localizer;
import forge.util.collect.FCollection;

public class CharmEffect extends SpellAbilityEffect {

    public static List<AbilitySub> makePossibleOptions(final SpellAbility sa) {
        final Card source = sa.getHostCard();
        List<String> restriction = null;

        if (sa.hasParam("ChoiceRestriction")) {
            restriction = source.getChosenModes(sa, sa.getParam("ChoiceRestriction"));
        }

        List<AbilitySub> choices = Lists.newArrayList(sa.getAdditionalAbilityList("Choices"));

        if (source.getZone() != null) {
            List<AbilitySub> toRemove = Lists.newArrayList();
            for (AbilitySub ch : choices) {
                // 603.3c If one of the modes would be illegal, that mode can't be chosen.
                if ((ch.usesTargeting() && ch.getMinTargets() > 0 &&
                        ch.getTargetRestrictions().getNumCandidates(ch) == 0) ||
                        (restriction != null && restriction.contains(ch.getDescription()))) {
                    toRemove.add(ch);
                }
            }
            choices.removeAll(toRemove);
        }

        int indx = 1;
        // set CharmOrder
        for (AbilitySub sub : choices) {
            sub.setSVar("CharmOrder", Integer.toString(indx));
            indx++;
        }
        return choices;
    }

    public static String makeFormatedDescription(SpellAbility sa) {
        return makeFormatedDescription(sa, true);
    }
    public static String makeFormatedDescription(SpellAbility sa, boolean includeChosen) {
        Card source = sa.getHostCard();

        // list every printed mode, makeChoices filters the ones that can be chosen
        List<AbilitySub> list = Lists.newArrayList(sa.getAdditionalAbilityList("Choices"));
        String numParam = sa.getParamOrDefault("CharmNum", "1");
        boolean isX = numParam.equals("X");
        boolean repeat = sa.hasParam("CanRepeatModes");
        int num = 0;
        boolean additionalDesc = sa.hasParam("AdditionalDescription");
        boolean optional = sa.hasParam("Optional");
        // hotfix for complex cards when using getCardForUi
        if (source.getController() == null && !StringUtils.isNumeric(numParam) && additionalDesc && !optional) {
            // using getCardForUi game is not set, so can't guess max charm
            num = Integer.MAX_VALUE;
        } else {
            // fallback needed while ability building
            if (sa.getActivatingPlayer() == null) {
                sa.setActivatingPlayer(source.getController());
            }
            if (!isX) {
                num = AbilityUtils.calculateAmount(source, numParam, sa);
                if (!repeat) {
                    num = Math.min(num, list.size());
                }
            }
        }
        final int min = sa.hasParam("MinCharmNum") ? AbilityUtils.calculateAmount(source, sa.getParam("MinCharmNum"), sa) : num;

        boolean random = sa.hasParam("Random");
        boolean limit = sa.hasParam("ActivationLimit");
        boolean gameLimit = sa.hasParam("GameActivationLimit");
        boolean oppChooses = "Opponent".equals(sa.getParam("Chooser"));
        boolean spree = source.hasKeyword(Keyword.SPREE);
        boolean tiered = source.hasKeyword(Keyword.TIERED);

        StringBuilder sb = new StringBuilder();
        sb.append(sa.getCostDescription());

        if (!spree && !tiered) {
            sb.append(oppChooses ? "An opponent chooses " : "Choose ");
            if (isX) {
                sb.append(sa.hasParam("MinCharmNum") && min == 0 ? "up to " : "").append("X");
            } else if (num == min || num == Integer.MAX_VALUE) {
                sb.append(num == 0 ? "up to that many" : Lang.getNumeral(min));
            } else if (min == 0 && num == sa.getParam("Choices").split(",").length) {
                sb.append("any number ");
            } else if (min == 0) {
                sb.append("up to ").append(Lang.getNumeral(num));
            } else {
                sb.append(Lang.getNumeral(min)).append(" or ").append(list.size() == 2 ? "both" : "more");
            }
        }

        if (sa.hasParam("Pawprint")) {
            sb.append("{P} worth of modes");
        }

        if (sa.hasParam("ChoiceRestriction")) {
            String rest = sa.getParam("ChoiceRestriction");
            if (rest.equals("ThisGame")) {
                sb.append(" that hasn't been chosen");
            } else if (rest.equals("ThisTurn")) {
                sb.append(" that hasn't been chosen this turn");
            } else if (rest.equals("YourLastCombat")) {
                sb.append(" that wasn't chosen during your last combat");
            }
        }

        if (random) {
            sb.append(" at random.");
        }
        if (repeat) {
            sb.append(". You may choose the same mode more than once.");
        }
        if (limit) {
            int limitNum = AbilityUtils.calculateAmount(source, sa.getParam("ActivationLimit"), sa);
            if (limitNum == 1) {
                sb.append(". Activate only once each turn.");
            } else {
                sb.append(". Additional code needed in CharmEffect.");
            }
        }
        if (gameLimit) {
            int limitNum = AbilityUtils.calculateAmount(source, sa.getParam("GameActivationLimit"), sa);
            if (limitNum == 1) {
                sb.append(". Activate only once.");
            } else {
                sb.append(". Additional code needed in CharmEffect.");
            }
        }

        if (additionalDesc) {
            String addDescS = sa.getParam("AdditionalDescription");
            if (optional) {
                sb.append(". ").append(addDescS.trim());
            } else if (addDescS.startsWith(("."))) {
                sb.append(addDescS.trim());
            } else if (addDescS.startsWith("where X")) {
                sb.append(", ").append(addDescS.trim()).append(" \u2014");
            } else {
                sb.append(" ").append(addDescS.trim());
            }
        }

        if (!includeChosen) {
            sb.append(num == 1 ? " mode." : " modes.");
        } else if (!list.isEmpty()) {
            if (!spree && !tiered) {
                if (!repeat && !additionalDesc && !limit && !gameLimit) {
                    sb.append(" \u2014");
                }
                sb.append("\r\n");
            }
            for (AbilitySub sub : list) {
                if (spree) {
                    sb.append("+ " + new Cost(sub.getParam("ModeCost"), false).toSimpleString() + " \u2014 ");
                } else if (tiered) {
                    sb.append("\u2022 ").append(sub.getParam("PrecostDesc")).append(" \u2014 ");
                    sb.append(new Cost(sub.getParam("ModeCost"), false).toSimpleString() + " \u2014 ");
                } else if (sub.hasParam("Pawprint")) {
                    sb.append(StringUtils.repeat("{P}", Integer.parseInt(sub.getParam("Pawprint"))) + " \u2014 ");
                } else {
                    sb.append("\u2022 ");
                }
                sb.append(sub.getParam("SpellDescription"));
                sb.append("\r\n");
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        // all chosen modes have been chained as subabilities to this sa.
        // so nothing to do in this resolve
    }

    @Override
    protected String getStackDescription(SpellAbility sa) {
        // StackDescription based on Chosen SubAbilities allowed in chainAbilities
        return "";
    }

    private static void faceDilemma(final Player chooser, final boolean random) {
        chooser.incDilemmasFacedThisTurn();
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(chooser);
        if (random) {
            runParams.put(AbilityKey.Random, true);
        }
        // Modes are chosen while casting/activating, before costs are paid and before the stack is frozen.
        // Hold the trigger as waiting so it only goes on the stack once the spell/ability was actually put on
        // the stack (unfreezeStack runs waiting triggers); if the player backs out, GameActionUtil.rollbackAbility
        // clears the waiting triggers so "whenever you face a dilemma" doesn't fire for a cancelled cast.
        chooser.getGame().getTriggerHandler().runTrigger(TriggerType.FacesDilemma, runParams, true);
    }

    public static boolean makeChoices(SpellAbility sa) {
        // CR 700.2g
        if (sa.isCopied()) {
            return true;
        }

        // reset all previous choices
        sa.setSubAbility(null);

        List<AbilitySub> choices = makePossibleOptions(sa);

        // Entwine does use all Choices
        if (sa.isEntwine()) {
            // CR 601.2c each of them needs its targets
            if (choices.size() < sa.getAdditionalAbilityList("Choices").size()) {
                return false;
            }
            chainAbilities(sa, choices);
            return true;
        }

        final Card source = sa.getHostCard();
        final Player activator = sa.getActivatingPlayer();

        boolean canRepeat = sa.hasParam("CanRepeatModes");
        int num = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("CharmNum", "1"), sa);
        final int min = sa.hasParam("MinCharmNum") ? AbilityUtils.calculateAmount(source, sa.getParam("MinCharmNum"), sa) : num;

        if (!canRepeat) {
            // not enough choices
            if (min > choices.size()) {
                return false;
            }
            num = Math.min(num, choices.size());
        }

        boolean isOptional = sa.hasParam("Optional");
        if (isOptional && !activator.getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblWouldYouLikeCharm", source.getTranslatedName()), null)) {
            return false;
        }

        if (sa.hasParam("Random")) {
            boolean random = true;
            if (sa.getParam("Random").equals("Compare")) {
                String compare = sa.getParam("RandomCompare");
                int value = AbilityUtils.calculateAmount(source, sa.getParam("RandomCompareSVar"), sa);
                random = Expressions.compare(value, compare.substring(0, 2), Integer.parseInt(compare.substring(2)));
            }
            if (random) {
                List<AbilitySub> randomChosen = Aggregates.random(choices, num);
                chainAbilities(sa, randomChosen);
                if (!randomChosen.isEmpty()) {
                    faceDilemma(activator, true);
                }
                return true;
            }
        }

        Player chooser = sa.getActivatingPlayer();

        if (sa.hasParam("Chooser")) {
            // Three modal cards require you to choose a player to make the modal choice'
            // Two of these also reference the chosen player during the spell effect

            //String choosers = sa.getParam("Chooser");
            FCollection<Player> opponents = activator.getOpponents(); // all cards have Choser$ Opponent, so it's hardcoded here
            chooser = activator.getController().chooseSingleEntityForEffect(opponents, sa, "Choose an opponent", null);
            sa.setChoosingPlayer(chooser);
        }

        List<AbilitySub> chosen = chooser.getController().chooseModeForAbility(sa, choices, min, num, canRepeat);
        chainAbilities(sa, chosen);

        if (chosen != null && !chosen.isEmpty()) {
            faceDilemma(chooser, false);
        }

        // trigger without chosen modes are removed from stack
        if (sa.isTrigger()) {
            return chosen != null && !chosen.isEmpty();
        }

        // for spells and activated abilities it is possible to chose zero if minCharmNum allows it
        return true;
    }

    /** How many modes were chosen for the spell or ability. The text of a card spliced onto it comes after them and is no mode (CR 702.47). */
    public static int countChosenModes(final SpellAbility sa) {
        int modes = 0;
        for (SpellAbility sub = sa; sub != null; sub = sub.getSubAbility()) {
            if (sub.hasSVar("CharmOrder")) {
                modes = Math.max(modes, sub.getSVarInt("CharmOrder"));
            }
        }
        return modes;
    }

    public static void chainAbilities(SpellAbility sa, List<AbilitySub> chosen) {
        if (chosen == null) {
            return;
        }

        // Sort Chosen by SA order
        chosen.sort(Comparator.comparingInt(o -> o.getSVarInt("CharmOrder")));

        int indx = 1;
        for (AbilitySub sub : chosen) {
            // Clone the chosen, just in case the same subAb gets chosen multiple times
            AbilitySub clone = (AbilitySub)sub.copy(sa.getActivatingPlayer());

            clone.setSVar("CharmOrder", Integer.toString(indx));
            indx++;

            // make StackDescription be the SpellDescription if it doesn't already have one
            if (!clone.hasParam("StackDescription")) {
                clone.putParam("StackDescription", "SpellDescription");
            }

            // add Clone to Tail of sa
            sa.appendSubAbility(clone);
        }
    }

}
