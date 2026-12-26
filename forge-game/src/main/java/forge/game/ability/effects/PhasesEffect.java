package forge.game.ability.effects;

import java.util.List;
import java.util.Map;

import forge.game.ability.AbilityKey;
import forge.game.card.CardCollection;
import forge.game.trigger.TriggerType;
import forge.util.Lang;

import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityCantPhase;
import forge.game.zone.ZoneType;
import forge.util.Localizer;

public class PhasesEffect extends SpellAbilityEffect {

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#resolve(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected String getStackDescription(SpellAbility sa) {
        // when getStackDesc is called, just build exactly what is happening
        final StringBuilder sb = new StringBuilder();
        final List<Card> tgtCards = getTargetCards(sa);
        if (tgtCards.isEmpty()) {
            // chosen or defined when it resolves
            sb.append(sa.hasParam("AllValid") ? "All " + Lang.joinHomogenous(java.util.Arrays.asList(sa.getParam("AllValid").split(",")),
                    v -> Lang.getInstance().formatValidDesc(v, true, false), "and") + " phase out." : "It phases out.");
            return sb.toString();
        }
        sb.append(Lang.joinHomogenous(tgtCards));
        sb.append(tgtCards.size() == 1 ? " phases out." : " phase out.");
        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        CardCollectionView tgtCards;
        final Player activator = sa.getActivatingPlayer();
        final Game game = activator.getGame();
        final Card source = sa.getHostCard();
        final boolean phaseInOrOut = sa.hasParam("PhaseInOrOut");
        final boolean wontPhaseInNormal = sa.hasParam("WontPhaseInNormal");

        // CR 610.4c if the event of "phases out until" already happened, nothing phases out
        if (!checkValidDuration(sa.getParam("Duration"), sa)) {
            return;
        }

        if (sa.hasParam("AllValid")) {
            if (phaseInOrOut) {
                tgtCards = game.getCardsIncludePhasingIn(ZoneType.Battlefield);
            } else {
                tgtCards = game.getCardsIn(ZoneType.Battlefield);
            }
            tgtCards = AbilityUtils.filterListByType(tgtCards, sa.getParam("AllValid"), sa);
        } else {
            tgtCards = getDefinedCardsOrTargeted(sa);
        }
        if (sa.hasParam("AnyNumber")) {
            tgtCards = activator.getController().chooseCardsForEffect(tgtCards, sa,
                    Localizer.getInstance().getMessage("lblChooseAnyNumberToPhase"),
                    0, tgtCards.size(), true, null);
        }

        CardCollection phasedOut = new CardCollection();
        if (phaseInOrOut) { // Time and Tide and Oubliette
            CardCollection toPhase = new CardCollection();
            for (final Card tgtC : tgtCards) {
                if (tgtC.isPhasedOut() && StaticAbilityCantPhase.cantPhaseIn(tgtC)) {
                    continue;
                }
                if (!tgtC.isPhasedOut() && StaticAbilityCantPhase.cantPhaseOut(tgtC)) {
                    continue;
                }
                toPhase.add(tgtC);
            }
            for (final Card tgtC : toPhase) {
                Card gameCard = game.getCardState(tgtC, null);
                // gameCard is LKI in that case, the card is not in game anymore
                // or the timestamp did change
                // this should check Self too
                if (gameCard == null || !tgtC.equalsWithGameTimestamp(gameCard)) {
                    continue;
                }
                gameCard.phase(false);
                if (gameCard.isPhasedOut()) {
                    phasedOut.add(gameCard);
                    gameCard.setWontPhaseInNormal(wontPhaseInNormal);
                } else {
                    // won't trigger tap or untap triggers when phase in
                    if (sa.hasParam("Tapped")) {
                        gameCard.setTapped(true);
                    } else if (sa.hasParam("Untapped")) {
                        gameCard.setTapped(false);
                    }
                    gameCard.setWontPhaseInNormal(false);
                }
            }
        } else { // just phase out
            for (final Card tgtC : tgtCards) {
                Card gameCard = game.getCardState(tgtC, null);
                // gameCard is LKI in that case, the card is not in game anymore
                // or the timestamp did change
                // this should check Self too
                if (gameCard == null || !tgtC.equalsWithGameTimestamp(gameCard)) {
                    continue;
                }
                if (!gameCard.isPhasedOut() && !StaticAbilityCantPhase.cantPhaseOut(gameCard)) {
                    gameCard.phase(false);
                    if (gameCard.isPhasedOut()) {
                        if (sa.hasParam("RememberAffected")) {
                            source.addRemembered(gameCard);
                        }
                        phasedOut.add(gameCard);
                        gameCard.setWontPhaseInNormal(wontPhaseInNormal);
                    }
                }
            }
        }
        if (sa.hasParam("RememberValids")) {
            source.addRemembered(tgtCards);
        }
        if (!phasedOut.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Cards, phasedOut);
            game.getTriggerHandler().runTrigger(TriggerType.PhaseOutAll, runParams, false);
        }
        if (!phaseInOrOut && !phasedOut.isEmpty() && sa.hasParam("Duration")) {
            addPhaseInCommand(sa, phasedOut);
        }
    }

    /**
     * CR 610.4 "phases out until ...": when that happens, the cards phase in again. A card that phased in some other
     * way in between stays out of this, even if it phased out again (CR 610.4a).
     */
    private static void addPhaseInCommand(final SpellAbility sa, final CardCollection phasedOut) {
        final Game game = sa.getHostCard().getGame();
        final CardCollection waiting = new CardCollection(phasedOut);
        for (final Card c : phasedOut) {
            c.addPhaseInCommand(() -> waiting.remove(c));
        }
        addUntilCommand(sa, () -> {
            final CardCollection toPhaseIn = new CardCollection();
            for (final Card c : waiting) {
                final Card gameCard = game.getCardState(c, null);
                if (gameCard == null || !c.equalsWithGameTimestamp(gameCard) || !gameCard.isPhasedOut()) {
                    continue;
                }
                // it waits for this event no longer: if it can't phase in now, it does so in a later untap step
                gameCard.setWontPhaseInNormal(false);
                if (!StaticAbilityCantPhase.cantPhaseIn(gameCard)) {
                    toPhaseIn.add(gameCard);
                }
            }
            for (final Card c : toPhaseIn) {
                c.phase(false);
                // won't trigger tap triggers when phase in
                if (!c.isPhasedOut() && sa.hasParam("Tapped")) {
                    c.setTapped(true);
                }
            }
        });
    }
}
