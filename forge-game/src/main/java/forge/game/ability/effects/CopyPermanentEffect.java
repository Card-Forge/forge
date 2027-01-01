package forge.game.ability.effects;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import forge.card.GamePieceType;
import forge.item.PaperCardPredicates;
import forge.util.*;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.mutable.MutableBoolean;

import com.google.common.collect.Lists;

import forge.StaticData;
import forge.card.CardRarity;
import forge.card.CardRulesPredicates;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CardFactory;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CardZoneTable;
import forge.game.card.TokenCreateTable;
import forge.game.event.GameEventCombatChanged;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;

public class CopyPermanentEffect extends TokenEffectBase {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        if (sa.hasParam("Populate")) {
            return "Populate. (Create a token that's a copy of a creature token you control.)";
        }
        final StringBuilder sb = new StringBuilder();

        final Player activator = sa.getActivatingPlayer();
        final int numCopies = sa.hasParam("NumCopies") ?
                AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("NumCopies"), sa) : 1;

        sb.append(activator).append(" creates ");
        if (sa.hasParam("DefinedName")) {
            sb.append(Lang.nounWithNumeralExceptOne(numCopies, sa.getParam("DefinedName") + " token"));
        } else {
            final List<Card> tgtCards = getTargetCards(sa);
            boolean justOne = tgtCards.size() == 1;
            boolean addKWs = sa.hasParam("AddKeywords");

            sb.append(Lang.nounWithNumeralExceptOne(numCopies, "token"));
            sb.append(numCopies == 1 ? " that's a copy" : " that are copies").append(" of ");
            sb.append(Lang.joinHomogenous(tgtCards));

            if (addKWs) {
                final List<String> keywords = Lists.newArrayList();
                keywords.addAll(Arrays.asList(sa.getParam("AddKeywords").split(" & ")));
                if (sa.getDescription().contains("except")) {
                    sb.append(", except ").append(justOne ? "it has " : "they have ");
                } else {
                    sb.append(". ").append(justOne ? "It gains " : "They gain ");
                }
                sb.append(Lang.joinHomogenous(keywords).toLowerCase());
            }

            if (sa.hasParam("AddTriggers")) {
                final String oDesc = sa.getDescription();
                final String trigStg = oDesc.contains("\"") ?
                        oDesc.substring(oDesc.indexOf("\""),oDesc.lastIndexOf("\"") + 1) :
                        "[trigger text parsing error]";
                if (addKWs) {
                    sb.append(" and ").append(trigStg);
                } else {
                    sb.append(". ").append(justOne ? "It gains " : "They gain ").append(trigStg);
                }
            } else {
                sb.append(".");
            }

            if (sa.hasParam("AtEOT")) {
                String atEOT = sa.getParam("AtEOT");
                String verb = "Sacrifice ";
                if (atEOT.startsWith("Exile")) {
                    verb = "Exile ";
                }
                sb.append(" ").append(verb).append(justOne ? "it " : "them ").append("at ");
                String when = "the beginning of the next end step.";
                if (atEOT.endsWith("Combat")) {
                    when = "end of combat.";
                }
                sb.append(when);
            }
        }

        return sb.toString();
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityEffect#resolve(forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final Player activator = sa.getActivatingPlayer();
        final Game game = host.getGame();
        boolean useZoneTable = true;
        boolean chosenMap = "ChosenMap".equals(sa.getParam("Defined"));
        CardZoneTable triggerList = sa.getChangeZoneTable();
        if (triggerList == null) {
            triggerList = new CardZoneTable(game.copyLastStateBattlefield(), game.copyLastStateGraveyard());
            useZoneTable = false;
        }
        if (sa.hasParam("ChangeZoneTable")) {
            sa.setChangeZoneTable(triggerList);
            useZoneTable = true;
        }

        MutableBoolean combatChanged = new MutableBoolean(false);
        TokenCreateTable tokenTable = new TokenCreateTable();

        if (sa.hasParam("Optional") && !activator.getController().confirmAction(sa, null,
                Localizer.getInstance().getMessage("lblCopyPermanentConfirm"), null)) {
            return;
        }

        final int numCopies = sa.hasParam("NumCopies") ? AbilityUtils.calculateAmount(host,
                sa.getParam("NumCopies"), sa) : 1;

        List<Player> controllers = Lists.newArrayList();
        if (sa.hasParam("Controller")) {
            controllers = AbilityUtils.getDefinedPlayers(host, sa.getParam("Controller"), sa);
        } else if (chosenMap) {
            controllers.addAll(host.getChosenMap().keySet());
        }
        if (controllers.isEmpty()) {
            controllers.add(activator);
        }

        for (final Player controller : controllers) {
            if (!controller.isInGame()) {
                continue;
            }
            List<Card> tgtCards = Lists.newArrayList();

            if (sa.hasParam("ValidSupportedCopy")) {
                StaticData.instance().ensureAllCardsLoaded();
                Iterable<PaperCard> cards = StaticData.instance().getCommonCards().getUniqueCards();
                String valid = sa.getParam("ValidSupportedCopy");
                if (valid.contains("X")) {
                    valid = TextUtil.fastReplace(valid,
                            "X", Integer.toString(AbilityUtils.calculateAmount(host, "X", sa)));
                }
                if (StringUtils.containsIgnoreCase(valid, "creature")) {
                    cards = IterableUtil.filter(cards, PaperCardPredicates.IS_CREATURE);
                }
                if (StringUtils.containsIgnoreCase(valid, "equipment")) {
                    Predicate<PaperCard> cpp = PaperCardPredicates.fromRules(CardRulesPredicates.IS_EQUIPMENT);
                    cards = IterableUtil.filter(cards, cpp);
                }
                if (sa.hasParam("RandomCopied")) {
                    List<PaperCard> copysource = Lists.newArrayList(cards);
                    List<Card> choice = Lists.newArrayList();
                    final String num = sa.getParamOrDefault("RandomNum", "1");
                    int ncopied = AbilityUtils.calculateAmount(host, num, sa);
                    while (ncopied > 0 && !copysource.isEmpty()) {
                        final PaperCard cp = Aggregates.random(copysource);
                        Card possibleCard = Card.fromPaperCard(cp, activator); // Need to temporarily set the Owner so the Game is set

                        if (possibleCard.isValid(valid, host.getController(), host, sa)) {
                            if (host.getController().isAI() && possibleCard.getRules() != null && possibleCard.getRules().getAiHints().getRemAIDecks())
                                continue;
                            choice.add(possibleCard);
                            ncopied -= 1;
                        }
                        copysource.remove(cp);
                    }
                    tgtCards = choice;

                    System.err.println("Copying random permanent(s): " + tgtCards.toString());
                }
            } else if (sa.hasParam("DefinedName")) {
                String name = sa.getParam("DefinedName");
                if (name.equals("NamedCard")) {
                    if (!host.getNamedCard().isEmpty()) {
                        name = host.getNamedCard();
                    }
                }
                PaperCard pc = StaticData.instance().getCommonCards().getUniqueByName(name);
                if (pc != null) {
                    tgtCards.add(Card.fromPaperCard(pc, controller));
                }
            } else if (sa.hasParam("Choices")) {
                Player chooser = activator;
                if (sa.hasParam("Chooser")) {
                    final String choose = sa.getParam("Chooser");
                    chooser = AbilityUtils.getDefinedPlayers(host, choose, sa).get(0);
                }

                // For Mimic Vat with mutated creature, need to choose one imprinted card
                CardCollectionView choices = sa.hasParam("Defined") ? getDefinedCardsOrTargeted(sa) : game.getCardsIn(ZoneType.Battlefield);
                choices = CardLists.getValidCards(choices, sa.getParam("Choices"), activator, host, sa);
                if (!choices.isEmpty()) {
                    String title = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle") : Localizer.getInstance().getMessage("lblChooseaCard");

                    if (sa.hasParam("WithDifferentNames")) {
                        // any Number of choices with different names
                        while (!choices.isEmpty()) {
                            Card choosen = chooser.getController().chooseSingleEntityForEffect(choices, sa, title, true, null);

                            if (choosen != null) {
                                tgtCards.add(choosen);
                                choices = CardLists.filter(choices, CardPredicates.sharesNameWith(choosen).negate());
                            } else if (chooser.getController().confirmAction(sa, PlayerActionConfirmMode.OptionalChoose, Localizer.getInstance().getMessage("lblCancelChooseConfirm"), null)) {
                                break;
                            }
                        }
                    } else {
                        Card choosen = chooser.getController().chooseSingleEntityForEffect(choices, sa, title, false, null);
                        if (choosen != null) {
                            tgtCards.add(choosen);
                        }
                    }
                }
            } else if (chosenMap) {
                if (sa.hasParam("ChosenMapIndex")) {
                    final int index = Integer.parseInt(sa.getParam("ChosenMapIndex"));
                    if (index >= host.getChosenMap().get(controller).size()) continue;
                    tgtCards.add(host.getChosenMap().get(controller).get(index));
                } else tgtCards = host.getChosenMap().get(controller);
            } else {
                tgtCards = getDefinedCardsOrTargeted(sa);
            }

            for (final Card c : tgtCards) {
                // 111.5. Similarly, if an effect would create a token that is a copy of an instant or sorcery card, no token is created.
                // instant and sorcery can't enter the battlefield
                // and it can't be replaced by other tokens
                if (c.isInstant() || c.isSorcery()) {
                    continue;
                }

                // because copy should be able to copy LKI values, don't handle target and timestamp there

                if (sa.hasParam("ForEach")) {
                    for (Player p : AbilityUtils.getDefinedPlayers(host, sa.getParam("ForEach"), sa)) {
                        if (sa.hasParam("OptionalForEach") && !activator.getController().confirmAction(sa, null,
                                Localizer.getInstance().getMessage("lblCopyPermanentConfirm") + " (" + p + ")", null)) {
                            continue;
                        }
                        Card proto = getProtoType(sa, c, controller);
                        proto.addRemembered(p);
                        tokenTable.put(controller, proto, numCopies);
                    }
                } else {
                    tokenTable.put(controller, getProtoType(sa, c, controller), numCopies);
                }
            } // end foreach Card
        }

        makeTokenTable(tokenTable, true, triggerList, combatChanged, sa);

        if (!useZoneTable) {
            triggerList.triggerChangesZoneAll(game, sa);
        }
        if (combatChanged.isTrue()) {
            game.updateCombatForView();
            game.fireEvent(new GameEventCombatChanged());
        }
    }

    public static Card getProtoType(final SpellAbility sa, final Card original, final Player newOwner) {
        final Card copy;
        if (sa.hasParam("DefinedName")) {
            copy = original;
            String name = TextUtil.fastReplace(TextUtil.fastReplace(original.getName(), ",", ""), " ", "_").toLowerCase();
            String set = sa.getOriginalHost().getSetCode();
            String collectorsNumber = sa.getOriginalHost().getCollectorsNumber();
            copy.getCurrentState().setRarity(CardRarity.Token);
            copy.getCurrentState().setSetCode(set);
            copy.getCurrentState().setCollectorNumber(collectorsNumber);
            copy.getCurrentState().setImageKey(StaticData.instance().getOtherImageKey(name, set));
        } else {
            final Card host = sa.getHostCard();

            int id = newOwner == null ? 0 : newOwner.getGame().nextCardId();
            // need to create a physical card first, i need the original card faces
            if (original.getPaperCard() == null) {
                // a token made from its own characteristics (not from a card script) has no paper card to rebuild
                // the faces from; the states copied below carry everything the copy needs
                copy = new Card(id, host.getGame());
                copy.setOwner(newOwner);
            } else {
                copy = CardFactory.getCard(original.getPaperCard(), newOwner, id, host.getGame());
            }

            copy.setStates(CardFactory.getCloneStates(original, copy, sa));
            // force update the now set State
            if (original.isTransformable()) {
                copy.setState(original.isTransformed() ? CardStateName.Backside : CardStateName.Original, true, true);
                // 707.8a If an effect creates a token that is a copy of a transforming permanent or a transforming double-faced card not on the battlefield,
                // the resulting token is a transforming token that has both a front face and a back face.
                // The characteristics of each face are determined by the copiable values of the same face of the permanent it is a copy of, as modified by any other copy effects that apply to that permanent.
                // If the token is a copy of a transforming permanent with its back face up, the token enters the battlefield with its back face up.
                // This rule does not apply to tokens that are created with their own set of characteristics and enter the battlefield as a copy of a transforming permanent due to a replacement effect.
                copy.setBackSide(original.isBackSide());
            } else {
                copy.setState(copy.getCurrentStateName(), true, true);
            }
        }
        // spire
        copy.setMarkedColors(original.getMarkedColors());

        copy.setTokenSpawningAbility(sa);
        copy.setGamePieceType(GamePieceType.TOKEN);

        return copy;
    }

    @Override
    public void buildSpellAbility(SpellAbility sa) {
        super.buildSpellAbility(sa);
        if (sa.hasParam("Populate")) {
            sa.putParam("Choices", "Creature.token+YouCtrl");
            sa.putParam("ChoiceTitle", "Choose a creature token to copy");
            if (!sa.hasParam("SpellDescription")) {
                StringBuilder sb = new StringBuilder("Populate");
                sb.append(" (Create a token that's a copy of a creature token you control.)");
                sa.putParam("SpellDescription", sb.toString());
            }
        }
    }
}
