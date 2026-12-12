package forge.game.ability.effects;

import forge.game.player.PlayerController;
import java.util.Collections;
import com.google.common.collect.Lists;
import forge.GameCommand;
import forge.StaticData;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.IterableUtil;
import forge.util.Localizer;
import forge.util.collect.FCollection;

import java.util.ArrayList;
import java.util.Arrays;
import forge.util.Lang;

import java.util.List;

public class CloneEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();
        final Card host = sa.getHostCard();
        Card tgtCard = host;

        Card cardToCopy = host;
        if (sa.hasParam("Defined")) {
            List<Card> cloneSources = AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa);
            if (!cloneSources.isEmpty()) {
                cardToCopy = cloneSources.get(0);
            }
        } else if (sa.usesTargeting()) {
            cardToCopy = sa.getTargetCard();
        }

        List<Card> cloneTargets = AbilityUtils.getDefinedCards(host, sa.getParam("CloneTarget"), sa);
        if (!cloneTargets.isEmpty()) {
            tgtCard = cloneTargets.get(0);
        }

        sb.append(tgtCard);
        if (cardToCopy == null) {
            // chosen on resolution ("a creature you control", ...)
            final String[] valid = sa.usesTargeting() ? sa.getTargetRestrictions().getValidTgts() : null;
            final String choice = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle").toLowerCase().replaceFirst("^choose ", "")
                    : valid != null && valid.length > 0 ? Lang.getInstance().describeValidList(String.join(",", valid))
                    : sa.hasParam("Choices") ? Lang.getInstance().describeValidList(sa.getParam("Choices")) : "permanent";
            sb.append(" becomes a copy of ").append(Lang.startsWithVowel(choice) ? "an " : "a ").append(choice).append(".");
        } else {
            sb.append(" becomes a copy of ").append(cardToCopy).append(".");
        }

        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        if (!checkValidDuration(sa.getParam("Duration"), sa)) {
            return;
        }

        final Card host = sa.getHostCard();
        final Player activator = sa.getActivatingPlayer();
        List<Card> cloneTargets = new ArrayList<>();
        final Game game = activator.getGame();
        final List<String> pumpKeywords = Lists.newArrayList();

        if (sa.hasParam("PumpKeywords")) {
            pumpKeywords.addAll(Arrays.asList(sa.getParam("PumpKeywords").split(" & ")));
        }

        // find cloning source i.e. thing to be copied
        Card cardToCopy = null;

        if (sa.hasParam("Choices")) {
            ZoneType choiceZone = ZoneType.Battlefield;
            if (sa.hasParam("ChoiceZone")) {
                choiceZone = ZoneType.smartValueOf(sa.getParam("ChoiceZone"));
            }
            CardCollection choices = new CardCollection(game.getCardsIn(choiceZone));

            // choices need to be filtered by LastState Battlefield or Graveyard
            // if a Clone enters the field as other cards it could clone,
            // the clone should not be able to clone them
            // but do that only for Replacement Effects
            CardCollectionView lastState = null;
            if (sa.isReplacementAbility()) {
                if (choiceZone.equals(ZoneType.Battlefield)) {
                    lastState = sa.getLastStateBattlefield();
                } else if (choiceZone.equals(ZoneType.Graveyard)) {
                    lastState = sa.getLastStateGraveyard();
                }
            }

            if (lastState == null) {
                choices = CardLists.getValidCards(choices, sa.getParam("Choices"), activator, host, sa);
            } else {
                // CR 614.12a what it can copy is decided by how they looked before the event
                choices.retainAll(CardLists.getValidCards(lastState, sa.getParam("Choices"), activator, host, sa));
            }
            boolean choiceOpt = sa.hasParam("ChoiceOptional");

            String title = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle") :
                    Localizer.getInstance().getMessage("lblChooseaCard") + " ";
            cardToCopy = activator.getController().chooseSingleEntityForEffect(choices, sa, title, choiceOpt, null);
        } else if (sa.hasParam("Defined")) {
            List<Card> cloneSources = AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa);
            if (!cloneSources.isEmpty()) {
                cardToCopy = cloneSources.get(0);
            }
        } else if (sa.usesTargeting()) {
            cardToCopy = sa.getTargetCard();
        } else if (sa.hasParam("CopyFromChosenName")) {
            String name = host.getNamedCard();
            cardToCopy = Card.fromPaperCard(StaticData.instance().getCommonCards().getUniqueByName(name), activator);
        }
        if (cardToCopy == null) {
            return;
        }

        final boolean optional = sa.hasParam("Optional");
        if (optional && !host.getController().getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblDoYouWantCopy", cardToCopy.getTranslatedName()), cardToCopy, PlayerController.affectedCardsParams(Collections.singletonList(cardToCopy)))) {
            return;
        }

        // find target of cloning i.e. card becoming a clone
        if (sa.hasParam("CloneTarget")) {
            cloneTargets = AbilityUtils.getDefinedCards(host, sa.getParam("CloneTarget"), sa);
            if (cloneTargets.isEmpty()) {
                return;
            }
        } else if (sa.hasParam("Choices") && sa.usesTargeting()) {
            cloneTargets.add(sa.getTargetCard());
        } else {
            cloneTargets.add(host);
        }

        if (cloneTargets.contains(cardToCopy) && sa.hasParam("ExcludeChosen")) {
            cloneTargets.remove(cardToCopy);
        }

        final long ts = game.getNextTimestamp();

        for (Card tgtCard : cloneTargets) {
            if (sa.hasParam("CloneZone") &&
                    !tgtCard.isInZone(ZoneType.smartValueOf(sa.getParam("CloneZone")))) {
                continue;
            }

            if (tgtCard.isPhasedOut()) {
                continue;
            }

            game.getTriggerHandler().clearActiveTriggers(tgtCard, null);

            tgtCard.addCloneState(CardFactory.getCloneStates(cardToCopy, tgtCard, sa), ts);
            tgtCard.updateRooms();

            // set ETB tapped of clone
            if (sa.hasParam("IntoPlayTapped")) {
                tgtCard.setTapped(true);
            }

            if (!pumpKeywords.isEmpty()) {
                tgtCard.addChangedCardKeywords(pumpKeywords, Lists.newArrayList(), false, ts, null);
                TokenEffectBase.addPumpUntil(sa, tgtCard, ts);
            }

            tgtCard.updateStateForView();

            // when clone is itself, cleanup from old abilities
            if (host.equals(tgtCard) && !sa.hasParam("ImprintRememberedNoCleanup")) {
                tgtCard.clearImprintedCards();
                tgtCard.clearRemembered();
            }

            if (sa.hasParam("Duration")) {
                final Card cloneCard = tgtCard;
                // if clone is temporary, target needs old values back after (keep Death-Mask Duplicant working)
                final Iterable<Card> clonedImprinted = new CardCollection(tgtCard.getImprintedCards());
                final Iterable<Object> clonedRemembered = new FCollection<>(tgtCard.getRemembered());

                final GameCommand unclone = new GameCommand() {
                    private static final long serialVersionUID = -78375985476256279L;

                    @Override
                    public void run() {
                        if (cloneCard.removeCloneState(ts)) {
                            // remove values gained while being cloned
                            cloneCard.clearImprintedCards();
                            cloneCard.clearRemembered();
                            // restore original Remembered and Imprinted, ignore cards from players who lost
                            cloneCard.addImprintedCards(IterableUtil.filter(clonedImprinted, CardPredicates.ownerLives()));
                            cloneCard.addRemembered(IterableUtil.filter(clonedRemembered, Player.class));
                            cloneCard.addRemembered(IterableUtil.filter(IterableUtil.filter(clonedRemembered, Card.class), CardPredicates.ownerLives()));
                            if (cloneCard.isMutated()) {
                                cloneCard.removeMutatedStates();
                                cloneCard.rebuildMutatedStates(sa);
                            //if its both augmented and mutated, mutate takes care of it
                            } else if (cloneCard.isAugmented()) {
                                cloneCard.removeAugmentedStates();
                                cloneCard.rebuildAugmentedStates(sa);
                            }
                            //the augmentation failed and the augment pops off
                            if (cloneCard.getAugmentedWith() != null && !cloneCard.isAugmented()) {
                                Card augment = cloneCard.getAugmentedWith();
                                cloneCard.attachAugment(null);
                                Zone zone = cloneCard.getZone();
                                augment.getZone().remove(augment);
                                zone.add(augment);
                                augment.setZone(zone);
                            }
                            cloneCard.updateStateForView();
                            game.fireEvent(new GameEventCardStatsChanged(cloneCard));
                        }
                    }
                };

                addUntilCommand(sa, unclone);
            }

            // now we can also cleanup in case target was another card
            tgtCard.clearRemembered();
            tgtCard.clearImprintedCards();

            if (sa.hasParam("RememberCloneOrigin")) {
                tgtCard.addRemembered(cardToCopy);
            }
            // spire
            tgtCard.setMarkedColors(cardToCopy.getMarkedColors());

            game.fireEvent(new GameEventCardStatsChanged(tgtCard));
        }
    }
}
