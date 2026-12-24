package forge.ai.simulation;

import forge.game.GameActionUtil;
import forge.game.GameObject;
import forge.game.cost.Cost;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

final class SpellAbilityChoiceCopier {
    private SpellAbilityChoiceCopier() {
    }

    static SpellAbility copyCastChoices(SpellAbility source, SpellAbility destination, Player player) {
        if (source.hasParam("WithoutManaCost") && !destination.hasParam("WithoutManaCost")) {
            destination = destination.copyWithNoManaCost(player);
        }

        if (source.getOptionalCosts().iterator().hasNext()) {
            List<OptionalCostValue> costs = GameActionUtil.getOptionalCostValues(destination);
            costs.removeIf(cost -> !source.isOptionalCostPaid(cost.getType()));
            destination = GameActionUtil.addOptionalCosts(destination, costs);
        }

        copyKeywordChoices(source, destination);
        // The fresh alternative ability needs the optional tap cost as well as the reduction.
        if (source.isHarmonize() && destination.isHarmonize() && source.hasOptionalKeywordAmount(source.getKeyword())) {
            final int power = source.getOptionalKeywordAmount(source.getKeyword());
            destination.getPayCosts().add(new Cost("tapXType<1/Creature.powerEQ" + power + "/creature for Harmonize>", false));
            destination.setOptionalKeywordAmount(destination.getKeyword(), power);
        }
        destination.setCastFromPlayEffect(source.isCastFromPlayEffect());
        destination.setXManaCostPaid(source.getXManaCostPaid());
        return copyChosenModes(source, destination) ? destination : null;
    }

    static void copyTargets(SpellAbility source, SpellAbility destination,
            Function<GameObject, GameObject> gameObjectMapper) {
        if (source == destination) {
            return;
        }
        for (SpellAbility sourceAbility = source, destinationAbility = destination;
                sourceAbility != null && destinationAbility != null;
                sourceAbility = sourceAbility.getSubAbility(),
                        destinationAbility = destinationAbility.getSubAbility()) {
            if (!sourceAbility.usesTargeting()) {
                continue;
            }
            // A copied ability can still hold the original game's targets; drop them before mapping.
            destinationAbility.resetTargets();
            for (GameObject sourceTarget : sourceAbility.getTargets()) {
                GameObject destinationTarget = gameObjectMapper.apply(sourceTarget);
                destinationAbility.getTargets().add(destinationTarget);
                if (sourceAbility.isDividedAsYouChoose()) {
                    // a target that has no share yet (Comet Storm before its damage is divided) is not an allocation of 0:
                    // unboxing the null ended a whole game with a NullPointerException
                    final Integer share = sourceAbility.getDividedValue(sourceTarget);
                    if (share != null) {
                        destinationAbility.addDividedAllocation(destinationTarget, share);
                    }
                }
            }
        }
    }

    private static void copyKeywordChoices(SpellAbility source, SpellAbility destination) {
        if (source.getOptionalKeywords().isEmpty()) {
            return;
        }
        for (KeywordInterface sourceKeyword : source.getHostCard().getKeywords()) {
            if (!source.hasOptionalKeywordAmount(sourceKeyword)) {
                continue;
            }
            for (KeywordInterface destinationKeyword : destination.getHostCard().getKeywords()) {
                if (sourceKeyword.getKeyword() == destinationKeyword.getKeyword()
                        && Objects.equals(sourceKeyword.getOriginal(), destinationKeyword.getOriginal())) {
                    destination.setOptionalKeywordAmount(destinationKeyword, source.getOptionalKeywordAmount(sourceKeyword));
                    break;
                }
            }
        }
    }

    private static boolean copyChosenModes(SpellAbility source, SpellAbility destination) {
        if (source.getChosenList() == null) {
            return true;
        }

        List<AbilitySub> choices = destination.getAdditionalAbilityList("Choices");
        List<AbilitySub> chosen = new ArrayList<>();
        for (AbilitySub sourceMode : source.getChosenList()) {
            AbilitySub destinationMode = choices.stream()
                    .filter(choice -> Objects.equals(
                            choice.getParam("SpellDescription"),
                            sourceMode.getParam("SpellDescription")))
                    .findFirst().orElse(null);
            if (destinationMode == null) {
                return false;
            }
            chosen.add(destinationMode);
        }
        destination.setChosenList(chosen);
        return true;
    }
}
