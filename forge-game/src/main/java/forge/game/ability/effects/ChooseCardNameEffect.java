package forge.game.ability.effects;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.google.common.collect.Lists;
import forge.StaticData;
import forge.card.CardFacePredicates;
import forge.card.CardRules;
import forge.card.CardSplitType;
import forge.card.ICardFace;
import forge.game.ability.AbilityUtils;
import forge.game.GameLogEntryType;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.event.GameEventAddLog;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.item.PaperCard;
import forge.util.*;
import org.apache.commons.lang3.StringUtils;

public class ChooseCardNameEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        return Lang.joinHomogenous(getTargetPlayers(sa)) + " names a card.";
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();

        String valid = "Card";
        String validDesc = null;
        String message = null;

        if (sa.hasParam("ValidCards")) {
            valid = sa.getParam("ValidCards");
            validDesc = sa.getParam("ValidDescription");
        }

        boolean randomChoice = sa.hasParam("AtRandom");
        boolean chooseFromDefined = sa.hasParam("ChooseFromDefinedCards");
        boolean chooseFromList = sa.hasParam("ChooseFromList");

        if (!randomChoice) {
            if (sa.hasParam("SelectPrompt")) {
                message = sa.getParam("SelectPrompt");
            } else if (null == validDesc) {
                message = Localizer.getInstance().getMessage("lblChooseACardName");
            } else {
                message = Localizer.getInstance().getMessage("lblChooseASpecificCard", validDesc);
            }
        }

        for (final Player p : getTargetPlayers(sa)) {
            if (!p.isInGame()) {
                continue;
            }
            String chosen;
            if (chooseFromDefined) {
                CardCollection choices = AbilityUtils.getDefinedCards(host, sa.getParam("ChooseFromDefinedCards"), sa);
                choices = CardLists.getValidCards(choices, valid, host.getController(), host, sa);
                List<ICardFace> faces = new ArrayList<>();
                // get Card
                for (final Card c : choices) {
                    final CardRules rules = c.getRules();
                    if (faces.contains(rules.getMainPart()))
                        continue;
                    faces.add(rules.getMainPart());
                    // Alhammarret only allows Split for other faces
                    if (rules.getSplitType() == CardSplitType.Split) {
                        faces.add(rules.getOtherPart());
                    }
                }
                Collections.sort(faces);
                chosen = p.getController().chooseCardName(sa, faces, message);
            } else if (chooseFromList) {
                String [] names = sa.getParam("ChooseFromList").split(",");
                List<ICardFace> faces = new ArrayList<>();
                for (String name : names) {
                    // Cardnames that include "," must use ";" instead in ChooseFromList$ (i.e. Tovolar; Dire Overlord)
                    name = name.replace(";", ",");
                    if (sa.hasParam("ExcludeChosen") && host.getNamedCards().contains(name)) {
                        continue;
                    }
                    faces.add(StaticData.instance().getCommonCards().getFaceByName(name));
                }
                if (randomChoice) {
                    chosen = Aggregates.random(faces).getName();
                } else {
                    chosen = p.getController().chooseCardName(sa, faces, message);
                }
            } else {
                // use CardFace because you might name a alternate names
                Predicate<ICardFace> cpp = x -> true;
                if (sa.hasParam("ValidCards")) {
                    List<String> newValid = Lists.newArrayList();
                    for (String v: valid.split(",")) {
                        //Calculating/replacing this must happen before running valid in CardFacePredicates
                        if (v.contains("cmcEQ") && !StringUtils.isNumeric(v.split("cmcEQ")[1])) {
                            String s = v.split("cmcEQ")[1];
                            v = v.replace(s, String.valueOf(AbilityUtils.calculateAmount(host, s, sa)));
                        }
                        if (v.contains("ManaCost=")) {
                            if (v.contains("ManaCost=Equipped")) {
                                String s = host.getEquipping().getManaCost().getShortString();
                                v = v.replace("=Equipped", s);
                            } else if (v.contains("ManaCost=Imprinted")) {
                                String s = host.getImprintedCards().getFirst().getManaCost().getShortString();
                                v = v.replace("=Imprinted", s);
                            }
                        }
                        newValid.add(v);
                    }
                    valid = String.join(",", newValid);
                    cpp = IterableUtil.or(newValid.stream().map(v -> CardFacePredicates.valid(v)).collect(Collectors.toList()));
                    if (sa.hasParam("ExcludeChosen")) {
                        final Predicate<ICardFace> innerCpp = cpp;
                        cpp = face -> innerCpp.test(face) && !host.getNamedCards().contains(face.getName());
                    }
                    // the face predicate only sees printed values, e.g. a back face's mana value is that of its front face
                    final Predicate<ICardFace> faceCpp = cpp;
                    final String[] validCards = valid.split(",");
                    cpp = face -> faceCpp.test(face) && (isMainFace(face) || isValidName(face, validCards, p, sa));
                }
                if (randomChoice) {
                    StaticData.instance().ensureAllCardsLoaded();
                    chosen = StaticData.instance().getCommonCards().streamAllFaces()
                            .filter(cpp).collect(StreamUtil.random()).map(ICardFace::getName).orElse("");
                } else {
                    chosen = p.getController().chooseCardName(sa, cpp, valid, message);
                }
            }

            if (!chosen.isEmpty()) {
                host.addNamedCard(chosen);
                // the name is public information (Cabal Therapy, Pithing Needle): the log must say which card it was.
                p.getGame().fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE,
                        p + " names " + chosen + " (" + host + ").", host));
            }
            if (!randomChoice) {
                p.setNamedCard(chosen);
            }
        }
    }

    private static boolean isMainFace(ICardFace face) {
        CardRules rules = StaticData.instance().getCommonCards().getRules(face.getName(), true);
        return rules == null || rules.getMainPart().getName().equals(face.getName());
    }

    private static boolean isValidName(ICardFace face, String[] valid, Player p, SpellAbility sa) {
        PaperCard cp = StaticData.instance().getCommonCards().getCard(face.getName());
        if (cp == null) {
            return false;
        }
        final Card host = sa.getHostCard();
        Card c = Card.fromPaperCard(cp, p);
        CardUtil.turnToRightFace(face.getName(), c);
        return c.isValid(valid, host.getController(), host, sa);
    }
}
