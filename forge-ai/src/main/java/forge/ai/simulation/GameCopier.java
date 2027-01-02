package forge.ai.simulation;

import com.google.common.collect.*;
import forge.LobbyPlayer;
import forge.ai.AIOption;
import forge.ai.LobbyPlayerAi;
import forge.GameCommand;
import forge.game.staticability.StaticAbilityCantGainControl;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.CardType;
import forge.card.CardStateName;
import forge.game.*;
import forge.game.ability.ApiType;
import forge.game.ability.effects.DetachedCardEffect;
import forge.game.card.*;
import forge.game.card.token.TokenInfo;
import forge.game.combat.Combat;
import forge.game.keyword.KeywordsChange;
import forge.game.mana.Mana;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.AbilitySub;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.replacement.ReplacementEffect;
import forge.game.staticability.StaticAbility;
import forge.game.ability.AbilityKey;
import forge.game.trigger.Trigger;
import forge.game.trigger.WrappedAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.PlayerZoneBattlefield;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class GameCopier {
    private static final ZoneType[] ZONES = new ZoneType[] {
        ZoneType.Battlefield,
        ZoneType.Hand,
        ZoneType.Graveyard,
        ZoneType.Library,
        ZoneType.Exile,
        ZoneType.Stack,
        ZoneType.Command,
    };

    private Game origGame;
    private BiMap<Player, Player> playerMap = HashBiMap.create();
    private BiMap<Card, Card> cardMap = HashBiMap.create();
    private CopiedGameObjectMap gameObjectMap;
    private GameSnapshot snapshot = null;
    /** Copy the spells on the stack too (see {@link GameSimulator#COPY_STACK}); decided per copier. */
    private boolean copyStack = GameSimulator.COPY_STACK;
    // what the last copy could not carry over: not the same as a copy that differs, the audit reports it by name
    private final Set<String> issues = new LinkedHashSet<>();
    private final Map<String, Set<String>> issueDetails = new HashMap<>();
    private final Map<SpellAbility, SpellAbility> stackMap = new HashMap<>();

    public GameCopier(Game origGame) {
        this.origGame = origGame;
        if (origGame.EXPERIMENTAL_RESTORE_SNAPSHOT) {
            this.snapshot = new GameSnapshot(origGame);
        }
    }

    /** Makes {@link #makeCopy} copy the spells on the stack, so that a decision with a spell on the stack can be simulated. */
    public GameCopier withStack(final boolean copy) {
        this.copyStack = copy;
        return this;
    }

    public Game getOriginalGame() {
        return origGame;
    }

    /**
     * Cuts every link to the game this copy was made from (and the maps between the two). Only the copied game stays
     * alive. For search nodes that are kept for a long time; after this {@link #find} and {@link #reverseFind} find
     * nothing, and {@link #makeCopy} must not be called again.
     */
    public void release() {
        if (gameObjectMap != null) {
            releasedGame = gameObjectMap.getGame();
        }
        origGame = null;
        playerMap = HashBiMap.create();
        cardMap = HashBiMap.create();
        stackMap.clear();
        gameObjectMap = null;
        snapshot = null;
    }

    private Game releasedGame;

    public Game getCopiedGame() {
        return gameObjectMap != null ? gameObjectMap.getGame() : releasedGame;
    }

    public Game makeCopy() {
        return makeCopy(null, null);
    }
    public Set<String> getIssues() {
        return issues;
    }

    // what each issue was about (a few examples), for the audit to show
    public Collection<String> getIssueDetails(final String issue) {
        final Set<String> list = issueDetails.get(issue);
        return list == null ? Collections.<String>emptyList() : list;
    }

    private void issue(final String code, final String detail) {
        issues.add(code);
        final Set<String> list = issueDetails.computeIfAbsent(code, k -> new LinkedHashSet<>());
        if (list.size() < 5) {
            list.add(detail);
        }
    }

    // only an ability with a limit reads how often it ran: for the others the history is not state that matters
    static boolean activationMatters(final SpellAbility sa) {
        return sa.getRestrictions() != null && sa.getRestrictions().getLimitToCheck() != null
                || sa.getConditions() != null && sa.getConditions().getLimitToCheck() != null;
    }

    /**
     * Whether every copy is timed for {@link FlatMonteCarloStats} (the {@code FLATMC-COPY} line). Off unless the audit or
     * {@code -Dflatmc.copytiming=true} asks for it: a copy is a hot path, and the timing takes a lock.
     */
    public static volatile boolean TIME_COPIES = SimAudit.ENABLED || Boolean.getBoolean("flatmc.copytiming");

    public Game makeCopy(PhaseType advanceToPhase, Player aiPlayer) {
        if (!TIME_COPIES) {
            return makeCopyUntimed(advanceToPhase, aiPlayer);
        }
        final long start = System.nanoTime();
        copyStateNanos = 0;
        final Game result = makeCopyUntimed(advanceToPhase, aiPlayer);
        // what a copy costs, for the benchmark's numbers (FlatMonteCarloStats): the whole, and the part that copies the cards
        FlatMonteCarloStats.noteCopy(System.nanoTime() - start, copyStateNanos, cardMap.size());
        return result;
    }

    private long copyStateNanos;

    private Game makeCopyUntimed(PhaseType advanceToPhase, Player aiPlayer) {
        issues.clear();
        stackDetached.clear();
        if (origGame.EXPERIMENTAL_RESTORE_SNAPSHOT) {
            // How do we advance to phase when using restores?
            return snapshot.makeCopy();
        }

        List<RegisteredPlayer> origPlayers = origGame.getMatch().getPlayers();
        List<RegisteredPlayer> newPlayers = new ArrayList<>();
        for (RegisteredPlayer p : origPlayers) {
            newPlayers.add(clonePlayer(p));
        }

        GameRules currentRules = origGame.getRules();
        Match newMatch = new Match(currentRules, newPlayers, origGame.getView().getTitle());
        Game newGame = new Game(newPlayers, currentRules, newMatch);
        newGame.markAsSimulationCopy();
        newGame.setNoGUIUser();
        newGame.dangerouslySetTimestamp(origGame.getTimestamp());

        for (int i = 0; i < origGame.getPlayers().size(); i++) {
            Player origPlayer = origGame.getPlayers().get(i);
            Player newPlayer = newGame.getPlayer(origPlayer.getId());
            newPlayer.setTeam(origPlayer.getTeam());
            newPlayer.setLife(origPlayer.getLife(), null);
            newPlayer.setLifeLostLastTurn(origPlayer.getLifeLostLastTurn());
            newPlayer.setLifeLostThisTurn(origPlayer.getLifeLostThisTurn());
            newPlayer.setLifeGainedThisTurn(origPlayer.getLifeGainedThisTurn());
            newPlayer.setCommitedCrimeThisTurn(origPlayer.getCommittedCrimeThisTurn());
            newPlayer.setDilemmasFacedThisTurn(origPlayer.getDilemmasFacedThisTurn());
            newPlayer.setLifeStartedThisTurnWith(origPlayer.getLifeStartedThisTurnWith());
            newPlayer.setDamageReceivedThisTurn(origPlayer.getDamageReceivedThisTurn());
            newPlayer.setLandsPlayedThisTurn(origPlayer.getLandsPlayedThisTurn());
            newPlayer.setNumDrawnThisTurn(origPlayer.getNumDrawnThisTurn());
            newPlayer.setCounters(HashMultiset.create(origPlayer.getCounters()));
            // that made a Radiation card of its own, the one of the game is copied with the zones
            newPlayer.removeRadiationEffect();
            newPlayer.setSpeed(origPlayer.getSpeed());
            newPlayer.setNumRingTemptedYou(origPlayer.getNumRingTemptedYou());
            // Blessing state travels with the copied command-zone effect card
            // (wired via copyEffectCardsToSnapshot below); calling setBlessing
            // here would create a second effect card the zone copy duplicates.
            newPlayer.setDescended(origPlayer.getDescended());
            newPlayer.setLibrarySearched(origPlayer.getLibrarySearched());
            newPlayer.setSpellsCastLastTurn(origPlayer.getSpellsCastLastTurn());
            for (int j = 0; j < origPlayer.getSpellsCastThisTurn(); j++) {
                newPlayer.addSpellCastThisTurn();
            }
            newPlayer.setMaxHandSize(origPlayer.getMaxHandSize());
            newPlayer.setUnlimitedHandSize(origPlayer.isUnlimitedHandSize());
            newPlayer.setCrankCounter(origPlayer.getCrankCounter());
            // TODO creatureAttackedThisTurn
            playerMap.put(origPlayer, newPlayer);
        }
        // the new game is made from all the match's players, a player who left the game included
        for (Player origPlayer : origGame.getLostPlayers()) {
            Player newPlayer = newGame.getPlayer(origPlayer.getId());
            newPlayer.getStats().setOutcome(origPlayer.getOutcome());
            newGame.markPlayerAsLeft(newPlayer);
            playerMap.put(origPlayer, newPlayer);
        }

        PhaseHandler origPhaseHandler = origGame.getPhaseHandler();
        Player newPlayerTurn = playerMap.get(origPhaseHandler.getPlayerTurn());
        newGame.getPhaseHandler().devModeSet(origPhaseHandler.getPhase(), newPlayerTurn, origPhaseHandler.getTurn());
        newGame.getTriggerHandler().suppressMode(TriggerType.ChangesZone);
        for (Player p : newGame.getPlayers()) {
            ((PlayerZoneBattlefield) p.getZone(ZoneType.Battlefield)).setTriggers(false);
        }
        final long stateStart = TIME_COPIES ? System.nanoTime() : 0;
        // the zone views are built once the cards are in, not after each one; a copy that fails halfway still gets them
        newGame.setZoneViewsDeferred(true);
        try {
            copyGameState(newGame, aiPlayer);
        } finally {
            newGame.setZoneViewsDeferred(false);
            newGame.getPlayers().forEach(Player::updateAllZonesForView);
        }
        if (TIME_COPIES) {
            copyStateNanos = System.nanoTime() - stateStart;
        }
        final IEntityMap lenient = lenientMap(newGame);

        for (Player origPlayer : origGame.getPlayers()) {
            Player newPlayer = playerMap.get(origPlayer);
            // a commander whose owner left the game ceased to exist, but the damage it dealt is still recorded
            origPlayer.copyCommandersToSnapshot(newPlayer, c -> (Card) lenient.map(c));
            origPlayer.copyKnownTopCardToSnapshot(newPlayer, gameObjectMap::map);
            if (origPlayer.copyEffectCardsToSnapshot(newPlayer, c -> (Card) lenient.map(c)) > 0) {
                issues.add("unsupported-player-keyword-change");
            }
            ((PlayerZoneBattlefield) newPlayer.getZone(ZoneType.Battlefield)).setTriggers(true);
        }
        newGame.getTriggerHandler().clearSuppression(TriggerType.ChangesZone);

        for (Map.Entry<Card, Card> entry : cardMap.entrySet()) {
            Card origCard = entry.getKey();
            Card c = entry.getValue();
            // what the card has dealt and attacked: "hexproof as long as it has not dealt damage" is read from it
            c.getDamageHistory().copyFrom(origCard.getDamageHistory(), lenient::map);
            if (origCard.hasRemembered()) {
                for (Object o : origCard.getRemembered()) {
                    if (o instanceof GameObject) {
                        // Sometimes, a spell can "remember" a token card that's not in any zone
                        // (and thus wouldn't have been copied) - for example Swords to Plowshares
                        // remembering its target for LKI. Skip these to not crash in find().
                        if (o instanceof Card && ((Card)o).getZone() == null) {
                           continue;
                        }
                        // The same for an ability (a spell remembering itself or the ability that created it): the copy of
                        // the stack is only made below, so there is nothing to map it to yet.
                        if (o instanceof SpellAbility) {
                            continue;
                        }
                        // a card that is in a zone but was not copied is a stale object: the prepared-spell token an effect
                        // remembers is replaced by another object when it is cast, with the same id
                        if (o instanceof Card) {
                            final Card counterpart = counterpartById((Card) o);
                            if (counterpart == null) {
                                // a card the game no longer has (a token that ceased to exist, which still names a zone): what
                                // it was stands in for it, as for the cards a stack entry names
                                try {
                                    c.addRemembered(mapOrDetach((Card) o, gameObjectMap, newGame));
                                } catch (final RuntimeException e) {
                                    issue("unmapped-remembered", o + ": " + e);
                                }
                            } else {
                                c.addRemembered(counterpart);
                            }
                            continue;
                        }
                        c.addRemembered(find((GameObject) o));
                    } else {
                        System.err.println(c + " Remembered: " + o + "/" + o.getClass());
                        c.addRemembered(o);
                    }
                }
            }
            copyCast(origCard, c);
            // the cards that the card imprinted (Duplicant has the power, toughness and types of the creature it exiled)
            for (final Card imprinted : origCard.getImprintedCards()) {
                if (imprinted.getZone() == null) {
                    continue; // a token or a card that the game no longer has: nothing to map it to
                }
                final Card counterpart = counterpartById(imprinted);
                if (counterpart == null) {
                    issue("unmapped-imprinted", String.valueOf(imprinted));
                } else {
                    c.addImprintedCard(counterpart);
                }
            }
            for (SpellAbility sa : abilitiesOfAllStates(c)) {
                Player activatingPlayer = sa.getActivatingPlayer();
                if (activatingPlayer != null && activatingPlayer.getGame() != newGame) {
                    sa.setActivatingPlayer(gameObjectMap.map(activatingPlayer));
                }
                // The abilities of a token or a Clone are copied from the originals, targets included, and those are
                // objects of the original game: resolving with one of them changes the real game.
                clearTargets(sa);
            }
        }

        // after what the cards remember is copied: the expiry of some effects is on the cards that they remember
        copyEffectExpiry(newGame);

        // Undo effects first before calculating them below, to avoid them applying twice.
        // The effects hold the card they came from as it was when the state was last checked, and GameAction checks
        // with the copies a zone change made ("TODO filter out old copies from zone change"): such a source is a
        // different object than the card in the zone, with the same id. Find it by id too, and skip an effect whose
        // card is no longer in the game at all, there is nothing to undo for it in the copy.
        for (StaticEffect effect : origGame.getStaticEffects().getEffects()) {
            if (lenient.map(effect.getSource()) != null) {
                effect.removeMapped(lenient);
            }
        }

        if (origPhaseHandler.getCombat() != null) {
            newGame.getPhaseHandler().setCombat(new Combat(origPhaseHandler.getCombat(), gameObjectMap));
        }

        // the cards that remembering cards, stack entries and delayed triggers need and the game no longer has are copied once
        copyDelayedTriggers(origGame, newGame, gameObjectMap);

        if (copyStack) {
            // The stack goes in before the state-based actions run: a saga on its last chapter, a battle with no defense left
            // and a dungeon in its last room are kept by an ability of their own that is on the stack, and without it on
            // the stack they are put away in the copy.
            newGame.getAction().checkStaticAbilities();
        } else {
            newGame.getAction().checkStateEffects(true); //ensure state based effects and triggers are updated
        }
        newGame.getTriggerHandler().resetActiveTriggers();

        // The combat was copied while continuous effects were still undone, so a card that is not a creature right now
        // (a god without devotion) was listed as a possible attacker. Rebuild the constraints now they are applied.
        if (newGame.getPhaseHandler().getCombat() != null) {
            newGame.getPhaseHandler().getCombat().refreshAttackConstraints();
        }

        if (copyStack) {
            copyStack(origGame, newGame, gameObjectMap);
            newGame.getAction().checkStateEffects(true); // ensure state based effects and triggers are updated
            newGame.getTriggerHandler().resetActiveTriggers();
        }

        copySpellsCastThisTurn(newGame);

        if (advanceToPhase != null) {
            newGame.getPhaseHandler().devAdvanceToPhase(advanceToPhase, () -> GameSimulator.resolveStack(newGame, aiPlayer.getWeakestOpponent()));
        }

        return newGame;
    }

    /**
     * A delayed trigger ("exile it at the beginning of the next end step") waits in the game's trigger handler: each one is
     * copied to the new game's, with what it remembers mapped. One that cannot be copied is named as an issue, and a rollout
     * declines.
     */
    private void copyDelayedTriggers(Game origGame, Game newGame, IEntityMap map) {
        origGame.getTriggerHandler().copyDelayedTriggersTo(newGame.getTriggerHandler(), t -> {
            final Trigger copy = copyDelayedTrigger(t, map, newGame);
            if (copy == null) {
                issue("unsupported-delayed-trigger", t.getHostCard() + ": " + t.getParam("TriggerDescription") + " (" + stackFailure + ")");
            }
            return copy;
        }, p -> map.map(p));
    }

    /**
     * The copy of a delayed trigger for the new game: the trigger as the game made it ("spawned" by the ability that set it up,
     * with the objects it remembers), its host and players mapped. Null when that cannot be done faithfully.
     */
    private Trigger copyDelayedTrigger(final Trigger orig, final IEntityMap map, final Game newGame) {
        try {
            final SpellAbility spawning = orig.getSpawningAbility();
            if (spawning == null) {
                return failTrigger("no spawning ability");
            }
            final Card newHost = mapOrDetach(orig.getHostCard(), map, newGame);
            final Trigger copy = orig.copy(newHost, true);
            final List<Object> remembered = new ArrayList<>();
            for (final Object o : orig.getTriggerRemembered()) {
                remembered.add(mapTriggeringObject(o, map, newGame));
            }
            copy.setTriggerRemembered(remembered);
            final Player activator = spawning.getActivatingPlayer() == null ? null : map.map(spawning.getActivatingPlayer());
            if (spawning.getActivatingPlayer() != null && (activator == null || !newGame.getPlayers().contains(activator))) {
                // a copy would keep the player of the other game, and the trigger's controller is the player who spawned it
                return failTrigger("the player who set it up is not in the copy: " + spawning.getActivatingPlayer());
            }
            final SpellAbility newSpawning = spawning.copy(newHost, activator, true);
            newSpawning.setActivatingPlayer(activator);
            copy.setSpawningAbility(newSpawning);
            final SpellAbility overriding = copy.getOverridingAbility();
            if (overriding != null) {
                final Player overridingActivator = orig.getOverridingAbility().getActivatingPlayer();
                final Player mappedOverriding = overridingActivator == null ? null : map.map(overridingActivator);
                if (overridingActivator != null && (mappedOverriding == null || !newGame.getPlayers().contains(mappedOverriding))) {
                    return failTrigger("the player of its ability is not in the copy: " + overridingActivator);
                }
                overriding.setActivatingPlayer(mappedOverriding);
            }
            return copy;
        } catch (final RuntimeException e) {
            return failTrigger(String.valueOf(e));
        }
    }

    private Trigger failTrigger(final String reason) {
        stackFailure = reason;
        return null;
    }

    private void copyStack(Game origGame, Game newGame, IEntityMap map) {
        // The stack is listed from the top; copy it from the bottom up, because a spell that targets another spell
        // (a counterspell) can only be pointed at the copy of that spell once the copy exists.
        final List<SpellAbilityStackInstance> entries = new ArrayList<>();
        for (SpellAbilityStackInstance origEntry : origGame.getStack()) {
            entries.add(origEntry);
        }
        Collections.reverse(entries);
        for (SpellAbilityStackInstance origEntry : entries) {
            SpellAbility origSa = origEntry.getSpellAbility();
            SpellAbility newSa = null;
            if (origSa.isSpell()) {
                try {
                    final Card spellHost = counterpartById(origSa.getHostCard());
                    if (spellHost == null) {
                        throw new IllegalStateException("not in the copy: " + origSa.getHostCard());
                    }
                    newSa = findSAInCard(origSa, spellHost);
                } catch (final RuntimeException e) {
                    // a host that is not in the copy: leave this entry out rather than lose the whole copy
                    issue("failed-stack-spell", origSa.getHostCard() + ": " + e);
                    continue;
                }
                if (newSa == null) {
                    final Card newHost = counterpartById(origSa.getHostCard());
                    final StringBuilder have = new StringBuilder();
                    for (final SpellAbility cardSa : newHost.getAllSpellAbilities()) {
                        have.append(" | ").append(cardSa.getApi()).append(' ').append(cardSa.getDescription());
                    }
                    issue("failed-stack-spell", origSa.getHostCard() + " as " + origSa.getApi() + " '" + origSa.getDescription()
                            + "', the copy in " + newHost.getCurrentStateName() + " has" + have);
                }
            } else if (origSa.isActivatedAbility() && !origSa.isTrigger() && !origSa.isManaAbility()) {
                newSa = copyStackActivation(origSa, map, newGame);
                if (newSa == null) {
                    issue("unsupported-stack-ability", origSa.getHostCard() + " (activated, unmappable: " + stackFailure + ")");
                }
            } else if (origSa instanceof WrappedAbility) {
                newSa = copyStackTrigger((WrappedAbility) origSa, map, newGame);
                if (newSa == null) {
                    issue("unsupported-stack-ability", origSa.getHostCard() + " (trigger, unmappable: " + stackFailure + ")");
                }
            } else {
                // not copied from the stack yet
                issue("unsupported-stack-ability", origSa.getHostCard() + (origSa.isTrigger() ? " (trigger)" : " (activated)"));
            }
            if (newSa != null) {
                if (origSa.isSpell() && origSa.hasParam("WithoutManaCost") && !newSa.hasParam("WithoutManaCost")) {
                    // a spell cast for free is the card's ability with no mana in its cost, as the game made it
                    final SpellAbility free = newSa.copyWithNoManaCost(map.map(origSa.getActivatingPlayer()));
                    if (free != null) {
                        newSa = free;
                    }
                }
                if (origSa.getAlternativeCost() != null) {
                    newSa.setAlternativeCost(origSa.getAlternativeCost());
                }
                // kicker, buyback, entwine and the like that were paid when it was cast
                for (final forge.game.spellability.OptionalCost paid : origSa.getOptionalCosts()) {
                    if (!newSa.isOptionalCostPaid(paid)) {
                        newSa.addOptionalCost(paid);
                    }
                }
                newSa.setActivatingPlayer(map.map(origSa.getActivatingPlayer()));
                if (origSa.isSpell() && origSa.getApi() == ApiType.Charm && origSa.getSubAbility() != null
                        && newSa.getSubAbility() == null && !copyChosenModes(origSa, newSa)) {
                    // the card's own charm has no modes chosen, and putting that on the stack would not be the spell that was cast
                    issue("failed-stack-spell", origSa.getHostCard() + ": the chosen modes are not among the card's modes in the copy");
                    continue;
                }
                if (origSa.getXManaCostPaid() != null) {
                    newSa.setXManaCostPaid(origSa.getXManaCostPaid());
                }
                try {
                    SpellAbilityChoiceCopier.copyTargets(origSa, newSa, map::map);
                } catch (final RuntimeException e) {
                    // a target that is not in the copy (it left the game meanwhile): leave this entry out rather
                    // than lose the whole copy
                    clearTargets(newSa);
                    issues.add("failed-stack-targets");
                    continue;
                }
                // the stack counts an activation as it is added, and the copy of the card already has the history of this one
                final boolean countsAsActivated = origSa.isActivatedAbility() && !origSa.isTrigger();
                if (countsAsActivated) {
                    newSa.setCopied(true);
                }
                newGame.getStack().add(newSa);
                if (countsAsActivated) {
                    newSa.setCopied(false);
                }
                // after it is on the stack: adding a spell applies what the mana that paid for it does (a "when this mana is
                // spent" trigger, counters), which the copy already has, as the game applied it once when it was cast
                copyPayingMana(origSa, newSa, newGame);
                stackMap.put(origSa, newSa);
            }
        } 
    }

    /**
     * The abilities of every state of a card, including the faces that are not up and those under or over a copy effect.
     * Unlike Card.getAllSpellAbilities this avoids Card.getState, which gives a card that is a copy any face it lacks.
     */
    private static Iterable<SpellAbility> abilitiesOfAllStates(final Card c) {
        // Nearly every card has a single state, and copying is a hot path, so that case collects nothing twice.
        if (c.getCloneStates().isEmpty() && c.getStates().size() == 1 && c.getCurrentStateName() == CardStateName.Original) {
            return c.getSpellAbilities();
        }
        final Set<CardState> states = Sets.newLinkedHashSet();
        states.add(c.getCurrentState());
        for (final CardStateName name : c.getStates()) {
            states.add(c.getOriginalState(name));
        }
        for (final CardCloneStates clone : c.getCloneStates().values()) {
            states.addAll(clone.values());
        }
        // by identity: SpellAbility equality goes by id, which last known information copies share
        // in the order of the states, so that the abilities of a card and of its copy can be matched by position
        final Set<SpellAbility> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<SpellAbility> result = new ArrayList<>();
        for (final CardState state : states) {
            for (final SpellAbility sa : state.getSpellAbilities()) {
                if (seen.add(sa)) {
                    result.add(sa);
                }
            }
        }
        return result;
    }

    /** Drops the targets of an ability, of its sub-abilities and of its modes. */
    private static void clearTargets(final SpellAbility sa) {
        if (sa == null) {
            return;
        }
        if (sa.usesTargeting()) {
            sa.resetTargets();
        }
        clearTargets(sa.getSubAbility());
        sa.getAdditionalAbilities().values().forEach(GameCopier::clearTargets);
        sa.getAdditionalAbilityLists().values().forEach(list -> list.forEach(GameCopier::clearTargets));
    }

    private RegisteredPlayer clonePlayer(RegisteredPlayer p) {
        RegisteredPlayer clone = new RegisteredPlayer(p.getDeck());
        LobbyPlayer lp = p.getPlayer();
        if (!(lp instanceof LobbyPlayerAi)) {
            // TODO should probably also override them if they're normal AI
            lp = new LobbyPlayerAi(p.getPlayer().getName(), Sets.newHashSet(AIOption.USE_FULL_SIMULATION));
        }
        clone.setPlayer(lp);
        return clone;
    }

    private void copyGameState(Game newGame, Player aiPlayer) {
        // Copied cards keep their original ids (id order is AI-visible via
        // Card.compareTo and id-keyed collections; renumbering makes forked
        // games deterministically diverge from the mainline). Sync the fresh-id
        // counters first so ids created during or after the copy cannot collide.
        newGame.dangerouslySyncCardIdCounters(origGame);
        newGame.EXPERIMENTAL_RESTORE_SNAPSHOT = origGame.EXPERIMENTAL_RESTORE_SNAPSHOT;
        newGame.AI_TIMEOUT = origGame.AI_TIMEOUT;
        newGame.setAge(origGame.getAge());

        // TODO countersAddedThisTurn

        if (origGame.getStartingPlayer() != null) {
            newGame.setStartingPlayer(playerMap.get(origGame.getStartingPlayer()));
        }
        if (origGame.getMonarch() != null) {
            newGame.setMonarch(playerMap.get(origGame.getMonarch()));
        }
        if (origGame.getMonarchBeginTurn() != null) {
            newGame.setMonarchBeginTurn(playerMap.get(origGame.getMonarchBeginTurn()));
        }
        if (origGame.getHasInitiative() != null) {
            newGame.setHasInitiative(playerMap.get(origGame.getHasInitiative()));
        }
        if (origGame.getDayTime() != null) {
            newGame.setDayTime(origGame.getDayTime());
        }

        final CardCollectionView battlefield = origGame.getCardsIncludePhasingIn(ZoneType.Battlefield);
        for (ZoneType zone : ZONES) {
            final CardCollectionView cards = zone == ZoneType.Battlefield ? battlefield : origGame.getCardsIn(zone);
            for (Card card : cards) {
                addCard(newGame, zone, card, aiPlayer);
            }
            // TODO CardsAddedThisTurn is now messed up
        }
        gameObjectMap = new CopiedGameObjectMap(newGame);

        for (Card card : battlefield) {
            Card otherCard = cardMap.get(card);
            otherCard.setGameTimestamp(card.getGameTimestamp());
            otherCard.setLayerTimestamp(card.getLayerTimestamp());
            otherCard.setSickness(card.hasSickness());
            otherCard.setState(card.getCurrentStateName(), false);
            if (card.isAttachedToEntity()) {
                final GameEntity host = card.getEntityAttachedTo();
                // A phased-out attachment can still point to a token that ceased to exist.
                final GameEntity copiedHost = card.isPhasedOut() && host instanceof Card
                        ? cardMap.get(host) : gameObjectMap.map(host);
                if (copiedHost != null) {
                    otherCard.setEntityAttachedTo(copiedHost);
                    copiedHost.addAttachedCard(otherCard);
                }
            }
            if (card.getCrewedByThisTurn() != null) {
                otherCard.setCrewedByThisTurn(card.getCrewedByThisTurn());
            }
            if (card.getCloneOrigin() != null) {
                otherCard.setCloneOrigin(cardMap.get(card.getCloneOrigin()));
            }
            if (card.getHaunting() != null) {
                otherCard.setHaunting(cardMap.get(card.getHaunting()));
            }
            if (card.getSaddledByThisTurn() != null) {
                otherCard.setSaddledByThisTurn(card.getSaddledByThisTurn());
            }
            if (card.isPaired()) {
                otherCard.setPairedWith(cardMap.get(card.getPairedWith()));
            }
            if (card.getCopiedPermanent() != null) {
                // TODO would it be safe to simply reuse the prototype?
                otherCard.setCopiedPermanent(new CardCopyService(card.getCopiedPermanent()).copyCard(false));
            }
            // TODO: Verify that the above relationships are preserved bi-directionally or not.
        }

        // A permanent can count cards exiled with it (e.g. Veteran Survivor).
        // Restore simple, non-returning graveyard exiles; delayed return commands
        // are separate state and must not be reconstructed from this link alone.
        IEntityMap exileMap = null;
        for (final Card exiled : origGame.getCardsIn(ZoneType.Exile)) {
            final Card host = exiled.getExiledWith();
            final SpellAbility cause = exiled.getExiledSA();
            if (host == null || !host.isInPlay() || cause == null || cause.getHostCard() != host
                    || !host.getExiledCards().contains(exiled) || host.getUntilLeavesBattlefield().contains(exiled)
                    || !"Graveyard".equals(cause.getParam("Origin")) || !"Exile".equals(cause.getParam("Destination"))
                    || cause.hasParam("Duration") || cause.hasParam("ReturnAbility") || cause.hasAdditionalAbility("ReturnAbility")
                    || cause.getSubAbility() != null) {
                continue;
            }
            final Card copiedHost = cardMap.get(host);
            final Card copiedExiled = cardMap.get(exiled);
            if (copiedHost == null || copiedExiled == null) {
                continue;
            }
            final SpellAbility copiedCause = cause.copy(copiedHost, true);
            copiedCause.setActivatingPlayer(playerMap.get(cause.getActivatingPlayer()));
            copiedCause.resetTargets();
            if (exileMap == null) {
                exileMap = lenientMap(newGame);
            }
            for (final GameObject target : cause.getTargets()) {
                final GameObject mapped = exileMap.map(target);
                if (mapped != null) {
                    copiedCause.getTargets().add(mapped);
                }
            }
            copiedHost.addExiledCard(copiedExiled);
            copiedExiled.setExiledWith(copiedHost);
            copiedExiled.setExiledBy(playerMap.get(exiled.getExiledBy()));
            copiedExiled.setExiledSA(copiedCause);
        }

        for (Card card : origGame.getCardsIn(ZoneType.Command)) {
            Card otherCard = cardMap.get(card);
            if (card.getEffectSource() != null) {
                // this matters for correct MayPlay matching
                otherCard.setEffectSource(cardMap.get(card.getEffectSource()));
            }
        }

        // Planechase: the planes sit in the command zone, but which of them are face up is a field of the game
        if (origGame.getActivePlanes() != null) {
            final List<Card> planes = new ArrayList<>();
            for (Card plane : origGame.getActivePlanes()) {
                planes.add(plane == null ? null : cardMap.get(plane));
            }
            newGame.setActivePlanes(planes);
        }

        copyLeftThisTurn(newGame, aiPlayer);
        copyMana(newGame, aiPlayer);
        copyTempControllerExpiry(newGame);
    }

    // a creature that was taken until end of turn must go back at the end of the turn in the copy, nothing else carries that over
    private void copyTempControllerExpiry(final Game newGame) {
        for (final Map.Entry<Card, Card> e : cardMap.entrySet()) {
            final Card orig = e.getKey();
            final Card copy = e.getValue();
            // most cards have none: not worth a view of the map for each, in every copy of every rollout
            if (!orig.hasTempControllers()) {
                continue;
            }
            for (final Long stamp : orig.getTempControllers().keySet()) {
                final String end = orig.getTempControllerEnd(stamp);
                // the cards that took it, which keep it as one of the ones they took
                final List<Card> takers = new ArrayList<>();
                for (final Map.Entry<Card, Card> h : cardMap.entrySet()) {
                    if (h.getKey().getGainControlTargets().contains(orig)) {
                        takers.add(h.getValue());
                        h.getValue().addGainControlTarget(copy);
                    }
                }
                // all that the command of the effect does, the marker for the sacrifice choice that it sets included
                final GameCommand back = () -> {
                    if (StaticAbilityCantGainControl.cantGainControl(copy)) {
                        return;
                    }
                    if (copy.isInPlay()) {
                        copy.removeTempController(stamp);
                        newGame.getAction().controllerChangeZoneCorrection(copy);
                    }
                    for (final Card taker : takers) {
                        taker.removeGainControlTargets(copy);
                    }
                    copy.removeChangedSVars(stamp, 0);
                };
                final List<String> ways = end == null ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(end.split(",")));
                final boolean forever = ways.size() == 1 && ways.get(0).equals("Forever");
                boolean known = !ways.isEmpty();
                boolean byHost = false;
                for (final String way : ways) {
                    final boolean hostWay = way.equals("LeavesPlay") || way.equals("Untap") || way.equals("LoseControl");
                    byHost |= hostWay;
                    known &= hostWay || way.equals("EOT") || way.equals("EndOfCombat") || forever;
                }
                if (forever) {
                    continue; // nothing ends it, so there is nothing to register
                }
                if (!known || (byHost && takers.isEmpty())) {
                    // the control stays for good in the copy
                    issue("unsupported-temp-controller", copy.getName() + " until " + end);
                    continue;
                }
                // each way the effect registered its command in the game, the card that took it for the ones that are about it
                for (final String way : ways) {
                    if (way.equals("EOT")) {
                        newGame.getEndOfTurn().addUntil(back);
                    } else if (way.equals("EndOfCombat")) {
                        newGame.getEndOfCombat().addUntil(back);
                    } else {
                        for (final Card taker : takers) {
                            if (way.equals("LeavesPlay")) {
                                taker.addLeavesPlayCommand(back);
                            } else if (way.equals("Untap")) {
                                taker.addUntapCommand(back);
                            } else {
                                taker.addChangeControllerCommand(back);
                            }
                        }
                    }
                }
            }
        }
    }

    // the mana in the pools, naming the copied card, ability and player instead of the original ones
    /**
     * The copy of one mana: its player, the source card (a stand-in for what it was when that is gone, a sacrificed Treasure)
     * and a copy of the mana ability that keeps what the original has gained while playing. Null, with an issue, when the
     * copy cannot have it without sharing the original's.
     */
    private Mana copyOfMana(final Mana m, final Player newPlayer, final Game newGame, final Player aiPlayer,
                            final Map<SpellAbility, SpellAbility> counterparts) {
        // the mana keeps a last-known copy of its source, the card itself is what the copy has a counterpart of
        final Card lki = m.getSourceCard();
        final Card origSource = lki == null ? null : origGame.findById(lki.getId());
        Card newSource = origSource == null ? null : cardMap.get(origSource);
        final Player newOwner = m.getPlayer() == null ? null : playerMap.get(m.getPlayer());
        if (newSource == null && lki != null) {
            // the source is gone (a sacrificed Treasure): the mana still is, with a detached copy of the source
            // as the game remembers it, that is in no zone of the copy
            final Player lkiOwner = lki.getOwner() == null ? null : playerMap.get(lki.getOwner());
            newSource = createCardCopy(newGame, lkiOwner == null ? newPlayer : lkiOwner, lki, aiPlayer);
        }
        if ((lki != null && newSource == null) || (m.getPlayer() != null && newOwner == null)) {
            // sharing the original's mana would let the copy spend it in the real game
            issues.add("unmapped-mana");
            return null;
        }
        final AbilityManaPart origPart = m.getManaAbility();
        SpellAbility newSourceSA = null;
        if (origPart != null && newSource != null) {
            // a source that is gone is copied afresh for each mana, so its ability is not shared between them
            final SpellAbility key = origSource == null ? null : origPart.getSourceSA();
            if (key != null && counterparts.containsKey(key)) {
                newSourceSA = counterparts.get(key);
            } else {
                newSourceSA = counterpartOfSourceSA(origPart, origSource != null ? origSource : lki, newSource);
                if (key != null) {
                    counterparts.put(key, newSourceSA);
                }
            }
        }
        if (newSourceSA == null && origPart != null && origPart.getSourceSA() != null && newSource != null) {
            // no ability of the card is the one that made the mana (a spell that has left the stack, a copy of an
            // ability): a copy of that ability on the copied source does what it did for the trigger when spent
            newSourceSA = origPart.getSourceSA().copy(newSource, true);
        }
        final AbilityManaPart newPart = origPart == null || newSource == null ? null
                : origPart.copyForGameCopy(newSource, newSourceSA);
        return new Mana(m.getColor(), newSource, newPart, newOwner);
    }

    private void copyMana(final Game newGame, final Player aiPlayer) {
        // the counterpart of an ability is looked up once: a pool holds many mana of one source, and the lookup lists every ability
        final Map<SpellAbility, SpellAbility> counterparts = new IdentityHashMap<>();
        for (Player origPlayer : origGame.getPlayers()) {
            final Player newPlayer = playerMap.get(origPlayer);
            for (Mana m : origPlayer.getManaPool()) {
                final Mana copied = copyOfMana(m, newPlayer, newGame, aiPlayer, counterparts);
                if (copied != null) {
                    newPlayer.getManaPool().addManaNoEvent(copied);
                }
            }
        }
    }

    // the ability of the copied card that is the one the part came from (a part keeps its ability for the trigger when
    // the mana is spent), null when the part was not made by an ability of the card
    private static SpellAbility counterpartOfSourceSA(final AbilityManaPart part, final Card origSource, final Card newSource) {
        final SpellAbility sourceSA = part.getSourceSA();
        if (sourceSA == null || origSource == null || newSource == null) {
            return null;
        }
        final List<SpellAbility> origAbilities = Lists.newArrayList();
        for (SpellAbility sa : abilitiesOfAllStates(origSource)) {
            collectWithSubAbilities(sa, origAbilities);
        }
        final List<SpellAbility> newAbilities = Lists.newArrayList();
        for (SpellAbility sa : abilitiesOfAllStates(newSource)) {
            collectWithSubAbilities(sa, newAbilities);
        }
        for (int i = 0; i < origAbilities.size() && i < newAbilities.size(); i++) {
            // a source that is gone is known by its last-known copy, whose abilities are the same but not the same objects
            if (origAbilities.get(i) == sourceSA || origAbilities.get(i).equals(sourceSA)) {
                return newAbilities.get(i);
            }
        }
        return null;
    }

    private static void collectWithSubAbilities(final SpellAbility sa, final List<SpellAbility> result) {
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            result.add(s);
        }
    }

    // an effect card that ends with the turn, or when its host leaves, in the game must do so in the copy too: nothing else carries that over
    private void copyEffectExpiry(final Game newGame) {
        for (Player p : newGame.getPlayers()) {
            for (final Card eff : new ArrayList<>(p.getCardsIn(ZoneType.Command))) {
                final String duration = eff.getSVar("EffectDuration");
                if (duration.isEmpty()) {
                    continue;
                }
                final GameCommand end = () -> {
                    newGame.getAction().exileEffect(eff);
                    // a damage prevention shield was shown on what it protects
                    for (final Object o : eff.getRemembered()) {
                        if (o instanceof GameEntity) {
                            ((GameEntity) o).getView().updatePreventNextDamage((GameEntity) o);
                        }
                    }
                };
                final Card host = eff.getEffectSource();
                if (duration.equals("EndOfTurn") || duration.equals("UntilEndOfTurn") || duration.equals("End")) {
                    newGame.getEndOfTurn().addUntil(end);
                } else if (duration.equals("UntilEndOfCombat")) {
                    newGame.getEndOfCombat().addUntil(end);
                } else if (duration.equals("UntilYourNextTurn")) {
                    // as the game does it: when the cleanup step of the turn before its controller's next ends
                    newGame.getCleanup().addUntil(eff.getController(), end);
                } else if (duration.equals("UntilYourNextEndStep")) {
                    newGame.getEndOfTurn().addUntil(eff.getController(), end);
                } else if (duration.equals("UntilEndOfCombatYourNextTurn")) {
                    newGame.getEndOfCombat().registerUntilEnd(eff.getController(), end);
                } else if (duration.equals("UntilYourNextUpkeep")) {
                    newGame.getUpkeep().addUntil(eff.getController(), end);
                } else if (duration.equals("UntilTheEndOfYourNextUpkeep")) {
                    if (newGame.getPhaseHandler().is(PhaseType.UPKEEP)) {
                        newGame.getUpkeep().registerUntilEnd(eff.getController(), end);
                    } else {
                        newGame.getUpkeep().addUntilEnd(eff.getController(), end);
                    }
                } else if (duration.equals("UntilTheEndOfYourNextUntap")) {
                    newGame.getUntap().addUntilEnd(eff.getController(), end);
                } else if (duration.equals("UntilNextEndStep")) {
                    newGame.getEndOfTurn().addAt(end);
                } else if (duration.equals("UntilTheEndOfYourNextTurn")) {
                    if (newGame.getPhaseHandler().isPlayerTurn(eff.getController())) {
                        newGame.getEndOfTurn().registerUntilEnd(eff.getController(), end);
                    } else {
                        newGame.getEndOfTurn().addUntilEnd(eff.getController(), end);
                    }
                } else if (duration.equals("ThisTurnAndNextTurn")) {
                    newGame.getEndOfTurn().addUntil(() -> newGame.getEndOfTurn().addUntil(end));
                } else if (duration.equals("UntilStateBasedActionChecked")) {
                    newGame.addSBACheckedCommand(end);
                } else if (host != null && (duration.equals("UntilLoseControlOfHost") || duration.equals("AsLongAsControl")
                        || duration.equals("AsLongAsInPlay") || duration.equals("UntilUntaps"))) {
                    // the ways that the host ends it, as the game registers them
                    host.addLeavesPlayCommand(end);
                    if (duration.equals("UntilLoseControlOfHost") || duration.equals("AsLongAsControl")) {
                        host.addChangeControllerCommand(end);
                    }
                    if (duration.equals("AsLongAsControl") || duration.equals("AsLongAsInPlay") || duration.equals("UntilUntaps")) {
                        host.addPhaseOutCommand(end);
                    }
                    if (duration.equals("UntilUntaps")) {
                        host.addUntapCommand(end);
                    }
                } else if (duration.equals("UntilRememberedLeavesPlay")) {
                    // an effect that lasts as long as the card that it is for is in play: the card has the cleanup
                    for (final Object o : eff.getRemembered()) {
                        if (o instanceof Card) {
                            ((Card) o).addLeavesPlayCommand(end);
                        }
                    }
                } else if (duration.equals("UntilRememberedLeavesPlayOrUnattached")) {
                    // as long as the card is attached: it is the one that ends the effect when it leaves or lets go
                    for (final Object o : eff.getRemembered()) {
                        if (o instanceof Card) {
                            ((Card) o).addLeavesPlayCommand(end);
                            ((Card) o).addUnattachCommand(end);
                        }
                    }
                } else if (duration.startsWith("UntilHostLeavesPlay") && host != null) {
                    host.addLeavesPlayCommand(end);
                    if (duration.equals("UntilHostLeavesPlayOrEOT")) {
                        newGame.getEndOfTurn().addUntil(end);
                    } else if (duration.equals("UntilHostLeavesPlayOrEndOfCombat")) {
                        newGame.getEndOfCombat().addUntil(end);
                    } else if (!duration.equals("UntilHostLeavesPlay")) {
                        issue("unsupported-effect-duration", eff.getName() + " (" + duration + ")");
                    }
                } else {
                    issue("unsupported-effect-duration", eff.getName() + " (" + duration + ")");
                }
            }
        }
    }

    // how often the abilities of a card ran this turn and this game, so that a limit of once each turn still holds
    private void copyActivationHistory(final Card orig, final Card copy) {
        if (orig.getAbilityActivatedThisTurn().isEmpty() && orig.getAbilityActivatedThisGame().isEmpty()
                && orig.getAbilityResolvedThisTurn().isEmpty()) {
            return;
        }
        final Map<SpellAbility, SpellAbility> counterparts = new IdentityHashMap<>();
        // the abilities under and over a copy effect too: the ones of a Clone, which ran before it was copied
        final List<SpellAbility> origAbilities = Lists.newArrayList(abilitiesOfAllStates(orig));
        final List<SpellAbility> newAbilities = Lists.newArrayList(abilitiesOfAllStates(copy));
        for (int i = 0; i < origAbilities.size() && i < newAbilities.size(); i++) {
            counterparts.put(origAbilities.get(i), newAbilities.get(i));
        }
        final List<Trigger> origTriggers = Lists.newArrayList(orig.getTriggers());
        final List<Trigger> newTriggers = Lists.newArrayList(copy.getTriggers());
        for (int i = 0; i < origTriggers.size() && i < newTriggers.size(); i++) {
            final SpellAbility executed = origTriggers.get(i).getOverridingAbility();
            final SpellAbility copiedExecuted = newTriggers.get(i).getOverridingAbility();
            if (executed != null && copiedExecuted != null) {
                counterparts.put(executed, copiedExecuted);
            }
        }
        // the ability that a replacement effect runs (a land that enters tapped) counts as having resolved too
        final List<ReplacementEffect> origReplacements = Lists.newArrayList(orig.getReplacementEffects());
        final List<ReplacementEffect> newReplacements = Lists.newArrayList(copy.getReplacementEffects());
        for (int i = 0; i < origReplacements.size() && i < newReplacements.size(); i++) {
            final SpellAbility executed = origReplacements.get(i).getOverridingAbility();
            final SpellAbility copiedExecuted = newReplacements.get(i).getOverridingAbility();
            if (executed != null && copiedExecuted != null) {
                counterparts.put(executed, copiedExecuted);
            }
        }
        copyActivations(orig.getAbilityActivatedThisTurn(), copy.getAbilityActivatedThisTurn(), counterparts);
        copyActivations(orig.getAbilityActivatedThisGame(), copy.getAbilityActivatedThisGame(), counterparts);
        copyActivations(orig.getAbilityResolvedThisTurn(), copy.getAbilityResolvedThisTurn(), counterparts);
    }

    private void copyActivations(final ActivationTable from, final ActivationTable to, final Map<SpellAbility, SpellAbility> counterparts) {
        for (Table.Cell<SpellAbility, Optional<StaticAbility>, Multiset<Player>> cell : from.cellSet()) {
            final SpellAbility newSa = counterparts.get(cell.getRowKey());
            // an ability that another card's static ability granted would need that static mapped too
            if (!activationMatters(cell.getRowKey())) {
                continue;
            }
            if (newSa == null || cell.getColumnKey().isPresent()) {
                issue("unsupported-activation-history", String.valueOf(cell.getRowKey().getHostCard()) + ": " + cell.getRowKey());
                continue;
            }
            final Multiset<Player> activators = HashMultiset.create();
            for (Multiset.Entry<Player> e : cell.getValue().entrySet()) {
                // no player on record stays that way
                final Player mapped = e.getElement() == null ? null : playerMap.get(e.getElement());
                if (mapped != null || e.getElement() == null) {
                    activators.add(mapped, e.getCount());
                }
            }
            to.put(newSa, Optional.empty(), activators);
        }
    }


    // storm counts and "second spell this turn" conditions read the spells cast this turn
    private void copySpellsCastThisTurn(Game newGame) {
        // copying the stack has recorded its spells already: start over so that each is there once
        newGame.getStack().getSpellsCastThisTurn().clear();
        for (SpellAbility origSa : new ArrayList<>(origGame.getStack().getSpellsCastThisTurn())) {
            try {
                final Card host = origSa.getHostCard();
                final Card now = host == null ? null : origGame.findById(host.getId());
                Card base = now == null ? null : cardMap.get(now);
                final Player activator = origSa.getActivatingPlayer() == null ? null : playerMap.get(origSa.getActivatingPlayer());
                if (base == null && now == null && host != null && activator != null) {
                    // the card is gone from the game (a token spell that has resolved): the history knows it as it was
                    base = createCardCopy(newGame, host.getOwner() == null ? activator : playerMap.get(host.getOwner()), host, null);
                }
                if (base == null || activator == null) {
                    issues.add("failed-spell-history");
                    continue;
                }
                final SpellAbility newSa = origSa.copy(CardCopyService.getLKICopy(base), true);
                if (newSa == null) {
                    issues.add("failed-spell-history");
                    continue;
                }
                newSa.setActivatingPlayer(activator);
                clearTargets(newSa);
                newGame.getStack().getSpellsCastThisTurn().add(newSa);
            } catch (final RuntimeException e) {
                // the history is a refinement: a spell that cannot be rebuilt is left out and named in the issues
                issues.add("failed-spell-history");
            }
        }
    }

    /**
     * What left the battlefield and the graveyard this turn: revolt (Fatal Push, Narnam Renegade), morbid and the like
     * read it. Without it a play that depends on it is judged in a game where nothing has happened this turn.
     */
    private void copyLeftThisTurn(Game newGame, Player aiPlayer) {
        for (int pass = 0; pass < 2; pass++) {
            final List<Card> origList = pass == 0 ? origGame.getLeftBattlefieldThisTurn() : origGame.getLeftGraveyardThisTurn();
            for (Card lki : new ArrayList<>(origList)) {
                try {
                    final Card now = origGame.findById(lki.getId());
                    Card base = now == null ? null : cardMap.get(now);
                    if (base != null && base.getCurrentStateName() != lki.getCurrentStateName()) {
                        // it left in another face than it has now (a double-faced card that came back transformed)
                        base = null;
                    }
                    if (base == null) {
                        // a token (it ceased to exist): rebuild it from the last known information
                        final Player owner = playerMap.get(lki.getOwner());
                        if (owner == null) {
                            continue;
                        }
                        base = createCardCopy(newGame, owner, lki, aiPlayer);
                        // it left in the face it had then
                        if (base.getCurrentStateName() != lki.getCurrentStateName() && base.hasState(lki.getCurrentStateName())) {
                            base.setState(lki.getCurrentStateName(), false);
                        }
                    }
                    final Card copy = CardCopyService.getLKICopy(base);
                    // it left as a copy of another card (a Metamorph that was Cloud) and is its own card now: the copy effects
                    // it had then are part of what it was
                    if (!copy.getCloneStates().keySet().equals(lki.getCloneStates().keySet())) {
                        copy.removeCloneStates();
                        for (final Map.Entry<Long, CardCloneStates> e : lki.getCloneStates().entrySet()) {
                            copy.addCloneState(e.getValue().copy(copy, true), e.getKey());
                        }
                    }
                    // the last known information of a copy effect holds the copied characteristics in its own face, not as
                    // copy states, so what it was is carried over face to face
                    if (!lki.getName().equals(copy.getName())) {
                        copy.getCurrentState().copyFrom(lki.getCurrentState(), true);
                    }
                    final Player controller = lki.getController() == null ? null : playerMap.get(lki.getController());
                    if (controller != null && !controller.equals(copy.getController())) {
                        copy.setController(controller, copy.getGameTimestamp());
                    }
                    if (pass == 0) {
                        newGame.addLeftBattlefieldThisTurn(copy);
                    } else {
                        newGame.addLeftGraveyardThisTurn(copy);
                    }
                } catch (final RuntimeException e) {
                    // history is a refinement: a card that cannot be rebuilt is left out
                }
            }
        }
    }

    private static PaperCard hidden_info_card = new PaperCard(CardRules.fromScript(Lists.newArrayList("Name:hidden", "Types:Artifact", "Oracle:")), "", CardRarity.Common);
    private static final boolean PRUNE_HIDDEN_INFO = false;
    private static final boolean USE_FROM_PAPER_CARD = true;
    private Card createCardCopy(Game newGame, Player newOwner, Card c, Player aiPlayer) {
        if (c.isToken() && !c.isImmutable()) {
            Card result = new TokenInfo(c).makeOneToken(newOwner, c.getId());
            new CardCopyService(c).copyCopiableCharacteristics(result, null, null);
            // a token with more than one face (the prepared spell of a card, a transformed Incubator token) is made from the
            // face it shows: its other faces are the card's own, so each face is copied as it is
            if (c.getStates().size() > 1) {
                for (final CardStateName state : c.getStates()) {
                    if (!result.hasState(state)) {
                        result.addAlternateState(state, false);
                    }
                    result.getState(state).copyFrom(c.getState(state), true);
                }
            }
            // a token copy of a transforming (or otherwise multi-faced) permanent has its other faces too, and may be
            // showing one of them: without them it cannot be put back in the state it is in
            for (final CardStateName state : c.getStates()) {
                if (!result.hasState(state)) {
                    result.addAlternateState(state, false);
                    result.getState(state).copyFrom(c.getState(state), false);
                }
            }
            result.setBackSide(c.isBackSide());
            // a card that is exiled as a token (the prepared spell of a card) is in its other face, or it would not stay in exile
            if (result.getCurrentStateName() != c.getCurrentStateName() && result.hasState(c.getCurrentStateName())) {
                result.setState(c.getCurrentStateName(), false);
            }
            return result;
        }
        if (USE_FROM_PAPER_CARD && !c.isImmutable() && c.getPaperCard() != null) {
            Card newCard;
            if (PRUNE_HIDDEN_INFO && aiPlayer != null && !c.getView().canBeShownTo(aiPlayer.getView())
                    && c != c.getOwner().getKnownTopCard()) {
                // TODO also check REVEALED_CARDS memory
                newCard = new Card(c.getId(), hidden_info_card, newGame);
                newCard.setOwner(newOwner);
            } else {
                newCard = CardFactory.getCard(c.getPaperCard(), newOwner, c.getId(), newGame);
                // what the game stored in the card's SVars while it was in play (Desert Were-Worm's switch for its extra combat)
                // is not in the script it was made from
                // (face by face: the face that is up is not always the one that the new card starts with, a transformed
                // planeswalker's other side would be written into its front)
                for (final forge.card.CardStateName face : c.getStates()) {
                    if (c.isCloned() || !newCard.getStates().contains(face)) {
                        continue;
                    }
                    final forge.game.card.CardState origFace = c.getState(face);
                    final forge.game.card.CardState newFace = newCard.getState(face);
                    for (final Map.Entry<String, String> e : origFace.getSVars().entrySet()) {
                        if (!e.getValue().equals(newFace.getSVar(e.getKey()))) {
                            newFace.setSVar(e.getKey(), e.getValue());
                        }
                    }
                }
            }
            newCard.setCommander(c.isCommander());
            return newCard;
        }

        // TODO: The above is very expensive and accounts for the vast majority of GameCopier execution time.
        // The issue is that it requires parsing the original card from scratch from the paper card. We should
        // improve the copier to accurately copy the card from its actual state, so that the paper card shouldn't
        // be needed. Once the below code accurately copies the card, remove the USE_FROM_PAPER_CARD code path.
        Card newCard;
        if (c instanceof DetachedCardEffect)
            newCard = new DetachedCardEffect((DetachedCardEffect) c, newGame, false);
        else
            newCard = new Card(c.getId(), c.getPaperCard(), newGame);
        newCard.setGamePieceType(c.getGamePieceType());
        newCard.setOwner(newOwner);
        newCard.setName(c.getName());
        newCard.setCommander(c.isCommander());
        // an effect card with another face (the speed effect turns into Max Speed!) needs every face, the current one is set last
        int faces = 0;
        for (CardStateName ignored : c.getStates()) {
            faces++;
        }
        if (faces > 1) {
            for (CardStateName name : c.getStates()) {
                if (name != CardStateName.Original) {
                    newCard.addAlternateState(name, false);
                }
                copyFace(c, c.getOriginalState(name), newCard.getOriginalState(name), newCard);
            }
            newCard.setState(c.getCurrentStateName(), false);
            newCard.setSVars(c.getSVars());
            return newCard;
        }
        newCard.setType(new CardType(c.getType()));
        // only its own statics: those that trait changes added (a player's hexproof) come back with the copied changes
        for (StaticAbility stAb : c.getCurrentState().getOwnStaticAbilities()) {
            newCard.addStaticAbility(stAb.copy(newCard, true));
        }
        for (SpellAbility sa : c.getSpellAbilities()) {
            SpellAbility saCopy = sa.copy(newCard, true);
            if (saCopy != null) {
                newCard.addSpellAbility(saCopy);
            } else {
                System.err.println(sa.toString());
            }
        }
        // an effect card works through these: the monarch's draw, a regeneration shield, a damage prevention
        // only its own, those that trait changes added (a player's protection) come back with the player's keywords
        for (Trigger t : c.getCurrentState().getOwnTriggers()) {
            newCard.addTrigger(copyTrigger(c, t, newCard));
        }
        for (ReplacementEffect re : c.getCurrentState().getOwnReplacementEffects()) {
            newCard.addReplacementEffect(re.copy(newCard, true));
        }
        newCard.setColor(c.getColor());
        newCard.setSVars(c.getSVars());

        return newCard;
    }

    // copies what a face of an effect card is and does
    // a trigger for the new host, with how often it has run this turn (the speed of a player rises once a turn)
    private static Trigger copyTrigger(Card origHost, Trigger t, Card newHost) {
        final Trigger copy = t.copy(newHost, true);
        final SpellAbility executed = t.getOverridingAbility();
        final SpellAbility copiedExecuted = copy.getOverridingAbility();
        if (executed != null && copiedExecuted != null) {
            for (int i = origHost.getAbilityActivatedThisTurn(executed); i > 0; i--) {
                newHost.addAbilityActivated(copiedExecuted);
            }
        }
        return copy;
    }

    private static void copyFace(Card orig, CardState from, CardState to, Card host) {
        to.setSVars(new HashMap<>(from.getSVars()));
        to.setName(from.getName());
        to.setImageKey(from.getImageKey());
        to.setType(new CardType(from.getType()));
        to.setColor(from.getColor());
        for (StaticAbility stAb : from.getOwnStaticAbilities()) {
            to.addStaticAbility(stAb.copy(host, true));
        }
        for (SpellAbility sa : from.getSpellAbilities()) {
            SpellAbility saCopy = sa.copy(host, true);
            if (saCopy != null) {
                to.addSpellAbility(saCopy);
            }
        }
        for (Trigger t : from.getOwnTriggers()) {
            to.addTrigger(copyTrigger(orig, t, host));
        }
        for (ReplacementEffect re : from.getOwnReplacementEffects()) {
            to.addReplacementEffect(re.copy(host, true));
        }
    }

    /**
     * How a permanent was cast, which what it has reads: a dashed creature has haste, an escaped one is exiled when it would
     * leave, a kicked one counts its kicker. The copy of the ability keeps the way (the alternative or optional costs), not
     * what was paid or chosen for it.
     */
    private void copyCast(final Card orig, final Card copy) {
        if (!orig.isInPlay() || orig.getCastSA() == null) {
            return;
        }
        try {
            final forge.game.zone.Zone from = orig.getCastFrom();
            if (from != null && from.getPlayer() != null && playerMap.get(from.getPlayer()) != null) {
                copy.setCastFrom(playerMap.get(from.getPlayer()).getZone(from.getZoneType()));
            }
            final SpellAbility origSa = orig.getCastSA();
            final Player activator = origSa.getActivatingPlayer() == null ? null : playerMap.get(origSa.getActivatingPlayer());
            final SpellAbility castSa = activator == null ? origSa.copy(copy, true) : origSa.copy(copy, activator, true);
            castSa.resetPaidHash();
            castSa.resetTargets();
            // the copy of an ability still holds the cards of the game it came from: the ones that convoked or were sacrificed
            // to emerge, and the very collection of the first, which the copy would otherwise change in the original game
            final Game newGame = copy.getGame();
            // a card that is no longer in the game (a token sacrificed to emerge) is stood in for by what it was
            castSa.takeCastCardsFrom(origSa, c -> mapOrDetach(c, null, newGame));
            copyPayingMana(origSa, castSa, newGame);
            for (final forge.game.spellability.OptionalCost paid : origSa.getOptionalCosts()) {
                if (!castSa.isOptionalCostPaid(paid)) {
                    castSa.addOptionalCost(paid);
                }
            }
            copy.setCastSA(castSa);
        } catch (final RuntimeException e) {
            issue("failed-cast-sa", orig + ": " + e);
        }
    }

    /**
     * The mana that paid for an ability, as the copy's own records: the player who spent it, the card it came from (what that
     * was if it is gone, a Treasure that was sacrificed for it) and the mana ability that made it.
     */
    private void copyPayingMana(final SpellAbility orig, final SpellAbility copy, final Game newGame) {
        // the copy of an ability lists the original's mana: none of it may stay if the copy cannot be made
        copy.getPayingMana().clear();
        try {
            final List<Mana> spent = new ArrayList<>();
            final Map<SpellAbility, SpellAbility> counterparts = new IdentityHashMap<>();
            for (final Mana m : orig.getPayingMana()) {
                final Player payer = m.getPlayer() == null ? null : playerMap.get(m.getPlayer());
                final Mana copied = copyOfMana(m, payer, newGame, null, counterparts);
                if (copied == null) {
                    // copyOfMana has said why; a spell paid with mana the copy cannot have is not the original's
                    return;
                }
                spent.add(copied);
            }
            copy.getPayingMana().addAll(spent);
        } catch (final RuntimeException e) {
            issue("failed-cast-sa", orig.getHostCard() + ": the mana spent: " + e);
        }
    }

    private void addCard(Game newGame, ZoneType zone, Card c, Player aiPlayer) {
        final Player owner = playerMap.get(c.getOwner());
        final Card newCard = createCardCopy(newGame, owner, c, aiPlayer);
        cardMap.put(c, newCard);

        // TODO ExiledWith

        Player zoneOwner = owner;
        // everything the CreatureEvaluator checks must be set here
        if (zone == ZoneType.Battlefield) {
            zoneOwner = playerMap.get(c.getController());
            // the controller the card has, the ones it has for a while and when that ends (copyTempControllerExpiry)
            newCard.copyControllersFrom(c, playerMap);

            if (c.isPhasedOut()) {
                newCard.setPhasedOut(playerMap.get(c.getPhasedOut()));
                newCard.setDirectlyPhasedOut(c.isDirectlyPhasedOut());
                newCard.setWontPhaseInNormal(c.isWontPhaseInNormal());
            }

            if (c.isBattle()) {
                newCard.setProtectingPlayer(playerMap.get(c.getProtectingPlayer()));
            }

            newCard.setCameUnderControlSinceLastUpkeep(c.cameUnderControlSinceLastUpkeep());

            newCard.setPTTable(c.getSetPTTable());
            newCard.setPTCharacterDefiningTable(c.getSetPTCharacterDefiningTable());

            newCard.setPTBoost(c.getPTBoostTable());
            // TODO copy by map
            newCard.setDamage(c.getDamage());
            newCard.setDamageReceivedThisTurn(c.getDamageReceivedThisTurn());

            newCard.copyFrom(c);
            newCard.updateKeywordsCache();

            if (c.isTapped()) {
                newCard.setTapped(true);
            }
            if (c.isFaceDown()) {
                newCard.turnFaceDown(true);
                if (c.isManifested()) {
                    newCard.setManifested(c.getManifestedSA());
                }
                if (c.isCloaked()) {
                    newCard.setCloaked(c.getCloakedSA());
                }
            }
            if (c.isMonstrous()) {
                newCard.setMonstrous(true);
            }
            if (c.isRenowned()) {
                newCard.setRenowned(true);
            }
            if (c.isSolved()) {
                newCard.setSolved(true);
            }
            if (c.isSaddled()) {
                newCard.setSaddled(true);
            }
            if (c.isSuspected()) {
                newCard.setSuspected(true);
            }
            if (c.isRingBearer()) {
                newCard.setRingBearer(true);
            }
            if (c.isPlaneswalker()) {
                for (SpellAbility sa : c.getAllSpellAbilities()) {
                    int active = sa.getActivationsThisTurn();
                    if (sa.isPwAbility() && active > 0) {
                        SpellAbility newSa = findSAInCard(sa, newCard);
                        if (newSa != null) {
                            for (int i = 0; i < active; i++) {
                                newCard.addAbilityActivated(newSa);
                            }
                        }
                    }
                }
            }

            newCard.setFlipped(c.isFlipped());
            for (Map.Entry<Long, CardCloneStates> e : c.getCloneStates().entrySet()) {
                newCard.addCloneState(e.getValue().copy(newCard, true), e.getKey());
            }

            Multiset<CounterType> counters = c.getCounters();
            if (!counters.isEmpty()) {
                newCard.setCounters(HashMultiset.create(counters));
            }
            newCard.setClassLevel(c.getClassLevel());
            if (c.hasChosenPlayer()) {
                newCard.setChosenPlayer(playerMap.get(c.getChosenPlayer()));
            }
            if (c.hasChosenType()) {
                newCard.setChosenType(c.getChosenType());
            }
            if (c.hasChosenType2()) {
                newCard.setChosenType2(c.getChosenType2());
            }
            if (c.hasChosenColor()) {
                newCard.setChosenColors(Lists.newArrayList(c.getChosenColors()));
            }
            if (c.hasNamedCard()) {
                newCard.setNamedCards(Lists.newArrayList(c.getNamedCards()));
            }
            // the mode that was chosen as it entered (Siege-like and "choose Mirran or Phyrexian" cards): what their statics key on
            if (!c.getChosenMode().isEmpty()) {
                newCard.setChosenMode(c.getChosenMode());
            }

            newCard.setSprocket(c.getSprocket());

            // the SVars are those of the face the card is in: set them there, not in the face it is built in
            if (newCard.getCurrentStateName() != c.getCurrentStateName() && newCard.hasState(c.getCurrentStateName())) {
                newCard.setState(c.getCurrentStateName(), false);
            }
            newCard.setSVars(c.getSVars());
            newCard.copyChangedSVarsFrom(c);
        }

        // counters on a card outside the battlefield count too (time counters of a suspended card)
        if (zone != ZoneType.Battlefield && !c.getCounters().isEmpty()) {
            newCard.setCounters(HashMultiset.create(c.getCounters()));
        }

        // a keyword granted to a card outside the battlefield (flashback from Snapcaster Mage or Past in Flames) counts too
        // (not an effect card: the keywords a player has are copied with the player, a second set would double the statics)
        if (zone != ZoneType.Battlefield && !c.isImmutable() && !c.getChangedCardKeywords().isEmpty()) {
            newCard.copyFrom(c);
            newCard.updateKeywordsCache();
            for (Table.Cell<Long, Long, KeywordsChange> cell : c.getChangedCardKeywords().cellSet()) {
                if (cell.getColumnKey() == 0) {
                    // given by an effect, not a static: until end of turn (flashback from Snapcaster Mage), which the copy must keep
                    final long timestamp = cell.getRowKey();
                    newGame.getEndOfTurn().addUntil(() -> newCard.removeChangedCardKeywords(timestamp, 0));
                }
            }
        }

        if (zone == ZoneType.Exile && c.isFaceDown()) {
            // Face-down exile state (foretell, "exile face down" effects) must
            // survive the copy: cards rebuilt from their paper card default to
            // face up, leaking hidden information into the copied game.
            newCard.turnFaceDownNoUpdate();
            if (c.isForetold()) {
                newCard.setForetold(true);
                if (c.isForetoldCostByEffect()) {
                    newCard.setForetoldCostByEffect(true);
                }
            }
        }

        // the face-down face is made when something first asks for it: the game has it once the AI looked at a morph card,
        // and the copy, built from the paper card, has it when it is asked
        if (c.getStates().contains(CardStateName.FaceDown)) {
            if (!newCard.getStates().contains(CardStateName.FaceDown)) {
                newCard.getFaceDownState();
            }
            // what the face-down face got when it was turned (the ward of a disguised card) stays on that face, also once the
            // card has been turned up
            newCard.getState(CardStateName.FaceDown).copyFrom(c.getState(CardStateName.FaceDown), true);
        }

        copyActivationHistory(c, newCard);

        if (zone == ZoneType.Stack) {
            newGame.getStackZone().add(newCard);
        } else {
            zoneOwner.getZone(zone).add(newCard);
        }
        // Zone insertion marks a new entry; a copy must retain the original turn.
        newCard.setTurnInZone(c.getTurnInZone());
    }

    /**
     * An activated ability on the stack: its own copy of the ability of the host's counterpart (two activations of the same
     * ability must not share one object), with what its cost paid mapped. Null when that cannot be done faithfully.
     */
    // why the last stack entry could not be copied, for the issue's detail
    private String stackFailure = "";
    // the cards of stack entries that are gone from the game (a sacrificed host or cost), one detached copy of each
    private final Map<Integer, Card> stackDetached = new HashMap<>();

    private SpellAbility failStack(final String reason) {
        stackFailure = reason;
        return null;
    }

    // the counterpart of a card; one that is gone from the game (sacrificed as the cost, a host that left) is known by a copy
    // of it in no zone, as the stack entry knows it
    private Card counterpartById(final Card c) {
        final Card exact = cardMap.get(c);
        if (exact != null) {
            return exact;
        }
        // an object that stands for the card of an earlier moment (the token an effect remembers, the card a spell was cast
        // from) has the id of the card that is in the game now
        for (final Map.Entry<Card, Card> e : cardMap.entrySet()) {
            if (e.getKey().getId() == c.getId()) {
                return e.getValue();
            }
        }
        return null;
    }

    private Card mapOrDetach(final Card c, final IEntityMap map, final Game newGame) {
        final Card known = counterpartById(c);
        if (known != null) {
            return known;
        }
        Card detached = stackDetached.get(c.getId());
        if (detached == null) {
            final Player owner = c.getOwner() == null ? null : playerMap.get(c.getOwner());
            detached = createCardCopy(newGame, owner, c, null);
            stackDetached.put(c.getId(), detached);
        }
        return detached;
    }

    private SpellAbility copyStackActivation(final SpellAbility origSa, final IEntityMap map, final Game newGame) {
        try {
            if (!origSa.getTriggeringObjects().isEmpty()) {
                return failStack("triggering objects");
            }
            final Card newHost = mapOrDetach(origSa.getHostCard(), map, newGame);
            final SpellAbility found = findSAInCard(origSa, newHost);
            if (found == null) {
                final List<String> have = new ArrayList<>();
                for (final SpellAbility cardSa : newHost.getAllSpellAbilities()) {
                    have.add(String.valueOf(cardSa.getDescription()));
                }
                return failStack("no ability like it on the card: '" + origSa.getDescription() + "' (" + origSa.getApi() + ") among "
                        + have + " in " + newHost.getCurrentStateName() + (newHost.isInPlay() ? "" : " out of play"));
            }
            final SpellAbility copy = found.copy(newHost, true);
            if (origSa.getPayCosts() != null && !String.valueOf(origSa.getPayCosts()).equals(String.valueOf(copy.getPayCosts()))) {
                // what it cost when it was activated (changed by a cost reduction), which the stack and its description show
                copy.setPayCosts(origSa.getPayCosts().copy());
            }
            if (!origSa.getDescription().equals(copy.getDescription())) {
                copy.setDescription(origSa.getDescription());
            }
            final TreeBasedTable<String, Boolean, CardCollection> paid = TreeBasedTable.create();
            for (final Table.Cell<String, Boolean, CardCollection> cell : origSa.getPaidHash().cellSet()) {
                final CardCollection mapped = new CardCollection();
                for (final Card paidCard : cell.getValue()) {
                    mapped.add(mapOrDetach(paidCard, map, newGame));
                }
                paid.put(cell.getRowKey(), cell.getColumnKey(), mapped);
            }
            copy.setPaidHash(paid);
            if (origSa.getXManaCostPaid() != null) {
                copy.setXManaCostPaid(origSa.getXManaCostPaid());
            }
            return copy;
        } catch (final RuntimeException e) {
            return failStack(String.valueOf(e));
        }
    }

    /**
     * A triggered ability on the stack: the trigger of the host's counterpart (found by what it is), its ability copied as the
     * game does when a trigger goes off, with the triggering objects mapped. Null when that cannot be done faithfully.
     */
    private SpellAbility copyStackTrigger(final WrappedAbility origWrapped, final IEntityMap map, final Game newGame) {
        try {
            final Trigger origTrigger = origWrapped.getTrigger();
            final SpellAbility origInner = origWrapped.getWrappedAbility();
            if (origTrigger == null || origInner == null) {
                return failStack("no trigger");
            }
            final Card newHost = mapOrDetach(origWrapped.getHostCard(), map, newGame);
            Trigger newTrigger = null;
            if (origTrigger.getSpawningAbility() != null) {
                // a delayed trigger that went off: the card has no such trigger, it is copied as the game made it
                newTrigger = copyDelayedTrigger(origTrigger, map, newGame);
                if (newTrigger == null) {
                    return failStack("delayed trigger: " + stackFailure);
                }
            }
            if (newTrigger == null) {
                for (final Trigger t : newHost.getTriggers()) {
                    if (t.getMode() == origTrigger.getMode() && t.getMapParams().equals(origTrigger.getMapParams())) {
                        if (newTrigger != null) {
                            return failStack("several triggers alike");
                        }
                        newTrigger = t;
                    }
                }
            }
            if (newTrigger == null) {
                return failStack("no such trigger on the card: " + origTrigger.getMode() + " " + origTrigger.getMapParams()
                        + " among " + newHost.getTriggers().size() + " (" + newHost.getCurrentStateName() + ")");
            }
            if (newTrigger.ensureAbility() == null) {
                return failStack("trigger without ability");
            }
            final Player activator = map.map(origInner.getActivatingPlayer());
            final SpellAbility inner = newTrigger.ensureAbility().copy(newHost, activator, false, true);
            inner.setTrigger(newTrigger);
            inner.setActivatingPlayer(activator);
            final Map<AbilityKey, Object> objects = AbilityKey.newMap();
            for (final Map.Entry<AbilityKey, Object> e : origInner.getTriggeringObjects().entrySet()) {
                try {
                    objects.put(e.getKey(), mapTriggeringObject(e.getValue(), map, newGame));
                } catch (final RuntimeException ex) {
                    return failStack("triggering object " + e.getKey() + ": " + ex);
                }
            }
            inner.setTriggeringObjects(objects);
            inner.setOptionalTrigger(origInner.isOptionalTrigger());
            inner.setStackDescription(inner.toString());
            final Player decider = origWrapped.getDecider() == null ? null : map.map(origWrapped.getDecider());
            final WrappedAbility wrapped = new WrappedAbility(newTrigger, inner, decider);
            wrapped.setActivatingPlayer(activator);
            return wrapped;
        } catch (final RuntimeException e) {
            return failStack(String.valueOf(e));
        }
    }

    private Object mapTriggeringObject(final Object o, final IEntityMap map, final Game newGame) {
        if (o == null || o instanceof Number || o instanceof String || o instanceof Boolean || o instanceof Enum) {
            return o;
        }
        if (o instanceof Card) {
            return mapOrDetach((Card) o, map, newGame);
        }
        if (o instanceof Player) {
            return map.map((Player) o);
        }
        if (o instanceof SpellAbility) {
            // the spell or ability that caused it: the one on the stack, else the same ability of the card's counterpart
            final SpellAbility cause = (SpellAbility) o;
            final SpellAbility onStack = stackMap.get(cause);
            if (onStack != null) {
                return onStack;
            }
            final SpellAbility found = findSAInCard(cause, mapOrDetach(cause.getHostCard(), map, newGame));
            if (found != null) {
                return found;
            }
            // an ability that is no longer on the card (a spell that resolved): a copy of it, as it was, on the card's counterpart
            final SpellAbility copied = cause.copy(mapOrDetach(cause.getHostCard(), map, newGame), true);
            if (copied == null) {
                throw new IllegalArgumentException("unmappable ability of " + cause.getHostCard());
            }
            if (cause.getActivatingPlayer() != null) {
                copied.setActivatingPlayer(map.map(cause.getActivatingPlayer()));
            }
            return copied;
        }
        if (o instanceof GameObject) {
            return map.map((GameObject) o);
        }
        if (o instanceof Iterable) {
            boolean allCards = true;
            for (final Object element : (Iterable<?>) o) {
                if (!(element instanceof GameObject)) {
                    throw new IllegalArgumentException("unmappable " + element);
                }
                allCards &= element instanceof Card;
            }
            if (allCards) {
                final CardCollection cards = new CardCollection();
                for (final Object element : (Iterable<?>) o) {
                    cards.add(mapOrDetach((Card) element, map, newGame));
                }
                return cards;
            }
            // players and cards mixed (the defenders of an attack): a list, as the trigger makes it
            final List<GameObject> mapped = new ArrayList<>();
            for (final Object element : (Iterable<?>) o) {
                mapped.add(map.map((GameObject) element));
            }
            return mapped;
        }
        if (o instanceof Map) {
            // what a trigger counts (the points of a Start Your Engines, by player name): keys and values as they are, or mapped
            final Map<Object, Object> mapped = new LinkedHashMap<>();
            for (final Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                mapped.put(mapTriggeringObject(e.getKey(), map, newGame), mapTriggeringObject(e.getValue(), map, newGame));
            }
            return mapped;
        }
        throw new IllegalArgumentException("unmappable " + o.getClass().getSimpleName() + " " + o);
    }

    /**
     * Gives a charm of the copy the modes that were chosen for the one on the stack. The game makes a cast charm by chaining
     * clones of the chosen modes (the card's "Choices") behind it, so the same is done here with the copy's own modes, each
     * found by what it is. A mode that has abilities of its own brings them along, and the chain must come out as long as the
     * original's, or the copy is not the spell that was cast.
     */
    private static boolean copyChosenModes(final SpellAbility orig, final SpellAbility copy) {
        final List<AbilitySub> choices = copy.getAdditionalAbilityList("Choices");
        if (choices == null || choices.isEmpty()) {
            return false;
        }
        final List<AbilitySub> chosen = new ArrayList<>();
        SpellAbility node = orig.getSubAbility();
        while (node != null) {
            AbilitySub match = null;
            for (final AbilitySub choice : choices) {
                final Map<String, String> params = new HashMap<>(node.getMapParams());
                if (!choice.hasParam("StackDescription")) {
                    // the game adds it to a mode it chains
                    params.remove("StackDescription");
                }
                if (choice.getApi() == node.getApi() && params.equals(choice.getMapParams())) {
                    match = choice;
                    break;
                }
            }
            if (match == null) {
                return false;
            }
            chosen.add(match);
            // the abilities that follow the mode inside the chain are the mode's own
            node = node.getSubAbility();
            for (SpellAbility own = match.getSubAbility(); own != null && node != null; own = own.getSubAbility()) {
                node = node.getSubAbility();
            }
        }
        forge.game.ability.effects.CharmEffect.chainAbilities(copy, chosen);
        int expected = 0;
        for (SpellAbility n = orig.getSubAbility(); n != null; n = n.getSubAbility()) {
            expected++;
        }
        int made = 0;
        for (SpellAbility n = copy.getSubAbility(); n != null; n = n.getSubAbility()) {
            made++;
        }
        if (made != expected) {
            copy.setSubAbility(null);
            return false;
        }
        return true;
    }

    /** What an ability is, apart from the texts that describe it (they follow the cost it has when it is activated). */
    private static Map<String, String> paramsWithoutText(final SpellAbility sa) {
        final Map<String, String> params = new HashMap<>(sa.getMapParams());
        params.remove("CostDesc");
        params.remove("PrecostDesc");
        params.remove("AfterDescription");
        params.remove("SpellDescription");
        params.remove("StackDescription");
        return params;
    }

    private static SpellAbility findSAInCard(SpellAbility sa, Card c) {
        String saDesc = sa.getDescription();
        for (SpellAbility cardSa : c.getAllSpellAbilities()) {
            if (saDesc.equals(cardSa.getDescription())) {
                return cardSa;
            }
        }
        // an ability whose description changed with what it cost to activate (an Equip that a cost reduction made "Equip {0}"):
        // the one ability of the card that is the same but for its texts
        if (sa.isActivatedAbility()) {
            final Map<String, String> want = paramsWithoutText(sa);
            SpellAbility only = null;
            for (SpellAbility cardSa : c.getAllSpellAbilities()) {
                if (cardSa.isActivatedAbility() && cardSa.getApi() == sa.getApi() && paramsWithoutText(cardSa).equals(want)) {
                    if (only != null) {
                        only = null;
                        break;
                    }
                    only = cardSa;
                }
            }
            if (only != null) {
                return only;
            }
        }
        // a spell cast another way (flashback, from exile) is described by the way: if the card has one spell like it, it is that
        // (a charm too: its chosen modes are chained to the one found, copyChosenModes)
        if (sa.isSpell()) {
            SpellAbility only = null;
            boolean several = false;
            SpellAbility sameKind = null;
            boolean severalOfKind = false;
            for (SpellAbility cardSa : c.getAllSpellAbilities()) {
                if (cardSa.isSpell() && cardSa.getApi() == sa.getApi()) {
                    several |= only != null;
                    only = cardSa;
                    // the spell of the card itself has no keyword, one a keyword gives (an Overload) has: told apart by that
                    if ((cardSa.getKeyword() == null) == (sa.getKeyword() == null)) {
                        severalOfKind |= sameKind != null;
                        sameKind = cardSa;
                    }
                }
            }
            if (!several) {
                return only;
            }
            return severalOfKind ? null : sameKind;
        }
        return null;
    }

    private class CopiedGameObjectMap implements IEntityMap {
        private final Game copiedGame;

        public CopiedGameObjectMap(Game copiedGame) {
            this.copiedGame = copiedGame;
        }

        @Override
        public Game getGame() {
            return copiedGame;
        }

        @Override
        public GameObject map(GameObject o) {
            return find(o);
        }

        @Override
        public GameEntity mapIfPresent(final GameEntity e) {
            if (e instanceof Card && !cardMap.isEmpty() && !cardMap.containsKey(e)) {
                return null;
            }
            return map(e);
        }
    }

    /**
     * Maps what a static effect refers to, as far as the copy has it: a card is looked up by identity, then by id (a
     * card that changed zones is a new object with the same id), and what is not there is left out instead of throwing.
     * Only for undoing effects; {@link #find} stays strict for everything that must exist in the copy.
     */
    private IEntityMap lenientMap(final Game newGame) {
        final Map<Integer, Card> byId = new HashMap<>();
        for (final Card c : newGame.getCardsInGame()) {
            byId.put(c.getId(), c);
        }
        return new IEntityMap() {
            @Override
            public Game getGame() {
                return newGame;
            }

            @Override
            public GameObject map(final GameObject o) {
                if (o instanceof Card) {
                    final Card found = cardMap.get(o);
                    return found != null ? found : byId.get(((Card) o).getId());
                }
                if (o instanceof Player) {
                    return playerMap.get(o);
                }
                return null;
            }

            @Override
            public CardCollection mapCollection(final CardCollectionView cards) {
                final CardCollection out = new CardCollection();
                for (final Card c : cards) {
                    final Card m = map(c);
                    if (m != null) {
                        out.add(m);
                    }
                }
                return out;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T extends GameObject> List<T> mapList(final List<T> objects) {
                final List<T> out = new ArrayList<>();
                for (final T o : objects) {
                    final GameObject m = map(o);
                    if (m != null) {
                        out.add((T) m);
                    }
                }
                return out;
            }
        };
    }

    public <T extends GameObject> T find(T o) {
        if (origGame != null && origGame.EXPERIMENTAL_RESTORE_SNAPSHOT) {
            return (T) snapshot.find(o);
        }

        T result = null;
        if (o instanceof Card) {
            result = (T) cardMap.get(o);
            if (result != null) {
                return result;
            } else {
                System.out.println("Couldn't map " + o + "/" + System.identityHashCode(o));
            }
        } else if (o instanceof Player) {
            result = (T) playerMap.get(o);
            if (result != null)
                return result;
        } else if (o instanceof SpellAbility) {
            // a spell on the stack (the target of a counterspell), only known when the stack was copied
            result = (T) stackMap.get(o);
            if (result != null)
                return result;
        }
        if (o != null)
            throw new RuntimeException("Couldn't map " + o + "/" + System.identityHashCode(o));
        return result;
    }
    public GameObject reverseFind(GameObject o) {
        if (origGame != null && origGame.EXPERIMENTAL_RESTORE_SNAPSHOT) {
            return snapshot.reverseFind(o);
        }

        GameObject result = cardMap.inverse().get(o);
        if (result != null)
            return result;
        // TODO: Have only one GameObject map?
        return playerMap.inverse().get(o);
    }
}
