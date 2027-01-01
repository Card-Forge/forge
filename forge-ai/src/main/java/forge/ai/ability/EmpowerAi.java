package forge.ai.ability;

import forge.ai.AiAbilityDecision;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtilCard;
import forge.ai.SpellAbilityAi;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.Map;

public class EmpowerAi extends SpellAbilityAi {
    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        final Player recipient = getTargetPlayers(sa).getFirst();
        final int amount = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("Num", "1"), sa);
        // A standalone Empower is useful when it adds loyalty to our side.
        // Leave the usual phase, condition and cost checks in SpellAbilityAi intact.
        if (recipient == null || recipient.isOpponentOf(ai) || amount <= 0) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    protected Card chooseSingleCard(final Player ai, final SpellAbility sa, final Iterable<Card> options,
            final boolean isOptional, final Player targetedPlayer, final Map<String, Object> params) {
        // EmpowerEffect supplies only eligible tokens controlled by the recipient.
        return ComputerUtilCard.getBestAI(options);
    }
}
