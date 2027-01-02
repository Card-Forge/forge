package forge.game.ability.effects;

import java.util.*;
import java.util.Map.Entry;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multiset;
import com.google.common.collect.Sets;

import forge.card.MagicColor;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameEntityCounterTable;
import forge.game.GameLogEntryType;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.event.GameEventAddLog;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerController;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetRestrictions;
import forge.game.staticability.StaticAbilityAdapt;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.*;

public class CountersPutEffect extends SpellAbilityEffect {
    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();
        final Card card = sa.getHostCard();
        final String who = sa.getActivatingPlayer().getName();
        boolean pronoun = false;

        if (sa.hasParam("IfDesc")) {
            final String ifD = sa.getParam("IfDesc");
            if (ifD.equals("True")) {
                String ifDesc = sa.getDescription();
                if (ifDesc.contains(",")) {
                    if (ifDesc.contains(" you ")) {
                        ifDesc = ifDesc.replaceFirst(" you ", " " + who + " ");
                        pronoun = true;
                        if (ifDesc.contains(" you ")) {
                            ifDesc = ifDesc.replaceAll(" you ", " they ");
                        }
                        if (ifDesc.contains(" your ")) {
                            ifDesc = ifDesc.replaceAll(" your ", " their ");
                        }
                    }
                    sb.append(ifDesc, 0, ifDesc.indexOf(",") + 1);
                } else {
                    sb.append("[CountersPutEffect IfDesc parsing error]");
                }
            } else {
                sb.append(ifD);
            }
            sb.append(" ");
        }

        sb.append(pronoun ? "they" : who).append(" ");
        final String typeName = sa.hasParam("CounterType") && !"ExistingCounter".equals(sa.getParam("CounterType"))
                ? CounterType.getType(sa.getParam("CounterType")).getName().toLowerCase() : "";

        final List<String> playerCounters = Arrays.asList("energy", "experience", "poison", "ticket");
        if (playerCounters.contains(typeName)) {
            sb.append(pronoun ? "get " : "gets ");
            sb.append(Lang.nounWithNumeralExceptOne(AbilityUtils.calculateAmount(card,
                    sa.getParamOrDefault("CounterNum", "1"), sa), (typeName.isEmpty() ? "counter" : typeName + " counter")));
            sb.append(".");
            return sb.toString();
        }

        String desc = sa.getDescription();
        // a "for each" after ", then" belongs to the next part of the ability ("put a counter, then draw a card for each ...")
        // and one inside a quoted ability ("... unless you pay {1} for each music counter on it") is not this effect's
        final int quote = desc.indexOf('"');
        boolean forEach = desc.contains(" for each") && (!desc.contains(", then") || desc.indexOf(", then") > desc.indexOf(" for each"))
                && (quote < 0 || desc.indexOf(" for each") < quote);
        if (sa.hasParam("CounterTypes")) {
            if (desc.contains("Put ") && desc.contains(" on ")) {
                desc = desc.substring(desc.indexOf("Put "), desc.indexOf(" on ") + 4)
                        .replaceFirst("Put ", "puts ");
            }
            sb.append(desc).append(Lang.joinHomogenous(getTargets(sa))).append(".");
            return sb.toString();
        }
        // skip the StringBuilder if no targets are chosen ("up to" scenario)
        if (sa.usesTargeting()) {
            final List<Card> targetCards = getTargetCards(sa);
            if (targetCards.isEmpty()) {
                return "";
            }
        }

        final int amount = AbilityUtils.calculateAmount(card, sa.getParamOrDefault("CounterNum", "1"), sa);

        if (sa.hasParam("Bolster")) {
            sb.append("bolsters ").append(amount).append(".");
            return sb.toString();
        }
        boolean divAsChoose = sa.isDividedAsYouChoose();
        final boolean divRandom = sa.hasParam("DividedRandomly");
        if (divAsChoose) {
            sb.append(pronoun ? "distribute " : "distributes ");
        } else if (divRandom) {
            sb.append(pronoun ? "randomly distribute " : "randomly distributes ");
        } else {
            sb.append(pronoun ? "put " : "puts ");
        }
        if (sa.hasParam("UpTo")) {
            sb.append("up to ");
        }

        sb.append(Lang.nounWithNumeralExceptOne(amount, (typeName.isEmpty() ? "counter" : typeName + " counter")));
        sb.append(divAsChoose || divRandom ? " among " : " on ");

        // special handling for multiple Defined
        if (sa.hasParam("Defined") && sa.getParam("Defined").contains(" & ")) {
            String[] def = sa.getParam("Defined").split(" & ");
            for (int i = 0; i < def.length; i++) {
                sb.append(AbilityUtils.getDefinedEntities(card, def[i], sa).toString()
                        .replaceAll("[\\[\\]]", ""));
                if (i + 1 < def.length) {
                    sb.append(" and ");
                    sb.append(Lang.nounWithNumeralExceptOne(amount, (typeName.isEmpty() ? "counter" : typeName + " counter"))).append(" on ");
                }
            }
            // if use targeting we show all targets and corresponding counters
        } else if (sa.usesTargeting()) {
            final List<Card> targetCards = getTargetCards(sa);
            for (int i = 0; i < targetCards.size(); i++) {
                Card targetCard = targetCards.get(i);
                sb.append(targetCard);
                Integer v = sa.getDividedValue(targetCard);
                if (v != null) // fix null counter stack description
                    sb.append(" (").append(v).append(v == 1 ? " counter)" : " counters)");

                if (i == targetCards.size() - 2) {
                    sb.append(" and ");
                } else if (i + 1 < targetCards.size()) {
                    sb.append(", ");
                }
            }
        } else if (sa.hasParam("Choices")) {
            int n = AbilityUtils.calculateAmount(card, sa.getParamOrDefault("ChoiceAmount", "1"), sa);
            String what = sa.hasParam("ChoicesDesc") ? sa.getParam("ChoicesDesc") : Lang.getInstance().describeValidList(sa.getParam("Choices"));
            sb.append(Lang.nounWithNumeralExceptOne(n, what));
        } else {
            final List<Card> targetCards = getTargetCards(sa);
            final Iterator<Card> it = targetCards.iterator();
            while (it.hasNext()) {
                final Card targetCard = it.next();
                if (targetCard.isFaceDown()) {
                    sb.append("Morph");
                } else {
                    sb.append(targetCard);
                }

                if (it.hasNext()) {
                    sb.append(", ");
                }
            }
        }
        sb.append(forEach ? desc.substring(desc.indexOf(" for each")) : ".");
        return sb.toString();
    }

    protected void resolvePerType(SpellAbility sa, Player placer, CounterType counterType, int counterAmount,
                                  GameEntityCounterTable table, boolean stopForTypes) {
        final Card card = sa.getHostCard();
        final Game game = card.getGame();
        final Player activator = sa.getActivatingPlayer();
        final PlayerController pc = activator.getController();
        final boolean etbcounter = sa.hasParam("ETB");

        boolean existingCounter = "ExistingCounter".equals(sa.getParam("CounterType"));
        boolean eachExistingCounter = sa.hasParam("EachExistingCounter");
        boolean putOnEachOther = sa.hasParam("PutOnEachOther");
        boolean putOnDefined = sa.hasParam("PutOnDefined");

        // with Choices the receivers are picked after this question, so there are no affected cards yet
        if (sa.hasParam("Optional") && !pc.confirmAction
                (sa, null, Localizer.getInstance().getMessage("lblDoYouWantPutCounter"), sa.hasParam("Choices") ? null
                        : PlayerController.affectedCardsParams(getDefinedEntitiesOrTargeted(sa, "Defined")))) {
            return;
        }

        List<GameEntity> tgtObjects = Lists.newArrayList();
        int divrem = 0;
        if (sa.hasParam("Choices") && (counterType != null || putOnEachOther || putOnDefined)) {
            ZoneType choiceZone = ZoneType.Battlefield;
            if (sa.hasParam("ChoiceZone")) {
                choiceZone = ZoneType.smartValueOf(sa.getParam("ChoiceZone"));
            }
            Player chooser = activator;
            if (sa.hasParam("Chooser")) {
                List<Player> choosers = AbilityUtils.getDefinedPlayers(card, sa.getParam("Chooser"), sa);
                if (choosers.isEmpty()) {
                    return;
                }
                chooser = choosers.get(0);
            }

            int n = AbilityUtils.calculateAmount(card, sa.getParamOrDefault("ChoiceAmount", "1"), sa);
            int m = AbilityUtils.calculateAmount(card,
                    sa.getParamOrDefault("MinChoiceAmount", sa.getParamOrDefault("ChoiceAmount", "1")), sa);

            // no choices allowed
            if (n <= 0) {
                return;
            }

            CardCollection choices = CardLists.getValidCards(game.getCardsIn(choiceZone), sa.getParam("Choices"),
                    activator, card, sa);
            if (counterType != null && !sa.hasParam("SkipReceiveCounters")) {
                choices = CardLists.filter(choices, CardPredicates.canReceiveCounters(counterType));
            }

            // TODO might use better message
            String title = Localizer.getInstance().getMessage("lblChooseaCard") + " ";
            if (sa.hasParam("ChoiceTitle")) {
                title = sa.getParam("ChoiceTitle");
            }
            if ((sa.hasParam("ChoiceTitle") || sa.hasParam("SpecifyCounter")) && counterType != null) {
                title += " (" + counterType.getName() + ")";
            } else if (putOnEachOther || putOnDefined) {
                title += Localizer.getInstance().getMessage("lblWithKindCounter");
                if (putOnEachOther) {
                    title += " " + Localizer.getInstance().getMessage("lblEachOther");
                }
            }

            Map<String, Object> params = Maps.newHashMap();
            if (counterType != null) {
                params.put("CounterType", counterType);
            }
            if (sa.hasParam("DividedRandomly")) {
                tgtObjects.addAll(choices);
            } else {
                chooser.getController().chooseCardsForEffect(choices, sa, title, m, n,
                                sa.hasParam("ChoiceOptional"), params).forEach(tgtObjects::add);
            }
        } else {
            tgtObjects.addAll(getDefinedEntitiesOrTargeted(sa, "Defined"));
        }

        int counterRemain = counterAmount;
        if (sa.hasParam("DividedRandomly")) {
            CardCollection targets = new CardCollection();
            for (final Iterator<GameEntity> it = tgtObjects.iterator(); it.hasNext();) { // check if each target is still OK
                final GameEntity obj = it.next();
                if (obj instanceof Card tgtCard) {
                    Card gameCard = game.getCardState(tgtCard, null);
                    if (gameCard == null || !tgtCard.equalsWithGameTimestamp(gameCard)) {
                        it.remove();
                    } else {
                        targets.add(gameCard);
                    }
                } else { // for now, we can remove non-card objects if they somehow got targeted
                    it.remove();
                }
            }
            if (tgtObjects.size() == 0) {
                return;
            }
            Map<Object, Integer> randomMap = Maps.newHashMap();
            for (int i = 0; i < counterRemain; i++) {
                Card found = Aggregates.random(targets);
                found.addCounter(counterType, 1, placer, table);
                if (randomMap.containsKey(found)) {
                    int oN = randomMap.get(found);
                    int nN = oN + 1;
                    randomMap.replace(found, oN, nN);
                } else {
                    randomMap.put(found, 1);
                }
            }
            game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, logOutput(randomMap, card)));
        } else {
            for (final GameEntity obj : tgtObjects) {
                // check if the object is still in game or if it was moved
                Card gameCard = null;
                if (obj instanceof Card tgtCard) {
                    gameCard = game.getCardState(tgtCard, null);
                    // gameCard is LKI in that case, the card is not in game anymore
                    // or the timestamp did change
                    // this should check Self too
                    if (gameCard == null || !tgtCard.equalsWithGameTimestamp(gameCard)) {
                        continue;
                    }
                }

                if (sa.hasParam("ChooseDifferent")) {
                    final int num = Integer.parseInt(sa.getParam("ChooseDifferent"));
                    final List<CounterType> typesToAdd = Lists.newArrayList();
                    String options = sa.getParam("CounterType");
                    for (int i = 0; i < num; i++) {
                        CounterType ct = chooseTypeFromList(sa, options, obj, pc);
                        typesToAdd.add(ct);
                        options = options.replace(ct.getName(), "");
                    }
                    for (CounterType ct : typesToAdd) {
                        if (obj instanceof Player p) {
                            p.addCounter(ct, counterAmount, placer, table);
                        }
                        if (obj instanceof Card) {
                            if (etbcounter) {
                                GameEntityCounterTable etbTable = (GameEntityCounterTable) sa.getReplacingObject(AbilityKey.CounterTable);
                                etbTable.put(placer, gameCard, ct, counterAmount);
                            } else {
                                gameCard.addCounter(ct, counterAmount, placer, table);
                            }
                        }
                    }
                    continue;
                }

                if (stopForTypes && sa.hasParam("CounterTypes")) {
                    final List<CounterType> typesToAdd = Lists.newArrayList();
                    String types = sa.getParam("CounterTypes");
                    if (types.contains("ChosenFromList")) {
                        typesToAdd.add(chooseTypeFromList(sa, sa.getParam("TypeList"), obj, pc));
                        types = types.replace("ChosenFromList", "");
                    }
                    for (String type : types.split(",")) {
                        if (type.contains("EachType")) {
                            CardCollectionView counterCards =
                                    CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield),
                                            type.split("_")[1], activator, card, sa);
                            Set<CounterType> counterTypes = Sets.newLinkedHashSet();
                            for (Card c : counterCards) {
                                counterTypes.addAll(c.getCounters().elementSet());
                            }
                            for (CounterType ct : counterTypes) {
                                if (sa.hasParam("AltChoiceForEach")) {
                                    String typeChoices = sa.getParam("AltChoiceForEach") + "," + ct.toString();
                                    ct = chooseTypeFromList(sa, typeChoices, obj, pc);
                                }
                                resolvePerType(sa, placer, ct, counterAmount, table, false);
                            }
                        } else {
                            typesToAdd.add(CounterType.getType(type));
                        }
                    }
                    int remaining = counterAmount;
                    for (CounterType ct : typesToAdd) {
                        if (sa.hasParam("SplitAmount")) {
                            if (typesToAdd.size() - typesToAdd.indexOf(ct) > 1) {
                                Map<String, Object> params = Maps.newHashMap();
                                params.put("Target", obj);
                                params.put("CounterType", counterType);
                                counterAmount = pc.chooseNumber(sa, ct.toString() + ": " +
                                        Localizer.getInstance().getMessage("lblHowManyCounters"), 0, remaining, params);
                                if (counterAmount == 0) {
                                    continue;
                                }
                                remaining -= counterAmount;
                            } else {
                                counterAmount = remaining;
                            }
                        }
                        if (obj instanceof Player p) {
                            p.addCounter(ct, counterAmount, placer, table);
                        }
                        if (obj instanceof Card) {
                            if (etbcounter) {
                                GameEntityCounterTable etbTable = (GameEntityCounterTable) sa.getReplacingObject(AbilityKey.CounterTable);
                                etbTable.put(placer, gameCard, ct, counterAmount);
                            } else {
                                gameCard.addCounter(ct, counterAmount, placer, table);
                            }
                        }
                    }
                    continue;
                }

                if (existingCounter) {
                    final List<CounterType> choices = Lists.newArrayList();
                    // get types of counters
                    for (CounterType ct : obj.getCounters().elementSet()) {
                        if (obj.canReceiveCounters(ct) || putOnEachOther) {
                            choices.add(ct);
                        }
                    }

                    if (eachExistingCounter) {
                        for (CounterType ct : choices) {
                            if (obj instanceof Player p) {
                                p.addCounter(ct, counterAmount, placer, table);
                            }
                            if (obj instanceof Card) {
                                gameCard.addCounter(ct, counterAmount, placer, table);
                            }
                        }
                        continue;
                    }

                    if (choices.isEmpty()) {
                        continue;
                    } else if (choices.size() == 1) {
                        counterType = choices.get(0);
                    } else {
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Target", obj);
                        String sb = Localizer.getInstance().getMessage("lblSelectCounterTypeAddTo") +
                                " " + (putOnEachOther ? Localizer.getInstance().getMessage("lblEachOther") : obj);
                        counterType = pc.chooseCounterType(choices, sa, sb, params);
                    }
                    if (putOnEachOther) {
                        List<Card> others = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield),
                                sa.getParam("PutOnEachOther"), activator, card, sa);
                        for (Card other : others) {
                            if (other.equals(obj)) {
                                continue;
                            }
                            Card otherGCard = game.getCardState(other, null);
                            otherGCard.addCounter(counterType, counterAmount, placer, table);
                        }
                        continue;
                    } else if (putOnDefined) {
                        List<Card> defs = AbilityUtils.getDefinedCards(card, sa.getParam("PutOnDefined"), sa);
                        for (Card c : defs) {
                            Card gCard = game.getCardState(c, null);
                            if (!sa.hasParam("OnlyNewKind") || gCard.getCounters(counterType) < 1) {
                                gCard.addCounter(counterType, counterAmount, placer, table);
                            }
                        }
                        continue;
                    }
                }

                if (sa.hasParam("EachFromSource")) {
                    for (Card c : AbilityUtils.getDefinedCards(card, sa.getParam("EachFromSource"), sa)) {
                        for (Multiset.Entry<CounterType> cti : c.getCounters().entrySet()) {
                            if (gameCard != null) {
                                if (!sa.hasParam("CounterNum")) {
                                    // default is all
                                    counterAmount = cti.getCount();
                                }
                                if (etbcounter) {
                                    GameEntityCounterTable etbTable = (GameEntityCounterTable) sa.getReplacingObject(AbilityKey.CounterTable);
                                    etbTable.put(placer, gameCard, cti.getElement(), counterAmount);
                                } else {
                                    gameCard.addCounter(cti.getElement(), counterAmount, placer, table);
                                }
                            }
                        }
                    }
                    continue;
                }

                if (sa.hasParam("CounterTypePerDefined") || sa.hasParam("UniqueType")) {
                    counterType = chooseTypeFromList(sa, sa.getParam("CounterType"), obj, pc);
                    if (counterType == null) continue;
                }

                if (obj instanceof Card) {
                    if (sa.hasParam("CounterNumPerDefined")) {
                        counterAmount = AbilityUtils.calculateAmount(gameCard, sa.getParam("CounterNumPerDefined"), sa);
                    }
                    if (sa.usesTargeting() && sa.isDividedAsYouChoose()) {
                        Integer dividedAmount = sa.getDividedValue(gameCard);
                        if (dividedAmount == null) {
                            // Only apply counters explicitly allocated to this target.
                            continue;
                        }
                        counterAmount = dividedAmount;
                    }
                    if (sa.hasParam("UpTo")) {
                        int min = AbilityUtils.calculateAmount(card, sa.getParamOrDefault("UpToMin", "0"), sa);
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Target", obj);
                        params.put("CounterType", counterType);
                        counterAmount = pc.chooseNumber(sa,
                                Localizer.getInstance().getMessage("lblHowManyCounters"), min, counterAmount, params);
                    }
                    if (sa.isDividedAsYouChoose() && !sa.usesTargeting()) {
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Target", obj);
                        params.put("CounterType", counterType);
                        divrem++;
                        if (divrem == tgtObjects.size() || counterRemain == 1) {
                            counterAmount = counterRemain;
                        } else {
                            counterAmount = pc.chooseNumber(sa,
                                    Localizer.getInstance().getMessage("lblHowManyCountersThis",
                                            gameCard.getTranslatedName()),
                                    1, counterRemain, params);
                        }
                    }

                    if (sa.hasParam("Adapt") &&
                            !(gameCard.getCounters(CounterEnumType.P1P1) == 0 || StaticAbilityAdapt.anyWithAdapt(sa, gameCard))) {
                        continue;
                    }
                    if (sa.hasParam("Monstrosity") && gameCard.isMonstrous()) {
                        continue;
                    }

                    if (sa.isKeyword(Keyword.TRIBUTE)) {
                        // make a copy to check if it would be on the battlefield
                        Card noTributeLKI = CardCopyService.getLKICopy(gameCard);
                        // this check needs to check if this card would be on the battlefield
                        noTributeLKI.setLastKnownZone(activator.getZone(ZoneType.Battlefield));

                        // double freeze tracker, so it doesn't update view
                        game.getTracker().freeze();

                        CardCollection preList = new CardCollection(noTributeLKI);
                        game.getAction().checkStaticAbilities(false, Sets.newHashSet(noTributeLKI), preList);

                        boolean abort = !noTributeLKI.canReceiveCounters(counterType);

                        game.getAction().checkStaticAbilities(false);
                        // clear delayed changes, this check should not have updated the view
                        game.getTracker().clearDelayed();
                        // need to unfreeze tracker
                        game.getTracker().unfreeze();

                        // check if it can receive the Tribute
                        if (abort) {
                            continue;
                        }

                        Map<String, Object> params = Maps.newHashMap();
                        params.put("CounterType", counterType);
                        params.put("Amount", counterAmount);
                        params.put("Target", gameCard);

                        String message = Localizer.getInstance().getMessage(
                                "lblDoYouWantPutTargetP1P1CountersOnCard", String.valueOf(counterAmount),
                                gameCard.getTranslatedName());
                        placer = pc.chooseSingleEntityForEffect(activator.getOpponents(), sa,
                                Localizer.getInstance().getMessage("lblChooseAnOpponent"), params);

                        params.putAll(PlayerController.affectedCardsParams(Collections.singletonList(gameCard)));
                        if (placer.getController().confirmAction(sa, PlayerActionConfirmMode.Tribute, message, gameCard, params)) {
                            gameCard.setTributed(true);
                        } else {
                            continue;
                        }
                    }

                    if (etbcounter) {
                        GameEntityCounterTable etbTable = (GameEntityCounterTable) sa.getReplacingObject(AbilityKey.CounterTable);
                        etbTable.put(placer, gameCard, counterType, counterAmount);
                    } else {
                        gameCard.addCounter(counterType, counterAmount, placer, table);
                    }

                    if (sa.hasParam("Monstrosity")) {
                        gameCard.setMonstrous(true);
                        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(gameCard);
                        // CR 701.37c
                        runParams.put(AbilityKey.Amount, counterAmount);
                        game.getTriggerHandler().runTrigger(TriggerType.BecomeMonstrous, runParams, false);
                    }
                    if (sa.hasParam("Adapt")) {
                        game.getTriggerHandler().runTrigger(TriggerType.Adapt, AbilityKey.mapFromCard(gameCard), false);
                    }
                    if (sa.isKeyword(Keyword.RENOWN)) {
                        gameCard.setRenowned(true);
                        game.getTriggerHandler().runTrigger(TriggerType.BecomeRenowned, AbilityKey.mapFromCard(gameCard), false);
                    }
                    if (sa.isKeyword(Keyword.MENTOR)) {
                        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(gameCard);
                        runParams.put(AbilityKey.Source, card);
                        game.getTriggerHandler().runTrigger(TriggerType.Mentored, runParams, false);
                    }

                    game.updateLastStateForCard(gameCard);
                    if (sa.isDividedAsYouChoose() && !sa.usesTargeting()) {
                        counterRemain = counterRemain - counterAmount;
                    }
                } else if (obj instanceof Player pl) {
                    // Add Counters to players!
                    pl.addCounter(counterType, counterAmount, placer, table);
                }
            }
        }
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card card = sa.getHostCard();
        final Game game = card.getGame();
        final Player activator = sa.getActivatingPlayer();
        final String amount = sa.getParamOrDefault("CounterNum", "1");
        final int counterAmount = AbilityUtils.calculateAmount(card, amount, sa);

        Player placer = activator;
        if (sa.hasParam("Placer")) {
            placer = AbilityUtils.getDefinedPlayers(card, sa.getParam("Placer"), sa).get(0);
        }

        SpellAbility cause = sa;
        if (sa.isReplacementAbility()) {
            cause = (SpellAbility) sa.getReplacingObject(AbilityKey.Cause);
        }

        GameEntityCounterTable table = new GameEntityCounterTable();

        if (sa.hasParam("TriggeredCounterMap")) {
            Integer counterMapValue = null;
            if (sa.hasParam("CounterMapValues")) {
                counterMapValue = Integer.valueOf(sa.getParam("CounterMapValues"));
            }
            @SuppressWarnings("unchecked")
            Multiset<CounterType> counterMap = (Multiset<CounterType>) sa.getTriggeringObject(AbilityKey.CounterMap);
            for (Multiset.Entry<CounterType> e : counterMap.entrySet()) {
                resolvePerType(sa, placer, e.getElement(), counterMapValue == null ? e.getCount() : counterMapValue, table, false);
            }
        } else if (sa.hasParam("SharedKeywords")) {
            List<String> keywords = Arrays.asList(sa.getParam("SharedKeywords").split(" & "));
            if (sa.hasParam("SharedKeywordsDefined")) {
                CardCollection def = getDefinedCardsOrTargeted(sa, "SharedKeywordsDefined");
                keywords = CardFactoryUtil.getSharedKeywords(keywords, def);
            } else {
                List<ZoneType> zones = ZoneType.listValueOf(sa.getParam("SharedKeywordsZone"));
                String[] restrictions = sa.hasParam("SharedRestrictions") ? sa.getParam("SharedRestrictions").split(",")
                        : new String[] { "Card" };
                keywords = CardFactoryUtil.sharedKeywords(keywords, restrictions, zones, card, sa);
            }
            for (String k : keywords) {
                resolvePerType(sa, placer, CounterType.getType(k), counterAmount, table, false);
            }
        } else {
            CounterType counterType = null;
            if (!sa.hasParam("EachExistingCounter") && !sa.hasParam("EachFromSource")
                    && !sa.hasParam("UniqueType") && !sa.hasParam("CounterTypePerDefined")
                    && !sa.hasParam("CounterTypes") && !sa.hasParam("ChooseDifferent")
                    && !sa.hasParam("PutOnEachOther") && !sa.hasParam("PutOnDefined")) {
                try {
                    counterType = chooseTypeFromList(sa, sa.getParam("CounterType"), null, placer.getController());
                } catch (Exception e) {
                    System.out.println("Counter type doesn't match, nor does an SVar exist with the type name.");
                    return;
                }
            }
            if (sa.hasParam("ForColor")) {
                Iterable<String> oldColors = card.getChosenColors();
                for (String color : MagicColor.Constant.ONLY_COLORS) {
                    card.setChosenColors(Lists.newArrayList(color));
                    if (sa.getOriginalParam("ChoiceTitle") != null) {
                        sa.getMapParams().put("ChoiceTitle", sa.getOriginalParam("ChoiceTitle").replace("chosenColor", color));
                    }
                    resolvePerType(sa, placer, counterType, counterAmount, table, true);
                }
                card.setChosenColors(Lists.newArrayList(oldColors));
            } else {
                resolvePerType(sa, placer, counterType, counterAmount, table, true);
            }
        }

        table.replaceCounterEffect(game, cause);

        if (sa.hasParam("RemovePhase")) {
            for (Map.Entry<GameEntity, Multiset<CounterType>> e : table.row(Optional.of(placer)).entrySet()) {
                for (Multiset.Entry<CounterType> ce : e.getValue().entrySet()) {
                    addRemovePhaseTrigger(card, sa, sa.getParam("RemovePhase"), e.getKey(), ce.getElement(), ce.getCount());
                }
            }
        }
        //for cards like Agitator Ant/Spectacular Showdown that care if counters were actually put on,
        // instead use "RememberPut" – this checks after replacement
        if (sa.hasParam("RememberCards")) { // remembers whether counters actually placed or not
            card.addRemembered(table.columnKeySet());
        }
    }

    protected void addRemovePhaseTrigger(final Card host, final SpellAbility sa, String phase, GameEntity tgt,
            CounterType ct, int added) {
        boolean intrinsic = sa.isIntrinsic();

        StringBuilder delTrig = new StringBuilder("Mode$ Phase | Phase$ ");
        delTrig.append(phase);
        delTrig.append(" | TriggerDescription$ For each ").append(ct.getName())
                .append(" counter you put on a creature this way, remove a ").append(ct.getName())
                .append(" counter from that creature at the beginning of the next");
        if ("Cleanup".equals(phase)) {
            delTrig.append("cleanup step");
        } else if ("End of Turn".equals(phase)) {
            delTrig.append("next end step");
        }

        String trigSA = new StringBuilder(
                "DB$ RemoveCounter | Defined$ DelayTriggerRemembered | CounterNum$ 1 | CounterType$ ").append(ct)
                        .toString();

        // these trigger are one per counter
        for (int i = 0; i < added; i++) {
            final Trigger trig = TriggerHandler.parseTrigger(delTrig.toString(), host, intrinsic);
            trig.addRemembered(tgt);

            final SpellAbility newSa = AbilityFactory.getAbility(trigSA, host);
            newSa.setIntrinsic(intrinsic);
            trig.setOverridingAbility(newSa);
            trig.setSpawningAbility(sa.copy(host, true));
            sa.getActivatingPlayer().getGame().getTriggerHandler().registerDelayedTrigger(trig);
        }
    }

    protected CounterType chooseTypeFromList(SpellAbility sa, String list, GameEntity obj, PlayerController pc) {
        List<CounterType> choices = Lists.newArrayList();
        for (String s : list.split(",")) {
            if (!s.isEmpty() && (!sa.hasParam("UniqueType") || obj.getCounters(CounterType.getType(s)) == 0)) {
                CounterType type = CounterType.getType(s);
                if (!choices.contains(type)) {
                    choices.add(type);
                }
            }
        }
        if (sa.hasParam("RandomType")) {
            return Aggregates.random(choices);
        }
        Map<String, Object> params = Maps.newHashMap();
        params.put("Target", obj);
        StringBuilder sb = new StringBuilder();
        if (obj != null) {
            sb.append(Localizer.getInstance().getMessage("lblSelectCounterTypeAddTo")).append(" ").append(obj);
        } else {
            sb.append(Localizer.getInstance().getMessage("lblSelectCounterType"));
        }
        return pc.chooseCounterType(choices, sa, sb.toString(), params);
    }

    protected String logOutput(Map<Object, Integer> randomMap, Card card) {
        StringBuilder randomLog = new StringBuilder();
        randomLog.append(card.getDisplayName()).append(" randomly distributed ");
        if (randomMap.entrySet().size() == 0) {
            randomLog.append("no counters.");
        } else {
            randomLog.append("counters: ");
            int count = 0;
            for (Entry<Object, Integer> e : randomMap.entrySet()) {
                count++;
                randomLog.append(e.getKey()).append(" (").append(e.getValue()).append(" counter");
                randomLog.append(e.getValue() != 1 ? "s" : "").append(")");
                randomLog.append(count == randomMap.entrySet().size() ? "" : ", ");
            }
        }
        return randomLog.toString();
    }

    @Override
    public void buildSpellAbility(SpellAbility sa) {
        super.buildSpellAbility(sa);
        if (sa.hasParam("Adapt")) {
            String n = sa.getParam("Adapt");
            sa.putParam("CounterType", "P1P1");
            sa.putParam("CounterNum", n);
            if (!sa.hasParam("StackDescription")) {
                sa.putParam("StackDescription", "SpellDescription");
            }
            if (!sa.hasParam("SpellDescription")) {
                sa.putParam("SpellDescription", "Adapt " + n);
            }
        } else if (sa.hasParam("Bolster")) {
            String n = sa.getParam("Bolster");
            sa.putParam("CounterType", "P1P1");
            sa.putParam("CounterNum", n);
            sa.putParam("Choices", "Creature.leastToughnessControlledByYou");
            sa.putParam("ChoiceTitle", Localizer.getInstance().getMessage("lblChooseACreatureWithLeastToughness"));
            sa.putParam("SkipReceiveCounters", "True");
            if (!sa.hasParam("SpellDescription")) {
                StringBuilder sb = new StringBuilder("Bolster");
                sb.append(" ").append(n);
                String desc = Lang.nounWithNumeralExceptOne(n, "+1/+1 counter");
                sb.append(" (Choose a creature with the least toughness among creatures you control and put ").append(desc).append(" on it.)");
                sa.putParam("SpellDescription", sb.toString());
            }
        } else if (sa.hasParam("Monstrosity")) {
            String n = sa.getParam("Monstrosity");
            sa.putParam("CounterType", "P1P1");
            sa.putParam("CounterNum", n);
            if (!sa.hasParam("StackDescription")) {
                sa.putParam("StackDescription", "SpellDescription");
            }
            if (!sa.hasParam("SpellDescription")) {
                sa.putParam("SpellDescription", "Monstrosity " + n);
                StringBuilder sb = new StringBuilder("Monstrosity");
                sb.append(" ").append(n);
                String desc = Lang.nounWithNumeralExceptOne(n, "+1/+1 counter");
                sb.append(" (If this creature isn’t monstrous, put ").append(desc).append(" on it and it becomes monstrous.)");
                sa.putParam("SpellDescription", sb.toString());
            }
        } else if (sa.hasParam("Support")) {
            String n = sa.getParam("Support");
            sa.putParam("TargetMin", "0");
            sa.putParam("TargetMax", n);
            sa.putParam("CounterType", "P1P1");
            sa.putParam("CounterNum", "1");
            // CR 701.41a
            String desc;
            if (sa.getHostCard().isPermanent()) {
                sa.putParam("ValidTgts", "Creature.Other");
                sa.putParam("ValidTgtsDesc", "other creature");
                desc = "other target creature";
            } else {
                sa.putParam("ValidTgts", "Creature");
                desc = "target creature";
            }
            sa.setTargetRestrictions(new TargetRestrictions(sa.getMapParams()));
            if (!sa.hasParam("SpellDescription")) {
                StringBuilder sb = new StringBuilder("Support");
                sb.append(" ").append(n);
                desc = Lang.nounWithNumeralExceptOne(n, desc);
                sb.append(" (Put a +1/+1 counter on each of up to ").append(desc).append(".)");
                sa.putParam("SpellDescription", sb.toString());
            }
        }
    }
}
