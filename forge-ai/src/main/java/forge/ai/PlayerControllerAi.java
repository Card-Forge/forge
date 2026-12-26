package forge.ai;

import com.google.common.collect.*;
import forge.LobbyPlayer;
import forge.StaticData;
import forge.ai.ability.ProtectAi;
import forge.ai.ability.PutStickerAi;
import forge.ai.simulation.*;
import forge.card.CardStateName;
import forge.card.ColorSet;
import forge.card.ICardFace;
import forge.card.MagicColor;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.*;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.CharmEffect;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.card.*;
import forge.game.card.sticker.Sticker;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.*;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.Mana;
import forge.game.mana.ManaConversionMatrix;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.*;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.*;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.PlayerZone;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.util.*;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import forge.game.undo.UndoManager;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;


/**
 * A prototype for player controller class
 *
 * Handles phase skips for now.
 */
public class PlayerControllerAi extends PlayerController {
    private final AiController brains;

    private boolean pilotsNonAggroDeck = false;
    private ManaCostShard shardBeingPaid;

    /** Snapshot the whole game before a targeted AI cast so it can be taken back. Heavy on memory, so off. */
    public static final boolean AI_ROLLBACK = false;

    public PlayerControllerAi(Game game, Player p, LobbyPlayer lp) {
        super(game, p, lp);

        brains = new AiController(p, game);
    }

    public boolean pilotsNonAggroDeck() {
        return pilotsNonAggroDeck;
    }

    // lets mana triggered while paying, like Fertile Ground's, take this shard's color
    public void runPayingShard(ManaCostShard shard, Runnable proc) {
        ManaCostShard previous = shardBeingPaid;
        shardBeingPaid = shard;
        try {
            proc.run();
        } finally {
            shardBeingPaid = previous;
        }
    }

    public void setupAutoProfile(Deck deck) {
        pilotsNonAggroDeck = deck.getName().contains("Control") || deck.getAverageCMC() > 3;
    }

    @Override
    public SpellAbility getAbilityToPlay(Card hostCard, List<SpellAbility> abilities, ITriggerEvent triggerEvent) {
        if (abilities.isEmpty()) {
            return null;
        }
        return abilities.get(0);
    }

    public AiController getAi() {
        return brains;
    }

    @Override
    public boolean isAI() {
        return true;
    }

    /** What this AI changed the last time it sideboarded by itself; see {@link #getSideboardingReport()}. */
    private List<String> sideboardingReport = Collections.emptyList();

    /**
     * Flat Monte Carlo AIs read the deck of their opponent and sideboard against it, so nobody needs to do it for them.
     * The AI sideboarding rule of the match still decides whether there is any sideboarding for AIs at all.
     */
    private boolean sideboardsAgainstOpponentDeck() {
        return brains.getGame().getRules().getAISideboardingEnabled() && brains.getGame().getAIFlatMonteCarlo()
                && brains.getBoolProperty(AiProps.FLAT_MC_ENABLED) && !brains.getGame().getRules().getSideboardForAI();
    }

    @Override
    public boolean sideboardsByItself() {
        return sideboardsAgainstOpponentDeck();
    }

    @Override
    public List<String> getSideboardingReport() {
        return sideboardingReport;
    }

    /**
     * The sideboard plan of an AI that knows what it plays against: the decks its opponents played last game are
     * read, and cards that do nothing against them are swapped for cards from the sideboard that do (see
     * {@link SideboardAdvisor}). Returns the new main deck, or null to leave the deck as it is.
     */
    private List<PaperCard> sideboardAgainstOpponents(final List<PaperCard> main, final List<PaperCard> sideboard) {
        final Match match = brains.getGame().getMatch();
        final RegisteredPlayer me = player.getRegisteredPlayer();
        final List<List<PaperCard>> opponentMains = new ArrayList<>();
        final List<String> opponentNames = new ArrayList<>();
        for (final RegisteredPlayer rp : match.getPlayers()) {
            if (rp == me) {
                continue;
            }
            List<PaperCard> known = match.getPlayedMain(rp);
            if (known == null && rp.getDeck() != null) {
                known = rp.getDeck().getMain().toFlatList();
            }
            if (known != null && !known.isEmpty()) {
                opponentMains.add(known);
                opponentNames.add(rp.getPlayer().getName());
            }
        }
        if (opponentMains.isEmpty()) {
            return null;
        }
        final SideboardAdvisor.Result plan = SideboardAdvisor.advise(player, main, sideboard, opponentMains,
                opponentNames, SideboardAdvisor.maxSwapsFor(main.size()));
        sideboardingReport = Collections.unmodifiableList(plan.report);
        if (plan.swaps.isEmpty()) {
            return null;
        }
        final List<PaperCard> newMain = new ArrayList<>(main);
        for (final SideboardAdvisor.Swap swap : plan.swaps) {
            // the overall content of the deck (Main+Sideboard) must not change, or the AI may cheat
            if (newMain.remove(swap.out)) {
                newMain.add(swap.in);
            }
        }
        return newMain;
    }

    @Override
    public List<PaperCard> sideboard(Deck deck, GameType gameType, String message) {
        sideboardingReport = Collections.emptyList();
        if (!brains.getGame().getRules().getAISideboardingEnabled() || !deck.has(DeckSection.Sideboard)) {
            return null;
        }

        Map<PaperCard, PaperCard> sideboardPlan = Maps.newHashMap();
        List<PaperCard> main = deck.get(DeckSection.Main).toFlatList();
        List<PaperCard> sideboard = deck.get(DeckSection.Sideboard).toFlatList();

        // Predefined sideboard plan from deck metadata (AI hints)
        boolean definedSideboardPlan = false;
        String sideboardAiHint = deck.getAiHint("SideboardingPlan");
        if (!sideboardAiHint.isEmpty()) {
            for (String element : sideboardAiHint.split(";")) {
                String[] cardPair = element.split("->");
                PaperCard src = null, tgt = null;
                for (PaperCard cMain : main) {
                    if (cMain.getCardName().equals(cardPair[0].trim())) {
                        src = cMain;
                        break;
                    }
                }
                for (PaperCard cSide : sideboard) {
                    if (cSide.getCardName().equals(cardPair[1].trim())) {
                        tgt = cSide;
                        break;
                    }
                }
                if (src != null && tgt != null) {
                    sideboardPlan.put(src, tgt);
                }
            }
            if (!sideboardPlan.isEmpty()) {
                definedSideboardPlan = true;
            }
        }

        if (!definedSideboardPlan && sideboardsAgainstOpponentDeck()) {
            return sideboardAgainstOpponents(main, sideboard);
        }

        boolean sbLimitedFormats = getAi().getBoolProperty(AiProps.SIDEBOARDING_IN_LIMITED_FORMATS);
        boolean sbSharedTypesOnly = getAi().getBoolProperty(AiProps.SIDEBOARDING_SHARED_TYPE_ONLY);
        boolean sbPlaneswalkerException = getAi().getBoolProperty(AiProps.SIDEBOARDING_PLANESWALKER_EQ_CREATURE);
        int sbChanceOnWin = getAi().getIntProperty(AiProps.SIDEBOARDING_CHANCE_ON_WIN);
        int sbChancePerCard = getAi().getIntProperty(AiProps.SIDEBOARDING_CHANCE_PER_CARD);

        if (!sbLimitedFormats && gameType.isCardPoolLimited()) {
            return null;
        }

        GameOutcome lastOutcome = brains.getGame().getMatch().getLastOutcome();
        final boolean weWon = lastOutcome != null && lastOutcome.getWinningPlayer() != null
            && lastOutcome.getWinningPlayer().getPlayer().equals(player.getLobbyPlayer());
        if (weWon && MyRandom.getRandom().nextInt(100) > sbChanceOnWin) {
            return null;
        }

        // Devise a sideboarding plan
        if (!definedSideboardPlan) {
            List<PaperCard> processed = Lists.newArrayList();
            for (PaperCard cSide : sideboard) {
                if (processed.contains(cSide)) {
                    continue;
                } else if (cSide.getRules().getAiHints().getRemAIDecks()) {
                    continue; // don't sideboard in anything that we don't know how to play
                } else if (cSide.getRules().getType().isLand()) {
                    continue; // don't know how to sideboard lands efficiently yet
                }

                for (PaperCard cMain : main) {
                    if (processed.contains(cMain)) {
                        continue;
                    } else if (cMain.getName().equals(cSide.getName())) {
                        continue;
                    } else if (cMain.getRules().getType().isLand()) {
                        continue; // don't know how to sideboard lands efficiently yet
                    }

                    if (sbSharedTypesOnly) {
                        if (!cMain.getRules().getType().sharesCardTypeWith(cSide.getRules().getType())) {
                            continue; // Only equivalent types allowed
                        }
                    } else if ((cMain.getRules().getType().isCreature() && !cSide.getRules().getType().isCreature())
                            || (cSide.getRules().getType().isCreature()) && !cMain.getRules().getType().isCreature()) {
                        if (!(sbPlaneswalkerException && (cMain.getRules().getType().isPlaneswalker() || cSide.getRules().getType().isPlaneswalker()))) {
                            continue; // Creature exception: only trade a creature for another creature unless planeswalkers are allowed as a replacement
                        }
                    }

                    if (!Card.fromPaperCard(cMain, player).getManaAbilities().isEmpty()) {
                        processed.add(cMain);
                        continue; // Mana Ability exception: Don't sideboard out cards that produce mana, can screw up the mana base
                    }

                    // Try not to screw up the mana curve or color distribution too much
                    if (cSide.getRules().getColor().hasNoColorsExcept(cMain.getRules().getColor())
                            && cMain.getRules().getManaCost().getCMC() == cSide.getRules().getManaCost().getCMC()) {
                        sideboardPlan.put(cMain, cSide);
                        processed.add(cSide);
                        processed.add(cMain);
                        break;
                    }
                }
            }
        }

        // Make changes according to the sideboarding plan suggested above
        for (Map.Entry<PaperCard, PaperCard> ent : sideboardPlan.entrySet()) {
            if (!definedSideboardPlan && MyRandom.getRandom().nextInt(100) < sbChancePerCard) {
                continue;
            }
            long inMain = main.stream().filter(pc -> pc.getCardName().equals(ent.getKey().getName())).count();
            long inSide = sideboard.stream().filter(pc -> pc.getCardName().equals(ent.getValue().getName())).count();
            while (inMain-- > 0 && inSide-- > 0) {
                sideboard.remove(ent.getValue());
                sideboard.add(ent.getKey());
                main.add(ent.getValue());
                main.remove(ent.getKey());
            }
        }

        // Return the new Main. It's important to make sure that the overall content of the deck (Main+Sideboard)
        // does not change above, or the AI may cheat (sneak some cards in or remove them from the deck altogether).
        return main;
    }

    @Override
    public Map<Card, Integer> assignCombatDamage(Card attacker, CardCollectionView blockers, CardCollectionView remaining, int damageDealt, GameEntity defender, boolean overrideOrder) {
        return ComputerUtilCombat.distributeAIDamage(player, attacker, blockers, remaining, damageDealt, defender, overrideOrder);
    }

    @Override
    public Map<GameEntity, Integer> divideShield(Card effectSource, Map<GameEntity, Integer> affected, int shieldAmount) {
        // TODO: AI currently can't use this so this is not implemented.
        return new HashMap<>();
    }

    @Override
    public Map<Byte, Integer> specifyManaCombo(SpellAbility sa, ColorSet colorSet, int manaAmount, boolean different) {
        Map<Byte, Integer> result = new HashMap<>();
        for (int i = 0; i < manaAmount; ++i) {
            Byte chosen = chooseColor("", sa, colorSet);
            result.merge(chosen, 1, Integer::sum);
            if (different) {
                colorSet = ColorSet.fromMask(colorSet.getColor() - chosen);
            }
        }
        return result;
    }

    @Override
    public Integer announceRequirements(SpellAbility ability, int min, int max, String announce) {
        // For now, these "announcements" are made within the AI classes of the appropriate SA effects
        if (ability.getApi() != null) {
            switch (ability.getApi()) {
                case ChooseNumber:
                    Player payingPlayer = ability.getActivatingPlayer();
                    String logic = ability.getParamOrDefault("AILogic", "");
                    boolean anyController = logic.equals("MaxForAnyController");

                    if (logic.startsWith("PowerLeakMaxMana.") && ability.getHostCard().isEnchantingCard()) {
                        // For cards like Power Leak, the payer will be the owner of the enchanted card
                        // TODO: is there any way to generalize this and avoid a special exclusion?
                        payingPlayer = ability.getHostCard().getEnchantingCard().getController();
                    }

                    int number = ComputerUtilMana.determineLeftoverMana(ability, player, false);

                    if (logic.startsWith("MaxMana.") || logic.startsWith("PowerLeakMaxMana.")) {
                        number = Math.min(number, Integer.parseInt(logic.substring(logic.indexOf(".") + 1)));
                    }

                    return payingPlayer.isOpponentOf(player) && !anyController ? 0 : number;
                case BidLife:
                    return 0;
                default:
                    return null;
            }
        }
        return null; // return incorrect value to indicate that
    }

    @Override
    public CardCollectionView choosePermanentsToSacrifice(SpellAbility sa, int min, int max, CardCollectionView validTargets, String message) {
        final CardCollectionView sacrificed = ComputerUtil.choosePermanentsToSacrifice(player, validTargets, max, sa, false, min == 0);
        if (sacrificed != null && min == 0 && max > 1 && forge.ai.ability.SacrificeWorth.applies(sa)) {
            return forge.ai.ability.MayDecisions.limitSacrifices(player, sa, sacrificed); // "any number": not all of them
        }
        return sacrificed;
    }

    @Override
    public CardCollectionView choosePermanentsToDestroy(SpellAbility sa, int min, int max, CardCollectionView validTargets, String message) {
        return ComputerUtil.choosePermanentsToSacrifice(player, validTargets, max, sa, true, min == 0);
    }

    @Override
    public CardCollectionView chooseCardsForEffect(CardCollectionView sourceList, SpellAbility sa, String title, int min, int max, boolean isOptional, Map<String, Object> params) {
        return brains.chooseCardsForEffect(sourceList, sa, min, max, isOptional, params);
    }

    @Override
    public List<Card> chooseContraptionsToCrank(List<Card> contraptions) {
        return CardLists.filter(contraptions, c -> {
            Trigger crankTrigger = IterableUtil.find(c.getTriggers(), t -> t.getMode() == TriggerType.CrankContraption);
            return confirmTrigger(new WrappedAbility(crankTrigger, crankTrigger.getOverridingAbility(), player));
        });
    }

    @Override
    public boolean helpPayForAssistSpell(ManaCostBeingPaid cost, SpellAbility sa, int max, int requested) {
        int toPay = getAi().attemptToAssist(sa, max, requested);

        if (toPay == 0) {
            return true;
        } else {
            ManaCost manaCost = ManaCost.get(toPay);
            ManaCostBeingPaid assistCost = new ManaCostBeingPaid(manaCost);
            if (ComputerUtilMana.canPayManaCost(assistCost, sa, player, false)) {
                ComputerUtilMana.payManaCost(assistCost, sa, player, false);
                cost.decreaseGenericMana(toPay);
                return true;
            }
        }
        return true;
    }

    @Override
    public Player choosePlayerToAssistPayment(FCollectionView<Player> optionList, SpellAbility sa, String title, int max) {
        //        if (optionList.size() == 1) {
        //            return null;
        //        }
        //return optionList.getFirst();

        // AI is dumb and will request assistance even if they can't afford with assistance.
        // For now, just never try to use Assist.

        // Ideally, it would do something like
        // Verify we actually want to play this. Including: "Would play with assistance" and "would play without assistance"
        // Find an ally/player that might be helpful to pay for an effect
        // If no one seems likely, just return null
        // If player fails to assist, don't try to request assistance until next turn
        // If player fails to assist, maybe still cast it anyway?

        return null;
    }

    @Override
    public <T extends GameEntity> T chooseSingleEntityForEffect(FCollectionView<T> optionList, DelayedReveal delayedReveal, SpellAbility sa, String title, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        if (delayedReveal != null) {
            reveal(delayedReveal);
        }
        return SpellApiToAi.Converter.get(sa).chooseSingleEntity(player, sa, optionList, isOptional, targetedPlayer, params);
    }

    @Override
    public <T extends GameEntity> List<T> chooseEntitiesForEffect(
            FCollectionView<T> optionList, int min, int max, DelayedReveal delayedReveal, SpellAbility sa, String title,
            Player targetedPlayer, Map<String, Object> params) {
        if (delayedReveal != null) {
            reveal(delayedReveal);
        }
        FCollection<T> remaining = new FCollection<>(optionList);
        List<T> selecteds = new ArrayList<>();
        T selected;
        do {
            selected = chooseSingleEntityForEffect(remaining, null, sa, title, selecteds.size()>=min, targetedPlayer, params);
            if ( selected != null ) {
                remaining.remove(selected);
                selecteds.add(selected);
            }
        } while ( (selected != null ) && (selecteds.size() < max) );
        return selecteds;
    }

    @Override
    public List<SpellAbility> chooseSpellAbilitiesForEffect(List<SpellAbility> spells, SpellAbility sa, String title,
            int num, Map<String, Object> params) {
        List<SpellAbility> remaining = Lists.newArrayList(spells);
        List<SpellAbility> selecteds = Lists.newArrayList();
        SpellAbility selected;
        do {
            selected = chooseSingleSpellForEffect(remaining, sa, title, params);
            if (selected != null) {
                remaining.remove(selected);
                selecteds.add(selected);
            }
        } while (selected != null && selecteds.size() < num);
        return selecteds;
    }

    @Override
    public SpellAbility chooseSingleSpellForEffect(List<SpellAbility> spells, SpellAbility sa, String title,
            Map<String, Object> params) {
        return SpellApiToAi.Converter.get(sa).chooseSingleSpellAbility(player, sa, spells, params);
    }

    @Override
    public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, List<String> options, Card cardToShow, Map<String, Object> params) {
        return getAi().confirmAction(sa, mode, message, params);
    }

    @Override
    public boolean confirmBidAction(SpellAbility sa, PlayerActionConfirmMode mode, String string,
            int bid, Player winner) {
        return getAi().confirmBidAction(sa, mode, string, bid, winner);
    }

    @Override
    public boolean confirmStaticApplication(Card hostCard, PlayerActionConfirmMode mode, String message, String logic) {
        return getAi().confirmStaticApplication(hostCard, logic);
    }

    // TODO: accept based on game state (infinite loop / unwinnable position); always declines for now
    public boolean acceptsDrawOffer() {
        return false;
    }

    @Override
    public boolean confirmTrigger(WrappedAbility wrapper) {
        final SpellAbility sa = wrapper.getWrappedAbility();
        //final Trigger regtrig = wrapper.getTrigger();
        if (wrapper.isMandatory()) {
            return true;
        }
        if (RunawayLoop.triggerExceeded(player, sa)) {
            return false; // an optional trigger that keeps causing itself (two Enduring Scalelords) has to stop somewhere
        }
        // Store/replace target choices more properly to get this SA cleared.
        TargetChoices tc = null;
        TargetChoices subtc = null;
        boolean storeChoices = sa.usesTargeting();
        final SpellAbility sub = sa.getSubAbility();
        boolean storeSubChoices = sub != null && sub.usesTargeting();
        boolean ret = true;

        if (storeChoices) {
            tc = sa.getTargets();
            sa.resetTargets();
        }
        if (storeSubChoices) {
            subtc = sub.getTargets();
            sub.resetTargets();
        }
        // There is no way this doTrigger here will have the same target as stored above
        // So it's possible it's making a different decision here than will actually happen
        if (!brains.doTrigger(sa, false)) {
            ret = false;
        }
        if (storeChoices) {
            sa.resetTargets();
            sa.setTargets(tc);
        }
        if (storeSubChoices) {
            sub.resetTargets();
            sub.setTargets(subtc);
        }

        if (ret) {
            RunawayLoop.noteTrigger(player, sa);
        }
        return ret;
    }

    @Override
    public boolean confirmPayment(CostPart costPart, String prompt, SpellAbility sa) {
        return brains.confirmPayment(costPart); // AI is expected to know what it is paying for at the moment (otherwise add another parameter to this method)
    }

    @Override
    public boolean confirmReplacementEffect(ReplacementEffect replacementEffect, SpellAbility effectSA, GameEntity affected, String question) {
        Card host = replacementEffect.getHostCard();
        if (host.hasAlternateState()) {
            host = host.getGame().getCardState(host);
        }
        if (effectSA != null) {
            effectSA.setActivatingPlayer(host.getController());
        }
        return brains.aiShouldRun(replacementEffect, effectSA, host, affected);
    }

    @Override
    public List<Card> exertAttackers(List<Card> attackers) {
        return AiAttackController.exertAttackers(attackers, brains.getAttackAggression());
    }
 
    @Override
    public List<Card> enlistAttackers(List<Card> attackers) {
        CardCollection cards = CostEnlist.getCardsForEnlisting(brains.getPlayer());
        cards = CardLists.filter(cards, CardPredicates.hasGreaterPowerThan(0));
        CardCollection chosenAttackers = new CardCollection(attackers);
        ComputerUtilCard.sortByEvaluateCreature(chosenAttackers);

        // do not enlist more than available payment choices (currently ignores multiple instances of Enlist, but can that even happen?)
        if (attackers.size() > cards.size()) {
            chosenAttackers = chosenAttackers.subList(0, cards.size());
        }
        // TODO check if not needed as defender
        return chosenAttackers;
    }

    @Override
    public CardCollection orderBlockers(Card attacker, CardCollection blockers) {
        return AiBlockController.orderBlockers(attacker, blockers);
    }

    @Override
    public CardCollection orderBlocker(Card attacker, Card blocker, CardCollection oldBlockers) {
    	return AiBlockController.orderBlocker(attacker, blocker, oldBlockers);
    }

    @Override
    public CardCollection orderAttackers(Card blocker, CardCollection attackers) {
        return AiBlockController.orderAttackers(blocker, attackers);
    }

    @Override
    public void reveal(CardCollectionView cards, ZoneType zone, Player owner, String messagePrefix, boolean addSuffix) {
        for (Card c : cards) {
            AiCardMemory.rememberCard(player, c, AiCardMemory.MemorySet.REVEALED_CARDS);
        }
    }

    @Override
    public void reveal(List<CardView> cards, ZoneType zone, PlayerView owner, String messagePrefix, boolean addSuffix) {
        for (CardView cv : cards) {
            AiCardMemory.rememberCard(player, player.getGame().findByView(cv), AiCardMemory.MemorySet.REVEALED_CARDS);
        }
    }

    @Override
    public ImmutablePair<CardCollection, CardCollection> arrangeForScry(CardCollection topN) {
        CardCollection toBottom = new CardCollection();
        CardCollection toTop = new CardCollection();

        for (Card c: topN) {
            if (ComputerUtil.scryWillMoveCardToBottomOfLibrary(player, c)) {
                toBottom.add(c);
            } else {
                toTop.add(c);
            }
        }

        // put the rest on top in random order
        CardLists.shuffle(toTop);
        return ImmutablePair.of(toTop, toBottom);
    }

    /* (non-Javadoc)
     * @see forge.game.player.PlayerController#arrangeForSurveil(forge.game.card.CardCollection)
     */
    @Override
    public ImmutablePair<CardCollection, CardCollection> arrangeForSurveil(CardCollection topN) {
        CardCollection toGraveyard = new CardCollection();
        CardCollection toTop = new CardCollection();

        // TODO: Currently this logic uses the same routine as Scry. Possibly differentiate this and implement
        // a specific logic for Surveil (e.g. maybe to interact better with Reanimator strategies etc.).
        if (getPlayer().getCardsIn(ZoneType.Library).size() <= getAi().getIntProperty(AiProps.SURVEIL_NUM_CARDS_IN_LIBRARY_TO_BAIL)) {
            toTop.addAll(topN);
        } else {
            for (Card c : topN) {
                if (ComputerUtil.scryWillMoveCardToBottomOfLibrary(player, c)) {
                    toGraveyard.add(c);
                } else {
                    toTop.add(c);
                }
            }
        }

        CardLists.shuffle(toTop);
        return ImmutablePair.of(toTop, toGraveyard);
    }

    @Override
    public boolean willPutCardOnTop(Card c) {
        // This is used for Clash. Currently uses Scry logic to determine whether the card should be put on top.
        // Note that the AI does not know what will happen next (another clash or that would become his topdeck)

        return !ComputerUtil.scryWillMoveCardToBottomOfLibrary(player, c);
    }

    @Override
    public CardCollectionView orderMoveToZoneList(CardCollectionView cards, ZoneType destinationZone, SpellAbility source) {
        //TODO Add more logic for AI ordering here

        if (cards.isEmpty()) {
            return cards;
        }

        if (destinationZone == ZoneType.Graveyard) {
            // In presence of Volrath's Shapeshifter in deck, try to place the best creature on top of the graveyard
            if (getGame().getCardsInGame().anyMatch(card -> {
                // need a custom predicate here since Volrath's Shapeshifter may have a different name OTB
                return card.getOriginalState(CardStateName.Original).getName().equals("Volrath's Shapeshifter");
            })) {
                int bestValue = 0;
                Card bestCreature = null;
                for (Card c : cards) {
                    int curValue = ComputerUtilCard.evaluateCreature(c);
                    if (c.isCreature() && curValue > bestValue) {
                        bestValue = curValue;
                        bestCreature = c;
                    }
                }

                if (bestCreature != null) {
                    CardCollection reordered = new CardCollection();
                    for (Card c : cards) {
                        if (!c.equals(bestCreature)) {
                            reordered.add(c);
                        }
                    }
                    reordered.add(bestCreature);
                    return reordered;
                }
            }
        } else if (destinationZone == ZoneType.Library) {
            // Doomsday: the five cards go on top in the order that draws through to the winner
            if (source != null && DoomsdayPile.isDoomsday(source.getHostCard())) {
                try {
                    final CardCollectionView pile = DoomsdayPile.order(player, cards);
                    if (pile != null) {
                        return pile;
                    }
                } catch (final RuntimeException e) {
                    // fall through to the general ordering
                }
            }
            // Ponder and similar cards
            Player p = cards.getFirst().getController(); // whose library are we reordering?
            CardCollection reordered = new CardCollection();

            // Try to use the Scry logic to figure out what should be closer to the top and what should be closer to the bottom
            CardCollection topLands = new CardCollection(), topNonLands = new CardCollection(), bottom = new CardCollection();
            for (Card c : cards) {
                if (ComputerUtil.scryWillMoveCardToBottomOfLibrary(p, c)) {
                    bottom.add(c);
                } else {
                    if (c.isLand()) {
                        topLands.add(c);
                    } else {
                        topNonLands.add(c);
                    }
                }
            }

            int landsOTB = CardLists.count(p.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS_PRODUCING_MANA);

            if (!p.isOpponentOf(player)) {
                if (landsOTB <= 2) {
                    // too few lands, add all the lands from the "top" category first
                    reordered.addAll(topLands);
                    topLands.clear();
                } else {
                    // we would have scried a land to top, so add one land from the "top" category if it's available there, but not more
                    if (!topLands.isEmpty()) {
                        Card first = topLands.getFirst();
                        reordered.add(first);
                        topLands.remove(first);
                    }
                }
                // add everything that was deemed playable
                reordered.addAll(topNonLands);
                // then all the land extras that may be there
                reordered.addAll(topLands);
                // and then everything else that was deemed unplayable and thus scriable to the bottom
                reordered.addAll(bottom);
            } else {
                // try to screw the opponent up as much as possible by placing the uncastables first
                reordered.addAll(bottom);
                if (landsOTB <= 5) {
                    reordered.addAll(topNonLands);
                    reordered.addAll(topLands);
                } else {
                    reordered.addAll(topLands);
                    reordered.addAll(topNonLands);
                }
            }

            if (orderedMoveToTopOfLibrary(destinationZone, source)) {
                //Cards going to the top of a deck are returned in reverse order.
                Collections.reverse(reordered);
            }

            assert(reordered.size() == cards.size());

            return reordered;
        }

        // Default: return with the same order as was passed into this method
        return cards;
    }

    @Override
    public CardCollection chooseCardsToDiscardFrom(Player p, SpellAbility sa, CardCollection validCards, int min, int max, DelayedReveal delayedReveal) {
        if (p == player) {
            return brains.getCardsToDiscard(min, max, validCards, sa);
        }

        if (delayedReveal != null) {
            reveal(delayedReveal);
        }

        boolean isTargetFriendly = !p.isOpponentOf(player);

        return isTargetFriendly
               ? ComputerUtil.getCardsToDiscardFromFriend(player, p, sa, validCards, min, max)
               : ComputerUtil.getCardsToDiscardFromOpponent(player, p, sa, validCards, min, max);
    }

    @Override
    public void playSpellAbilityNoStack(SpellAbility effectSA, boolean canSetupTargets) {
        if (canSetupTargets)
            brains.doTrigger(effectSA, true); // first parameter does not matter, since return value won't be used
        ComputerUtil.playNoStack(player, effectSA, getGame(), true);
    }

    @Override
    public CardCollectionView chooseCardsToDelve(int genericAmount, CardCollection grave) {
        return getAi().chooseCardsToDelve(genericAmount, grave);
    }

    @Override
    public CardCollectionView chooseCardsToDiscardUnlessType(int num, CardCollectionView hand, String[] uTypes, SpellAbility sa) {
        Iterable<Card> cardsOfType = IterableUtil.filter(hand, CardPredicates.restriction(uTypes, sa.getActivatingPlayer(), sa.getHostCard(), sa));
        if (!Iterables.isEmpty(cardsOfType)) {
            Card toDiscard = Aggregates.itemWithMin(cardsOfType, Card::getCMC);
            return new CardCollection(toDiscard);
        }
        return getAi().getCardsToDiscard(num, null, sa);
    }

    @Override
    public Mana chooseManaFromPool(List<Mana> manaChoices) {
        return manaChoices.get(0); // no brains used
    }

    @Override
    public String chooseSomeType(String kindOfType, SpellAbility sa, Collection<String> validTypes, boolean isOptional) {
        String chosen = ComputerUtil.chooseSomeType(player, kindOfType, sa, validTypes);
        if (StringUtils.isBlank(chosen) && !validTypes.isEmpty()) {
            chosen = validTypes.iterator().next();
            System.err.println("AI has no idea how to choose " + kindOfType +", defaulting to arbitrary element: " + chosen);
        }
        return chosen;
    }

    @Override
    public Object vote(SpellAbility sa, String prompt, List<Object> options, ListMultimap<Object, Player> votes, Player forPlayer, boolean optional) {
        return ComputerUtil.vote(player, options, sa, votes, forPlayer);
    }

    @Override
    public Sticker chooseSticker(List<Sticker> options, Card target, SpellAbility sa, boolean isOptional) {
        return PutStickerAi.chooseSticker(options, target, sa, isOptional);
    }

    @Override
    public int chooseStickerNamePosition(Sticker sticker, Card target) {
        return 0;
    }

    @Override
    public Card chooseCardToKeepStickers(CardCollectionView options) {
        return ComputerUtilCard.getBestAI(options);
    }

    @Override
    public String chooseSector(Card assignee, String ai, List<String> sectors) {
        return Aggregates.random(sectors);
    }

    @Override
    public int chooseSprocket(Card assignee, List<Integer> sprockets) {
        int nextSprocket = (player.getCrankCounter() % 3) + 1;
        if(sprockets.contains(nextSprocket))
            return nextSprocket;
        else if(sprockets.contains((nextSprocket % 3) + 1))
            return (nextSprocket % 3) + 1;
        return sprockets.stream().findAny().orElse(0);
    }

    @Override
    public PlanarDice choosePDRollToIgnore(List<PlanarDice> rolls) {
        //TODO create AI logic for this
        return Aggregates.random(rolls);
    }

    @Override
    public Integer chooseRollToIgnore(List<Integer> rolls) {
        //TODO create AI logic for this
        return Aggregates.random(rolls);
    }

    @Override
    public List<RollDiceEffect.DieRollResult> chooseDiceToReroll(List<RollDiceEffect.DieRollResult> rolls, int min, int max) {
        //TODO create AI logic for this
        return Aggregates.random(rolls, min);
    }

    @Override
    public RollDiceEffect.DieRollResult chooseRollToModify(List<RollDiceEffect.DieRollResult> rolls) {
        //TODO create AI logic for this
        return Aggregates.random(rolls);
    }

    @Override
    public RollDiceEffect.DieRollResult chooseRollToSwap(List<RollDiceEffect.DieRollResult> rolls) {
        //TODO create AI logic for this
        return Aggregates.random(rolls);
    }

    @Override
    public String chooseRollSwapValue(List<String> swapChoices, Integer currentResult, int power, int toughness) {
        //TODO create AI logic for this
        return Aggregates.random(swapChoices);
    }

    @Override
    public StaticAbility chooseAbilityToModifyWith(List<StaticAbility> abilities, String message) {
        return null;
    }

    /** Momir Basic and MoJhoSto: every deck is basic lands, the avatar in the command zone is the whole game. */
    private boolean isBasicLandDeckVariant() {
        final forge.game.GameRules rules = player.getGame().getRules();
        return rules.hasAppliedVariant(forge.game.GameType.MomirBasic) || rules.hasAppliedVariant(forge.game.GameType.MoJhoSto)
                || player.isCardInCommand("Momir Vig, Simic Visionary Avatar");
    }

    @Override
    public boolean mulliganKeepHand(Player firstPlayer, int cardsToReturn)  {
        if (isBasicLandDeckVariant()) {
            return true; // Momir Basic / MoJhoSto: the deck is all basic lands and the avatar does the work, there is nothing to mulligan for
        }
        if (brains.useSmartMulligan()) {
            try {
                return OpeningHand.keep(player, player.getCardsIn(ZoneType.Hand), cardsToReturn,
                        firstPlayer == player, brains.deckPlan(player), brains.getIntProperty(AiProps.MULLIGAN_THRESHOLD));
            } catch (final RuntimeException e) {
                // fall back to the standard rule below
            }
        }
        return classicMulliganKeepsHand(player.getCardsIn(ZoneType.Hand), cardsToReturn);
    }

    /** Applies the classic keep heuristic to the hand that remains after its own bottoming choice. */
    boolean classicMulliganKeepsHand(final CardCollectionView hand, final int cardsToReturn) {
        final CardCollection bottom = classicMulliganBottomCards(hand, cardsToReturn);
        final CardCollection kept = new CardCollection(hand);
        kept.removeAll(bottom);
        return !OpeningHand.hasOnlyLandsAndCreatureAuras(kept)
                && !ComputerUtil.wantMulligan(player, cardsToReturn);
    }

    @Override
    public CardCollectionView tuckCardsViaMulligan(CardCollectionView hand, int cardsToReturn) {
        if (brains.useSmartMulligan()) {
            try {
                return CardCollection.getView(OpeningHand.toBottom(player, hand, cardsToReturn,
                        player.getGame().getStartingPlayer() == player,
                        brains.deckPlan(player)));
            } catch (final RuntimeException e) {
                // fall back to the standard rule below
            }
        }
        return CardCollection.getView(classicMulliganBottomCards(hand, cardsToReturn));
    }

    /** Selects the cards the classic mulligan path will bottom, without mutating the supplied hand view. */
    CardCollection classicMulliganBottomCards(final CardCollectionView hand, final int cardsToReturn) {
        // TODO This is better than it was before, but still suboptimal (but fast).
        // Maybe score a bunch of hands based on projected hand size and return the "duds"
        final int numLandsDesired = (player.getStartingHandSize() - cardsToReturn) / 2;
        final CardCollection remaining = new CardCollection(hand);
        final CardCollection toReturn = new CardCollection();
        for (int i = 0; i < cardsToReturn; i++) {
            remaining.removeAll(toReturn);

            final CardCollection landsInHand = CardLists.filter(remaining, CardPredicates.LANDS);
            final int numLandsInHand = landsInHand.size();

            // If we're flooding with lands, get rid of the worst land we have
            if (numLandsInHand > 0 && numLandsInHand > numLandsDesired) {
                final CardCollection producingLands = CardLists.filter(landsInHand, CardPredicates.LANDS_PRODUCING_MANA);
                final CardCollection nonProducingLands = CardLists.filter(landsInHand, CardPredicates.LANDS_PRODUCING_MANA.negate());
                final Card worstLand = nonProducingLands.isEmpty() ? ComputerUtilCard.getWorstLand(producingLands)
                        : ComputerUtilCard.getWorstLand(nonProducingLands);
                toReturn.add(worstLand);
                continue;
            }

            // See if we'd scry something to the bottom. If we want to, probably get rid of it.
            final CardCollection scryBottom = new CardCollection();
            for (final Card c : remaining) {
                // Lands are evaluated separately above, factoring in the number of cards to be returned to the library
                if (!c.isLand() && !toReturn.contains(c) && !willPutCardOnTop(c)) {
                    scryBottom.add(c);
                }
            }
            if (!scryBottom.isEmpty()) {
                CardLists.sortByCmcDesc(scryBottom);
                toReturn.add(scryBottom.getFirst()); // assume the max CMC one is worse since we're not guaranteed to have lands for it
                continue;
            }

            // If we don't want to scry anything to the bottom, remove the worst card that we have in order to satisfy the requirement
            toReturn.add(ComputerUtilCard.getWorstAI(remaining));
        }
        return toReturn;
    }

    @Override
    public void declareAttackers(Player attacker, Combat combat) {
        brains.declareAttackers(attacker, combat);
    }

    @Override
    public void declareBlockers(Player defender, Combat combat) {
        brains.declareBlockersFor(defender, combat);
        // CR 805.10d: an illegal team block is declared again, so drop this player's blocks rather than repeat it
        if (defender.getSharedTeam().size() > 1 && CombatUtil.validateTeamBlock(combat, defender) != null) {
            for (final Card blocker : CardLists.filterControlledBy(combat.getAllBlockers(), defender)) {
                combat.undoBlockingAssignment(blocker);
            }
        }
    }

    @Override
    public List<SpellAbility> chooseSpellAbilityToPlay() {
        return brains.chooseSpellAbilityToPlay();
    }

    @Override
    public boolean playChosenSpellAbility(SpellAbility sa) {
        if (sa.isLandAbility()) {
            if (sa.canPlay()) {
                sa.resolve();
            }
        } else {
            playWithRollback(sa, getDeferredTargetingPlayerAction(sa));
        }
        return true;
    }

    /** Whether any part of the ability chain has targets: only those can fail to go on the stack for lack of them. */
    private static boolean usesTargeting(final SpellAbility sa) {
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            if (a.usesTargeting()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Casts or activates the ability. As a last resort against an illegal cast (costs paid, then the targets turn out
     * not to be legal, "Couldn't add to stack, failed to target"), a snapshot is taken first, only for abilities that
     * have targets and only in the real game, and the cast is taken back if it failed: lands untap, sacrificed or
     * discarded cards come back, the card returns to where it was. The AI then does not try it again this turn.
     *
     * @return whether the ability was put on the stack (or resolved) without a rollback
     */
    public boolean playWithRollback(final SpellAbility sa, final Consumer<SpellAbility> chooseTargets) {
        final Game game = player.getGame();
        final boolean guarded = AI_ROLLBACK && !game.isSimulationCopy() && !sa.isCopied() && !sa.isTrigger() && usesTargeting(sa);
        final UndoManager.Mark mark = guarded ? game.getUndoManager().markForRollback(game) : null;
        final int hostId = sa.getHostCard().getId();
        final int failedBefore = game.getStack().getIllegalAdditionCount(sa.getHostCard());
        final String key = AiController.castKey(sa);

        final boolean played = ComputerUtil.handlePlayingSpellAbility(player, sa, chooseTargets);

        if (!sa.isCopied() && !sa.isTrigger() && game.getStack().getIllegalAdditionCount(sa.getHostCard()) > failedBefore) {
            // MagicStack already refunded the mana and returned the card; remember it so the AI does not pick it again
            getAi().noteFailedCast(key); // before any restore: this memory is not part of the game
            if (guarded) {
                final boolean restored = game.getUndoManager().rollbackTo(game, mark);
                game.fireEvent(new forge.game.event.GameEventAddLog(forge.game.GameLogEntryType.STACK_ADD,
                        "AI cast of card #" + hostId + " was taken back" + (restored ? "" : " (no snapshot, the card was returned by hand)")));
            }
            return false;
        }
        if (!played && !sa.isCopied() && !sa.isTrigger()) {
            getAi().noteFailedCast(key); // it did not go on the stack: not again this turn, or the AI picks it forever
        }
        return played;
    }

    /**
     * If any ability in the SA chain has a TargetingPlayer,
     * defers the human choice from canPlayAI (worker thread with possibly low timeout)
     * to handlePlayingSpellAbility (game thread, no timeout).
     */
    private Consumer<SpellAbility> getDeferredTargetingPlayerAction(SpellAbility sa) {
        while (sa != null) {
            if (sa.hasParam("TargetingPlayer") && sa.getTargetingPlayer() != null) {
                return root -> {
                    SpellAbility cur = root;
                    while (cur != null) {
                        if (cur.hasParam("TargetingPlayer") && cur.getTargetingPlayer() != null) {
                            cur.clearTargets();
                            cur.getTargetingPlayer().getController().chooseTargetsFor(cur);
                            // there's a chance a target gets selected that makes the cost unaffordable
                            if (!ComputerUtilCost.canPayCost(root, root.getActivatingPlayer(), false)) {
                                cur.resetTargets();
                                root.setSkip(true);
                                return;
                            }
                        }
                        cur = cur.getSubAbility();
                    }
                };
            }
            sa = sa.getSubAbility();
        }
        return null;
    }

    @Override
    public CardCollectionView chooseCardsToDiscardToMaximumHandSize(int numDiscard) {
        return brains.getCardsToDiscard(numDiscard, null, null);
    }

    @Override
    public CardCollectionView chooseCardsToRevealFromHand(int min, int max, CardCollectionView valid) {
        int numCardsToReveal = Math.min(max, valid.size());
        return numCardsToReveal == 0 ? CardCollection.EMPTY : (CardCollection)valid.subList(0, numCardsToReveal);
    }

    @Override
    public Player chooseStartingPlayer(boolean isFirstGame) {
        return this.player; // AI is brave :)
    }

    @Override
    public PlayerZone chooseStartingHand(List<PlayerZone> zones) {
        // Rate all the hands using the AI's hand evaluation function
        int bestScore = Integer.MIN_VALUE;
        PlayerZone bestZone = null;
        for (PlayerZone zone : zones) {
            int score = ComputerUtil.scoreHand(zone.getCards(), this.player, 0);
            if (score > bestScore) {
                bestScore = score;
                bestZone = zone;
            }
        }

        return bestZone;
    }

    @Override
    public List<SpellAbility> chooseSaToActivateFromOpeningHand(List<SpellAbility> usableFromOpeningHand) {
        return brains.chooseSaToActivateFromOpeningHand(usableFromOpeningHand);
    }

    @Override
    public int chooseNumber(SpellAbility sa, String title, int min, int max) {
        return brains.chooseNumber(sa, title, min, max);
    }

    @Override
    public int chooseNumber(SpellAbility sa, String string, int min, int max, Map<String, Object> params) {
        return SpellApiToAi.Converter.get(sa).chooseNumber(player, sa, min, max, params);
    }

    @Override
    public int chooseNumber(SpellAbility sa, String title, List<Integer> options, Player relatedPlayer) {
        return brains.chooseNumber(sa, title, options, relatedPlayer);
    }

    /* (non-Javadoc)
     * @see forge.game.player.PlayerController#chooseFlipResult(forge.Card, forge.game.player.Player, java.lang.String[], boolean)
     */
    @Override
    public boolean chooseFlipResult(SpellAbility sa, Player flipper, boolean call) {
        if (call) {
            // Win if possible
            return true;
        }
        // heads or tails, AI doesn't know which is better now
        return MyRandom.getRandom().nextBoolean();
    }

    @Override
    public Pair<SpellAbilityStackInstance, GameObject> chooseTarget(SpellAbility saSrc, List<Pair<SpellAbilityStackInstance, GameObject>> allTargets) {
        // TODO Teach AI how to determine the most damaging subability when retargeting a spell
        // with multiple targets (Arc Lightning, Cone of Flame, etc.) with Spellskite
        // (currently simply always returns the first valid target ability)
        return allTargets.get(0);
    }

    @Override
    public void notifyOfValue(SpellAbility saSource, GameObject realtedTarget, String value) {
        // AI should take into consideration creature types, numbers and other information (mostly choices) arriving through this channel
    }

    @Override
    public boolean chooseBinary(SpellAbility sa, String question, BinaryChoiceType kindOfChoice, Boolean defaultVal) {
        switch (kindOfChoice) {
            case TapOrUntap:
                // the effect says what is natural for the target (tap an opponent's permanent, untap one's own); with no
                // such hint (Turnabout) the player it is aimed at decides: untap one's own, tap the opponent's
                if (defaultVal != null) {
                    return defaultVal;
                }
                for (SpellAbility node = sa; node != null; node = node.getSubAbility()) {
                    if (node.usesTargeting() && node.getTargets() != null) {
                        for (final forge.game.player.Player p : node.getTargets().getTargetPlayers()) {
                            return !p.equals(player);
                        }
                    }
                }
                return true;
            case UntapOrLeaveTapped:
                Card source = sa.getHostCard();
                if (source != null && source.hasSVar("AIUntapPreference")) {
                    switch (source.getSVar("AIUntapPreference")) {
                        case "Always":
                            return true;
                        case "Never":
                            return false;
                        case "StorageLand":
                            return shouldUntapStorageLand(source);
                        case "NothingRemembered":
                            if (!source.hasRemembered()) {
                                return true;
                            } else {
                                Card rem = (Card) source.getFirstRemembered();
                                if (!rem.isInPlay()) {
                                    return true;
                                }
                            }
                            break;
                        case "BetterTgtThanRemembered":
                            if (source.hasGainControlTarget()) {
                                Card rem = source.getGainControlTargets().get(0);
                                //  avoid pumping opponent creature
                                if (!rem.isInPlay() || rem.getController().isOpponentOf(source.getController())) {
                                    return true;
                                }
                                for (Card c : source.getController().getCreaturesInPlay()) {
                                    if (c != rem && ComputerUtilCard.evaluateCreature(c) > ComputerUtilCard.evaluateCreature(rem) + 30) {
                                        return true;
                                    }
                                }
                                return false;
                            }
                            break;
                        default:
                            break;
                    }
                }
                return defaultVal != null && defaultVal;
            case LeftOrRight: return brains.chooseDirection(sa);
            case OddsOrEvens: return brains.chooseEvenOdd(sa);
            case HeadsOrTails:
                // this is the result if AI gets to choose after
                return true;
            default:
                return MyRandom.getRandom().nextBoolean();
        }
    }

    private static boolean shouldUntapStorageLand(Card source) {
        final int otherManaSources = CardLists.count(source.getController().getLandsInPlay(),
                land -> land != source && CardPredicates.LANDS_PRODUCING_MANA.test(land));
        final int availableMana = otherManaSources + source.getCounters(CounterType.getType("STORAGE"));
        return source.getController().getCardsIn(ZoneType.Hand).anyMatch(
                card -> card.getCMC() > otherManaSources && card.getCMC() <= availableMana);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * forge.game.player.PlayerController#chooseBinary(forge.game.spellability.
     * SpellAbility, java.lang.String,
     * forge.game.player.PlayerController.BinaryChoiceType, java.util.Map)
     */
    @Override
    public boolean chooseBinary(SpellAbility sa, String question, BinaryChoiceType kindOfChoice, Map<String, Object> params) {
        return SpellApiToAi.Converter.get(sa).chooseBinary(kindOfChoice, sa, params);
    }

    @Override
    public List<AbilitySub> chooseModeForAbility(SpellAbility sa, List<AbilitySub> possible, int min, int num, boolean allowRepeat) {
        AbilitySub untapMode = null;
        if (FlickerLoopPlan.untapGoal(player, sa.getHostCard()) != null) {
            for (final AbilitySub mode : possible) {
                if (mode.getApi() == ApiType.Untap) {
                    untapMode = mode; // untap the Gilded Lotus
                    break;
                }
            }
        }
        if (untapMode != null && num == 1 && min <= 1) {
            return new java.util.ArrayList<>(java.util.Collections.singletonList(untapMode));
        }
        List<AbilitySub> result = brains.chooseModeForAbility(sa, possible, min, num, allowRepeat);
        if (untapMode != null && result != null && !result.isEmpty() && !result.contains(untapMode)) {
            // several modes to choose: the number stays, the Untap mode takes the first place
            result = new java.util.ArrayList<>(result);
            result.set(0, untapMode);
        }
        if (result != null) {
            return result;
        }
        /**
         * Called when CharmEffect resolves for the AI to select its choices.
         * The list of chosen options (sa.getChosenList()) should be set by
         * CharmAi.canPlayAi() for cast spells while CharmAi.doTrigger() deals
         * with triggers. The logic in CharmAi should only be called once to
         * account for probabilistic choices that may result in different
         * results in subsequent calls.
         */
        if (sa.getChosenList() == null) {
            getAi().doTrigger(sa, true);
        }
        return sa.getChosenList();
    }

    @Override
    public byte chooseColorAllowColorless(String message, Card card, ColorSet colors) {
        final String c = ComputerUtilCard.getMostProminentColor(player.getCardsIn(ZoneType.Hand));
        byte chosenColorMask = MagicColor.fromName(c);
        if ((colors.getColor() & chosenColorMask) != 0) {
            return chosenColorMask;
        }
        return Iterables.getFirst(colors, MagicColor.Color.COLORLESS).getColorMask();
    }

    @Override
    public byte chooseColor(String message, SpellAbility sa, ColorSet colors) {
        if (colors.countColors() < 2) {
            return Iterables.getFirst(colors, MagicColor.Color.WHITE).getColorMask();
        }
        // You may switch on sa.getApi() here and use sa.getParam("AILogic")
        CardCollectionView hand = player.getCardsIn(ZoneType.Hand);
        if (sa.getApi() == ApiType.Mana) {
            final byte wantedColor = AuraUntapLoopPlan.wantedColor(player, sa);
            if (wantedColor != 0 && (colors.getColor() & wantedColor) != 0) {
                return wantedColor; // the colour that the untap of an Aura on this creature asks for
            }
            final byte flickerColor = FlickerLoopPlan.flickerColor(player);
            // a coloured shard (the {R} of a Fireball) is paid with its own colour; only a generic one takes the flicker's colour
            if (flickerColor != 0 && (shardBeingPaid == null || shardBeingPaid.isGeneric()) && sa.getHostCard() != null && sa.getHostCard().equals(FlickerLoopPlan.lotus(player))
                    && FlickerLoopPlan.lotusLoop(player) && (colors.getColor() & flickerColor) != 0) {
                return flickerColor; // the colour the flicker costs ({1}{U} of Deadeye Navigator)
            }
            if (shardBeingPaid != null) {
                return ComputerUtilMana.chooseColorForShard(shardBeingPaid, colors.getColor());
            }
            hand = CardCollection.combine(hand, player.getCardsIn(ZoneType.Stack));
            // what the cards that the mana is for still lack: the cards that a Lion's Eye Diamond has just discarded
            // are those (a Past in Flames casts them from the graveyard), so they are counted as well
            final CardCollection wanted = new CardCollection(hand);
            for (final Card g : player.getCardsIn(ZoneType.Graveyard)) {
                if (g.getTurnInZone() == player.getGame().getPhaseHandler().getTurn() && !g.isLand() && !g.isCreature()
                        && (g.isInstant() || g.isSorcery())) {
                    wanted.add(g);
                }
            }
            final byte lacking = ComputerUtilMana.colorShortfall(player, wanted, colors.getColor());
            if (lacking != 0) {
                return lacking;
            }
        }
        final String c = ComputerUtilCard.getMostProminentColor(hand);
        byte chosenColorMask = MagicColor.fromName(c);

        if ((colors.getColor() & chosenColorMask) != 0) {
            return chosenColorMask;
        }
        return Iterables.getFirst(colors, MagicColor.Color.WHITE).getColorMask();
    }

    @Override
    public ColorSet chooseColors(String message, SpellAbility sa, int min, int max, ColorSet options) {
        return ColorSet.fromNames(ComputerUtilCard.chooseColor(sa, min, max, options.stream().map(MagicColor.Color::getName).collect(Collectors.toList())));
    }

    /*
     * (non-Javadoc)
     *
     * @see forge.game.player.PlayerController#chooseCounterType(java.util.List,
     * forge.game.spellability.SpellAbility, java.lang.String, java.util.Map)
     */
    @Override
    public CounterType chooseCounterType(List<CounterType> options, SpellAbility sa, String prompt,
            Map<String, Object> params) {
        // short cut if there is no options to choose
        if (options.size() <= 1) {
            return Iterables.getFirst(options, null);
        }
        return SpellApiToAi.Converter.get(sa).chooseCounterType(options, sa, params);
    }

    @Override
    public String chooseKeywordForPump(final List<String> options, final SpellAbility sa, final String prompt, final Card tgtCard) {
        if (options.size() <= 1) {
            return Iterables.getFirst(options, null);
        }
        List<String> possible = Lists.newArrayList();
        CardCollection oppUntappedCreatures = CardLists.filter(player.getOpponents().getCreaturesInPlay(), CardPredicates.UNTAPPED);
        if (tgtCard != null) {
            for (String kw : options) {
                if (tgtCard.hasKeyword(kw)) {
                    continue;
                } else if ("Indestructible".equals(kw)) {
                    if (oppUntappedCreatures.isEmpty()) {
                        continue; // no threats on battlefield - removal still a concern perhaps?
                    } else {
                        possible.clear();
                        possible.add(kw); // prefer Indestructible above all else
                        break;
                    }
                } else if ("Flying".equals(kw)) {
                    if (oppUntappedCreatures.isEmpty()) {
                        continue; // no need for evasion
                    } else {
                        boolean flyingGood = true;
                        for (Card c : oppUntappedCreatures) {
                            if (c.hasKeyword(Keyword.FLYING) || c.hasKeyword(Keyword.REACH)) {
                                flyingGood = false;
                                break;
                            }
                        }
                        if (flyingGood) {
                            possible.clear();
                            possible.add(kw); // flying is great when no one else has it
                            break;
                        } // even if opp has flying or reach, flying might still be useful so we won't skip it
                    }
                } else if (kw.startsWith("Protection from ")) {
                    //currently, keyword choice lists only include color protection
                    final String fromWhat = kw.substring(16);
                    boolean found = false;
                    for (String color : MagicColor.Constant.ONLY_COLORS) {
                        if (color.equalsIgnoreCase(fromWhat)) {
                            CardCollection known = player.getOpponents().getCardsIn(ZoneType.Battlefield);
                            for (final Card c : known) {
                                if (c.associatedWithColor(color)) {
                                    found = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (!found) {
                        continue;
                    }
                }
                possible.add(kw);
            }
        }
        if (!possible.isEmpty()) {
            return Aggregates.random(possible);
        }

        return Aggregates.random(options); // if worst comes to worst, at least do something
    }

    @Override
    public ReplacementEffect chooseSingleReplacementEffect(List<ReplacementEffect> possibleReplacers) {
        return brains.chooseSingleReplacementEffect(possibleReplacers);
    }

    @Override
    public StaticAbility chooseSingleStaticAbility(List<StaticAbility> possibleStatics) {
        // only matters in corner cases
        return Iterables.getFirst(possibleStatics, null);
    }

    @Override
    public String chooseProtectionType(SpellAbility sa, List<String> choices) {
        String choice = choices.get(0);
        SpellAbility hostsa = null;     //for Protect sub-ability
        if (getGame().stack.size() > 1) {
            for (SpellAbilityStackInstance si : getGame().getStack()) {
                SpellAbility spell = si.getSpellAbility();
                if (sa != spell && sa.getHostCard() != spell.getHostCard()) {
                    String s = ProtectAi.toProtectFrom(spell.getHostCard(), sa);
                    if (s != null) {
                        return s;
                    }
                    break;
                }
            }
        }
        final Combat combat = getGame().getCombat();
        if (combat != null) {
            if (getGame().stack.size() == 1) {
                SpellAbility topstack = getGame().stack.peekAbility();
                if (topstack.getSubAbility() == sa) {
                    hostsa = topstack;
                }
            }
            Card toSave = hostsa == null ? sa.getTargetCard() : hostsa.getTargetCard();
            CardCollection threats = null;
            if (toSave != null) {
                if (combat.isBlocked(toSave)) {
                    threats = combat.getBlockers(toSave);
                }
                if (combat.isBlocking(toSave)) {
                    threats = combat.getAttackersBlockedBy(toSave);
                }
            }
            if (threats != null && !threats.isEmpty()) {
                ComputerUtilCard.sortByEvaluateCreature(threats);
                String s = ProtectAi.toProtectFrom(threats.get(0), sa);
                if (s != null) {
                    return s;
                }
            }
        }
        final PhaseHandler ph = getGame().getPhaseHandler();
        if (ph.is(PhaseType.MAIN1, sa.getActivatingPlayer()) && sa.getTargetCard() != null) {
            AiAttackController aiAtk = new AiAttackController(sa.getActivatingPlayer(), sa.getTargetCard());
            String s = aiAtk.toProtectAttacker(sa);
            if (s != null) {
                return s;
            }
        }
        final String logic = sa.getParam("AILogic");
        if (logic == null || logic.equals("MostProminentHumanCreatures")) {
            CardCollection list = player.getOpponents().getCreaturesInPlay();
            if (list.isEmpty()) {
                list = CardLists.filterControlledBy(getGame().getCardsInGame(), player.getOpponents());
            }
            if (!list.isEmpty()) {
                choice = ComputerUtilCard.getMostProminentColor(list);
            }
        }
        return choice;
    }

    @Override
    public boolean payManaCost(ManaCost toPay, CostPartMana costPartMana, SpellAbility sa, String prompt /* ai needs hints as well */, ManaConversionMatrix matrix, boolean effect) {
        return ComputerUtilMana.payManaCost(new Cost(toPay, effect), player, sa, effect);
    }

    @Override
    public boolean payCombatCost(Card c, Cost cost, SpellAbility sa, String prompt) {
        if (ComputerUtil.playNoStack(c.getController(), sa, getGame(), true)) {
            return true;
        }
        return false;
    }

    @Override
    public CardCollectionView chooseCardsForCost(CardCollectionView optionList, SpellAbility sa, CostPartWithList cpl, int amount, boolean isOptional, String prompt) {
        assert(false);
        //Untested placeholder. The AI does not currently pay like this.
        return cpl.accept(new AiCostDecision(player, sa, true)).cards;
    }

    @Override
    public boolean applyManaToCost(ManaCostBeingPaid toPay, SpellAbility ability, String prompt, ManaConversionMatrix matrix, boolean effect) {
        assert(false);
        //Untested placeholder. The AI does not currently pay like this.
        return ComputerUtilMana.payManaCost(toPay, ability, player, effect);
    }

    @Override
    public CostDecisionMakerBase getCostDecisionMaker(Player player, SpellAbility ability, boolean effect, String prompt) {
        return new AiCostDecision(player, ability, effect);
    }

    @Override
    public boolean payCostToPreventEffect(Cost cost, SpellAbility sa, boolean alreadyPaid, FCollectionView<Player> allPayers) {
        if (SpellApiToAi.Converter.get(sa).willPayUnlessCost(player, sa, cost, alreadyPaid, allPayers)) {
            if (!ComputerUtilCost.canPayCost(cost, sa, player, true)) {
                return false;
            }

            final CostPayment pay = new CostPayment(cost, sa);
            return pay.payComputerCosts(new AiCostDecision(player, sa, true));
        }
        return false;
    }

    public boolean payCostDuringRoll(final Cost cost, final SpellAbility sa) {
        // TODO logic for AI to pay rerolls and modification costs
        return false;
    }

    @Override
    public List<SpellAbility> orderSimultaneousSa(List<SpellAbility> activePlayerSAs) {
        return getAi().orderPlaySa(activePlayerSAs);
    }

    @Override
    public void orderAndPlaySimultaneousSa(List<SpellAbility> activePlayerSAs) {
        final AiController brains = getAi();
        final int previousValakutTriggers = brains.getSimultaneousValakutDamageTriggers();
        int valakutTriggers = 0;
        for (final SpellAbility pending : activePlayerSAs) {
            final Card host = pending.getHostCard();
            if (pending.isTrigger() && pending.getApi() == forge.game.ability.ApiType.DealDamage
                    && host != null && "Valakut, the Molten Pinnacle".equals(host.getName())) {
                valakutTriggers++;
            }
        }
        if (valakutTriggers > 0) {
            brains.setSimultaneousValakutDamageTriggers(valakutTriggers);
        }
        try {
        for (final SpellAbility sa : orderSimultaneousSa(activePlayerSAs)) {
            if (playedByTeammate(sa)) {
                continue;
            }
            if (sa.isTrigger() && !sa.isCopied()) {
                if (prepareSingleSa(sa.getHostCard(), sa, true)) {
                    ComputerUtil.playStack(sa, player, getGame());
                }
            } else {
                if (sa.isCopied()) {
                    if (sa.isSpell()) {
                        if (!sa.getHostCard().isInZone(ZoneType.Stack)) {
                            sa.setHostCard(getGame().getAction().moveToStack(sa.getHostCard(), sa));
                        } else {
                            getGame().getStackZone().add(sa.getHostCard());
                        }
                    }

                    if (sa.isMayChooseNewTargets() && !sa.getAllTargetChoices().isEmpty()) {
                        chooseNewTargetsForCopy(sa);
                        // FIXME: the new implementation (below) requires implementing setupNewTargets in the AI controller, among other possible changes, otherwise breaks AI
                        // sa.setupNewTargets(player);
                    }
                }
                // need finally add the new spell to the stack
                getGame().getStack().add(sa);
            }
        }
        } finally {
            brains.setSimultaneousValakutDamageTriggers(previousValakutTriggers);
        }
    }

    void chooseNewTargetsForCopy(final SpellAbility copy) {
        if (StackLoops.naruCopy(player, copy)) {
            return; // Naru Meha with Ghostly Flicker: the copy goes for Naru Meha and the land of the loop, or ends it
        }
        List<TargetChoices> oldTargets = new ArrayList<>();
        boolean targetingPlayer = false;
        for (SpellAbility s = copy; s != null; s = s.getSubAbility()) {
            oldTargets.add(s.getTargets());
            targetingPlayer |= s.hasParam("TargetingPlayer");
        }

        boolean chosen;
        if (targetingPlayer) {
            // another player picks the targets, so leave that to setupTargets
            chosen = copy.setupTargets();
        } else {
            for (SpellAbility s = copy; s != null; s = s.getSubAbility()) {
                s.clearTargets();
            }
            // choosing new targets is optional for a copy of our own spell
            Card original = copy.getHostCard().getCopiedPermanent();
            boolean ownSpell = (original != null ? original : copy.getHostCard()).getController().equals(player);
            chosen = brains.doTrigger(copy, !ownSpell);
            for (SpellAbility s = copy; chosen && s != null; s = s.getSubAbility()) {
                chosen = !s.usesTargeting() || s.isTargetNumberValid();
            }
        }

        if (!chosen) {
            // if AI can't choose targets need to keep old one even if illegal
            int i = 0;
            for (SpellAbility s = copy; s != null; s = s.getSubAbility()) {
                s.setTargets(oldTargets.get(i++));
            }
        }
        if (!targetingPlayer) {
            // a copy that would do what the original or another copy already does goes for another target
            CopyTargets.awayFromTheOthers(player, copy);
        }
    }

    private boolean prepareSingleSa(final Card host, SpellAbility sa, boolean isMandatory) {
        if (sa.getApi() == ApiType.Charm) {
            if (!CharmEffect.makeChoices(sa)) {
                return false;
            }
            final Card untapGoal = FlickerLoopPlan.untapGoal(player, host);
            if (untapGoal != null) {
                // the flicker and copy loops: the chosen Untap mode is aimed at the big mana source or the copy engine right here
                final Card lotus = untapGoal;
                for (SpellAbility sub = sa.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
                    if (sub.getApi() == ApiType.Untap && sub.usesTargeting()) {
                        sub.resetTargets();
                        if (sub.canTarget(lotus)) {
                            sub.getTargets().add(lotus);
                        }
                    }
                }
            }
            if (!sa.hasParam("Random")) {
                return true;
            }
            sa = sa.getSubAbility();
        }
        if (sa.hasParam("TargetingPlayer")) {
            Player targetingPlayer = AbilityUtils.getDefinedPlayers(host, sa.getParam("TargetingPlayer"), sa).get(0);
            sa.setTargetingPlayer(targetingPlayer);
            sa.clearTargets();
            return targetingPlayer.getController().chooseTargetsFor(sa);
        }
        return brains.doTrigger(sa, isMandatory);
    }

    @Override
    public boolean playTrigger(Card host, WrappedAbility wrapperAbility, boolean isMandatory) {
        if (prepareSingleSa(host, wrapperAbility, isMandatory)) {
            return ComputerUtil.playNoStack(wrapperAbility.getActivatingPlayer(), wrapperAbility, getGame(), true);
        }
        return false;
    }

    @Override
    public boolean playSaFromPlayEffect(SpellAbility tgtSA) {
        boolean optional = !tgtSA.getPayCosts().isMandatory();
        boolean noManaCost = tgtSA.hasParam("WithoutManaCost");
        if (tgtSA instanceof Spell spell) { // Isn't it ALWAYS a spell?

            // PlayEffect marks the spell with the madness alternative cost; the madness keyword itself sits on the
            // trigger's ability, never on the card's own spell, so isKeyword(MADNESS) is always false here
            if (tgtSA.isMadness() && !tgtSA.usesTargeting()
                    && ComputerUtilCost.canPayCost(tgtSA, player, false)) {
                return ComputerUtil.playStack(tgtSA, player, getGame()); // otherwise the card is just lost
            }
            // Beseech the Mirror -> Gaea's Will / Yawgmoth's Will: the generic check declines the engine, but
            // PlayAi.chooseSingleCard already picked it on purpose, and a free cast beats it going to the hand
            final CardState realState = tgtSA.getHostCard().getState(CardStateName.Original);
            if (noManaCost && ("YawgmothsWill".equals(tgtSA.getParamOrDefault("AILogic", ""))
                || realState != null && realState.hasKeyword(Keyword.BARGAIN))) {
                return ComputerUtil.playStack(tgtSA, player, getGame());
            }
            // TODO if mandatory AI is only forced to use mana when it's already in the pool
            // Suspend is optional in the rules, but declining after the last TIME counter leaves the card exiled.
            final Card host = tgtSA.getHostCard();
            final boolean lastSuspendCast = tgtSA.isCastFromPlayEffect() && host != null
                    && host.isInZone(ZoneType.Exile) && host.hasKeyword(Keyword.SUSPEND)
                    && host.getCounters(CounterEnumType.TIME) == 0;
            if (brains.canPlayFromEffectAI(spell, !optional || lastSuspendCast, noManaCost) == AiPlayDecision.WillPlay || !optional) {
                return ComputerUtil.playStack(tgtSA, player, getGame());
            }
            return false; // didn't play spell
        }
        return true;
    }

    @Override
    public boolean chooseTargetsFor(SpellAbility currentAbility) {
        return brains.doTrigger(currentAbility, true);
    }

    @Override
    public TargetChoices chooseNewTargetsFor(SpellAbility ability, Predicate<GameObject> filter, boolean optional) {
        // AI currently can't do this. But when it can it will need to be based on Ability API
        return null;
    }

    @Override
    public boolean chooseCardsPile(SpellAbility sa, CardCollectionView pile1, CardCollectionView pile2, String faceUp) {
        if (faceUp.equals("True")) {
            // AI will choose the first pile if it is larger or the same
            // TODO Improve this to be slightly more random to not be so predictable
            return pile1.size() >= pile2.size();
        } else if (faceUp.equals("One")) {
            // Probably want to see if the face up pile has anything "worth it", then potentially take face down pile
            return pile1.size() >= pile2.size();
        } else {
            boolean allCreatures = IterableUtil.all(Iterables.concat(pile1, pile2), CardPredicates.CREATURES);
            int cmc1 = allCreatures ? ComputerUtilCard.evaluateCreatureList(pile1) : ComputerUtilCard.evaluatePermanentList(pile1);
            int cmc2 = allCreatures ? ComputerUtilCard.evaluateCreatureList(pile2) : ComputerUtilCard.evaluatePermanentList(pile2);

            // for now, this assumes that the outcome will be bad
            // TODO: This should really have a ChooseLogic param to
            // figure this out
            return "Worst".equals(sa.getParam("AILogic")) ^ (cmc1 >= cmc2);
        }
    }

    @Override
    public void revealAnte(String message, Multimap<Player, PaperCard> removedAnteCards) {
        // Ai won't understand that anyway
    }

    @Override
    public void revealAISkipCards(String message, Map<Player, Map<DeckSection, List<? extends PaperCard>>> deckCards) {
        // Ai won't understand that anyway
    }

    @Override
    public void revealUnsupported(Map<Player, List<PaperCard>> unsupported) {
        // Ai won't understand that anyway
    }

    @Override
    public Map<DeckSection, List<? extends PaperCard>> complainCardsCantPlayWell(Deck myDeck) {
        // TODO check if profile detection set to Auto
        setupAutoProfile(myDeck);
        return keepComboPieces(myDeck, brains.complainCardsCantPlayWell(myDeck));
    }

    /** Flat Monte Carlo can try a card the heuristics cannot play, so the pieces of the deck's combos stay in the deck. */
    private Map<DeckSection, List<? extends PaperCard>> keepComboPieces(final Deck deck, final Map<DeckSection, List<? extends PaperCard>> complaints) {
        if (complaints == null || complaints.isEmpty() || !brains.flatMonteCarloActive()) {
            return complaints;
        }
        final Set<String> pieces;
        try {
            final List<Card> cards = new ArrayList<>();
            for (final DeckSection section : new DeckSection[] { DeckSection.Main, DeckSection.Commander }) {
                if (deck.has(section)) {
                    for (final PaperCard pc : deck.get(section).toFlatList()) {
                        cards.add(Card.fromPaperCard(pc, player));
                    }
                }
            }
            pieces = ComboPlan.scan(cards).pieceNames();
        } catch (final RuntimeException e) {
            return complaints;
        }
        if (pieces.isEmpty()) {
            return complaints;
        }
        final Map<DeckSection, List<? extends PaperCard>> kept = new LinkedHashMap<>(); // never edit the deck's own map
        for (final Map.Entry<DeckSection, List<? extends PaperCard>> e : complaints.entrySet()) {
            final List<PaperCard> rest = new ArrayList<>();
            for (final PaperCard pc : e.getValue()) {
                if (!pieces.contains(pc.getName())) {
                    rest.add(pc);
                }
            }
            if (!rest.isEmpty()) {
                kept.put(e.getKey(), rest);
            }
        }
        return kept;
    }

    @Override
    public CardCollectionView cheatShuffle(CardCollectionView list) {
        return brains.cheatShuffle(list);
    }

    @Override
    public List<PaperCard> chooseCardsYouWonToAddToDeck(List<PaperCard> losses) {
        // TODO AI takes all by default
        return losses;
    }

    @Override
    public Map<Card, ManaCostShard> chooseCardsForConvokeOrImprovise(SpellAbility sa, ManaCost manaCost, CardCollectionView untappedCards, boolean artifacts, boolean creatures, Integer maxReduction) {
        final Player ai = sa.getActivatingPlayer();
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        // Filter out mana sources that will interfere with payManaCost()
        CardCollection untapped = CardLists.filter(untappedCards, c -> c.getManaAbilities().isEmpty());

        // before the AI attacks, any of its creatures may still be needed for combat, so they pay last
        final CardCollection kept = new CardCollection();
        if (ph.isPlayerTurn(ai) && ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            kept.addAll(CardLists.filter(untapped, CardPredicates.CREATURES));
            untapped.removeAll(kept);
        } else if (ph.isPlayerTurn(ai) || ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            // Do not convoke potential blockers until after opponent's attack
            final CardCollectionView blockers = ComputerUtil.protectRecursion(sa, () -> ComputerUtilCard.getLikelyBlockers(ai, null), CardCollection.EMPTY);
            untapped.removeAll(blockers);
            // Add threatened creatures
            if (!ai.getGame().getStack().isEmpty() && !blockers.isEmpty()) {
                final List<GameObject> objects = ComputerUtil.predictThreatenedObjects(ai, null);
                for (Card c : blockers) {
                    if (objects.contains(c) && (creatures || c.isArtifact())) {
                        untapped.add(c);
                    }
                    if (maxReduction != null && untapped.size() >= maxReduction) {
                        break;
                    }
                }
            }
        }
        final Map<Card, ManaCostShard> chosen = ComputerUtilMana.getConvokeOrImproviseFromList(manaCost, untapped, artifacts, creatures);
        // Improvise and waterbend don't record the cards they tap. Their existing selection
        // logic is intentionally left unchanged here.
        if (!creatures || artifacts) {
            return chosen;
        }
        final boolean hasTapTypeManaSource = !chosen.isEmpty() && hasTapTypeManaAbility(ai);
        if (!hasTapTypeManaSource && (kept.isEmpty() || sa.costHasManaX())) {
            return chosen;
        }

        ManaCostBeingPaid rest = new ManaCostBeingPaid(manaCost);
        for (final ManaCostShard shard : chosen.values()) {
            rest.decreaseShard(shard, 1);
        }

        // CostAdjustment records the selected convoke creatures only after this callback returns.
        // Include them temporarily when estimating the remaining mana so a tap-type mana ability
        // cannot count the same Elves again (for example, Heritage Druid's tap-three-Elves cost).
        if (canPayWithConvokeSelection(sa, rest, ai, chosen.keySet())) {
            return chosen;
        }

        // If the remaining cost cannot be paid with the chosen creatures tapped, try releasing
        // them from convoke. A creature may be more valuable as part of a mana ability's tap cost
        // than as a one-mana convoke payment.
        final Map<Card, ManaCostShard> originalChoice = new HashMap<>(chosen);
        final List<Card> releaseCandidates = new ArrayList<>(chosen.keySet());
        releaseCandidates.sort(Comparator.comparing((Card c) -> CombatUtil.canAttack(c))
                .thenComparing(ComputerUtilCard.getCachedCreatureComparator()));
        for (final Card c : releaseCandidates) {
            final ManaCostShard shard = chosen.remove(c);
            if (shard == null) {
                continue;
            }
            rest.increaseShard(shard, 1);
            if (canPayWithConvokeSelection(sa, rest, ai, chosen.keySet())) {
                return chosen;
            }
        }

        // No convoke subset made the remaining cost payable. Keep the original choice and retain
        // the existing combat-preservation behavior below.
        chosen.clear();
        chosen.putAll(originalChoice);
        rest = new ManaCostBeingPaid(manaCost);
        for (final ManaCostShard shard : chosen.values()) {
            rest.decreaseShard(shard, 1);
        }

        // an X spell would size X to include the creatures kept for combat
        if (sa.costHasManaX()) {
            return chosen;
        }
        if (kept.isEmpty()) {
            return chosen;
        }
        // creatures kept for combat pay only what mana can't, those that can't attack first, then the weakest
        kept.sort(Comparator.comparing((Card c) -> CombatUtil.canAttack(c)).thenComparing(ComputerUtilCard.getCachedCreatureComparator()));
        for (final Card c : kept) {
            final Map<Card, ManaCostShard> additional = ComputerUtilMana.getConvokeOrImproviseFromList(
                    rest.toManaCost(), Lists.newArrayList(c), artifacts, creatures);
            for (final Map.Entry<Card, ManaCostShard> entry : additional.entrySet()) {
                chosen.put(entry.getKey(), entry.getValue());
                rest.decreaseShard(entry.getValue(), 1);
            }
            if (canPayWithConvokeSelection(sa, rest, ai, chosen.keySet())) {
                break;
            }
        }
        return chosen;
    }

    private static boolean hasTapTypeManaAbility(final Player ai) {
        for (final ZoneType zone : Arrays.asList(ZoneType.Battlefield, ZoneType.Command)) {
            for (final Card source : ai.getCardsIn(zone)) {
                for (final SpellAbility mana : source.getManaAbilities()) {
                    final Cost cost = mana.getPayCosts();
                    if (cost != null && cost.hasSpecificCostType(CostTapType.class)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean canPayWithConvokeSelection(final SpellAbility sa, final ManaCostBeingPaid remainingCost,
            final Player ai, final Collection<Card> convoked) {
        if (remainingCost.isPaid()) {
            return true;
        }

        final CardCollection previous = new CardCollection(sa.getTappedForConvoke());
        sa.clearTappedForConvoke();
        sa.getTappedForConvoke().addAll(convoked);
        try {
            return ComputerUtilMana.canPayManaCost(remainingCost, sa, ai, false);
        } finally {
            sa.clearTappedForConvoke();
            sa.getTappedForConvoke().addAll(previous);
        }
    }

    @Override
    public String chooseCardName(SpellAbility sa, List<ICardFace> faces, String message) {
        return SpellApiToAi.Converter.get(sa).chooseCardName(player, sa, faces);
    }

    @Override
    public String chooseCardName(SpellAbility sa, Predicate<ICardFace> cpp, String valid, String message) {
        final Predicate<String> allowed = name -> {
            final ICardFace face = StaticData.instance().getCommonCards().getFaceByName(name);
            return face != null && cpp.test(face);
        };
        // only one half of a split card can be named
        final UnaryOperator<String> allowedHalf = name -> Arrays.stream(name.split(" // ")).filter(allowed).findFirst().orElse("");
        if (sa.hasParam("AILogic")) {
            CardCollectionView aiLibrary = player.getCardsIn(ZoneType.Library);
            CardCollectionView oppLibrary = player.getStrongestOpponent().getCardsIn(ZoneType.Library);
            final Card source = sa.getHostCard();
            final String logic = sa.getParam("AILogic");

            // Filter for valid options only
            if (!valid.isEmpty()) {
                aiLibrary = CardLists.getValidCards(aiLibrary, valid, source.getController(), source, sa);
                oppLibrary = CardLists.getValidCards(oppLibrary, valid, source.getController(), source, sa);
            }

            if (source != null && source.getState(CardStateName.Original).hasKeyword(Keyword.HIDDEN_AGENDA)) {
                // If any Conspiracies are present, try not to choose the same name twice
                // (otherwise the AI will spam the same name)
                for (Card consp : player.getCardsIn(ZoneType.Command)) {
                    if (consp.getState(CardStateName.Original).hasKeyword(Keyword.HIDDEN_AGENDA)) {
                        String chosenName = consp.getNamedCard();
                        if (!chosenName.isEmpty()) {
                            aiLibrary = CardLists.filter(aiLibrary, CardPredicates.nameNotEquals(chosenName));
                        }
                    }
                }
            }

            String name = "";
            if (logic.equals("MostProminentInComputerDeck")) {
                name = ComputerUtilCard.getMostProminentCardName(aiLibrary);
            } else if (logic.equals("MostProminentInHumanDeck")) {
                name = ComputerUtilCard.getMostProminentCardName(oppLibrary);
            } else if (logic.equals("MostProminentCreatureInComputerDeck")) {
                CardCollectionView cards = CardLists.getValidCards(aiLibrary, "Creature", player, sa.getHostCard(), sa);
                name = ComputerUtilCard.getMostProminentCardName(cards);
            } else if (logic.equals("BestCreatureInComputerDeck")) {
                Card bestCreature = ComputerUtilCard.getBestCreatureAI(aiLibrary);
                name = bestCreature != null ? bestCreature.getName() : "";
            } else if (logic.equals("RandomInComputerDeck")) {
                name = aiLibrary.isEmpty() ? "" : Aggregates.random(aiLibrary).getName();
            } else if (logic.equals("MostProminentSpellInComputerDeck")) {
                CardCollectionView cards = CardLists.getValidCards(aiLibrary, "Card.Instant,Card.Sorcery", player, sa.getHostCard(), sa);
                name = ComputerUtilCard.getMostProminentCardName(cards);
            } else if (logic.equals("MakeCard")) {
                name = chooseCardName(sa, StaticData.instance().getCommonCards()
                        .streamAllFaces().filter(cpp).sorted().collect(Collectors.toList()),message);
            } else if (logic.equals("CursedScroll")) {
                name = SpecialCardAi.CursedScroll.chooseCard(player, sa);
            } else if (logic.equals("PithingNeedle") || logic.equals("PhyrexianRevoker") || logic.equals("SorcerousSpyglass")) {
                name = SpecialCardAi.PithingNeedle.chooseCard(player, sa);
            } else if (NamedDiscard.isNamingLogic(logic)) {
                name = NamedDiscard.chooseName(player, sa, valid);
            }

            if (!StringUtils.isBlank(name)) {
                return name;
            }
        } else {
            final String outside = ConsultationWin.nameOutsideLibrary(player, sa);
            if (outside != null) {
                return outside; // Demonic Consultation with Thassa's Oracle: a card that is not in the library
            }
            CardCollectionView list = CardLists.filterControlledBy(getGame().getCardsInGame(), player.getOpponents());
            list = CardLists.filter(list, c -> !allowedHalf.apply(c.getName()).isEmpty());
            final CardCollectionView nonLands = CardLists.filter(list, CardPredicates.NON_LANDS);
            if (!nonLands.isEmpty()) {
                list = nonLands;
            }
            if (!list.isEmpty()) {
                // Meddling Mage: not the name another copy already holds, and a key card of the opponent's deck first (#12801)
                final Set<String> taken = SpecialCardAi.namesTakenByOtherCopies(player, sa);
                CardCollectionView pool = CardLists.filter(list, c -> !taken.contains(allowedHalf.apply(c.getName())));
                if (pool.isEmpty()) {
                    pool = list;
                }
                // the opponent lists its key cards in the order it wants them answered: the first one that is still to come
                // (not taken by another copy, not already on the battlefield) is the name, and only then the next one
                for (final Player opp : player.getOpponents()) {
                    if (opp.getRegisteredPlayer() == null || opp.getRegisteredPlayer().getDeck() == null) {
                        continue;
                    }
                    final CardCollectionView inPlay = opp.getCardsIn(ZoneType.Battlefield);
                    for (final String key : opp.getRegisteredPlayer().getDeck().getKeyCards()) {
                        if (taken.contains(allowedHalf.apply(key)) || CardLists.count(inPlay, c -> c.getName().equals(key)) > 0) {
                            continue;
                        }
                        if (CardLists.count(pool, c -> c.getName().equals(key)) > 0) {
                            return allowedHalf.apply(key);
                        }
                    }
                }
                // none of them is left to name: the best of the key cards in the pool (even one already in play), then the best card
                final CardCollection keyCards = new CardCollection();
                for (final Player opp : player.getOpponents()) {
                    if (opp.getRegisteredPlayer() != null && opp.getRegisteredPlayer().getDeck() != null) {
                        final List<String> keys = opp.getRegisteredPlayer().getDeck().getKeyCards();
                        keyCards.addAll(CardLists.filter(pool, c -> keys.contains(c.getName())));
                    }
                }
                return allowedHalf.apply(ComputerUtilCard.getBestAI(keyCards.isEmpty() ? pool : keyCards).getName());
            }
        }
        if (allowed.test("Morphling")) {
            return "Morphling";
        }
        StaticData.instance().ensureAllCardsLoaded();
        return StaticData.instance().getCommonCards().streamAllFaces()
                .filter(cpp).collect(StreamUtil.random()).map(ICardFace::getName).orElse("");
    }

    @Override
    public Card chooseSingleCardForZoneChange(ZoneType destination,
            List<ZoneType> origin, SpellAbility sa, CardCollection fetchList, DelayedReveal delayedReveal,
            String selectPrompt, boolean isOptional, Player decider) {
        if (delayedReveal != null) {
            reveal(delayedReveal);
        }
        return brains.chooseCardToHiddenOriginChangeZone(destination, origin, sa, fetchList, player, decider);
    }

    @Override
    public List<Card> chooseCardsForZoneChange(
	    ZoneType destination, List<ZoneType> origin, SpellAbility sa, CardCollection fetchList, int min, int max,
            DelayedReveal delayedReveal, String selectPrompt, Player decider) {
        // this isn't used
        return null;
    }

    @Override
    public void resetAtEndOfTurn() {
        // TODO - if card memory is ever used to remember something for longer than a turn, make sure it's not reset here.
        getAi().getCardMemory().clearAllRemembered();
    }

    @Override
    public void autoPassCancel() {
        // Do nothing
    }

    @Override
    public void awaitNextInput() {
        // Do nothing
    }
    @Override
    public void cancelAwaitNextInput() {
        // Do nothing
    }

    @Override
    public ICardFace chooseSingleCardFace(SpellAbility sa, List<ICardFace> faces, String message) {
        return SpellApiToAi.Converter.get(sa).chooseCardFace(player, sa, faces);
    }

    @Override
    public ICardFace chooseSingleCardFace(SpellAbility sa, String message, Predicate<ICardFace> cpp, String name) {
        throw new UnsupportedOperationException("Should not be called for AI"); // or implement it if you know how
    }

    @Override
    public CardState chooseSingleCardState(SpellAbility sa, List<CardState> states, String message, Map<String, Object> params) {
        return SpellApiToAi.Converter.get(sa).chooseCardState(player, sa, states, params);
    }

    @Override
    public List<Card> chooseCardsForSplice(SpellAbility sa, List<Card> cards) {
        // sort from best to worst
        CardLists.sortByCmcDesc(cards);

        List<Card> result = Lists.newArrayList();

        SpellAbility oldSA = sa;
        // TODO maybe add some more Logic into it
        for (final Card c : cards) {
            final SpellAbility first = c.getFirstSpellAbility();
            if (first != null && "ManaRitual".equals(first.getParam("AILogic"))) {
                continue; // a ritual spliced onto a ritual earns one mana for {1}{R} more, and the second red was not there
            }
            SpellAbility newSA = oldSA.copy();
            AbilityUtils.addSpliceEffect(newSA, c);
            // check if AI still wants or can play the card with spliced effect
            // the splice cost is paid with the spell's: without this check the AI spliced a second Desperate Ritual onto the
            // first with one red source and was left unable to pay, and the spell was lost
            newSA.setActivatingPlayer(player);
            if (ComputerUtilCost.canPayCost(newSA, player, false)
                    && AiPlayDecision.WillPlay == getAi().canPlayFromEffectAI((Spell) newSA, false, false)) {
                oldSA = newSA;
                result.add(c);
            }
        }
        return result;
    }

    @Override
    public List<OptionalCostValue> chooseOptionalCosts(SpellAbility chosen, List<OptionalCostValue> optionalCostValues) {
        return SpellApiToAi.Converter.get(chosen).chooseOptionalCosts(player, chosen, optionalCostValues);
    }

    @Override
    public int chooseNumberForKeywordCost(SpellAbility sa, Cost cost, KeywordInterface keyword, String prompt, int max) {
        if (sa.hasOptionalKeywordAmount(keyword)) {
            final int selectedAmount = sa.getOptionalKeywordAmount(keyword);
            if (keyword.getKeyword() != Keyword.MULTIKICKER || selectedAmount > 0) {
                return Math.min(selectedAmount, max);
            }
            // A zero multikicker amount can be left on the selected ability by an earlier
            // feasibility check. Re-evaluate it now, while the real cast cost is being assembled,
            // so a zero-mana permanent such as Everflowing Chalice is not cast without a charge.
            max = Math.min(max, 10); // keep the same bound used by PermanentAi's multikicker probe
        }
        // TODO: improve the logic depending on the keyword and the playability of the cost-modified SA (enough targets present etc.)
        if (keyword.getKeyword() == Keyword.CASUALTY
                && "true".equalsIgnoreCase(sa.getHostCard().getSVar("AINoCasualtyPayment"))) {
            // TODO: Grisly Sigil - currently will be misplayed if Casualty is paid (the cost is always paid, targeting is wrong).
            return 0;
        }

        if (keyword.getKeyword() == Keyword.REPLICATE) {
            // a copy is worth its mana only with a target of its own when a second go at one target does nothing
            max = Math.min(max, replicateCopiesWorthPaying(sa));
        }

        int chosenAmount = 0;

        Cost costSoFar = sa.getPayCosts().copy();

        for (int i = 0; i < max; i++) {
            costSoFar.add(cost);
            SpellAbility fullCostSa = sa.copyWithDefinedCost(costSoFar);
            if (ComputerUtilCost.canPayCost(fullCostSa, player, sa.isTrigger())) {
                chosenAmount++;
            } else {
                break;
            }
        }

        return chosenAmount;
    }

    private int replicateTargetCount(final SpellAbility sa) {
        if (sa.getApi() == ApiType.Counter) {
            int n = 0;
            for (final SpellAbilityStackInstance si : player.getGame().getStack()) {
                final SpellAbility onStack = si.getSpellAbility();
                if (onStack.getActivatingPlayer() != null && onStack.getActivatingPlayer().isOpponentOf(player)
                        && sa.canTargetSpellAbility(onStack)) {
                    n++;
                }
            }
            return n;
        }
        return sa.getTargetRestrictions().getAllCandidates(sa, false).size();
    }
    /**
     * How many times replicate is worth paying: a counterspell, a tap, a bounce or a removal spell does nothing the
     * second time on the same target (Consign to Memory, Gigadrowse, Vacuumelt), so the copies are limited to the
     * other targets there are (one spell and each copy aimed at its own). Burn, pumps and the like stack, and an
     * untargeted spell does its work for each copy: those are paid for as far as the mana goes.
     */
    private int replicateCopiesWorthPaying(final SpellAbility sa) {
        if (!sa.usesTargeting() || sa.getTargetRestrictions() == null) {
            return Integer.MAX_VALUE;
        }
        if (!CopyTargets.repeatsDoNothing(sa)) {
            return Integer.MAX_VALUE;
        }
        sa.setActivatingPlayer(player);
        final int perCopy = Math.max(1, sa.getTargetRestrictions().getMaxTargets(sa.getHostCard(), sa));
        final int candidates = replicateTargetCount(sa);
        return Math.max(0, candidates / perCopy - 1);
    }

    @Override
    public int chooseNumberForCostReduction(final SpellAbility sa, final int min, final int max) {
        return max;
    }

    @Override
    public List<CostPart> orderCosts(List<CostPart> costs) {
        return costs;
    }

    @Override
    public CardCollection chooseCardsForEffectMultiple(Map<String, CardCollection> validMap, SpellAbility sa, String title, boolean isOptional) {
        CardCollection choices = new CardCollection();

        for (String mapKey: validMap.keySet()) {
            CardCollection cc = validMap.get(mapKey);
            cc.removeAll(choices);
            Card chosen = ComputerUtilCard.getBestAI(cc);
            if (chosen != null) {
                choices.add(chosen);
            }
        }

        return choices;
    }
}
