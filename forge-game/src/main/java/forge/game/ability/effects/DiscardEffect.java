package forge.game.ability.effects;

import forge.game.player.PlayerController;
import java.util.List;
import java.util.Map;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;

import forge.card.CardType;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardZoneTable;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerPredicates;
import forge.game.player.PlayerView;
import forge.game.spellability.AbilityStatic;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.*;

public class DiscardEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final List<Player> tgtPlayers = getTargetPlayers(sa).filter(PlayerPredicates.canDiscardBy(sa, true));
        final StringBuilder sb = new StringBuilder();

        if (!tgtPlayers.isEmpty()) {
            final String tgtPs = Lang.joinHomogenous(tgtPlayers);
            final String mode = sa.getParam("Mode");
            final boolean revealYouChoose = mode.equals("RevealYouChoose");
            final boolean revealDiscardAll = mode.equals("RevealDiscardAll");
            final Player you = sa.getActivatingPlayer();
            final boolean oneTgtP = tgtPlayers.size() == 1;

            sb.append(tgtPs).append(" ");

            if (revealYouChoose) {
                sb.append(oneTgtP ? "reveals their hand. " : "reveal their hands. ");
                sb.append(you).append(" chooses ");
            } else if (revealDiscardAll) {
                sb.append(oneTgtP ? "reveals their hand. " : "reveal their hands. ");
                sb.append("They discard ");
            } else {
                sb.append(oneTgtP ? "discards " : "discard ");
            }

            int numCards = sa.hasParam("NumCards") ?
                    AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("NumCards"), sa) : 1;
            final boolean oneCard = numCards == 1 && oneTgtP;

            String valid = "card";
            if (sa.hasParam("DiscardValid")) {
                String validD = sa.hasParam("DiscardValidDesc") ? sa.getParam("DiscardValidDesc")
                        : sa.getParam("DiscardValid");
                if (validD.equals("Card.nonLand")) {
                    validD = "nonland";
                } else if (validD.equals("Card.NamedCard")) {
                    validD = "named"; // Cabal Therapy: the name is in the game log, not in the script text
                } else if (CardType.CoreType.isValidEnum(validD)) {
                    validD = validD.toLowerCase();
                } else if (!sa.hasParam("DiscardValidDesc") && validD.matches("[A-Za-z]+[.+].*")) {
                    validD = Lang.getInstance().buildValidCardDesc(java.util.Arrays.asList(validD.split(",")), false);
                }
                valid = validD.matches("(?i).*\\bcards?$") ? validD : validD + " " + valid;
            }

            if (mode.equals("Hand")) {
                sb.append(oneTgtP ? "their hand" : "their hands");
            } else if (mode.equals("Defined")) {
                // the cards are named by the script ("Remembered", "ChosenCard"): say which ones are meant, not the whole list
                final List<Card> toDiscard = sa.getHostCard() == null ? Lists.<Card>newArrayList()
                        : AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("DefinedCards"), sa);
                if (toDiscard.size() == 1) {
                    sb.append(toDiscard.get(0).toString());
                } else if (toDiscard.size() > 1 && toDiscard.size() <= 3) {
                    sb.append(TextUtil.join(toDiscard.stream().map(Card::toString).collect(java.util.stream.Collectors.toList()), ", "));
                } else {
                    sb.append(toDiscard.isEmpty() ? "that card" : "the rest");
                }
            } else if (revealDiscardAll) {
                sb.append("all");
            } else if (sa.hasParam("AnyNumber")) {
                sb.append("any number");
            } else if (sa.hasParam("NumCards") && sa.getParam("NumCards").equals("X")
                    && sa.getSVar("X").equals("Remembered$Amount")) {
                sb.append("that many");
            } else {
                sb.append(Lang.nounWithNumeralExceptOne(numCards, valid));
            }

            if (revealYouChoose) {
                sb.append(valid.contains(" from ") ? ". " : (oneTgtP ? " from it. " : " from them. ")).append(tgtPs);
                sb.append(oneTgtP ? " discards " : " discard ");
                sb.append(oneCard ? "that card" : "those cards");
            } else if (revealDiscardAll) {
                sb.append(" ").append(Lang.getPlural(valid));
            }

            if (mode.equals("Random")) {
                sb.append(" at random.");
            } else {
                sb.append(".");
            }
        }
        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card source = sa.getHostCard();
        final String mode = sa.getParam("Mode");
        final Game game = source.getGame();

        final List<Player> targets = getTargetPlayers(sa),
                discarders;
        if (mode.equals("RevealTgtChoose")) {
            // In this case the target need not be the discarding player
            discarders = getDefinedPlayersOrTargeted(sa);
        } else {
            discarders = targets;
        }

        Map<Player, CardCollectionView> discardedMap = Maps.newHashMap();
        for (final Player p : discarders) {
            if (!p.isInGame()) {
                continue;
            }

            CardCollectionView toBeDiscarded = new CardCollection();
            final int numCardsInHand = p.getCardsIn(ZoneType.Hand).size();
            if (mode.equals("Defined")) {
                if (!p.canDiscardBy(sa, true)) {
                    continue;
                }

                if (sa.hasParam("Optional") && !p.getController().confirmAction(sa, PlayerActionConfirmMode.Random, sa.getParam("DiscardMessage"),
                        PlayerController.affectedCardsParams(AbilityUtils.getDefinedCards(source, sa.getParam("DefinedCards"), sa)))) {
                    continue;
                }

                toBeDiscarded = AbilityUtils.getDefinedCards(source, sa.getParam("DefinedCards"), sa);
                toBeDiscarded = GameActionUtil.orderCardsByTheirOwners(game, toBeDiscarded, ZoneType.Graveyard, sa);
            }

            if (mode.equals("Hand")) {
                toBeDiscarded = p.getCardsIn(ZoneType.Hand);

                // Empty hand can still be discarded
                if (!toBeDiscarded.isEmpty() && !p.canDiscardBy(sa, true)) {
                    continue;
                }

                String message = Localizer.getInstance().getMessage("lblDoYouWantDiscardYourHand");
                if (sa.hasParam("Optional")) {
                    final Card cardToShow = toBeDiscarded.size() == 1 ? toBeDiscarded.get(0) : null;
                    if (!p.getController().confirmAction(sa, PlayerActionConfirmMode.Random, message, cardToShow,
                            PlayerController.affectedCardsParams(toBeDiscarded))) {
                        continue;
                    } else if (discarders.size() > 1) {
                        // later players need to know the decision
                        message = Localizer.getInstance().getMessage("lblPlayerKeepNCardsHand", p.getName(), p.getZone(ZoneType.Hand).size());
                        game.getAction().notifyOfValue(sa, p, message, p);
                    }
                }

                toBeDiscarded = GameActionUtil.orderCardsByTheirOwners(game, toBeDiscarded, ZoneType.Graveyard, sa);
            }

            int numCards = 1;
            if (sa.hasParam("NumCards")) {
                numCards = AbilityUtils.calculateAmount(source, sa.getParam("NumCards"), sa);
                numCards = Math.min(numCards, numCardsInHand);
            }

            if (mode.equals("Random")) {
                if (!p.canDiscardBy(sa, true)) {
                    continue;
                }

                String message = Localizer.getInstance().getMessage("lblWouldYouLikeRandomDiscardTargetCard", numCards);
                if (sa.hasParam("Optional") && !p.getController().confirmAction(sa, PlayerActionConfirmMode.Random, message, null)) {
                    continue;
                }

                final String valid = sa.getParamOrDefault("DiscardValid", "Card");
                List<Card> list = CardLists.getValidCards(p.getCardsIn(ZoneType.Hand), valid, source.getController(), source, sa);

                toBeDiscarded = new CardCollection(Aggregates.random(list, numCards));
                toBeDiscarded = GameActionUtil.orderCardsByTheirOwners(game, toBeDiscarded, ZoneType.Graveyard, sa);
            }
            else if (mode.equals("TgtChoose") && sa.hasParam("UnlessType")) {
                if (!p.canDiscardBy(sa, true)) {
                    continue;
                }
                if (numCardsInHand > 0) {
                    CardCollectionView hand = p.getCardsIn(ZoneType.Hand);
                    toBeDiscarded = p.getController().chooseCardsToDiscardUnlessType(numCards, hand, sa.getParam("UnlessType").split(","), sa);
                    toBeDiscarded = GameActionUtil.orderCardsByTheirOwners(game,toBeDiscarded, ZoneType.Graveyard, sa);
                }
            }
            else if (mode.equals("RevealDiscardAll")) {
                final CardCollectionView dPHand = p.getCardsIn(ZoneType.Hand);

                if (dPHand.isEmpty()) {
                    continue;
                }

                game.getAction().reveal(dPHand, ZoneType.Hand, p, true, Localizer.getInstance().getMessage("lblReveal") + " ");

                if (!p.canDiscardBy(sa, true)) {
                    continue;
                }

                String valid = sa.getParamOrDefault("DiscardValid", "Card");

                toBeDiscarded = CardLists.getValidCards(dPHand, valid, source.getController(), source, sa);
                toBeDiscarded = GameActionUtil.orderCardsByTheirOwners(game, toBeDiscarded, ZoneType.Graveyard, sa);
            } else if (mode.endsWith("YouChoose") || mode.endsWith("TgtChoose")) {
                CardCollectionView dPHand = p.getCardsIn(ZoneType.Hand);
                if (dPHand.isEmpty()) {
                    continue;
                }

                if (sa.hasParam("RevealNumber")) {
                    int amount = AbilityUtils.calculateAmount(source, sa.getParam("RevealNumber"), sa);
                    dPHand = p.getController().chooseCardsToRevealFromHand(amount, amount, dPHand);
                }

                Player chooser = p;
                if (mode.endsWith("YouChoose")) {
                    chooser = sa.getActivatingPlayer();
                } else if (mode.equals("RevealTgtChoose")) {
                    chooser = targets.get(0);
                }

                final String valid = sa.getParamOrDefault("DiscardValid", "Card");
                CardCollection validCards = CardLists.getValidCards(dPHand, valid, source.getController(), source, sa);

                int min = sa.hasParam("AnyNumber") || sa.hasParam("Optional") ? 0 : Math.min(validCards.size(), numCards);
                int max = sa.hasParam("AnyNumber") ? validCards.size() : Math.min(validCards.size(), numCards);

                // a chooser about to pick is shown dPHand by that choice, so gets no separate reveal
                final boolean canDiscard = p.canDiscardBy(sa, true);
                final Player choosing = max > 0 && canDiscard ? chooser : null;
                if (mode.startsWith("Reveal")) {
                    game.getAction().revealTo(dPHand, game.getPlayers().filter(other -> other != p && other != choosing));
                }
                if (mode.startsWith("Look") && p != chooser && choosing == null) {
                    game.getAction().revealTo(dPHand, chooser);
                }

                if (!canDiscard) {
                    continue;
                }

                // Reveal/Look modes disclose dPHand to the chooser; non-valid revealed cards should remain visible during the choice.
                final boolean revealed = mode.startsWith("Reveal") || mode.startsWith("Look");
                final DelayedReveal delayedReveal = revealed ? new DelayedReveal(dPHand, ZoneType.Hand, PlayerView.get(p)) : null;
                toBeDiscarded = max == 0 ? CardCollection.EMPTY : chooser.getController().chooseCardsToDiscardFrom(p, sa, validCards, min, max, delayedReveal);

                if (toBeDiscarded.isEmpty()) {
                    continue;
                }

                toBeDiscarded = GameActionUtil.orderCardsByTheirOwners(game, toBeDiscarded, ZoneType.Graveyard, sa);

                if (mode.startsWith("Reveal") && p != chooser) {
                    p.getController().reveal(toBeDiscarded, ZoneType.Hand, p, Localizer.getInstance().getMessage("lblPlayerHasChosenCardsFrom", chooser.getName()));
                }
            }
            discardedMap.put(p, toBeDiscarded);
        }

        if (sa.hasParam("RememberDiscardingPlayers")) {
            source.addRemembered(discardedMap.keySet());
        }

        Map<AbilityKey, Object> params = AbilityKey.newMap();
        CardZoneTable table = AbilityKey.addCardZoneTableParams(params, sa);

        if (mode.equals("Random")) {
            params.put(AbilityKey.Random, true);
        }

        // extra check for Circling Vultures
        discard(sa, !(sa instanceof AbilityStatic), discardedMap, params);

        table.triggerChangesZoneAll(game, sa);
    }
}
