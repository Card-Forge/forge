package forge.game.ability.effects;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;

import forge.game.Game;
import forge.game.GameEntityCounterTable;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CounterType;
import forge.game.player.Player;
import forge.game.player.PlayerController;
import forge.game.player.PlayerController.BinaryChoiceType;
import forge.game.spellability.SpellAbility;
import forge.util.Expressions;
import forge.util.Lang;
import forge.util.Localizer;

/**
 * API for adding counters to or subtracting existing counters from a target.
 *
 */
public class CountersPutOrRemoveEffect extends SpellAbilityEffect {
    @Override
    protected String getStackDescription(SpellAbility sa) {
        if (sa.hasParam("AddConditionSVar")) {
            return "Add StackDescription for AddOrRemoveCounter line with condition!";
        }
        final StringBuilder sb = new StringBuilder();
        final Player pl = sa.hasParam("DefinedPlayer") ?
                AbilityUtils.getDefinedPlayers(sa.getHostCard(), sa.getParam("DefinedPlayer"), sa).getFirst()
                : sa.getActivatingPlayer();
        sb.append(pl.getName());

        if (sa.hasParam("CounterType")) {
            CounterType ctype = CounterType.getType(sa.getParam("CounterType"));
            sb.append(" puts a ").append(ctype.getName());
            sb.append(" counter on or removes a ").append(ctype.getName()).append(" counter from ");
        } else {
            sb.append(" removes a counter from or puts another of those counters on ");
        }

        sb.append(Lang.joinHomogenous(getDefinedCardsOrTargeted(sa))).append(".");

        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        final int counterAmount = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("CounterNum", "1"), sa);

        if (counterAmount <= 0) {
            return;
        }

        CounterType ctype = null;
        if (sa.hasParam("CounterType")) {
            ctype = CounterType.getType(sa.getParam("CounterType"));
        }

        final Player pl = AbilityUtils.getDefinedPlayers(source, sa.getParam("DefinedPlayer"), sa).getFirst();
        final boolean eachExisting = sa.hasParam("EachExistingCounter");

        GameEntityCounterTable table = new GameEntityCounterTable();
        GameEntityCounterTable removeTable = new GameEntityCounterTable();

        for (final Card tgtCard : getDefinedCardsOrTargeted(sa)) {
            Card gameCard = game.getCardState(tgtCard, null);
            // gameCard is LKI in that case, the card is not in game anymore
            // or the timestamp did change
            // this should check Self too
            if (gameCard == null || !tgtCard.equalsWithGameTimestamp(gameCard)) {
                continue;
            }
            if (sa.hasParam("Optional") && !pl.getController().confirmAction(sa, null,
                    Localizer.getInstance().getMessage("lblWouldYouLikePutRemoveCounters", ctype.getName(),
                            gameCard.getTranslatedName()), gameCard, PlayerController.affectedCardsParams(Collections.singletonList(gameCard)))) {
                continue;
            }
            if (gameCard.hasCounters()) {
                if (eachExisting) {
                    for (CounterType listType : Lists.newArrayList(gameCard.getCounters().elementSet())) {
                        addOrRemoveCounter(sa, gameCard, listType, counterAmount, table, removeTable, pl);
                    }
                } else {
                    addOrRemoveCounter(sa, gameCard, ctype, counterAmount, table, removeTable, pl);
                }
            } else if (!eachExisting && ctype != null) {
                gameCard.addCounter(ctype, counterAmount, pl, table);
            }
        }
        table.replaceCounterEffect(game, sa);
        removeTable.replaceRemoveCounterEffect(game, sa);
    }

    private void addOrRemoveCounter(final SpellAbility sa, final Card tgtCard, CounterType ctype,
            final int counterAmount, GameEntityCounterTable table, GameEntityCounterTable removeTable, final Player pl) {
        final PlayerController pc = pl.getController();

        Map<String, Object> params = Maps.newHashMap();
        params.put("Target", tgtCard);

        List<CounterType> list = Lists.newArrayList(tgtCard.getCounters().elementSet());
        if (ctype != null) {
            list = Lists.newArrayList(ctype);
        }

        String prompt = Localizer.getInstance().getMessage("lblSelectCounterTypeToAddOrRemove");
        CounterType chosenType = pc.chooseCounterType(list, sa, prompt, params);

        boolean putCounter;
        if (sa.hasParam("RemoveConditionSVar")) {
            final Card host = sa.getHostCard();
            final int value = AbilityUtils.calculateAmount(host, sa.getParam("RemoveConditionSVar"), sa);
            final String compare = sa.getParamOrDefault("RemoveConditionSVarCompare", "GE1");
            final String operator = compare.substring(0, 2);
            final String operand = compare.substring(2);
            final int operandValue = AbilityUtils.calculateAmount(host, operand, sa);

            putCounter = !Expressions.compare(value, operator, operandValue);
        } else {
            boolean canReceive = tgtCard.canReceiveCounters(ctype);
            boolean canRemove = tgtCard.canRemoveCounters(ctype);
            if (!canReceive && !canRemove) {
                return;
            }
            if (canReceive && !canRemove) {
                putCounter = true;
            } else if (!canReceive && canRemove) {
                putCounter = false;
            } else {
                params.put("CounterType", chosenType);
                prompt = Localizer.getInstance().getMessage("lblWhatToDoWithTargetCounter", chosenType.getName(), tgtCard.getTranslatedName()) + " ";
                putCounter = pc.chooseBinary(sa, prompt, BinaryChoiceType.AddOrRemove, params);
            }
        }

        if (putCounter) {
            tgtCard.addCounter(chosenType, counterAmount, pl, table);
        } else {
            tgtCard.subtractCounter(chosenType, counterAmount, pl, removeTable);
            if (sa.hasParam("RememberRemovedCards")) {
                sa.getHostCard().addRemembered(tgtCard);
            }
        }
    }
}
