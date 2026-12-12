package forge.ai.ability;

import forge.ai.*;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.combat.CombatUtil;
import forge.game.combat.Combat;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.*;

import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.card.mana.ManaCost;
import forge.game.combat.GlobalAttackRestrictions;
import forge.util.collect.FCollection;
import forge.game.combat.AttackConstraints;
import forge.game.combat.AttackRestriction;
import forge.game.cost.CostTap;
import forge.game.cost.CostTapType;
import forge.game.cost.CostSacrifice;
import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;
import forge.game.ability.AbilityKey;
import forge.game.card.CounterType;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.card.CounterEnumType;

public class PumpAllAi extends PumpAiBase {

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellAiLogic#canPlayAI(forge.game.player.Player, java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = ai.getGame();
        final Combat combat = game.getCombat();
        final Cost abCost = sa.getPayCosts();
        final String logic = sa.getParamOrDefault("AILogic", "");

        if (logic.equals("UntapCombatTrick")) {
            PhaseHandler ph = ai.getGame().getPhaseHandler();
            if (!(ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai)
                    || (!ph.isPlayerTurn(ai) && ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)))) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (abCost != null && source.hasSVar("AIPreference")) {
            if (!ComputerUtilCost.checkSacrificeCost(ai, abCost, source, sa, true)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }
        
        final Player opp = ai.getStrongestOpponent();

        if (sa.usesTargeting()) {
            if (sa.canTarget(opp) && sa.isCurse()) {
                sa.resetTargets();
                sa.getTargets().add(opp);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            if (sa.canTarget(ai) && !sa.isCurse()) {
                sa.resetTargets();
                sa.getTargets().add(ai);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }

        final String numAttack = sa.getParamOrDefault("NumAtt", "0");
        final String numDefense = sa.getParamOrDefault("NumDef", "0");
        if (usesPaidX(sa, numAttack, numDefense) && !setPaidX(sa, ai)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        final int power = AbilityUtils.calculateAmount(source, numAttack, sa);
        final int defense = AbilityUtils.calculateAmount(source, numDefense, sa);
        final List<String> keywords = sa.hasParam("KW") ? Arrays.asList(sa.getParam("KW").split(" & ")) : new ArrayList<>();
        final PhaseType phase = game.getPhaseHandler().getPhase();

        final String valid = sa.getParamOrDefault("ValidCards", "");

        CardCollection comp = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);
        CardCollection human = CardLists.getValidCards(opp.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);

        if (sa.isCurse()) {
            if (defense < 0) { // try to destroy creatures
                comp = CardLists.filter(comp, c -> {
                    if (c.getNetToughness() <= -defense) {
                        return true; // can kill indestructible creatures
                    }
                    return ComputerUtilCombat.getDamageToKill(c, false) <= -defense && !c.hasKeyword(Keyword.INDESTRUCTIBLE);
                }); // leaves all creatures that will be destroyed
                human = CardLists.filter(human, c -> {
                    if (c.getNetToughness() <= -defense) {
                        return true; // can kill indestructible creatures
                    }
                    return ComputerUtilCombat.getDamageToKill(c, false) <= -defense && !c.hasKeyword(Keyword.INDESTRUCTIBLE);
                }); // leaves all creatures that will be destroyed
            } // -X/-X end
            else if (power < 0) { // -X/-0
                if (phase.isAfter(PhaseType.COMBAT_DECLARE_BLOCKERS)
                        || phase.isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                        || game.getPhaseHandler().isPlayerTurn(sa.getActivatingPlayer())
                        || game.getReplacementHandler().isPreventCombatDamageThisTurn()) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
                int totalPower = 0;
                for (Card c : human) {
                    if (combat == null || !combat.isAttacking(c)) {
                        continue;
                    }
                    totalPower += Math.min(c.getNetPower(), power * -1);
                    if (phase == PhaseType.COMBAT_DECLARE_BLOCKERS && combat.isUnblocked(c)) {
                        if (ComputerUtilCombat.lifeInDanger(sa.getActivatingPlayer(), combat)) {
                            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                        }
                        totalPower += Math.min(c.getNetPower(), power * -1);
                    }
                    if (totalPower >= power * -2) {
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            } // -X/-0 end
            
            if (comp.isEmpty() && ComputerUtil.activateForCost(sa, ai)) {
            	return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            // evaluate both lists and pass only if human creatures are more valuable
            boolean result = (ComputerUtilCard.evaluateCreatureList(comp) + 200) < ComputerUtilCard.evaluateCreatureList(human);
            return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } // end Curse

        // before the stack is looked at: a spell cast from an ability that is still resolving (Discover) has that ability on the stack
        if (!sa.isCurse() && lethalWithPump(ai, comp, sa, defense, power, keywords)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay); // the attack that follows is lethal: worth it, even for free
        }

        if (!game.getStack().isEmpty()) {
            boolean result = pumpAgainstRemoval(ai, sa, comp);
            return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        boolean result = ai.getCreaturesInPlay().anyMatch(c -> c.isValid(valid, source.getController(), source, sa)
                && ComputerUtilCard.shouldPumpCard(ai, sa, c, defense, power, keywords));
        if (!result && sa.isSpell() && sa.getHostCard().hasKeyword(Keyword.CASCADE)
                && (!(ai.getController() instanceof PlayerControllerAi)
                || ((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai).combos.mayCascadeForTheFreeSpell(ai))) {
            // the free spell from cascade is worth the mana even when nothing is there to pump (Violent Outburst, #4210),
            // unless the deck plan keeps its cascade spells for the right moment (Living End)
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /** One creature of the AI as an attacker of the pumped army. */
    private static final class Attacker {
        final Card original;
        final Card pumped;
        final Player opp;
        final int life; // the life that it takes from the player when nothing blocks it
        final int poison; // the poison counters that it gives the player then
        final int raw; // the damage that it assigns in one combat damage step, before anything that changes damage to the player
        final int strikes; // 2 with double strike
        final int extraPoison; // toxic and the poison of triggers, for all of its damage steps (the same in each)
        final int lethal; // the damage that kills it, what is marked on it already taken off
        final int tax; // mana that it costs to attack with it (Ghostly Prison, Propaganda), 0 for most
        final int minBlockers; // 2 for menace
        final List<Card> blockers;

        Attacker(final Card original, final Card pumped, final Player opp, final int life, final int tax, final int minBlockers, final List<Card> blockers) {
            this.original = original;
            this.pumped = pumped;
            this.opp = opp;
            this.life = life;
            this.raw = Math.max(0, pumped.getNetCombatDamage() + ComputerUtilCombat.attackerDamageBonus(pumped, null, true));
            this.strikes = pumped.hasDoubleStrike() ? 2 : 1;
            this.extraPoison = opp.canReceiveCounters(CounterEnumType.POISON) ? ComputerUtilCombat.predictExtraPoisonWithDamage(pumped, opp, raw) : 0;
            this.lethal = Math.max(1, pumped.getNetToughness() - original.getDamage() - original.getTotalAssignedDamage());
            this.tax = tax;
            this.minBlockers = minBlockers;
            this.blockers = blockers;
            this.poison = poisonOf(new int[] {raw, strikes == 2 ? raw : 0});
        }

        private final Map<Card, int[]> hits = new HashMap<>();

        /**
         * What this much first strike damage from a blocker does to the attacker: the damage that is dealt after replacement and
         * prevention, and the +1/+1 counters that a prevention gives it for that damage (Vigor: prevent damage to another creature
         * and put that many counters on it). The prevention is asked of the replacement effects with the event that the game would have.
         */
        int[] hit(final Card blocker, final int damage) {
            return hits.computeIfAbsent(blocker, b -> {
                final int dealt = ComputerUtilCombat.predictDamageTo(pumped, damage, blocker, true);
                if (dealt <= 0) {
                    return new int[] {0, 0};
                }
                // damage that cannot be prevented (Everlasting Torment) is dealt whatever replaces it, as the replacement handler does
                final boolean prevention = blocker.canDamagePrevented(pumped, true);
                if (!prevention) {
                    return new int[] {dealt, 0};
                }
                final Game game = pumped.getGame();
                final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(pumped);
                params.put(AbilityKey.NoPreventDamage, !prevention);
                params.put(AbilityKey.DamageSource, blocker);
                params.put(AbilityKey.DamageAmount, dealt);
                params.put(AbilityKey.Cause, null);
                params.put(AbilityKey.IsCombat, Boolean.TRUE);
                for (final Card c : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
                    for (final ReplacementEffect r : c.getReplacementEffects()) {
                        if (r.getMode() == ReplacementType.DamageDone && r.hasParam("PreventionEffect") && r.zonesCheck(game.getZoneOf(c))
                                && r.requirementsCheck(game) && r.canReplace(params)) {
                            final String execute = c.getSVar(r.getParamOrDefault("ReplaceWith", ""));
                            final boolean counters = execute.contains("PutCounter") && execute.contains("ReplacedTarget") && execute.contains("CounterType$ P1P1");
                            return new int[] {0, counters ? dealt : 0};
                        }
                    }
                }
                return new int[] {dealt, 0};
            });
        }

        /**
         * The damage that is left over for the player in each of the two combat damage steps, when the blockers need this much
         * damage and this attacker is killed (or not) by their first strike before the regular step. Only tramplers have any.
         * An attacker without first strike that is killed deals nothing, one with first strike deals in the first step whatever
         * happens, and one with double strike deals in the first step and, when it lives, in the regular step, when what the
         * blockers still need is what the first step did not take off. The counters that the attacker got for first strike damage
         * that was prevented (Vigor) add to what it deals after the first step.
         */
        int[] steps(final int absorbed, final boolean dies, final boolean trample, final int gain) {
            if (!trample) {
                return new int[] {0, 0};
            }
            if (strikes == 2) {
                return new int[] {Math.max(0, raw - absorbed), dies ? 0 : Math.max(0, raw + gain - Math.max(0, absorbed - raw))};
            }
            if (pumped.hasFirstStrike()) {
                return new int[] {Math.max(0, raw - absorbed), 0};
            }
            return new int[] {dies ? 0 : Math.max(0, raw + gain - absorbed), 0};
        }

        /**
         * The life this takes from the player with this much damage left over in each step: damage replaced only for damage to the
         * player (Curse of Bloodletting doubling it) applies to what is left over, not to what the blockers take.
         */
        int lifeOf(final int[] leftover) {
            int total = 0;
            for (final int l : leftover) {
                total += life > 0 && l > 0 ? ComputerUtilCombat.predictDamageTo(opp, l, pumped, true) : 0;
            }
            return total;
        }

        /**
         * The poison counters this gives the player with this much damage left over in each step. Each step is its own event: the
         * damage that is dealt to the player after replacement and prevention is the poison of infect and sets toxic off, and the
         * counters of each event are put by the replacement effects of counters (Vorinclex halving them) on their own.
         */
        int poisonOf(final int[] leftover) {
            if (!opp.canReceiveCounters(CounterEnumType.POISON)) {
                return 0;
            }
            final Player source = pumped.getController();
            final int toxic = pumped.getKeywordMagnitude(Keyword.TOXIC);
            final int triggers = Math.max(0, extraPoison / strikes - toxic); // the poison of abilities, which an effect puts
            int total = 0;
            for (final int l : leftover) {
                final int dealt = l > 0 ? ComputerUtilCombat.predictDamageTo(opp, l, pumped, true) : 0;
                if (dealt > 0) { // nothing dealt: no infect counters, no toxic
                    total += (pumped.isInfectDamage(opp) ? counters(source, opp, dealt, false) : 0)
                            + counters(source, opp, toxic, false) + counters(source, opp, triggers, true);
                }
            }
            return total;
        }
    }

    /**
     * The poison counters that are put on the player after the replacement effects of counters (Vorinclex doubles or halves them).
     * Which of them apply is asked of the replacement effects themselves, with the event that the game would have: the player is
     * the one who gets the counters, and whether an effect put them (infect damage and toxic are not an effect, the poison of an
     * ability is: Doubling Season only doubles counters that an effect puts on a permanent).
     */
    private static int counters(final Player source, final Player opp, final int amount, final boolean effect) {
        int n = amount;
        final Game game = opp.getGame();
        final Map<Optional<Player>, Multiset<CounterType>> counterMap = new HashMap<>();
        final Multiset<CounterType> poison = HashMultiset.create();
        poison.add(CounterEnumType.POISON, Math.max(1, amount));
        counterMap.put(Optional.of(source), poison);
        final Map<AbilityKey, Object> params = AbilityKey.mapFromAffected(opp);
        params.put(AbilityKey.Cause, null);
        params.put(AbilityKey.EffectOnly, effect);
        params.put(AbilityKey.CounterMap, counterMap);
        final List<Card> hosts = new ArrayList<>();
        final List<ReplacementEffect> applying = new ArrayList<>();
        for (final Card c : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final ReplacementEffect r : c.getReplacementEffects()) {
                if (r.getMode() == ReplacementType.AddCounter && r.zonesCheck(game.getZoneOf(c)) && r.requirementsCheck(game) && r.canReplace(params)) {
                    hosts.add(c);
                    applying.add(r);
                }
            }
        }
        // the player that gets the counters chooses which of the effects that apply is applied first, and they are not on the AI's
        // side: the order that leaves the fewest counters is the one that is counted on
        return fewest(hosts, applying, new boolean[applying.size()], n);
    }

    /** The fewest counters that any order of the replacement effects that are not used yet leaves. */
    private static int fewest(final List<Card> hosts, final List<ReplacementEffect> applying, final boolean[] used, final int n) {
        if (n <= 0) {
            return 0;
        }
        int least = Integer.MAX_VALUE;
        for (int i = 0; i < applying.size(); i++) {
            if (!used[i]) {
                used[i] = true;
                least = Math.min(least, fewest(hosts, applying, used, replacedAmount(hosts.get(i), applying.get(i), n)));
                used[i] = false;
            }
        }
        return least == Integer.MAX_VALUE ? n : least; // none left to apply
    }

    /** What an amount becomes under a replacement of counters that doubles, halves, adds or subtracts; any other is taken as unchanged. */
    private static int replacedAmount(final Card host, final ReplacementEffect r, final int n) {
        final String execute = host.getSVar(r.getParamOrDefault("ReplaceWith", ""));
        final java.util.regex.Matcher amount = java.util.regex.Pattern.compile("Amount\\$\\s*(\\w+)").matcher(execute);
        if (!amount.find()) {
            return n;
        }
        final java.util.regex.Matcher op = java.util.regex.Pattern.compile("CounterNum/(\\w+)(?:\\.(\\d+))?").matcher(host.getSVar(amount.group(1)));
        if (!op.find()) {
            return n;
        }
        switch (op.group(1)) {
            case "Twice": return n * 2;
            case "HalfDown": return n / 2;
            case "HalfUp": return (n + 1) / 2;
            case "Plus": return n + (op.group(2) == null ? 0 : Integer.parseInt(op.group(2)));
            case "Minus": return Math.max(0, n - (op.group(2) == null ? 0 : Integer.parseInt(op.group(2))));
            default: return n;
        }
    }

    /** How many attackers a creature can block: one, one more for each "can block an additional creature", any number. */
    private static int blockingCapacity(final Card blocker) {
        return blocker.canBlockAny() ? Integer.MAX_VALUE : 1 + blocker.canBlockAdditional();
    }

    /**
     * The mana it costs to attack the opponent with this creature, -1 when it cannot be paid for by what the AI has: a cost that is
     * not plain generic mana (life, sacrifice, coloured mana) is not counted on.
     */
    private static int attackTax(final Player ai, final Card c, final Player opp) {
        final Cost cost = CombatUtil.getAttackCost(ai.getGame(), c, opp);
        if (cost == null || cost.isFree()) {
            return 0;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (!(part instanceof CostPartMana) || ((CostPartMana) part).getMana().countX() > 0) {
                return -1;
            }
        }
        final ManaCost mana = cost.getTotalMana();
        return mana.isPureGeneric() ? mana.getCMC() : -1;
    }

    /**
     * Whether the creatures of the AI, with this pump, kill an opponent in an attack now: before combat on the AI's own turn. The
     * pumps are judged one creature at a time elsewhere, and a keyword for all of them (Akroma's Will: flying, vigilance, double
     * strike; or protection from each colour) is worth nothing to any one of them and everything to the whole army.
     * <p>
     * The attack has to be one that can be made: each attacker's tax (Ghostly Prison) is paid from the mana that is left after
     * the spell itself (none when it is cast for free), the attackers that fit first by damage. The opponent blocks as much as
     * the blockers can: one attacker for a blocker, more for one that can block additional creatures or any number of them, the
     * biggest attacker first and the blocker that fits the fewest attackers first. An attacker with trample still gets through
     * what its blocker cannot take. The numbers only ever err towards "not lethal".
     * Public so that the scenarios can ask it directly: a spell that the AI casts for another reason hides what this says.
     */
    public static boolean lethalWithPump(final Player ai, final List<Card> mine, final SpellAbility sa, final int defense,
                                          final int power, final List<String> keywords) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return false;
        }
        // an opponent's spell or ability on the stack may answer the pump (a Fog, removal): wait for it; the AI's own ability
        // that is resolving (Discover, a cascade) is what casts this spell
        for (final forge.game.spellability.SpellAbilityStackInstance si : ai.getGame().getStack()) {
            if (si.getSpellAbility().getActivatingPlayer() != null && si.getSpellAbility().getActivatingPlayer().isOpponentOf(ai)) {
                return false;
            }
        }
        // what the spell or ability costs comes out of what the attack taxes can use: the mana of the ability, of a flashback or
        // foretell cost, of a spell cast by an effect that makes the AI pay for it. The ability the AI is asked about already
        // has no mana cost when an effect lets it cast the spell for free (Discover, cascade).
        int budget = ComputerUtilMana.getAvailableManaEstimate(ai);
        final SpellAbility root = sa.getRootAbility();
        if (root.getPayCosts() != null) {
            budget -= root.getPayCosts().getTotalMana().getCMC();
        }
        budget = Math.max(0, budget); // attackers that cost nothing to attack with attack whatever is left
        for (final Player opp : ai.getOpponents()) {
            // a player whose life cannot change (Platinum Emperion) can still lose to poison, and the other way round
            final boolean loseLife = opp.canLoseLife();
            final boolean gainPoison = opp.canReceiveCounters(CounterEnumType.POISON);
            if (loseLife && opp.getLife() <= 0 || !loseLife && !gainPoison) {
                continue;
            }
            final List<Card> blockers = new ArrayList<>(opp.getCreaturesInPlay());
            final List<Attacker> attackers = new ArrayList<>();
            for (final Card c : mine) {
                if (!c.isCreature() || !CombatUtil.canAttack(c, opp)) {
                    continue;
                }
                final int tax = attackTax(ai, c, opp);
                if (tax < 0) {
                    continue; // its attack cost cannot be paid for
                }
                final Card pumped = ComputerUtilCard.getPumpedCreature(ai, sa, c, defense, power, keywords);
                final Attacker attacker = new Attacker(c, pumped, opp, ComputerUtilCombat.damageIfUnblocked(pumped, opp, null, true), tax,
                        CombatUtil.getMinNumBlockersForAttacker(pumped, opp), CardLists.filter(blockers, CardPredicates.possibleBlockers(pumped)));
                if (attacker.life > 0 || attacker.poison > 0) {
                    attackers.add(attacker);
                }
            }
            // Life damage and poison are not worth the same to each other: which attackers are picked when the mana or the attack
            // limit leaves room for some of them is tried for the biggest life damage, for the most poison, and for the most of both.
            final int poisonToLose = gainPoison ? ai.getGame().getRules().getPoisonCountersToLose() - opp.getPoisonCounters() : Integer.MAX_VALUE;
            final List<Comparator<Attacker>> plans = new ArrayList<>();
            plans.add((x, y) -> y.life != x.life ? y.life - x.life : y.poison - x.poison);
            plans.add((x, y) -> y.poison != x.poison ? y.poison - x.poison : y.life - x.life);
            plans.add((x, y) -> y.life + y.poison - x.life - x.poison);
            final Integer limit = GlobalAttackRestrictions.getGlobalRestrictions(ai, new FCollection<GameEntity>(opp)).getMax();
            for (final Comparator<Attacker> plan : plans) {
                final List<Attacker> sorted = new ArrayList<>(attackers);
                sorted.sort(plan);
                removeCostCreatures(ai, sa, sorted);
                // the attackers whose taxes the mana pays for, best first
                final List<Attacker> attacking = new ArrayList<>();
                int left = budget;
                for (final Attacker a : sorted) {
                    if (a.tax <= left) {
                        left -= a.tax;
                        attacking.add(a);
                    }
                }
                // no more creatures attack than the restrictions on attacking (Silent Arbiter) allow
                while (limit != null && attacking.size() > Math.max(0, limit)) {
                    attacking.remove(attacking.size() - 1);
                }
                removeRestricted(ai, opp, attacking);
                if (!defenderHolds(attacking, blockers, loseLife ? opp.getLife() : Integer.MAX_VALUE, poisonToLose)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The creatures that paying for the ability takes out of the attack: the one that is tapped or sacrificed for it (Pendelhaven
     * Elder pumps itself and cannot attack after), and as many creatures as a cost of tapping or sacrificing others asks for, the
     * biggest first since which of them it is not known.
     */
    private static void removeCostCreatures(final Player ai, final SpellAbility sa, final List<Attacker> attackers) {
        final SpellAbility root = sa.getRootAbility();
        final Card host = root.getHostCard();
        if (root.getPayCosts() == null || host == null) {
            return;
        }
        for (final CostPart part : root.getPayCosts().getCostParts()) {
            final boolean tap = part instanceof CostTap || part instanceof CostTapType;
            final boolean sacrifice = part instanceof CostSacrifice;
            if (!tap && !sacrifice) {
                continue;
            }
            if (part instanceof CostTap || sacrifice && "CARDNAME".equals(part.getType())) {
                attackers.removeIf(a -> a.original.equals(host));
                continue;
            }
            int n = 1;
            try {
                n = Integer.parseInt(part.getAmount());
            } catch (final NumberFormatException e) {
                n = 1; // all of them or a variable: at least one
            }
            final CardCollection valid = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), part.getType(), ai, host, root);
            for (int i = 0; i < attackers.size() && n > 0; i++) {
                if (valid.contains(attackers.get(i).original)) {
                    attackers.remove(i--);
                    n--;
                }
            }
        }
    }

    /** Takes out the attackers whose own restrictions on attacking (cannot attack alone, needs two others) the attack does not meet. */
    private static void removeRestricted(final Player ai, final Player opp, final List<Attacker> attacking) {
        final Map<Card, AttackRestriction> restrictions = new AttackConstraints(new Combat(ai)).getRestrictions();
        boolean changed = true;
        while (changed) {
            changed = false;
            final Map<Card, GameEntity> attack = new HashMap<>();
            for (final Attacker a : attacking) {
                attack.put(a.original, opp);
            }
            for (int i = 0; i < attacking.size(); i++) {
                final AttackRestriction r = restrictions.get(attacking.get(i).original);
                if (r != null && !r.getViolation(attack).isEmpty()) {
                    attacking.remove(i--);
                    changed = true;
                }
            }
        }
    }

    /** The most positions of the search for the blocks that the defender needs; past it the defender is taken to hold. */
    private static final int SEARCH_LIMIT = 20000;

    /**
     * Whether the defender can block these attackers so that less damage than the life total gets through. The blocks are searched
     * attacker by attacker: not blocking, or a legal group of blockers for it (at least the number it needs to be blocked at all:
     * two for menace; for a trampler up to a few more, to take its damage), the blockers sharing their capacity between the
     * attackers. A blocker with first strike that kills the attacker takes all of its damage, a trampler's included. Blockers that
     * are alike are tried once, and a search that runs out is taken as the defender holding: only ever "not lethal".
     */
    private static boolean defenderHolds(final List<Attacker> attackers, final List<Card> blockers, final int life, final int poisonToLose) {
        final int n = blockers.size();
        final int[] room = new int[n];
        final int[] tough = new int[n];
        final int[] firstStrike = new int[n]; // power that it deals first, 0 when it does not strike first
        final boolean[] deathtouch = new boolean[n];
        final String[] kind = new String[n];
        for (int b = 0; b < n; b++) {
            final Card c = blockers.get(b);
            final int cap = blockingCapacity(c);
            room[b] = cap == Integer.MAX_VALUE ? 1000 : cap;
            tough[b] = Math.max(0, c.getLethalDamage()); // what is marked on it already taken off
            firstStrike[b] = c.hasFirstStrike() || c.hasDoubleStrike() ? Math.max(0, c.getNetCombatDamage()) : 0; // by toughness under Doran
            deathtouch[b] = firstStrike[b] > 0 && c.hasKeyword(Keyword.DEATHTOUCH);
            final StringBuilder sb = new StringBuilder().append(tough[b]).append('/').append(firstStrike[b]).append(deathtouch[b]).append(':');
            for (int i = 0; i < attackers.size(); i++) {
                sb.append(attackers.get(i).blockers.contains(c) ? '1' : '0');
            }
            kind[b] = sb.toString();
        }
        final int[][] fit = new int[attackers.size()][];
        for (int i = 0; i < fit.length; i++) {
            final List<Integer> l = new ArrayList<>();
            for (int b = 0; b < n; b++) {
                if (attackers.get(i).blockers.contains(blockers.get(b))) {
                    l.add(b);
                }
            }
            fit[i] = l.stream().mapToInt(Integer::intValue).toArray();
        }
        return holds(attackers, fit, room, tough, firstStrike, deathtouch, kind, blockers, 0, 0, 0, life, poisonToLose, new int[] {0, 0});
    }

    private static boolean holds(final List<Attacker> attackers, final int[][] fit, final int[] room, final int[] tough, final int[] firstStrike,
                                 final boolean[] deathtouch, final String[] kind, final List<Card> cards, final int i, final int damage, final int poison, final int life, final int poisonToLose, final int[] visited) {
        if (damage >= life || poison >= poisonToLose) {
            return false;
        }
        if (i == attackers.size() || ++visited[0] > SEARCH_LIMIT || visited[1] != 0) {
            return true;
        }
        final Attacker a = attackers.get(i);
        final boolean trample = a.pumped.hasKeyword(Keyword.TRAMPLE);
        final int needed = Math.max(1, a.minBlockers);
        final List<Integer> free = new ArrayList<>();
        for (final int b : fit[i]) {
            if (room[b] > 0) {
                free.add(b);
            }
        }
        // every group of blockers for this attacker with the damage that it lets through, the least first
        final List<int[]> groups = new ArrayList<>();
        final List<int[]> through = new ArrayList<>(); // life and poison that each group lets through
        if (free.size() >= needed) {
            // a trampler can be blocked by as many as can take its damage, anything else by what it takes to block it
            final int most = trample ? free.size() : needed;
            groupsOf(a, free, needed, most, 0, new ArrayList<>(), new ArrayList<>(), room, tough, firstStrike, deathtouch, kind, cards, trample, groups, through, visited);
            if (visited[1] != 0) {
                return true; // too many ways to block it to look through: the defender is taken to hold
            }
        }
        final Integer[] order = new Integer[groups.size()];
        for (int g = 0; g < order.length; g++) {
            order[g] = g;
        }
        java.util.Arrays.sort(order, (x, y) -> through.get(x)[0] + through.get(x)[1] - through.get(y)[0] - through.get(y)[1]);
        for (final int g : order) {
            for (final int b : groups.get(g)) {
                room[b]--;
            }
            final boolean holding = holds(attackers, fit, room, tough, firstStrike, deathtouch, kind, cards, i + 1, damage + through.get(g)[0], poison + through.get(g)[1], life, poisonToLose, visited);
            for (final int b : groups.get(g)) {
                room[b]++;
            }
            if (holding) {
                return true;
            }
        }
        // not blocking it keeps the blockers for the attackers still to come
        return holds(attackers, fit, room, tough, firstStrike, deathtouch, kind, cards, i + 1, damage + a.life, poison + a.poison, life, poisonToLose, visited);
    }

    /** The most groups of blockers that are looked at for one attacker. */
    private static final int GROUP_LIMIT = 3000;

    /**
     * The groups of blockers, of the sizes from min to max, that one attacker can be blocked by, and what each lets through. A group
     * is not made bigger once it takes all that can still be taken of the attacker's damage.
     * <p>
     * The damage steps are worked out by {@link Attacker#steps}, each one a damage event of its own for poison.
     */
    private static void groupsOf(final Attacker a, final List<Integer> free, final int min, final int max, final int from, final List<Integer> chosen,
                                 final List<String> skipped, final int[] room, final int[] tough, final int[] firstStrike, final boolean[] deathtouch,
                                 final String[] kind, final List<Card> cards, final boolean trample, final List<int[]> groups, final List<int[]> through, final int[] visited) {
        // a deathtouch attacker needs 1 damage for each blocker, any other the damage that kills it
        final boolean touch = a.pumped.hasKeyword(Keyword.DEATHTOUCH);
        int absorbed = 0;
        int first = 0; // the first strike damage that is dealt to the attacker, after what replaces or prevents it
        int gain = 0; // the +1/+1 counters that it gets for damage that was prevented (Vigor)
        boolean kills = false;
        for (final int b : chosen) {
            absorbed += touch ? Math.min(1, tough[b]) : tough[b];
            if (firstStrike[b] > 0) {
                final int[] hit = a.hit(cards.get(b), firstStrike[b]);
                first += hit[0];
                gain += hit[1];
                kills |= deathtouch[b] && hit[0] > 0;
            }
        }
        final boolean dies = first > 0 && (kills || first >= a.lethal + gain) && !a.pumped.hasKeyword(Keyword.INDESTRUCTIBLE);
        final int[] steps = a.steps(absorbed, dies, trample, gain);
        if (chosen.size() >= min) {
            if (groups.size() >= GROUP_LIMIT) {
                visited[1] = 1;
                return;
            }
            groups.add(chosen.stream().mapToInt(Integer::intValue).toArray());
            through.add(new int[] {a.lifeOf(steps), a.poisonOf(steps)});
        }
        if (chosen.size() >= max || chosen.size() >= min && steps[0] == 0 && steps[1] == 0) {
            return;
        }
        final List<String> skippedHere = new ArrayList<>(skipped);
        for (int k = from; k < free.size(); k++) {
            final int b = free.get(k);
            final String key = kind[b] + "#" + room[b];
            if (skippedHere.contains(key)) {
                continue; // an alike blocker that was left out is used instead
            }
            chosen.add(b);
            groupsOf(a, free, min, max, k + 1, chosen, skippedHere, room, tough, firstStrike, deathtouch, kind, cards, trample, groups, through, visited);
            chosen.remove(chosen.size() - 1);
            skippedHere.add(key);
            if (visited[1] != 0) {
                return;
            }
        }
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        // it might help so take it
        if (!sa.usesTargeting() && !sa.isCurse() && sa.hasParam("ValidCards") && sa.getParam("ValidCards").contains("YouCtrl")) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        // important to call canPlay first so targets are added if needed
        AiAbilityDecision decision = canPlay(ai, sa);
        if (mandatory && !decision.decision().willingToPlay()) {
            return new AiAbilityDecision(50, AiPlayDecision.MandatoryPlay);
        }
        return decision;
    }

    boolean pumpAgainstRemoval(Player ai, SpellAbility sa, List<Card> comp) {
        final List<GameObject> objects = ComputerUtil.predictThreatenedObjects(sa.getActivatingPlayer(), sa, true);
        for (final Card c : comp) {
            if (objects.contains(c)) {
                return true;
            }
        }
        return false;
    }

    private boolean usesPaidX(final SpellAbility sa, final String numAttack, final String numDefense) {
        return sa.getSVar("X").equals("Count$xPaid") && (numAttack.contains("X") || numDefense.contains("X"));
    }

    private boolean setPaidX(final SpellAbility sa, final Player ai) {
        final SpellAbility root = sa.getRootAbility();
        final Cost rootCost = root.getPayCosts();
        if (rootCost == null || !rootCost.hasXInAnyCostPart()) {
            return true;
        }
        root.setXManaCostPaid(null);
        return ComputerUtilCost.setMaxXValue(root, ai, sa.isTrigger()) > 0;
    }
}
