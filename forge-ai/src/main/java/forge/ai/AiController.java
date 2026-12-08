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
package forge.ai;

import com.google.common.collect.Lists;
import com.google.common.collect.Sets;

import forge.ai.AiCardMemory.MemorySet;
import forge.ai.ability.ChangeZoneAi;
import forge.ai.ability.CountersRemoveAi;
import forge.ai.ability.LearnAi;
import forge.ai.simulation.*;
import forge.card.CardStateName;
import forge.card.CardType;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCost;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.*;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.SpellApiBased;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.*;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerCollection;
import forge.game.replacement.ReplaceMoved;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.*;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityBlockRestrict;
import forge.game.staticability.StaticAbilityCantAttackBlock;
import forge.game.staticability.StaticAbilityDisableTriggers;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityMustTarget;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.util.*;

import io.sentry.Breadcrumb;
import io.sentry.Sentry;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static forge.ai.ComputerUtilMana.getAvailableManaEstimate;
import static java.lang.Math.max;

/**
 * <p>
 * AiController class.
 * </p>
 *
 * @author Forge
 * @version $Id$
 */
public class AiController {
    private final Player player;
    private final Game game;
    private final AiCardMemory memory;
    private Combat predictedCombat;
    private Combat predictedCombatNextTurn;
    private AIOption simMode;
    private SpellAbilityPicker simPicker;
    private int lastAttackAggression;
    private List<SpellAbility> skipped;
    // flat Monte Carlo bookkeeping: time spent on rollouts during one turn, to keep slow devices responsive
    private int flatMcTurn = -1;
    private int simultaneousValakutDamageTriggers;
    private long flatMcTurnSpentNanos;
    private FlatMonteCarloPicker.Result lastFlatMcResult;
    /** Circuit breaker: Monte Carlo switches itself off for this player after repeated errors or hopeless slowness. */
    private int flatMcErrors;
    private int flatMcSlowStreak;
    /** Errors switch Monte Carlo off for the rest of the game (a bug will not go away); slowness only pauses it. */
    private boolean flatMcTripped;
    /** Slowness: Monte Carlo sits out a few turns, then comes back with a smaller search (see {@link #flatMonteCarloConfig}). */
    private int flatMcSlowTrips;
    private int flatMcPausedUntilTurn = -1;
    private int flatMcGoodStreak;
    private static final int FLAT_MC_PAUSE_TURNS = 3;
    /** The search shrinks and the pause grows for this many slow spells in a row; further ones change nothing. */
    private static final int FLAT_MC_MAX_SLOW_TRIPS = 3;
    /** Good decisions in a row that give back one step of the search a slow spell took away. */
    private static final int FLAT_MC_RECOVER_DECISIONS = 25;
    /** Above this many possible blocks, safeAgainstEveryBlock gives up rather than checking each one. */
    private static final int MAX_BLOCKS_CHECKED = 100;
    /** Above this many tries at meeting the other attackers' blocking requirements, a block counts as allowed. */
    private static final int MAX_STAND_IN_TRIES = 200;
    /** Per player switch for comparisons and tests: null follows the game-wide setting. */
    private Boolean flatMcOverride;
    private Boolean flatMcMaxOverride;

    /**
     * Casts and activations that could not be put on the stack this turn (illegal targets), by card and ability, to
     * the turn number. It lives here and not in the game on purpose: a rollback restores the game and would forget it.
     */
    private final Map<String, Integer> failedCasts = new HashMap<>();

    public static String castKey(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return (host == null ? "?" : String.valueOf(host.getId())) + "|" + sa.getDescription();
    }

    /** Remember that this cast failed: it is not tried again this turn. */
    public void noteFailedCast(final String key) {
        failedCasts.put(key, game.getPhaseHandler().getTurn());
    }

    public boolean hasFailedToCast(final SpellAbility sa) {
        if (failedCasts.isEmpty()) {
            return false;
        }
        final Integer turn = failedCasts.get(castKey(sa));
        if (turn == null) {
            return false;
        }
        if (turn != game.getPhaseHandler().getTurn()) {
            failedCasts.remove(castKey(sa));
            return false;
        }
        return true;
    }

    public AiController(final Player computerPlayer, final Game game0) {
        player = computerPlayer;
        game = game0;
        memory = new AiCardMemory();
        simPicker = new SpellAbilityPicker(player);
    }

    public boolean usesHybridSimulation() {
        return simMode == AIOption.USE_HYBRID_SIMULATION;
    }
    /** Whether any simulation search (full or hybrid) takes the decisions of this AI. */
    public boolean usesSimulation() {
        return simMode != null;
    }
    public boolean usesFullSimulation() {
        return simMode == AIOption.USE_FULL_SIMULATION;
    }
    public void setUseSimulation(AIOption mode) {
        simMode = mode;
    }

    public int getAttackAggression() {
        return lastAttackAggression;
    }

    public int getSimultaneousValakutDamageTriggers() {
        return simultaneousValakutDamageTriggers;
    }

    void setSimultaneousValakutDamageTriggers(final int count) {
        simultaneousValakutDamageTriggers = Math.max(0, count);
    }

    public SpellAbilityPicker getSimulationPicker() {
        return simPicker;
    }

    public Game getGame() {
        return game;
    }

    public Player getPlayer() {
        return player;
    }

    public AiCardMemory getCardMemory() {
        return memory;
    }

    private StormSolver stormSolver;

    /** Whether Flat Monte Carlo is switched on for this player. */
    public boolean flatMonteCarloActive() {
        return (flatMcOverride != null ? flatMcOverride : game.getAIFlatMonteCarlo()) && !flatMcOff()
                && simMode == null && getBoolProperty(AiProps.FLAT_MC_ENABLED);
    }

    public Combat getPredictedCombat() {
        if (predictedCombat == null) {
            AiAttackController aiAtk = new AiAttackController(player);
            predictedCombat = new Combat(player);
            boolean predicted = false;
            try {
                aiAtk.declareAttackers(predictedCombat);
                predicted = true;
            } finally {
                if (!predicted) {
                    predictedCombat = null; // cut short (AITimeoutTracker.Expired): do not serve a partial combat to trigger decisions
                }
            }
            // ignoring attack costs for performance
        }
        return predictedCombat;
    }

    public Combat getPredictedCombatNextTurn() {
        if (predictedCombatNextTurn == null) {
            AiAttackController aiAtk = new AiAttackController(player, true);
            predictedCombatNextTurn = new Combat(player);
            boolean predicted = false;
            try {
                aiAtk.declareAttackers(predictedCombatNextTurn);
                predicted = true;
            } finally {
                if (!predicted) {
                    predictedCombatNextTurn = null; // cut short: do not keep a partial combat
                }
            }
        }
        return predictedCombatNextTurn;
    }

    private List<SpellAbility> getPossibleETBCounters() {
        CardCollection all = new CardCollection(player.getCardsIn(ZoneType.Hand));
        CardCollectionView ccvPlayerLibrary = player.getCardsIn(ZoneType.Library);

        all.addAll(player.getCardsIn(ZoneType.Exile));
        all.addAll(player.getCardsIn(ZoneType.Graveyard));
        if (!ccvPlayerLibrary.isEmpty()) {
            all.add(ccvPlayerLibrary.get(0));
        }

        all.addAll(player.getOpponents().getCardsIn(ZoneType.Exile));

        final List<SpellAbility> spellAbilities = Lists.newArrayList();
        for (final Card c : all) {
            for (final SpellAbility sa : c.getNonManaAbilities()) {
                if (sa instanceof SpellPermanent) {
                    sa.setActivatingPlayer(player);
                    if (checkETBEffects(c, sa, ApiType.Counter)) {
                        spellAbilities.add(sa);
                    }
                }
            }
        }
        return spellAbilities;
    }

    // look for cards on the battlefield that should prevent the AI from using that spellability
    private boolean checkCurseEffects(final SpellAbility sa) {
        CardCollectionView ccvGameBattlefield = CardLists.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.hasSVar("AICurseEffect"));
        for (final Card c : ccvGameBattlefield) {
            final String curse = c.getSVar("AICurseEffect");
            final Card host = sa.getHostCard();
            if ("NonActive".equals(curse) && !game.getPhaseHandler().isPlayerTurn(player)) {
                return true;
            } else if ("DestroyCreature".equals(curse) && sa.isSpell() && host.isCreature()
                    && !host.hasKeyword(Keyword.INDESTRUCTIBLE)) {
                return true;
            } else if ("CounterEnchantment".equals(curse) && sa.isSpell() && host.isEnchantment() && sa.isCounterableBy(null)) {
                return true;
            } else if ("ChaliceOfTheVoid".equals(curse) && sa.isSpell() && sa.isCounterableBy(null)
                    && host.getCMC() == c.getCounters(CounterEnumType.CHARGE)) {
                return true;
            } else if ("BazaarOfWonders".equals(curse) && sa.isSpell() && sa.isCounterableBy(null)) {
                String hostName = host.getName();
                for (Card card : ccvGameBattlefield) {
                    if (!card.isToken() && card.sharesNameWith(host)) {
                        return true;
                    }
                }
                if (game.getCardsIn(ZoneType.Graveyard).anyMatch(CardPredicates.nameEquals(hostName))) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean checkETBEffects(final Card card, final SpellAbility sa, final ApiType api) {
        boolean reset = false;
        if (card.getCastSA() == null) {
            // for xPaid stuff
            card.setCastSA(sa);
            reset = true;
        }
        try {
            return checkETBEffectsPreparedCard(card, sa, api);
        } finally {
            // also when AITimeoutTracker.Expired is thrown from a nested check(): a real card must never keep a hypothetical castSA
            if (reset) {
                card.setCastSA(null);
            }
        }
    }

    private boolean checkETBEffectsPreparedCard(final Card card, final SpellAbility sa, final ApiType api) {
        final Player activator = sa.getActivatingPlayer();

        // Replacement effects
        for (final ReplacementEffect re : card.getReplacementEffects()) {
            // These Replacements all care for ETB effects
            if (!(re instanceof ReplaceMoved)) {
                continue;
            }

            if (!ZoneType.Battlefield.toString().equals(re.getParam("Destination"))) {
                continue;
            }

            if (re.hasParam("ValidCard")) {
                String validCard = re.getParam("ValidCard");
                if (!validCard.contains("Self")) {
                    continue;
                }
                if (validCard.contains("!kicked")) {
                    if (sa.isKicked()) {
                        continue;
                    }
                } else if (validCard.contains("kicked")) {
                    if (validCard.contains("kicked ")) { // want a specific kicker
                        String s = validCard.split("kicked ")[1];
                        if ("1".equals(s) && !sa.isOptionalCostPaid(OptionalCost.Kicker1)) continue;
                        if ("2".equals(s) && !sa.isOptionalCostPaid(OptionalCost.Kicker2)) continue;
                    } else if (!sa.isKicked()) { // otherwise just any must be present
                        continue;
                    }
                }
            }

            if (!re.requirementsCheck(game)) {
                continue;
            }
            SpellAbility exSA = re.getOverridingAbility();

            if (exSA != null) {
                exSA = exSA.copy(activator);

                // These checks only work if the Executing SpellAbility is an Ability_Sub.
                if (exSA instanceof AbilitySub && !doTrigger(exSA, false)) {
                    return false;
                }
            }
        }

        boolean rightapi = api == null;

        // Trigger play improvements
        for (final Trigger tr : card.getTriggers()) {
            // These triggers all care for ETB effects

            if (tr.getMode() != TriggerType.ChangesZone) {
                continue;
            }

            // can't fetch partner isn't problematic
            if (tr.isKeyword(Keyword.PARTNER_WITH)) {
                continue;
            }

            if (!ZoneType.Battlefield.toString().equals(tr.getParam("Destination"))) {
                continue;
            }

            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(tr.getHostCard());
            runParams.put(AbilityKey.Destination, ZoneType.Battlefield.name());
            if (StaticAbilityDisableTriggers.disabled(game, tr, runParams)) {
                return api == null;
            }

            if (tr.hasParam("ValidCard")) {
                String validCard = tr.getParam("ValidCard");
                if (!validCard.contains("Self")) {
                    continue;
                }
                if (validCard.contains("!kicked")) {
                    if (sa.isKicked()) {
                        continue;
                    }
                } else if (validCard.contains("kicked")) {
                    if (validCard.contains("kicked ")) { // want a specific kicker
                        String s = validCard.split("kicked ")[1];
                        if ("1".equals(s) && !sa.isOptionalCostPaid(OptionalCost.Kicker1)) continue;
                        if ("2".equals(s) && !sa.isOptionalCostPaid(OptionalCost.Kicker2)) continue;
                    } else if (!sa.isKicked()) {
                        continue;
                    }
                }
            }

            if (!tr.requirementsCheck(game)) {
                continue;
            }

            // if trigger is not mandatory - no problem
            if (tr.hasParam("OptionalDecider") && api == null) {
                continue;
            }

            SpellAbility exSA = tr.ensureAbility();
            if (exSA.getApi() == api) {
                rightapi = true;
            } else if (api != null) {
                continue;
            }
            exSA = exSA.copy(activator);

            if (api != null && !(exSA instanceof AbilitySub) && !ComputerUtilCost.canPayCost(exSA, player, true)) {
                return false;
            }

            exSA.setTrigger(tr);
            // need to set TriggeredObject
            exSA.setTriggeringObject(AbilityKey.Card, card);

            // for trigger test, need to ignore the conditions
            SpellAbilityCondition cons = exSA.getConditions();
            if (cons != null) {
                String pres = cons.getIsPresent();
                if (pres != null && pres.matches("Card\\.(Strictly)?Self")) {
                    cons.setIsPresent(null);
                }
            }

            // Run non-mandatory trigger.
            // These checks only work if the Executing SpellAbility is an Ability_Sub.
            if (exSA instanceof AbilitySub && !doTrigger(exSA, false)) {
                // AI would not run this trigger if given the chance
                if (api == null && card.isCreature() && !ComputerUtilAbility.isFullyTargetable(exSA) &&
                        (ComputerUtil.aiLifeInDanger(activator, true, 0) || "BadETB".equals(tr.getParam("AILogic")))) {
                    // trigger will not run due to lack of targets and we 1. desperately need a creature or 2. are happy about that
                    continue;
                }
                return false;
            }
        }

        if (card.isSaga()) {
            for (final Trigger tr : card.getTriggers()) {
                if (!tr.isChapter()) {
                    continue;
                }

                SpellAbility exSA = tr.ensureAbility().copy(activator);

                if (exSA.getApi() == api) {
                    rightapi = true;
                }

                if (exSA instanceof AbilitySub && !doTrigger(exSA, false)) {
                    // AI would not run this chapter if given the chance
                    // TODO eventually we'll want to consider playing it anyway, especially if Read ahead would still allow an immediate benefit
                    return false;
                }

                // usually later chapters make use of an earlier one
                break;
            }
        }

        return rightapi;
    }

    /** Names of the AI's own evoked creatures that still have a trigger (the sacrifice or the enters effect) on the stack. */
    private Set<String> evokedCardNamesOnStack() {
        final Set<String> names = new HashSet<>();
        for (final SpellAbilityStackInstance si : game.getStack()) {
            final SpellAbility sa = si.getSpellAbility();
            final Card host = sa == null ? null : sa.getHostCard();
            if (host == null || !sa.isTrigger() || !player.equals(sa.getActivatingPlayer())) {
                continue;
            }
            final SpellAbility cast = host.getCastSA();
            if (sa.getTrigger().isKeyword(Keyword.EVOKE) || (cast != null && cast.isEvoke())) {
                names.add(host.getName());
            }
        }
        return names;
    }

    private static List<SpellAbility> getPlayableCounters(final CardCollection all) {
        final List<SpellAbility> spellAbility = Lists.newArrayList();
        for (final Card c : all) {
            CardState state = c.isForetold() && c.getAlternateState() != null ? c.getAlternateState() : c.getCurrentState();
            for (final SpellAbility sa : state.getNonManaAbilities()) {
                if (sa.getApi() == ApiType.Counter) {
                    spellAbility.add(sa);
                }
            }
        }
        return spellAbility;
    }

    private CardCollection filterLandsToPlay(CardCollection landList) {
        final CardCollectionView hand = player.getCardsIn(ZoneType.Hand);
        CardCollection nonLandList = CardLists.filter(hand, CardPredicates.NON_LANDS);
        if (landList.size() == 1 && nonLandList.size() < 3) {
            CardCollectionView cardsInPlay = player.getCardsIn(ZoneType.Battlefield);
            CardCollection landsInPlay = CardLists.filter(cardsInPlay, CardPredicates.LANDS);
            CardCollection allCards = new CardCollection(player.getCardsIn(ZoneType.Graveyard));
            allCards.addAll(player.getCardsIn(ZoneType.Command));
            allCards.addAll(cardsInPlay);
            int maxCmcInHand = Aggregates.max(hand, Card::getCMC);
            int max = Math.max(maxCmcInHand, 6);
            // consider not playing lands if there are enough already and an ability with a discard cost is present
            if (landsInPlay.size() + landList.size() > max) {
                for (Card c : allCards) {
                    for (SpellAbility sa : c.getSpellAbilities()) {
                        Cost payCosts = sa.getPayCosts();
                        if (payCosts != null) {
                            for (CostPart part : payCosts.getCostParts()) {
                                if (part instanceof CostDiscard) {
                                    return null;
                                }
                            }
                        }
                    }
                }
            }
        }

        landList = ComputerUtilCard.dedupeCards(landList);

        landList = CardLists.filter(landList, c -> {
            String name = c.getName();
            CardCollectionView battlefield = player.getCardsIn(ZoneType.Battlefield);
            if (c.getType().isLegendary() && !name.equals("Flagstones of Trokair")) {
                if (battlefield.anyMatch(CardPredicates.nameEquals(name))) {
                    return false;
                }
            }

            final CardCollectionView hand1 = player.getCardsIn(ZoneType.Hand);
            CardCollection lands = new CardCollection(battlefield);
            lands.addAll(hand1);
            lands = CardLists.filter(lands, CardPredicates.LANDS);
            int maxCmcInHand = Aggregates.max(hand1, Card::getCMC);

            if (lands.size() >= Math.max(maxCmcInHand, 6)) {
                // don't play MDFC land if other side is spell and enough lands are available
                if (!c.isLand() || (c.isModal() && !c.getState(CardStateName.Backside).getType().isLand())) {
                    return false;
                }

                // don't play the land if it has cycling and enough lands are available
                if (c.hasKeyword(Keyword.CYCLING)) {
                    return false;
                }
            }
            return c.getAllPossibleAbilities(player, true).stream().anyMatch(
                    la -> la.isLandAbility() && saSideEffects(c, la).willingToPlay()
            );
        });
        return landList;
    }

    /** Whether the land would enter the battlefield tapped right now (a replacement effect that taps it, with its condition met). */
    private boolean landEntersTapped(final Card land) {
        // check replacement effects if land would enter tapped or not
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(land);
        repParams.put(AbilityKey.Origin, land.getZone().getZoneType());
        repParams.put(AbilityKey.Destination, ZoneType.Battlefield);

        // add Params for AddCounter Replacements
        GameEntityCounterTable table = new GameEntityCounterTable();
        repParams.put(AbilityKey.EffectOnly, true);
        repParams.put(AbilityKey.CounterTable, table);
        repParams.put(AbilityKey.CounterMap, table.column(land));

        for (ReplacementEffect re : player.getGame().getReplacementHandler().getReplacementList(ReplacementType.Moved, repParams, ReplacementLayer.Other)) {
            SpellAbility reSA = re.ensureAbility();
            if (reSA == null || !ApiType.Tap.equals(reSA.getApi())) {
                continue;
            }
            reSA.setActivatingPlayer(reSA.getHostCard().getController());
            if (reSA.metConditions()) {
                return true;
            }
        }
        return false;
    }

    /** An Urza's land of a kind that is not in play yet, when the choice also holds one of a kind that is. */
    private Card chooseMissingUrzaLand(final CardCollection landList) {
        final String[] kinds = { "Mine", "Power-Plant", "Tower" };
        Card missing = null;
        boolean duplicate = false;
        for (final Card land : landList) {
            for (final String kind : kinds) {
                if (!land.getType().hasSubtype(kind) || !land.getType().hasSubtype("Urza's")) {
                    continue;
                }
                if (player.getLandsInPlay().anyMatch(l -> l.getType().hasSubtype(kind) && l.getType().hasSubtype("Urza's"))) {
                    duplicate = true;
                } else if (missing == null) {
                    missing = land;
                }
            }
        }
        return duplicate ? missing : null;
    }

    /** What a basic land type is worth that a Domain card can count and no land in play has, on top of the usual bonus. */
    private static final int DOMAIN_TYPE_BONUS = 60;

    private Card chooseBestLandToPlay(CardCollection landList) {
        if (landList.isEmpty()) {
            return null;
        }

        CardCollection nonLandsInHand = CardLists.filter(player.getCardsIn(ZoneType.Hand), CardPredicates.NON_LANDS);

        // Some considerations for Momir/MoJhoSto
        boolean hasMomir = player.isCardInCommand("Momir Vig, Simic Visionary Avatar");
        if (hasMomir && nonLandsInHand.isEmpty()) {
            // Only do this if we have an all-basic land hand, which covers both stock Momir and MoJhoSto modes
            // and also a custom Vanguard setup with a customized basic land deck and Momir as the avatar.
            String landStrategy = getProperty(AiProps.MOMIR_BASIC_LAND_STRATEGY);
            if (landStrategy.equalsIgnoreCase("random")) {
                // Pick a completely random basic land
                return Aggregates.random(landList);
            } else if (landStrategy.toLowerCase().startsWith("preforder:")) {
                // Pick a basic land in order of preference, or play a random one if nothing is preferred
                String order = landStrategy.substring(10);
                for (char c : order.toCharArray()) {
                    byte color = MagicColor.fromName(c);
                    for (Card land : landList) {
                        for (final SpellAbility m : ComputerUtilMana.getAIPlayableMana(land)) {
                            if (m.canProduce(MagicColor.toShortString(color))) {
                                return land;
                            }
                        }
                    }
                }
                return Aggregates.random(landList);
            }
            // If nothing is done here, proceeds to the default land picking strategy
        }

        //Skip reflected lands.
        CardCollection unreflectedLands = new CardCollection(landList);
        for (Card l : landList) {
            if (l.isReflectedLand()) {
                unreflectedLands.remove(l);
            }
        }
        if (!unreflectedLands.isEmpty()) {
            landList = unreflectedLands;
        }

        // a deck built around a land (Dark Depths) plays its lands in its own order, see ComboPlan
        final Card forCombo = deckPlan(player).combos.chooseLand(player, landList);
        if (forCombo != null) {
            return forCombo;
        }

        // Urza's Mine, Power-Plant and Tower are worth more together: a second Tower is the one to hold back
        if (landList.size() > 1) {
            final Card tron = chooseMissingUrzaLand(landList);
            if (tron != null) {
                return tron;
            }
        }

        // Plan the next land drops against the spells in hand (and the commander): which colours are needed when, and
        // whether a land that enters tapped costs anything this turn. It answers only when one land is clearly better.
        if (landList.size() > 1 && getBoolProperty(AiProps.LAND_PLANNER)) {
            final Card planned = LandPlanner.choose(player, landList, this::landEntersTapped);
            if (planned != null) {
                return planned;
            }
        }

        // try to skip lands that enter the battlefield tapped if we might want to play something this turn
        if (!nonLandsInHand.isEmpty()) {
            CardCollection nonTappedLands = new CardCollection();
            for (Card land : landList) {
                // TODO if this is the only source for a color we need badly prioritize it instead
                if (landEntersTapped(land)) {
                    continue;
                }

                nonTappedLands.add(land);
            }

            // if we have the choice, see if we can play an untapped land
            if (!nonTappedLands.isEmpty()) {
                // If we have a lot of mana, prefer untapped lands.
                // We're either topdecking or have drawn enough the tempo no longer matters.
                int mana_available = getAvailableManaEstimate(player);
                if (mana_available > 6) {
                    landList = nonTappedLands;
                } else {
                    // get the costs of the nonland cards in hand and the mana we have available.
                    // If adding one won't make something new castable, then pick a tapland.
                    int max_inc = 0;
                    for (Card c : nonTappedLands) {
                        max_inc = max(max_inc, c.getMaxManaProduced());
                    }
                    // check for lands with no mana abilities
                    if (max_inc > 0) {
                        boolean found = false;
                        for (Card c : nonLandsInHand) {
                            // TODO make this work better with split cards and Monocolored Hybrid
                            ManaCost cost = c.getManaCost();
                            // check for incremental cmc
                            // check for X cost spells
                            if ((cost.getCMC() - mana_available) * (cost.getCMC() - mana_available - max_inc - 1) < 0 ||
                                    (cost.countX() > 0 && cost.getCMC() >= mana_available)) {
                                found = true;
                                break;
                            }
                        }

                        if (found) {
                            landList = nonTappedLands;
                        }
                    }
                }
            }
        }

        // Early out if we only have one card left
        if (landList.size() == 1) {
            return landList.get(0);
        }

        // Choose first land to be able to play a one drop
        if (player.getLandsInPlay().isEmpty()) {
            CardCollection oneDrops = CardLists.filter(nonLandsInHand, CardPredicates.hasCMC(1));
            for (MagicColor.Color color : ColorSet.WUBRG) {
                if (oneDrops.anyMatch(CardPredicates.isColor(color.getColorMask()))) {
                    for (Card land : landList) {
                        if (land.getType().hasSubtype(color.getBasicLandType())) {
                            return land;
                        }
                        for (final SpellAbility m : ComputerUtilMana.getAIPlayableMana(land)) {
                            // before the first land drop there is usually nothing to pay for a filter
                            if (!m.getPayCosts().hasManaCost() && m.canProduce(color.getShortName())) {
                                return land;
                            }
                        }
                    }
                }
            }
        }

        // play lands with a basic type and/or color that is needed the most
        final CardCollectionView landsInBattlefield = player.getLandsInPlay();
        final Set<String> basics = Sets.newHashSet();

        // what colors are available?
        int[] counts = new int[6]; // in WUBRGC order

        for (Card c : player.getCardsIn(ZoneType.Battlefield)) {
            for (SpellAbility m: c.getManaAbilities()) {
                m.setActivatingPlayer(c.getController());
                for (AbilityManaPart mp : m.getAllManaParts()) {
                    for (String part : mp.mana(m).split(" ")) {
                        // TODO handle any
                        int index = ManaAtom.getIndexFromName(part);
                        if (index != -1) {
                            counts[index] += 1;
                        }
                    }
                }
            }
        }

        // what types can I go get?
        for (final String name : MagicColor.Constant.BASIC_LANDS) {
            if (landList.stream().anyMatch(c -> c.getType().hasSubtype(name)) &&
                    landsInBattlefield.stream().anyMatch(c -> c.getType().hasSubtype(name))) {
                basics.add(name);
            }
        }

        // with a Domain card in hand or in play every new basic type is worth more, the colours of the spells in hand are
        // looked after by the LandPlanner above (#13125)
        final boolean domain = DomainLands.wantsNewBasicLandTypes(player);
        final Set<String> haveTypes = domain ? DomainLands.basicLandTypes(player, false) : null;

        // pick the land with the best score.
        // use the evaluation plus a modifier for each new color pip and basic type
        Card toReturn = Aggregates.itemWithMax(IterableUtil.filter(landList, Card::hasPlayableLandFace),
                (card -> {
                    // base score is for the evaluation score
                    int score = GameStateEvaluator.evaluateLand(card);
                    // add for new basic type
                    for (String cardType: card.getType().getLandTypes()) {
                        if (CardType.isABasicLandType(cardType) && !basics.contains(cardType)) {
                            score += 25;
                        }
                    }
                    if (domain) {
                        score += DOMAIN_TYPE_BONUS * DomainLands.newBasicLandTypes(card, haveTypes);
                    }

                    // TODO handle fetchlands and what they can fetch for
                    // determine new color pips
                    int[] card_counts = new int[6]; // in WUBRGC order
                    for (SpellAbility m: card.getManaAbilities()) {
                        m.setActivatingPlayer(card.getController());
                        for (AbilityManaPart mp : m.getAllManaParts()) {
                            for (String part : mp.mana(m).split(" ")) {
                                // TODO handle any
                                int index = ManaAtom.getIndexFromName(part);
                                if (index != -1) {
                                    card_counts[index] += 1;
                                }
                            }
                        }
                    }

                    // use 1 / x+1 for diminishing returns
                    // TODO use max pips of each color in the deck from deck statistics to weight this
                    for (int i = 0; i < card_counts.length; i++) {
                        int diff = (card_counts[i] * 50) / (counts[i] + 1);
                        score += diff;
                    }

                    // TODO utility lands only if we have enough to pay their costs
                    // TODO Tron lands and other lands that care about land counts

                    return score;
                }));
        return toReturn;
    }

    // if return true, go to next phase
    private SpellAbility chooseCounterSpell(final List<SpellAbility> possibleCounters) {
        if (possibleCounters == null || possibleCounters.isEmpty()) {
            return null;
        }
        SpellAbility bestSA = null;
        int bestRestriction = Integer.MIN_VALUE;

        for (final SpellAbility sa : ComputerUtilAbility.getOriginalAndAltCostAbilities(possibleCounters, player)) {
            sa.setActivatingPlayer(player);
            if (StifleCombo.keepsForDreadnought(player, sa)) {
                continue; // the Stifle is for the Dreadnought's own trigger, not for whatever the opponent does first
            }
            // check everything necessary

            AiPlayDecision opinion = canPlayAndPayFor(sa);
            //PhaseHandler ph = game.getPhaseHandler();
            // System.out.printf("Ai thinks '%s' of %s @ %s %s >>> \n", opinion, sa, Lang.getPossesive(ph.getPlayerTurn().getName()), ph.getPhase());
            if (opinion == AiPlayDecision.WillPlay) {
                final int restrictionLevel = ComputerUtil.counterSpellRestriction(player, sa);
                if (bestSA == null || restrictionLevel > bestRestriction) {
                    bestRestriction = restrictionLevel;
                    bestSA = sa;
                }
            }
        }

        // TODO - "Look" at Targeted SA and "calculate" the threshold
        // if (bestRestriction < targetedThreshold) return false;
        return bestSA;
    }

    public SpellAbility predictSpellToCastInMain2(ApiType exceptSA) {
        return predictSpellToCastInMain2(exceptSA, true);
    }
    private SpellAbility predictSpellToCastInMain2(ApiType exceptSA, boolean handOnly) {
        if (!getBoolProperty(AiProps.PREDICT_SPELLS_FOR_MAIN2)) {
            return null;
        }

        final CardCollectionView cards = handOnly ? player.getCardsIn(ZoneType.Hand) :
                ComputerUtilAbility.getAvailableCards(game, player);

        List<SpellAbility> all = ComputerUtilAbility.getSpellAbilities(cards, player);

        if (ComputerUtilAbility.sortSpellAbilities(all)) { // put best spells first
            reportSortFallback(all);
        }

        for (final SpellAbility sa : ComputerUtilAbility.getOriginalAndAltCostAbilities(all, player)) {
            ApiType saApi = sa.getApi();

            if (saApi == ApiType.Counter || saApi == exceptSA) {
                continue;
            }
            sa.setActivatingPlayer(player);
            // TODO: this currently only works as a limited prediction of permanent spells.
            // Ideally this should cast canPlaySa to determine that the AI is truly able/willing to cast a spell,
            // but that is currently difficult to implement due to various side effects leading to stack overflow.
            Card host = sa.getHostCard();
            if (sa instanceof SpellPermanent && host != null && !host.isLand() && !ComputerUtil.castPermanentInMain1(player, sa) && ComputerUtilCost.canPayCost(sa, player, false)) {
                return sa;
            }
        }
        return null;
    }

    public boolean reserveManaSourcesForNextSpell(SpellAbility sa, SpellAbility exceptForSa) {
        return reserveManaSources(sa, null, false, true, exceptForSa);
    }
    public boolean reserveManaSources(SpellAbility sa) {
        return reserveManaSources(sa, PhaseType.MAIN2, false, false, null);
    }
    public boolean reserveManaSources(SpellAbility sa, PhaseType phaseType, boolean enemy) {
        return reserveManaSources(sa, phaseType, enemy, true, null);
    }
    public boolean reserveManaSources(SpellAbility sa, PhaseType phaseType, boolean enemy, boolean forNextSpell, SpellAbility exceptForThisSa) {
        AiCardMemory.MemorySet memSet = null;
        if (phaseType == null && forNextSpell) {
            memSet = AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_NEXT_SPELL;
        } else if (phaseType != null) {
            switch (phaseType) {
                case MAIN2:
                    // TODO bail if profile chance 0 anyway
                    memSet = AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2;
                    break;
                case COMBAT_DECLARE_BLOCKERS:
                    memSet = enemy ? AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_ENEMY_DECLBLK
                            : AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_DECLBLK;
                    break;
                default:
                    System.out.println("Warning: unsupported mana reservation phase specified for reserveManaSources: "
                            + phaseType.name() + ", reserving until Main 2 instead. Consider adding support for the phase if needed.");
                    memSet = AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2;
                    break;
            }
        }

        ManaCostBeingPaid cost = ComputerUtilMana.calculateManaCost(sa.getPayCosts(), sa, player, true, 0, false);
        CardCollection manaSources = ComputerUtilMana.getManaSourcesToPayCost(cost, sa, player, false);

        if (manaSources == null || manaSources.isEmpty()) {
            return false;
        }

        // used for chained spells where two spells need to be cast in succession
        if (exceptForThisSa != null) {
            CardCollection exceptSources = ComputerUtilMana.getManaSourcesToPayCost(
                    ComputerUtilMana.calculateManaCost(exceptForThisSa.getPayCosts(), exceptForThisSa, player, true, 0, false),
                    exceptForThisSa, player, false);
            // the other spell needs these too, so they usually can't be promised to both
            if (exceptSources != null && !exceptSources.isEmpty() && manaSources.removeAll(exceptSources) && manaSources.isEmpty()) {
                return false;
            }
        }

        for (Card c : manaSources) {
            memory.rememberCard(c, memSet);
        }
        return true;
    }

    /**
     * The check of a play made to assemble a catalogued combo: the heuristics' own approval (it sets targets), or for a
     * spell without targets that can be cast and paid, whatever they think of a piece that does nothing alone.
     */
    private boolean assemblyApproved(final SpellAbility sa) {
        try {
            final String assemblyProblem = ComboGuard.problem(player, sa, null, deckPlan(player).combos);
            if (assemblyProblem != null) {
                VetoLog.refused(player, sa, assemblyProblem, "assembly");
                return false;
            }
            sa.setActivatingPlayer(player);
            sa.setLastStateBattlefield(game.getLastStateBattlefield());
            sa.setLastStateGraveyard(game.getLastStateGraveyard());
            try {
                if (canPlayAndPayFor(sa) == AiPlayDecision.WillPlay) {
                    return true;
                }
            } finally {
                sa.clearLastState();
            }
            return (!sa.usesTargeting() || ComboAssembly.aimedDreamsKill(player, sa)) && sa.canPlay()
                    && ComputerUtilCost.canPayCost(sa, player, false);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /** The step of a loop (see {@link LoopRunner}): aimed already, so only the cost and an earlier failure are looked at. */
    private boolean loopApproved(final SpellAbility sa) {
        try {
            sa.setActivatingPlayer(player);
            return !hasFailedToCast(sa) && sa.canPlay() && ComputerUtilCost.canPayCost(sa, player, false)
                    && game.getStack().hasLegalTargeting(sa);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    private AiPlayDecision canPlayAndPayFor(final SpellAbility sa) {
        AITimeoutTracker.check();
        final Card host = sa.getHostCard();

        if (sa instanceof Spell sp) {
            Card altHost = sp.canPlayFromHost();
            if (altHost == null) {
                return AiPlayDecision.CantPlaySa;
            }
            // state needs to be switched here so API checks evaluate the right face
            if (host != altHost) {
                sa.setHostCard(altHost);
            }
            altHost.setCastSA(sa);
        } else if (!sa.canPlay()) {
            return AiPlayDecision.CantPlaySa;
        }

        try {
            return canPlayAndPayForFace(sa);
        } finally {
            // in addition to engine some AI api can also switch host
            if (sa.getHostCard() != host) {
                sa.setHostCard(host);
            }
            if (sa.isSpell()) {
                host.setCastSA(null);
            }
        }
    }

    // This is for playing spells regularly (no Cascade/Ripple etc.)
    private AiPlayDecision canPlayAndPayForFace(final SpellAbility sa) {
        final Card host = sa.getHostCard();

        // the source's own {T}/{Q} first: the API AI below answers CantPlayAi for a tapped or sick tapper, and that is
        // not "can't afford" to the discovery of the rollouts (a Samite Healer used again and again)
        if (!ComputerUtilCost.canPaySourceStateCost(sa, player)) {
            return AiPlayDecision.CantAfford;
        }

        if (sa.hasParam("AICheckSVar") && !aiShouldRun(sa, sa, host, null)) {
            return AiPlayDecision.NeedsToPlayCriteriaNotMet;
        }

        // this is the "heaviest" check, which also sets up targets, defines X, etc.
        AiPlayDecision canPlay = canPlaySa(sa);

        if (canPlay != AiPlayDecision.WillPlay) {
            return canPlay;
        }

        if (ActivationGuard.tooPainfulToPay(player, sa)) {
            sa.resetTargets();
            VetoLog.refused(player, sa, "tap-damage", "heuristic");
            return AiPlayDecision.CantAfford; // Manabarbs: the lands that pay for it cost more life than the AI can spare
        }

        if (ActivationGuard.givesMoreThanItTakes(player, sa)) {
            sa.resetTargets();
            VetoLog.refused(player, sa, "gift-exceeds-target", "heuristic");
            return AiPlayDecision.TargetingFailed; // Path to Exile on a mana dork only gives them a land
        }

        if (ActivationGuard.evokeOnlyHitsManaDorks(player, sa)) {
            sa.resetTargets();
            VetoLog.refused(player, sa, "evoke-on-mana-dork", "heuristic");
            return AiPlayDecision.TargetingFailed; // Solitude pitching a card to exile a Noble Hierarch is two cards for one (#13026)
        }

        if (PlayRelevance.pointlessPump(player, sa) != null) {
            sa.resetTargets();
            VetoLog.refused(player, sa, "pump-outside-combat", "heuristic");
            return AiPlayDecision.DoesntImpactCombat; // +X/+X for a creature that is tapped and not in the fight
        }

        if (ActivationGuard.badBounce(player, sa) != null) {
            sa.resetTargets();
            VetoLog.refused(player, sa, "bounce-feeds-opponent", "heuristic");
            return AiPlayDecision.TargetingFailed; // Unsummon on a Vendilion Clique: they cast it again for another trigger
        }

        if (!ComputerUtilCost.canPayCost(sa, player, sa.isTrigger())) {
            // for dependent costs with X, e.g. Repeal, which require a valid target to be specified before a decision can be made
            // on whether the cost can be paid, this can only be checked late after canPlaySa has been run (or the AI will misplay)
            return AiPlayDecision.CantAfford;
        }

        // check if enough left (pass memory indirectly because we don't want to include those)
        Set<Card> tappedForMana = AiCardMemory.getMemorySet(player, MemorySet.PAYS_TAP_COST);
        if (tappedForMana != null && !tappedForMana.isEmpty() &&
                !ComputerUtilCost.checkTapTypeCost(player, sa.getPayCosts(), host, sa, new CardCollection(tappedForMana))) {
            return AiPlayDecision.CantAfford;
        }

        // convoking would tap a creature the AI means to attack or block with, so it keeps it for combat
        final CardCollection convoked = new CardCollection(sa.getTappedForConvoke());
        if (!convoked.isEmpty() && game.getPhaseHandler().isPlayerTurn(player)
                && game.getPhaseHandler().getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                && (convoked.anyMatch(c -> getPredictedCombat().isAttacking(c))
                || ComputerUtil.protectRecursion(sa, () -> ComputerUtilCard.getLikelyBlockers(player, null), CardCollection.EMPTY).anyMatch(convoked::contains))) {
            return AiPlayDecision.AnotherTime;
        }

        return AiPlayDecision.WillPlay;
    }

    /**
     * A spell cast without spending mana (Snuff Out paying life, an evoke/alternative cost...) while a permanent such as
     * Roiling Vortex punishes exactly that ("whenever a player casts a spell, if no mana was spent to cast it, ...").
     */
    public static boolean isPunishedForFreeCast(final SpellAbility sa) {
        if (!sa.isSpell() || sa.getPayCosts() == null || !sa.getPayCosts().getTotalMana().isZero() || sa.costHasManaX()) {
            return false;
        }
        for (final Card c : sa.getHostCard().getGame().getCardsIn(ZoneType.Battlefield)) {
            for (final forge.game.trigger.Trigger t : c.getTriggers()) {
                if (t.getMode() != forge.game.trigger.TriggerType.SpellCast) {
                    continue;
                }
                final String valid = t.getParam("ValidSA");
                if (valid != null && valid.contains("ManaSpent EQ0")) {
                    return true;
                }
            }
        }
        return false;
    }

    public AiPlayDecision canPlaySa(SpellAbility sa) {
        if (hasFailedToCast(sa)) {
            return AiPlayDecision.CantPlayAi; // it could not be put on the stack earlier this turn
        }
        if (deckPlan(player).combos.outletMustWait(player, sa)) {
            return AiPlayDecision.AnotherTime; // a madness card would be thrown away at the wrong moment
        }
        if (deckPlan(player).combos.payoffMustWait(player, sa)) {
            return AiPlayDecision.AnotherTime; // Replenish on a graveyard without its enchantments is a wasted card
        }
        if (DredgeLine.mustWait(player, deckPlan(player).combos, sa)) {
            return AiPlayDecision.AnotherTime; // Breakthrough without the Diamond and a dredger only empties the hand
        }
        if (!checkAiSpecificRestrictions(sa)) {
            return AiPlayDecision.CantPlayAi;
        }
        if (ComputerUtil.cannotPayPact(player, sa)) {
            return AiPlayDecision.CantAfford; // the pact would cost the game at the next upkeep
        }
        if (sa instanceof WrappedAbility) {
            return canPlaySa(((WrappedAbility) sa).getWrappedAbility());
        }

        if (!sa.canCastTiming(player)) {
            return AiPlayDecision.TimingRestrictions;
        }

        if (ComputerUtilAbility.shouldWaitForUginLabyrinthReturn(player, sa)) {
            return AiPlayDecision.AnotherTime;
        }

        if (ComputerUtilAbility.shouldWaitForSpectacleEnabler(player, sa)) {
            return AiPlayDecision.AnotherTime;
        }

        final Card card = sa.getHostCard();

        if (shouldHoldSelfSacrificeForDeclaredBlock(sa)) {
            return AiPlayDecision.CantPlayAi;
        }
        // A Scapeshift is only worth spending when the Valakut lands it can fetch are lethal.
        if ("Scapeshift".equals(card.getName()) && RampPlan.scapeshiftMustWait(player)) {
            return AiPlayDecision.AnotherTime;
        }

        if (isPunishedForFreeCast(sa)) {
            return AiPlayDecision.CantAfford;
        }

        // Trying to play a card that has Buyback without a Buyback cost, look for possible additional considerations
        if (getBoolProperty(AiProps.TRY_TO_PRESERVE_BUYBACK_SPELLS) && card.hasKeyword(Keyword.BUYBACK)
                && !sa.isBuyback() && !canPlaySpellWithoutBuyback(sa)) {
            return AiPlayDecision.NeedsToPlayCriteriaNotMet;
        }

        if (sa.getApi() != null) {
            String msg = "AiController:canPlaySa: AI checks for if can PlaySa";
            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Api", sa.getApi().toString());
            bread.setData("Card", card.getName());
            bread.setData("SA", sa.toString());
            Sentry.addBreadcrumb(bread);

            // add Extra for debugging
            Sentry.setExtra("Card", card.getName());
            Sentry.setExtra("SA", sa.toString());

            final AiAbilityDecision apiDecision = SpellApiToAi.Converter.get(sa).canPlayWithSubs(player, sa);
            boolean canPlay = apiDecision.willingToPlay();

            // remove added extra
            Sentry.removeExtra("Card");
            Sentry.removeExtra("SA");

            if (!canPlay) {
                // the one reason the rollouts must not argue with (see isLegalDiscovery): the player casts the spell again
                return apiDecision.decision() == AiPlayDecision.WouldBeRecast ? AiPlayDecision.WouldBeRecast : AiPlayDecision.CantPlayAi;
            }
            if (sa.isActivatedAbility() && !sa.isSpell() && !sa.isManaAbility() && sa.costHasManaX() && sa.getApi() != ApiType.RollPlanarDice) {
                // An activated "{X}: ..." ability whose AI did not size X would be paid with X=0: the effect resolves for
                // nothing (a 0/0 animate, a 0-point pump) and the AI repeats it at every priority pass. Size X to the mana
                // that can be spared, and don't activate when there is none.
                final SpellAbility root = sa.getRootAbility();
                Integer x = root.getXManaCostPaid();
                if (x == null || x <= 0) {
                    x = ComputerUtilCost.setMaxXValue(sa, player, sa.isTrigger());
                }
                if (x <= 0 && sa.getSVar("X").equals("Count$xPaid")) {
                    return AiPlayDecision.CantAffordX;
                }
            }
        } else {
            Cost payCosts = sa.getPayCosts();
            if (payCosts != null) {
                ManaCost mana = payCosts.getTotalMana();
                if (mana.countX() > 0) {
                    // Set PayX here to maximum value.
                    final int xPay = ComputerUtilCost.setMaxXValue(sa, player, sa.isTrigger());
                    if (xPay <= 0) {
                        return AiPlayDecision.CantAffordX;
                    }
                } else if (mana.isZero()) {
                    // if mana is zero, but card mana cost does have X, then something is wrong
                    ManaCost cardCost = card.getManaCost();
                    if (cardCost != null && cardCost.countX() > 0) {
                        return AiPlayDecision.CantPlayAi;
                    }
                }
            }
            // TODO before suspending some spells try to predict if relevant targets can be expected
            if ((sa.isPlotting() || sa.isForetelling() || sa.isKeyword(Keyword.SUSPEND)) && game.getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)) {
                // don't compete with more important SA AI wants to pay before main2
                return AiPlayDecision.WaitForMain2;
            }
        }
        // TODO maybe other location for this?
        if (!sa.isLegalAfterStack()) {
            return AiPlayDecision.AnotherTime;
        }
        Card spellHost = card;
        if (sa.isSpell()) {
            spellHost = CardCopyService.getLKICopy(spellHost);
            spellHost.setLKICMC(-1); // to reset the cmc
            spellHost.setLastKnownZone(game.getStackZone()); // need to add to stack to make check Restrictions respect stack cmc
            spellHost.setCastFrom(card.getZone());
        }
        if (!sa.checkRestrictions(spellHost, player)) {
            return AiPlayDecision.AnotherTime;
        }
        if (sa.usesTargeting()) {
            if (!sa.isTargetNumberValid() && sa.getTargetRestrictions().getNumCandidates(sa) == 0) {
                return AiPlayDecision.TargetingFailed;
            }
            if (!StaticAbilityMustTarget.meetsMustTargetRestriction(sa)) {
                return AiPlayDecision.TargetingFailed;
            }
        }

        return saSideEffects(spellHost, sa);
    }

    private AiPlayDecision saSideEffects(final Card card, final SpellAbility sa) {
        if (usesFullSimulation()) {
            return AiPlayDecision.WillPlay;
        }
        if (usesHybridSimulation()) {
            return OnePlaySafetyChecker.isAcceptable(player, sa) ? AiPlayDecision.WillPlay : AiPlayDecision.HybridSimRejected;
        }

        int damage = 0;
        Supplier<Boolean> loseCheck = () -> !player.cantLoseForZeroOrLessLife() && player.canLoseLife();
        if (!sa.isLandAbility() && loseCheck.get()) {
            loseCheck = () -> true;
            damage = ComputerUtil.getDamageForPlaying(player, sa);
            if (damage >= player.getLife()) {
                // TODO even if it doesn't kill AI lower the score
                return AiPlayDecision.CurseEffects;
            }
        }

        if (!sa.isLandAbility() && !sa.isSpell()) {
            return AiPlayDecision.WillPlay;
        }

        if (card.isPermanent() && !sa.isMutate()) {
            if (loseCheck.get()) {
                damage += ComputerUtil.getDamageFromETB(player, card);
                if (damage >= player.getLife()) {
                    return AiPlayDecision.BadEtbEffects;
                }
            }
            if (!sa.isLandAbility() && sa.isSpell() && LegalityGuard.etbWithoutTarget(player, card)) {
                return AiPlayDecision.BadEtbEffects; // Journey to Nowhere, Oblivion Ring, Necromancy ... with nothing to aim at
            }
            if (!sa.isLandAbility() && !checkETBEffects(card, sa, null)) {
                return AiPlayDecision.BadEtbEffects;
            }
        }

        if ("True".equals(card.getSVar("NonStackingEffect")) && ComputerUtilCard.isNonDisabledCardInPlay(player, card.getName())) {
            return AiPlayDecision.DoesntImpactGame;
        }

        if (checkCurseEffects(sa)) {
            return AiPlayDecision.CurseEffects;
        }

        return ComputerUtilCard.checkNeedsToPlayReqs(card, sa);
    }

    private boolean canPlaySpellWithoutBuyback(SpellAbility sa) {
        int copies = CardLists.count(player.getCardsIn(ZoneType.Hand), CardPredicates.nameEquals(sa.getHostCard().getName()));
        // Have two copies : allow
        if (copies >= 2) {
            return true;
        }

        // About to lose game : allow
        if (ComputerUtil.aiLifeInDanger(player, true, 0)) {
            return true;
        }

        Cost costWithBuyback = sa.getPayCosts().copy();
        for (OptionalCostValue opt : GameActionUtil.getOptionalCostValues(sa)) {
            if (opt.getType() == OptionalCost.Buyback) {
                costWithBuyback.add(opt.getCost());
            }
        }
        costWithBuyback = CostAdjustment.adjust(costWithBuyback, sa, false);
        if (costWithBuyback.hasSpecificCostType(CostPayLife.class)
                || costWithBuyback.hasSpecificCostType(CostDiscard.class)
                || costWithBuyback.hasSpecificCostType(CostSacrifice.class)) {
            // won't be able to afford buyback any time soon
            // if Buyback cost includes sacrifice, life, discard
            return true;
        }

        int neededMana = 0;
        if (costWithBuyback.getCostMana() != null) {
            neededMana = costWithBuyback.getCostMana().getMana().getCMC();
        }
        // Memory Crystal-like effects need special handling
        for (Card c : game.getCardsIn(ZoneType.Battlefield)) {
            for (StaticAbility s : c.getStaticAbilities()) {
                if (s.checkMode(StaticAbilityMode.ReduceCost)
                        && "Spell.Buyback".equals(s.getParam("ValidSpell"))) {
                    neededMana -= AbilityUtils.calculateAmount(c, s.getParam("Amount"), s);
                }
            }
        }
        if (neededMana < 0) {
            neededMana = 0;
        }

        int hasMana = getAvailableManaEstimate(player, false);
        if (hasMana < neededMana - 1) {
            return true;
        }

        return false;
    }

    public CardCollection getCardsToDiscard(final int numDiscard, final String[] uTypes, final SpellAbility sa) {
        return getCardsToDiscard(numDiscard, uTypes, sa, CardCollection.EMPTY);
    }
    public CardCollection getCardsToDiscard(final int numDiscard, final String[] uTypes, final SpellAbility sa, final CardCollectionView exclude) {
        boolean noFiltering = sa != null && "DiscardCMCX".equals(sa.getParam("AILogic")); // list AI logic for which filtering is taken care of elsewhere
        CardCollection hand = new CardCollection(player.getCardsIn(ZoneType.Hand));
        hand.removeAll(exclude);
        if (uTypes != null && sa != null && !noFiltering) {
            hand = CardLists.getValidCards(hand, uTypes, sa.getActivatingPlayer(), sa.getHostCard(), sa);
        }
        return getCardsToDiscard(numDiscard, numDiscard, hand, sa);
    }

    public CardCollection getCardsToDiscard(final int min, final int max, final CardCollection validCards, final SpellAbility sa) {
        if (validCards.size() > min) {
            // the High Tide loop keeps its Stroke of Genius, High Tide, untap spells and counterspells
            final CardCollection tideSafe = LoopRunner.withoutTideKeys(player, validCards);
            if (tideSafe.size() >= min && tideSafe.size() < validCards.size()) {
                return chooseCardsToDiscard(min, max, tideSafe, sa);
            }
            final CardCollection alurenSafe = forge.ai.simulation.AlurenPlan.withoutKeys(player, validCards);
            if (alurenSafe.size() >= min && alurenSafe.size() < validCards.size()) {
                return chooseCardsToDiscard(min, max, alurenSafe, sa); // the pieces of the Aluren kill are kept
            }
            final ComboPlan combos = deckPlan(player).combos;
            // a deck that wants creatures in the graveyard throws away the right ones
            final CardCollection forCombo = combos.preferredDiscards(player, validCards, min);
            if (forCombo != null) {
                return forCombo;
            }
            // and no deck throws away its win card while something else will do
            final CardCollection safe = deckPlan(player).commander.withoutProtected(player,
                    combos.withoutProtected(validCards));
            if (safe.size() >= min && safe.size() < validCards.size()) {
                return chooseCardsToDiscard(min, max, safe, sa);
            }
        }
        return chooseCardsToDiscard(min, max, validCards, sa);
    }

    private CardCollection chooseCardsToDiscard(int min, final int max, final CardCollection validCards, final SpellAbility sa) {
        if (validCards.size() <= min) {
            return validCards; //return all valid cards since they will be discarded without filtering needed
        }

        Card sourceCard = null;
        final CardCollection discardList = new CardCollection();
        int count = 0;
        if (sa != null) {
            String logic = sa.getParamOrDefault("AILogic", "");
            sourceCard = sa.getHostCard();
            if ("Always".equals(logic) && !validCards.isEmpty()) {
                min = 1;
            } else if (logic.startsWith("UnlessAtLife.")) {
                int threshold = AbilityUtils.calculateAmount(sourceCard, logic.substring(logic.indexOf(".") + 1), sa);
                if (player.getLife() <= threshold) {
                    min = 1;
                }
            } else if ("VolrathsShapeshifter".equals(logic)) {
                return SpecialCardAi.VolrathsShapeshifter.targetBestCreature(player, sa);
            } else if ("DiscardCMCX".equals(logic)) {
                final int cmc = sa.getXManaCostPaid();
                CardCollection discards = CardLists.filter(player.getCardsIn(ZoneType.Hand), CardPredicates.hasCMC(cmc));
                if (discards.isEmpty()) {
                    return null;
                }
                return new CardCollection(ComputerUtilCard.getWorstAI(discards));
            }

            if (sa.hasParam("AnyNumber")) {
                if ("DiscardUncastableAndExcess".equals(sa.getParam("AILogic"))) {
                    CardCollection discards = new CardCollection();
                    final CardCollectionView inHand = player.getCardsIn(ZoneType.Hand);
                    final int numLandsOTB = CardLists.count(inHand, CardPredicates.LANDS);
                    int numOppInHand = 0;
                    for (Player p : player.getGame().getPlayers()) {
                        if (p.getCardsIn(ZoneType.Hand).size() > numOppInHand) {
                            numOppInHand = p.getCardsIn(ZoneType.Hand).size();
                        }
                    }
                    for (Card c : inHand) {
                        if (c.hasSVar("DoNotDiscardIfAble") || c.hasSVar("IsReanimatorCard")) {
                            continue;
                        }
                        if (c.isCreature() && !ComputerUtilMana.hasEnoughManaSourcesToCast(c.getSpellPermanent(), player)) {
                            discards.add(c);
                        }
                        if ((c.isLand() && numLandsOTB >= 5) || (c.getFirstSpellAbility() != null && !ComputerUtilMana.hasEnoughManaSourcesToCast(c.getFirstSpellAbility(), player))) {
                            if (discards.size() + 1 <= numOppInHand) {
                                discards.add(c);
                            }
                        }
                    }
                    return discards;
                }
            }
        }

        // look for good discards
        while (count < min) {
            Card prefCard = null;
            if (sa != null && sa.getActivatingPlayer() != null && sa.getActivatingPlayer().isOpponentOf(player)) {
                for (Card c : validCards) {
                    if (c.hasSVar("DiscardMeByOpp")) {
                        prefCard = c;
                        break;
                    }
                }
            }
            if (prefCard == null) {
                prefCard = ComputerUtil.getCardPreference(player, sourceCard, "DiscardCost", validCards);
                // TODO use DiscardMe:0 instead so each card without is just treated as 1
                if (prefCard != null && prefCard.hasSVar("DoNotDiscardIfAble")) {
                    prefCard = null;
                }
            }
            if (prefCard != null) {
                discardList.add(prefCard);
                validCards.remove(prefCard);
                count++;
            } else {
                break;
            }
        }

        final int discardsLeft = min - count;

        // choose rest
        for (int i = 0; i < discardsLeft; i++) {
            if (validCards.isEmpty()) {
                continue;
            }
            final int numLandsInPlay = CardLists.count(player.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS_PRODUCING_MANA);
            final CardCollection landsInHand = CardLists.filter(validCards, CardPredicates.LANDS);
            final int numLandsInHand = landsInHand.size();

            // Discard a land
            boolean canDiscardLands = numLandsInHand > 3 || (numLandsInHand > 2 && numLandsInPlay > 0)
                    || (numLandsInHand > 1 && numLandsInPlay > 2) || (numLandsInHand > 0 && numLandsInPlay > 5);

            if (canDiscardLands) {
                discardList.add(landsInHand.get(0));
                validCards.remove(landsInHand.get(0));
            } else { // Discard other stuff
                CardLists.sortByCmcDesc(validCards);
                int numLandsAvailable = numLandsInPlay;
                if (numLandsInHand > 0) {
                    numLandsAvailable++;
                }

                // Discard unplayable card (checks by CMC)
                // But check if there is a card in play that allows casting spells for free!
                // if yes, nothing is unplayable based on CMC alone
                boolean discardedUnplayable = false;
                boolean freeCastAllowed = ComputerUtilCost.isFreeCastAllowedByPermanent(player, null);

                for (int j = 0; j < validCards.size(); j++) {
                    if ((validCards.get(j).getCMC() > numLandsAvailable || freeCastAllowed) && !validCards.get(j).hasSVar("DoNotDiscardIfAble")) {
                        discardList.add(validCards.get(j));
                        validCards.remove(validCards.get(j));
                        discardedUnplayable = true;
                        break;
                    } else if (validCards.get(j).getCMC() <= numLandsAvailable) {
                        // cut short to avoid looping over cards which are guaranteed not to fit the criteria
                        break;
                    }
                }

                if (!discardedUnplayable) {
                    // discard worst card
                    Card worst = ComputerUtilCard.getWorstAI(validCards);
                    if (worst == null) {
                        // there were only instants and sorceries, and maybe cards that are not good to discard, so look
                        // for more discard options
                        worst = ComputerUtilCard.getCheapestSpellAI(validCards);
                    }
                    if (worst == null && !validCards.isEmpty()) {
                        // still nothing chosen, so choose the first thing that works, trying not to make DoNotDiscardIfAble
                        // discards
                        for (Card c : validCards) {
                            if (!c.hasSVar("DoNotDiscardIfAble")) {
                                worst = c;
                                break;
                            }
                        }
                        // Only DoNotDiscardIfAble cards? If we have a duplicate for something, discard it
                        if (worst == null) {
                            for (Card c : validCards) {
                                if (CardLists.count(player.getCardsIn(ZoneType.Hand), CardPredicates.nameEquals(c.getName())) > 1) {
                                    worst = c;
                                    break;
                                }
                            }
                            if (worst == null) {
                                // Otherwise just grab a random card and discard it
                                worst = Aggregates.random(validCards);
                            }
                        }
                    }
                    discardList.add(worst);
                    validCards.remove(worst);
                }
            }
        }
        return discardList;
    }

    public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        ApiType api = sa == null ? null : sa.getApi();

        // Abilities without api may also use this routine, However they should provide a unique mode value ?? How could this work?
        if (sa == null || api == null) {
            String exMsg = String.format("AI confirmAction does not know what to decide about %s mode (%s is null).",
                    mode, sa == null ? "SA" : "API");
            throw new IllegalArgumentException(exMsg);
        }
        return SpellApiToAi.Converter.get(api).confirmAction(player, sa, mode, message, params);
    }

    public boolean confirmBidAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, int bid, Player winner) {
        if (mode != null) switch (mode) {
            case BidLife:
                if (sa.hasParam("AIBidMax")) {
                    return !player.equals(winner) && bid < Integer.parseInt(sa.getParam("AIBidMax")) && player.getLife() > bid + 5;
                }
                return false;
            default:
                return false;
        }
        return false;
    }

    public boolean confirmStaticApplication(Card hostCard, String logic) {
        return true;
    }

    public String getProperty(AiProps propName) {
        return AiProfileUtil.getProperty(getPlayer(), propName);
    }
    public int getIntProperty(AiProps propName) {
        return AiProfileUtil.getIntProperty(getPlayer(), propName);
    }
    public boolean getBoolProperty(AiProps propName) {
        return AiProfileUtil.getBoolProperty(getPlayer(), propName);
    }

    public AiPlayDecision canPlayFromEffectAI(Spell spell, boolean mandatory, boolean withoutPayingManaCost) {
        if (spell instanceof SpellApiBased) {
            boolean chance;
            if (withoutPayingManaCost) {
                chance = SpellApiToAi.Converter.get(spell).doTriggerNoCostWithSubs(player, spell, mandatory).willingToPlay();
            } else {
                chance = SpellApiToAi.Converter.get(spell).doTrigger(player, spell, mandatory);
            }
            if (!chance) {
                return AiPlayDecision.TargetingFailed;
            }
        }

        if (mandatory) {
            return AiPlayDecision.WillPlay;
        }

        SpellAbility abilityToCheck = spell;
        if (usesHybridSimulation() && withoutPayingManaCost && !spell.hasParam("WithoutManaCost")) {
            abilityToCheck = spell.copyWithNoManaCost(player);
        }

        return saSideEffects(spell.getHostCard(), abilityToCheck);
    }

    // declares blockers for given defender in a given combat
    public void declareBlockersFor(Player defender, Combat combat) {
        final long id = AITimeoutTracker.key(game.getId(), player.getId());
        final long timeoutNanos = TimeUnit.SECONDS.toNanos(game.getAITimeout());
        AITimeoutTracker.begin(id, timeoutNanos);
        Object limit = null;
        try {
            // constructed before arming and inside the try: a throwing constructor can no longer leak begin()/arm()
            final AiBlockController block = new AiBlockController(defender, defender != player);
            limit = AITimeoutTracker.arm(AITimeoutTracker.deadlineNanos(id, timeoutNanos), false);
            try {
                // When player != defender, AI should declare blockers for its benefit.
                block.assignBlockersForCombat(combat);
            } catch (AITimeoutTracker.Expired e) {
                // out of time: keep the blocks decided so far (each block is added atomically, so combat stays consistent)
                AITimeoutTracker.disarm(limit); // the fallback below must not be cut short again
                limit = null;
                block.completeRequiredBlocks(combat); // creatures that must block still do
            }
        } finally {
            if (limit != null) {
                AITimeoutTracker.disarm(limit);
            }
            AITimeoutTracker.end(id);
        }
    }

    /** In a simulated game: the attack to declare instead of asking the heuristics (set by a rollout, used once). */
    private Map<Card, GameEntity> attackOverride;

    public void setAttackOverride(final Map<Card, GameEntity> attackers) {
        attackOverride = attackers;
    }

    private void declareOverriddenAttackers(final Combat combat) {
        final Map<Card, GameEntity> attackers = attackOverride;
        attackOverride = null;
        for (final Map.Entry<Card, GameEntity> e : attackers.entrySet()) {
            if (CombatUtil.canAttack(e.getKey(), e.getValue())) {
                combat.addAttacker(e.getKey(), e.getValue());
            }
        }
    }

    /**
     * Monte Carlo for the attack: only on the AI's own declaration in the real game, with the heuristics' attack
     * already in {@code combat}. Replaces it by another attack set when rollouts clearly prefer one.
     */
    private void refineAttackWithFlatMonteCarlo(final Player attacker, final Combat combat) {
        if (!(flatMcOverride != null ? flatMcOverride : game.getAIFlatMonteCarlo()) || flatMcOff() || simMode != null
                || !getBoolProperty(AiProps.FLAT_MC_ENABLED)
                || !(flatMcAttackOverride != null ? flatMcAttackOverride : getBoolProperty(AiProps.FLAT_MC_ATTACK) || isFlatMonteCarloMax() || isFlatMonteCarloLite())
                || attacker != player || !game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS)
                // the rollouts choose a whole attack, so they would withdraw a teammate's attackers (CR 805.10b)
                || combat.getAttackers().anyMatch(c -> !attacker.equals(c.getController()))) {
            return;
        }
        final FlatMonteCarloPicker.Config cfg = flatMonteCarloConfig();
        if (cfg == null) {
            return;
        }
        final Map<Card, GameEntity> before = new LinkedHashMap<>();
        for (final Card c : combat.getAttackers()) {
            before.put(c, combat.getDefenderByAttacker(c));
        }
        final FlatMonteCarloPicker.Result result = FlatMonteCarloPicker.chooseAttack(player, combat, cfg);
        lastFlatMcResult = result;
        FlatMonteCarloStats.record(result);
        flatMcTurnSpentNanos += result.elapsedNanos;
        noteFlatMcOutcome(result.reason);
        final boolean changed = result.decidedByRollouts && result.attackers != null && !result.attackers.equals(before);
        FlatMonteCarloStats.noteAttackResult(result, changed);
        if (!changed) {
            return;
        }
        combat.clearAttackers();
        for (final Map.Entry<Card, GameEntity> e : result.attackers.entrySet()) {
            // an attacker the rollouts added to what the heuristics sent still must not be a plain gift to a blocker
            // (Dryad Arbor into Lyra Dawnbringer), nor one with nothing to do in combat (a 0/4 Spellskite)
            if (CombatUtil.canAttack(e.getKey(), e.getValue())
                    && (before.containsKey(e.getKey()) || !AiAttackController.isGiftToABlocker(player, e.getKey(), combat, e.getValue())
                    && !AiAttackController.isPointlessAttacker(player, e.getKey(), e.getValue(), result.attackers))) {
                combat.addAttacker(e.getKey(), e.getValue());
            }
        }
        // Keep the heuristics' attackers when every legal block is harmless, or lethal trample damage still gets through.
        final Integer max = combat.getAttackConstraints().getGlobalRestrictions().getMax();
        // Repeat while something comes back: a restored lure attacker can tie up the blockers that held another one home.
        boolean restored;
        do {
            restored = false;
            for (final Map.Entry<Card, GameEntity> e : before.entrySet()) {
                final Card c = e.getKey();
                if (combat.isAttacking(c) || max != null && combat.getAttackers().size() >= max
                        || !CombatUtil.canAttack(c, e.getValue())
                        || !backedByATrick(c) && !safeAgainstEveryBlock(c, e.getValue(), combat)) {
                    continue;
                }
                combat.addAttacker(c, e.getValue());
                restored = true;
            }
        } while (restored);
    }

    /**
     * Whether every legal block by the actual defender leaves the attacker safe or lethal trample damage through, when it
     * attacks along with the creatures already attacking in {@code attack}.
     */
    boolean safeAgainstEveryBlock(final Card attacker, final GameEntity defender, final Combat attack) {
        if (AiAttackController.isLostByAttacking(attacker)) {
            return false;
        }
        final Player defendingPlayer;
        if (defender instanceof Player) {
            defendingPlayer = (Player) defender;
            if (AiAttackController.isDamageProtected(defendingPlayer, attacker)) {
                return false;
            }
        } else if (defender instanceof Card) {
            final Card defenderCard = (Card) defender;
            defendingPlayer = defenderCard.isBattle() ? defenderCard.getProtectingPlayer() : defenderCard.getController();
        } else {
            return false;
        }
        if (defendingPlayer == null || !defendingPlayer.isOpponentOf(player)) {
            return false;
        }

        final List<Card> defenders = new ArrayList<>();
        for (final Player blockingPlayer : defendingPlayer.getSharedTeam()) {
            defenders.addAll(blockingPlayer.getCreaturesInPlay());
        }
        final List<Card> blockers = new ArrayList<>();
        for (final Card blocker : defenders) {
            if (CombatUtil.canBlock(attacker, blocker)
                    && requirementsAllow(attacker, defender, attack, List.of(blocker), defenders, false)) {
                blockers.add(blocker);
            }
        }
        // Both limits apply to the defending team's combined block (CR 805.10d).
        final int maxSize = Math.min(blockers.size(), Math.min(StaticAbilityBlockRestrict.blockRestrictNum(defendingPlayer),
                StaticAbilityCantAttackBlock.getMinMaxBlocker(attacker, defendingPlayer).getRight()));

        int checked = 0;
        for (int size = maxSize; size > 0; size--) {
            final Set<Set<Card>> blocks = Sets.combinations(new LinkedHashSet<>(blockers), size);
            checked += Math.min(blocks.size(), MAX_BLOCKS_CHECKED + 1);
            if (checked > MAX_BLOCKS_CHECKED) {
                return false; // too many to check, so leave the attacker where the rollouts put it
            }
            boolean heldElsewhere = false;
            for (final Set<Card> block : blocks) {
                final List<Card> blocking = new ArrayList<>(block);
                if (!requirementsAllow(attacker, defender, attack, blocking, defenders, false)) {
                    heldElsewhere = true;
                    continue;
                }
                final Combat combat = new Combat(player);
                combat.addAttacker(attacker, defender);
                for (final Card blocker : blocking) {
                    combat.addBlocker(attacker, blocker);
                }
                // checked again as a complete block, now that all the creatures blocking this attacker are in it
                if (requirementsAllow(attacker, defender, attack, blocking, defenders, true)
                        && !safeAgainstBlock(attacker, defender, defendingPlayer, blocking, combat)) {
                    return false;
                }
            }
            // Smaller blocks only matter if other attackers need some of these creatures: otherwise adding a blocker
            // never makes a block illegal.
            if (!heldElsewhere) {
                break;
            }
        }
        return true; // includes having no legal block at all, e.g. one potential blocker against menace
    }

    /**
     * Whether the other attackers' blocking requirements leave all of these creatures free to block the attacker. With
     * {@code complete}, these are all of its blockers, and the team's block as a whole has to be legal too.
     */
    private boolean requirementsAllow(final Card attacker, final GameEntity defender, final Combat attack,
            final List<Card> block, final List<Card> defenders, final boolean complete) {
        final Combat combat = new Combat(player);
        combat.addAttacker(attacker, defender);
        for (final Card other : attack.getAttackers()) {
            if (other != attacker) {
                combat.addAttacker(other, attack.getDefenderByAttacker(other));
            }
        }

        // Where other creatures can meet a requirement instead, let them: these are the ones that could stand in.
        final List<Pair<Card, List<Card>>> standIns = new ArrayList<>();
        final List<Integer> places = new ArrayList<>();
        for (final Card other : combat.getAttackers()) {
            if (other == attacker) {
                continue;
            }
            final Player attacked = combat.getDefendingPlayerRelatedTo(other);
            final Pair<Integer, Integer> minMax = StaticAbilityCantAttackBlock.getMinMaxBlocker(other, attacked);
            String valid = null;
            int needed = 0;
            if (other.hasStartOfKeyword("All creatures able to block CARDNAME do so.")
                    || other.hasStartOfKeyword("MustBeBlockedByAll")) {
                // nobody can stand in for another, unless the attacker has room for only so many
                needed = minMax.getRight() == Integer.MAX_VALUE ? 0 : minMax.getRight();
            } else if (other.hasStartOfKeyword("CARDNAME must be blocked by two or more creatures if able.")) {
                needed = 2;
            } else if (other.hasStartOfKeyword("CARDNAME must be blocked if able.")
                    || other.hasStartOfKeyword("CARDNAME must be blocked by exactly one creature if able.")) {
                needed = 1;
            } else {
                for (final KeywordInterface inst : other.getKeywords()) {
                    if (inst.getOriginal().startsWith("MustBeBlockedBy ")) {
                        valid = inst.getOriginal().substring("MustBeBlockedBy ".length());
                        needed = 1;
                    }
                }
            }
            if (needed > 0) {
                needed = Math.max(needed, minMax.getLeft()); // e.g. menace
            }
            if (needed == 0) {
                continue;
            }
            final List<Card> eligible = new ArrayList<>();
            for (final Card blocker : defenders) {
                if (!block.contains(blocker) && attacked.sharesTeamWith(blocker.getController())
                        && (valid == null || blocker.isValid(valid, null, null, null))
                        && CombatUtil.canBlock(other, blocker)) {
                    eligible.add(blocker);
                }
            }
            standIns.add(Pair.of(other, eligible));
            places.add(needed);
        }
        return allowedWithStandIns(attacker, block, complete, combat, standIns, places, 0, new HashSet<>(),
                new int[] { MAX_STAND_IN_TRIES });
    }

    /**
     * Tries the ways of putting stand-ins on the attackers from {@code index} on, until one leaves the block allowed.
     * Taking the first creature that fits is not enough, as it may be the only one able to meet a later requirement.
     */
    private boolean allowedWithStandIns(final Card attacker, final List<Card> block, final boolean complete, final Combat combat,
            final List<Pair<Card, List<Card>>> standIns, final List<Integer> places, final int index,
            final Set<Card> used, final int[] tries) {
        if (index == standIns.size()) {
            // out of tries: call it allowed, which can only keep the attacker at home
            return --tries[0] < 0 || allowedAlongside(attacker, block, complete, combat);
        }
        final Card other = standIns.get(index).getLeft();
        final Set<Card> free = new LinkedHashSet<>(standIns.get(index).getRight());
        free.removeAll(used);
        // too few to block it at all (e.g. menace): they can't meet its requirement without help
        final int min = StaticAbilityCantAttackBlock.getMinMaxBlocker(other, combat.getDefenderPlayerByAttacker(other)).getLeft();
        final int count = free.size() < min ? 0 : Math.min(places.get(index), free.size());
        for (final Set<Card> chosen : Sets.combinations(free, count)) {
            for (final Card blocker : chosen) {
                combat.addBlocker(other, blocker);
                used.add(blocker);
            }
            final boolean allowed = allowedWithStandIns(attacker, block, complete, combat, standIns, places, index + 1, used, tries);
            for (final Card blocker : chosen) {
                combat.removeBlockAssignment(other, blocker);
                used.remove(blocker);
            }
            if (allowed || tries[0] < 0) {
                return true;
            }
        }
        // or leave this one out, saving its creatures for a later attacker that could use them
        return count > 0 && standIns.subList(index + 1, standIns.size()).stream()
                        .anyMatch(later -> !Collections.disjoint(later.getRight(), free))
                && allowedWithStandIns(attacker, block, complete, combat, standIns, places, index + 1, used, tries);
    }

    private boolean allowedAlongside(final Card attacker, final List<Card> block, final boolean complete, final Combat combat) {
        boolean allowed = true;
        final List<Card> added = new ArrayList<>();
        for (final Card blocker : block) {
            // a creature that can block more than one attacker can meet its requirement and block this one too
            if (!blocker.canBlockAny() && blocker.canBlockAdditional() == 0
                    && !CombatUtil.canBlock(attacker, blocker, combat)) {
                allowed = false;
                break;
            }
            combat.addBlocker(attacker, blocker);
            added.add(blocker);
        }
        if (allowed) {
            // canBlock counts each player's blockers separately, but a team shares the limit (CR 805.10d)
            final Player defendingPlayer = combat.getDefenderPlayerByAttacker(attacker);
            allowed = CardLists.filterControlledBy(combat.getAllBlockers(), defendingPlayer.getSharedTeam()).size()
                    <= StaticAbilityBlockRestrict.blockRestrictNum(defendingPlayer)
                    && (!complete || CombatUtil.validateTeamBlock(combat, defendingPlayer) == null);
        }
        for (final Card blocker : added) {
            combat.removeBlockAssignment(attacker, blocker);
        }
        return allowed;
    }

    /** Whether the attacker survives this block, or tramples over it for lethal damage. */
    private boolean safeAgainstBlock(final Card attacker, final GameEntity defender, final Player defendingPlayer,
            final List<Card> blockers, final Combat combat) {
        if (!ComputerUtilCombat.combatantWouldBeDestroyed(player, attacker, combat)) {
            return true;
        }
        // Combat damage is assigned simultaneously: a normal-damage blocker can kill the trampler after lethal
        // damage has been assigned to it. Preserve that attack only when the damage through is itself lethal.
        if (!attacker.hasKeyword(Keyword.TRAMPLE) || !(defender instanceof Player)) {
            return false;
        }
        final int damageThrough = AiAttackController.blockedTramplerDamage(attacker, blockers, combat);
        if (damageThrough <= 0 || ComputerUtilCombat.isCombatDamagePrevented(attacker, defendingPlayer, damageThrough)) {
            return false;
        }
        // Account for static damage replacement/prevention before calling the trample damage lethal.
        final int actualDamageThrough = ComputerUtilCombat.predictDamageTo(defendingPlayer, damageThrough, attacker, true);
        if (actualDamageThrough <= 0) {
            return false;
        }
        if (attacker.hasKeyword(Keyword.INFECT)) {
            return defendingPlayer.canReceiveCounters(CounterEnumType.POISON)
                    && defendingPlayer.getPoisonCounters() + actualDamageThrough >= game.getRules().getPoisonCountersToLose();
        }
        return defendingPlayer.canLoseLife() && !defendingPlayer.cantLoseForZeroOrLessLife()
                && actualDamageThrough >= defendingPlayer.getLife();
    }

    /**
     * The heuristics remembered the creature to attack into a block that a trick wins (the lure). Only that memory is
     * used, never the hand: restoring attackers because a pump is held would make the AI attack differently when it
     * holds a trick, which the opponent could read.
     */
    private boolean backedByATrick(final Card c) {
        return AiCardMemory.isRememberedCard(player, c, AiCardMemory.MemorySet.TRICK_ATTACKERS);
    }

    private Map<Card, GameEntity> commitAttackers(final Player attacker, final Combat combat) {
        final Map<Card, GameEntity> committed = new LinkedHashMap<>();
        if (attacker != player || simMode != null || attackOverride != null
                || !game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return committed;
        }
        GameEntity defender = null;
        for (final Card c : combat.getAttackers()) {
            if (attacker.equals(c.getController()) && combat.getDefenderByAttacker(c) != null) {
                defender = combat.getDefenderByAttacker(c); // whoever the others attack
                break;
            }
        }
        if (defender == null) {
            defender = AiAttackController.choosePreferredDefenderPlayer(attacker);
        }
        final Integer attackMax = combat.getAttackConstraints().getGlobalRestrictions().getMax();
        for (final Card c : attacker.getCreaturesInPlay()) {
            if (!c.isLand() || c.isTapped()) {
                continue;
            }
            final GameEntity already = combat.getDefenderByAttacker(c);
            if (already != null) {
                committed.put(c, already);
                continue;
            }
            if (defender == null || !CombatUtil.canAttack(c, defender)
                    || attackMax != null && combat.getAttackers().size() >= attackMax) {
                continue;
            }
            // The attack heuristics left this land creature at home, and committing it here would skip their gift check
            // (shouldAttack): a blocker that kills it for free must not get it (Dryad Arbor into Lyra Dawnbringer, #12927)
            if (AiAttackController.shouldDeclineLandGift(attacker, c, combat, defender, false)) {
                continue;
            }
            combat.addAttacker(c, defender);
            committed.put(c, defender);
        }
        return committed;
    }

    /** Puts back the committed attackers (see {@link #commitAttackers}) that the attack search took out. */
    private void restoreCommittedAttackers(final Combat combat, final Map<Card, GameEntity> committed) {
        for (final Map.Entry<Card, GameEntity> e : committed.entrySet()) {
            if (!combat.isAttacking(e.getKey()) && CombatUtil.canAttack(e.getKey(), e.getValue())) {
                combat.addAttacker(e.getKey(), e.getValue());
            }
        }
    }

    public void declareAttackers(Player attacker, Combat combat) {
        if (attackOverride != null) {
            declareOverriddenAttackers(combat);
            return;
        }
        // 12/2/10(sol) the decision making here has moved to getAttackers()
        final AiAttackController aiAtk = new AiAttackController(attacker);
        final long id = AITimeoutTracker.key(game.getId(), player.getId());
        final long timeoutNanos = TimeUnit.SECONDS.toNanos(game.getAITimeout());
        AITimeoutTracker.begin(id, timeoutNanos);
        Object limit = null;
        try {
            limit = AITimeoutTracker.arm(AITimeoutTracker.deadlineNanos(id, timeoutNanos), false);
            lastAttackAggression = aiAtk.declareAttackers(combat);

            aiAtk.reinforceWithBanding(combat);
            // a creature for this attack commited
            final Map<Card, GameEntity> committed = commitAttackers(attacker, combat);
            refineAttackWithFlatMonteCarlo(attacker, combat);
            restoreCommittedAttackers(combat, committed);
        } catch (AITimeoutTracker.Expired e) {
            // out of time: attack with what was decided so far; the validity check below repairs an illegal declaration
        } finally {
            if (limit != null) {
                AITimeoutTracker.disarm(limit);
            }
            AITimeoutTracker.end(id);
        }

        // Per CR 508.1d, the decision to pay attack costs (e.g. Propaganda)
        // is made at declaration time. Remove attackers the AI can't pay for.
        // Correctness-critical and cheap, so it also runs when the deadline fired (outside the armed region).
        removeUnpayableAttackers(attacker, combat);

        // if invalid: just try an attack declaration that we know to be legal
        if (!CombatUtil.validateAttackers(combat)) {
            // only this player's attackers are replaced, so a teammate's part of a team attack stays (CR 805.10b)
            for (final Card own : CardLists.filterControlledBy(combat.getAttackers(), attacker)) {
                combat.removeFromCombat(own);
            }
            final Map<Card, GameEntity> legal = combat.getAttackConstraints().getLegalAttackers().getLeft();
            System.err.println("AI Attack declaration invalid, defaulting to: " + legal);
            for (final Map.Entry<Card, GameEntity> mandatoryAttacker : legal.entrySet()) {
                if (mandatoryAttacker.getKey().getController().equals(attacker)) {
                    combat.addAttacker(mandatoryAttacker.getKey(), mandatoryAttacker.getValue());
                }
            }
            if (!CombatUtil.validateAttackers(combat)) {
                aiAtk.declareAttackers(combat);
            }
        }
    }

    private void removeUnpayableAttackers(final Player attackingPlayer, Combat combat) {
        // a teammate's attackers are theirs to pay for
        for (Card attacker : CardLists.filterControlledBy(combat.getAttackers(), attackingPlayer)) {
            Cost attackCost = CombatUtil.getAttackCost(game, attacker, combat.getDefenderByAttacker(attacker));
            if (attackCost == null) {
                continue;
            }
            SpellAbility fakeSA = new SpellAbility.EmptySa(attacker, attacker.getController());
            fakeSA.setCardState(attacker.getCurrentState());
            fakeSA.setPayCosts(attackCost);
            fakeSA.setSVar("X", "0");
            if (!ComputerUtilCost.canPayCost(attackCost, fakeSA, player, true)) {
                combat.removeFromCombat(attacker);
            }
        }
    }

    private List<SpellAbility> singleSpellAbilityList(SpellAbility sa) {
        if (sa == null) {
            return null;
        }
        return Lists.newArrayList(sa);
    }

    /**
     * One "thinking session" per priority: every nested AI step shares the same deadline and gives up
     * (= the AI passes priority) the moment the timer runs out.
     */
    public List<SpellAbility> chooseSpellAbilityToPlay() {
        final long id = AITimeoutTracker.key(game.getId(), player.getId());
        final long timeoutNanos = TimeUnit.SECONDS.toNanos(game.getAITimeout());
        AITimeoutTracker.begin(id, timeoutNanos);
        final Object limit = AITimeoutTracker.arm(AITimeoutTracker.deadlineNanos(id, timeoutNanos), false);
        try {
            if (SimAudit.ENABLED) {
                SimAudit.checkpoint(game, player);
            }
            final List<SpellAbility> chosen = chooseSpellAbilityToPlayImpl();
            if (SimAudit.ENABLED) {
                SimAudit.afterChoice(game, player, chosen);
            }
            return chosen;
        } catch (AITimeoutTracker.Expired e) {
            return null; // out of time: pass priority
        } finally {
            AITimeoutTracker.disarm(limit);
            AITimeoutTracker.end(id);
        }
    }

    /**
     * Which land to play, decided by rollouts when there is a real choice (two or more different lands in hand that
     * can be played): an untapped land when something can be cast with it this turn, a tapped one when the turn has
     * no use for the mana, the colour the hand needs. The heuristic land stays the default and needs a clear margin to
     * be replaced.
     */
    private List<SpellAbility> refineLandChoice(final CardCollection playable, final List<SpellAbility> heuristicAbilities) {
        if (!usesFlatMonteCarlo(false) || playable.size() < 2) {
            return heuristicAbilities;
        }
        final FlatMonteCarloPicker.Config cfg = flatMonteCarloConfig();
        if (cfg == null || !cfg.landChoice) {
            return heuristicAbilities;
        }
        final Set<String> names = new HashSet<>();
        final List<SpellAbility> candidates = new ArrayList<>();
        final Card heuristicLand = heuristicAbilities.get(0).getHostCard();
        names.add(heuristicLand.getName());
        candidates.add(heuristicAbilities.get(0));
        for (final Card land : playable) {
            if (candidates.size() >= 3 || !names.add(land.getName())) {
                continue;
            }
            for (final SpellAbility sa : land.getAllPossibleAbilities(player, true)) {
                if (sa.isLandAbility()) {
                    candidates.add(sa);
                    break;
                }
            }
        }
        if (candidates.size() < 2) {
            return heuristicAbilities; // all the same land
        }
        cfg.holdForbidden = true;
        cfg.considerHolding = false;
        cfg.targetVariants = 0;
        cfg.extraCandidates = 0;
        try {
            final FlatMonteCarloPicker.Result result = FlatMonteCarloPicker.choose(player, candidates, Collections.emptyList(), cfg, null,
                    FlatMonteCarloPicker.Mode.MAIN);
            lastFlatMcResult = result;
            FlatMonteCarloStats.record(result);
            FlatMonteCarloStats.noteLandChoice(result.decidedByRollouts, result.choice != candidates.get(0));
            flatMcTurnSpentNanos += result.elapsedNanos;
            noteFlatMcOutcome(result.reason);
            if (result.choice != null && result.choice != candidates.get(0)) {
                final List<SpellAbility> chosen = new ArrayList<>();
                chosen.add(result.choice);
                return chosen;
            }
        } catch (final AITimeoutTracker.Expired e) {
            throw e;
        } catch (final RuntimeException e) {
            noteFlatMcOutcome("error");
            FlatMonteCarloStats.noteFailure("land: " + e);
        }
        return heuristicAbilities;
    }

    private List<SpellAbility> chooseSpellAbilityToPlayImpl() {
        AiCache.clear();
        // Reset cached predicted combat, as it may be stale. It will be
        // re-created if needed and used for any AI logic that needs it.
        predictedCombat = null;
        // Also reset predicted combat for next turn here
        predictedCombatNextTurn = null;

        // Reset priority mana reservation that's meant to work for one spell only
        memory.clearMemorySet(AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_NEXT_SPELL);

        if (waitsForMainPhase()) {
            return null; // nothing to do before the first main phase
        }

        if (usesFullSimulation()) {
            return singleSpellAbilityList(simPicker.chooseSpellAbilityToPlay(null));
        }

        CardCollection playBeforeLand = CardLists.filter(
                player.getCardsIn(ZoneType.Hand), CardPredicates.hasSVar("PlayBeforeLandDrop")
        );
        if (!playBeforeLand.isEmpty()) {
            SpellAbility wantToPlayBeforeLand = chooseSpellAbilityToPlayFromList(
                    ComputerUtilAbility.getSpellAbilities(playBeforeLand, player), false
            );
            if (wantToPlayBeforeLand != null) {
                return singleSpellAbilityList(wantToPlayBeforeLand);
            }
        }

        {
            // Khalni Heart Expedition: cast first, reached by a fetch land, fed with land entries, activated at three counters
            // (for every AI, not only Flat Monte Carlo: the classic land choice prefers a fetch land for the thinning)
            final SpellAbility ramp = forge.ai.simulation.RampPlan.expeditionStep(player, this::loopApproved, this::landEntersTapped);
            if (ramp != null) {
                forge.ai.simulation.VetoLog.note(player, "ramp-plan | " + ramp.getHostCard().getName());
                return singleSpellAbilityList(ramp);
            }
        }

        {
            // Malevolent Rumble and the like: the spell whose token pays for the next one goes first
            final SpellAbility tokenMana = forge.ai.simulation.RampPlan.tokenManaStep(player, this::loopApproved);
            if (tokenMana != null) {
                forge.ai.simulation.VetoLog.note(player, "token-mana-first | " + tokenMana.getHostCard().getName());
                return singleSpellAbilityList(tokenMana);
            }
        }

        CardCollection landsWannaPlay = ComputerUtilAbility.getAvailableLandsToPlay(game, player);
        if (landsWannaPlay != null && !landsWannaPlay.isEmpty() && flatMonteCarloActive()) {
            // landfall: a landfall permanent the lands in play already pay for is cast first, so the land triggers it.
            // Only a payoff the AI wants to cast goes first: the land is never held for a spell it is needed to cast
            final List<SpellAbility> payoffs = forge.ai.simulation.LandfallGuard.payoffsFirst(player);
            if (!payoffs.isEmpty()) {
                final SpellAbility first = chooseSpellAbilityToPlayFromList(payoffs, false);
                if (first != null) {
                    forge.ai.simulation.VetoLog.note(player, "landfall-payoff-before-land | " + first.getHostCard().getName());
                    return singleSpellAbilityList(first);
                }
            }
        }
        if (landsWannaPlay != null) {
            landsWannaPlay = filterLandsToPlay(landsWannaPlay);
            if (landsWannaPlay != null && landsWannaPlay.size() > 1) {
                // a land that makes no mana yet (Temple of the False God with four lands to come) waits for the others
                final CardCollection working = CardLists.filter(landsWannaPlay,
                        l -> !LegalityGuard.isDormantLand(player, l));
                if (!working.isEmpty()) {
                    landsWannaPlay = working;
                }
            }
            if (landsWannaPlay != null && !landsWannaPlay.isEmpty()) {
                // TODO search for other land it might want to play?
                Card land = chooseBestLandToPlay(landsWannaPlay);
                if (land != null && (!game.getPhaseHandler().is(PhaseType.MAIN1) || !isSafeToHoldLandDropForMain2(land))) {
                    final List<SpellAbility> abilities = land.getAllPossibleAbilities(player, true);
                    // skip non Land Abilities
                    abilities.removeIf(sa -> !sa.isLandAbility());

                    if (!abilities.isEmpty()) {
                        // TODO extend this logic to evaluate MDFC with both sides land
                        return refineLandChoice(landsWannaPlay, abilities);
                    }
                }
            }
        }

        return singleSpellAbilityList(getSpellAbilityToPlay());
    }

    /**
     * With Flat Monte Carlo on, the AI's own upkeep and draw step have nothing for it to do: acting there (a burn spell,
     * an Aether Vial, a fetch land) only shows the opponent the cards and takes options from the first main phase,
     * where the rollouts compare every line with the mana and the information still in hand. Everything it could do
     * there it can do in the main phase, with a forecast ability the only thing that has to be used in the upkeep.
     * Responses with something on the stack are not affected.
     */
    private boolean waitsForMainPhase() {
        if (!flatMonteCarloActive() || !game.getStack().isEmpty()) {
            return false;
        }
        final PhaseHandler ph = game.getPhaseHandler();
        if (!ph.isPlayerTurn(player) || !ph.getPhase().isBefore(PhaseType.MAIN1)) {
            return false;
        }
        for (final Card c : player.getCardsIn(ZoneType.Hand)) {
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (Forecast.isForecast(sa)) {
                    return false; // the list is cut down to the forecast abilities instead (see getSpellAbilityToPlay)
                }
            }
        }
        return true;
    }

    /**
     * A permanent spell with flash on the AI's own turn: casting it now only ends the surprise, and the opponent's
     * removal gets it before it does anything. The opponent's end step, or an attack, is where Monte Carlo offers it
     * (see {@link FlatMonteCarloPicker.Mode#END_STEP}). A hasty one may still be an attacker.
     */
    private boolean isFlashPermanentOnOwnTurn(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return host != null && sa.isSpell() && host.isPermanent() && !host.isLand() && host.hasKeyword(Keyword.FLASH)
                && !host.hasKeyword(Keyword.HASTE) && game.getPhaseHandler().isPlayerTurn(player);
    }

    /** The permanent has an enters-the-battlefield trigger that is aimed (Leyline Binding, Cast Out, Banishment). */
    private static boolean hasTargetedEtb(final Card card) {
        for (final Trigger t : card.getTriggers()) {
            final Map<String, String> params = t.getMapParams();
            if (!"ChangesZone".equals(params.get("Mode")) || !"Battlefield".equals(params.get("Destination"))
                    || params.get("ValidCard") == null || !params.get("ValidCard").contains("Self")
                    || params.get("Execute") == null) {
                continue;
            }
            final String ability = card.getSVar(params.get("Execute"));
            if (ability.contains("ValidTgts$") && !ability.contains("TargetMin$ 0") && !ability.contains("Optional")) {
                return true;
            }
        }
        return false;
    }

    private boolean isSafeToHoldLandDropForMain2(Card landToPlay) {
        boolean hasMomir = player.isCardInCommand("Momir Vig, Simic Visionary Avatar");
        if (hasMomir) {
            // Don't do this in Momir variants since it messes with the AI decision making for the avatar.
            return false;
        }

        if (game.getPhaseHandler().getTurn() <= 2) {
            // too obvious when doing it on the very first turn of the game
            return false;
        }

        if (!MyRandom.percentTrue(getIntProperty(AiProps.HOLD_LAND_DROP_FOR_MAIN2_IF_UNUSED))) {
            // check against the chance specified in the profile
            return false;
        }

        CardCollection inHand = CardLists.filter(player.getCardsIn(ZoneType.Hand), CardPredicates.NON_LANDS);
        CardCollectionView otb = player.getCardsIn(ZoneType.Battlefield);

        if (getBoolProperty(AiProps.HOLD_LAND_DROP_ONLY_IF_HAVE_OTHER_PERMS) && !otb.anyMatch(CardPredicates.NON_LANDS)) {
            return false;
        }

        // TODO: improve the detection of taplands
        boolean isTapLand = false;
        for (ReplacementEffect repl : landToPlay.getReplacementEffects()) {
            if (repl.getParamOrDefault("Description", "").equals("CARDNAME enters tapped.")) {
                isTapLand = true;
            }
        }

        int totalCMCInHand = Aggregates.sum(inHand, Card::getCMC);
        int minCMCInHand = Aggregates.min(inHand, Card::getCMC);
        if (minCMCInHand == Integer.MAX_VALUE)
            minCMCInHand = 0;
        int predictedMana = getAvailableManaEstimate(player, true);

        boolean canCastWithLandDrop = (predictedMana + 1 >= minCMCInHand) && minCMCInHand > 0 && !isTapLand;
        boolean cantCastAnythingNow = predictedMana < minCMCInHand;

        boolean hasRelevantAbsOTB = otb.anyMatch(card -> {
            boolean isTapLand1 = false;
            for (ReplacementEffect repl : card.getReplacementEffects()) {
                // TODO: improve the detection of taplands
                if (repl.getParamOrDefault("Description", "").equals("CARDNAME enters tapped.")) {
                    isTapLand1 = true;
                }
            }

            for (SpellAbility sa : card.getSpellAbilities()) {
                if (sa.isAbility()
                        && sa.getPayCosts().getCostMana() != null
                        && sa.getPayCosts().getCostMana().getMana().getCMC() > 0
                        && (!sa.getPayCosts().hasTapCost() || !isTapLand1)
                        && (!sa.hasParam("ActivationZone") || sa.getParam("ActivationZone").contains("Battlefield"))) {
                    return true;
                }
            }
            return false;
        });

        boolean hasLandBasedEffect = otb.anyMatch(card -> {
            for (Trigger t : card.getTriggers()) {
                Map<String, String> params = t.getMapParams();
                if ("ChangesZone".equals(params.get("Mode"))
                        && params.containsKey("ValidCard")
                        && (!params.containsKey("AILogic") || !params.get("AILogic").equals("SafeToHold"))
                        && !params.get("ValidCard").contains("nonLand")
                        && ((params.get("ValidCard").contains("Land")) || (params.get("ValidCard").contains("Permanent")))
                        && "Battlefield".equals(params.get("Destination"))) {
                    // Landfall and other similar triggers
                    return true;
                }
            }
            for (String sv : card.getSVars().keySet()) {
                String varValue = card.getSVar(sv);
                if (varValue.equals("Count$Domain")) {
                    for (String type : landToPlay.getType().getLandTypes()) {
                        if (CardType.isABasicLandType(type) && CardLists.getType(otb, type).isEmpty()) {
                            return true;
                        }
                    }
                }
                if (varValue.startsWith("Count$Valid") || sv.equals("BuffedBy")) {
                    if (varValue.contains("Land") || varValue.contains("Plains") || varValue.contains("Forest")
                            || varValue.contains("Mountain") || varValue.contains("Island") || varValue.contains("Swamp")
                            || varValue.contains("Wastes")) {
                        // In presence of various cards that get buffs like "equal to the number of lands you control",
                        // safer for our AI model to just play the land earlier rather than make a blunder
                        return true;
                    }
                }
            }
            return false;
        });

        // TODO: add prediction for effects that will untap a tapland as it enters the battlefield
        if (!canCastWithLandDrop && cantCastAnythingNow && !hasLandBasedEffect && (!hasRelevantAbsOTB || isTapLand)) {
            // Hopefully there's not much to do with the extra mana immediately, can wait for Main 2
            return true;
        }
        if ((predictedMana <= totalCMCInHand && canCastWithLandDrop) || (hasRelevantAbsOTB && !isTapLand) || hasLandBasedEffect) {
            // Might need an extra land to cast something, or for some kind of an ETB ability with a cost or an
            // alternative cost (if we cast it in Main 1), or to use an activated ability on the battlefield
            return false;
        }

        // TODO needed to pay propaganda

        return true;
    }

    /**
     * Hexmage's impending line is a narrow, deliberate response, not an ordinary value trade.
     * Once the normal AI rules approve the activation and choose the impending permanent, do not
     * let candidate pruning or FlatMC choose to pass instead.
     */
    private SpellAbility sureHexmageImpending(final List<SpellAbility> candidates) {
        for (final SpellAbility sa : candidates) {
            final Card source = sa.getHostCard();
            if (source == null || !"Vampire Hexmage".equals(source.getName())
                    || !source.isInZone(ZoneType.Battlefield) || sa.isSkip()
                    || sa.getApi() != ApiType.RemoveCounter || !"All".equals(sa.getParam("CounterType"))
                    || !sa.usesTargeting() || !ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts())) {
                continue;
            }

            sa.setActivatingPlayer(player);
            sa.resetTargets();
            final Card impending = CountersRemoveAi.worthwhileOwnTarget(player, sa);
            if (!CountersRemoveAi.isImpendingPermanent(impending)) {
                continue;
            }

            // Reuse the complete AI approval path: timing, target selection, costs and card-specific restrictions.
            final AiPlayDecision decision = canPlaySa(sa);
            if (decision == AiPlayDecision.WillPlay && sa.getTargets().getFirstTargetedCard() == impending) {
                return sa;
            }
            sa.resetTargets();
        }
        return null;
    }

    /**
     * Do not let the ordinary ability picker undo the post-block decision: sacrificing a blocker is harmful when
     * its block also kills the attacker, or when it would let a trampler deal damage to the defending player.
     * A full Fog is the exception because it prevents all combat damage, not merely a fixed amount.
     */
    private boolean shouldHoldSelfSacrificeForDeclaredBlock(final SpellAbility sa) {
        if (sa == null || !ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts())
                || !game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return false;
        }
        final Card blocker = sa.getHostCard();
        final Combat combat = game.getCombat();
        if (blocker == null || combat == null) {
            return false;
        }
        final List<Card> attackers = combat.getAttackersBlockedBy(blocker);
        if (attackers.isEmpty() || ComputerUtilCost.preventsCombatDamage(sa)) {
            return false;
        }
        for (final Card attacker : attackers) {
            if (ComputerUtilCombat.attackerWouldBeDestroyed(player, attacker, combat)
                    || attacker.hasKeyword(Keyword.TRAMPLE)) {
                return true;
            }
        }
        return blocker.hasKeyword(Keyword.BANDING);
    }

    /**
     * Give a blocker that is going to die an early chance to use a worthwhile activated ability.
     * The normal ability AI remains the authority on whether the effect is useful and payable;
     * self-sacrifice still preserves profitable trades and avoids giving attackers trample damage.
     */
    private SpellAbility choosePostBlockValueAbility(final List<SpellAbility> candidates) {
        final Combat combat = game.getCombat();
        if (combat == null || !game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)
                || !game.getStack().isEmpty() || candidates == null || candidates.isEmpty()) {
            return null;
        }

        for (final Card blocker : combat.getAllBlockers()) {
            if (!player.equals(blocker.getController()) || !blocker.isCreature()
                    || !ComputerUtil.predictCreatureWillDieThisTurn(player, blocker, null, false)) {
                continue;
            }
            for (final SpellAbility sa : candidates) {
                if (sa.getHostCard() != blocker || !sa.isActivatedAbility() || sa.isManaAbility() || sa.isSkip()) {
                    continue;
                }
                // A self-sacrifice must not throw away a profitable block or let trample through.
                // A real Fog is the exception; a small damage shield is not enough against trample.
                if (ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts())
                        && (ComputerUtilCombat.willOpposingCreatureDieInCombat(player, blocker, combat)
                        || (ComputerUtilCombat.isDangerousToSacInCombat(player, blocker, combat)
                        && !ComputerUtilCost.preventsCombatDamage(sa)))) {
                    continue;
                }
                sa.setActivatingPlayer(player);
                if (canPlaySa(sa) == AiPlayDecision.WillPlay) {
                    return sa;
                }
            }
        }
        return null;
    }

    private SpellAbility getSpellAbilityToPlay() {
        if (skipped != null) {
            //FIXME: this is for failed SA to skip temporarily, don't know why AI computation for mana fails, maybe due to auto mana compute?
            for (SpellAbility sa : skipped) {
                //System.out.println("Unskip: " + sa.toString() + " (" +  sa.getHostCard().getName() + ").");
                sa.setSkip(false);
            }
        }
        CardCollection cards = ComputerUtilAbility.getAvailableCards(game, player);
        cards = ComputerUtilCard.dedupeCards(cards);
        List<SpellAbility> saList = Lists.newArrayList();

        SpellAbility top = null;
        if (!game.getStack().isEmpty()) {
            top = game.getStack().peekAbility();
        }
        final boolean topOwnedByAI = top != null && top.getActivatingPlayer().equals(player);

        if (topOwnedByAI && flatMonteCarloActive()) {
            // Stiflenought: the AI's own "sacrifice it unless" trigger is answered with Stifle, which nothing else would do
            final SpellAbility stifle = StifleCombo.stifleOwnTrigger(player, top);
            if (stifle != null) {
                return stifle;
            }
            if (stormSolver != null && stormSolver.expectsResponse(player)) {
                // a line of the tutor storm solver answers its own spell (Lion's Eye Diamond with Infernal Tutor on the stack)
                final SpellAbility response = stormSolver.next(player, deckPlan(player).combos);
                if (response != null) {
                    return response;
                }
            }
            // Basalt Monolith with Rings of Brighthearth: the Monolith taps again with its own untap on the stack
            final SpellAbility ringsTap = forge.ai.simulation.StackLoops.response(player, top,
                    ComputerUtilAbility.getSpellAbilities(cards, player), this::loopApproved);
            if (ringsTap != null) {
                return ringsTap;
            }
            // Thassa's Oracle trigger on the stack: Demonic Consultation exiles the library in response, the Oracle wins
            final SpellAbility consultation = ConsultationWin.response(player);
            if (consultation != null) {
                return consultation;
            }
            // Breakthrough on the stack: Lion's Eye Diamond puts the dredgers into the graveyard before the four draws
            final SpellAbility diamond = DredgeLine.response(player, deckPlan(player).combos);
            if (diamond != null) {
                return diamond;
            }
        }

        // Must respond: cases where the AI should respond to its own triggers or other abilities (need to add negative stuff to be countered here)
        boolean mustRespond = false;
        if (top != null) {
            mustRespond = top.hasParam("AIRespondsToOwnAbility"); // Forced combos (currently defined for Sensei's Divining Top)
            mustRespond |= top.isTrigger() && top.getTrigger().isKeyword(Keyword.EVOKE); // Evoke sacrifice trigger
        }
        // the response is for the evoked creature, not another one of it (#13091): whichever of its triggers is on top
        final Set<String> evokedOnStack = evokedCardNamesOnStack();
        if (topOwnedByAI) {
            // AI's own spell: should probably let my stuff resolve first, but may want to copy the SA or respond to it
            // in a scripted timed fashion.

            if (!mustRespond) {
                saList = ComputerUtilAbility.getSpellAbilities(cards, player); // get the SA list early to check for copy SAs
                if (ComputerUtilAbility.getFirstCopySASpell(saList) == null) {
                    // Nothing to copy the spell with, so do nothing.
                    return null;
                }
            }
        }

        // Monte Carlo on the opponent's turn (or in response to their spell): then the heuristic counter is only one of
        // the candidates, to be compared with passing and with what else the AI could do with the mana.
        final FlatMonteCarloPicker.Mode reactiveMode = reactiveMonteCarloMode(mustRespond);
        SpellAbility heuristicCounter = null;
        if (!game.getStack().isEmpty()) {
            SpellAbility counter = chooseCounterSpell(getPlayableCounters(cards));
            if (counter != null && reactiveMode == null) return counter;
            heuristicCounter = counter;

            SpellAbility counterETB = chooseSpellAbilityToPlayFromList(getPossibleETBCounters(), false);
            if (counterETB != null)
                return counterETB;
        }

        if (saList.isEmpty()) {
            saList = ComputerUtilAbility.getSpellAbilities(cards, player);
        }
        if (!evokedOnStack.isEmpty()) {
            // a second Solitude cast while the triggers of the first are on the stack: let them resolve and look again
            saList.removeIf(sa -> sa.isSpell() && sa.getHostCard() != null && evokedOnStack.contains(sa.getHostCard().getName()));
        }

        final SpellAbility hexmage = sureHexmageImpending(saList);
        if (hexmage != null) {
            return hexmage;
        }

        // Let a dying blocker cash in a useful ability before candidate pruning or FlatMC can pass priority.
        final SpellAbility postBlockValue = choosePostBlockValueAbility(saList);
        if (postBlockValue != null) {
            return postBlockValue;
        }
        // A lethal Valakut line is a deterministic win; do not let deck-removal heuristics hide Scapeshift.
        for (final SpellAbility candidate : saList) {
            final Card host = candidate.getHostCard();
            if (host != null && "Scapeshift".equals(host.getName()) && RampPlan.valakutAccessible(player)
                    && RampPlan.scapeshiftLethal(player)) {
                candidate.setActivatingPlayer(player);
                // the lethal line is not a reason to try a cast the mana cannot pay: {2}{G}{G} with the Forests tapped, or no
                // untapped land at all, failed 60 times in one sweep ("Didn't find what to pay for {G}")
                if (!hasFailedToCast(candidate) && ComputerUtilMana.canPayManaCost(candidate, player, 0, false)
                        && canPlaySa(candidate) == AiPlayDecision.WillPlay) {
                    return candidate;
                }
            }
        }

        // pieces of the deck's combos stay in the list even when the script says AI:RemoveDeck:All:
        // Flat MC compares them with rollouts, the heuristics still decide for every other card
        // Every other card marked AI:RemoveDeck:All stays in the list too, for Flat MC alone: see isFlatMcOnlyPlay
        final boolean flatMc = flatMonteCarloActive();
        saList.removeIf(spellAbility -> {
            if (spellAbility.isLandAbility()) {
                return true;
            }
            final Card h = spellAbility.getHostCard();
            return h != null && ((ComputerUtilCard.isCardRemAIDeck(h) && !flatMc
                    && !("Scapeshift".equals(h.getName()) && RampPlan.valakutAccessible(player) && RampPlan.scapeshiftLethal(player)))
                    || ("Scapeshift".equals(h.getName()) && RampPlan.scapeshiftMustWait(player))
                    || (ComboAssembly.deadOnArrival(player, spellAbility) && vetoed(spellAbility, "dead-on-arrival"))
                    || (flatMc && LoopRunner.held(player, spellAbility) && vetoed(spellAbility, "held-for-loop"))
                    || (flatMc && SurpriseEntry.isEntryAbility(spellAbility) && !SurpriseEntry.offered(player, spellAbility))
                    || (flatMc && FlatMonteCarloPicker.needlessTrick(player, spellAbility))
                    || (flatMc && SpecialActions.waitsForCombat(player, spellAbility) && vetoed(spellAbility, "waits-for-combat"))
                    // an equip is an investment: it does not take the mana of a creature that could be cast instead
                    || (flatMc && spellAbility.isEquip() && !FlatMonteCarloPicker.sparesMana(player, spellAbility))
                    // the upkeep is for a forecast ability, if its cost costs nothing the first main phase needs
                    || (flatMc && Forecast.beforeOwnMain(player)
                        && !(Forecast.isForecast(spellAbility) && Forecast.worthIt(player, spellAbility)))
                    || (flatMc && FlatMonteCarloPicker.isOtherZonePlay(spellAbility)
                    && !FlatMonteCarloPicker.sparesMana(player, spellAbility)));
        });
        //removed skipped SA
        skipped = saList.stream().filter(SpellAbility::isSkip).collect(Collectors.toList());
        if (!skipped.isEmpty())
            saList.removeAll(skipped);

        if (flatMc) {
            final SpellAbility vault = VaultLoop.sureCast(player, saList);
            if (vault != null) {
                return vault; // Time Vault and what untaps it: an extra turn every turn, no rollouts needed
            }
            final SpellAbility oracle = ConsultationWin.sureCast(player, saList);
            if (oracle != null) {
                return oracle; // Thassa's Oracle with Demonic Consultation in hand: cast it, the Consultation answers its trigger
            }
            final SpellAbility pileDraw = DoomsdayPile.sureDraw(player, saList);
            if (pileDraw != null && !hasFailedToCast(pileDraw)) {
                return pileDraw; // Doomsday has cut the library: draw through the pile to the Oracle
            }
            final SpellAbility will = WillReplay.sureCast(player, saList);
            if (will != null) {
                return will; // Yawgmoth's Will with Time Walk, a Mox or Black Lotus in the graveyard
            }
            final SpellAbility orchard = OathTiming.sureCast(player);
            if (orchard != null) {
                return orchard; // Oath of Druids: the opponent is given a creature at its end step so that the upkeep trigger works
            }
            final SpellAbility dreadReturn = DreadReturnWin.sureCast(player, saList);
            if (dreadReturn != null) {
                return dreadReturn; // Oops! All Spells: the flashback of Dread Return brings the Oracle back to an empty library
            }
            final SpellAbility donateFinish = DonateCombo.sureFinish(player, saList);
            if (donateFinish != null) {
                if (!hasFailedToCast(donateFinish)) {
                    lastFlatMcResult = null;
                    return donateFinish; // Removing donated Illusions now makes the only opponent lose 20 life.
                }
                for (SpellAbility ability = donateFinish; ability != null; ability = ability.getSubAbility()) {
                    ability.resetTargets();
                }
                if (donateFinish.costHasManaX()) {
                    donateFinish.setXManaCostPaid(null);
                }
            }
            final SpellAbility loop = LoopRunner.next(player, saList, this::loopApproved);
            if (loop != null) {
                VetoLog.note(player, "loop-play " + loop.getHostCard().getName());
                return loop; // a loop of the combo list is on the table: one more round of it
            }
            // the loop declined its finishers this time: they are for the turn that wins, not for a draw or a mill that falls short
            saList.removeIf(sa -> LoopRunner.keptForTheLoop(player, sa));
            final SpellAbility finish = ComboAssembly.finish(player, saList, this::assemblyApproved);
            if (finish != null) {
                return finish; // a draw that takes the opponent's whole library: they lose at their next draw
            }
            final SpellAbility assembly = ComboAssembly.next(player, saList, this::assemblyApproved);
            if (assembly != null) {
                return assembly; // a catalogued combo whose other cards are all in play or in hand: put it together
            }
        }
        if (flatMc && game.getStack().isEmpty()) {
            // Stiflenought: the Dreadnought is cast as soon as its Stifle can be paid for as well, without rollouts
            final SpellAbility blockGrant = FlatMonteCarloPicker.sureBlock(player, saList);
            if (blockGrant != null) {
                return blockGrant; // flying, reach... for the creature that blocks the attacker well: now or never
            }
            final SpellAbility evasion = FlatMonteCarloPicker.sureEvasion(player, saList);
            if (evasion != null) {
                return evasion; // menace, fear... for an attacker that the blockers would stop: the last moment before they are declared
            }
            final SpellAbility sureStifle = StifleCombo.sureCast(player, saList);
            if (sureStifle != null) {
                return sureStifle;
            }
            final SpellAbility sure = deckPlan(player).combos.sureMadnessPlay(player, saList);
            if (sure != null) {
                return sure; // safe and sure: no rollouts needed
            }
            final SpellAbility cut = deckPlan(player).combos.sureCutPlay(player, saList);
            if (cut != null) {
                return cut; // the library cut with a finisher in place: no rollouts needed
            }
            if (deckPlan(player).combos.has(ComboPlan.Kind.TUTOR_STORM)) {
                if (stormSolver == null) {
                    stormSolver = new StormSolver();
                }
                final SpellAbility solved = stormSolver.next(player, deckPlan(player).combos);
                if (solved != null) {
                    // a step that the mana cannot pay (the colour of the Diamond's mana was wrong, a land is tapped) is
                    // not cast: cast like that it failed to pay, was skipped, and the whole turn went on without it
                    solved.setActivatingPlayer(player);
                    if (solved.isManaAbility() || ComputerUtilCost.canPayCost(solved, player, false)) {
                        return solved; // a line that wins this turn was found: follow it instead of guessing
                    }
                    VetoLog.note(player, "storm-step-unpayable " + solved.getHostCard().getName());
                    stormSolver.drop();
                }
            }
        }

        if (!mustRespond && game.getStack().isEmpty()
                && (game.getPhaseHandler().is(PhaseType.UPKEEP) || game.getPhaseHandler().is(PhaseType.DRAW))) {
            // Nothing to answer in an upkeep or draw step, whoever's turn it is: a spell waits for the main phase, the attack or
            // the end step, when there is more to see (Ephemerate in its own upkeep, Kozilek's Command in the player's draw
            // step, #12930). This is checked here, for every way of choosing below: Monte Carlo only handles the AI's main
            // phases and a response, so the upkeep and the draw step were always decided by the plain heuristics. That makes it
            // apply to every AI profile, not only FlatMC. A spell that is only castable then ("cast only during your upkeep") or
            // is marked MustCastInUpkeep stays (FlatMonteCarloPicker.mustBeCastNow).
            saList.removeIf(sa -> FlatMonteCarloPicker.shouldDeferEarlySpell(player, sa));
        }

        List<SpellAbility> planarRolls = Lists.newArrayList();
        if (game.getPhaseHandler().is(PhaseType.MAIN1, player) || game.getPhaseHandler().is(PhaseType.MAIN2, player)) {
            saList.removeIf(sa -> {
                if (sa.getApi() == ApiType.RollPlanarDice && sa.hasParam("SpecialAction")) {
                    planarRolls.add(sa);
                    return true;
                }
                return false;
            });
        }

        SpellAbility chosenSa;
        lastFlatMcResult = null;
        if (reactiveMode != null) {
            chosenSa = chooseReactively(reactiveMode, saList, heuristicCounter, cards, top);
        } else if (usesFlatMonteCarlo(mustRespond)) {
            // Same heuristics as always, but keep the first few plays they approve of and let rollouts compare them.
            final FlatMonteCarloPicker.Config mcCfg = flatMonteCarloConfig();
            final boolean discover = mcCfg != null && mcCfg.discovery && mcCfg.extraCandidates > 0;
            final List<SpellAbility> extras = new ArrayList<>();
            List<SpellAbility> approved = chooseSpellAbilitiesToPlayFromList(saList, true,
                    mcCfg == null ? 1 : discover ? mcCfg.maxCandidates * 2 : mcCfg.maxCandidates, discover ? extras : null);
            approved = fuelPlaysFirst(approved, extras);
            if (discover) {
                approved = FlatMonteCarloPicker.diversify(approved, mcCfg.maxCandidates);
            }
            FlatMonteCarloStats.noteDecisionPoint(approved.size(), mcCfg == null);
            try {
                chosenSa = refineWithFlatMonteCarlo(approved, extras, mcCfg, FlatMonteCarloPicker.Mode.MAIN);
            } catch (final AITimeoutTracker.Expired e) {
                throw e;
            } catch (final RuntimeException e) {
                // Monte Carlo is a refinement: never let it break a turn, fall back to the heuristic choice.
                noteFlatMcOutcome("error");
                FlatMonteCarloStats.noteFailure("controller: " + e);
                chosenSa = approved.isEmpty() ? null : approved.get(0);
            }
        } else {
            chosenSa = chooseSpellAbilityToPlayFromList(saList, true);
        }

        if (chosenSa == null && !planarRolls.isEmpty()
                && (lastFlatMcResult == null || !lastFlatMcResult.hold)) {
            chosenSa = chooseSpellAbilityToPlayFromList(planarRolls, true);
        }

        if (topOwnedByAI && !mustRespond && chosenSa != ComputerUtilAbility.getFirstCopySASpell(saList)) {
            return null; // not planning to copy the spell and not marked as something the AI would respond to
        }

        return chosenSa;
    }

    private SpellAbility chooseSpellAbilityToPlayFromList(final List<SpellAbility> all, boolean skipCounter) {
        final List<SpellAbility> chosen = chooseSpellAbilitiesToPlayFromList(all, skipCounter, 1);
        return chosen.isEmpty() ? null : chosen.get(0);
    }

    /** Result of the last flat Monte Carlo decision (null if the last choice was made by the heuristics alone). */
    public FlatMonteCarloPicker.Result getLastFlatMonteCarloResult() {
        return lastFlatMcResult;
    }

    /**
     * Whether this priority is one Monte Carlo decides on the opponent's turn: with a spell of theirs on the stack
     * (also on the AI's own turn), when they attack, or in their end step. Null when it is not, or when Monte Carlo is
     * off. Only plain spells on the stack can be simulated, so a stack with abilities on it is left to the heuristics.
     */
    private FlatMonteCarloPicker.Mode reactiveMonteCarloMode(final boolean mustRespond) {
        if (!(flatMcOverride != null ? flatMcOverride : game.getAIFlatMonteCarlo()) || flatMcOff() || mustRespond
                || simMode != null || !getBoolProperty(AiProps.FLAT_MC_ENABLED) || !getBoolProperty(AiProps.FLAT_MC_REACTIVE)) {
            return null;
        }
        final PhaseHandler ph = game.getPhaseHandler();
        if (!game.getStack().isEmpty()) {
            boolean onlySpells = true;
            for (final SpellAbilityStackInstance si : game.getStack()) {
                onlySpells &= si.getSpellAbility().isSpell();
            }
            final SpellAbility top = game.getStack().peekAbility();
            return onlySpells && top != null && top.getActivatingPlayer() != null && top.getActivatingPlayer().isOpponentOf(player)
                    ? FlatMonteCarloPicker.Mode.RESPOND : null;
        }
        if (ph.isPlayerTurn(player)) {
            // The blockers are down and the AI has priority: the moment to pump the attacker that was blocked, or to
            // sneak something in, with the opponent unable to take back the block (see Mode.BLOCKED).
            return ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) && ph.getCombat() != null
                    && !ph.getCombat().getAttackers().isEmpty()
                    ? FlatMonteCarloPicker.Mode.BLOCKED : null;
        }
        if (ph.is(PhaseType.END_OF_TURN)
                && (game.getPlayers().size() == 2 || player.equals(game.getNextPlayerAfter(ph.getPlayerTurn())))) {
            // the rollout plays on into the AI's own next turn: with more players that is only the next turn when the
            // AI sits right after the player whose end step it is
            return FlatMonteCarloPicker.Mode.END_STEP;
        }
        if ((ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS) || ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)) && ph.getCombat() != null
                && !ph.getCombat().getAttackersOf(player).isEmpty()) {
            // after the attackers (a creature can still be put in to block) and after the blockers (a trick for the
            // creature that blocks): the opponent cannot take the attack or the blocks back
            return FlatMonteCarloPicker.Mode.RESPOND;
        }
        return null;
    }

    /**
     * Monte Carlo on the opponent's turn. The candidates are the response the heuristics would make (a counterspell,
     * removal, a trick), the other plays they approve, and discovered plays: a counterspell they rejected, card draw
     * in response to a big spell or at the end step, flash plays, bounce. Passing is always compared as well. With
     * nothing castable there is nothing to decide and no rollout is spent.
     */
    private SpellAbility chooseReactively(final FlatMonteCarloPicker.Mode mode, final List<SpellAbility> saList,
                                          final SpellAbility heuristicCounter, final CardCollection cards, final SpellAbility top) {
        final FlatMonteCarloPicker.Config cfg = flatMonteCarloConfig();
        if (cfg == null || !cfg.reactive) {
            return heuristicCounter != null ? heuristicCounter : chooseSpellAbilityToPlayFromList(saList, true);
        }
        if (mode == FlatMonteCarloPicker.Mode.END_STEP) {
            // each sample plays a whole turn on (untap, draw, main phase, combat), several times a main phase rollout
            cfg.budgetNanos *= 2;
        }
        final boolean discover = cfg.discovery && cfg.extraCandidates > 0;
        final List<SpellAbility> extras = new ArrayList<>();
        final List<SpellAbility> approved = new ArrayList<>();
        if (heuristicCounter != null) {
            approved.add(heuristicCounter);
        }
        approved.addAll(chooseSpellAbilitiesToPlayFromList(saList, true,
                discover ? cfg.maxCandidates * 2 : cfg.maxCandidates, discover ? extras : null));
        // counterspells the heuristics did not want to use are still worth a look against a big spell
        if (top != null && mode == FlatMonteCarloPicker.Mode.RESPOND) {
            // Counterspells with an alternative cost (Force of Will, Daze, Force of Negation...) are separate plays that
            // only exist once the alternative costs are expanded: the printed ones are not castable without the mana.
            final List<SpellAbility> counterBases = new ArrayList<>(getPlayableCounters(cards));
            for (final SpellAbility sa : saList) {
                if (sa.getApi() == ApiType.Counter && sa.isSpell() && !counterBases.contains(sa)) {
                    counterBases.add(sa);
                }
            }
            final List<SpellAbility> taken = new ArrayList<>(approved);
            if (heuristicCounter != null) {
                taken.add(heuristicCounter);
            }
            taken.addAll(extras);
            for (final SpellAbility counter : ComputerUtilAbility.getOriginalAndAltCostAbilities(counterBases, player)) {
                if (taken.stream().anyMatch(t -> t == counter || (t.getHostCard() == counter.getHostCard()
                        && t.getPayCosts().toString().equals(counter.getPayCosts().toString())
                        && String.valueOf(t.getDescription()).equals(String.valueOf(counter.getDescription()))))) {
                    continue;
                }
                counter.setActivatingPlayer(player);
                if (wastedCounter(counter, top)) {
                    continue; // the spell can't be countered (#13124)
                }
                // AILogic$ Never: out, unless it is one of the kinds that can be judged and discovery or a ramp deck's
                // key card asks for it (Kozilek, the Great Distortion's counter)
                final boolean guarded = GuardedAbilities.isNeverLogic(counter);
                if (guarded ? !GuardedAbilities.mayConsider(player, counter, discover) : !discover) {
                    continue; // without discovery only a ramp deck's key card gets this far
                }
                try {
                    if (counter.checkRestrictions(player) && counter.canPlay() && counter.canTargetSpellAbility(top)) {
                        // aim first: a cost that depends on the target (a discard of its mana value) cannot be checked before
                        counter.resetTargets();
                        counter.getTargets().add(top);
                        if (ComputerUtilCost.canPayCost(counter, player, false)
                                && (!guarded || GuardedAbilities.worthIt(player, counter, top))) {
                            extras.add(counter);
                        } else {
                            counter.resetTargets();
                        }
                    }
                } catch (final RuntimeException e) {
                    counter.resetTargets(); // not castable after all
                }
            }
        }
        // CounterAi refuses a spell that can't be countered, but a play it refuses can still come back as a discovery
        // (isLegalDiscovery lets CantPlayAi through): no rollout may spend a counterspell on it (#13124)
        if (top != null) {
            extras.removeIf(sa -> wastedCounter(sa, top));
            approved.removeIf(sa -> wastedCounter(sa, top));
        }
        // Card draw and selection only make sense in response to a spell or at the end step; during combat only
        // interaction is worth an instant.
        if (mode == FlatMonteCarloPicker.Mode.RESPOND && game.getStack().isEmpty()) {
            final boolean blocksDown = game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS);
            extras.removeIf(sa -> !FlatMonteCarloPicker.isInteraction(sa)
                    && !(blocksDown && FlatMonteCarloPicker.isCombatTrick(sa))
                    && !FlatMonteCarloPicker.enablesGoodBlock(player, sa) // flying/reach for the block: only now, not after the blocks
                    && !(SurpriseEntry.isEntryAbility(sa) && SurpriseEntry.offered(player, sa)));
        }
        if (mode == FlatMonteCarloPicker.Mode.RESPOND && game.getStack().isEmpty()
                && (game.getPhaseHandler().is(PhaseType.UPKEEP) || game.getPhaseHandler().is(PhaseType.DRAW))) {
            // Nothing to answer in an upkeep or draw step: an instant waits for the main phase, the attack or the end step,
            // when there is more to see (Ephemerate in its own upkeep, Kozilek's Command in the draw step)
            final Predicate<SpellAbility> tooEarly = sa -> FlatMonteCarloPicker.shouldDeferEarlySpell(player, sa);
            extras.removeIf(tooEarly);
            approved.removeIf(tooEarly);
        }
        if (mode == FlatMonteCarloPicker.Mode.BLOCKED) {
            extras.removeIf(sa -> !FlatMonteCarloPicker.isCombatTrick(sa)); // after the blocks only tricks matter
            extras.removeIf(sa -> FlatMonteCarloPicker.pointlessPump(player, sa));
            approved.removeIf(sa -> FlatMonteCarloPicker.pointlessPump(player, sa));
            approved.removeIf(FlatMonteCarloPicker::grantsBlockingKeyword); // too late to block with it
        }
        if (game.getStack().isEmpty() && (mode == FlatMonteCarloPicker.Mode.RESPOND || mode == FlatMonteCarloPicker.Mode.BLOCKED)) {
            // deathtouch, first strike, indestructible... for a creature that is not in the fight
            extras.removeIf(sa -> FlatMonteCarloPicker.pointlessKeywordTrick(player, sa));
            approved.removeIf(sa -> FlatMonteCarloPicker.pointlessKeywordTrick(player, sa));
        }
        final List<SpellAbility> shown = FlatMonteCarloPicker.diversify(approved, cfg.maxCandidates);
        FlatMonteCarloStats.noteReactivePoint(mode, shown.size() + extras.size());
        if (shown.isEmpty() && extras.isEmpty()) {
            return null; // nothing to do with this priority: pass, at no cost
        }
        try {
            final SpellAbility chosen = refineWithFlatMonteCarlo(shown, extras, cfg, mode);
            if (lastFlatMcResult != null) {
                FlatMonteCarloStats.noteReactiveResult(mode, lastFlatMcResult, shown.isEmpty() ? null : shown.get(0));
            }
            for (final SpellAbility extra : extras) {
                if (extra != chosen && extra.getApi() == ApiType.Counter) {
                    extra.resetTargets(); // aimed at the stack for the rollouts only
                }
            }
            return chosen;
        } catch (final AITimeoutTracker.Expired e) {
            throw e;
        } catch (final RuntimeException e) {
            noteFlatMcOutcome("error");
            FlatMonteCarloStats.noteFailure("reactive: " + e);
            return shown.isEmpty() ? null : shown.get(0);
        }
    }

    /**
     * A counterspell aimed at a spell that can't be countered: Sigarda cast with the mana of Delighted Halfling, a spell
     * cast with Cavern of Souls, a Carnage Tyrant. The counterspell does nothing to it, so it only gives away the card
     * (and, for Strix Serenade, a Bird to the opponent). The same test as {@link forge.ai.ability.CounterAi}.
     */
    private static boolean wastedCounter(final SpellAbility sa, final SpellAbility top) {
        return sa != null && top != null && sa.getApi() == ApiType.Counter && top.isSpell() && !top.isCounterableBy(sa);
    }

    private boolean usesFlatMonteCarlo(final boolean mustRespond) {
        if (!(flatMcOverride != null ? flatMcOverride : game.getAIFlatMonteCarlo()) || flatMcOff() || mustRespond || simMode != null
                || !getBoolProperty(AiProps.FLAT_MC_ENABLED)) {
            return false; // off, forced responses, or one of the simulation modes which do their own lookahead
        }
        final PhaseHandler ph = game.getPhaseHandler();
        // Only sorcery-timing decisions on the AI's own turn: that is where the lines to compare are, and the
        // rollout ends at the second main phase. Everything reactive stays with the heuristics (and is cheap).
        return ph.isPlayerTurn(player) && game.getStack().isEmpty()
                && (ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2));
    }

    private FlatMonteCarloPicker.Config flatMonteCarloConfig() {
        final int turn = game.getPhaseHandler().getTurn();
        if (turn != flatMcTurn) {
            flatMcTurn = turn;
            flatMcTurnSpentNanos = 0;
        }
        final FlatMonteCarloPicker.Config cfg = FlatMonteCarloPicker.Config.fromProfile(this, player);
        if (flatMcMaxOverride != null ? flatMcMaxOverride : game.getAIFlatMonteCarloMax()) {
            cfg.maximized();
        } else if (game.getAIFlatMonteCarloLite()) {
            cfg.mobileLite();
        }
        if (flatMcSlowTrips > 0) {
            // Back after a pause for slowness: a smaller search, and no look at the opponent's turn, which costs most.
            cfg.maxCandidates = Math.max(3, cfg.maxCandidates - 2 * flatMcSlowTrips);
            cfg.rolloutsPerCandidate = Math.max(2, cfg.rolloutsPerCandidate - flatMcSlowTrips);
            cfg.extraRounds = Math.min(cfg.extraRounds, 1);
            cfg.opponentLookaheadPercent = 0;
            cfg.opponentResponses = false;
        }
        final long left = cfg.turnBudgetNanos - flatMcTurnSpentNanos;
        if (left <= 0 || cfg.budgetNanos <= 0) {
            return null;
        }
        cfg.budgetNanos = Math.min(cfg.budgetNanos, left);
        return cfg;
    }

    /** Logs a play dropped from the list of candidates (see {@link VetoLog}); always true, so it chains onto a test. */
    private boolean vetoed(final SpellAbility sa, final String reason) {
        VetoLog.refused(player, sa, reason, "list");
        return true;
    }

    /**
     * Plays that Flat Monte Carlo never spends a card on (see {@link ComboGuard}): bringing back
     * a legend that is already in play and working, a second Omniscience, Show and Tell with nothing worth putting in,
     * and a cantrip while the AI is confident to win this turn or the next. Returns the reason, or null for a fine play.
     */
    private String guardProblem(final SpellAbility sa, final GameEntity aim, final boolean saveCantrips) {
        final ComboPlan plan = deckPlan(player).combos;
        final String problem = ComboGuard.problem(player, sa, aim, plan);
        if (problem != null) {
            VetoLog.refused(player, sa, problem, "guard");
            return problem;
        }
        if (saveCantrips && ComboGuard.isCantrip(sa)) {
            VetoLog.refused(player, sa, "cantrip-saved", "guard");
            return "cantrip-saved";
        }
        return null;
    }

    private SpellAbility refineWithFlatMonteCarlo(final List<SpellAbility> approvedIn, final List<SpellAbility> extras,
                                                  final FlatMonteCarloPicker.Config cfg, final FlatMonteCarloPicker.Mode mode) {
        if (approvedIn.isEmpty() && extras.isEmpty()) {
            return null;
        }
        // What the heuristics aimed each approved play at, noted before the rollouts: asking the heuristics again
        // (as the rollouts do to check a line is still approved) clears the targets of a play they turn down on the
        // dice, and the aim they gave it a moment ago is then the only record of where the play was meant to go.
        final Map<SpellAbility, GameEntity> approvedAim = new HashMap<>();
        for (final SpellAbility sa : approvedIn) {
            if (sa.usesTargeting() && sa.getTargets() != null) {
                final List<GameEntity> aimed = new ArrayList<>();
                for (final GameEntity e : sa.getTargets().getTargetEntities()) {
                    aimed.add(e);
                }
                if (aimed.size() == 1) {
                    approvedAim.put(sa, aimed.get(0));
                }
            }
        }
        // Plays that waste a card are taken out before anything is compared, the heuristics' favourite included: the
        // next play in line then stands for "what the heuristics would do". Nothing left means passing.
        final boolean saveCantrips = ComboGuard.winLikelySoon(player, deckPlan(player).combos);
        final List<SpellAbility> approved = new ArrayList<>(approvedIn.size());
        for (final SpellAbility sa : approvedIn) {
            final String problem = guardProblem(sa, approvedAim.get(sa), saveCantrips);
            if (problem == null) {
                approved.add(sa);
            } else {
                FlatMonteCarloStats.noteRejected("ComboGuard:" + problem);
            }
        }
        for (final SpellAbility sa : new ArrayList<>(extras)) {
            final String problem = guardProblem(sa, null, saveCantrips);
            if (problem != null) {
                extras.remove(sa);
                FlatMonteCarloStats.noteRejected("ComboGuard:" + problem);
            }
        }
        if (approved.isEmpty() && extras.isEmpty()) {
            return null;
        }
        if (cfg == null) { // out of budget
            return approved.isEmpty() ? null : approved.get(0); // out of budget
        }
        if (mode == FlatMonteCarloPicker.Mode.MAIN && extras.isEmpty() && approved.size() < 2
                && !FlatMonteCarloPicker.isHoldPossible(player)) {
            return approved.get(0); // nothing to compare
        }
        // The heuristics are asked again before a line is rolled out, and that can aim the play somewhere else (at the
        // legend that is already in play): such a line is not simulated, and never played either (see below).
        final FlatMonteCarloPicker.Result result = FlatMonteCarloPicker.choose(player, approved, extras, cfg,
                sa -> playDecisionStable(sa) == AiPlayDecision.WillPlay && guardProblem(sa, null, saveCantrips) == null, mode);
        lastFlatMcResult = result;
        FlatMonteCarloStats.record(result);
        flatMcTurnSpentNanos += result.elapsedNanos;
        noteFlatMcOutcome(result.reason);
        if (result.hold) {
            return null; // pass priority with the mana still available
        }
        if (result.choice != null && result.choice.isSpell() && result.choice.getHostCard() != null) {
            // a permanent without targets that pays off for the chosen spell (Up the Beanstalk draws for one of mana
            // value 5 or more) comes first when the mana covers both, whether or not the heuristics approved it (#4278)
            final int mana = ComputerUtilMana.getAvailableManaEstimate(player);
            final List<SpellAbility> pool = new ArrayList<>(approved);
            pool.addAll(extras);
            for (final SpellAbility sa : pool) {
                if (sa != result.choice && sa.isSpell() && sa.getHostCard() != null && !sa.usesTargeting()
                        && ComputerUtilAbility.paysOffFor(sa, result.choice)
                        && sa.getHostCard().getCMC() + result.choice.getHostCard().getCMC() <= mana
                        && guardProblem(sa, null, saveCantrips) == null) {
                    sa.setActivatingPlayer(player);
                    return sa;
                }
            }
        }
        if (extras.contains(result.choice)) {
            // A discovered play: the heuristics never approved it, so there is nothing for them to re-check. Make sure
            // it is still aimed where the rollouts liked it, and that it is still legal and payable in the real game.
            if (result.target != null && !FlatMonteCarloPicker.applyTarget(result.choice, result.target)) {
                return approved.isEmpty() ? null : approved.get(0);
            }
            if (guardProblem(result.choice, null, saveCantrips) != null || !isStillCastable(result.choice)) {
                return approved.isEmpty() ? null : approved.get(0);
            }
            return result.choice;
        }
        // Whatever was evaluated afterwards may have disturbed the targets of the chosen play: set them up again, and
        // fall back to the other approved plays in heuristic order if the heuristics no longer like it.
        final List<SpellAbility> order = new ArrayList<>();
        // a permanent that pays off for the chosen spell (Up the Beanstalk draws for a spell of mana value 5 or more) goes
        // first when the mana covers both: cast after the spell it only misses the card (#4278)
        final int manaNow = ComputerUtilMana.getAvailableManaEstimate(player);
        for (final SpellAbility sa : approved) {
            if (sa != result.choice && sa.isSpell() && sa.getHostCard() != null && result.choice.isSpell()
                    && ComputerUtilAbility.paysOffFor(sa, result.choice)
                    && sa.getHostCard().getCMC() + result.choice.getHostCard().getCMC() <= manaNow) {
                order.add(sa);
                break;
            }
        }
        order.add(result.choice);
        for (final SpellAbility sa : approved) {
            if (sa != result.choice && !order.contains(sa)) {
                order.add(sa);
            }
        }
        for (final SpellAbility sa : order) {
            // What the heuristics aimed at when they approved the play: a refusal below clears the targets again.
            GameEntity approvedTarget = null;
            int approvedTargets = 0;
            if (sa == result.choice && sa.usesTargeting() && approvedAim.containsKey(sa)) {
                approvedTarget = approvedAim.get(sa);
                approvedTargets = 1;
            } else if (sa == result.choice && sa.usesTargeting() && sa.getTargets() != null) {
                for (final GameEntity e : sa.getTargets().getTargetEntities()) {
                    approvedTarget = e;
                    approvedTargets++;
                }
            }
            final boolean willPlay = playDecisionStable(sa) == AiPlayDecision.WillPlay; // asked once: the answer can roll dice
            if (!willPlay && sa == result.choice) {
                // The heuristics are not deterministic (several of them roll dice, some remember what they planned) and
                // said yes a moment ago when they approved this play, and the rollouts confirmed it: Monte Carlo's
                // verdict stands, aimed where it was (a single target, still legal) if the play aims at all.
                final boolean aimOk = !sa.usesTargeting()
                        || (result.target == null && approvedTargets == 1 && FlatMonteCarloPicker.applyTarget(sa, approvedTarget));
                if (aimOk && isStillCastable(sa) && guardProblem(sa, null, saveCantrips) == null) {
                    return sa;
                }
            }
            if (willPlay) {
                if (sa == result.choice && result.target != null && !FlatMonteCarloPicker.applyTarget(sa, result.target)
                        && playDecisionStable(sa) != AiPlayDecision.WillPlay) {
                    continue; // the other target is no longer legal and the heuristics gave the play up as well
                }
                if (guardProblem(sa, null, saveCantrips) != null && !reaimedWithoutProblem(sa, saveCantrips)) {
                    FlatMonteCarloStats.noteRejected("ComboGuard:late");
                    continue; // the heuristics aimed it at the legend that is already in play, and nothing else will do
                }
                return sa;
            }
        }
        return null;
    }

    /** Another target for a play the heuristics aimed at a legend the AI already has: the first one the guard accepts. */
    private boolean reaimedWithoutProblem(final SpellAbility sa, final boolean saveCantrips) {
        for (final GameObject target : FlatMonteCarloPicker.alternativeTargets(player, sa, 3)) {
            if (FlatMonteCarloPicker.applyTarget(sa, target) && guardProblem(sa, null, saveCantrips) == null) {
                return true;
            }
        }
        return false;
    }

    /** Forces Monte Carlo on or off for this player only (null: follow the game setting). Used for A/B comparisons. */
    public void setFlatMonteCarloOverride(final Boolean enabled) {
        flatMcOverride = enabled;
    }

    private Boolean flatMcAttackOverride;

    /** Mulligans and bottoms cards by the deck plan: asked for in the profile, or part of maximum strength. */
    public boolean useSmartMulligan() {
        return getBoolProperty(AiProps.FLAT_MC_MULLIGAN)
                || isFlatMonteCarloMax() && (flatMcOverride != null ? flatMcOverride : game.getAIFlatMonteCarlo());
    }

    /** Maximum strength (desktop matches): the attack search and broad discovery are part of it. */
    private boolean isFlatMonteCarloMax() {
        return flatMcMaxOverride != null ? flatMcMaxOverride : game.getAIFlatMonteCarloMax();
    }

    /** Phone and tablet matches: the attack search is part of it too, within the small time limits. */
    private boolean isFlatMonteCarloLite() {
        return game.getAIFlatMonteCarloLite();
    }

    /** Forces the attack search on or off for this player; null follows the profile (FLAT_MC_ATTACK). */
    public void setFlatMonteCarloAttackOverride(final Boolean enabled) {
        flatMcAttackOverride = enabled;
    }

    /** Forces maximum strength on or off for this player; null follows the game (on for desktop matches). */
    public void setFlatMonteCarloMaxOverride(final Boolean enabled) {
        flatMcMaxOverride = enabled;
    }

    void noteFlatMcOutcome(final String reason) {
        if ("error".equals(reason)) {
            if (++flatMcErrors >= 3) {
                flatMcTripped = true;
            }
        } else if ("too-slow".equals(reason) || "no-time".equals(reason)) {
            if (++flatMcSlowStreak >= 4) {
                // This device could not afford two rollouts per decision just now. A phone has hiccups (a garbage
                // collection, another app), so sit out a few turns and come back with a smaller search; only a device
                // that keeps failing stays off for the game.
                flatMcSlowStreak = 0;
                flatMcGoodStreak = 0;
                // Slowness never switches Monte Carlo off for good: each further failure pauses it a little longer
                // (3, 6, then 9 turns) and shrinks the search further, and a run of good decisions earns the size back.
                flatMcSlowTrips = Math.min(flatMcSlowTrips + 1, FLAT_MC_MAX_SLOW_TRIPS);
                flatMcPausedUntilTurn = game.getPhaseHandler().getTurn() + FLAT_MC_PAUSE_TURNS * flatMcSlowTrips;
            }
        } else {
            flatMcSlowStreak = 0;
            if (flatMcSlowTrips > 0 && ++flatMcGoodStreak >= FLAT_MC_RECOVER_DECISIONS) {
                flatMcGoodStreak = 0;
                flatMcSlowTrips--;
            }
        }
    }

    /** Monte Carlo is off for this player: tripped by errors, or paused after slowness. */
    private boolean flatMcOff() {
        return flatMcTripped || game.getPhaseHandler().getTurn() < flatMcPausedUntilTurn;
    }

    private DeckPlan flatMcDeckPlan;

    /** What the deck is for, worked out once from the whole list and kept for the game; see {@link DeckPlan}. */
    public DeckPlan deckPlan(final Player p) {
        if (flatMcDeckPlan == null) {
            flatMcDeckPlan = DeckPlan.forSetting(getProperty(AiProps.FLAT_MC_DECK_PLAN), p);
            if (flatMcDeckPlan.archetype != DeckPlan.Archetype.MIDRANGE || !flatMcDeckPlan.combos.isEmpty()) {
                FlatMonteCarloStats.notePlan(flatMcDeckPlan.toString());
            }
            for (final ComboPlan.Combo combo : flatMcDeckPlan.combos.getCombos()) {
                FlatMonteCarloStats.notePlan("combo:" + combo.kind);
            }
        }
        return flatMcDeckPlan;
    }

    /**
     * For a deck built around the graveyard (Living End and its kin, reanimator) the plays that put cards there on
     * purpose (cycling, discard and looting) come first: they are what the combo needs before anything else, and a
     * creature-first ordering would bury them. Fuel plays the heuristics turned down are brought in from the extras.
     * Other decks, and decks whose payoff is gone, get the list back unchanged.
     */
    private List<SpellAbility> fuelPlaysFirst(final List<SpellAbility> approved, final List<SpellAbility> extras) {
        final ComboPlan combos = deckPlan(player).combos;
        if (combos.isEmpty() || !combos.fuelFirst(player)) {
            return approved;
        }
        final List<SpellAbility> fuel = new ArrayList<>();
        final List<SpellAbility> rest = new ArrayList<>();
        for (final SpellAbility sa : approved) {
            (combos.isFuelPlay(sa) ? fuel : rest).add(sa);
        }
        for (final SpellAbility sa : new ArrayList<>(extras)) {
            if (combos.isFuelPlay(sa) && !fuel.contains(sa)) {
                fuel.add(sa);
                extras.remove(sa);
            }
        }
        if (fuel.isEmpty()) {
            return approved;
        }
        fuel.addAll(rest);
        return fuel;
    }

    /** True once Monte Carlo has switched itself off for this player (repeated errors or slowness). */
    public boolean isFlatMonteCarloTripped() {
        return flatMcOff();
    }

    /**
     * A play the heuristics turned down that Monte Carlo may still compare: it is of a strategic kind and can really
     * be cast or activated right now (timing, restrictions and cost), so the only thing against it is the heuristics'
     * rule of thumb. Nothing is decided here; rollouts judge it against the alternatives.
     */
    /**
     * A play of a card marked AI:RemoveDeck:All that is not a piece of the deck's combos or a tutor with a find: the
     * heuristics cannot play it well, so they never approve it, but with rollouts to check what it really does it may
     * be offered as a discovered play (Parallax Wave's exile ability, the Wave itself). Only while Flat MC is on.
     */
    public boolean isFlatMcOnlyPlay(final SpellAbility sa) {
        final Card h = sa == null ? null : sa.getHostCard();
        return h != null && ComputerUtilCard.isCardRemAIDeck(h) && flatMonteCarloActive()
                && !deckPlan(player).combos.isKeyCard(h) && !TutorPlan.hasPlanTarget(player, sa);
    }

    /**
     * A mana rock or mana creature marked AI:RemoveDeck:All (Springleaf Drum): the heuristics never cast it, and
     * without broad discovery nothing else would either, so it is always offered to the rollouts, which decide.
     */
    private boolean isRemoveDeckManaPermanent(final SpellAbility sa) {
        final Card h = sa.getHostCard();
        return h != null && sa.isSpell() && h.isPermanent() && !h.isLand() && ComputerUtilCard.isCardRemAIDeck(h)
                && !h.getManaAbilities().isEmpty();
    }

    /**
     * A cost-reduction permanent marked AI:RemoveDeck:All or :Random (Sapphire Medallion, for example): the heuristic may omit it,
     * but FlatMC should still compare deploying it when it can make a catalogued setup safer or cheaper.
     */
    boolean isRemoveDeckCostReductionPermanent(final SpellAbility sa) {
        final Card h = sa == null ? null : sa.getHostCard();
        // CardAiHints keeps the All and Random deck-removal flags separately; include both for this narrow exception.
        if (h == null || !sa.isSpell() || !h.isPermanent() || h.isLand()
            || !(ComputerUtilCard.isCardRemAIDeck(h) || ComputerUtilCard.isCardRemRandomDeck(h))) {
            return false;
        }
        for (final StaticAbility ability : h.getStaticAbilities()) {
            final String activator = ability.getParam("Activator");
            final String valid = ability.getParam("ValidCard");
            if (ability.getMode().contains(StaticAbilityMode.ReduceCost)
                && (activator == null || "You".equals(activator) || "Any".equals(activator))
                && (valid == null || !valid.contains("OppCtrl"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether this ability moves a card from its controller's hand onto the battlefield.
     * These hidden-origin ChangeZone abilities need an eligible card in hand (Aether Vial,
     * Quicksilver Amulet, Belbe's Portal, Elvish Piper, and similar effects).
     */
    private static boolean isHandToBattlefieldChangeZone(final SpellAbility sa) {
        for (SpellAbility current = sa; current != null; current = current.getSubAbility()) {
            if (current.getApi() == ApiType.ChangeZone && current.hasParam("Origin")
                && ZoneType.listValueOf(current.getParam("Origin")).contains(ZoneType.Hand)
                && ZoneType.Battlefield.toString().equals(current.getParam("Destination"))) {
                return true;
            }
        }
        return false;
    }

    boolean isLegalDiscovery(final SpellAbility sa, final AiPlayDecision opinion) {
        if (sa == null) {
            return false;
        }

        sa.setActivatingPlayer(player);
        if (sa.isEquip()) {
            return false; // Equipment activation and target choice must come from AttachAi, not broad MC discovery.
        }

        if (!ComputerUtilCost.canPaySourceStateCost(sa, player)) {
            return false; // a tapped or summoning-sick source cannot pay its own {T}, whatever the heuristics said of the ability
        }

        if (!sa.checkRestrictions(player)) {
            return false;
        }

        if (isFlashPermanentOnOwnTurn(sa)) {
            return false;
        }
        if (opinion == AiPlayDecision.BadEtbEffects && sa.isSpell() && hasTargetedEtb(sa.getHostCard())) {
            return false; // an exile or removal on entering with nothing worth aiming at: the heuristics found no target
        }

        if (forge.ai.ability.ChangeZoneAi.onlyReturnsCreaturesThatDie(player, sa)) {
            return false; // Persist with nothing but 1/1s to return: the rollouts like the trigger, the card is still wasted
        }

        if (!forge.ai.ability.UntapAi.worthUntapping(player, sa)) {
            return false; // Sleep-Cursed Faerie untapped itself in response to any spell: the rollouts cannot see the wasted mana
        }

        if (GuardedAbilities.isNeverLogic(sa) && !GuardedAbilities.mayConsider(player, sa, true)) {
            return false; // the script says the AI never plays it, and nothing makes an exception
        }
        // ChangeZoneAi rejects a hidden-origin activation when no eligible card is in hand.
        // Broad discovery must not add it back just because the activation cost itself is payable.
        // Stoneforge Mystic and the like (an eligible card is in hand, see isCheatFromHand) are the exception: the rollouts
        // judge what the card is worth in play, the heuristics' "can't play" is about the ability, not the card.
        if (isHandToBattlefieldChangeZone(sa) && !FlatMonteCarloPicker.isCheatFromHand(sa)
                && (opinion == AiPlayDecision.CantPlayAi || opinion == AiPlayDecision.MissingNeededCards)) {
            return false;
        }
        switch (opinion) {
            case CantPlaySa, CantAfford, CantAffordX, StopRunawayActivations, TimingRestrictions,
                    WouldDestroyLegend, WouldBecomeZeroToughnessCreature, WouldBeRecast:
                return false; // WouldBeRecast: the player casts the bounced spell again, the rollouts do not see that
            default:
                break;
        }
        if (TimedAbilityGuard.isTimed(sa) && !opinion.willingToPlay()) {
            // a manland, crew, saddle or station is only worth its cost at one moment of the turn, and the heuristics
            // know which: their "not now" is final, and the rollouts cannot see the waste (nothing in the score)
            return false;
        }
        // only where the planner can tell: it needs to know what is fetched before anything has been sacrificed
        final String upgradeGoal = sa.getParamOrDefault("ChangeType", sa.getParam("Type"));
        if (sa.getParamOrDefault("AILogic", "").startsWith("SacAndUpgrade")
                && upgradeGoal != null && !upgradeGoal.contains("Sacrificed") // not Pyre of Heroes
                && !forge.ai.ability.ChangeZoneAi.planSacAndUpgrade(player, sa)) {
            return false; // Repurposing Bay: nothing to sacrifice leads to a card in the library
        }
        final String problem = ActivationGuard.problem(player, sa) != null ? ActivationGuard.problem(player, sa)
                : ActivationGuard.spellProblem(player, sa);
        if (problem != null && !("valuable-sacrifice".equals(problem) && deckPlan(player).combos.isKeyCard(sa.getHostCard()))) {
            VetoLog.refused(player, sa, problem, "discovery");
            return false; // nothing to act on: a discovered tap or mana for no effect (Oran-Rief with no new green creature)
        }
        if (FlatMonteCarloPicker.comparesWithUnspentMana(sa) && FlatMonteCarloPicker.unspentManaTarget(player, sa) == null) {
            return false; // Glissa Sunseeker: no opposing target matches the pool, so the ability would do nothing
        }
        final Card host = sa.getHostCard();
        final ComboPlan combos = deckPlan(player).combos;
        final PhaseHandler discoveryPhase = game.getPhaseHandler();
        final boolean afterBlocks = discoveryPhase.is(PhaseType.COMBAT_DECLARE_BLOCKERS);
        if (!FlatMonteCarloPicker.isDiscoverable(sa, getBoolProperty(AiProps.FLAT_MC_BROAD_DISCOVERY) || isFlatMonteCarloMax())
                && !(afterBlocks && FlatMonteCarloPicker.isCombatTrick(sa))
                && !FlatMonteCarloPicker.enablesGoodBlock(player, sa)
                && !FlatMonteCarloPicker.enablesEvasion(player, sa)
                && !FlatMonteCarloPicker.isSavingPlay(player, sa)
                && !isRemoveDeckManaPermanent(sa)
                && !isRemoveDeckCostReductionPermanent(sa)
                && !combos.isFuelPlay(sa)
                && !(host != null && ComputerUtilCard.isCardRemAIDeck(host) && combos.isKeyCard(host))
                && !TutorPlan.hasUse(player, sa)
                && !(flatMonteCarloActive() && (SpecialActions.isDiscoverable(player, sa)
                || HandAbilities.isDiscoverable(player, sa)))) {
            return false; // a tutor with something to find is a play for the rollouts to weigh, in every mode
        }
        try {
            return sa.canPlay() && ComputerUtilCost.canPayCost(sa, player, false);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    boolean isStillCastable(final SpellAbility sa) {
        sa.setActivatingPlayer(player);
        try {
            return sa.checkRestrictions(player) && sa.canPlay() && ComputerUtilCost.canPayCost(sa, player, false);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /**
     * Like {@link #playDecision} for a play the heuristics approved a moment ago: several of them roll dice, so one
     * "no" proves little. WillPlay if any of a few asks says so (which also re-aims the play's targets).
     */
    private AiPlayDecision playDecisionStable(final SpellAbility sa) {
        AiPlayDecision decision = playDecision(sa);
        for (int i = 0; i < 3 && decision != AiPlayDecision.WillPlay; i++) {
            decision = playDecision(sa);
        }
        return decision;
    }

    /** The heuristic verdict on one play, the way the spell choice loop asks for it. */
    private AiPlayDecision playDecision(final SpellAbility sa) {
        sa.setActivatingPlayer(player);
        final SpellAbility root = sa.getRootAbility();
        if (root.isSpell() || root.isTrigger() || root.isReplacementAbility()) {
            sa.setLastStateBattlefield(game.getLastStateBattlefield());
            sa.setLastStateGraveyard(game.getLastStateGraveyard());
        }
        try {
            return canPlayAndPayFor(sa);
        } finally {
            sa.clearLastState();
        }
    }

    private static final AtomicBoolean sortFallbackReported = new AtomicBoolean();

    /** The spell ability evaluator contradicted itself and a stable fallback sort was used instead; report it once per run. */
    private static void reportSortFallback(final List<SpellAbility> all) {
        if (!sortFallbackReported.compareAndSet(false, true)) {
            return; // the O(n^3) check below is only worth running once
        }
        final String assertex = ComparatorUtil.verifyTransitivity(ComputerUtilAbility.saEvaluator, all);
        Sentry.captureMessage("saEvaluator broke the Comparator contract, used stable fallback sort\nverifyTransitivity: " + assertex);
    }

    /** Like {@link #chooseSpellAbilityToPlayFromList} but keeps looking until {@code maxResults} plays are approved. */
    private List<SpellAbility> chooseSpellAbilitiesToPlayFromList(final List<SpellAbility> all, boolean skipCounter, final int maxResults) {
        return chooseSpellAbilitiesToPlayFromList(all, skipCounter, maxResults, null);
    }

    /**
     * @param extrasOut when not null, legal plays of a strategic kind (card draw, selection, ...) that the heuristics
     *                  turned down are added here, for Monte Carlo to consider anyway
     */
    private List<SpellAbility> chooseSpellAbilitiesToPlayFromList(final List<SpellAbility> all, boolean skipCounter, final int maxResults,
                                                                  final List<SpellAbility> extrasOut) {
        if (all == null || all.isEmpty())
            return Collections.emptyList();

        if (ComputerUtilAbility.sortSpellAbilities(all)) { // put best spells first
            reportSortFallback(all);
        }
        ComputerUtilAbility.putCastPayoffsFirst(all);

        // read on this thread, before the evaluation thread starts: the plan is fixed for the whole game
        final ComboPlan combos = deckPlan(player).combos;
        final boolean massReanimation = combos.isMassReanimationDeck(player);
        final boolean darkDepths = combos.has(ComboPlan.Kind.DARK_DEPTHS);
        final long aiId = AITimeoutTracker.key(game.getId(), player.getId());
        final long timeoutNanos = TimeUnit.SECONDS.toNanos(game.getAITimeout());
        AITimeoutTracker.begin(aiId, timeoutNanos);
        final long deadlineNanos = AITimeoutTracker.deadlineNanos(aiId, timeoutNanos);
        FutureTask<List<SpellAbility>> future = new FutureTask<>(() -> {
            final List<SpellAbility> approvedPlays = new ArrayList<>();
            // the eval thread aborts itself at the shared deadline (or when cancelled) instead of running on as a zombie
            final Object evalLimit = AITimeoutTracker.arm(deadlineNanos, true);
            try {
                //avoid ComputerUtil.aiLifeInDanger in loops as it slows down a lot.. call this outside loops will generally be fast...
                final boolean isLifeInDanger = massReanimation && ComputerUtil.aiLifeInDanger(player, true, 0);
                for (final SpellAbility sa : ComputerUtilAbility.getOriginalAndAltCostAbilities(all, player)) {
                    AITimeoutTracker.check();

                    // Don't add Counterspells to the "normal" playcard lookups
                    if (skipCounter && sa.getApi() == ApiType.Counter) {
                        continue;
                    }

                    if (sa.getHostCard().hasKeyword(Keyword.STORM)
                            && sa.getApi() != ApiType.Counter // AI would suck at trying to deliberately proc a Storm counterspell
                            && player.getZone(ZoneType.Hand).contains(
                                    Predicate.not(CardPredicates.LANDS.or(CardPredicates.hasKeyword("Storm")))
                        )) {
                        // a storm card that takes the last life of the opponent is always worth casting; a deck built around
                        // finding it with tutors keeps it until then, any other deck casts it from the minimum storm count on
                        if (!ComboPlan.stormIsLethal(player, sa.getHostCard())
                                && ((combos.has(ComboPlan.Kind.TUTOR_STORM) && ComboPlan.takesLifePerCopy(sa.getHostCard()))
                                || game.getView().getStormCount() < this.getIntProperty(AiProps.MIN_COUNT_FOR_STORM_SPELLS))) {
                            // skip evaluating Storm unless we reached the minimum Storm count
                            continue;
                        }
                    }

                    // a tutor storm deck keeps its rituals and moxen for the turn the solver finds the kill
                    if (combos.holdsForKill(sa) || combos.wastesTutor(sa) || combos.wastesFodder(sa)) {
                        continue;
                    }
                    // a take-life storm finisher is never cast unless it kills, even when it is the only spell left in hand
                    if (combos.has(ComboPlan.Kind.TUTOR_STORM) && sa.isSpell() && sa.getHostCard() != null
                            && ComboPlan.isStormFinisher(sa.getHostCard())
                            && ComboPlan.takesLifePerCopy(sa.getHostCard())
                            && !ComboPlan.stormIsLethal(player, sa.getHostCard())) {
                        continue;
                    }

                    sa.setActivatingPlayer(player);
                    SpellAbility root = sa.getRootAbility();

                    // a Living End style deck plays its cycling, fuel and cascade by its own rules, see ComboPlan
                    ComboPlan.Ruling ruling = ComboPlan.Ruling.NO_OPINION;
                    if (massReanimation) {
                        ruling = combos.massReanimationRuling(player, sa, isLifeInDanger);
                        if (ruling == ComboPlan.Ruling.SKIP) {
                            continue;
                        }
                    }
                    if (darkDepths && ruling == ComboPlan.Ruling.NO_OPINION) {
                        ruling = combos.darkDepthsRuling(player, sa);
                        if (ruling == ComboPlan.Ruling.SKIP) {
                            continue;
                        }
                    }

                    if (root.isSpell() || root.isTrigger() || root.isReplacementAbility()) {
                        sa.setLastStateBattlefield(game.getLastStateBattlefield());
                        sa.setLastStateGraveyard(game.getLastStateGraveyard());
                    }
                    final AiPlayDecision opinion;
                    try {
                        opinion = ruling == ComboPlan.Ruling.PLAY && ComputerUtilCost.canPaySourceStateCost(sa, player)
                                ? AiPlayDecision.WillPlay : canPlayAndPayFor(sa);
                    } finally {
                        // reset LastStateBattlefield - also when the deadline fired inside canPlayAndPayFor
                        sa.clearLastState();
                    }
                    // PhaseHandler ph = game.getPhaseHandler();
                    // System.out.printf("Ai thinks '%s' of %s -> %s @ %s %s >>> \n", opinion, sa.getHostCard(), sa, Lang.getInstance().getPossesive(ph.getPlayerTurn().getName()), ph.getPhase());

                    if (isFlatMcOnlyPlay(sa)) {
                        // never approved by the heuristics: only a play for the rollouts to weigh, and only with discovery
                        if (extrasOut != null && isLegalDiscovery(sa, opinion)) {
                            extrasOut.add(sa);
                        }
                        continue;
                    }
                    if (opinion != AiPlayDecision.WillPlay) {
                        if (maxResults > 1) {
                            FlatMonteCarloStats.noteRejected(opinion.name());
                        }
                        if (extrasOut != null && isLegalDiscovery(sa, opinion)) {
                            extrasOut.add(sa);
                        }
                        continue;
                    }

                    // TODO could continue to try find another with higher rating (weighted by priority ordering)
                    approvedPlays.add(sa);
                    if (approvedPlays.size() >= maxResults) {
                        break;
                    }
                }

                return approvedPlays;
            } catch (AITimeoutTracker.Expired e) {
                return approvedPlays; // whatever was approved before time ran out
            } finally {
                AITimeoutTracker.disarm(evalLimit); // matters as soon as this runs on a pooled thread
            }
        });
        Thread t = new Thread(future, "Game AI Eval");
        t.setDaemon(true);
        t.start();
        try {
            // wait only for what is left of the shared deadline (not a fresh full timeout per call)
            return future.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            e.printStackTrace();
            if (e instanceof TimeoutException) {
                // log where the eval thread currently is - each timeout doubles as a
                // profiler sample for diagnosing remaining AI slowdowns from user logs
                StringBuilder sb = new StringBuilder("AI eval thread at timeout:");
                StackTraceElement[] evalStack = t.getStackTrace();
                for (int i = 0; i < Math.min(30, evalStack.length); i++) {
                    sb.append("\n\tat ").append(evalStack[i]);
                }
                System.out.println(sb);
            }
            // ask the eval thread to exit at the next SpellAbility check first: a brutal
            // Thread.stop() mid-evaluation can leave partially mutated shared state behind
            future.cancel(true);
            try {
                // join returns as soon as the eval thread exits, so the common case costs nothing. The full 2 s only matters
                // for a thread inside code without check() (mana payment, threat prediction, simulation): giving up earlier
                // just starts the stop() fallback sooner, and on Java 20+/Android stop() throws, so the thread would keep
                // running next to the game thread
                t.join(2000); // 2 seconds wait
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (t.isAlive()) {
                // last resort, see #8302: the eval thread may be stuck inside a single
                // evaluation or an infinite loop and never reach the cooperative exit
                try {
                    t.stop();
                } catch (UnsupportedOperationException | NoSuchMethodError ex) {
                    // Stop support: dropped by Android and Java 20 / 26 removed it completely - so sadly thread will keep running
                }
            }
            // TODO mark some as skipped to increase chance to find something playable next priority
            return Collections.emptyList();
        } finally {
            AITimeoutTracker.end(aiId);
        }
    }

    public CardCollection chooseCardsToDelve(int genericCost, CardCollection grave) {
        CardCollection toExile = new CardCollection();
        int numToExile = Math.min(grave.size(), genericCost);

        for (int i = 0; i < numToExile; i++) {
            Card chosen = null;
            for (final Card c : grave) {
                // Exile noncreatures first in case we can revive
                // Might wanna do some additional checking here for Flashback and the like
                if (!c.isCreature()) {
                    chosen = c;
                    break;
                }
            }
            if (chosen == null) {
                chosen = ComputerUtilCard.getWorstCreatureAI(grave);
            }

            if (chosen == null) {
                // Should never get here but... You know how it is.
                chosen = grave.get(0);
            }

            toExile.add(chosen);
            grave.remove(chosen);
        }
        return toExile;
    }

    public boolean doTrigger(SpellAbility sa, boolean mandatory) {
        if (sa instanceof WrappedAbility)
            return doTrigger(((WrappedAbility) sa).getWrappedAbility(), mandatory);
        if (sa.getApi() != null)
            return SpellApiToAi.Converter.get(sa).doTrigger(player, sa, mandatory);
        if (sa.getPayCosts().isFree() && !sa.usesTargeting()) {
            // For non-converted triggers (such as Cumulative Upkeep) that don't have costs or targets to worry about
            return true;
        }
        return false;
    }

    /**
     * Ai should run.
     *
     * @param sa the sa
     * @return true, if successful
     */
    public final boolean aiShouldRun(final CardTraitBase effect, final SpellAbility sa, final Card host, final GameEntity affected) {
        if (effect.hasParam("AILogic") && effect.getParam("AILogic").equalsIgnoreCase("ProtectFriendly")) {
            final Player controller = host.getController();
            if (affected instanceof Player) {
                return !((Player) affected).isOpponentOf(controller);
            }
            if (affected instanceof Card) {
                return !((Card) affected).getController().isOpponentOf(controller);
            }
        }
        if (effect.hasParam("AICheckSVar")) {
            final String svarToCheck = effect.getParam("AICheckSVar");
            String comparator = "GE";
            int compareTo = 1;

            if (effect.hasParam("AISVarCompare")) {
                final String fullCmp = effect.getParam("AISVarCompare");
                comparator = fullCmp.substring(0, 2);
                final String strCmpTo = fullCmp.substring(2);
                try {
                    compareTo = Integer.parseInt(strCmpTo);
                } catch (final Exception ignored) {
                    if (sa == null) {
                        compareTo = AbilityUtils.calculateAmount(host, host.getSVar(strCmpTo), effect);
                    } else {
                        compareTo = AbilityUtils.calculateAmount(host, host.getSVar(strCmpTo), sa);
                    }
                }
            }

            int left;
            if (sa == null) {
                left = AbilityUtils.calculateAmount(host, svarToCheck, effect);
            } else {
                left = AbilityUtils.calculateAmount(host, svarToCheck, sa);
            }
            return Expressions.compare(left, comparator, compareTo);
        } else if (effect.isKeyword(Keyword.DREDGE)) {
            return player.getCardsIn(ZoneType.Library).size() > 8 || player.isCardInPlay("Laboratory Maniac");
        } else return sa != null && doTrigger(sa, false);
    }

    public List<SpellAbility> chooseSaToActivateFromOpeningHand(List<SpellAbility> usableFromOpeningHand) {
        // AI would play everything. But limits to one copy of (Leyline of Singularity) and (Gemstone Caverns)

        List<SpellAbility> result = Lists.newArrayList();
        for (SpellAbility sa : usableFromOpeningHand) {
            // Is there a better way for the AI to decide this?
            if (doTrigger(sa, false)) {
                result.add(sa);
            }
        }

        boolean hasLeyline1 = false;
        SpellAbility saGemstones = null;

        List<SpellAbility> toRemove = Lists.newArrayList();
        for (SpellAbility sa : result) {
            String srcName = sa.getHostCard().getName();
            if ("Gemstone Caverns".equals(srcName)) {
                if (saGemstones == null)
                    saGemstones = sa;
                else
                    toRemove.add(sa);
            } else if ("Leyline of Singularity".equals(srcName)) {
                if (!hasLeyline1)
                    hasLeyline1 = true;
                else
                    toRemove.add(sa);
            }
        }
        result.removeAll(toRemove);

        // Play them last
        if (saGemstones != null) {
            result.remove(saGemstones);
            result.add(saGemstones);
        }

        return result;
    }

    public int chooseNumber(SpellAbility sa, String title, int min, int max) {
        final Card source = sa.getHostCard();
        final String logic = sa.getParamOrDefault("AILogic", "Max");
        if ("GainLife".equals(logic)) {
            if (player.getLife() < 5 || player.getCardsIn(ZoneType.Hand).size() >= player.getMaxHandSize()) {
                return min;
            }
        } else if ("LoseLife".equals(logic)) {
            if (player.getLife() > 5) {
                return min;
            }
        } else if ("Min".equals(logic)) {
            return min;
        } else if ("DigACard".equals(logic)) {
            int random = MyRandom.getRandom().nextInt(Math.min(4, max)) + 1;
            if (player.getLife() < random + 5) {
                return min;
            } else {
                return random;
            }
        } else if ("Damnation".equals(logic)) {
            int chosenMax = player.getLife() - 1;
            int cardsInPlay = player.getCardsIn(ZoneType.Battlefield).size();
            return Math.min(chosenMax, cardsInPlay);
        } else if ("OptionalDraw".equals(logic)) {
            int cardsInLib = player.getCardsIn(ZoneType.Library).size();
            if (cardsInLib >= max && player.isCardInPlay("Laboratory Maniac")) {
                return max;
            }
            int cardsInHand = player.getCardsIn(ZoneType.Hand).size();
            int maxDraw = Math.min(player.getMaxHandSize() + 2 - cardsInHand, max);
            int maxCheckLib = Math.min(maxDraw, cardsInLib);
            return Math.max(min, maxCheckLib);
        } else if ("RepeatDraw".equals(logic)) {
            int remaining = player.getMaxHandSize() - player.getCardsIn(ZoneType.Hand).size()
                    + MyRandom.getRandom().nextInt(3);
            return Math.max(remaining, min) / 2;
        } else if ("LowestLoseLife".equals(logic)) {
            return MyRandom.getRandom().nextInt(Math.min(player.getLife() / 3, player.getWeakestOpponent().getLife())) + 1;
        } else if ("HighestLoseLife".equals(logic)) {
            // nobody to outbid
            if (AbilityUtils.getDefinedPlayers(source, sa.getParam("Defined"), sa).size() < 2) {
                return min;
            }
            int random = MyRandom.getRandom().nextInt(Math.max(player.getLife() / 3, 0) + 1);
            if (player.getLife() < random + 5) {
                return min;
            }
            return random;
        } else if ("HighestGetCounter".equals(logic)) {
            return MyRandom.getRandom().nextInt(3);
        } else if (sa.hasSVar("EnergyToPay")) {
            return AbilityUtils.calculateAmount(source, sa.getSVar("EnergyToPay"), sa);
        } else if ("Vermin".equals(logic)) {
            if (player.getLife() < 5) {
                return min;
            }

            return MyRandom.getRandom().nextInt(Math.max(player.getLife() - 5, 1));
        } else if ("SweepCreatures".equals(logic)) {
            int minAllowedChoice = AbilityUtils.calculateAmount(source, sa.getParam("Min"), sa);
            int choiceLimit = AbilityUtils.calculateAmount(source, sa.getParam("Max"), sa);
            int maxCreatures = 0;
            for (Player opp : player.getOpponents()) {
                maxCreatures = Math.max(maxCreatures, opp.getCreaturesInPlay().size());
            }
            return Math.min(choiceLimit, Math.max(minAllowedChoice, maxCreatures));
        } else if ("Random".equals(logic)) {
            return MyRandom.getRandom().nextInt((max - min) + 1) + min;
        }
        return max;
    }

    public int chooseNumber(SpellAbility sa, String title, List<Integer> options, Player relatedPlayer) {
        switch (sa.getApi()) {
            case SetLife: // Reverse the Sands
                if (relatedPlayer.equals(sa.getHostCard().getController())) {
                    return Collections.max(options);
                } else if (relatedPlayer.isOpponentOf(sa.getHostCard().getController())) {
                    return Collections.min(options);
                } else {
                    return options.get(0);
                }
            case ChooseNumber:
                if (sa.getHostCard().getName().equals("Emissary's Ploy")) {
                    // Count the amount of creatures in each CMC of 1,2,3 and choose that number
                    // If you have multiple ploys, technically AI should choose different numbers
                    // But thats not what happens currently
                    List<Integer> counter = Lists.newArrayList(0,0,0);
                    int max = 0;
                    int slot = 0;
                    for (Card c : relatedPlayer.getZone(ZoneType.Library).getCards()) {
                        if (!c.isCreature()) {
                            continue;
                        }

                        if (c.getCMC() > 0 && c.getCMC() < 4) {
                            counter.set(c.getCMC() - 1, counter.get(c.getCMC() - 1) + 1);
                        }
                    }
                    for(int i = 0; i < counter.size(); i++) {
                        if (counter.get(i) >= max) {
                            max = counter.get(i);
                            slot = i;
                        }
                    }
                    return slot;
                }

                return NumberChoice.choose(sa, options, relatedPlayer);
            default:
                return options.get(0);
        }
    }

    public boolean confirmPayment(CostPart costPart) {
        throw new UnsupportedOperationException("AI is not supposed to reach this code at the moment");
    }

    public int attemptToAssist(SpellAbility sa, int max, int request) {
        Player activator = sa.getActivatingPlayer();

        if (game.getPlayers().size() == 2) {
            // Never help your opponent in a 2 player game
            return 0;
        }

        PlayerCollection allies = player.getAllies();

        if (allies.isEmpty()) {
            // AI only has opponents.
            // TODO: Maybe help out someone if it seems good for us, but who knows how you calculate that.
            // Probably needs some specific AI here.
            // If the spell is a creature, probably don't help.
            // If spell is a instant/sorcery, help based on the situation
            return 0;
        } else {
            // AI has allies, don't help out anyone but allies.
            if (!allies.contains(activator)) {
                return 0;
            }
        }

        // AI has decided to help. Now let's figure out how much they can help
        int mana = getAvailableManaEstimate(player, true);

        // TODO We should make a logical guess here, but for now just uh yknow randomly decide?
        // What do I want to play next? Can I still pay for that and have mana left over to help?
        // Is the spell I'm helping cast better for me than the thing I would cast?
        if (MyRandom.percentTrue(80)) {
            return 0;
        }

        int willingToPay = 0;
        if (mana >= request) {
            return request;
        } else {
            return mana;
        }
    }

    public CardCollection chooseCardsForEffect(CardCollectionView pool, SpellAbility sa, int min, int max, boolean isOptional, Map<String, Object> params) {
        if (sa == null || sa.getApi() == null) {
            throw new UnsupportedOperationException();
        }
        CardCollection result = new CardCollection();
        if (sa.hasParam("AIMaxAmount")) {
            max = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("AIMaxAmount"), sa);
        }
        switch (sa.getApi()) {
            case TwoPiles:
                // TODO: improve AI
                Card biggest = null;
                Card smallest = null;
                biggest = pool.get(0);
                smallest = pool.get(0);

                for (Card c : pool) {
                    if (c.getCMC() >= biggest.getCMC()) {
                        biggest = c;
                    } else if (c.getCMC() <= smallest.getCMC()) {
                        smallest = c;
                    }
                }
                result.add(biggest);

                if (max > 3 && !result.contains(smallest)) {
                    result.add(smallest);
                }
                break;
            case MultiplePiles:
                // Whims of the Fates {all, 0, 0}
                result.addAll(pool);
                break;
            case FlipOntoBattlefield:
                if ("DamageCreatures".equals(sa.getParam("AILogic"))) {
                    int maxToughness = Integer.parseInt(sa.getSubAbility().getParam("NumDmg"));
                    CardCollectionView rightToughness = CardLists.filter(pool, card -> card.getController().isOpponentOf(sa.getActivatingPlayer())
                            && card.getNetToughness() <= maxToughness
                            && card.canBeDestroyed());
                    Card bestCreature = ComputerUtilCard.getBestCreatureAI(rightToughness.isEmpty() ? pool : rightToughness);
                    if (bestCreature != null) {
                        result.add(bestCreature);
                        break;
                    }
                } else {
                    CardCollectionView viableOptions = CardLists.filter(pool, CardPredicates.isControlledByAnyOf(sa.getActivatingPlayer().getOpponents()), Card::canBeDestroyed);
                    Card best = ComputerUtilCard.getBestAI(viableOptions);
                    if (best != null) {
                        result.add(best);
                        break;
                    }
                }
                result.add(Aggregates.random(pool)); // should ideally never get here
                break;
            default:
                CardCollection editablePool = new CardCollection(pool);
                for (int i = 0; i < max; i++) {
                    Card c = player.getController().chooseSingleEntityForEffect(editablePool, sa, null, isOptional, params);
                    if (c == null) {
                        break;
                    }
                    result.add(c);
                    editablePool.remove(c);

                    // Special case for Bow to My Command which simulates a complex tap cost via ChooseCard
                    // TODO: consider enhancing support for tapXType<Any/...> in UnlessCost to get rid of this hack
                    if ("BowToMyCommand".equals(sa.getParam("AILogic"))) {
                        if (!sa.getHostCard().isInZone(ZoneType.Command)) {
                            // Make sure that other opponents do not tap for an already abandoned scheme
                            result.clear();
                            break;
                        }

                        int totPower = 0;
                        for (Card p : result) {
                            totPower += p.getNetPower();
                        }
                        if (totPower >= 8) {
                            break;
                        }
                    }
                }
        }

        // TODO: Hack for Phyrexian Dreadnought. Might need generalization (possibly its own AI logic)
        if ("Phyrexian Dreadnought".equals(ComputerUtilAbility.getAbilitySourceName(sa))) {
            result = SpecialCardAi.PhyrexianDreadnought.reviseCreatureSacList(player, sa, new CardCollection(pool));
        }

        return result;
    }

    public Map<DeckSection, List<? extends PaperCard>> complainCardsCantPlayWell(Deck myDeck) {
        Map<DeckSection, List<? extends PaperCard>> complaints = new HashMap<>();
        // When using simulation, AI should be able to figure out most cards.
        if (!usesFullSimulation()) {
            complaints = myDeck.getUnplayableAICards().unplayable;
        }
        return complaints;
    }

    // this is where the computer cheats
    // changes AllZone.getComputerPlayer().getZone(Zone.Library)

    /**
     * <p>
     * smoothComputerManaCurve.
     * </p>
     *
     * @param in an array of {@link forge.game.card.Card} objects.
     * @return an array of {@link forge.game.card.Card} objects.
     */
    public CardCollectionView cheatShuffle(CardCollectionView in) {
        if (in.size() < 20 || !getBoolProperty(AiProps.CHEAT_WITH_MANA_ON_SHUFFLE) || !getGame().getRules().isAllowCheatShuffle()) {
            return in;
        }

        final CardCollection library = new CardCollection(in);
        CardLists.shuffle(library);

        // remove all land, keep non-basicland in there, shuffled
        CardCollection land = CardLists.filter(library, CardPredicates.LANDS);
        for (Card c : land) {
            if (c.isLand()) {
                library.remove(c);
            }
        }

        try {
            // mana weave, total of 7 land
            // The Following have all been reduced by 1, to account for the
            // computer starting first.
            library.add(5, land.get(0));
            library.add(6, land.get(1));
            library.add(8, land.get(2));
            library.add(9, land.get(3));
            library.add(10, land.get(4));

            library.add(12, land.get(5));
            library.add(15, land.get(6));
        } catch (final IndexOutOfBoundsException e) {
            System.err.println("Error: cannot smooth mana curve, not enough land");
            return in;
        }

        // add the rest of land to the end of the deck
        for (Card card : land) {
            if (!library.contains(card)) {
                library.add(card);
            }
        }

        return library;
    } // smoothComputerManaCurve()

    public boolean chooseDirection(SpellAbility sa) {
        if (sa == null || sa.getApi() == null) {
            throw new UnsupportedOperationException();
        }
        // Left:True; Right:False
        if ("GainControl".equals(sa.getParam("AILogic")) && game.getPlayers().size() > 2) {
            CardCollection creats = CardLists.getType(game.getCardsIn(ZoneType.Battlefield), "Creature");
            CardCollection left = CardLists.filterControlledBy(creats, game.getNextPlayerAfter(player, Direction.Left));
            CardCollection right = CardLists.filterControlledBy(creats, game.getNextPlayerAfter(player, Direction.Right));
            if (!left.isEmpty() || !right.isEmpty()) {
                CardCollection all = new CardCollection(left);
                all.addAll(right);
                return left.contains(ComputerUtilCard.getBestCreatureAI(all));
            }
        }
        if ("Aminatou".equals(sa.getParam("AILogic")) && game.getPlayers().size() > 2) {
            CardCollection all = CardLists.filter(game.getCardsIn(ZoneType.Battlefield), CardPredicates.NONLAND_PERMANENTS);
            CardCollection left = CardLists.filterControlledBy(all, game.getNextPlayerAfter(player, Direction.Left));
            CardCollection right = CardLists.filterControlledBy(all, game.getNextPlayerAfter(player, Direction.Right));
            return Aggregates.sum(left, Card::getCMC) > Aggregates.sum(right, Card::getCMC);
        }
        return MyRandom.getRandom().nextBoolean();
    }

    public boolean chooseEvenOdd(SpellAbility sa) {
        String aiLogic = sa.getParamOrDefault("AILogic", "");

        if (aiLogic.equals("AlwaysEven")) {
            return false;
        } else if (aiLogic.equals("AlwaysOdd")) {
            return true;
        } else if (aiLogic.equals("Random")) {
            return MyRandom.getRandom().nextBoolean();
        } else if (aiLogic.equals("CMCInHand")) {
            CardCollectionView hand = sa.getActivatingPlayer().getCardsIn(ZoneType.Hand);
            int numEven = CardLists.filter(hand, CardPredicates.evenCMC()).size();
            int numOdd = CardLists.filter(hand, CardPredicates.oddCMC()).size();
            return numOdd > numEven;
        } else if (aiLogic.equals("CMCOppControls")) {
            CardCollectionView hand = sa.getActivatingPlayer().getOpponents().getCardsIn(ZoneType.Battlefield);
            int numEven = CardLists.filter(hand, CardPredicates.evenCMC()).size();
            int numOdd = CardLists.filter(hand, CardPredicates.oddCMC()).size();
            return numOdd > numEven;
        } else if (aiLogic.equals("CMCOppControlsByPower")) {
            // TODO: improve this to check for how dangerous those creatures actually are relative to host card
            CardCollectionView hand = sa.getActivatingPlayer().getOpponents().getCardsIn(ZoneType.Battlefield);
            int powerEven = Aggregates.sum(CardLists.filter(hand, CardPredicates.evenCMC()), Card::getNetPower);
            int powerOdd = Aggregates.sum(CardLists.filter(hand, CardPredicates.oddCMC()), Card::getNetPower);
            return powerOdd > powerEven;
        }
        return MyRandom.getRandom().nextBoolean(); // outside of any specific logic, choose randomly
    }

    public Card chooseCardToHiddenOriginChangeZone(ZoneType destination, List<ZoneType> origin, SpellAbility sa,
                                                   CardCollection fetchList, Player player2, Player decider) {
        if (usesFullSimulation()) {
            return simPicker.chooseCardToHiddenOriginChangeZone(destination, origin, sa, fetchList, player2, decider);
        }

        if (decider == player && sa.getApi() != ApiType.Learn) {
            // the win card of a cheating spell, the creature to put into the graveyard: what the deck is built for
            final Card tinkered = flatMonteCarloActive() && destination == ZoneType.Battlefield && origin.contains(ZoneType.Library)
                    ? VaultLoop.tinkerPick(player, fetchList) : null; // Tinker: the vault or its key, whatever the deck's plan
            if (tinkered != null) {
                return tinkered;
            }
            final Card rampPick = destination == ZoneType.Battlefield && origin.contains(ZoneType.Library)
                    ? RampPlan.nextPick(player, fetchList, Math.max(1, AbilityUtils.calculateAmount(sa.getHostCard(),
                    sa.getParamOrDefault("ChangeNum", "1"), sa))) : null;
            if (rampPick != null) {
                return rampPick;
            }
            final Card forCombo = deckPlan(player).combos.choose(player, destination, origin, fetchList);
            if (forCombo != null) {
                return forCombo;
            }
        }

        if (sa.getApi() == ApiType.Learn) {
            return LearnAi.chooseCardToLearn(fetchList, decider, sa);
        } else {
            return ChangeZoneAi.chooseCardToHiddenOriginChangeZone(destination, origin, sa, fetchList, player2, decider);
        }
    }

    public List<SpellAbility> orderPlaySa(List<SpellAbility> activePlayerSAs) {
        // list is only one or empty, no need to filter
        if (activePlayerSAs.size() < 2) {
            return activePlayerSAs;
        }

        // filter list by ApiTypes
        List<SpellAbility> discard = filterListByApi(activePlayerSAs, ApiType.Discard);
        List<SpellAbility> mandatoryDiscard = filterList(discard, SpellAbility::isMandatory);

        List<SpellAbility> draw = filterListByApi(activePlayerSAs, ApiType.Draw);

        List<SpellAbility> putCounter = filterListByApi(activePlayerSAs, ApiType.PutCounter);
        List<SpellAbility> putCounterAll = filterListByApi(activePlayerSAs, ApiType.PutCounterAll);

        List<SpellAbility> evolve = filterList(putCounter, CardTraitPredicates.isKeyword(Keyword.EVOLVE));

        List<SpellAbility> token = filterListByApi(activePlayerSAs, ApiType.Token);
        List<SpellAbility> pump = filterListByApi(activePlayerSAs, ApiType.Pump);
        List<SpellAbility> pumpAll = filterListByApi(activePlayerSAs, ApiType.PumpAll);

        List<SpellAbility> result = Lists.newArrayList(activePlayerSAs);

        // do mandatory discard early if hand is empty or has DiscardMe card
        CardCollectionView playerHand = player.getCardsIn(ZoneType.Hand);
        if (!playerHand.isEmpty() && !playerHand.anyMatch(CardPredicates.hasSVar("DiscardMe"))) {
            result.addAll(mandatoryDiscard);
            mandatoryDiscard.clear();
        }

        // optional Discard, probably combined with Draw
        result.addAll(discard);
        // do Draw before Discard
        result.addAll(draw);

        result.addAll(putCounterAll);
        // do putCounter before Draw/Discard because it can cause a Draw Trigger
        result.addAll(putCounter);
        // do Evolve Trigger before other PutCounter SpellAbilities
        result.addAll(evolve);

        // token should be added first so they might get the pump bonus
        result.addAll(pumpAll);
        result.addAll(pump);
        result.addAll(token);

        result.addAll(mandatoryDiscard);

        // damage and life loss for opponents resolves first, so they might lose before other triggers hurt us
        result.addAll(filterList(result, this::onlyHurtsOpponents));

        return result;
    }

    private boolean onlyHurtsOpponents(SpellAbility sa) {
        if ((sa.getApi() != ApiType.DealDamage && sa.getApi() != ApiType.LoseLife) || !sa.hasParam("Defined")) {
            return false;
        }
        List<Player> hurt = AbilityUtils.getDefinedPlayers(sa.getHostCard(), sa.getParam("Defined"), sa);
        return !hurt.isEmpty() && hurt.stream().allMatch(p -> p.isOpponentOf(player));
    }

    // TODO move to more common place
    private static <T> List<T> filterList(List<T> input, Predicate<? super T> pred) {
        List<T> filtered = input.stream().filter(pred).collect(Collectors.toList());
        input.removeAll(filtered);
        return filtered;
    }

    // TODO move to more common place
    public static <T extends TriggerReplacementBase> List<T> filterList(List<T> input, Function<SpellAbility, Object> pred, Object value) {
        return filterList(input, trb -> trb.ensureAbility() != null && pred.apply(trb.ensureAbility()) == value);
    }

    public static List<SpellAbility> filterListByApi(List<SpellAbility> input, ApiType type) {
        return filterList(input, SpellAbilityPredicates.isApi(type));
    }

    private <T extends CardTraitBase> List<T> filterListByAiLogic(List<T> list, final String logic) {
        return filterList(list, CardTraitPredicates.hasParam("AILogic", logic));
    }

    public List<AbilitySub> chooseModeForAbility(SpellAbility sa, List<AbilitySub> possible, int min, int num, boolean allowRepeat) {
        if (simPicker != null) {
            return simPicker.chooseModeForAbility(sa, possible, min, num, allowRepeat);
        }
        return null;
    }

    public CardCollectionView chooseSacrificeType(String type, SpellAbility ability, boolean effect, int amount, final CardCollectionView exclude) {
        if (simPicker != null) {
            return simPicker.chooseSacrificeType(type, ability, effect, amount, exclude);
        }
        return ComputerUtil.chooseSacrificeType(player, type, ability, ability.getTargetCard(), effect, amount, exclude);
    }

    private boolean checkAiSpecificRestrictions(final SpellAbility sa) {
        // AI-specific restrictions specified as activation parameters in spell abilities

        if (sa.hasParam("AILifeThreshold")) {
            return player.getLife() > Integer.parseInt(sa.getParam("AILifeThreshold"));
        }

        return true;
    }

    // AI logic for choosing which replacement effect to apply happens here.
    public ReplacementEffect chooseSingleReplacementEffect(List<ReplacementEffect> list) {
        // no need to choose anything
        if (list.size() <= 1) {
            return list.get(0);
        }

        ReplacementType mode = list.get(0).getMode();

        if (mode.equals(ReplacementType.GainLife)) {
            List<ReplacementEffect> noGain = filterListByAiLogic(list, "NoLife");
            List<ReplacementEffect> loseLife = filterListByAiLogic(list, "LoseLife");
            List<ReplacementEffect> doubleLife = filterListByAiLogic(list, "DoubleLife");
            List<ReplacementEffect> lichDraw = filterListByAiLogic(list, "LichDraw");

            if (!noGain.isEmpty()) {
                // no lifegain is better than lose life
                return noGain.get(0);
            } else if (!loseLife.isEmpty()) {
                // lose life before double life to prevent lose double
                return loseLife.get(0);
            } else if (!lichDraw.isEmpty()) {
                // lich draw before double life to prevent to draw to much
                return lichDraw.get(0);
            } else if (!doubleLife.isEmpty()) {
                // other than that, do double life
                return doubleLife.get(0);
            }
        } else if (mode.equals(ReplacementType.DamageDone)) {
            List<ReplacementEffect> prevention = filterList(list, CardTraitPredicates.hasParam("Prevent"));

            // TODO when Protection is done as ReplacementEffect do them
            // before normal prevention
            if (!prevention.isEmpty()) {
                return prevention.get(0);
            }
        } else if (mode.equals(ReplacementType.Destroy)) {
            List<ReplacementEffect> shield = filterList(list, CardTraitPredicates.hasParam("ShieldCounter"));
            List<ReplacementEffect> regeneration = filterList(list, CardTraitPredicates.hasParam("Regeneration"));
            List<ReplacementEffect> umbraArmor = filterList(list, CardTraitPredicates.isKeyword(Keyword.UMBRA_ARMOR));
            List<ReplacementEffect> umbraArmorIndestructible = filterList(umbraArmor, x -> x.getHostCard().hasKeyword(Keyword.INDESTRUCTIBLE));

            // Indestructible umbra armor is the best
            if (!umbraArmorIndestructible.isEmpty()) {
                return umbraArmorIndestructible.get(0);
            }

            // then it might be better to remove shield counter if able?
            if (!shield.isEmpty()) {
                return shield.get(0);
            }

            // TODO get the RunParams for Affected to check if the creature already dealt combat damage for Regeneration effects
            // is using a Regeneration Effect better than using a Umbra Armor?
            if (!regeneration.isEmpty()) {
                return regeneration.get(0);
            }

            if (!umbraArmor.isEmpty()) {
                // sort them by cmc
                umbraArmor.sort(Comparator.comparing(CardTraitBase::getHostCard, Comparator.comparing(Card::getCMC)));
                return umbraArmor.get(0);
            }
        } else if (mode.equals(ReplacementType.Draw)) {
            List<ReplacementEffect> winGame = filterList(list, SpellAbility::getApi, ApiType.WinsGame);
            if (!winGame.isEmpty()) {
                return winGame.get(0);
            }
            // several dredge cards in the graveyard: the one that suits the size of the library, not the first of the list
            final ReplacementEffect dredge = deckPlan(player).combos.chooseDredge(player, list);
            if (dredge != null) {
                return dredge;
            }
        }

        // TODO always lower counters with Vorinclex first, might turn it from 1 to 0 as final

        return list.get(0);
    }

}
