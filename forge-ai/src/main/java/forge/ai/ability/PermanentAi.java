package forge.ai.ability;

import forge.ai.*;
import forge.card.CardStateName;
import forge.card.CardType.Supertype;
import forge.card.mana.ManaCost;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.*;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.IterableUtil;
import forge.game.replacement.ReplacementType;
import forge.game.replacement.ReplacementEffect;
import forge.game.combat.CombatUtil;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

public class PermanentAi extends SpellAbilityAi {

    /**
     * The commander state-based action (CR 903.9a) asks with the commander's own spell whether to move it
     * from exile or a graveyard to the command zone.
     */
    @Override
    public boolean confirmAction(Player ai, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        if (mode == PlayerActionConfirmMode.ChangeZoneToAltDestination) {
            return !ChangeZoneAi.keepsCommanderOutOfCommandZone(ai, sa.getHostCard());
        }
        return super.confirmAction(ai, sa, mode, message, params);
    }

    /**
     * Checks if the AI will play a SpellAbility based on its phase restrictions
     */
    @Override
    protected boolean checkPhaseRestrictions(final Player ai, final SpellAbility sa, final PhaseHandler ph) {
        final Card card = sa.getHostCard();

        if (card.hasKeyword("MayFlashSac") && !ai.canCastSorcery()) {
            // AiPlayDecision.AnotherTime
            return false;
        }

        // Temporary evaluation copies can inspect spells held for Main 2.
        if (sa.isSpell() && ph.is(PhaseType.MAIN1, ai) && "True".equals(sa.getParam("AIIgnoreMain2Preference"))) {
            return true;
        }

        // Wait for Main2 if possible, but not with a warped permanent: it pays off through what is played after it
        return !ph.is(PhaseType.MAIN1) || !ph.isPlayerTurn(ai) || sa.hasParam("WithoutManaCost") || sa.isWarp() || ComputerUtil.castPermanentInMain1(ai, sa)
                || paysOffForSpellInHand(ai, sa);
    }

    /**
     * A permanent that pays off for a spell in hand that the mana also covers (Up the Beanstalk with a 5+ spell) is cast
     * first, not held for the second main phase: after the spell it only misses the card (#4278).
     */
    public static boolean paysOffForSpellInHand(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai);
        for (final Card inHand : ai.getCardsIn(ZoneType.Hand)) {
            if (inHand == host) {
                continue;
            }
            for (final SpellAbility other : inHand.getSpellAbilities()) {
                if (other.isSpell() && ComputerUtilAbility.paysOffFor(sa, other)
                        && host.getCMC() + inHand.getCMC() <= mana) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The rest of the logic not covered by the canPlayAI template is defined
     * here
     */
    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();

        if ("SleeperAgent".equals(sa.getParam("AILogic"))) {
            final AiAbilityDecision lend = ControlGainAi.lendToOpponent(ai, source);
            if (!lend.willingToPlay()) {
                return lend;
            }
        }

        if ("SleeperAgent".equals(source.getSVar("AICastLogic"))) {
            final AiAbilityDecision lend = ControlGainAi.lendToOpponent(ai, source);
            if (!lend.willingToPlay()) {
                return lend;
            }
        }

        // check on legendary
        if (!source.ignoreLegendRule() && ai.isCardInPlay(source.getName())) {
            // TODO check the risk we'd lose the effect with bad timing
            // TODO Technically we're not checking if same card in play is also legendary, but this is a good enough approximation
            if (!source.hasSVar("AILegendaryException")) {
                return new AiAbilityDecision(0, AiPlayDecision.WouldDestroyLegend);
            } else {
                String specialRule = source.getSVar("AILegendaryException");
                if ("TwoCopiesAllowed".equals(specialRule)) {
                    // One extra copy allowed on the battlefield, e.g. Brothers Yamazaki
                    if (CardLists.count(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals(source.getName())) > 1) {
                        return new AiAbilityDecision(0, AiPlayDecision.WouldDestroyLegend);
                    }
                } else if ("AlwaysAllowed".equals(specialRule)) {
                    // Nothing to do here, check for Legendary is disabled
                } else {
                    // Unknown hint, assume two copies not allowed
                    return new AiAbilityDecision(0, AiPlayDecision.WouldDestroyLegend);
                }
            }
        }

        if (source.getType().hasSupertype(Supertype.World)) {
            CardCollection list = CardLists.getType(ai.getCardsIn(ZoneType.Battlefield), "World");
            if (!list.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.WouldDestroyWorldEnchantment);
            }
        }

        ManaCost mana = sa.getPayCosts().getTotalMana();
        if (mana.countX() > 0) {
            final int xPay = ComputerUtilCost.setMaxXValue(sa, ai, false);
            if (source.hasConverge()) {
                int nColors = -1;
                for (int i = 0; i <= xPay; i++) {
                    sa.setXManaCostPaid(i);
                    int newColors = ComputerUtilMana.getConvergeCount(sa, ai);
                    if (newColors > nColors) {
                        nColors = newColors;
                    } else {
                        sa.setXManaCostPaid(i - 1);
                        break;
                    }
                }
            } else if (xPay <= 0) {
                return new AiAbilityDecision(0, AiPlayDecision.CantAffordX);
            } else if (diesAsItEnters(ai, source, xPay)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantAffordX);
            }
        } else if (mana.isZero()) {
            // if mana is zero, but card mana cost does have X, then something is wrong
            ManaCost cardCost = source.getManaCost();
            if (cardCost != null && cardCost.countX() > 0) {
                return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
            }
        }

        if ("SacToReduceCost".equals(sa.getParam("AILogic"))) {
            // reset X to better calculate
            sa.setXManaCostPaid(0);
            ManaCostBeingPaid paidCost = ComputerUtilMana.calculateManaCost(sa.getPayCosts(), sa, ai, true, 0, false);

            int generic = paidCost.getGenericManaAmount();
            // Set PayX here to maximum value.
            int xPay = ComputerUtilCost.setMaxXValue(sa, ai, false);
            // currently cards with SacToReduceCost reduce by 2 generic
            xPay = Math.min(xPay, generic / 2);
            sa.setXManaCostPaid(xPay);
        }

        if ("ChaliceOfTheVoid".equals(source.getSVar("AICurseEffect"))) {
            int maxX = sa.getXManaCostPaid(); // as set above
            CardCollection otherChalices = CardLists.filter(ai.getGame().getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals("Chalice of the Void"));
            outer: for (int i = 0; i <= maxX; i++) {
                for (Card chalice : otherChalices) {
                    if (chalice.getCounters(CounterEnumType.CHARGE) == i) {
                        continue outer; // already disabled, no point in adding another one
                    }
                }
                // assume the AI knows the deck lists of its opponents and if we see a card in a certain zone except for the library or hand,
                // it likely won't be cast unless it's bounced back (ideally, this should also somehow account for hidden information such as face down cards in exile)
                final int manaValue = i;
                CardCollection aiCards = CardLists.filter(ai.getAllCards(), card -> (card.isInZone(ZoneType.Library) || !card.isInZone(ZoneType.Hand))
                        && card.getState(CardStateName.Original).getManaCost() != null
                        && card.getState(CardStateName.Original).getManaCost().getCMC() == manaValue);
                CardCollection oppCards = CardLists.filter(ai.getStrongestOpponent().getAllCards(), card -> (card.isInZone(ZoneType.Library) || !card.isInZone(ZoneType.Hand))
                        && card.getState(CardStateName.Original).getManaCost() != null
                        && card.getState(CardStateName.Original).getManaCost().getCMC() == manaValue);
                if (manaValue == 0) {
                    aiCards = CardLists.filter(aiCards, CardPredicates.NON_LANDS);
                    oppCards = CardLists.filter(oppCards, CardPredicates.NON_LANDS);
                    // also filter out other Chalices in our own deck
                    aiCards = CardLists.filter(aiCards, CardPredicates.nameNotEquals("Chalice of the Void"));
                }
                if (oppCards.size() > 3 && oppCards.size() >= aiCards.size() * 2) {
                    sa.setXManaCostPaid(manaValue);
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        for (KeywordInterface ki : source.getKeywords(Keyword.MULTIKICKER)) {
            String o = ki.getOriginal();
            String costStr = o.split(":")[1];
            final Cost cost = new Cost(costStr, false);
            if (!cost.hasManaCost()) {
                continue;
            }
            final ManaCost mkCost = cost.getTotalMana();

            ManaCost mCost = sa.getPayCosts().getTotalMana();
            boolean isZeroCost = mCost.isZero();
            for (int i = 0; i < 10; i++) {
                mCost = ManaCost.combine(mCost, mkCost);
                ManaCostBeingPaid mcbp = new ManaCostBeingPaid(mCost);
                if (!ComputerUtilMana.canPayManaCost(mcbp, sa, ai, false)) {
                    sa.setOptionalKeywordAmount(ki, i);
                    break;
                }
                sa.setOptionalKeywordAmount(ki, i + 1);
            }
            if (isZeroCost && sa.getOptionalKeywordAmount(ki) == 0) {
                sa.clearOptionalKeywordAmount();
                // Bail if the card cost was {0} and no multikicker was paid (e.g. Everflowing Chalice).
                // TODO: update this if there's ever a card where it makes sense to play it for {0} with no multikicker
                return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
            }
        }

        // don't play cards without being able to pay the upkeep for
        boolean hasUpkeepCost = false;
        int upkeepLifeLoss = 0;
        Cost upkeepCost = new Cost("0", true);
        for (Trigger t : source.getTriggers()) {
            if (!TriggerType.Phase.equals(t.getMode())) {
                continue;
            }
            if (!"Upkeep".equals(t.getParam("Phase"))) {
                continue;
            }
            if (!t.matchesValidParam("ValidPlayer", ai)) {
                continue;
            }
            SpellAbility ab = t.ensureAbility();
            if (ab == null) {
                continue;
            }

            if (ApiType.Sacrifice.equals(ab.getApi())) {
                if (!ab.hasParam("UnlessCost")) {
                    continue;
                }
                hasUpkeepCost = true;
                upkeepCost.add(AbilityUtils.calculateUnlessCost(ab, ab.getParam("UnlessCost"), true));
            } else if (ApiType.LoseLife.equals(ab.getApi()) && !ab.usesTargeting()) {
                ab.setActivatingPlayer(ai);
                if (AbilityUtils.getDefinedPlayers(source, ab.getParam("Defined"), ab).contains(ai)) {
                    upkeepLifeLoss += AbilityUtils.calculateAmount(source, ab.getParam("LifeAmount"), ab);
                }
            }
        }

        if (hasUpkeepCost) {
            final SpellAbility emptyAbility = new SpellAbility.EmptySa(source, ai);
            emptyAbility.setPayCosts(upkeepCost);
            emptyAbility.setTargetRestrictions(sa.getTargetRestrictions());
            emptyAbility.setCardState(sa.getCardState());
            emptyAbility.setActivatingPlayer(ai);

            if (!ComputerUtilCost.canPayCost(emptyAbility, ai, true)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
            }
        }
        if (upkeepLifeLoss > 0 && (ai.getLife() <= upkeepLifeLoss
                || ComputerUtil.aiLifeInDanger(ai, true, upkeepLifeLoss))) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // check for specific AI preferences
        if (castPreferenceSaysNo(ai, source)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * Whether the card's own AICastPreference (MustHaveInHand, NumManaSourcesNextTurn, MaxControlled, life limits...)
     * says not to cast it now. Shared with the Flat Monte Carlo guard: a play the script rules out must not come back
     * as a discovered play (Illusions of Grandeur without the Donate that makes it a combo).
     */
    public static boolean castPreferenceSaysNo(final Player ai, final Card source) {
        if (!source.hasSVar("AICastPreference")) {
            return false;
        }
        String pref = source.getSVar("AICastPreference");
        String[] groups = StringUtils.split(pref, "|");
        boolean dontCast = false;
        for (String group : groups) {
            String[] elems = StringUtils.split(group.trim(), '$');
            String param = elems[0].trim();
            String value = elems[1].trim();

            if (param.equals("MustHaveInHand")) {
                // Only cast if another card is present in hand (e.g. Illusions of Grandeur followed by Donate)
                boolean hasCard = ai.getCardsIn(ZoneType.Hand).anyMatch(CardPredicates.nameEquals(value));
                if (!hasCard) {
                    dontCast = true;
                }
            } else if (param.startsWith("MaxControlled")) {
                // Only cast unless there are X or more cards like this on the battlefield under AI control already,
                CardCollectionView valid = param.contains("Globally") ? ai.getGame().getCardsIn(ZoneType.Battlefield)
                        : ai.getCardsIn(ZoneType.Battlefield);
                CardCollection ctrld = CardLists.filter(valid, CardPredicates.nameEquals(source.getName()));

                int numControlled = 0;
                if (param.endsWith("WithoutOppAuras")) {
                    // Check that the permanent does not have any auras attached to it by the opponent (this assumes that if
                    // the opponent cast an aura on the opposing permanent, it's not with good intentions, and thus it might
                    // be better to have a pristine copy of the card - might not always be a correct assumption, but sounds
                    // like a reasonable default for some cards).
                    for (Card c : ctrld) {
                        if (c.getEnchantedBy().isEmpty()) {
                            numControlled++;
                        } else {
                            for (Card att : c.getEnchantedBy()) {
                                if (!att.getController().isOpponentOf(ai)) {
                                    numControlled++;
                                }
                            }
                        }
                    }
                } else {
                    numControlled = ctrld.size();
                }

                if (numControlled >= Integer.parseInt(value)) {
                    dontCast = true;
                }
            } else if (param.equals("NumManaSources")) {
                // Only cast if there are X or more mana sources controlled by the AI
                CardCollection m = ComputerUtilMana.getAvailableManaSources(ai, true);
                if (m.size() < Integer.parseInt(value)) {
                    dontCast = true;
                }
            } else if (param.equals("NumManaSourcesNextTurn")) {
                // Count only battlefield sources that will normally be available after the next untap. In particular,
                // a temporary mana effect in the Command zone (Channel) cannot support the Illusions-Donate upkeep.
                CardCollection m = ComputerUtilMana.getManaSourcesForNextTurn(ai);
                int extraMana = CardLists.count(ai.getCardsIn(ZoneType.Hand), CardPredicates.LANDS) > 0 ? 1 : 0;
                if (source.getName().equals("Illusions of Grandeur")) {
                    // The Illusions spell is already cast by the time this next-turn mana is needed. A reducer can
                    // therefore help only with Donate; it does not reduce the {2} cumulative upkeep.
                    extraMana += Math.min(2, getBlueSpellCostReduction(ai, ZoneType.Battlefield));
                }
                if (m.size() + extraMana < Integer.parseInt(value)) {
                    dontCast = true;
                }
            } else if (param.equals("NeverCastIfLifeBelow")) {
                // Do not cast this spell if AI life is below a certain threshold
                if (ai.getLife() < Integer.parseInt(value)) {
                    dontCast = true;
                }
            } else if (param.equals("NeverCastIfLifeAbove")) {
                // Do not cast this spell if AI life is below a certain threshold
                if (ai.getLife() > Integer.parseInt(value)) {
                    dontCast = true;
                }
            } else if (param.equals("AlwaysCastIfLifeBelow")) {
                if (ai.getLife() < Integer.parseInt(value)) {
                    dontCast = false;
                    break; // disregard other preferences, always cast as a last resort
                }
            } else if (param.equals("AlwaysCastIfLifeAbove")) {
                if (ai.getLife() > Integer.parseInt(value)) {
                    dontCast = false;
                    break; // disregard other preferences, always cast as a last resort
                }
            } else if (param.equals("MinOtherCardsInHand")) {
                // Only cast with enough other cards to pay for it (Solitary Confinement discards one every upkeep)
                if (ai.getCardsIn(ZoneType.Hand).size() - (source.isInZone(ZoneType.Hand) ? 1 : 0) < Integer.parseInt(value)) {
                    dontCast = true;
                }
            } else if (param.equals("OnlyFromZone")) {
                if (!source.getZone().getZoneType().toString().equals(value)) {
                    dontCast = true;
                    break; // limit casting to a specific zone only
                }
            }
        }

        return dontCast;
    }

    /**
     * Amount by which the cards in {@code zone} reduce spells that are blue (Illusions of Grandeur and Donate).
     * This reads the actual ReduceCost static abilities rather than relying on the names of particular medallions.
     */
    public static int getBlueSpellCostReduction(final Player ai, final ZoneType zone) {
        if (ai == null || zone == null) {
            return 0;
        }
        int reduction = 0;
        for (final Card card : ai.getCardsIn(zone)) {
            if (!card.isPermanent()) {
                continue;
            }
            for (final StaticAbility ability : card.getStaticAbilities()) {
                final String activator = ability.getParam("Activator");
                if (!ability.getMode().contains(StaticAbilityMode.ReduceCost)
                        || activator != null && !"You".equals(activator) && !"Any".equals(activator)) {
                    continue;
                }
                final String valid = ability.getParam("ValidCard");
                if (valid != null && (valid.contains("OppCtrl") || !"Card".equals(valid)
                        && !valid.contains("Blue") && !valid.contains("Spell"))) {
                    continue;
                }
                final String amount = ability.getParam("Amount");
                try {
                    reduction += amount == null ? 1 : Math.max(0, Integer.parseInt(amount));
                } catch (final NumberFormatException ex) {
                    // A dynamic reduction is conservatively counted as one rather than treated as unlimited.
                    reduction++;
                }
            }
        }
        return reduction;
    }

    /** Whether a card in hand has a static ability that can reduce the cost of the blue Trix spells. */
    public static boolean isBlueSpellCostReducer(final Card card) {
        if (card == null || !card.isPermanent()) {
            return false;
        }
        for (final StaticAbility ability : card.getStaticAbilities()) {
            final String activator = ability.getParam("Activator");
            if (ability.getMode().contains(StaticAbilityMode.ReduceCost)
                    && (activator == null || "You".equals(activator) || "Any".equals(activator))) {
                final String valid = ability.getParam("ValidCard");
                if (valid == null || !valid.contains("OppCtrl")
                        && ("Card".equals(valid) || valid.contains("Blue") || valid.contains("Spell"))) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        if (mandatory) {
            return new AiAbilityDecision(50, AiPlayDecision.MandatoryPlay);
        }
        if (!sa.metConditions()) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (sa.hasParam("AILogic") && !checkAiLogic(ai, sa, sa.getParam("AILogic"))) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        final Cost cost = sa.getPayCosts();
        if (cost != null && !willPayCosts(ai, sa, cost, sa.getHostCard())) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        if (!checkPhaseRestrictions(ai, sa, ai.getGame().getPhaseHandler())) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        return checkApiLogic(ai, sa);
     }

    /**
     * A creature that enters with X +1/+1 counters on a base toughness of 0 (Omarthis, Ghostfire Initiate) and is made too
     * small by what is on the battlefield (Elesh Norn, Grand Cenobite's -2/-2): it dies as it enters, whatever X the
     * mana allows, and the cast only costs mana and (for a commander) tax.
     */
    static boolean diesAsItEnters(final Player ai, final Card source, final int x) {
        if (!source.isCreature()) {
            return false;
        }
        boolean xCounters = false;
        for (final KeywordInterface k : source.getKeywords()) {
            if (k.getOriginal().startsWith("etbCounter:P1P1:X")) {
                xCounters = true;
            }
        }
        if (!xCounters) {
            return false;
        }
        int toughness = source.getState(CardStateName.Original).getBaseToughness() + x;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            for (final StaticAbility st : c.getStaticAbilities()) {
                if (!st.checkMode(StaticAbilityMode.Continuous) || !st.hasParam("AddToughness") || !st.hasParam("Affected")
                        || !source.isValid(st.getParam("Affected"), c.getController(), c, st)) {
                    continue;
                }
                try {
                    toughness += Integer.parseInt(st.getParam("AddToughness").trim());
                } catch (final NumberFormatException e) {
                    // a count: not known here
                }
            }
        }
        return toughness <= 0;
    }

    // whether a warped permanent can still do something, other than on entering, before it is exiled
    protected static boolean warpPaysOffLater(final Player ai, final SpellAbility sa, final Card host) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai)) {
            return false;
        }
        // mana left for a follow-up once the warp cost is paid (colors are not checked)
        final int spare = ComputerUtilMana.getAvailableManaEstimate(ai) - sa.getPayCosts().getTotalMana().getCMC();
        final boolean landDrop = ai.getMaxLandPlaysInfinite() || ai.getLandsPlayedThisTurn() < ai.getMaxLandPlays();
        final CardCollection followUps = CardLists.filter(ai.getCardsIn(ZoneType.Hand),
                c -> !c.equals(host) && (c.isLand() ? landDrop : c.getCMC() <= spare));

        for (final Trigger t : host.getTriggers()) {
            final String valid = t.getParamOrDefault("ValidCard", "");
            if (t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Destination"))) {
                if (IterableUtil.any(followUps, c -> c.isPermanent() && c.isValid(valid.split(","), ai, host, t))) {
                    return true;
                }
            } else if (t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Origin"))) {
                // leaving is certain, so only a trigger that wants another creature can come to nothing
                if ("Card.Self".equals(valid) && !"Graveyard".equals(t.getParam("Destination"))
                        && (!t.ensureAbility().getParamOrDefault("ValidTgts", "").contains("YouCtrl") || !ai.getCreaturesInPlay().isEmpty())) {
                    return true;
                }
            } else if (t.getMode() == TriggerType.SpellCast && "You".equals(t.getParam("ValidActivatingPlayer"))) {
                if (IterableUtil.any(followUps, c -> !c.isLand() && c.isValid(valid.split(","), ai, host, t))) {
                    return true;
                }
            }
        }
        for (final ReplacementEffect re : host.getReplacementEffects()) {
            if (re.getMode() == ReplacementType.AddCounter && (IterableUtil.any(followUps, c -> addsCounters(ai, c))
                    || IterableUtil.any(ai.getCardsIn(ZoneType.Battlefield), c -> hasCounterAbility(c, spare)))) {
                return true;
            }
            if (re.getMode() == ReplacementType.CreateToken && IterableUtil.any(followUps, c -> casts(c, ApiType.Token))) {
                return true;
            }
        }
        // an enters ability handed to creatures (Sliver Weftwinder), the warped one among them
        for (final StaticAbility st : host.getStaticAbilities()) {
            if (!st.checkMode(StaticAbilityMode.Continuous) || !st.hasParam("AddTrigger")) {
                continue;
            }
            final String[] affected = st.getParamOrDefault("Affected", "").split(",");
            for (final String name : st.getParam("AddTrigger").split(" & ")) {
                final Trigger granted = TriggerHandler.parseTrigger(host.getSVar(name), host, false);
                if (granted.getMode() == TriggerType.ChangesZone && "Battlefield".equals(granted.getParam("Destination"))
                        && "Card.Self".equals(granted.getParam("ValidCard"))
                        && (host.isValid(affected, ai, host, st) || IterableUtil.any(followUps, c -> c.isValid(affected, ai, host, st)))) {
                    return true;
                }
            }
        }
        // a bonus for the other creatures matters if one of them can still attack
        if (!ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                || ai.getGame().getReplacementHandler().wouldPhaseBeSkipped(ai, PhaseType.COMBAT_BEGIN)) {
            return false;
        }
        for (final StaticAbility st : host.getStaticAbilities()) {
            final String affected = st.getParamOrDefault("Affected", "");
            if (st.checkMode(StaticAbilityMode.Continuous) && affected.contains("YouCtrl")
                    && (st.hasParam("AddPower") || st.hasParam("AddKeyword"))
                    && IterableUtil.any(ai.getCreaturesInPlay(), c -> CombatUtil.canAttack(c) && c.isValid(affected.split(","), ai, host, st))) {
                return true;
            }
        }
        return false;
    }

    private static boolean addsCounters(final Player ai, final Card card) {
        // a creature that enters with counters, or a spell that puts them on a creature already there
        return card.hasStartOfKeyword("etbCounter") || !ai.getCreaturesInPlay().isEmpty() && casts(card, ApiType.PutCounter);
    }

    private static boolean hasCounterAbility(final Card card, final int mana) {
        return IterableUtil.any(card.getSpellAbilities(), ab -> ab.isActivatedAbility() && ab.getApi() == ApiType.PutCounter
                && !"M1M1".equals(ab.getParam("CounterType")) && ab.getPayCosts().getTotalMana().getCMC() <= mana && ab.canPlay());
    }

    // whether casting the card does this, as a spell or as it enters
    private static boolean casts(final Card card, final ApiType api) {
        for (final SpellAbility spell : card.getSpellAbilities()) {
            if (spell.isSpell() && does(spell, api)) {
                return true;
            }
        }
        for (final Trigger t : card.getTriggers()) {
            if (t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Destination"))
                    && "Card.Self".equals(t.getParam("ValidCard")) && does(t.ensureAbility(), api)) {
                return true;
            }
        }
        return false;
    }

    private static boolean does(final SpellAbility ability, final ApiType api) {
        for (SpellAbility node = ability; node != null; node = node.getSubAbility()) {
            if (node.getApi() == api && !"M1M1".equals(node.getParam("CounterType"))) {
                return true;
            }
        }
        return false;
    }
}
