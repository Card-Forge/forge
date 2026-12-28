package forge.ai.ability;

import com.google.common.collect.Iterables;
import forge.ai.*;
import forge.ai.simulation.DeckPlan;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPlayOption;
import forge.game.cost.CostSacrifice;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerPredicates;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.TextUtil;

import java.util.Map;

public class DigAi extends SpellAbilityAi {
    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellAiLogic#canPlayAI(forge.game.player.Player, java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected AiAbilityDecision checkApiLogic(Player ai, SpellAbility sa) {
        final Game game = ai.getGame();
        final Card host = sa.getHostCard();
        Player libraryOwner = ai;

        if (sa.usesTargeting()) {
            sa.resetTargets();
            final Player opp = AiAttackController.choosePreferredDefenderPlayer(ai);
            if (!sa.canTarget(opp)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            sa.getTargets().add(opp);
            libraryOwner = opp;
        }

        // return false if nothing to dig into
        if (libraryOwner.getCardsIn(ZoneType.Library).isEmpty()) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (isPayingToSeeKeptCard(ai, sa) || isExilingUnplayableCard(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // don't deck yourself
        if (sa.hasParam("DestinationZone2") && !"Library".equals(sa.getParam("DestinationZone2"))) {
            int numToDig = AbilityUtils.calculateAmount(host, sa.getParam("DigNum"), sa);
            if (libraryOwner == ai && ai.getCardsIn(ZoneType.Library).size() <= numToDig + 2) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        // Don't use draw abilities before main 2 if possible
        if (game.getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2) && !sa.hasParam("ActivationPhases")
                && !sa.hasParam("DestinationZone") && !ComputerUtil.castSpellInMain1(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        final String num = sa.getParam("DigNum");
        final boolean payXLogic = sa.hasParam("AILogic") && sa.getParam("AILogic").startsWith("PayX");
        if (("X".equals(num) && sa.getSVar(num).equals("Count$xPaid")) || payXLogic) {
            int manaToSave = 0;
            // Special logic that asks the AI to conserve a certain amount of mana when paying X
            if (sa.hasParam("AILogic") && sa.getParam("AILogic").startsWith("PayXButSaveMana")) {
                manaToSave = Integer.parseInt(TextUtil.split(sa.getParam("AILogic"), '.')[1]);
            }

            int numCards = ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger()) - manaToSave;
            if (numCards <= 0) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (playReusable(ai, sa)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        if ((!game.getPhaseHandler().isPlayerNextTurn(ai)
                || game.getPhaseHandler().getPhase().isBefore(PhaseType.END_OF_TURN))
            && !sa.hasParam("PlayerTurn") && !isSorcerySpeed(sa, ai)
            && (ai.getCardsIn(ZoneType.Hand).size() > 1 || game.getPhaseHandler().getPhase().isBefore(PhaseType.DRAW))
            && !ComputerUtil.activateForCost(sa, ai)) {
        	return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if ("MadSarkhanDigDmg".equals(sa.getParam("AILogic"))) {
            return SpecialCardAi.SarkhanTheMad.considerDig(ai, sa);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        // TODO: improve this check in ways that may be specific to a subability
        return canPlay(aiPlayer, sa);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        final SpellAbility root = sa.getRootAbility();
        PlayerCollection targetableOpps = ai.getOpponents().filter(PlayerPredicates.isTargetableBy(sa));
        Player opp = targetableOpps.min(PlayerPredicates.compareByLife());
        if (sa.usesTargeting()) {
            sa.resetTargets();
            if (mandatory && opp != null) {
                sa.getTargets().add(opp);
            } else if (mandatory && sa.canTarget(ai)) {
                sa.getTargets().add(ai);
            }
        }

        // Triggers that ask to pay {X} (e.g. Depala, Pilot Exemplar).
        if (sa.hasParam("AILogic") && sa.getParam("AILogic").startsWith("PayXButSaveMana")) {
            int manaToSave = Integer.parseInt(TextUtil.split(sa.getParam("AILogic"), '.')[1]);
            int numCards = ComputerUtilCost.setMaxXValue(sa, ai, true) - manaToSave;
            if (numCards <= 0) {
                if (mandatory) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
                return new AiAbilityDecision(100, AiPlayDecision.CantPlayAi);
            }
            root.setXManaCostPaid(numCards);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }
    
    /** An activated ability that reveals from the library and may put what it did not take into the graveyard. */
    private static boolean isRepeatableRevealOrBin(final SpellAbility sa) {
        return sa.isActivatedAbility() && sa.hasParam("DestZone2Optional") && "True".equalsIgnoreCase(sa.getParam("Reveal"))
                && "Graveyard".equals(sa.getParam("DestinationZone2"));
    }

    /** Whether the ability would only reveal the card the AI has already seen and kept on top. */
    public static boolean isPayingToSeeKeptCard(final Player ai, final SpellAbility sa) {
        return isRepeatableRevealOrBin(sa) && ai.isKnownTopCardStillOnTop();
    }

    /**
     * An activated ability that exiles from the AI's own library what may only be played this turn, and for its cost.
     * Ultimates do more than that (Chandra, Fire Artisan: 7 damage).
     */
    private static boolean isExileToPlayThisTurn(final SpellAbility sa) {
        if (!sa.isActivatedAbility() || sa.getApi() != ApiType.Dig || !"Exile".equals(sa.getParam("DestinationZone"))
                || sa.usesTargeting() || !"You".equals(sa.getParamOrDefault("Defined", "You")) || sa.hasParam("Ultimate")) {
            return false;
        }
        final SpellAbility effect = sa.findSubAbilityByType(ApiType.Effect);
        if (effect == null || effect.hasParam("Duration")) {
            return false;
        }
        final String mayPlay = effect.getSVar(effect.getParamOrDefault("StaticAbilities", ""));
        return mayPlay.contains("MayPlay$ True") && !mayPlay.contains("MayPlayWithoutManaCost$ True");
    }

    /** Whether something the AI controls triggers when it sacrifices the card (Mayhem Devil, Marionette Master). */
    private static boolean isSacrificeRewarded(final Player ai, final Card fodder) {
        return ai.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.getTriggers().anyMatch(t ->
                (t.getMode() == TriggerType.Sacrificed && t.matchesValidParam("ValidPlayer", ai)
                        || t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Origin")))
                && t.matchesValidParam("ValidCard", fodder)));
    }

    /** An instant or a card with flash. */
    private static boolean isInstantSpeed(final Card c) {
        return c.isInstant() || c.hasKeyword(Keyword.FLASH);
    }

    /** The mana value, with the tax on a commander. */
    private static int manaToCast(final Player ai, final Card c) {
        return c.getCMC() + 2 * ai.getCommanderCast(c);
    }

    /**
     * Whether the ability gives something up (Professional Face-Breaker: a Treasure) for cards that would mostly be lost
     * at the end of the turn. The land drop and the mana go first to a land in hand, the cards the AI may already play from
     * exile and the dearest spell it holds; what is left has to cover the cost and a third of a new card on average.
     */
    public static boolean isExilingUnplayableCard(final Player ai, final SpellAbility sa) {
        if (!isExileToPlayThisTurn(sa) || sa.getPayCosts().isReusuableResource() || ComputerUtil.activateForCost(sa, ai)) {
            return false;
        }
        int cost = sa.getPayCosts().getTotalMana().getCMC();
        final CostSacrifice sac = sa.getPayCosts().getCostPartByType(CostSacrifice.class);
        if (sac != null) {
            final CardCollection fodder = sac.payCostFromSource() ? new CardCollection(sa.getHostCard()) : CardLists.getValidCards(
                    ai.getCardsIn(ZoneType.Battlefield), sac.getType().split(";"), ai, sa.getHostCard(), sa);
            if (fodder.anyMatch(c -> isSacrificeRewarded(ai, c))) {
                return false;
            }
            cost += Math.min(sac.getAbilityAmount(sa), CardLists.count(fodder, c -> !c.getManaAbilities().isEmpty()));
        }

        final int available = ComputerUtilMana.getAvailableManaEstimate(ai);
        final CardCollection waiting = CardLists.filter(ai.getGame().getCardsIn(ZoneType.Exile),
                c -> c.mayPlay(ai).stream().anyMatch(CardPlayOption::grantsZonePermissions));
        waiting.addAll(CardLists.filter(ai.getCardsIn(ZoneType.Hand), Card::isLand));
        // instants are held for the opponents' turns
        final Card dearest = Aggregates.itemWithMax(CardLists.filter(ai.getCardsIn(ZoneType.Hand, ZoneType.Command),
                c -> !c.hasPlayableLandFace() && !isInstantSpeed(c) && manaToCast(ai, c) <= available), c -> manaToCast(ai, c));
        if (dearest != null) {
            waiting.add(dearest);
        }
        CardLists.sortByCmcDesc(waiting);
        int landDrops = ai.getMaxLandPlaysInfinite() ? Integer.MAX_VALUE : ai.getMaxLandPlays() - ai.getLandsPlayedThisTurn();
        int mana = available;
        for (final Card c : waiting) {
            if (landDrops > 0 && c.hasPlayableLandFace()) {
                landDrops--;
            } else if (manaToCast(ai, c) <= mana) {
                mana -= manaToCast(ai, c);
            }
        }

        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean ownTurn = ph.isPlayerTurn(ai) && ph.getPhase().isBefore(PhaseType.END_OF_TURN);
        final boolean landDropLeft = ownTurn && landDrops > 0;
        final int manaLeft = mana - cost;
        final CardCollectionView library = ai.getCardsIn(ZoneType.Library);
        final int playable = manaLeft < 0 ? 0 : CardLists.count(library, c -> landDropLeft && c.hasPlayableLandFace()
                || !c.isLand() && c.getCMC() <= manaLeft && (ownTurn || isInstantSpeed(c)));
        final int exiled = Math.max(1, AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("DigNum"), sa));
        return 3 * playable * exiled < library.size();
    }

    /**
     * A land when short of lands (none in hand, fewer than five in play); a spell that is castable soon, unless lands are
     * what is badly needed or it is a legend already in play.
     */
    private static boolean worthDrawing(final Player ai, final Card c) {
        final int lands = ai.getLandsInPlay().size();
        final boolean landInHand = ai.getCardsIn(ZoneType.Hand).anyMatch(Card::isLand);
        if (c.isLand()) {
            return !landInHand && lands < 5;
        }
        if (!landInHand && lands < 3) {
            return false;
        }
        return c.getCMC() <= lands + 1 && !legendIsAlreadyHere(ai, c, null);
    }

    /** A legendary card whose namesake the player already controls (other than {@code leaving}, which is about to go). */
    public static boolean legendIsAlreadyHere(final Player ai, final Card c, final Card leaving) {
        if (c == null || !c.getType().isLegendary()) {
            return false;
        }
        for (final Card p : ai.getCardsIn(ZoneType.Battlefield)) {
            if (p != leaving && p.getType().isLegendary() && p.getName().equals(c.getName())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Card chooseSingleCard(Player ai, SpellAbility sa, Iterable<Card> valid, boolean isOptional, Player relatedPlayer, Map<String, Object> params) {
        String logic = sa.getParamOrDefault("AILogic", "");

        if ("DigForCreature".equals(logic)) {
            Card bestChoice = ComputerUtilCard.getBestCreatureAI(valid);
            if (bestChoice == null) {
                // no creatures, but maybe there's a morphable card that can be played as a creature?
                CardCollection morphs = CardLists.getKeyword(valid, Keyword.MORPH);
                if (!morphs.isEmpty()) {
                    bestChoice = ComputerUtilCard.getBestAI(morphs);
                }
            }

            // still nothing, so return the worst card since it'll be unplayable from exile (e.g. Vivien, Champion of the Wilds)
            return bestChoice != null ? bestChoice : ComputerUtilCard.getWorstAI(valid);
        } else if ("EmulateScry".equals(logic)) {
            for (Card choice : valid) {
                if (ComputerUtil.scryWillMoveCardToBottomOfLibrary(ai, choice)) {
                    return choice;
                }
            }
            return null;
        }

        if ("Battlefield".equalsIgnoreCase(sa.getParamOrDefault("DestinationZone", "")) && relatedPlayer == ai
                && sa.getActivatingPlayer() == ai) {
            // a second copy of a legend it already controls only goes to the legend rule (Birthing Ritual, Phelia)
            final CardCollection fresh = new CardCollection();
            for (final Card c : valid) {
                if (!legendIsAlreadyHere(ai, c, null)) {
                    fresh.add(c);
                }
            }
            if (fresh.isEmpty()) {
                return isOptional ? null : ComputerUtilCard.getWorstAI(valid);
            }
            return ComputerUtilCard.getBestAI(fresh);
        }

        // For an ordinary self-dig that puts a card from the AI's library into its hand, prefer a missing
        // combo/commander/ramp piece when the deck plan has a concrete opinion. Keep special AILogic paths
        // (e.g. DigForCreature and EmulateScry) and other zones/players on their existing choices.
        if (logic.isEmpty()
                && sa.getActivatingPlayer() == ai
                && relatedPlayer == ai
                && "Library".equalsIgnoreCase(sa.getParamOrDefault("SourceZone", "Library"))
                && "Hand".equalsIgnoreCase(sa.getParamOrDefault("DestinationZone", "Hand"))
                && ai.getController() instanceof PlayerControllerAi) {
            final DeckPlan plan = ((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai);
            final Card planned = plan.tutorPick(ai, valid);
            if (planned != null) {
                return planned;
            }
        }

        if (sa.getActivatingPlayer().isOpponentOf(ai) && relatedPlayer.isOpponentOf(ai) && !"ChooseBestForOpponent".equals(logic)) {
            return ComputerUtilCard.getWorstPermanentAI(valid, false, true, false, false);
        }
        return ComputerUtilCard.getBestAI(valid);
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityAi#chooseSinglePlayer(forge.game.player.Player, forge.card.spellability.SpellAbility, java.util.List)
     */
    @Override
    public Player chooseSinglePlayer(Player ai, SpellAbility sa, Iterable<Player> options, Map<String, Object> params) {
        if (params != null && params.containsKey("Attacker")) {
            return (Player) ComputerUtilCombat.addAttackerToCombat(sa, (Card) params.get("Attacker"), options);
        }
        // an opponent choose a card from
        return Iterables.getFirst(options, null);
    }

    @Override
    protected GameEntity chooseSingleAttackableEntity(Player ai, SpellAbility sa, Iterable<GameEntity> options, Map<String, Object> params) {
        if (params != null && params.containsKey("Attacker")) {
            return ComputerUtilCombat.addAttackerToCombat(sa, (Card) params.get("Attacker"), options);
        }
        // should not be reached
        return super.chooseSingleAttackableEntity(ai, sa, options, params);
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityAi#confirmAction(forge.card.spellability.SpellAbility, forge.game.player.PlayerActionConfirmMode, java.lang.String)
     */
    @Override
    public boolean confirmAction(Player player, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        Card topc = player.getZone(ZoneType.Library).get(0);

        if (ComputerUtilAbility.getAbilitySourceName(sa).equals("Explorer's Scope")) {
            // for Explorer's Scope, always put a land on the battlefield tapped
            // (TODO: might not always be a good idea, e.g. when a land ETBing can have detrimental effects)
            return true;
        } else if ("AlwaysConfirm".equals(sa.getParam("AILogic"))) {
            return true;
        }

        // Nylea, Keen-Eyed: keep a card worth drawing and remember it, bin the rest
        if (isRepeatableRevealOrBin(sa)) {
            final boolean keep = player.getCardsIn(ZoneType.Library).size() <= 3 || worthDrawing(player, topc);
            if (keep) {
                player.setKnownTopCard(topc);
            }
            return !keep;
        }

        // looks like perfect code for Delver of Secrets, but what about other cards? 
        return topc.isInstant() || topc.isSorcery();
    }
}
