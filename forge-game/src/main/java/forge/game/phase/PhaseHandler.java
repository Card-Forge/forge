/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.game.phase;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.MultimapBuilder;

import forge.game.*;
import forge.game.ability.AbilityKey;
import forge.game.ability.effects.AddTurnEffect;
import forge.game.ability.effects.SkipPhaseEffect;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.Cost;
import forge.game.cost.CostEnlist;
import forge.game.cost.CostExert;
import forge.game.event.*;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerView;
import forge.game.replacement.ReplacementResult;
import forge.game.replacement.ReplacementType;

import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityNoCleanupDamage;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.IHasForgeLog;
import forge.util.TextUtil;

import org.apache.commons.lang3.time.StopWatch;

import java.util.*;


/**
 * <p>
 * Phase class.
 * </p>
 *
 * @author Forge
 * @version $Id: PhaseHandler.java 13001 2012-01-08 12:25:25Z Sloth $
 */
public class PhaseHandler implements IHasForgeLog {

    // used for debugging phase timing
    private final StopWatch sw = new StopWatch();

    // Start turn at 0, since we start even before first untap
    private PhaseType phase = null;
    private int turn = 0;

    private final Stack<ExtraTurn> extraTurns = new Stack<>();
    private final Map<PhaseType, Stack<ExtraPhase>> extraPhases = Maps.newEnumMap(PhaseType.class);

    private int nUpkeepsThisTurn = 0;
    private int nUpkeepsThisGame = 0;
    private int nCombatsThisTurn = 0;
    private int nMainsThisTurn = 0;
    private int nEndOfTurnsThisTurn = 0;
    private int planarDiceSpecialActionThisTurn = 0;

    private Player playerTurn = null;
    private Player playerPreviousTurn = null;

    // priority player

    private Player pPlayerPriority = null;
    private Player pFirstPriority = null;
    private Combat combat = null;
    private boolean skipDamageSteps = false;
    private boolean bRepeatCleanup = false;

    /** The need to next phase. */
    private boolean givePriorityToPlayer = false;

    private final Game game;


    public PhaseHandler(final Game game0) {
        game = game0;
    }

    public final PhaseType getPhase() {
        return phase;
    }
    private void setPhase(final PhaseType phase0) {
        if (phase == phase0) { return; }
        phase = phase0;
        game.updatePhaseForView();
    }

    public final int getTurn() {
        return turn;
    }

    public final boolean isPlayerTurn(final Player player) {
        return playerTurn != null && playerTurn.sharesTeamWith(player);
    }

    /** The players taking the current turn: the active player, or the whole active team under shared team turns (CR 805.4). */
    public final PlayerCollection getActivePlayers() {
        return playerTurn.getSharedTeam();
    }

    /** The team member who stands for the team as its active player: the first of them in turn order. */
    private Player teamLead(final Player p) {
        if (!game.getRules().hasSharedTeamTurns()) {
            return p;
        }
        return Iterables.getFirst(game.getPlayersInTurnOrder().filter(p::sameTeam), p);
    }

    private Player nextTurnLead() {
        Player next = game.getNextPlayerAfter(playerTurn);
        while (next != null && next != playerTurn && isPlayerTurn(next)) {
            next = game.getNextPlayerAfter(next);
        }
        return next;
    }

    public final Player getPlayerTurn() {
        return playerTurn;
    }
    public final void setPlayerTurn(final Player playerTurn0) {
        if (playerTurn == playerTurn0) { return; }
        playerTurn = playerTurn0;
        game.updatePlayerTurnForView();
        resetPriority();
    }

    /** True if the next turn is this player's, or under shared team turns their team's (CR 805.4). */
    public final boolean isPlayerNextTurn(final Player player) {
        return player.sharesTeamWith(getNextTurn());
    }

    public final Player getPreviousPlayerTurn() {
        return playerPreviousTurn;
    }

    public final Player getPriorityPlayer() {
        return pPlayerPriority;
    }
    public final void setPriority(final Player p) {
        pFirstPriority = p;
        pPlayerPriority = p;
    }
    public final void resetPriority() {
        setPriority(playerTurn);
    }

    public final boolean inCombat() { return combat != null; }
    public final Combat getCombat() { return combat; }

    private void advanceToNextPhase() {
        PhaseType oldPhase = phase;
        boolean isTopsy = playerTurn.isPhasesReversed();
        boolean turnEnded = false;

        game.getStack().clearUndoStack(); //can't undo action from previous phase

        if (bRepeatCleanup) { // for when Cleanup needs to repeat itself
            bRepeatCleanup = false;
        } else {
            // If the phase that's ending has a stack of additional phases
            // Take the LIFO one and move to that instead of the normal one
            ExtraPhase extraPhase = null;
            if (extraPhases.containsKey(phase)) {
                extraPhase = extraPhases.get(phase).pop();
                PhaseType nextPhase = extraPhase.getPhase();
                // If no more additional phases are available, remove it from the map
                // and let the next add, reput the key
                if (extraPhases.get(phase).isEmpty()) {
                    extraPhases.remove(phase);
                }
                setPhase(nextPhase);
            } else {
                turnEnded = PhaseType.isLast(phase, isTopsy);
                setPhase(PhaseType.getNext(phase, isTopsy));
            }

            if (turnEnded) {
                turn++;
                extraPhases.clear();
                game.updateTurnForView();
                game.fireEvent(new GameEventTurnBegan(PlayerView.get(playerTurn), turn));

                for (final Player active : getActivePlayers()) {
                    // Tokens starting game in play should suffer from Sum. Sickness
                    for (final Card c : active.getCardsIn(ZoneType.Battlefield, false)) {
                        if (active.getTurn() > 0 || !c.isStartsGameInPlay()) {
                            c.setSickness(false);
                        }
                    }
                    active.incrementTurn();
                    if (playerTurn.isExtraTurn()) {
                        active.incrementExtraTurnsPlayed();
                    }

                    final int lands = CardLists.count(active.getLandsInPlay(), CardPredicates.UNTAPPED);
                    active.setNumPowerSurgeLands(lands);
                }
            }

            // CR 805.8: a step or phase that any player of the active team skips is skipped by the team
            ReplacementResult repres = ReplacementResult.NotReplaced;
            for (final Player active : getActivePlayers()) {
                final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(active);
                repRunParams.put(AbilityKey.Phase, phase);
                repres = game.getReplacementHandler().run(ReplacementType.BeginPhase, repRunParams);
                if (repres != ReplacementResult.NotReplaced) {
                    break;
                }
            }
            if (repres != ReplacementResult.NotReplaced) {
                // Currently there is no effect to skip entire beginning phase
                // If in the future that kind of effect is added, need to handle it too.
                // Handle skipping of entire combat phase
                if (phase == PhaseType.COMBAT_BEGIN) {
                    setPhase(PhaseType.COMBAT_END);
                }
                advanceToNextPhase();
                return;
            }

            if (extraPhase != null) {
                for (Trigger deltrig : extraPhase.getDelayedTriggers()) {
                    game.getTriggerHandler().registerThisTurnDelayedTrigger(deltrig);
                }
            }
        }

        String phaseType = oldPhase == phase ? "Repeat" : phase == PhaseType.getNext(oldPhase, isTopsy) ? "" : "Additional";
        game.fireEvent(new GameEventTurnPhase(playerTurn, phase, phaseType));
    }

    private boolean isSkippingPhase(final PhaseType phase) {
        switch (phase) {
            case DRAW:
                return turn == 1 && (game.getPlayers().size() == 2 || game.getRules().hasSharedTeamTurns());

            case COMBAT_BEGIN:
            case COMBAT_DECLARE_ATTACKERS:
                return !getActivePlayers().allMatch(Player::isInGame);

            case COMBAT_DECLARE_BLOCKERS:
                skipDamageSteps = !inCombat() || combat.getAttackers().isEmpty();
                //$FALL-THROUGH$
            case COMBAT_FIRST_STRIKE_DAMAGE:
            case COMBAT_DAMAGE:
                return skipDamageSteps;

            default:
                return false;
        }
    }

    // CR 514.1
    private void discardToHandSize(final Player player) {
        final int handSize = player.getZone(ZoneType.Hand).size();
        final int max = player.getMaxHandSize();
        // a negative maximum hand size still only means discarding the whole hand
        int numDiscard = player.isUnlimitedHandSize() || handSize <= max ? 0 : handSize - Math.max(max, 0);
        if (numDiscard <= 0) {
            return;
        }
        final CardZoneTable zoneMovements = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());
        Map<AbilityKey, Object> moveParams = AbilityKey.newMap();
        AbilityKey.addCardZoneTableParams(moveParams, zoneMovements);

        final CardCollection discarded = new CardCollection();
        List<Card> discardedBefore = Lists.newArrayList(player.getDiscardedThisTurn());
        for (Card c : player.getController().chooseCardsToDiscardToMaximumHandSize(numDiscard)) {
            Card moved = player.discard(c, null, false, moveParams);
            if (moved != null) {
                discarded.add(moved);
            }
        }
        zoneMovements.triggerChangesZoneAll(game, null);

        if (!discarded.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(player);
            runParams.put(AbilityKey.Cards, discarded);
            runParams.put(AbilityKey.Cause, null);
            runParams.put(AbilityKey.DiscardedBefore, discardedBefore);
            game.getTriggerHandler().runTrigger(TriggerType.DiscardedAll, runParams, false);
        }
    }

    private void onPhaseBegin() {
        boolean skipped = false;

        game.getTriggerHandler().resetActiveTriggers();
        game.getUndoManager().barrier("Phase Begin.");
        if (isSkippingPhase(phase)) {
            skipped = true;
            givePriorityToPlayer = false;
        } else  {
            // Perform turn-based actions
            switch (phase) {
                case UNTAP:
                    givePriorityToPlayer = false;
                    for (final Player active : getActivePlayers()) {
                        game.getUntap().executeUntil(active);
                    }
                    game.getUntap().executeAt();
                    break;

                case UPKEEP:
                    nUpkeepsThisTurn++;
                    nUpkeepsThisGame++;
                    for (final Player active : getActivePlayers()) {
                        game.getUpkeep().executeUntil(active);
                    }
                    game.getUpkeep().executeAt();

                    for (final Player active : getActivePlayers()) {
                        if (active.getCardsIn(ZoneType.Battlefield).anyMatch(Card::isContraption)) {
                            active.advanceCrankCounter();
                        }
                    }

                    break;

                case DRAW:
                    for (Player p : game.getPlayers()) {
                        p.resetNumDrawnThisDrawStep();
                    }
                    for (final Player active : getActivePlayers()) {
                        active.drawCard();
                    }
                    break;

                case MAIN1:
                    nMainsThisTurn++;

                    if (playerTurn.isArchenemy()) {
                        playerTurn.setSchemeInMotion(null);
                    }

                    GameEntityCounterTable table = new GameEntityCounterTable();
                    // CR 703.4f
                    for (final Player active : getActivePlayers()) {
                        for (Card c : active.getCardsIn(ZoneType.Battlefield)) {
                            if (c.isSaga() && c.hasChapter()) {
                                c.addCounter(CounterEnumType.LORE, 1, active, table);
                            }
                        }
                    }
                    table.replaceCounterEffect(game, null);

                    // CR 703.4g
                    for (final Player active : getActivePlayers()) {
                        if (active.getCardsIn(ZoneType.Battlefield).anyMatch(Card::isAttraction)) {
                            active.rollToVisitAttractions();
                        }
                    }

                    break;

                case COMBAT_BEGIN:
                    nCombatsThisTurn++;
                    combat = new Combat(playerTurn);
                    for (final Player active : getActivePlayers()) {
                        game.getBeginOfCombat().executeUntil(active);
                    }
                    //PhaseUtil.verifyCombat();
                    break;

                case COMBAT_DECLARE_ATTACKERS:
                    combat.initConstraints();
                    game.getStack().freezeStack(null);
                    declareAttackersTurnBasedAction();
                    game.getStack().unfreezeStack();

                    givePriorityToPlayer = inCombat();
                    break;

                case COMBAT_DECLARE_BLOCKERS:
                    combat.removeAbsentCombatants();
                    game.getStack().freezeStack(null);
                    declareBlockersTurnBasedAction();
                    game.getStack().unfreezeStack();
                    break;

                case COMBAT_FIRST_STRIKE_DAMAGE:
                    if (combat.removeAbsentCombatants()) {
                        game.updateCombatForView();
                    }

                    // no first strikers, skip this step
                    if (!combat.assignCombatDamage(true)) {
                        givePriorityToPlayer = false;
                    } else {
                        combat.dealAssignedDamage();
                    }
                    break;

                case COMBAT_DAMAGE:
                    if (combat.removeAbsentCombatants()) {
                        game.updateCombatForView();
                    }

                    if (!combat.assignCombatDamage(false)) {
                        givePriorityToPlayer = false;
                    } else {
                        combat.dealAssignedDamage();
                    }
                    break;

                case COMBAT_END:
                    // End Combat always happens
                    for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
                        c.onEndOfCombat(playerTurn);
                    }
                    game.getEndOfCombat().executeAt();

                    //SDisplayUtil.showTab(EDocID.REPORT_STACK.getDoc());
                    break;

                case MAIN2:
                    nMainsThisTurn++;
                    //SDisplayUtil.showTab(EDocID.REPORT_STACK.getDoc());
                    break;

                case END_OF_TURN:
                    nEndOfTurnsThisTurn++;
                    for (final Player active : getActivePlayers()) {
                        game.getEndOfTurn().executeUntil(active);
                        active.getController().resetAtEndOfTurn();
                    }

                    game.getEndOfTurn().executeAt();
                    break;

                case CLEANUP:
                    for (final Player active : getActivePlayers()) {
                        discardToHandSize(active);
                    }

                    // CR 514.2
                    for (final Card c : game.getCardsIncludePhasingIn(ZoneType.Battlefield)) {
                        if (!StaticAbilityNoCleanupDamage.damageNotRemoved(c)) {
                            c.setDamage(0);
                        }
                        c.setHasBeenDealtDeathtouchDamage(false);
                    }
                    game.getEndOfTurn().executeUntil();
                    for (final Player active : getActivePlayers()) {
                        game.getEndOfTurn().executeUntilEndOfPhase(active);
                        game.getEndOfTurn().registerUntilEndCommand(active);
                        game.getEndOfCombat().registerUntilEndCommand(active);
                    }

                    for (Player player : game.getPlayers()) {
                        player.getController().autoPassCancel(); // autopass won't wrap to next turn
                    }

                    nUpkeepsThisTurn = 0;
                    nCombatsThisTurn = 0;
                    nMainsThisTurn = 0;
                    nEndOfTurnsThisTurn = 0;
                    game.getStack().resetMaxDistinctSources();

                    // CR 514.3
                    givePriorityToPlayer = false;

                    // CR 514.3a - part for state-based actions
                    if (game.getAction().checkStateEffects(true)) {
                        bRepeatCleanup = true;
                        givePriorityToPlayer = true;
                    }
                    break;

                default:
                    break;
            }
        }

        if (!skipped) {
            // Run triggers if phase isn't being skipped
            for (final Player active : getActivePlayers()) {
                game.getTriggerHandler().runTrigger(TriggerType.Phase, AbilityKey.mapFromPlayer(active), false);
            }
        }

        // This line fixes Combat Damage triggers not going off when they should
        game.getStack().unfreezeStack();

        // CR 514.3a
        if (phase == PhaseType.CLEANUP && game.getStack().hasSimultaneousStackEntries()) {
            bRepeatCleanup = true;
            givePriorityToPlayer = true;
        }
    }

    private void onPhaseEnd() {
        onPhaseEnd(true);
    }
    private void onPhaseEnd(final boolean priorityWasGiven) {
        // If the Stack isn't empty why is nextPhase being called?
        // (a step in which nobody received priority may end with objects on the stack: CR 502.4, CR 725.1f)
        if (priorityWasGiven && !game.getStack().isEmpty()) {
            throw new IllegalStateException("Phase.nextPhase() is called, but Stack isn't empty.");
        }

        final Map<Player, Integer> lossMap = Maps.newHashMap();
        for (Player p : game.getPlayers()) {
            int burn = p.getManaPool().clearPool(true).size();

            if (p.getManaPool().hasBurn()) {
                final int lost = p.loseLife(burn, false, true, null);
                if (lost > 0) {
                    lossMap.put(p, lost);
                }
            }
        }
        if (!lossMap.isEmpty()) { // Run triggers if any player actually lost life
            final Map<AbilityKey, Object> runLifeLostParams = AbilityKey.mapFromPIMap(lossMap);
            game.getTriggerHandler().runTrigger(TriggerType.LifeLostAll, runLifeLostParams, false);
        }

        switch (phase) {
            case UPKEEP:
                for (Card c : game.getCardsIncludePhasingIn(ZoneType.Battlefield)) {
                    c.getDamageHistory().setNotAttackedSinceLastUpkeepOf(playerTurn);
                    c.getDamageHistory().setNotBlockedSinceLastUpkeepOf(playerTurn);
                    c.getDamageHistory().setNotBeenBlockedSinceLastUpkeepOf(playerTurn);
                    if (playerTurn.equals(c.getController()) && c.getTurnInZone() < game.getPhaseHandler().getTurn()) {
                        c.setCameUnderControlSinceLastUpkeep(false);
                    }
                }
                game.getUpkeep().executeUntilEndOfPhase(playerTurn);
                game.getUpkeep().registerUntilEndCommand(playerTurn);
                break;

            case UNTAP:
                game.getUntap().executeUntilEndOfPhase(playerTurn);
                break;

            case COMBAT_END:
                GameEventCombatEnded eventEndCombat = null;
                if (inCombat()) {
                    List<Card> attackers = combat.getAttackers();
                    List<Card> blockers = combat.getAllBlockers();
                    eventEndCombat = GameEventCombatEnded.fromCards(attackers, blockers);
                }
                endCombat();

                if (eventEndCombat != null) {
                    game.fireEvent(eventEndCombat);
                }
                break;

            case CLEANUP:
                if (!bRepeatCleanup) {
                    // only call onCleanupPhase when Cleanup is not repeated
                    game.onCleanupPhase();
                    // set previous player
                    playerPreviousTurn = this.getPlayerTurn();
                    setPlayerTurn(handleNextTurn());

                    // start effects for next turn (do this first for ControlPlayer)
                    game.getCleanup().executeUntil();
                    // done this after check state effects, so it only has effect next check
                    game.getCleanup().executeUntil(playerTurn);

                    handleMultiplayerEffects();

                    // "Trigger" for begin turn to get around a phase skipping
                    final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(playerTurn);
                    game.getTriggerHandler().runTrigger(TriggerType.TurnBegin, runParams, false);
                }
                planarDiceSpecialActionThisTurn = 0;
                // Play the End Turn sound
                game.fireEvent(new GameEventTurnEnded());
                game.getUndoManager().barrier("Turn Ended.");
                break;
            default: // no action
        }
    }

    private void declareAttackersTurnBasedAction() {
        if (getActivePlayers().anyMatch(CombatUtil::canAttack)) {
            boolean success = false;
            do {
                if (game.isGameOver()) { // they just like to close window at any moment
                    return;
                }

                // each member of an attacking team adds their own creatures to the one attack (CR 805.10b)
                for (final Player attacker : getActivePlayers()) {
                    if (!CombatUtil.canAttack(attacker)) {
                        continue;
                    }
                    final Player declarer = Objects.requireNonNullElse(attacker.getDeclaresAttackers(), attacker);
                    if (!game.getUndoManager().isOwner(declarer)) {
                        game.getUndoManager().barrier("Opponent declared attackers");
                    }
                    declarer.getController().declareAttackers(attacker, combat);
                }
                combat.removeAbsentCombatants();

                success = CombatUtil.validateAttackers(combat);
                if (!success) {
                    for (final Player attacker : getActivePlayers()) {
                        Objects.requireNonNullElse(attacker.getDeclaresAttackers(), attacker).getController().notifyOfValue(null, null, "Attack declaration invalid");
                    }
                    continue;
                }

                final CardCollection untapFromCancel = new CardCollection();
                // do a full loop first so attackers can't be used to pay for Propaganda
                for (final Card attacker : combat.getAttackers()) {
                    if (!attacker.attackVigilance()) {
                        // set tapped to true without firing triggers because it may affect propaganda costs
                        attacker.setTapped(true);
                        untapFromCancel.add(attacker);
                    }
                }

                // CR 508.1g, where each attacking player of a team chooses for their own creatures
                final List<Card> possibleExerters = new ArrayList<>();
                for (final Player attacker : getActivePlayers()) {
                    final Player declarer = Objects.requireNonNullElse(attacker.getDeclaresAttackers(), attacker);
                    final CardCollection own = CardLists.filterControlledBy(combat.getAttackers(), attacker);
                    final List<Card> exerters = CombatUtil.getOptionalAttackCostCreatures(own, CostExert.class);
                    if (!exerters.isEmpty()) {
                        possibleExerters.addAll(declarer.getController().exertAttackers(exerters));
                    }
                    final List<Card> enlisters = CombatUtil.getOptionalAttackCostCreatures(own, CostEnlist.class);
                    if (!enlisters.isEmpty()) {
                        // TODO might want to skip if can't be paid
                        possibleExerters.addAll(declarer.getController().enlistAttackers(enlisters));
                    }
                }

                for (final Card attacker : combat.getAttackers()) {
                    // TODO currently doesn't refund previous attackers (can really only happen if you cancel paying for a creature with an attack requirement that could be satisfied without a tax)
                    final boolean canAttack = CombatUtil.checkPropagandaEffects(game, attacker, combat, possibleExerters);

                    if (!canAttack) {
                        combat.removeFromCombat(attacker);
                        if (untapFromCancel.contains(attacker)) {
                            attacker.setTapped(false);
                        }
                        success = CombatUtil.validateAttackers(combat);
                        if (!success) {
                            for (Card c : untapFromCancel) {
                                c.setTapped(false);
                            }
                            game.fireEvent(new GameEventCardStatsChanged(untapFromCancel));
                            // might have been sacrificed while paying
                            combat.removeAbsentCombatants();
                            combat.initConstraints();
                            break;
                        }
                    }
                }
            } while (!success);

            CardCollection tapped = new CardCollection();
            for (final Card attacker : combat.getAttackers()) {
                if (!attacker.attackVigilance()) {
                    attacker.setTapped(false);
                    if (attacker.tap(true, null, null)) tapped.add(attacker);
                }
            }
            if (!tapped.isEmpty()) {
                final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                runParams.put(AbilityKey.Cards, tapped);
                game.getTriggerHandler().runTrigger(TriggerType.TapAll, runParams, false);
            }
        }

        if (game.isGameOver()) { // they just like to close window at any moment
            return;
        }

        game.getTriggerHandler().resetActiveTriggers();

        // Prepare and fire event 'attackers declared'
        Multimap<GameEntity, Card> attackersMap = ArrayListMultimap.create();
        for (GameEntity ge : combat.getDefenders()) {
            attackersMap.putAll(ge, combat.getAttackersOf(ge));
        }
        game.fireEvent(new GameEventAttackersDeclared(playerTurn, attackersMap));

        // CR 805.10c: with several attacking players, a trigger keyed to an attacking player runs once for each of them,
        // and any other trigger runs once for the whole attack
        final PlayerCollection attackingPlayers = game.getPlayersInTurnOrder(playerTurn).filter(p -> combat.getAttackers().anyMatch(c -> p.equals(c.getController())));
        final boolean team = attackingPlayers.size() > 1;
        // a null run stands for the whole attack
        final List<Player> runs = new ArrayList<>();
        if (team) {
            runs.add(null);
        }
        runs.addAll(attackingPlayers);
        for (final Player attacker : runs) {
            final CardCollection attackers = attacker == null ? combat.getAttackers() : CardLists.filterControlledBy(combat.getAttackers(), attacker);
            List<GameEntity> attackedTarget = new ArrayList<>();
            for (GameEntity ge : combat.getDefenders()) {
                final CardCollection attackersOf = attacker == null ? combat.getAttackersOf(ge) : CardLists.filterControlledBy(combat.getAttackersOf(ge), attacker);
                if (!attackersOf.isEmpty()) {
                    final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                    runParams.put(AbilityKey.Attackers, attackersOf);
                    runParams.put(AbilityKey.AttackingPlayer, attacker == null ? playerTurn : attacker);
                    if (team) {
                        runParams.put(AbilityKey.OneOfAttackingTeam, attacker != null);
                    }
                    runParams.put(AbilityKey.AttackedTarget, Collections.singletonList(ge));
                    attackedTarget.add(ge);
                    game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclaredOneTarget, runParams, false);
                }
            }
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Attackers, attackers);
            runParams.put(AbilityKey.AttackingPlayer, attacker == null ? playerTurn : attacker);
            runParams.put(AbilityKey.AttackedTarget, attackedTarget);
            if (team) {
                runParams.put(AbilityKey.OneOfAttackingTeam, attacker != null);
            }
            game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclared, runParams, false);
        }

        for (final Card c : combat.getAttackers()) {
            CombatUtil.checkDeclaredAttacker(game, c, combat, true);
        }

        game.getTriggerHandler().resetActiveTriggers();
        game.updateCombatForView();
        game.fireEvent(new GameEventCombatChanged());
    }

    private boolean declareBlockersFor(final Player p) {
        // Apply Odric's effect here
        Player whoDeclaresBlockers = Objects.requireNonNullElse(p.getDeclaresBlockers(), p);
        if (CombatUtil.canBlock(p, combat)) {
            // Replacement effects (for Camouflage)
            final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(p);
            repRunParams.put(AbilityKey.Player, whoDeclaresBlockers);
            ReplacementResult repres = game.getReplacementHandler().run(ReplacementType.DeclareBlocker, repRunParams);
            if (repres == ReplacementResult.NotReplaced) {
                if (!game.getUndoManager().isOwner(whoDeclaresBlockers)) {
                    game.getUndoManager().barrier("Opponent declared blockers");
                }
                // If not replaced, run normal declare blockers
                whoDeclaresBlockers.getController().declareBlockers(p, combat);
                return !whoDeclaresBlockers.getController().isAI() && !p.getController().isAI();
            }
        }
        return false;
    }

    private boolean payBlockCosts(final PlayerCollection defendingTeam, boolean canRetry) {
        for (Card blocker : CardLists.filterControlledBy(combat.getAllBlockers(), defendingTeam)) {
            for (Card attacker : combat.getAttackersBlockedBy(blocker)) {
                final Cost cost = CombatUtil.getBlockCost(game, blocker, attacker);
                if (cost == null) {
                    continue;
                }
                if (!CombatUtil.payBlockCost(blocker, cost)) {
                    // A first mana-only payment uses the controller's existing mana rollback.
                    // Retrying after other payment attempts would require rolling those costs back too.
                    if (canRetry && cost.isOnlyManaCost()) {
                        for (Card proposedBlocker : CardLists.filterControlledBy(combat.getAllBlockers(), defendingTeam)) {
                            combat.undoBlockingAssignment(proposedBlocker);
                        }
                        game.updateCombatForView();
                        game.fireEvent(new GameEventCombatChanged());
                        return false;
                    }
                    combat.removeBlockAssignment(attacker, blocker);
                }
                canRetry = false;
            }
        }
        return true;
    }

    private void declareBlockersTurnBasedAction() {
        Player p = playerTurn;
        final PlayerCollection declared = new PlayerCollection();

        do {
            p = game.getNextPlayerAfter(p);
            if (!combat.isPlayerAttacked(p) || declared.contains(p)) {
                continue;
            }
            // CR 805.10d: a defending team declares one combined block, and declares again until it is legal as a whole
            final PlayerCollection defendingTeam = p.getSharedTeam();
            declared.addAll(defendingTeam);
            while (true) {
                boolean canRetry = false;
                for (final Player defender : defendingTeam) {
                    canRetry |= declareBlockersFor(defender);
                    if (game.isGameOver()) { // they just like to close window at any moment
                        return;
                    }
                }
                String teamError = defendingTeam.size() > 1 ? CombatUtil.validateTeamBlock(combat, p) : null;
                if (teamError != null) {
                    for (final Player defender : defendingTeam) {
                        Objects.requireNonNullElse(defender.getDeclaresBlockers(), defender).getController().notifyOfValue(null, null, teamError);
                    }
                    continue;
                }
                final boolean finished = payBlockCosts(defendingTeam, defendingTeam.size() == 1 && canRetry);
                if (game.isGameOver()) {
                    return;
                }
                if (finished) {
                    break;
                }
            }

            // We may need to do multiple iterations removing blockers, since removing one may invalidate
            // others. The loop below is structured so that if no blockers were removed, no extra passes
            // are needed.
            boolean reachedSteadyState;
            do {
                reachedSteadyState = true;
                List<Card> remainingBlockers = CardLists.filterControlledBy(combat.getAllBlockers(), defendingTeam);
                for (Card c : remainingBlockers) {
                    boolean removeBlocker = false;
                    boolean cantBlockAlone = c.hasKeyword("CARDNAME can't attack or block alone.") || c.hasKeyword("CARDNAME can't block alone.");
                    if (remainingBlockers.size() < 2 && cantBlockAlone) {
                        removeBlocker = true;
                    } else if (remainingBlockers.size() < 3 && c.hasKeyword("CARDNAME can't block unless at least two other creatures block.")) {
                        removeBlocker = true;
                    } else if (c.hasKeyword("CARDNAME can't block unless a creature with greater power also blocks.")) {
                        removeBlocker = true;
                        int power = c.getNetPower();
                        // Note: This is O(n^2), but there shouldn't generally be many creatures with the above keyword.
                        for (Card c2 : remainingBlockers) {
                            if (c2.getNetPower() > power) {
                                removeBlocker = false;
                                break;
                            }
                        }
                    }
                    if (removeBlocker) {
                        combat.undoBlockingAssignment(c);
                        reachedSteadyState = false;
                    }
                }
            } while (!reachedSteadyState);

            // Team is done declaring blockers - redraw UI at this point

            for (final Player defender : defendingTeam) {
                // map: defender => (many) attacker => (many) blocker
                Map<GameEntity, Multimap<Card, Card>> blockers = Maps.newHashMap();
                for (GameEntity ge : combat.getDefendersControlledBy(defender)) {
                    Multimap<Card, Card> protectThisDefender = MultimapBuilder.hashKeys().arrayListValues().build();
                    for (Card att : combat.getAttackersOf(ge)) {
                        protectThisDefender.putAll(att, combat.getBlockers(att).isEmpty() ? List.of(att) : combat.getBlockers(att));
                    }
                    blockers.put(ge, protectThisDefender);
                }
                game.fireEvent(new GameEventBlockersDeclared(defender, blockers));
            }
        } while (p != playerTurn);

        // CR 509.2
        combat.orderBlockersForDamageAssignment();
        // CR 509.3
        combat.orderAttackersForDamageAssignment();

        combat.removeAbsentCombatants();

        combat.fireTriggersForUnblockedAttackers(game);

        final List<Card> declaredBlockers = combat.getAllBlockers();
        if (!declaredBlockers.isEmpty()) {
            final List<Card> blockedAttackers = Lists.newArrayList();
            for (final Card blocker : declaredBlockers) {
                for (final Card blockedAttacker : combat.getAttackersBlockedBy(blocker)) {
                    if (!blockedAttackers.contains(blockedAttacker)) {
                        blockedAttackers.add(blockedAttacker);
                    }
                }
            }
            final Map<AbilityKey, Object> bdRunParams = AbilityKey.newMap();
            bdRunParams.put(AbilityKey.Blockers, declaredBlockers);
            bdRunParams.put(AbilityKey.Attackers, blockedAttackers);
            game.getTriggerHandler().runTrigger(TriggerType.BlockersDeclared, bdRunParams, false);
        }

        for (final Card c1 : combat.getAllBlockers()) {
            if (c1.getDamageHistory().getCreatureBlockedThisCombat()) {
                continue;
            }

            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Blocker, c1);
            runParams.put(AbilityKey.Attackers, combat.getAttackersBlockedBy(c1));
            game.getTriggerHandler().runTrigger(TriggerType.Blocks, runParams, false);

            c1.getDamageHistory().setCreatureBlockedThisCombat(true);
            c1.getDamageHistory().clearNotBlockedSinceLastUpkeepOf();
        }

        List<Card> blocked = Lists.newArrayList();
        Map<Integer, Card> lkiCache = Maps.newHashMap();

        for (final Card a : combat.getAttackers()) {
            if (combat.isBlocked(a)) {
                a.getDamageHistory().clearNotBeenBlockedSinceLastUpkeepOf();
            }

            final List<Card> blockers = combat.getBlockers(a);
            if (blockers.isEmpty()) {
                continue;
            }

            blocked.add(a);

            {
                final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                runParams.put(AbilityKey.Attacker, a);
                runParams.put(AbilityKey.Blockers, blockers);
                runParams.put(AbilityKey.Defender, combat.getDefenderByAttacker(a));
                runParams.put(AbilityKey.DefendingPlayer, combat.getDefenderPlayerByAttacker(a));
                game.getTriggerHandler().runTrigger(TriggerType.AttackerBlocked, runParams, false);
            }

            // Run this trigger once for each blocker
            for (final Card b : blockers) {
                b.addBlockedThisTurn(CardCopyService.getLKICopy(a, lkiCache));
                a.addBlockedByThisTurn(CardCopyService.getLKICopy(b, lkiCache));

            	final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                runParams.put(AbilityKey.Attacker, a);
                runParams.put(AbilityKey.Blocker, b);
            	game.getTriggerHandler().runTrigger(TriggerType.AttackerBlockedByCreature, runParams, false);
            }

            a.getDamageHistory().setCreatureGotBlockedThisCombat(true);
        }

        if (!blocked.isEmpty()) {
            final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
            runParams.put(AbilityKey.Attackers, blocked);
            game.getTriggerHandler().runTrigger(TriggerType.AttackerBlockedOnce, runParams, false);
        }

        game.updateCombatForView();
        game.fireEvent(new GameEventCombatChanged());
    }

    public void restart() {
        extraPhases.clear();
        extraTurns.clear();
        turn = 0;
    }

    private Player handleNextTurn() {
        game.getStack().onNextTurn();

        game.getTriggerHandler().clearThisTurnDelayedTrigger();

        Player next = getNextActivePlayer();
        while (!next.isInGame()) {
            next = getNextActivePlayer();
        }

        for (final Player taking : next.getSharedTeam()) {
            game.getTriggerHandler().handlePlayerDefinedDelTriggers(taking);
        }

        for (final Card c : game.getCardsIncludePhasingIn(ZoneType.Battlefield)) {
            c.setStartedTheTurnUntapped(c.isUntapped());
        }

        game.setMonarchBeginTurn(game.getMonarch());

        if (game.getRules().hasAppliedVariant(GameType.Planechase) && game.getActivePlanes() != null) {
            for (Card p :game.getActivePlanes()) {
                if (p != null) {
                    p.setController(next, 0);
                    game.getAction().controllerChangeZoneCorrection(p);
                }
            }
        }
        return next;
    }

    private Player getNextActivePlayer() {
        ExtraTurn extraTurn = !extraTurns.isEmpty() ? extraTurns.pop() : null;
        Player nextPlayer = extraTurn != null ? extraTurn.getPlayer() : nextTurnLead();
        // The bottom of the extra turn stack is the normal turn
        boolean isExtraTurn = !extraTurns.isEmpty();

        nextPlayer.setExtraTurnCount(getExtraTurnForPlayer(nextPlayer));

        // CR 805.8: a turn that any player of the team skips is skipped by the whole team
        ReplacementResult repres = ReplacementResult.NotReplaced;
        for (final Player taking : nextPlayer.getSharedTeam()) {
            final Map<AbilityKey, Object> repRunParams = AbilityKey.mapFromAffected(taking);
            repRunParams.put(AbilityKey.ExtraTurn, isExtraTurn);
            repres = game.getReplacementHandler().run(ReplacementType.BeginTurn, repRunParams);
            if (repres != ReplacementResult.NotReplaced) {
                break;
            }
        }
        if (repres != ReplacementResult.NotReplaced) {
            if (extraTurn == null) {
                setPlayerTurn(nextPlayer);
            }
            return getNextActivePlayer();
        }

        nextPlayer.setExtraTurn(isExtraTurn);
        if (extraTurn != null) {
            for (Trigger deltrig : extraTurn.getDelayedTriggers()) {
                game.getTriggerHandler().registerThisTurnDelayedTrigger(deltrig);
            }
            if (extraTurn.isSkipUntap()) {
                SkipPhaseEffect.createSkipPhaseEffect(extraTurn.getSkipUntapSA(), nextPlayer, null, null, "Untap");
            }
            if (extraTurn.isCantSetSchemesInMotion()) {
                AddTurnEffect.createCantSetSchemesInMotionEffect(extraTurn.getCantSetSchemesInMotionSA());
            }
        }
        return nextPlayer;
    }

    public final boolean is(final PhaseType phase0, final Player player0) {
        return phase == phase0 && isPlayerTurn(player0);
    }
    public final boolean is(final PhaseType phase0) {
        return phase == phase0;
    }

    public final Player getNextTurn() {
        if (extraTurns.isEmpty()) {
            return nextTurnLead();
        }
        return extraTurns.peek().getPlayer();
    }

    public final ExtraTurn addExtraTurn(final Player player) {
        Player previous = null;
        // use a stack to handle extra turns, make sure the bottom of the stack restores original turn order
        if (extraTurns.isEmpty()) {
            extraTurns.push(new ExtraTurn(nextTurnLead()));
        } else {
            previous = extraTurns.peek().getPlayer();
        }

        ExtraTurn result = extraTurns.push(new ExtraTurn(teamLead(player)));
        for (final Player p : game.getPlayers()) {
            p.setExtraTurnCount(getExtraTurnForPlayer(p));
        }

        // get all players where the view should be updated
        List<Player> toUpdate = Lists.newArrayList(player);
        if (previous != null) {
            toUpdate.add(previous);
        }
        game.fireEvent(new GameEventPlayerStatsChanged(toUpdate));

        return result;
    }

    /**
     * Add an extra phase between afterPhase and nextPhase
     * @param afterPhase The phase to add extra phase after
     * @param extraPhaseList The list of extra phase(s) to be added
     * @param nextPhase The original next phase following afterPhase, after extra phase the flow will return to this phase
     * @return returns the added ExtraPhase object
     */
    public final ExtraPhase addExtraPhase(final PhaseType afterPhase, final List<PhaseType> extraPhaseList, PhaseType nextPhase) {
        // 500.8. Some effects can add phases to a turn. They do this by adding the phases directly after the specified phase.
        // If multiple extra phases are created after the same phase, the most recently created phase will occur first.
        for (int i = 0; i < extraPhaseList.size(); i++) {
            PhaseType extra = extraPhaseList.get(i);
            if (!extraPhases.containsKey(extra)) {
                extraPhases.put(extra, new Stack<>());
            }
            if (i < extraPhaseList.size() - 1 ) {
                extraPhases.get(extra).push(new ExtraPhase(extraPhaseList.get(i + 1)));
            } else {
                if (extraPhases.containsKey(afterPhase) && !extraPhases.get(afterPhase).isEmpty()) {
                    // Extra phase(s) was inserted already, link to the first step of inserted extra phase(s)
                    extraPhases.get(extra).push(extraPhases.get(afterPhase).pop());
                } else {
                    extraPhases.get(extra).push(new ExtraPhase(nextPhase));
                }
            }
        }
        if (!extraPhases.containsKey(afterPhase)) {
            extraPhases.put(afterPhase, new Stack<>());
        }
        return extraPhases.get(afterPhase).push(new ExtraPhase(extraPhaseList.get(0)));
    }

    public final boolean hasExtraPhaseAfter(final PhaseType afterPhase, final PhaseType extraPhase) {
        final Stack<ExtraPhase> phases = extraPhases.get(afterPhase);
        return phases != null && !phases.isEmpty() && phases.peek().getPhase() == extraPhase;
    }

    public final boolean isFirstCombat() {
        return nCombatsThisTurn == 1;
    }
    public final int getNumCombat() {
        return nCombatsThisTurn;
    }

    public final int getNumUpkeep() {
        return nUpkeepsThisTurn;
    }

    public final boolean isFirstUpkeep() {
        return is(PhaseType.UPKEEP) && nUpkeepsThisTurn == 0;
    }

    public final boolean isFirstUpkeepThisGame() {
        return is(PhaseType.UPKEEP) && nUpkeepsThisGame == 0;
    }

    public final int getNumMain() {
        return nMainsThisTurn;
    }

    public final boolean beforeFirstPostCombatMainEnd() {
        return nMainsThisTurn <= (is(PhaseType.MAIN2) ? 2 : 1);
    }

    public final boolean skippedDeclareBlockers() {
        return skipDamageSteps;
    }

    public final int getNumEndOfTurn() {
        return nEndOfTurnsThisTurn;
    }

    private final static boolean DEBUG_PHASES = false;

    public void setupFirstTurn(Player goesFirst, Runnable startGameHook) {
        if (phase != null) {
            throw new IllegalStateException("Turns already started, call this only once per game");
        }

        setPlayerTurn(teamLead(goesFirst));
        advanceToNextPhase();
        onPhaseBegin();

        // don't even offer priority, because it's untap of 1st turn now
        givePriorityToPlayer = false;

        if (startGameHook != null) {
            startGameHook.run();
            givePriorityToPlayer = true;
        }
    }

    public void startFirstTurn(Player goesFirst) {
        startFirstTurn(goesFirst, null);
    }
    public void startFirstTurn(Player goesFirst, Runnable startGameHook) {
        setupFirstTurn(goesFirst, startGameHook);
        mainGameLoop();
    }

    public void mainGameLoop() {
        // MAIN GAME LOOP
        while (!game.isGameOver() && game.getAge() != GameStage.RestartedByKarn) {
            mainLoopStep();
        }
    }

    public void mainLoopStep() {
        if (givePriorityToPlayer) {
            if (DEBUG_PHASES) {
                sw.start();
            }

            List<SpellAbility> chosenSa = null;

            int loopCount = 0;
            do {
                if (checkStateBasedEffects()) {
                    // state-based effects check could lead to game over
                    return;
                }
                if (pPlayerPriority.hasLost()) {
                    // CR 800.4a If the player who left the game had priority at the time they left,
                    // priority passes to the next player in turn order who's still in the game.
                    break;
                }
                // CR 117.3 A player receives priority once state-based actions are done, and again after each thing they do
                game.fireEvent(new GameEventPlayerPriority(PlayerView.get(playerTurn), phase, PlayerView.get(getPriorityPlayer())));
                game.stashGameState();

                chosenSa = pPlayerPriority.getController().chooseSpellAbilityToPlay();

                if (chosenSa == null) {
                    break; // that means 'I pass'
                }

                // An opponent (AI or remote human) acted: the player now knows something, so no undo past this point
                if (!game.getUndoManager().isOwner(pPlayerPriority)) {
                    game.getUndoManager().barrier("Opponent acted");
                }

                if (DEBUG_PHASES) {
                    System.out.print("... " + pPlayerPriority + " plays " + chosenSa);
                }

                boolean rollback = false;
                boolean acted = false;
                for (SpellAbility sa : chosenSa) {
                    Card saHost = sa.getHostCard();
                    final Zone originZone = saHost.getZone();
                    final CardZoneTable triggerList = new CardZoneTable(game.getLastStateBattlefield(), game.getLastStateGraveyard());

                    if (pPlayerPriority.getController().playChosenSpellAbility(sa)) {
                        // 117.3c If a player has priority when they cast a spell, activate an ability, [play a land]
                        // that player receives priority afterward.
                        acted = true;
                    } else if (game.EXPERIMENTAL_RESTORE_SNAPSHOT) {
                        rollback = true;
                    }

                    saHost = game.getCardState(saHost);
                    final Zone currentZone = saHost.getZone();

                    // Need to check if Zone did change
                    if (currentZone != null && originZone != null && !currentZone.equals(originZone) && (sa.isSpell() || sa.isLandAbility())) {
                        // currently there can be only one Spell put on the Stack at once, or Land Abilities be played
                        triggerList.put(originZone.getZoneType(), currentZone.getZoneType(), saHost);
                        triggerList.triggerChangesZoneAll(game, sa);
                    }
                }
                if (acted) {
                    // all opponents have to pass before stack is allowed to resolve; a team keeps priority (CR 805.5)
                    setPriority(teamLead(pPlayerPriority));
                    updatePriorityForView();
                }
                // Don't copy last state if we're in the middle of rolling back a spell...
                if (!rollback) {
                    game.copyLastState();
                }
                loopCount++;
            } while (loopCount < 999 || !pPlayerPriority.getController().isAI());

            if (loopCount >= 999 && pPlayerPriority.getController().isAI()) {
                aiLog.warn("AI looped too much with: " + chosenSa);
            }

            if (DEBUG_PHASES) {
                sw.stop();
                System.out.print("... passed in " + sw.getTime()/1000f + " s\n");
                System.out.println("\t\tStack: " + game.getStack());
                sw.reset();
            }
        }
        else if (DEBUG_PHASES) {
            System.out.print(" >> (no priority given to " + getPriorityPlayer() + ")\n");
        }

        Player nextPlayer = game.getNextPlayerAfter(getPriorityPlayer());

        if (game.isGameOver() || nextPlayer == null) {
            // conceded?
            return;
        }

        if (DEBUG_PHASES) {
            System.out.println(TextUtil.concatWithSpace(playerTurn.toString(),TextUtil.addSuffix(phase.toString(),":"), pPlayerPriority.toString(),"is active, previous was", nextPlayer.toString()));
        }
        boolean nobodyPassed = false;
        if (pFirstPriority.hasLost()) {
            // a player who left never receives priority again, so their successor takes their place as first
            pFirstPriority = game.getNextPlayerAfter(pFirstPriority);
            // if the holder left too and nobody between them remains, no player still in the game has passed
            nobodyPassed = pPlayerPriority.hasLost() && pFirstPriority == nextPlayer;
        }
        if (pFirstPriority == nextPlayer && !nobodyPassed) {
            final boolean priorityWasGiven = givePriorityToPlayer;
            if (game.getStack().isEmpty() || !priorityWasGiven) {
                if (playerTurn.hasLost()) {
                    setPriority(game.getNextPlayerAfter(playerTurn));
                } else {
                    setPriority(playerTurn);
                }

                givePriorityToPlayer = true;
                onPhaseEnd(priorityWasGiven);
                advanceToNextPhase();
                onPhaseBegin();
            }
            else if (!game.getStack().hasSimultaneousStackEntries()) {
                game.getStack().resolveStack();
            }
        } else {
            pPlayerPriority = nextPlayer;
        }

        // If ever the karn's ultimate resolved
        if (game.getAge() == GameStage.RestartedByKarn) {
            setPhase(null);
            game.updatePhaseForView();
            return;
        }

        updatePriorityForView();
    }

    private void updatePriorityForView() {
        for (final Player p : game.getPlayers()) {
            p.setHasPriority(getPriorityPlayer() == p);
        }
    }

    private boolean checkStateBasedEffects() {
        final Set<Card> allAffectedCards = new HashSet<>();
        do {
            // CR 704.3 Whenever a player would get priority, the game checks ... for state-based actions,
            game.getAction().checkStateEffects(false, allAffectedCards);
            if (game.isGameOver()) {
                // state-based effects check could lead to game over
                return true;
            }
        } while (game.getStack().addAllTriggeredAbilitiesToStack()); //loop so long as something was added to stack

        if (game.getStack().isEmpty()) {
            game.getStack().clearTriggerRepeats();
        }

        if (!allAffectedCards.isEmpty()) {
            game.fireEvent(new GameEventCardStatsChanged(allAffectedCards));
            // Update flashback views after static abilities have been recalculated,
            // so play-from-zone abilities (e.g. Bolas's Citadel) are reflected
            game.getPlayers().forEach(Player::updateFlashbackForView);
        }
        return false;
    }

    public final boolean devAdvanceToPhase(PhaseType targetPhase) {
        return devAdvanceToPhase(targetPhase, null);
    }

    /**
     * For AI simulation on a copy of the game that is in the declare attackers step: runs the declaration again (the
     * attacking player's controller is asked, attackers tap, attack triggers fire), after the caller has cleared the
     * attackers of the copied combat.
     */
    public final void devDeclareAttackers() {
        declareAttackersTurnBasedAction();
    }

    /**
     * For AI simulation on a copy of the game: plays on from the current phase through the end of this turn into the
     * given phase of the next turn (upkeep, draw step and so on all really happen, so the next player draws their
     * card). Like {@link #devAdvanceToPhase(PhaseType, Runnable)} it does not hand out priority.
     *
     * @return false if the game ended, state based effects ended it, or the turn order is reversed (not simulated)
     */
    public final boolean devAdvanceThroughTurnEnd(PhaseType targetPhase, Runnable resolver) {
        if (playerTurn.isPhasesReversed()) {
            return false;
        }
        final int startTurn = turn;
        int guard = 0;
        while (turn == startTurn || phase.isBefore(targetPhase, false)) {
            if (++guard > 60 || game.isGameOver() || checkStateBasedEffects()) {
                return false;
            }
            if (resolver != null) {
                resolver.run();
            }
            onPhaseEnd();
            // ending a phase (end of turn effects, cleanup) can put triggers on the stack: they must be gone before the next one
            for (int i = 0; resolver != null && i < 3 && !game.getStack().isEmpty() && !game.isGameOver(); i++) {
                resolver.run();
            }
            advanceToNextPhase();
            onPhaseBegin();
        }
        checkStateBasedEffects();
        return !game.isGameOver();
    }
    public final boolean devAdvanceToPhase(PhaseType targetPhase, Runnable resolver) {
        boolean isTopsy = playerTurn.isPhasesReversed();
        while (phase.isBefore(targetPhase, isTopsy)) {
            if (checkStateBasedEffects()) {
                return false;
            }
            if (resolver != null) {
                resolver.run();
                if (game.isGameOver()) {
                    // resolving the stack ended the game, leaving effects on it that nothing will ever resolve
                    return false;
                }
            }
            onPhaseEnd();
            advanceToNextPhase();
            onPhaseBegin();
        }
        checkStateBasedEffects();
        return true;
    }

    // this is a hack for the setup game state mode, do not use outside of devSetupGameState code
    // as it avoids calling any of the phase effects that may be necessary in a less enforced context
    public final void devModeSet(final PhaseType phase0, final Player player0, boolean endCombat, int cturn) {
        if (phase0 != null) {
            setPhase(phase0);
        }
        if (player0 != null) {
            setPlayerTurn(player0);
        }
        turn = cturn;

        game.fireEvent(new GameEventTurnPhase(playerTurn, phase, "dev"));
        if (endCombat) {
            endCombat(); // not-null can be created only when declare attackers phase begins
        }
    }
    public final void devModeSet(final PhaseType phase0, final Player player0) {
        devModeSet(phase0, player0, true, 1);
    }

    public final void devModeSet(final PhaseType phase0, final Player player0, int cturn) {
        devModeSet(phase0, player0, true, cturn);
    }

    public final void devModeSet(final PhaseType phase0, final Player player0, boolean endCombat) {
        devModeSet(phase0, player0, endCombat, 0);
    }

    public final void endCombatPhaseByEffect() {
        endCombat();
        game.getAction().checkStateEffects(true);
        setPhase(PhaseType.COMBAT_END);
        advanceToNextPhase();
    }

    public final void endTurnByEffect() {
        extraPhases.clear();
        setPhase(PhaseType.CLEANUP);
        game.fireEvent(new GameEventTurnPhase(playerTurn, phase, ""));
        onPhaseBegin();
    }

    public int getPlanarDiceSpecialActionThisTurn() {
        return planarDiceSpecialActionThisTurn;
    }
    public void incPlanarDiceSpecialActionThisTurn() {
        planarDiceSpecialActionThisTurn++;
    }

    public String debugPrintState(boolean hasPriority) {
        return String.format("%s's %s [%sP] %s", playerTurn, phase.nameForUi, hasPriority ? "+" : "-", getPriorityPlayer());
    }

    // just to avoid exposing variable to outer classes
    public void onStackResolved() {
        givePriorityToPlayer = true;
    }

    public void endCombat() {
        game.getEndOfCombat().executeUntil();
        game.getEndOfCombat().executeUntilEndOfPhase(playerTurn);
        if (inCombat()) {
            combat.endCombat();
            combat = null;
        }
        game.updateCombatForView();
    }

    public void setCombat(Combat combat) {
        this.combat = combat;
    }

    /**
     * returns the continuous extra turn count
     * @param p
     * @return int
     */
    public int getExtraTurnForPlayer(final Player p) {
        if (this.extraTurns.isEmpty() || this.extraTurns.size() < 2) {
            return 0;
        }

        int count = 0;
        // skip the first element
        for (final ExtraTurn et : extraTurns.subList(1, extraTurns.size())) {
            if (!et.getPlayer().equals(p)) {
                break;
            }
            count += 1;
        }
        return count;
    }

    private void handleMultiplayerEffects() {
        // CR 800.4m When a player leaves the game, any continuous effects with durations that last until that
        // player’s next turn or until a specific point in that turn will last until that turn would have begun
        int oldPlayerIdx = game.getRegisteredPlayers().indexOf(playerPreviousTurn);
        final int playerIdx = game.getRegisteredPlayers().indexOf(playerTurn);
        final int direction = game.getTurnOrder().getShift();
        while (oldPlayerIdx != playerIdx) {
            oldPlayerIdx += direction;
            if (oldPlayerIdx < 0) {
                oldPlayerIdx = game.getRegisteredPlayers().size() - 1;
            } else if (oldPlayerIdx > game.getRegisteredPlayers().size() - 1) {
                oldPlayerIdx = 0;
            }
            Player p = game.getRegisteredPlayers().get(oldPlayerIdx);
            if (p.hasLost()) {
                // CR 702.26n
                Untap.doPhasing(p);

                game.getUntap().executeUntil(p);
                game.getUpkeep().executeUntil(p);
                game.getUpkeep().executeUntilEndOfPhase(p);
                game.getEndOfCombat().executeUntilEndOfPhase(p);
                game.getEndOfTurn().executeUntil(p);
                game.getEndOfTurn().executeUntilEndOfPhase(p);
                game.getCleanup().executeUntil(p);
            }
        }
    }
}
