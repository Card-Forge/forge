package forge.ai;

import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.cost.CostPart;
import forge.game.cost.CostTapType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.Comparator;
import java.util.stream.Collectors;

/** AI policy for selecting the optional Harmonize tap before affordability filtering. */
public final class HarmonizeAiPayment {
    private static final String TAP_DESCRIPTION = "creature for Harmonize";

    private HarmonizeAiPayment() { }

    private static Cost tapCost(final int power) {
        return new Cost("tapXType<1/Creature.powerEQ" + power + "/" + TAP_DESCRIPTION + ">", false);
    }

    /** Prepare a payment on a new ability, with no board changes or human-controller choices. */
    public static SpellAbility prepare(final SpellAbility source, final Player player) {
        if (!player.getController().isAI() || !source.isSpell() || source.isCopied() || !source.isHarmonize()
                || source.getKeyword() == null || source.hasOptionalKeywordAmount(source.getKeyword())) {
            return source;
        }
        for (final int power : player.getCreaturesInPlay().stream().filter(c -> !c.isTapped())
                .map(Card::getNetPower).filter(n -> n > 0).distinct().sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
            final SpellAbility preview = source.copy();
            preview.setActivatingPlayer(player);
            preview.getPayCosts().add(tapCost(power));
            preview.setOptionalKeywordAmount(preview.getKeyword(), power);
            if (ComputerUtilCost.canPayCost(preview, player, false)) {
                return preview;
            }
        }
        // Explicit decline: the normal controller-neutral cost pipeline must not ask about Harmonize again.
        final SpellAbility declined = source.copy();
        declined.setActivatingPlayer(player);
        declined.setOptionalKeywordAmount(declined.getKeyword(), 0);
        return declined;
    }

    private static boolean isHarmonizeTap(final CostPart cost) {
        return cost instanceof CostTapType && TAP_DESCRIPTION.equals(cost.getTypeDescription());
    }

    private static boolean exactTap(final CostPart cost, final int power) {
        return isHarmonizeTap(cost) && "1".equals(cost.getAmount()) && ("Creature.powerEQ" + power).equals(cost.getType());
    }

    /** Copy an existing optional choice, distinguishing decline from a paid zero-power tap, with no double charge. */
    public static boolean copySelectedPayment(final SpellAbility source, final SpellAbility destination) {
        if (!source.isHarmonize() || !destination.isHarmonize() || !source.hasOptionalKeywordAmount(source.getKeyword())) {
            return true;
        }
        final int power = source.getOptionalKeywordAmount(source.getKeyword());
        final var orig = source.getPayCosts().getCostParts().stream().filter(HarmonizeAiPayment::isHarmonizeTap).collect(Collectors.toList());
        final var copy = destination.getPayCosts().getCostParts().stream().filter(HarmonizeAiPayment::isHarmonizeTap).collect(Collectors.toList());
        if (orig.size() > 1 || copy.size() > 1 || (orig.isEmpty() && (power != 0 || !copy.isEmpty()))
                || (!orig.isEmpty() && !exactTap(orig.get(0), power)) || (!copy.isEmpty() && !exactTap(copy.get(0), power))) {
            return false;
        }
        if (!orig.isEmpty() && copy.isEmpty()) {
            destination.getPayCosts().add(tapCost(power));
        }
        destination.setOptionalKeywordAmount(destination.getKeyword(), power);
        return true;
    }
}
