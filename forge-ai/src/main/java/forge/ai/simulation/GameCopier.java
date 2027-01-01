package forge.ai.simulation;

import com.google.common.collect.*;
import forge.LobbyPlayer;
import forge.ai.AIOption;
import forge.ai.LobbyPlayerAi;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.CardType;
import forge.card.CardStateName;
import forge.game.*;
import forge.game.ability.effects.DetachedCardEffect;
import forge.game.card.*;
import forge.game.card.token.TokenInfo;
import forge.game.combat.Combat;
import forge.game.mana.Mana;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.PlayerZoneBattlefield;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import org.tinylog.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
    public Game makeCopy(PhaseType advanceToPhase, Player aiPlayer) {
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
            // setLife above counts as a life gain when the life is over the starting total
            newPlayer.setLifeGainedTimesThisTurn(origPlayer.getLifeGainedTimesThisTurn());
            newPlayer.setNumDrawnThisTurn(origPlayer.getNumDrawnThisTurn());
            newPlayer.setDamageReceivedThisTurn(origPlayer.getDamageReceivedThisTurn());
            newPlayer.setLandsPlayedThisTurn(origPlayer.getLandsPlayedThisTurn());
            newPlayer.setCounters(HashMultiset.create(origPlayer.getCounters()));
            newPlayer.setSpeed(origPlayer.getSpeed());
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
            for (Mana m : origPlayer.getManaPool()) {
                newPlayer.getManaPool().addManaNoEvent(m);
            }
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

        copyGameState(newGame, aiPlayer);
        final IEntityMap lenient = lenientMap(newGame);

        for (Player origPlayer : origGame.getPlayers()) {
            Player newPlayer = playerMap.get(origPlayer);
            // a commander whose owner left the game ceased to exist, but the damage it dealt is still recorded
            origPlayer.copyCommandersToSnapshot(newPlayer, c -> (Card) lenient.map(c));
            origPlayer.copyKnownTopCardToSnapshot(newPlayer, gameObjectMap::map);
            origPlayer.copyEffectCardsToSnapshot(newPlayer, gameObjectMap::map);
            ((PlayerZoneBattlefield) newPlayer.getZone(ZoneType.Battlefield)).setTriggers(true);
        }
        newGame.getTriggerHandler().clearSuppression(TriggerType.ChangesZone);

        for (Map.Entry<Card, Card> entry : cardMap.entrySet()) {
            Card origCard = entry.getKey();
            Card c = entry.getValue();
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
                        c.addRemembered(find((GameObject) o));
                    } else {
                        System.err.println(c + " Remembered: " + o + "/" + o.getClass());
                        c.addRemembered(o);
                    }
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

        newGame.getAction().checkStateEffects(true); //ensure state based effects and triggers are updated
        newGame.getTriggerHandler().resetActiveTriggers();

        // The combat was copied while continuous effects were still undone, so a card that is not a creature right now
        // (a god without devotion) was listed as a possible attacker. Rebuild the constraints now they are applied.
        if (newGame.getPhaseHandler().getCombat() != null) {
            newGame.getPhaseHandler().getCombat().refreshAttackConstraints();
        }

        if (copyStack)
            copyStack(origGame, newGame, gameObjectMap);

        // TODO update thisTurnCast

        if (advanceToPhase != null) {
            newGame.getPhaseHandler().devAdvanceToPhase(advanceToPhase, () -> GameSimulator.resolveStack(newGame, aiPlayer.getWeakestOpponent()));
        }

        return newGame;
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
            Card origHostCard = origSa.getHostCard();
            Card newCard = map.map(origHostCard);
            SpellAbility newSa = null;
            if (origSa.isSpell()) {
                newSa = findSAInCard(origSa, newCard);
            }
            if (newSa != null) {
                newSa.setActivatingPlayer(map.map(origSa.getActivatingPlayer()));
                try {
                    SpellAbilityChoiceCopier.copyTargets(origSa, newSa, map::map);
                } catch (final RuntimeException e) {
                    // a target that is not in the copy (it left the game meanwhile): leave this entry out rather
                    // than lose the whole copy
                    clearTargets(newSa);
                    continue;
                }
                newGame.getStack().add(newSa);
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
        final Set<SpellAbility> result = Collections.newSetFromMap(new IdentityHashMap<>());
        for (final CardState state : states) {
            state.getSpellAbilities().forEach(result::add);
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
        copyThisTurn(newGame, aiPlayer);
    }

    /**
     * What else this turn keeps: the creatures that attacked (raid) and the cards put into each zone and from where
     * (morbid reads the graveyard's from the battlefield). Their last known information is rebuilt from the copy.
     */
    private void copyThisTurn(Game newGame, Player aiPlayer) {
        for (Player origPlayer : origGame.getPlayers()) {
            final Player newPlayer = playerMap.get(origPlayer);
            if (newPlayer == null) {
                continue;
            }
            for (GameEntity defender : origPlayer.getDefendersAttackedThisTurn()) {
                // a planeswalker or battle that has since left the battlefield: its last known information
                final GameEntity newDefender = defender instanceof Player p ? playerMap.get(p)
                        : cardMap.containsKey((Card) defender) ? cardMap.get((Card) defender) : lkiCopy(newGame, (Card) defender, aiPlayer);
                for (Card lki : origPlayer.getCreaturesAttackedThisTurn(defender)) {
                    final Card copy = lkiCopy(newGame, lki, aiPlayer);
                    if (copy != null && newDefender != null) {
                        newPlayer.copyCreatureAttackedThisTurn(copy, newDefender);
                    }
                }
            }
            for (ZoneType zone : ZONES) {
                if (zone == ZoneType.Stack) {
                    continue;
                }
                copyAddedThisTurn(newGame, origPlayer.getZone(zone), newPlayer.getZone(zone), aiPlayer);
            }
        }
        copyAddedThisTurn(newGame, origGame.getStackZone(), newGame.getStackZone(), aiPlayer);
    }

    private void copyAddedThisTurn(Game newGame, Zone from, Zone to, Player aiPlayer) {
        if (from == null || to == null) {
            return;
        }
        for (ZoneType origin : ZoneType.values()) {
            for (Card lki : from.getCardsAddedThisTurn(origin)) {
                final Card copy = lkiCopy(newGame, lki, aiPlayer);
                if (copy != null) {
                    to.addCardAddedThisTurn(origin, copy);
                }
            }
        }
    }

    /**
     * {@code lki} in the copy: the card as it was then, not as the card is now. An animated land that died was a
     * creature (morbid), and a creature that left and came back was another object, with another timestamp (raid
     * counts it twice). Built in the copy from the card's script, a token's included, then given what {@code lki}
     * had; like a copied permanent, it shares the original's tables of changed characteristics. Null: none.
     */
    private Card lkiCopy(Game newGame, Card lki, Player aiPlayer) {
        try {
            final Player owner = playerMap.get(lki.getOwner());
            if (owner == null) {
                return null;
            }
            final Card copy = CardCopyService.getLKICopy(createCardCopy(newGame, owner, lki, aiPlayer));
            // the face it showed, a copy effect or face down included
            copy.getCurrentState().copyFrom(lki.getCurrentState(), true);
            copy.copyFrom(lki); // changed types, colors, keywords, names and traits
            copy.updateKeywordsCache();
            copy.setBasePower(lki.getCurrentPower());
            copy.setBaseToughness(lki.getCurrentToughness());
            copy.setLKICMC(lki.getCMC());
            copy.setCounters(HashMultiset.create(lki.getCounters()));
            copy.setTapped(lki.isTapped());
            copy.setGameTimestamp(lki.getGameTimestamp());
            copy.setLayerTimestamp(lki.getLayerTimestamp());
            copy.setTurnInZone(lki.getTurnInZone());
            copy.setLastKnownZone(copyZone(newGame, lki.getLastKnownZone()));
            // a stolen creature is recorded under who controlled it, not its owner (morbid with YouCtrl)
            final Player controller = lki.getController() == null ? null : playerMap.get(lki.getController());
            if (controller != null && !controller.equals(copy.getController())) {
                copy.setController(controller, copy.getGameTimestamp());
            }
            return copy;
        } catch (final RuntimeException e) {
            // history is a refinement: a card that cannot be rebuilt is left out, but say so
            Logger.debug(e, "GameCopier: no last known information for {} ({}), left out of this turn's history",
                    lki, lki.getId());
            return null;
        }
    }

    /** The copy's zone for a zone of the original game. Null: none. */
    private Zone copyZone(Game newGame, Zone zone) {
        if (zone == null) {
            return null;
        }
        if (zone.getZoneType() == ZoneType.Stack) {
            return newGame.getStackZone();
        }
        final Player player = zone.getPlayer() == null ? null : playerMap.get(zone.getPlayer());
        return player == null ? null : player.getZone(zone.getZoneType());
    }

    /**
     * What left the battlefield and the graveyard this turn: revolt (Fatal Push, Narnam Renegade), morbid and the like
     * read it. Without it a play that depends on it is judged in a game where nothing has happened this turn.
     */
    private void copyLeftThisTurn(Game newGame, Player aiPlayer) {
        for (int pass = 0; pass < 2; pass++) {
            final List<Card> origList = pass == 0 ? origGame.getLeftBattlefieldThisTurn() : origGame.getLeftGraveyardThisTurn();
            for (Card lki : new ArrayList<>(origList)) {
                final Card copy = lkiCopy(newGame, lki, aiPlayer);
                if (copy == null) {
                    continue;
                }
                if (pass == 0) {
                    newGame.addLeftBattlefieldThisTurn(copy);
                } else {
                    newGame.addLeftGraveyardThisTurn(copy);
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
            // a token copy of a transforming (or otherwise multi-faced) permanent has its other faces too, and may be
            // showing one of them: without them it cannot be put back in the state it is in
            for (final CardStateName state : c.getStates()) {
                if (!result.hasState(state)) {
                    result.addAlternateState(state, false);
                    result.getState(state).copyFrom(c.getState(state), false);
                }
            }
            result.setBackSide(c.isBackSide());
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
        newCard.setType(new CardType(c.getType()));
        for (StaticAbility stAb : c.getStaticAbilities()) {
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

        return newCard;
    }

    private void addCard(Game newGame, ZoneType zone, Card c, Player aiPlayer) {
        final Player owner = playerMap.get(c.getOwner());
        final Card newCard = createCardCopy(newGame, owner, c, aiPlayer);
        cardMap.put(c, newCard);

        // TODO ExiledWith

        Player zoneOwner = owner;
        // everything the CreatureEvaluator checks must be set here
        if (zone == ZoneType.Battlefield) {
            // TODO: Controllers' list with timestamps should be copied.
            zoneOwner = playerMap.get(c.getController());
            newCard.setController(zoneOwner, 0);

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
            // activations this turn and this game: "activate only once each turn", "only once" (GameActivationLimit)
            for (SpellAbility sa : c.getAllSpellAbilities()) {
                final int thisTurn = sa.getActivationsThisTurn();
                final int thisGame = sa.getActivationsThisGame();
                if (thisTurn > 0 || thisGame > 0) {
                    copyActivations(newCard, findSAInCard(sa, newCard), thisTurn, thisGame);
                }
            }
            // A trigger's count ("This ability triggers only once") is kept under its own ability, which is not among
            // the card's spell abilities. The copy is built from the same script, so its trigger in the same place is
            // the same one.
            final List<Trigger> triggers = Lists.newArrayList(c.getTriggers());
            final List<Trigger> newTriggers = Lists.newArrayList(newCard.getTriggers());
            for (int i = 0; i < triggers.size() && i < newTriggers.size(); i++) {
                final Trigger t = triggers.get(i);
                if (t.getOverridingAbility() == null || !t.getMapParams().equals(newTriggers.get(i).getMapParams())) {
                    continue;
                }
                final int thisTurn = t.getActivationsThisTurn();
                final int thisGame = t.getActivationsThisGame();
                if (thisTurn > 0 || thisGame > 0) {
                    copyActivations(newCard, newTriggers.get(i).ensureAbility(), thisTurn, thisGame);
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

            newCard.setSprocket(c.getSprocket());

            newCard.setSVars(c.getSVars());
            newCard.copyChangedSVarsFrom(c);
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

        if (zone == ZoneType.Stack) {
            newGame.getStackZone().add(newCard);
        } else {
            zoneOwner.getZone(zone).add(newCard);
        }
        // the zone set it to this turn
        newCard.setTurnInZone(c.getTurnInZone());
    }

    private static void copyActivations(Card newCard, SpellAbility newSa, int thisTurn, int thisGame) {
        if (newSa == null) {
            return;
        }
        for (int i = 0; i < thisTurn; i++) {
            newCard.addAbilityActivated(newSa);
        }
        for (int i = thisTurn; i < thisGame; i++) {
            newCard.getAbilityActivatedThisGame().add(newSa);
        }
    }

    private static SpellAbility findSAInCard(SpellAbility sa, Card c) {
        final String saDesc = sa.getDescription();
        // two abilities of a card can share a description, cost included (Skyblade's Boon): the copy is built from the
        // same script, so the ability in the same place is the same one
        final Card host = sa.getHostCard();
        if (host != null) {
            final int index = host.getAllSpellAbilities().indexOf(sa);
            final List<SpellAbility> all = Lists.newArrayList(c.getAllSpellAbilities());
            if (index >= 0 && index < all.size() && saDesc.equals(all.get(index).getDescription())) {
                return all.get(index);
            }
        }
        for (SpellAbility cardSa : c.getAllSpellAbilities()) {
            if (saDesc.equals(cardSa.getDescription())) {
                return cardSa;
            }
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
