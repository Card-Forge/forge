package forge.game.ability.effects;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import forge.game.card.*;
import forge.util.Lang;
import org.apache.commons.lang3.StringUtils;

import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.GameEntityCounterTable;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.Localizer;

public class SacrificeEffect extends SpellAbilityEffect {

    @Override
    public void resolve(SpellAbility sa) {
        final Player activator = sa.getActivatingPlayer();
        final Game game = activator.getGame();
        final Card host = sa.getHostCard();

        if (sa.hasParam("Echo")) {
            boolean isPaid;
            if (activator.hasKeyword("You may pay 0 rather than pay the echo cost for permanents you control.")
                    && activator.getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblDoYouWantPayEcho") + " {0}?", host, null)) {
                isPaid = true;
            } else {
                isPaid = activator.getController().payCostToPreventEffect(new Cost(sa.getParam("Echo"), true), sa, false, new PlayerCollection(activator));
            }
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(host);
            runParams.put(AbilityKey.EchoPaid, isPaid);
            game.getTriggerHandler().runTrigger(TriggerType.PayEcho, runParams, false);
            if (isPaid || !host.getController().equals(activator)) {
                return;
            }
        } else if (sa.hasParam("CumulativeUpkeep")) {
            GameEntityCounterTable table = new GameEntityCounterTable();
            host.addCounter(CounterEnumType.AGE, 1, activator, table);

            table.replaceCounterEffect(game, sa);

            Cost payCost = new Cost(ManaCost.ZERO, true);
            int n = host.getCounters(CounterEnumType.AGE);
            if (n > 0) {
                Cost cumCost = new Cost(sa.getParam("CumulativeUpkeep"), true);
                payCost.mergeTo(cumCost, n, sa);
            }

            game.updateLastStateForCard(host);

            boolean isPaid = activator.getController().payCostToPreventEffect(payCost, sa, false, new PlayerCollection(activator));
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(host);
            runParams.put(AbilityKey.CumulativeUpkeepPaid, isPaid);
            runParams.put(AbilityKey.PayingMana, StringUtils.join(sa.getPayingMana(), ""));
            game.getTriggerHandler().runTrigger(TriggerType.PayCumulativeUpkeep, runParams, false);
            if (isPaid || !host.getController().equals(activator)) {
                return;
            }
        }

        // Expand Sacrifice keyword here depending on what we need out of it.
        final int amount = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa);
        final boolean sacEachValid = sa.hasParam("SacEachValid");

        String valid = sa.getParamOrDefault("SacValid", "Self");
        String msg;
        if (sa.hasParam("SacMessage")) {
            msg = sa.getParam("SacMessage");
        } else {
            msg = Lang.getInstance().buildValidDesc(List.of(valid.split(",")), false);
        }

        final boolean destroy = sa.hasParam("Destroy");
        final boolean remSacrificed = sa.hasParam("RememberSacrificed");
        final boolean optional = sa.hasParam("Optional");
        Map<AbilityKey, Object> params = AbilityKey.newMap();
        // a shared table is only usable if it knows the last state from before any of its moves
        final CardZoneTable sharedTable = sa.getChangeZoneTable();
        final boolean useZoneTable = sharedTable != null && sharedTable.getLastStateBattlefield() != CardCollection.EMPTY;
        final CardZoneTable zoneMovements;
        if (useZoneTable) {
            zoneMovements = sharedTable;
            AbilityKey.addCardZoneTableParams(params, zoneMovements);
        } else {
            zoneMovements = AbilityKey.addCardZoneTableParams(params, sa);
        }
        final CardCollection leftBattlefield = new CardCollection();

        // a self-sacrifice names no other card: the host is the sacrificed card and is shown once, as the host
        if (valid.equals("Self") && game.getZoneOf(host) != null) {
            if (host.getController().equals(activator) && game.getZoneOf(host).is(ZoneType.Battlefield) &&
                    (!optional || activator.getController().confirmAction(sa, null,
                        Localizer.getInstance().getMessage("lblDoYouWantSacrificeThis", host.getDisplayName()), host, null))) {
                CardCollectionView sacrificed = game.getAction().sacrifice(new CardCollection(host), sa, true, params);
                if (sacrificed != null) {
                    leftBattlefield.addAll(sacrificed);
                    if (remSacrificed) {
                        host.addRemembered(host);
                    }
                }
            }
        } else {
            CardCollectionView choosenToSacrifice = null;
            for (final Player p : getTargetPlayers(sa)) {
                CardCollection battlefield = new CardCollection(p.getCardsIn(ZoneType.Battlefield));
                battlefield.removeIf(c -> !zoneMovements.getLastStateBattlefield().contains(c));

                if (sacEachValid) { // Sacrifice maximum permanents in any combination of types specified by SacValid
                    String [] validArray = valid.split(" & ");
                    List<CardCollection> validTargetsList = new ArrayList<>(validArray.length);
                    for (String subValid : validArray) {
                        CardCollection validTargets = CardLists.filter(AbilityUtils.filterListByType(battlefield, subValid, sa), CardPredicates.canBeSacrificedBy(sa, true));
                        validTargetsList.add(validTargets);
                    }
                    CardCollection chosenCards = new CardCollection();
                    for (int i = 0; i < validArray.length; ++i) {
                        CardCollection validTargets = validTargetsList.get(i);
                        if (validTargets.isEmpty()) continue;
                        if (validTargets.size() > 1 && i < validArray.length - 1) {
                            removeCandidates(validTargets, validTargetsList, new HashSet<>(), i + 1, 0, amount);
                        }
                        choosenToSacrifice = p.getController().choosePermanentsToSacrifice(sa, amount, amount, validTargets, Lang.getInstance().formatValidDesc(validArray[i]));
                        for (int j = i + 1; j < validArray.length; ++j) {
                            validTargetsList.get(j).removeAll(choosenToSacrifice);
                        }
                        chosenCards.addAll(choosenToSacrifice);
                    }
                    choosenToSacrifice = chosenCards;
                } else {
                    CardCollectionView validTargets = AbilityUtils.filterListByType(battlefield, valid, sa);
                    if (!destroy) {
                        validTargets = CardLists.filter(validTargets, CardPredicates.canBeSacrificedBy(sa, true));
                    }

                    boolean isStrict = sa.hasParam("StrictAmount");
                    int minTargets = optional && !isStrict ? 0 : amount;
                    boolean notEnoughTargets = isStrict && validTargets.size() < minTargets;

                    if (sa.hasParam("Random")) {
                        choosenToSacrifice = new CardCollection(Aggregates.random(validTargets, Math.min(amount, validTargets.size())));
                    // validTargets are only the choices, nothing is sacrificed yet, so they are not passed as affected cards
                    } else if (notEnoughTargets || (optional && !p.getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblDoYouWantSacrifice"), host, null))) {
                        choosenToSacrifice = CardCollection.EMPTY;
                    } else {
                        choosenToSacrifice = destroy ?
                                p.getController().choosePermanentsToDestroy(sa, minTargets, amount, validTargets, msg) :
                                    p.getController().choosePermanentsToSacrifice(sa, minTargets, amount, validTargets, msg);
                    }
                }

                choosenToSacrifice = GameActionUtil.orderCardsByTheirOwners(game, choosenToSacrifice, ZoneType.Graveyard, sa);

                if (destroy) {
                    for (Card sac : choosenToSacrifice) {
                        Card lKICopy = zoneMovements.getLastStateBattlefield().get(sac);
                        if (game.getAction().destroy(sac, sa, true, params)) {
                            leftBattlefield.add(sac);
                            if (remSacrificed) {
                                host.addRemembered(lKICopy);
                            }
                        }
                    }
                } else {
                    for (Card sac : game.getAction().sacrifice(choosenToSacrifice, sa, true, params)) {
                        leftBattlefield.add(sac);
                        Card lKICopy = zoneMovements.getLastStateBattlefield().get(sac);
                        if (sa.isKeyword(Keyword.DEVOUR)) {
                            host.addDevoured(lKICopy);
                            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                            runParams.put(AbilityKey.Devoured, lKICopy);
                            game.getTriggerHandler().runTrigger(TriggerType.Devoured, runParams, false);
                        }
                        if (sa.isKeyword(Keyword.EXPLOIT)) {
                            host.addExploited(lKICopy);
                            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(host);
                            runParams.put(AbilityKey.Exploited, lKICopy);
                            game.getTriggerHandler().runTrigger(TriggerType.Exploited, runParams, false);
                        }
                        if (remSacrificed) {
                            host.addRemembered(lKICopy);
                        }
                    }
                }
            }
        }

        if (useZoneTable) {
            // the shared table triggers once all parts are done, keep these LTB triggers active until then
            for (Card c : leftBattlefield) {
                game.getTriggerHandler().registerActiveLTBTrigger(zoneMovements.getLastStateBattlefield().get(c));
            }
        } else {
            zoneMovements.triggerChangesZoneAll(game, sa);
        }
    }

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();

        final List<Player> tgts = getTargetPlayers(sa);

        String valid = sa.getParamOrDefault("SacValid", "Self");
        String num = sa.getParamOrDefault("Amount", "1");

        final boolean optional = sa.hasParam("Optional");
        final boolean oneTgtP = tgts.size() == 1;
        final String subject = tgts.isEmpty() ? "You" : Lang.joinHomogenous(tgts);
        // "may" takes the base form of the verb, the others agree with the subject
        final boolean thirdPerson = !optional && oneTgtP;
        final String verb = sa.hasParam("Destroy") ? "destroy" : "sacrifice";
        final String verbForm = verb + (thirdPerson ? "s" : "");
        final String lead = subject + (optional ? " may " : " ") + verbForm + " ";

        int amount = AbilityUtils.calculateAmount(sa.getHostCard(), num, sa);

        if (valid.equals("Self")) {
            sb.append(lead).append(sa.getHostCard()).append(".");
        } else if (valid.equals("Card.AttachedBy")) {
            final Card toSac = sa.getHostCard().getEnchantingCard();
            if (toSac == null) {
                sb.append(lead).append("the creature enchanted by ").append(sa.getHostCard()).append(".");
            } else {
                sb.append(toSac.getController()).append(optional ? " may " : " ").append(verb)
                        .append(thirdPerson ? "s " : " ").append(toSac).append(".");
            }
        } else {
            String msg;
            if (sa.hasParam("SacMessage")) {
                msg = sa.getParam("SacMessage");
                // "Creature" in the script is a noun in the sentence ("non-Zombie Creature" keeps its subtype)
                final StringBuffer sbMsg = new StringBuffer(); // StringBuffer: the StringBuilder overloads are API 34 too
                final Matcher tm = Pattern.compile("\\b(?:Creature|Permanent|Artifact|Enchantment|Land|Planeswalker|Battle|Card)\\b").matcher(msg);
                while (tm.find()) {
                    tm.appendReplacement(sbMsg, Matcher.quoteReplacement(tm.group().toLowerCase()));
                }
                tm.appendTail(sbMsg);
                msg = sbMsg.toString();
            } else {
                msg = Lang.getInstance().buildValidDesc(List.of(valid.split(",")), false);
            }
            sb.append(lead);
            if (amount == 0 && isAmountDeferred(sa, num)) {
                sb.append("any number of ").append(Lang.getPlural(msg));
            } else if (amount == 0 && !num.matches("\\d+")) {
                // X is not known before it resolves
                sb.append("X ").append(Lang.getPlural(msg));
            } else if (msg.matches("(?i)^(?:a|an|the|\\d+|one|two|three|four|five|six|seven|eight|nine|ten|x|that|those|each|all|any)\\b.*")
                    && (amount == 1 || sa.hasParam("SacMessage"))) {
                sb.append(msg); // the script wrote the amount into the message
            } else if (sa.hasParam("SacMessage") && amount != 1 && msg.endsWith("s")) {
                sb.append(Lang.getNumeral(amount)).append(" ").append(msg);
            } else {
                sb.append(Lang.nounWithNumeralExceptOne(amount, msg));
            }
            sb.append(".");
        }

        return sb.toString();
    }

    private void removeCandidates(CardCollection validTargets, List<CardCollection> validTargetsList, Set<Card> union, int index, int included, int amount) {
        if (index >= validTargetsList.size()) {
            if (union.size() <= included * amount) {
                validTargets.removeAll(union);
            }
            return;
        }

        removeCandidates(validTargets, validTargetsList, union, index + 1, included, amount);

        CardCollection candidate = validTargetsList.get(index);
        if (candidate.isEmpty()) {
            return;
        }

        if (union.isEmpty()) {
            if (candidate.size() <= amount) {
                validTargets.removeAll(candidate.asSet());
            } else {
                removeCandidates(validTargets, validTargetsList, candidate.asSet(), index + 1, included + 1, amount);
            }
        } else {
            Set<Card> unionClone = new HashSet<>(union);
            unionClone.addAll(candidate.asSet());
            removeCandidates(validTargets, validTargetsList, unionClone, index + 1, included + 1, amount);
        }
    }
}
