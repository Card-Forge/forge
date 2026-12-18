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
package forge.game.trigger;

import java.util.*;

import com.google.common.collect.*;

import forge.game.CardTraitBase;
import forge.game.CardTraitPredicates;
import forge.game.Game;
import forge.game.IHasSVars;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.*;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityDisableTriggers;
import forge.game.staticability.StaticAbilityPanharmonicon;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.FileSection;
import io.sentry.Breadcrumb;
import io.sentry.Sentry;

public class TriggerHandler {
    private final Set<TriggerType> suppressedModes = EnumSet.noneOf(TriggerType.class);
    private boolean allSuppressed = false;
    private final Object activeTriggersLock = new Object();
    private final List<Trigger> activeTriggers = new ArrayList<>();

    private final List<Trigger> delayedTriggers = new ArrayList<>();
    private final List<Trigger> thisTurnDelayedTriggers = new ArrayList<>();
    private final ListMultimap<Player, Trigger> playerDefinedDelayedTriggers = ArrayListMultimap.create();
    private final List<TriggerWaiting> waitingTriggers = new ArrayList<>();
    private final Game game;

    public TriggerHandler(final Game gameState) {
        game = gameState;
    }

    public final void registerDelayedTrigger(final Trigger trig) {
        delayedTriggers.add(trig);
    }

    public final void clearDelayedTrigger() {
        delayedTriggers.clear();
    }

    public final void registerThisTurnDelayedTrigger(final Trigger trig) {
        thisTurnDelayedTriggers.add(trig);
        delayedTriggers.add(trig);
    }

    public final void clearThisTurnDelayedTrigger() {
        delayedTriggers.removeAll(thisTurnDelayedTriggers);
        thisTurnDelayedTriggers.clear();
    }

    public final void clearDelayedTrigger(final Card card) {
        final List<Trigger> deltrigs = new ArrayList<>(delayedTriggers);

        for (final Trigger trigger : deltrigs) {
            if (trigger.getHostCard().equals(card)) {
                delayedTriggers.remove(trigger);
            }
        }
    }

    public final void registerPlayerDefinedDelayedTrigger(final Player player, final Trigger trig) {
        playerDefinedDelayedTriggers.put(player, trig);
    }

    public final void clearPlayerDefinedDelayedTrigger() {
        playerDefinedDelayedTriggers.clear();
    }

    public final void handlePlayerDefinedDelTriggers(final Player player) {
        final List<Trigger> playerTriggers = playerDefinedDelayedTriggers.removeAll(player);
        playerTriggers.stream().filter(CardTraitPredicates.hasParam("ThisTurn")).forEach(thisTurnDelayedTriggers::add);
        delayedTriggers.addAll(playerTriggers);
    }

    public final void suppressMode(final TriggerType mode) {
        suppressedModes.add(mode);
    }

    public final void setSuppressAllTriggers(final boolean suppress) {
        allSuppressed = suppress;
    }

    public final void clearSuppression(final TriggerType mode) {
        suppressedModes.remove(mode);
    }
    public boolean isTriggerSuppressed(final TriggerType mode) {
        return allSuppressed || suppressedModes.contains(mode);
    }

    /**
     * Cheap pre-check for callers that would otherwise fire a very large number of events of the same mode
     * (e.g. one "counter added" event per counter): can anything possibly react to this mode right now?
     * It is deliberately conservative: it only looks at registered triggers (active, delayed and player-defined
     * delayed ones) and does not check their conditions, so a "true" can still end up with nothing triggering.
     */
    public boolean hasTriggerOfMode(final TriggerType mode) {
        return hasTriggerOfMode(mode, null);
    }

    /**
     * Like {@link #hasTriggerOfMode(TriggerType)}, but additionally asks every registered trigger of that mode whether
     * its own parameter test could accept these run params (valid card/player/source, counter type and so on).
     * Only the trigger's parameter test is used, never its more expensive or stateful conditions, so this can
     * return true for a trigger that would not end up running, but never false for one that would. Params that
     * change from event to event within one batch (like the running counter amount) must be left out of the map:
     * tests that depend on a missing value are skipped by the triggers themselves.
     */
    public boolean hasTriggerOfMode(final TriggerType mode, final Map<AbilityKey, Object> probeParams) {
        if (isTriggerSuppressed(mode)) {
            return false;
        }
        return anyMayMatch(activeTriggers, mode, probeParams)
                || anyMayMatch(delayedTriggers, mode, probeParams)
                || anyMayMatch(playerDefinedDelayedTriggers.values(), mode, probeParams);
    }

    /**
     * Runs the CounterAdded trigger once for each counter put on, but only for the running counter amounts
     * (oldValue + 1 ... oldValue + added) that some trigger could accept for these params, so a trigger such as
     * "CounterAmount$ EQ12" gets its one event without going through every amount, and no trigger at all costs nothing.
     * Broad ranges (an unrestricted listener, NE, GE ...) are limited to {@link #COUNTER_ADDED_EVENT_BUDGET} events
     * per addition; CounterAddedOnce still reports the whole addition.
     */
    public void runCounterAddedPerCounter(final Map<AbilityKey, Object> runParams, final int oldValue, final int added) {
        if (added <= 0 || isTriggerSuppressed(TriggerType.CounterAdded)) {
            return;
        }
        final Map<AbilityKey, Object> probe = AbilityKey.newMap(runParams);
        probe.remove(AbilityKey.CounterAmount);
        final long lo = (long) oldValue + 1, hi = (long) oldValue + added;
        final List<long[]> ranges = new ArrayList<>();
        collectCounterRanges(activeTriggers, probe, lo, hi, ranges);
        collectCounterRanges(delayedTriggers, probe, lo, hi, ranges);
        collectCounterRanges(playerDefinedDelayedTriggers.values(), probe, lo, hi, ranges);
        if (ranges.isEmpty()) {
            return;
        }
        for (final long amount : counterAmountsToDispatch(ranges)) {
            runParams.put(AbilityKey.CounterAmount, (int) amount);
            runTrigger(TriggerType.CounterAdded, AbilityKey.newMap(runParams), false);
        }
    }

    /** Most individual CounterAdded events dispatched for the broad (not exact) amount ranges of one addition. */
    public static final int COUNTER_ADDED_EVENT_BUDGET = 256;

    /**
     * Picks the counter amounts to dispatch: every exact milestone (a range of one amount, as from "CounterAmount$ EQ12")
     * is always kept, however large the amount, while the broad ranges (unrestricted, NE, GE, LE ...) share a fixed
     * budget. Their first and last amounts are always kept and the rest of a range's share is spread evenly over it,
     * so the result is deterministic and the same on every platform.
     */
    public static SortedSet<Long> counterAmountsToDispatch(final List<long[]> ranges) {
        final SortedSet<Long> result = new TreeSet<>();
        final List<long[]> broad = new ArrayList<>();
        for (final long[] r : ranges) {
            if (r[0] == r[1]) {
                result.add(r[0]);
            } else {
                broad.add(r);
            }
        }
        // merge the broad ranges so overlapping triggers don't split the budget twice
        broad.sort((x, y) -> Long.compare(x[0], y[0]));
        final List<long[]> merged = new ArrayList<>();
        for (final long[] r : broad) {
            final long[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && r[0] <= last[1] + 1) {
                last[1] = Math.max(last[1], r[1]);
            } else {
                merged.add(new long[] { r[0], r[1] });
            }
        }
        long total = 0;
        for (final long[] r : merged) {
            total += r[1] - r[0] + 1;
        }
        for (final long[] r : merged) {
            final long length = r[1] - r[0] + 1;
            if (total <= COUNTER_ADDED_EVENT_BUDGET) {
                for (long x = r[0]; x <= r[1]; x++) {
                    result.add(x);
                }
                continue;
            }
            final long share = Math.max(2, (long) ((double) COUNTER_ADDED_EVENT_BUDGET * length / total));
            if (share >= length) {
                for (long x = r[0]; x <= r[1]; x++) {
                    result.add(x);
                }
            } else {
                for (long i = 0; i < share; i++) { // i = 0 is the first amount, i = share - 1 the last
                    result.add(r[0] + (length - 1) * i / (share - 1));
                }
            }
        }
        return result;
    }

    private static void collectCounterRanges(final Iterable<Trigger> triggers, final Map<AbilityKey, Object> probe,
            final long lo, final long hi, final List<long[]> ranges) {
        for (final Trigger t : triggers) {
            if (t.getMode() != TriggerType.CounterAdded || !t.performTest(probe)) {
                continue;
            }
            final long[] r = t instanceof TriggerCounterAdded ? ((TriggerCounterAdded) t).possibleCounterAmounts(lo, hi) : new long[] { lo, hi };
            if (r != null) {
                ranges.add(r);
            }
        }
    }

    private static boolean anyMayMatch(final Iterable<Trigger> triggers, final TriggerType mode,
            final Map<AbilityKey, Object> probeParams) {
        for (final Trigger t : triggers) {
            if (t.getMode() == mode && (probeParams == null || t.performTest(probeParams))) {
                return true;
            }
        }
        return false;
    }

    public static Trigger parseTrigger(final String trigParse, final Card host, final boolean intrinsic) {
        return parseTrigger(trigParse, host, intrinsic, host.getCurrentState());
    }

    public static Trigger parseTrigger(final String trigParse, final Card host, final boolean intrinsic, final IHasSVars sVarHolder) {
        try {
            final Map<String, String> mapParams = TriggerHandler.parseParams(trigParse);
            return TriggerHandler.parseTrigger(mapParams, host, intrinsic, sVarHolder);
        } catch (Exception e) {
            String msg = "TriggerHandler:parseTrigger failed to parse";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", host.getName());
            bread.setData("Trigger", trigParse);
            Sentry.addBreadcrumb(bread);

            //rethrow
            throw new RuntimeException("Error in Trigger for Card: " + host.getName(), e);
        }
    }

    public static Trigger parseTrigger(final Map<String, String> mapParams, final Card host, final boolean intrinsic, final IHasSVars sVarHolder) {
        Trigger result;

        try {
            final TriggerType type = TriggerType.smartValueOf(mapParams.get("Mode"));
            result = type.createTrigger(mapParams, host, intrinsic);
            if (sVarHolder != null) {
                result.ensureAbility(sVarHolder);

                if (sVarHolder instanceof CardState) {
                    result.setCardState((CardState)sVarHolder);
                } else if (sVarHolder instanceof CardTraitBase) {
                    result.setCardState(((CardTraitBase)sVarHolder).getCardState());
                }
            }
        } catch (Exception e) {
            String msg = "TriggerHandler:parseTrigger failed to parse";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", host.getName());
            bread.setData("Params", mapParams.toString());
            Sentry.addBreadcrumb(bread);

            //rethrow
            throw new RuntimeException("Error in Trigger for Card: " + host.getName(), e);
        }

        return result;
    }

    private static Map<String, String> parseParams(final String trigParse) {
        if (trigParse.length() == 0) {
            throw new RuntimeException("TriggerFactory : registerTrigger -- trigParse too short");
        }

        return FileSection.parseToMap(trigParse, FileSection.DOLLAR_SIGN_KV_SEPARATOR);
    }

    public void collectTriggerForWaiting() {
        collectTriggerForWaiting(false);
    }
    public void collectTriggerForWaiting(final boolean exceptEntering) {
        for (final TriggerWaiting wt : waitingTriggers) {
            if (wt.getTriggers() != null)
                continue;

            // CR 603.6a what sees a permanent enter is decided once everything entering with it has
            if (exceptEntering && wt.getMode() == TriggerType.ChangesZone
                    && ZoneType.Battlefield.name().equals(wt.getParams().get(AbilityKey.Destination))) {
                continue;
            }

            // TODO we don't seem to handle Static ones from this,
            // so they shouldn't be checked for performance in the first place
            wt.setTriggers(getActiveTrigger(wt));

            // what they see and how often they trigger has to be determined now as well, not only when they are put on the stack
            for (final Trigger t : wt.getTriggers()) {
                wt.getTriggeringObjects(t);
                if (!t.isStatic()) {
                    wt.setAdditionalTriggers(t, StaticAbilityPanharmonicon.countPanharmonicon(game, t, wt.getParams()));
                }
            }
        }
    }

    public final void resetActiveTriggers() {
        resetActiveTriggers(true, null);
    }
    public final void resetActiveTriggers(boolean collect, CardCollectionView lastStateBattlefield) {
        if (collect) {
            collectTriggerForWaiting();
        }
        synchronized (activeTriggersLock) {
            activeTriggers.clear();
            game.forEachCardInGame(c -> {
                for (final Trigger t : c.getTriggers()) {
                    if (c.isInPlay() && lastStateBattlefield != null && !lastStateBattlefield.contains(c) && t.looksBackInTime()) {
                        continue;
                    }
                    if (isTriggerActive(t)) {
                        activeTriggers.add(t);
                    }
                }
                return true;
            });
        }
    }

    public final void clearActiveTriggers(final Card c, Zone zoneFrom) {
        synchronized (activeTriggersLock) {
            final List<Trigger> toBeRemoved = Lists.newArrayList();

            for (Trigger t : activeTriggers) {
                // Clear if no ZoneFrom, or not coming from the TriggerZone
                if (c.getId() == t.getHostCard().getId() && (!c.getTriggers().contains(t) || !t.zonesCheck(zoneFrom))) {
                    toBeRemoved.add(t);
                }
            }

            activeTriggers.removeAll(toBeRemoved);
        }
    }

    public final void registerActiveTrigger(final Card c, final boolean onlyExtrinsic) {
        for (final Trigger t : c.getTriggers()) {
            if (!onlyExtrinsic || c.isCloned() || !t.isIntrinsic() || TriggerType.Always.equals(t.getMode())) {
                registerOneTrigger(t);
            }
        }
    }

    public final void registerActiveLTBTrigger(final Card c) {
        for (final Trigger t : c.getTriggers()) {
            if (t.looksBackInTime()) {
                registerOneTrigger(t);
            }
        }
    }

    public final boolean registerOneTrigger(final Trigger t) {
        synchronized (activeTriggersLock) {
            if (isTriggerActive(t)) {
                activeTriggers.add(t);
                return true;
            }
            return false;
        }
    }

    public final void runTrigger(final TriggerType mode, final Map<AbilityKey, Object> runParams, boolean holdTrigger) {
        if (isTriggerSuppressed(mode)) {
            return;
        }

        // too many waiting triggers might cause OutOfMemory exception
        // such high amount usually happens from looping on one type:
        // e.g. Heroes' Bane counters ability
        // we can just run further triggers directly, side effects are highly unlikely
        // (could also make this depend on Runtime.getRuntime().freeMemory()
        // - but probably overkill)
        boolean canWait = waitingTriggers.size() < 9999;
        if (mode == TriggerType.Always) {
            runStateTrigger(runParams);
        } else if (canWait && (game.getStack().isFrozen() || holdTrigger) && mode != TriggerType.TapsForMana && mode != TriggerType.ManaAdded) {
            waitingTriggers.add(new TriggerWaiting(mode, runParams));
        } else {
            runWaitingTrigger(new TriggerWaiting(mode, runParams));
        }
    }

    private void runStateTrigger(final Map<AbilityKey, Object> runParams) {
        final TriggerWaiting wt = new TriggerWaiting(TriggerType.Always, runParams);
        for (final Trigger t : getActiveTriggersSnapshot()) {
            if (canRunTrigger(t, wt)) {
                runSingleTrigger(t, wt, null);
            }
        }
    }

    public final boolean runWaitingTriggers() {
        if (waitingTriggers.isEmpty()) {
            return false;
        }
        final List<TriggerWaiting> waiting = new ArrayList<>(waitingTriggers);
        waitingTriggers.clear();

        boolean haveWaiting = false;
        for (final TriggerWaiting wt : waiting) {
            haveWaiting |= runWaitingTrigger(wt);
        }

        return haveWaiting;
    }

    private boolean runWaitingTrigger(final TriggerWaiting wt) {
        final Player playerAP = game.getPhaseHandler().getPlayerTurn();
        if (playerAP == null) {
            // This should only happen outside of games, so it's safe to abort.
            return false;
        }

        final Map<AbilityKey, Object> runParams = wt.getParams();
        // Copy triggers here, so things can be modified just in case
        final List<Trigger> delayedTriggersWorkingCopy = new ArrayList<>(delayedTriggers);
        boolean checkStatics = false;

        // Static ones should happen first
        for (final Trigger t : getActiveTriggersSnapshot()) {
            if (t.isStatic() && canRunTrigger(t, wt)) {
                int trigAmt = 1 + StaticAbilityPanharmonicon.handlePanharmonicon(game, t, runParams);
                for (int i = 0; i < trigAmt; ++i) {
                    runSingleTrigger(t, wt, null);
                }
                checkStatics = true;
            }
        }

        if (runParams.containsKey(AbilityKey.Destination)) {
            // Check static abilities when a card enters the battlefield
            if (runParams.get(AbilityKey.Destination) instanceof String) {
                final String type = (String) runParams.get(AbilityKey.Destination);
                checkStatics |= type.equals("Battlefield");
            } else {
                final ZoneType zone = (ZoneType) runParams.get(AbilityKey.Destination);
                if (zone != null) {
                    checkStatics |= zone.equals(ZoneType.Battlefield);
                }
            }
        }

        final boolean wasCollected = wt.getTriggers() != null;
        final Iterable<Trigger> triggers = wasCollected ? wt.getTriggers() : getActiveTriggersSnapshot();

        // the trigger will be ordered later in MagicStack
        for (final Trigger t : triggers) {
            if (!t.isStatic() && (wasCollected || canRunTrigger(t, wt))) {
                // collected ones already know how often they trigger, it can't change until they are put on the stack
                int additional = wasCollected ? wt.getAdditionalTriggers(t) : StaticAbilityPanharmonicon.countPanharmonicon(game, t, runParams);
                int trigAmt = t.limitByActivations(1 + additional);
                for (int i = 0; i < trigAmt; ++i) {
                    runSingleTrigger(t, wt, wt.getController(t));
                }
                checkStatics = true;
            }
        }

        for (final Trigger deltrig : delayedTriggersWorkingCopy) {
            if (isTriggerActive(deltrig) && canRunTrigger(deltrig, wt)) {
                delayedTriggers.remove(deltrig);
                runSingleTrigger(deltrig, wt, null);
            }
        }

        return checkStatics;
    }

    public int getWaitingTriggerCount() {
        return waitingTriggers.size();
    }

    /** Clears the triggers that started waiting after {@code mark} (from {@link #getWaitingTriggerCount()}). */
    public void clearWaitingTriggersFrom(final int mark) {
        if (mark >= 0 && mark < waitingTriggers.size()) {
            waitingTriggers.subList(mark, waitingTriggers.size()).clear();
        }
    }

    public void clearWaitingTriggers() {
        waitingTriggers.clear();
    }

    private boolean isTriggerActive(final Trigger regtrig) {
        if (!regtrig.phasesCheck(game)) {
            return false; // It's not the right phase to go off.
        }

        if (regtrig.isSuppressed()) {
            return false; // Trigger removed by effect
        }

        if (TriggerType.Always.equals(regtrig.getMode()) && game.getStack().hasStateTrigger(regtrig.getId())) {
            return false; // State triggers that are already on the stack
            // don't trigger again.
        }

        // do not check delayed
        if (regtrig.getSpawningAbility() == null && !regtrig.zonesCheck(game.getZoneOf(regtrig.getHostCard()))) {
            return false; // Host card isn't where it needs to be.
        }

        synchronized (activeTriggersLock) {
            for (Trigger t : activeTriggers) {
                // If an ID that matches this ID is already active, don't add it
                if (regtrig.getId() == t.getId()) {
                    return false;
                }
            }
        }

        return true;
    }

    private boolean canRunTrigger(final Trigger regtrig, final TriggerWaiting wt) {
        if (regtrig.getMode() != wt.getMode()) {
            return false; // Not the right mode.
        }
        final Map<AbilityKey, Object> runParams = wt.getParams();

        if (regtrig.isSuppressed()) {
            return false; // Trigger removed by effect
        }

        /* this trigger can only be activated once per turn, verify it hasn't already run */
        if (regtrig.limitByActivations(1) == 0) {
            return false;
        }

        if (!regtrig.checkWith(wt, () -> regtrig.requirementsCheck(game)
                && regtrig.meetsRequirementsOnTriggeredObjects(game, runParams) && regtrig.performTest(runParams))) {
            return false;
        }

        if (TriggerType.Always.equals(regtrig.getMode()) && game.getStack().hasStateTrigger(regtrig.getId())) {
            return false; // State triggers that are already on the stack
            // don't trigger again.
        }

        // check if any static abilities are disabling the trigger (Torpor Orb and the like)
        if (!regtrig.isStatic() && StaticAbilityDisableTriggers.disabled(game, regtrig, runParams)) {
            return false;
        }

        return true;
    }

    private void runSingleTrigger(final Trigger regtrig, final TriggerWaiting wt, Player controller) {
        if (controller == null) {
            controller = regtrig.getHostCard().getController();
        }
        final Map<AbilityKey, Object> runParams = wt.getParams();
        // If the runParams contains MergedCards, it is called from GameAction.changeZone()
        if (runParams.get(AbilityKey.MergedCards) != null) {
            // Check if the trigger cares the origin is from battlefield
            Card original = (Card) runParams.get(AbilityKey.Card);
            CardCollection mergedCards = (CardCollection) runParams.get(AbilityKey.MergedCards);
            mergedCards.set(mergedCards.indexOf(original), original);
            Map<AbilityKey, Object> newParams = AbilityKey.newMap(runParams);
            if ("Battlefield".equals(regtrig.getParam("Origin"))) {
                // If yes, only trigger once
                newParams.put(AbilityKey.Card, mergedCards);
                runSingleTriggerInternal(regtrig, newParams, regtrig.buildTriggeringObjects(newParams), controller);
            } else {
                // Else, trigger for each merged components
                for (final Card c : mergedCards) {
                    newParams.put(AbilityKey.Card, c);
                    runSingleTriggerInternal(regtrig, newParams, regtrig.buildTriggeringObjects(newParams), controller);
                }
            }
        } else {
            runSingleTriggerInternal(regtrig, runParams, wt.getTriggeringObjects(regtrig), controller);
        }
    }

    // Checks if the conditions are right for a single trigger to go off, and
    // runs it if so.
    // Return true if the trigger went off, false otherwise.
    private void runSingleTriggerInternal(final Trigger regtrig, final Map<AbilityKey, Object> runParams, final Map<AbilityKey, Object> triggeringObjects, Player controller) {
        // All tests passed, execute ability.

        adjustUndoStack(regtrig, runParams);

        Card host = regtrig.getHostCard();
        SpellAbility sa = regtrig.getOverridingAbility();
        if (sa == null) {
            if (!regtrig.hasParam("Execute")) {
                sa = new SpellAbility.EmptySa(host);
            } else {
                String name = regtrig.getParam("Execute");
                if (!host.getCurrentState().hasSVar(name)) {
                    System.err.println("Warning: tried to run a trigger for card " + host + " referencing a SVar " + name + " not present on the current state " + host.getCurrentState() + ". Aborting trigger execution to prevent a crash.");
                    return;
                }

                sa = AbilityFactory.getAbility(host, name);
                // need to set as Overriding Ability so it can be copied better
                regtrig.setOverridingAbility(sa);
            }
            sa.setActivatingPlayer(controller);

            if (regtrig.isIntrinsic()) {
                sa.setIntrinsic(true);
                sa.changeText();
            }
        } else {
            if (regtrig.getSpawningAbility() != null) {
                controller = regtrig.getSpawningAbility().getActivatingPlayer();
            }
            // need to copy the SA because of TriggeringObjects
            sa = sa.copy(host, controller, false, true);
        }

        sa.setTrigger(regtrig);
        sa.setTriggeringObjects(triggeringObjects);

        if (regtrig.hasParam("TriggerController")) {
            Player p = AbilityUtils.getDefinedPlayers(host, regtrig.getParam("TriggerController"), sa).get(0);
            sa.setActivatingPlayer(p);
        }

        if (!sa.getActivatingPlayer().isInGame()) {
            return;
        }

        sa.setStackDescription(sa.toString());

        Player decider = null;
        boolean isMandatory = false;
        if (regtrig.hasParam("OptionalDecider")) {
            sa.setOptionalTrigger(true);
            decider = AbilityUtils.getDefinedPlayers(host, regtrig.getParam("OptionalDecider"), sa).get(0);
        }
        else if (sa instanceof AbilitySub || !sa.hasParam("Cost") || (sa.getPayCosts() != null && sa.getPayCosts().isMandatory()) || sa.getParam("Cost").equals("0")) {
            isMandatory = true;
        } else { // triggers with a cost can't be mandatory
            sa.setOptionalTrigger(true);
            decider = sa.getActivatingPlayer();
        }

        final WrappedAbility wrapperAbility = new WrappedAbility(regtrig, sa, decider);
        //wrapperAbility.setDescription(wrapperAbility.getStackDescription());
        //wrapperAbility.setDescription(wrapperAbility.toUnsuppressedString());

        if (regtrig.isStatic()) {
            if (wrapperAbility.getActivatingPlayer().getController().playTrigger(host, wrapperAbility, isMandatory)) {
                final Map<AbilityKey, Object> staticParams = AbilityKey.mapFromCard(host);
                staticParams.put(AbilityKey.SpellAbility, sa);
                game.getTriggerHandler().runTrigger(TriggerType.AbilityResolves, staticParams, false);
            }
        } else {
            game.getStack().addSimultaneousStackEntry(wrapperAbility);
            game.getTriggerHandler().runTrigger(TriggerType.AbilityTriggered, TriggerAbilityTriggered.getRunParams(regtrig, wrapperAbility, runParams), false);
        }

        regtrig.triggerRun();

        boolean removeBoon = host.isBoon();
        if (regtrig.hasParam("BoonAmount")) {
            int x = AbilityUtils.calculateAmount(host, regtrig.getParam("BoonAmount"), wrapperAbility);
            int y = host.getAbilityActivatedThisGame(regtrig.getOverridingAbility());
            if (y < x) removeBoon = false;
        }
        if (regtrig.hasParam("OneOff") && host.isImmutable() || removeBoon) {
            host.getController().getZone(ZoneType.Command).remove(host);
        }
    }

    private void adjustUndoStack(Trigger regtrig, Map<AbilityKey, Object> runParams) {
        if (regtrig.getMode() == TriggerType.TapsForMana || regtrig.getMode() == TriggerType.ManaAdded) {
            final SpellAbility abMana = (SpellAbility) runParams.get(AbilityKey.AbilityMana);
            if (null != abMana && null != abMana.getManaPart()) {
                abMana.setUndoable(false);
            }
        }
        else if (regtrig.getMode() == TriggerType.AbilityCast || regtrig instanceof TriggerAbilityResolves) {
            final SpellAbility abMana = (SpellAbility) runParams.get(AbilityKey.SpellAbility);
            if (null != abMana && null != abMana.getManaPart()) {
                abMana.setUndoable(false);
            }
        }
        else if (regtrig.getMode() == TriggerType.Taps || regtrig.getMode() == TriggerType.Untaps) {
            final Card c = (Card) runParams.get(AbilityKey.Card);
            for (SpellAbility sa : game.getStack().filterUndoStackByHost(c)) {
                sa.setUndoable(false);
            }
        }  
        else if (regtrig.getMode() == TriggerType.TapAll) {
            final Iterable<Card> cards = (Iterable<Card>) runParams.get(AbilityKey.Cards);
            for (Card c : cards) {
                for (SpellAbility sa : game.getStack().filterUndoStackByHost(c)) {
                    sa.setUndoable(false);
                }
            }
        }
        else if (regtrig.getMode() == TriggerType.UntapAll) {
            final Map<Player, CardCollection> map = (Map<Player, CardCollection>) runParams.get(AbilityKey.Map);
            for (Card c : Iterables.concat(map.values())) {
                for (SpellAbility sa : game.getStack().filterUndoStackByHost(c)) {
                    sa.setUndoable(false);
                }
            }
        } 
    }

    public List<Trigger> getActiveTrigger(final TriggerType mode, final Map<AbilityKey, Object> runParams) {
        return getActiveTrigger(new TriggerWaiting(mode, runParams));
    }

    private List<Trigger> getActiveTriggersSnapshot() {
        synchronized (activeTriggersLock) {
            return new ArrayList<>(activeTriggers);
        }
    }

    private List<Trigger> getActiveTrigger(final TriggerWaiting wt) {
        List<Trigger> trigger = Lists.newArrayList();
        for (final Trigger t : getActiveTriggersSnapshot()) {
            if (canRunTrigger(t, wt)) {
                trigger.add(t);
            }
        }
        return trigger;
    }

    public void onPlayerLost(Player p) {
        // CR 800.4d trigger controller lost game
        delayedTriggers.removeIf(t -> p.equals(t.getSpawningAbility().getActivatingPlayer()));
        // run all ChangesZone
        runWaitingTriggers();
    }
}
