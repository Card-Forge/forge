package forge.ai;

import java.util.Set;
import java.util.Collections;
import java.util.HashSet;
import forge.game.mana.ManaCostBeingPaid;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import forge.card.mana.ManaAtom;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.CardLists;
import forge.game.cost.Cost;
import forge.game.cost.CostSacrifice;
import forge.game.cost.CostTapType;
import forge.game.mana.Mana;
import org.testng.AssertJUnit;
import org.testng.SkipException;
import org.testng.annotations.AfterClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import forge.ai.simulation.ActivationGuard;
import forge.ai.simulation.DeckPlan;
import forge.ai.simulation.FlatMonteCarloPicker;
import forge.ai.simulation.GameStateEvaluator;
import forge.ai.simulation.OpeningHand;
import forge.ai.simulation.PossibleTargetSelector;
import forge.ai.simulation.SpellAbilityPicker;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.combat.CombatUtil;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.replacement.ReplacementHandler;
import forge.game.trigger.TriggerHandler;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.collect.FCollection;

/**
 * One scenario per open "AI doesn't / AI wrongly ..." report (issue number in the scenario name).
 *
 * Every scenario builds a small board, asks the AI for its next decision and asserts the CORRECT behaviour,
 * so a FAILED scenario means the report still reproduces and a PASSED one means it is fixed (or the setup does
 * not reproduce it - see the fidelity of the scenario in the summary).
 *
 * Fidelity: EXACT = the situation of the title, APPROX = card text/behaviour assumed from the report title,
 * SMOKE = only checks that the AI decides without blowing up (no verdict possible without a card script).
 *
 * mvn -pl forge-gui-desktop test -Dtest=AiReportScenarioTest -DfailIfNoTests=false
 *   -Dforge.test.aiProfile=NAME   run the AI under another profile (e.g. the FlatMC one)
 *   -Dforge.test.issue=4261       run a single scenario
 *
 * The engine calls that are most likely to need a tweak for a given tree are collected in the Ctx class.
 */
public class AiReportScenarioTest extends AITest {

    private static final String PROFILE = System.getProperty("forge.test.aiProfile", "");
    /** The FlatMC picker is off unless the game says so (the Match turns it on in a real game): default on, -Dforge.test.flatmc=false for the plain heuristics. */
    private static final boolean FLAT_MC = !"false".equals(System.getProperty("forge.test.flatmc", "true"));
    private static final String ONLY = System.getProperty("forge.test.issue", "");
    private static final List<String> SUMMARY = new ArrayList<>();

    private static void forceAttackAggression(final AiAttackController controller, final int aggression) {
        try {
            final Field field = AiAttackController.class.getDeclaredField("aiAggression");
            field.setAccessible(true);
            field.setInt(controller, aggression);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("Could not set the attack aggression for the regression scenario", e);
        }
    }

    private enum Fid { EXACT, APPROX, SMOKE }

    /** The lethal pump check, asked directly for this ability with the AI's creatures: the AI casts pump spells for other reasons too. */
    private static boolean lethalPump(final Ctx c, final SpellAbility sa, final int power, final int toughness, final String... keywords) {
        sa.setActivatingPlayer(c.ai);
        return forge.ai.ability.PumpAllAi.lethalWithPump(c.ai, new java.util.ArrayList<>(c.ai.getCreaturesInPlay()), sa, toughness, power,
                java.util.Arrays.asList(keywords));
    }

    private static SpellAbility overrunInHand(final Ctx c) {
        return spellInHand(c, "Overrun");
    }

    private static SpellAbility spellInHand(final Ctx c, final String name) {
        return c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals(name)).findFirst().get().getSpellAbilities().get(0);
    }

    private static SpellAbility altCast(final Ctx c, final String card, final ZoneType zone, final java.util.function.Predicate<SpellAbility> which) {
        final Card k = c.hand(card, c.ai);
        c.game.getAction().moveTo(zone, k, null, forge.game.ability.AbilityKey.newMap());
        if (zone == ZoneType.Exile) { k.setForetold(true); k.setTurnInZone(0); } // foretold on an earlier turn
        return k.getAllPossibleAbilities(c.ai, false).stream().filter(which).findFirst().orElse(null);
    }

    private interface Setup { void run(Ctx c); }
    /** @return null when the AI behaved correctly, otherwise what it did instead */
    private interface Check { String run(Ctx c); }

    private static final class Scenario {
        final String issue, title;
        final Fid fid;
        final String phase; // name of the PhaseType: the enum needs the Localizer, which only exists once a game is created
        final boolean aiTurn;
        final Setup setup;
        final Check check;

        Scenario(final String issue, final String title, final Fid fid, final String phase, final boolean aiTurn,
                 final Setup setup, final Check check) {
            this.issue = issue; this.title = title; this.fid = fid; this.phase = phase; this.aiTurn = aiTurn;
            this.setup = setup; this.check = check;
        }
        @Override public String toString() { return "#" + issue + " " + title + " [" + fid + "]"; }
    }

    // ------------------------------------------------------------------------------------------ engine glue

    private final class Ctx {
        final Game game;
        final Player ai, opp;

        /**
         * What the scenario drove, so that "passes" can be told from "proves something". A decision is the AI's own entry point
         * (what to play, the attack, the blocks, a choice made while an effect resolves); a gate is only AiController's check of
         * one ability, and a scenario with neither exercised a helper class and none of the code a game goes through (#12927).
         */
        int decisions, gates;

        Ctx(final Game g) { game = g; opp = g.getPlayers().get(0); ai = g.getPlayers().get(1); }

        /** The controller of the AI for the questions the engine puts to a player (a card name, a confirmation, the attack). */
        PlayerControllerAi ctl() { decisions++; return (PlayerControllerAi) ai.getController(); }

        Card uginLabyrinthWithExiled(final String name) {
            final Card labyrinth = bf("Ugin's Labyrinth", ai);
            final Card exiled = exile(name, ai);
            exiled.setExiledWith(labyrinth);
            labyrinth.addExiledCard(exiled);
            return labyrinth;
        }
        SpellAbility uginLabyrinthReturn(final Card labyrinth) {
            return labyrinth.getSpellAbilities().stream()
                    .filter(sa -> "ReturnCastable".equals(sa.getParam("AILogic"))).findFirst().orElse(null);
        }
        boolean wouldPayParalyze(final Card creature) {
            final Card paralyze = bf("Paralyze", opp);
            paralyze.attachToEntity(creature, null, true);
            final SpellAbility trigger = paralyze.getTriggers().stream()
                    .filter(t -> "TrigUntap".equals(t.getMapParams().get("Execute")))
                    .map(t -> t.ensureAbility()).findFirst().orElseThrow();
            final SpellAbility ability = trigger instanceof forge.game.trigger.WrappedAbility
                    ? ((forge.game.trigger.WrappedAbility) trigger).getWrappedAbility() : trigger;
            ability.setActivatingPlayer(ai);
            final Cost cost = new Cost(ability.getParam("UnlessCost"), false);
            return SpellApiToAi.Converter.get(ability).willPayUnlessCost(ai, ability, cost, false,
                    new FCollection<>(ai));
        }

        /** A permanent that has been there for a while: no summoning sickness, so {T} abilities and attacks are possible. */
        Card bf(final String name, final Player p) {
            final Card k = addCardToZone(name, p, ZoneType.Battlefield);
            k.setSickness(false);
            return k;
        }
        void bf(final String name, final int n, final Player p) { for (int i = 0; i < n; i++) { bf(name, p); } }
        Card hand(final String name, final Player p) { return addCardToZone(name, p, ZoneType.Hand); }
        void hand(final String name, final int n, final Player p) { for (int i = 0; i < n; i++) { hand(name, p); } }
        Card gy(final String name, final Player p) { return addCardToZone(name, p, ZoneType.Graveyard); }
        Card lib(final String name, final Player p) { return addCardToZone(name, p, ZoneType.Library); }
        void lib(final String name, final int n, final Player p) { for (int i = 0; i < n; i++) { lib(name, p); } }
        Card exile(final String name, final Player p) { return addCardToZone(name, p, ZoneType.Exile); }
        /** The card on top of the player's library (the Flat Monte Carlo runs fill libraries with creatures, so a scenario that depends on the top card sets it). */
        Card libraryTop(final String name, final Player p) {
            final Card card = lib(name, p);
            p.getZone(ZoneType.Library).remove(card);
            p.getZone(ZoneType.Library).add(card, 0);
            return card;
        }

        /** The opponent's Eladamri, Korvecdal with its ability on the stack: a ChooseCard whose sub-ability puts the chosen creature onto the battlefield. */
        void eladamriActivated() {
            final Card eladamri = bf("Eladamri, Korvecdal", opp);
            final SpellAbility sa = eladamri.getSpellAbilities().stream()
                    .filter(a -> a.isActivatedAbility() && !a.isManaAbility()).findFirst().get();
            sa.setActivatingPlayer(opp);
            game.getStack().add(sa);
            if (game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); }
        }

        /** An opponent's ability from the card's SVar on the stack (a trigger's effect, the way it resolves). */
        void opponentStacks(final String name, final String svar) {
            final Card card = bf(name, opp);
            final SpellAbility sa = forge.game.ability.AbilityFactory.getAbility(card, svar);
            sa.setActivatingPlayer(opp);
            game.getStack().add(sa);
            if (game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); }
        }

        /**
         * Reanimate's effect on the stack as an activated ability of the card: a spell cannot be put on the stack from here
         * (it is not moved to the stack zone), and the ability, not the card, is what the AI looks at.
         */
        void opponentReanimates() {
            final Card card = bf("Reanimate", opp);
            final SpellAbility sa = forge.game.ability.AbilityFactory.getAbility(
                    "AB$ ChangeZone | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | GainControl$ True | ValidTgts$ Creature | ChangeNum$ 1", card);
            // an ability with no legal target is not put on the stack
            sa.getTargets().add(addCardToZone("Grizzly Bears", opp, ZoneType.Graveyard));
            sa.setActivatingPlayer(opp);
            game.getStack().add(sa);
            if (game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); }
        }

        /** An opponent's ability, written as a script, on the stack with a player already chosen as its target. */
        void opponentStacksAbilityTargeting(final String abilityScript, final Player target) {
            final Card card = bf("Grizzly Bears", opp);
            final SpellAbility sa = forge.game.ability.AbilityFactory.getAbility(abilityScript, card);
            sa.getTargets().add(target);
            sa.setActivatingPlayer(opp);
            game.getStack().add(sa);
            if (game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); }
        }

        /** A creature of the player that died this turn (it entered the graveyard from the battlefield, as Thrilling Encore wants). */
        void creatureDiesThisTurn(final Player p) {
            game.getAction().moveToGraveyard(bf("Grizzly Bears", p), null);
        }

        /** An opponent's ability, written as the script of an activated ability, on the stack (host: a vanilla creature). */
        void opponentStacksAbility(final String abilityScript) {
            final Card card = bf("Grizzly Bears", opp);
            final SpellAbility sa = forge.game.ability.AbilityFactory.getAbility(abilityScript, card);
            sa.setActivatingPlayer(opp);
            game.getStack().add(sa);
            if (game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); }
        }

        /** Asmodeus the Archfiend with mana for both abilities, a full library, cards exiled with it and cards exiled by something else. */
        void asmodeusSetup(final int life, final int exiledWithIt, final int exiledByOthers) {
            ai.setLife(life, null);
            bf("Swamp", 4, ai);
            lib("Grizzly Bears", 20, ai);
            final Card asmodeus = bf("Asmodeus the Archfiend", ai);
            for (int i = 0; i < exiledWithIt; i++) {
                // as the game does it: the card knows what exiled it and the exiler knows its cards ("ExiledWithSource" needs both)
                final Card exiled = exile("Grizzly Bears", ai);
                exiled.setExiledWith(asmodeus);
                asmodeus.addExiledCard(exiled);
            }
            for (int i = 0; i < exiledByOthers; i++) { exile("Grizzly Bears", ai); }
        }

        /** Whether the AI's guard for one of Asmodeus's abilities (the draw of seven, the return that costs life) refuses it. */
        boolean asmodeusRefuses(final ApiType api) {
            final Card asmodeus = ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Asmodeus the Archfiend")).findFirst().get();
            final SpellAbility sa = asmodeus.getSpellAbilities().stream().filter(a -> a.getApi() == api).findFirst().get();
            return api == ApiType.Draw
                    ? forge.ai.ability.DrawAi.drawsIntoExile(ai, sa)
                    : forge.ai.ability.ChangeZoneAllAi.losesLifePerReturnedCard(ai, sa, asmodeus, ZoneType.Exile);
        }

        /** Plenty of mana of every colour for the AI. */
        void richMana() { for (final String l : new String[] { "Plains", "Island", "Swamp", "Mountain", "Forest" }) { bf(l, 3, ai); } }
        void counters(final Card c, final CounterEnumType t, final int n) { c.setCounters(t, n); }

        /** Evaluate a trigger without depending on AiController's convenience wrapper. */
        boolean shouldRunAiTrigger(final SpellAbility sa, final boolean mandatory) {
            if (sa instanceof forge.game.trigger.WrappedAbility) {
                return shouldRunAiTrigger(((forge.game.trigger.WrappedAbility) sa).getWrappedAbility(), mandatory);
            }
            if (sa.getApi() != null) {
                return SpellApiToAi.Converter.get(sa).doTrigger(ai, sa, mandatory);
            }
            return sa.getPayCosts().isFree() && !sa.usesTargeting();
        }

        /** Find a trigger's executable ability, unwrapping it the same way the AI trigger evaluator does. */
        SpellAbility triggerAbility(final Card card, final String execute) {
            final SpellAbility ability = card.getTriggers().stream()
                    .filter(t -> execute.equals(t.getMapParams().get("Execute")))
                    .map(t -> t.ensureAbility()).findFirst().orElse(null);
            return ability instanceof forge.game.trigger.WrappedAbility
                    ? ((forge.game.trigger.WrappedAbility) ability).getWrappedAbility() : ability;
        }

        AiController controller() { gates++; return ((PlayerControllerAi) ai.getController()).getAi(); }

        List<SpellAbility> plays() {
            decisions++;
            final List<SpellAbility> l = controller().chooseSpellAbilityToPlay();
            return l == null ? new ArrayList<SpellAbility>() : l;
        }
        SpellAbility playOf(final String card) {
            for (final SpellAbility sa : plays()) {
                if (sa.getHostCard() != null && card.equals(sa.getHostCard().getName())) { return sa; }
            }
            return null;
        }
        boolean plays(final String card) { return playOf(card) != null; }
        SpellAbility first() { final List<SpellAbility> l = plays(); return l.isEmpty() ? null : l.get(0); }
        Card target(final SpellAbility sa) {
            return sa != null && sa.usesTargeting() ? sa.getTargets().getFirstTargetedCard() : null;
        }
        SpellAbility tokenAbility(final String card) {
            for (final SpellAbility sa : plays()) {
                if (sa.getHostCard() != null && card.equals(sa.getHostCard().getName()) && sa.getApi() == ApiType.Token) {
                    return sa;
                }
            }
            return null;
        }
        /** The land drops the AI would make, best first. */
        List<Card> landPlays() {
            final List<Card> out = new ArrayList<>();
            for (final SpellAbility sa : plays()) { // a land drop comes back as a play whose host is a land in hand
                if (sa.getHostCard() != null && sa.getHostCard().isLand() && sa.getHostCard().isInZone(ZoneType.Hand)) { out.add(sa.getHostCard()); }
            }
            return out;
        }
        /** What the heuristics think of each ability of the card (in play or in hand): why a play was left out. */
        String why(final String card) {
            final StringBuilder sb = new StringBuilder(" | sorcery=" + ai.canCastSorcery() + " phase=" + game.getPhaseHandler().getPhase()
                    + " turn=" + game.getPhaseHandler().getPlayerTurn() + " ai=" + ai + " mana=" + ComputerUtilMana.getAvailableManaEstimate(ai)
                    + " | heuristics:");
            for (final ZoneType z : new ZoneType[] { ZoneType.Battlefield, ZoneType.Hand }) {
                for (final Card k : ai.getCardsIn(z)) {
                    if (!card.equals(k.getName())) { continue; }
                    if (z == ZoneType.Hand) { // what the enter-the-battlefield check makes of it, and of each "as it enters" choice
                        try {
                            final SpellAbility main = k.getFirstSpellAbility();
                            main.setActivatingPlayer(ai);
                            sb.append(" [etbCheck=").append(controller().checkETBEffects(k, main, null));
                            for (final forge.game.replacement.ReplacementEffect re : k.getReplacementEffects()) {
                                final SpellAbility ex = re.getOverridingAbility();
                                if (ex != null) { sb.append(" replacement:").append(ex.getApi()).append("=").append(shouldRunAiTrigger(ex.copy(ai), false))
                                        .append(" decision=").append(SpellApiToAi.Converter.get(ex).doTriggerNoCostWithSubs(ai, ex.copy(ai), false))
                                        .append(" opposing permanents with an activated ability=").append(CardLists.getValidCards(
                                                ai.getOpponents().getCardsIn(ZoneType.Battlefield), "Card.OppCtrl+hasNonManaActivatedAbility", ai, k, ex)); }
                            }
                            for (final forge.game.trigger.Trigger tr : k.getTriggers()) { // each enter-the-battlefield trigger, one ability of its chain at a time
                                if (tr.getMode() != forge.game.trigger.TriggerType.ChangesZone || !"Battlefield".equals(tr.getParam("Destination"))) { continue; }
                                sb.append(" trigger(stack=").append(game.getStack().size()).append("):");
                                for (SpellAbility ex = tr.ensureAbility().copy(ai); ex != null; ex = ex.getSubAbility()) {
                                    sb.append(' ').append(ex.getApi()).append('=').append(shouldRunAiTrigger(ex, false));
                                }
                            }
                            sb.append(']');
                        } catch (final RuntimeException e) { sb.append(" [etbCheck threw ").append(e).append(']'); }
                    }
                    for (final SpellAbility sa : k.getSpellAbilities()) {
                        try {
                            sa.setActivatingPlayer(ai);
                            sb.append(" [").append(z).append(' ').append(sa.getApi()).append(" -> ").append(controller().canPlaySa(sa))
                                    .append(" real=").append(SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa)).append(" payable=").append(ComputerUtilCost.canPayCost(sa, ai, false)).append(" failedBefore=").append(controller().hasFailedToCast(sa)).append(']');
                        } catch (final RuntimeException e) { sb.append(" [").append(sa.getApi()).append(" threw ").append(e).append(']'); }
                    }
                }
            }
            return sb.toString();
        }
        /** Attackers the AI would declare now, in the declare attackers step of its own turn as in a game. */
        List<Card> attackers() {
            if (!game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS, ai)) {
                // AiController.declareAttackers commits the land creatures only in this step: from MAIN1 a scenario skips that
                // path, and "Dryad Arbor stays home" passed while the Arbor still went into Lyra Dawnbringer (#12927)
                throw new AssertionError("c.attackers() outside the declare attackers step of the AI's turn (phase "
                        + game.getPhaseHandler().getPhase() + "): use \"COMBAT_DECLARE_ATTACKERS\" with aiTurn = true");
            }
            final Combat combat = new Combat(ai);
            ctl().declareAttackers(ai, combat);
            return new ArrayList<Card>(combat.getAttackers());
        }
        /** Blockers the AI would assign against the given attackers of the opponent. */
        List<Card> blockers(final Card... attackers) {
            decisions++;
            final Combat combat = new Combat(opp);
            for (final Card a : attackers) { combat.addAttacker(a, ai); }
            game.getPhaseHandler().setCombat(combat);
            new AiBlockController(ai, false).assignBlockersForCombat(combat);
            return new ArrayList<Card>(combat.getAllBlockers());
        }
        /** The player puts a spell with the given target(s) on the stack, for the AI to respond to. */
        void stack(final Player owner, final String name, final GameObject... targets) {
            final SpellAbility sa = hand(name, owner).getFirstSpellAbility();
            sa.setActivatingPlayer(owner);
            for (final GameObject t : targets) { sa.getTargets().add(t); }
            game.getStack().add(sa);
        }
        /** Like {@link #stack}, but the card really is in the stack zone, as when it is cast (Reprieve targets the cards there). */
        void castOnStack(final Player owner, final String name, final GameObject... targets) {
            final Card card = hand(name, owner);
            final SpellAbility sa = card.getFirstSpellAbility();
            sa.setActivatingPlayer(owner);
            sa.setHostCard(game.getAction().moveToStack(card, sa));
            for (final GameObject t : targets) { sa.getTargets().add(t); }
            game.getStack().add(sa);
        }
        /** Plays and resolves an ability the AI chose (costs paid, stack emptied). */
        void resolve(final SpellAbility sa) {
            ComputerUtil.playStack(sa, ai, game);
            resolveAll();
        }

        /** Cast Overlord using its real Impending alternative cost, then restore the scenario's phase/turn. */
        Card impendingOverlord() {
            final PhaseType previousPhase = game.getPhaseHandler().getPhase();
            final Player previousTurn = game.getPhaseHandler().getPlayerTurn();
            game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);

            final Card spell = hand("Overlord of the Balemurk", ai);
            SpellAbility impending = null;
            for (final SpellAbility sa : spell.getSpellAbilities()) {
                if (sa.isSpell() && sa.isImpending()) {
                    impending = sa;
                    break;
                }
            }
            if (impending == null) {
                throw new AssertionError("Overlord has no Impending spell ability");
            }

            impending.setActivatingPlayer(ai);
            try {
                if (!ComputerUtil.playStack(impending, ai, game)) {
                    throw new AssertionError("Could not cast Overlord using its Impending cost");
                }
                resolveAll();
            } finally {
                game.getPhaseHandler().devModeSet(previousPhase, previousTurn);
            }

            for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
                if ("Overlord of the Balemurk".equals(c.getName())) {
                    if (c.getCastSA() == null || !c.getCastSA().isImpending() || c.isCreature()
                            || c.getCounters(CounterEnumType.TIME) != 5) {
                        throw new AssertionError("Overlord did not enter as an impending noncreature: " + c);
                    }
                    return c;
                }
            }
            throw new AssertionError("Impending Overlord did not enter the battlefield");
        }

        /** Resolves the stack until nothing is left, putting triggered abilities (enter-the-battlefield ...) on it as the real game does. */
        final StringBuilder trace = new StringBuilder();
        void resolveAll() {
            for (int i = 0; i < 50; i++) {
                game.getStack().addAllTriggeredAbilitiesToStack();
                if (game.getStack().isEmpty()) { return; }
                final SpellAbility top = game.getStack().peekAbility();
                // only an ability of the AI that resolves, or one that lets it pay "unless", asks its controller for choices (a target, a card, a payment)
                if (ai.equals(top.getActivatingPlayer()) || top.hasParam("UnlessCost")) { decisions++; }
                trace.append(" [resolving ").append(top).append(top.usesTargeting() ? " -> " + top.getTargets() : "").append(']');
                game.getStack().resolveStack();
                game.getAction().checkStateEffects(true); // lethal damage kills, as it does between two priority passes
            }
        }
        /** The player gets the effect of a spell for free (protection, hexproof ...). */
        void effect(final Player owner, final String name) {
            bf("Plains", 3, owner); // the effect is paid for like any spell, and the player has no mana of its own ({2}{W} for Teferi's Protection)
            final SpellAbility sa = hand(name, owner).getFirstSpellAbility();
            sa.setActivatingPlayer(owner);
            if (!ComputerUtil.playNoStack(owner, sa, game, true)) {
                throw new IllegalStateException("setup: the effect of " + name + " could not be played (cost not payable?)");
            }
            if (name.equals("Teferi's Protection") && !owner.hasKeyword("Protection from everything")) {
                throw new IllegalStateException("setup: " + name + " resolved but the player has no protection, keywords=" + owner.getKeywords());
            }
        }
    }

    // ------------------------------------------------------------------------------------------ factories

    private static Scenario play(final String id, final String t, final Fid f, final String ph, final boolean aiTurn,
                                 final String card, final Setup s) {
        return new Scenario(id, t + " (should play " + card + ")", f, ph, aiTurn, s,
                c -> c.plays(card) ? null : "AI did not play/activate " + card + c.why(card));
    }

    /** The equip ability of the Equipment the AI controls, ready to be judged. */
    private static SpellAbility equipOf(final Ctx c, final String name) {
        for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
            if (name.equals(k.getName())) {
                return equipOf(c, k);
            }
        }
        throw new IllegalStateException(name + " has no equip ability in play");
    }

    private static SpellAbility equipOf(final Ctx c, final Card gear) {
        for (final SpellAbility sa : gear.getSpellAbilities()) {
            if (sa.isEquip()) {
                sa.setActivatingPlayer(c.ai);
                return sa;
            }
        }
        throw new IllegalStateException(gear + " has no equip ability");
    }

    /** Pay for and resolve a real equip activation, so its per-turn count is recorded by the normal game path. */
    private static void equipTo(final Ctx c, final Card gear, final SpellAbility equip, final Card creature) {
        equip.setActivatingPlayer(c.ai);
        equip.resetTargets();
        equip.getTargets().add(creature);
        if (!equip.isTargetNumberValid() || !ComputerUtil.handlePlayingSpellAbility(c.ai, equip, null)) {
            throw new AssertionError("setup: could not activate " + gear + " to equip " + creature);
        }
        c.resolveAll();
        if (gear.getEquipping() != creature) {
            throw new AssertionError("setup: " + gear + " did not equip " + creature + c.trace);
        }
    }

    private static Scenario noPlay(final String id, final String t, final Fid f, final String ph, final boolean aiTurn,
                                   final String card, final Setup s) {
        return new Scenario(id, t + " (should NOT play " + card + ")", f, ph, aiTurn, s,
                c -> c.plays(card) ? "AI played/activated " + card + ": " + c.plays() : null);
    }

    /**
     * Thought-Knot Seer is cast and resolves through the game (the AI picks the player, then the card out of the opponent's hand).
     * The opponent's key card list is Eladamri, Serra's Emissary, Iona, Champion of Rhonas, in this order; the AI's own list holds
     * Birds of Paradise when {@code aiKeyCards}: it must not decide what the AI takes from their hand.
     */
    private static Scenario tksKeyCards(final String id, final String title, final String expectedExiled, final boolean aiKeyCards,
                                        final Setup hand) {
        return new Scenario(id, title, Fid.EXACT, "MAIN1", true,
                c -> {
                    if (c.opp.getRegisteredPlayer() == null || c.opp.getRegisteredPlayer().getDeck() == null
                            || c.ai.getRegisteredPlayer() == null || c.ai.getRegisteredPlayer().getDeck() == null) {
                        throw new SkipException("the test game has no registered decks to hold key cards");
                    }
                    if (c.ai.getRegisteredPlayer().getDeck() == c.opp.getRegisteredPlayer().getDeck()) {
                        throw new SkipException("both players share one Deck: a key card list set for one is the list of both");
                    }
                    // getKeyCards() hands out a copy: the list is filled through addKeyCard, in the order the player wants them answered
                    for (final String key : new String[] { "Eladamri, Korvecdal", "Serra's Emissary", "Iona, Shield of Emeria", "Champion of Rhonas" }) {
                        c.opp.getRegisteredPlayer().getDeck().addKeyCard(key);
                    }
                    if (aiKeyCards) { c.ai.getRegisteredPlayer().getDeck().addKeyCard("Birds of Paradise"); }
                    c.bf("Wastes", 4, c.ai);
                    hand.run(c);
                    final SpellAbility cast = c.hand("Thought-Knot Seer", c.ai).getFirstSpellAbility();
                    cast.setActivatingPlayer(c.ai);
                    if (!ComputerUtil.playStack(cast, c.ai, c.game)) {
                        throw new AssertionError("Thought-Knot Seer could not be cast in the regression setup");
                    }
                    c.resolveAll();
                },
                c -> c.opp.getCardsIn(ZoneType.Exile).anyMatch(card -> expectedExiled.equals(card.getName()))
                        ? null : "Thought-Knot Seer exiled " + c.opp.getCardsIn(ZoneType.Exile) + " instead of " + expectedExiled
                        + "; remaining hand=" + c.opp.getCardsIn(ZoneType.Hand));
    }

    /**
     * The AI draws a card and the trigger of Smothering Tithe is put on the stack. A scenario that has no trigger to answer proves
     * nothing (no Treasure is made then either), so it says so instead of passing.
     */
    private static String drawIntoTithe(final Ctx c) {
        c.ai.drawCards(1);
        c.game.getTriggerHandler().runWaitingTriggers();
        c.game.getStack().addAllTriggeredAbilitiesToStack();
        return c.game.getStack().isEmpty() ? "setup: the Smothering Tithe trigger never reached the stack" : null;
    }

    /**
     * Peace in Our Time's beginning-of-combat trigger is dispatched through the trigger handler. If the AI declines the
     * optional draw, Forge does not put that trigger ability onto the stack, so the trigger activation is checked separately.
     * @return null when the trigger fired and the AI drew (or declined to draw) as expected
     */
    private static String peaceTrigger(final Ctx c, final boolean shouldDraw) {
        if (c.game.getCombat() != null && !c.game.getCombat().getAttackers().isEmpty()) {
            return "setup: the beginning-of-combat choice must be made before attackers are declared";
        }
        final Card peace = c.ai.getGame().getCardsIn(ZoneType.Battlefield).stream()
                .filter(k -> k.getName().equals("Peace in Our Time")).findFirst().orElseThrow();
        final int hand = c.ai.getCardsIn(ZoneType.Hand).size();
        final int counters = peace.getCounters(CounterEnumType.PEACE);
        final forge.game.trigger.Trigger beginCombat = peace.getTriggers().stream()
                .filter(t -> t.getMode() == forge.game.trigger.TriggerType.Phase && "BeginCombat".equals(t.getParam("Phase")))
                .findFirst().orElseThrow();
        beginCombat.ensureAbility();
        final int triggerRuns = beginCombat.getActivationsThisTurn();
        c.decisions++; // resolveAll orders the queued optional trigger through PlayerControllerAi, even when it declines it
        c.game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.Phase, AbilityKey.mapFromPlayer(c.ai), false);
        if (beginCombat.getActivationsThisTurn() == triggerRuns) {
            return "setup: the beginning-of-combat trigger did not fire";
        }
        c.resolveAll();
        final boolean drew = c.ai.getCardsIn(ZoneType.Hand).size() > hand;
        final boolean counted = peace.getCounters(CounterEnumType.PEACE) > counters;
        if (drew != counted) {
            return "the card and the peace counter went together wrongly: drew=" + drew + " counter=" + counted;
        }
        if (drew == shouldDraw) {
            return null;
        }
        return shouldDraw ? "declined the card although the attack it gives up is small or the counter wins" : "took the card" + c.trace;
    }

    /**
     * The only mana source of the player is a Mishra's Factory: its own mana ability has to be chosen to animate it,
     * and the creature that results is tapped, so it can neither attack nor block.
     * @return null when the forecast shows exactly that
     */
    private static String factoryPaysForItself(final Ctx c, final Player owner) {
        final Card factory = owner.getCardsIn(ZoneType.Battlefield).stream()
                .filter(k -> "Mishra's Factory".equals(k.getName())).findFirst().orElseThrow();
        final SpellAbility animate = animateAbility(factory);
        animate.setActivatingPlayer(owner);
        final List<SpellAbility> payment = ComputerUtilMana.getManaAbilitiesToPayWithHost(
                ComputerUtilMana.calculateManaCost(animate.getPayCosts(), animate, owner, true, 0, false),
                animate, owner, false, new CardCollection(), null, new CardCollection(), new CardCollection(), 0);
        if (payment == null || payment.size() != 1 || !payment.get(0).isManaAbility()
                || payment.get(0).getHostCard() != factory) {
            return "the Factory's own mana ability was not selected to pay: " + payment;
        }
        final Card projected = AiAttackController.getPotentialCombatCreatures(owner).stream()
                .filter(k -> k.isCreature() && "Mishra's Factory".equals(k.getName())).findFirst().orElse(null);
        if (projected == null) {
            return "the animated Factory is missing from the forecast";
        }
        final Player enemy = owner.getWeakestOpponent();
        if (!projected.isTapped() || CombatUtil.canAttack(projected, enemy) || CombatUtil.canBlock(projected)) {
            return "a Factory that paid for itself must not be able to attack or block";
        }
        return null;
    }

    private static SpellAbility animateAbility(final Card card) {
        for (final SpellAbility sa : card.getSpellAbilities()) {
            if (sa.getApi() == ApiType.Animate) {
                return sa;
            }
        }
        throw new AssertionError(card + " has no animate ability");
    }

    private static boolean hasTreasure(final Ctx c) {
        // the token is called "Treasure Token": its subtype is what says it is one
        return c.opp.getCardsIn(ZoneType.Battlefield).anyMatch(k -> k.getType().hasSubtype("Treasure"));
    }

    /** The card is played and aimed at the wanted target. */
    private static Scenario aimed(final String id, final String t, final Fid f, final String ph, final boolean aiTurn,
                                  final String card, final String wanted, final Setup s) {
        return new Scenario(id, t + " (" + card + " should target " + wanted + ")", f, ph, aiTurn, s, c -> {
            final SpellAbility sa = c.playOf(card);
            if (sa == null) { return "AI did not play " + card + c.why(card); }
            final Card got = c.target(sa);
            return got != null && wanted.equals(got.getName()) ? null : card + " targeted " + got;
        });
    }

    /** The ability is activated: richMana, host in play, a target for everything. */
    private static Scenario activates(final String id, final String t, final String host, final Setup extra) {
        return new Scenario(id, t + " (should activate " + host + ")", Fid.APPROX, "MAIN1", true, c -> {
            c.richMana(); c.bf(host, c.ai); c.bf("Grizzly Bears", c.opp); c.bf("Sol Ring", c.opp);
            if (extra != null) { extra.run(c); }
        }, c -> c.plays(host) ? null : "AI never activated " + host + c.why(host));
    }

    private AiPlayDecision freeCast(final Ctx c, final String name) {
        final Card k = addCardToZone(name, c.ai, ZoneType.Exile);
        final SpellAbility sa = k.getFirstSpellAbility().copyWithNoManaCost();
        sa.setActivatingPlayer(c.ai);
        return c.controller().canPlaySa(sa);
    }

    private static Scenario skip(final String id, final String t, final String why) {
        return new Scenario(id, t, Fid.SMOKE, "MAIN1", true, c -> { }, c -> { throw new SkipException(why); });
    }

    // ------------------------------------------------------------------------------------------ scenarios

    /** Casts the Machine God's Effigy for the AI, lets it resolve, and checks what it became (the name of the copied card, or its own). */
    private String effigyBecame(final Ctx c, final String expected) {
        final Card effigy = c.hand("Machine God's Effigy", c.ai);
        final SpellAbility sa = effigy.getFirstSpellAbility();
        sa.setActivatingPlayer(c.ai);
        c.resolve(sa);
        final Card now = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getId() == effigy.getId()).findFirst()
                .orElse(c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals(expected)).findFirst().orElse(null));
        if (now == null) { return "the Effigy is not on the battlefield" + c.trace; }
        final boolean named = now.getName().equals(expected);
        final boolean noCreature = !now.isCreature() && now.isArtifact();
        return named && (noCreature || expected.startsWith("Machine")) ? null
                : "the Effigy became " + now.getName() + (now.isCreature() ? " (a creature)" : "") + ", expected " + expected + c.trace;
    }

    private List<Scenario> scenarios() {
        final List<Scenario> l = new ArrayList<>();
        final String M1 = "MAIN1";

        // ---------------- AI doesn't cast ...
        l.add(play("4261", "name-a-card lock piece against a Sol Ring", Fid.EXACT, "MAIN2", true, "Pithing Needle",
                c -> { c.bf("Plains", c.ai); c.hand("Pithing Needle", c.ai); c.counters(c.bf("Wrenn and Six", c.opp), CounterEnumType.LOYALTY, 3); /* (bf() adds no loyalty and the walker would die) a planeswalker is what the AI Needles for sure; a plain activated ability is only a 5% roll, and a mana ability (Sol Ring) is exempt */ }));
        l.add(play("4279", "Solitary Confinement at low life with two other cards (the discard for its upkeep)", Fid.EXACT, "MAIN2", true, "Solitary Confinement",
                c -> { c.ai.setLife(5, null); c.bf("Plains", 3, c.ai); c.hand("Solitary Confinement", c.ai); c.hand("Grizzly Bears", c.ai); c.hand("Wurmcoil Engine", c.ai); /* uncastable with Plains only: discard fodder */ c.bf("Grizzly Bears", c.opp); }));
        l.add(noPlay("4279", "Solitary Confinement at full life: no reason to skip its own draw step", Fid.EXACT, "MAIN2", true, "Solitary Confinement",
                c -> { c.bf("Plains", 3, c.ai); c.hand("Solitary Confinement", c.ai); c.hand("Grizzly Bears", c.ai); c.hand("Wurmcoil Engine", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(play("4279", "Forge Anew with an equipment in play", Fid.APPROX, "MAIN2", true, "Forge Anew",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Forge Anew", c.ai); c.gy("Bonesplitter", c.ai); /* its enter trigger needs an Equipment in the graveyard */ c.bf("Grizzly Bears", c.ai); }));
        l.add(play("4279", "Springleaf Drum with a creature to tap", Fid.EXACT, "MAIN2", true, "Springleaf Drum",
                c -> { c.bf("Forest", 2, c.ai); c.hand("Springleaf Drum", c.ai); c.bf("Grizzly Bears", c.ai); }));
        l.add(play("4302", "Unmoored Ego against a full hand", Fid.EXACT, M1, true, "Unmoored Ego",
                c -> { c.bf("Island", c.ai); c.bf("Swamp", 2, c.ai); /* {1}{U}{B} */ c.hand("Unmoored Ego", c.ai); c.hand("Lightning Bolt", c.opp); c.hand("Lightning Bolt", c.opp); }));
        l.add(new Scenario("4326", "bounce land with a single land in play (should play Azorius Chancery)", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", c.ai); c.hand("Azorius Chancery", c.ai); },
                c -> c.landPlays().stream().anyMatch(k -> k.getName().equals("Azorius Chancery")) ? null : "Chancery not chosen as land drop"));
        l.add(play("4359", "suspending Restore Balance with one land", Fid.EXACT, "MAIN2", true, "Restore Balance",
                c -> { c.bf("Plains", c.ai); c.hand("Restore Balance", c.ai); c.bf("Grizzly Bears", c.opp); c.bf("Grizzly Bears", c.opp); }));
        l.add(play("4464", "protection trick against a burn spell aimed at the AI's creature", Fid.APPROX, M1, false, "Gods Willing",
                c -> { c.bf("Plains", c.ai); c.hand("Gods Willing", c.ai); final Card birds = c.bf("Birds of Paradise", c.ai); /* Serra Angel (4 toughness) survives a Bolt, so nothing to save */ c.stack(c.opp, "Lightning Bolt", birds); }));
        l.add(play("5897", "Invert Polarity against a burn spell", Fid.APPROX, M1, false, "Invert Polarity",
                c -> { c.richMana(); c.hand("Invert Polarity", c.ai); c.stack(c.opp, "Serra Angel"); /* the report: a spell worth 3+ mana (a Bolt is not) */ }));
        l.add(play("7626", "Titan's Presence with a colorless creature to reveal", Fid.APPROX, M1, true, "Titan's Presence",
                c -> { c.bf("Forest", 3, c.ai); c.hand("Titan's Presence", c.ai); c.hand("Wurmcoil Engine", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(new Scenario("4113", "cascaded/free Glimpse of Tomorrow is resolved (not just exiled) with only lands in play", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); c.bf("Forest", 2, c.ai); c.lib("Grizzly Bears", c.ai); c.lib("Serra Angel", c.ai); c.lib("Wurmcoil Engine", c.ai); },
                c -> { // the cascade offers the exiled card for free: the AI's answer to "cast it without paying its mana cost?"
                    final Card g = addCardToZone("Glimpse of Tomorrow", c.ai, ZoneType.Exile);
                    final SpellAbility sa = g.getFirstSpellAbility().copyWithNoManaCost();
                    sa.setActivatingPlayer(c.ai);
                    final AiPlayDecision d = c.controller().canPlaySa(sa);
                    return d == AiPlayDecision.WillPlay ? null : "AI would not cast the cascaded Glimpse of Tomorrow: " + d;
                }));
        l.add(play("4210", "Violent Outburst with no creature to attack", Fid.APPROX, M1, true, "Violent Outburst",
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Forest", c.ai); /* {1}{R}{G} */ c.hand("Violent Outburst", c.ai); c.lib("Lightning Bolt", c.ai); c.lib("Mountain", c.ai); }));
        // the report: a Living End deck casts it for the cascade, once the graveyard is ready (ComboPlan decides, see massReanimationRuling)
        l.add(play("4210", "Living End deck, five creatures in the graveyard, no creature to pump", Fid.APPROX, M1, true, "Violent Outburst",
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Forest", c.ai); c.hand("Violent Outburst", c.ai); c.lib("Living End", c.ai); c.lib("Lightning Bolt", c.ai);
                    for (int i = 0; i < 5; i++) { c.gy("Grizzly Bears", c.ai); } }));
        l.add(noPlay("4210", "Living End deck, empty graveyard: the cascade would waste the payoff", Fid.APPROX, M1, true, "Violent Outburst",
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Forest", c.ai); c.hand("Violent Outburst", c.ai); c.lib("Living End", c.ai); c.lib("Lightning Bolt", c.ai); }));
        // #4389: cascading into Living End with a full board kills the AI's own creatures and returns the opponent's best ones
        l.add(noPlay("4389", "Living End deck, graveyard ready but five creatures on the battlefield: no cascade spell", Fid.APPROX, M1, true, "Violent Outburst",
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Forest", c.ai); c.hand("Violent Outburst", c.ai); c.lib("Living End", c.ai); c.lib("Lightning Bolt", c.ai);
                    for (int i = 0; i < 5; i++) { c.gy("Grizzly Bears", c.ai); c.bf("Grizzly Bears", c.ai); } c.gy("Serra Angel", c.opp); }));
        l.add(new Scenario("4389", "cascaded Living End with five creatures on the battlefield and the opponent's angels in the graveyard is not cast", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); for (int i = 0; i < 5; i++) { c.bf("Grizzly Bears", c.ai); } c.gy("Grizzly Bears", c.ai);
                    c.gy("Serra Angel", c.opp); c.gy("Serra Angel", c.opp); c.gy("Wurmcoil Engine", c.opp); },
                c -> {
                    final AiPlayDecision d = freeCast(c, "Living End");
                    return d != AiPlayDecision.WillPlay ? null : "AI cast the cascaded Living End and sacrificed its " + c.ai.getCreaturesInPlay().size() + " creatures";
                }));
        l.add(new Scenario("4389", "control: cascaded Living End with an empty battlefield and a full graveyard is cast", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); for (int i = 0; i < 4; i++) { c.gy("Serra Angel", c.ai); } c.gy("Grizzly Bears", c.opp); },
                c -> {
                    final AiPlayDecision d = freeCast(c, "Living End");
                    return d == AiPlayDecision.WillPlay ? null : "AI would not cast the cascaded Living End: " + d;
                }));
        // re-equipping the creature an Equipment is already on is idle: a "becomes attached" trigger alone is no combo
        l.add(noPlay("FMC-equip0", "Lightning Greaves stays put when only a Bramble Elemental trigger could use the re-equip", Fid.APPROX, M1, true, "Lightning Greaves",
                c -> { final Card g = c.bf("Lightning Greaves", c.ai); final Card b = c.bf("Grizzly Bears", c.ai); g.attachToEntity(b, null);
                    c.bf("Bramble Elemental", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(play("4215", "Collected Company at the opponent's end step", Fid.EXACT, "END_OF_TURN", false, "Collected Company",
                c -> { c.bf("Forest", 4, c.ai); c.hand("Collected Company", c.ai); for (int i = 0; i < 6; i++) { c.lib("Grizzly Bears", c.ai); } }));
        l.add(play("4352", "Adventure side while the main spell is castable too", Fid.APPROX, M1, true, "Bonecrusher Giant",
                c -> { c.bf("Mountain", 3, c.ai); c.hand("Bonecrusher Giant", c.ai); c.hand("Goblin Guide", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(play("6015", "Skullcrack against a player at 20 life", Fid.EXACT, "MAIN2", true, "Skullcrack",
                c -> { c.bf("Mountain", 2, c.ai); c.hand("Skullcrack", c.ai); }));
        l.add(play("6601", "Boltwave against a player at 20 life with creatures", Fid.EXACT, "MAIN2", true, "Boltwave",
                c -> { c.bf("Mountain", 3, c.ai); c.hand("Boltwave", c.ai); c.bf("Grizzly Bears", c.opp); c.bf("Grizzly Bears", c.opp); }));
        l.add(new Scenario("6617-lava-spike", "Lava Spike is cast before combat to trigger Monastery Swiftspear's Prowess", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); c.bf("Monastery Swiftspear", c.ai); c.hand("Lava Spike", c.ai); },
                c -> c.plays("Lava Spike") ? null
                        : "AI deferred Lava Spike instead of triggering Prowess before its predicted attack" + c.why("Lava Spike")));
        l.add(new Scenario("6617-skullcrack", "Skullcrack's nested damage effect is cast before a Prowess attack", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); c.bf("Monastery Swiftspear", c.ai); c.hand("Skullcrack", c.ai); },
                c -> c.plays("Skullcrack") ? null
                        : "AI deferred Skullcrack instead of triggering Prowess before its predicted attack" + c.why("Skullcrack")));

        // ---------------- the same name chosen by several copies
        l.add(new Scenario("12801", "a second Meddling Mage names a different card than the first", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Birds of Paradise", c.opp); c.bf("Elvish Mystic", c.opp); c.bf("Llanowar Elves", c.opp);
                    c.bf("Meddling Mage", c.ai).setNamedCards(Arrays.asList("Birds of Paradise"));
                },
                c -> {
                    final Card second = c.bf("Meddling Mage", c.ai);
                    final SpellAbility naming = second.getReplacementEffects().get(0).getOverridingAbility();
                    naming.setActivatingPlayer(c.ai);
                    final String name = ((PlayerControllerAi) c.ai.getController()).chooseCardName(naming, f -> true, "Card.nonLand", "");
                    return "Birds of Paradise".equals(name) ? "named Birds of Paradise again" : null;
                }));
        // Meddling Mage names the opponent's key cards in the order of the list, skipping one that is already in play
        for (final boolean firstInPlay : new boolean[] { false, true }) {
            l.add(new Scenario("meddling-mage-key-order", "Meddling Mage names the first key card" + (firstInPlay ? " that is not already in play" : ""),
                    Fid.EXACT, M1, true,
                    c -> {
                        if (c.opp.getRegisteredPlayer() == null || c.opp.getRegisteredPlayer().getDeck() == null) {
                            throw new SkipException("the test game has no registered deck to hold key cards");
                        }
                        // getKeyCards() hands out a copy: the list is filled through addKeyCard, in the order the player wants them answered
                        for (final String key : new String[] { "Eladamri, Korvecdal", "Serra's Emissary", "Iona, Shield of Emeria", "Champion of Rhonas" }) {
                            c.opp.getRegisteredPlayer().getDeck().addKeyCard(key);
                        }
                        if (firstInPlay) { c.bf("Eladamri, Korvecdal", c.opp); } else { c.hand("Eladamri, Korvecdal", c.opp); }
                        c.hand("Serra's Emissary", c.opp); c.hand("Iona, Shield of Emeria", c.opp); c.hand("Champion of Rhonas", c.opp);
                    },
                    c -> {
                        final Card mage = c.bf("Meddling Mage", c.ai);
                        final SpellAbility naming = mage.getReplacementEffects().get(0).getOverridingAbility();
                        naming.setActivatingPlayer(c.ai);
                        final String name = ((PlayerControllerAi) c.ai.getController()).chooseCardName(naming, f -> true, "Card.nonLand", "");
                        final String wanted = firstInPlay ? "Serra's Emissary" : "Eladamri, Korvecdal";
                        return wanted.equals(name) ? null : "named " + name + " instead of " + wanted;
                    }));
        }
        // Vampire Hexmage: "remove all counters" frees an impending permanent (Overlord of the Balemurk is no creature until the last time counter is gone)
        l.add(aimed("hexmage-impending-end-step", "Vampire Hexmage frees the impending Overlord at the opponent's end step", Fid.EXACT, "END_OF_TURN", false,
                "Vampire Hexmage", "Overlord of the Balemurk",
                c -> { c.bf("Swamp", 2, c.ai); c.impendingOverlord(); c.bf("Vampire Hexmage", c.ai); }));
        l.add(aimed("hexmage-impending-removal", "Vampire Hexmage frees Overlord in response to Disenchant", Fid.EXACT, "MAIN1", false,
                "Vampire Hexmage", "Overlord of the Balemurk",
                c -> { c.bf("Swamp", 2, c.ai); final Card overlord = c.impendingOverlord();
                    c.bf("Vampire Hexmage", c.ai); c.stack(c.opp, "Disenchant", overlord); }));
        l.add(aimed("hexmage-in-danger", "Vampire Hexmage frees Overlord before Hexmage is destroyed", Fid.EXACT, "MAIN1", false,
                "Vampire Hexmage", "Overlord of the Balemurk",
                c -> { c.bf("Swamp", 2, c.ai); c.impendingOverlord();
                    final Card hexmage = c.bf("Vampire Hexmage", c.ai); c.stack(c.opp, "Terror", hexmage); }));
        l.add(aimed("hexmage-haywire-mite", "Vampire Hexmage frees Overlord in response to Haywire Mite", Fid.EXACT, "MAIN1", false,
                "Vampire Hexmage", "Overlord of the Balemurk",
                c -> {
                    c.bf("Swamp", 2, c.ai);
                    final Card overlord = c.impendingOverlord();
                    c.bf("Vampire Hexmage", c.ai);
                    final Card mite = c.bf("Haywire Mite", c.opp);
                    SpellAbility exile = null;
                    for (final SpellAbility sa : mite.getSpellAbilities()) {
                        if (sa.getApi() == ApiType.ChangeZone && "Exile".equals(sa.getParam("Destination"))) {
                            exile = sa;
                            break;
                        }
                    }
                    if (exile == null) {
                        throw new AssertionError("Haywire Mite has no exile ability");
                    }
                    exile.setActivatingPlayer(c.opp);
                    if (!exile.canTarget(overlord)) {
                        throw new AssertionError("Haywire Mite cannot target impending Overlord");
                    }
                    exile.getTargets().add(overlord);
                    c.game.getStack().add(exile);
                }));
        l.add(noPlay("hexmage-idle", "Vampire Hexmage keeps itself while nothing threatens it and it is not the end of the opponent's turn", Fid.EXACT, "MAIN1", false, "Vampire Hexmage",
                c -> { c.bf("Swamp", 2, c.ai); c.impendingOverlord(); c.bf("Vampire Hexmage", c.ai); }));
        // Tavern Scoundrel + Krark, the Thumbless: winning the coin flip of Krark's trigger is winning a coin flip
        l.add(new Scenario("krark-tavern-scoundrel", "Krark's coin flip won: Tavern Scoundrel creates two Treasure tokens", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Krark, the Thumbless", c.ai);
                    c.bf("Tavern Scoundrel", c.ai);
                    c.bf("Edgar, King of Figaro", c.ai); // Two-Headed Coin: the first flip each turn is won, so the test is not random
                },
                c -> {
                    c.bf("Mountain", c.ai);
                    final Card bolt = c.hand("Lightning Bolt", c.ai);
                    final SpellAbility sa = bolt.getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    sa.getTargets().add(c.opp);
                    c.resolve(sa);
                    final long treasures = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> k.getName().startsWith("Treasure")).count();
                    return treasures == 2 ? null : "the flip was won but there are " + treasures + " Treasure tokens" + c.trace;
                }));
        l.add(new Scenario("5896", "a second Pithing Needle names a different card than the first", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Spellskite", c.opp); c.bf("Agatha's Soul Cauldron", c.opp); c.bf("Shalai, Voice of Plenty", c.opp);
                    c.bf("Pithing Needle", c.ai).setNamedCards(Arrays.asList("Shalai, Voice of Plenty"));
                },
                c -> {
                    final Card second = c.bf("Pithing Needle", c.ai);
                    final SpellAbility naming = second.getReplacementEffects().get(0).getOverridingAbility();
                    naming.setActivatingPlayer(c.ai);
                    final String name = ((PlayerControllerAi) c.ai.getController()).chooseCardName(naming, f -> true, "", "");
                    return "Shalai, Voice of Plenty".equals(name) ? "named Shalai, Voice of Plenty again" : null;
                }));

        // ---------------- AI casts ... wrongly
        l.add(new Scenario("3994", "burn at a creature it cannot kill (Lightning Bolt should not target Wurmcoil Engine)", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Wurmcoil Engine", c.opp); },
                c -> { final Card t = c.target(c.playOf("Lightning Bolt")); return t != null && t.getName().equals("Wurmcoil Engine") ? "Bolt aimed at Wurmcoil Engine" : null; }));
        l.add(noPlay("X0", "an {X} animate with no spare mana is paid with X=0 and repeated at every priority pass", Fid.EXACT, "DRAW", false, "Chimeric Staff",
                c -> { c.bf("Chimeric Staff", c.ai); c.bf("Grizzly Bears", c.opp); }));
        // a Gigantoplasm that copied an animated artifact is no creature: "{X}: base power and toughness X/X" changes nothing, yet X=0 was paid over and over
        l.add(noPlay("gigantoplasm-artifact-upkeep", "a Gigantoplasm copy that is a noncreature artifact does not pay X=0 in the upkeep", Fid.APPROX, "UPKEEP", true, "Gigantoplasm",
                c -> { c.bf("Island", 3, c.ai); noncreatureGigantoplasm(c); }));
        l.add(noPlay("gigantoplasm-artifact-main1", "a Gigantoplasm copy that is a noncreature artifact does not pay X=0 in main 1", Fid.APPROX, M1, true, "Gigantoplasm",
                c -> { c.bf("Island", 3, c.ai); noncreatureGigantoplasm(c); }));
        l.add(noPlay("gigantoplasm-artifact-no-mana", "a Gigantoplasm copy that is a noncreature artifact and has no mana does not pay X=0", Fid.APPROX, M1, true, "Gigantoplasm",
                c -> noncreatureGigantoplasm(c)));
        // the exception: a Vehicle is no creature either, but it is one once crewed, so the P/T comparison stays (Gigantoplasm's ability copied onto
        // Sky Skiff, 2/3). Asked of the AI controller, not of the guard: the heuristics' verdict, and the plays it offers
        l.add(new Scenario("gigantoplasm-vehicle-verdict", "the heuristics approve sizing up a noncreature Vehicle (2/3) with X=4", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); vehicleWithGigantoplasmAbility(c); },
                c -> { final AiPlayDecision d = c.controller().canPlaySa(animateAbilityOf(c, "Sky Skiff"));
                    return d == AiPlayDecision.WillPlay ? null : "the AI's verdict on X=4 for a 2/3 Vehicle is " + d + c.why("Sky Skiff"); }));
        l.add(new Scenario("gigantoplasm-vehicle-grows", "a noncreature Vehicle with Gigantoplasm's ability is sized up when X (4) beats its 2/3", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); vehicleWithGigantoplasmAbility(c); },
                c -> c.plays().stream().anyMatch(sa -> sa.getHostCard() != null && "Sky Skiff".equals(sa.getHostCard().getName()) && !sa.isCrew())
                        ? null : "the AI did not size up the Vehicle with X=4" + c.why("Sky Skiff")));
        l.add(new Scenario("gigantoplasm-vehicle-no-gain", "control: with X=1 the same Vehicle gains nothing over its 2/3, so the AI leaves it alone", Fid.APPROX, M1, true,
                c -> { c.bf("Island", c.ai); vehicleWithGigantoplasmAbility(c); },
                c -> c.plays().stream().anyMatch(sa -> sa.getHostCard() != null && "Sky Skiff".equals(sa.getHostCard().getName()) && !sa.isCrew())
                        ? "the AI sized up a 2/3 Vehicle with X=1" + c.trace : null));
        l.add(noPlay("4122", "Persist on Orcish Bowmasters", Fid.EXACT, M1, true, "Persist",
                c -> { c.bf("Swamp", 3, c.ai); c.hand("Persist", c.ai); c.gy("Orcish Bowmasters", c.ai); }));
        l.add(noPlay("4124", "Underworld Breach with an empty graveyard", Fid.EXACT, M1, true, "Underworld Breach",
                c -> { c.bf("Mountain", 2, c.ai); c.hand("Underworld Breach", c.ai); }));
        l.add(noPlay("4130", "second Inquisition into a hand with no legal target", Fid.EXACT, M1, true, "Inquisition of Kozilek",
                c -> { c.bf("Swamp", c.ai); c.hand("Inquisition of Kozilek", c.ai); c.hand("Wurmcoil Engine", c.opp); c.hand("Mountain", c.opp); }));
        l.add(noPlay("4233", "evoking Grief while the player has hexproof", Fid.EXACT, M1, true, "Grief",
                c -> { c.hand("Grief", c.ai); c.hand("Thoughtseize", c.ai); c.bf("Leyline of Sanctity", c.opp); c.hand("Lightning Bolt", c.opp); }));
        // #13026: Solitude pitched to exile a mana dork is two cards (and the best removal) for a card that only ramped them
        l.add(noPlay("13026", "evoking Solitude at a lone Noble Hierarch on the opponent's turn", Fid.EXACT, M1, false, "Solitude",
                c -> { c.hand("Solitude", c.ai); c.hand("Savannah Lions", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(noPlay("13026-hexproof", "Solitude does not treat a hexproof creature as an alternative target to a mana dork", Fid.APPROX, M1, false, "Solitude",
                c -> { c.hand("Solitude", c.ai); c.hand("Savannah Lions", c.ai); c.bf("Noble Hierarch", c.opp); c.bf("Carnage Tyrant", c.opp); }));
        l.add(noPlay("13026-dorks", "evoking Solitude when every creature of theirs is a mana dork", Fid.APPROX, M1, false, "Solitude",
                c -> { c.hand("Solitude", c.ai); c.hand("Savannah Lions", c.ai); c.bf("Noble Hierarch", c.opp); c.bf("Birds of Paradise", c.opp); }));
        l.add(play("13026-angel", "control: Solitude is still evoked at a Serra Angel", Fid.APPROX, M1, false, "Solitude",
                c -> { c.hand("Solitude", c.ai); c.hand("Savannah Lions", c.ai); c.bf("Serra Angel", c.opp); }));
        l.add(play("13026-angel-and-dork", "control: a real threat beside the mana dork keeps the evoke open", Fid.APPROX, M1, false, "Solitude",
                c -> { c.hand("Solitude", c.ai); c.hand("Savannah Lions", c.ai); c.bf("Noble Hierarch", c.opp); c.bf("Serra Angel", c.opp); }));
        l.add(new Scenario("13026-fury-dorks", "control: Fury divides its 4 damage and can kill two mana dorks, so its evoke is not refused as a trade for dorks", Fid.APPROX, M1, true,
                c -> { c.hand("Fury", c.ai); c.hand("Goblin Guide", c.ai); c.bf("Llanowar Elves", c.opp); c.bf("Llanowar Elves", c.opp); },
                c -> {
                    // the AI does not offer the evoke of a creature card at sorcery speed in this setup (no mana), so the guard is asked directly
                    final SpellAbility evoke = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Fury"))
                            .flatMap(k -> k.getSpellAbilities().stream()).filter(SpellAbility::isEvoke).findFirst().orElse(null);
                    if (evoke == null) { return "setup: Fury has no evoke ability"; }
                    evoke.setActivatingPlayer(c.ai);
                    return ActivationGuard.evokeOnlyHitsManaDorks(c.ai, evoke) ? "the evoke of Fury was treated as a removal of mana dorks only" : null;
                }));
        l.add(new Scenario("13026-guard-no-side-effect", "the evoke guard asks about targets on a copy: the enter-the-battlefield ability of the card keeps its player", Fid.APPROX, M1, true,
                c -> { c.hand("Solitude", c.ai); c.bf("Noble Hierarch", c.opp); },
                c -> {
                    final Card solitude = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Solitude")).findFirst().orElse(null);
                    final SpellAbility evoke = solitude == null ? null : solitude.getSpellAbilities().stream().filter(SpellAbility::isEvoke).findFirst().orElse(null);
                    if (evoke == null) { return "setup: Solitude has no evoke ability"; }
                    evoke.setActivatingPlayer(c.ai);
                    final SpellAbility etb = solitude.getTriggers().stream().map(t -> t.ensureAbility()).filter(a -> a != null && a.usesTargeting()).findFirst().orElse(null);
                    if (etb == null) { return "setup: Solitude has no targeted enter-the-battlefield ability"; }
                    final Player before = etb.getActivatingPlayer();
                    if (!ActivationGuard.evokeOnlyHitsManaDorks(c.ai, evoke)) { return "setup: the guard should refuse Solitude at a lone Noble Hierarch"; }
                    return etb.getActivatingPlayer() == before ? null : "the guard changed the activating player of the card's own ability";
                }));
        // #13046: the -1/-1 counters of Ifnir Deadlands (2BB, tap, sacrifice a Desert; sorcery speed), with the lands of the report
        l.add(play("13046", "Ifnir Deadlands puts its counters on an annoying creature with 4 other lands and nothing to cast", Fid.EXACT, M1, true, "Ifnir Deadlands",
                c -> { c.bf("Ifnir Deadlands", c.ai); c.bf("Swamp", 2, c.ai); c.bf("Eldrazi Temple", 2, c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(noPlay("13046-no-target", "control: Ifnir Deadlands is not sacrificed when they have no creature", Fid.EXACT, M1, true, "Ifnir Deadlands",
                c -> { c.bf("Ifnir Deadlands", c.ai); c.bf("Swamp", 2, c.ai); c.bf("Eldrazi Temple", 2, c.ai); }));
        // #13048: Sleeper Agent gives the opponent a 3/3 that hits them for 2 at each of their upkeeps
        l.add(play("13048", "Sleeper Agent is cast by a deck with no creatures while the AI is not behind on life", Fid.EXACT, "MAIN2", true, "Sleeper Agent",
                c -> { c.bf("Swamp", c.ai); c.hand("Sleeper Agent", c.ai); }));
        l.add(noPlay("13048-behind", "control: Sleeper Agent is held at 5 life with nothing that blocks a 3/3", Fid.EXACT, "MAIN2", true, "Sleeper Agent",
                c -> { c.ai.setLife(5, null); c.bf("Swamp", c.ai); c.hand("Sleeper Agent", c.ai); }));
        l.add(play("13048-answer", "Sleeper Agent is cast at 5 life when a Serra Angel holds the 3/3 off", Fid.EXACT, "MAIN2", true, "Sleeper Agent",
                c -> { c.ai.setLife(5, null); c.bf("Swamp", c.ai); c.bf("Serra Angel", c.ai); c.hand("Sleeper Agent", c.ai); }));
        l.add(noPlay("13048-tapped-blocker", "control: a tapped 4/4 does not protect the AI from Sleeper Agent", Fid.EXACT, "MAIN2", true, "Sleeper Agent",
                c -> { c.ai.setLife(5, null); c.bf("Swamp", c.ai); c.bf("Serra Angel", c.ai).setTapped(true); c.hand("Sleeper Agent", c.ai); }));
        l.add(new Scenario("13048-trigger", "Sleeper Agent's enter trigger resolves and the opponent really gets the creature", Fid.EXACT, "MAIN2", true,
                c -> c.bf("Swamp", c.ai),
                c -> {
                    final Card agent = c.hand("Sleeper Agent", c.ai);
                    c.game.getAction().moveToPlay(agent, c.ai, null, forge.game.ability.AbilityKey.newMap());
                    c.game.getTriggerHandler().runWaitingTriggers();
                    c.resolveAll();
                    return agent.getController().equals(c.opp) ? null : "Sleeper Agent stayed with " + agent.getController();
                }));
        // Discover 5 hits Akroma's Will with four 6/4 creatures against three blockers: flying and double strike are lethal (20 life), so the free cast is taken
        l.add(new Scenario("discover-lethal-pump", "the AI casts Akroma's Will for free from Discover when the pumped attack is lethal", Fid.EXACT, "MAIN1", true,
                c -> { for (int i = 0; i < 4; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); }
                       for (int i = 0; i < 3; i++) { c.bf("Grizzly Bears", c.opp); }
                       c.opp.setLife(20, null); c.libraryTop("Akroma's Will", c.ai); },
                c -> {
                    final Card dino = c.hand("Trumpeting Carnosaur", c.ai);
                    c.game.getAction().moveToPlay(dino, c.ai, null, forge.game.ability.AbilityKey.newMap());
                    c.game.getTriggerHandler().runWaitingTriggers();
                    c.resolveAll();
                    // either mode wins the game here (flying and double strike, or protection from each colour against green blockers),
                    // and with one mode to choose the AI takes whichever it finds first
                    boolean pumped = false;
                    for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
                        pumped |= k.getName().equals("Craw Wurm") && (k.hasKeyword(forge.game.keyword.Keyword.FLYING)
                                || k.hasKeyword(forge.game.keyword.Keyword.LIFELINK));
                    }
                    return pumped ? null : "Akroma's Will was not cast: " + c.ai.getCardsIn(ZoneType.Hand) + " in hand, " + c.ai.getCardsIn(ZoneType.Graveyard) + " in the graveyard";
                }));
        // control: creatures that cannot attack (summoning sick) make no attack lethal, whatever the pump: the discovered spell goes to the hand
        l.add(new Scenario("discover-sick-army", "control: Akroma's Will is not cast for free when none of the creatures can attack", Fid.EXACT, "MAIN1", true,
                c -> { for (int i = 0; i < 4; i++) { c.bf("Craw Wurm", c.ai).setSickness(true); }
                       for (int i = 0; i < 3; i++) { c.bf("Grizzly Bears", c.opp); }
                       c.opp.setLife(20, null); c.libraryTop("Akroma's Will", c.ai); },
                c -> {
                    final Card dino = c.hand("Trumpeting Carnosaur", c.ai);
                    c.game.getAction().moveToPlay(dino, c.ai, null, forge.game.ability.AbilityKey.newMap());
                    c.game.getTriggerHandler().runWaitingTriggers();
                    c.resolveAll();
                    boolean inHand = false;
                    for (final Card k : c.ai.getCardsIn(ZoneType.Hand)) {
                        inHand |= k.getName().equals("Akroma's Will");
                    }
                    return inHand ? null : "Akroma's Will was cast for free with nothing able to attack";
                }));
        // trample counts: three 6/4 creatures become 9/7 tramplers against a 2/2 chump blocker each: 7 gets through per attacker, 21 on 20 life
        l.add(new Scenario("discover-trample-pump", "the AI casts Overrun-style pump for free when the tramplers' excess damage is lethal", Fid.APPROX, "MAIN1", true,
                c -> { for (int i = 0; i < 3; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); }
                       for (int i = 0; i < 3; i++) { c.bf("Grizzly Bears", c.opp); }
                       c.opp.setLife(20, null); c.libraryTop("Overrun", c.ai); },
                c -> {
                    final Card dino = c.hand("Trumpeting Carnosaur", c.ai);
                    c.game.getAction().moveToPlay(dino, c.ai, null, forge.game.ability.AbilityKey.newMap());
                    c.game.getTriggerHandler().runWaitingTriggers();
                    c.resolveAll();
                    boolean pumped = false;
                    for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
                        pumped |= k.getName().equals("Craw Wurm") && k.getNetPower() >= 9;
                    }
                    return pumped ? null : "Overrun was not cast: " + c.ai.getCardsIn(ZoneType.Hand) + " in hand";
                }));
        // a blocker that blocks an additional creature: Trueheart Duelist stops two of the three 9/7 tramplers (7 through each), 23 on 24 life is not lethal
        l.add(new Scenario("pump-all-duelist", "The lethal pump check counts a blocker that blocks two attackers", Fid.APPROX, "MAIN1", true,
                c -> { for (int i = 0; i < 3; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); } c.hand("Overrun", c.ai); c.bf("Forest", 5, c.ai); c.bf("Trueheart Duelist", c.opp); c.opp.setLife(24, null); },
                c -> {
                    // asked directly: the AI casts Overrun for other reasons too, which would hide what the lethal check says
                    final SpellAbility sa = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Overrun")).findFirst().get().getSpellAbilities().get(0);
                    sa.setActivatingPlayer(c.ai);
                    final java.util.List<Card> army = new java.util.ArrayList<>(c.ai.getCreaturesInPlay());
                    final java.util.List<String> kw = java.util.Arrays.asList("Trample");
                    c.opp.setLife(23, null);
                    if (!forge.ai.ability.PumpAllAi.lethalWithPump(c.ai, army, sa, 3, 3, kw)) { return "23 damage gets through on 23 life, that is lethal"; }
                    c.opp.setLife(24, null);
                    return forge.ai.ability.PumpAllAi.lethalWithPump(c.ai, army, sa, 3, 3, kw) ? "24 life was called lethal though the Duelist blocks two attackers" : null;
                }));

        // Ghostly Prison taxes each attacker {2}: with only the lands of the spell nothing can attack, with enough for all three it is lethal
        l.add(new Scenario("pump-all-prison-broke", "The lethal pump check leaves out attackers whose tax cannot be paid", Fid.APPROX, "MAIN1", true,
                c -> { for (int i = 0; i < 3; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); } c.hand("Overrun", c.ai); c.bf("Forest", 5, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(20, null); },
                c -> {
                    final SpellAbility sa = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Overrun")).findFirst().get().getSpellAbilities().get(0);
                    sa.setActivatingPlayer(c.ai);
                    final java.util.List<Card> army = new java.util.ArrayList<>(c.ai.getCreaturesInPlay());
                    return forge.ai.ability.PumpAllAi.lethalWithPump(c.ai, army, sa, 3, 3, java.util.Arrays.asList("Trample"))
                            ? "called lethal though nothing is left to pay the Ghostly Prison tax" : null;
                }));

        l.add(new Scenario("pump-all-prison-rich", "Overrun is cast as lethal when the attack tax can be paid for all attackers", Fid.APPROX, "MAIN1", true,
                c -> { for (int i = 0; i < 3; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); } c.hand("Overrun", c.ai); c.bf("Forest", 11, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(20, null); },
                c -> {
                    final boolean cast = c.plays("Overrun");
                    return cast == true ? null : "Overrun was not cast though the AI can pay the tax for three attackers";
                }));
        // several blockers on one attacker: a 9/7 trampler (Overrun on a Craw Wurm) is blocked by three Grizzly Bears that take 6 of the 9, 3 get through
        l.add(new Scenario("pump-all-multi-block", "The lethal pump check lets several blockers take one trampler's damage", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Grizzly Bears", 3, c.opp); },
                c -> {
                    c.opp.setLife(3, null);
                    if (!lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "3 damage gets through three Bears on 3 life, that is lethal"; }
                    c.opp.setLife(4, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? "4 life was called lethal though three blockers take 6 of the 9" : null;
                }));
        // menace: one blocker cannot block it, two can
        l.add(new Scenario("pump-all-menace", "The lethal pump check knows that a creature with menace needs two blockers", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Grizzly Bears", c.opp); c.opp.setLife(9, null); },
                c -> {
                    if (!lethalPump(c, overrunInHand(c), 3, 3, "Menace")) { return "a lone Bear cannot block a creature with menace: 9 on 9 life is lethal"; }
                    c.bf("Grizzly Bears", c.opp);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Menace") ? "two Bears block the menace creature, that is not lethal" : null;
                }));
        // an activated ability pays too: Moonveil Dragon's {R} comes out of the mana for the {2} taxes (6 lands, 5 left, two attackers of the three)
        l.add(new Scenario("pump-all-activated-prison", "The lethal pump check takes the cost of the activated ability out of the mana for the attack taxes", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Moonveil Dragon", c.ai).setSickness(false); c.bf("Craw Wurm", 2, c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.bf("Mountain", 6, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(20, null); },
                c -> {
                    final Card dragon = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Moonveil Dragon")).findFirst().get();
                    final SpellAbility pump = dragon.getSpellAbilities().stream().filter(a -> a.getApi() == forge.game.ability.ApiType.PumpAll).findFirst().get();
                    return lethalPump(c, pump, 1, 0) ? "called lethal: 20 damage needs three taxed attackers, and with the {R} paid only two can attack" : null;
                }));
        l.add(new Scenario("pump-all-activated-prison-paid", "The lethal pump check lets three taxed attackers through when the mana is there for the ability and the taxes", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Moonveil Dragon", c.ai).setSickness(false); c.bf("Craw Wurm", 2, c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.bf("Mountain", 7, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(20, null); },
                c -> {
                    final Card dragon = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Moonveil Dragon")).findFirst().get();
                    final SpellAbility pump = dragon.getSpellAbilities().stream().filter(a -> a.getApi() == forge.game.ability.ApiType.PumpAll).findFirst().get();
                    return lethalPump(c, pump, 1, 0) ? null : "7 lands pay the {R} and three taxes of {2}: 20 damage on 20 life is lethal";
                }));
        // flashback and foretell cost mana from the graveyard and from exile: {2}{R} / {2}{W} for the spell, three Craw Wurms at 8 each against 24 life
        l.add(new Scenario("pump-all-flashback", "The lethal pump check pays Rally the Peasants its alternative cost when it is cast from the graveyard", Fid.APPROX, "MAIN1", true,
                c -> { for (int i = 0; i < 3; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); } c.bf("Plains", 4, c.ai); c.bf("Mountain", 4, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(24, null); },
                c -> {
                    final SpellAbility sa = altCast(c, "Rally the Peasants", ZoneType.Graveyard, SpellAbility::isFlashback);
                    if (sa == null) { return "no alternative cast of Rally the Peasants was found"; }
                    // 8 lands: 3 for the spell leaves 5, two taxed attackers (16), not the three that 24 life needs
                    return lethalPump(c, sa, 2, 0) ? "called lethal though the Rally the Peasants cost leaves mana for two attackers only" : null;
                }));
        l.add(new Scenario("pump-all-foretell", "The lethal pump check pays Warhorn Blast its alternative cost when it is cast from the exile", Fid.APPROX, "MAIN1", true,
                c -> { for (int i = 0; i < 3; i++) { c.bf("Craw Wurm", c.ai).setSickness(false); } c.bf("Plains", 4, c.ai); c.bf("Mountain", 4, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(24, null); },
                c -> {
                    final SpellAbility sa = altCast(c, "Warhorn Blast", ZoneType.Exile, SpellAbility::isForetold);
                    if (sa == null) { return "no alternative cast of Warhorn Blast was found"; }
                    // 8 lands: 3 for the spell leaves 5, two taxed attackers (16), not the three that 24 life needs
                    return lethalPump(c, sa, 2, 1) ? "called lethal though the Warhorn Blast cost leaves mana for two attackers only" : null;
                }));
        // Silent Arbiter: one creature attacks, so three unblockable 9-damage attackers deal 9, not 27
        l.add(new Scenario("pump-all-arbiter", "The lethal pump check counts only as many attackers as the attack restrictions allow", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", 3, c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Overrun", c.ai); c.bf("Silent Arbiter", c.opp); c.opp.setLife(18, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 3, 3, "Flying")) { return "27 damage on 18 life was called lethal though only one creature can attack"; }
                    c.opp.setLife(9, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Flying") ? null : "the one attacker that is allowed deals 9 on 9 life, that is lethal";
                }));
        // a spell that an effect lets the AI cast but still makes it pay: Overrun {3}{G}{G} out of 10 lands leaves 5, two taxed attackers (18 of the 20 life); for free all three attack
        l.add(new Scenario("pump-all-costed-play", "The lethal pump check takes the mana of a spell cast by an effect that makes the AI pay for it", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", 3, c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Overrun", c.ai); c.bf("Forest", 10, c.ai); c.bf("Ghostly Prison", c.opp); c.opp.setLife(20, null); },
                c -> {
                    final SpellAbility paid = overrunInHand(c).copy(c.ai);
                    paid.setCastFromPlayEffect(true);
                    if (lethalPump(c, paid, 3, 3, "Trample")) { return "called lethal though the spell costs 5 of the 10 lands and the taxes need 6"; }
                    return lethalPump(c, overrunInHand(c).copyWithNoManaCost(c.ai), 3, 3, "Trample") ? null : "cast for free the 10 lands pay all three taxes: lethal";
                }));
        // first strike: a 3/2 trampler (Grizzly Bears with +1/+0) against Black Knight, which kills it with its first strike before it deals damage
        l.add(new Scenario("pump-all-first-strike", "The lethal pump check knows that a first strike blocker kills a trampler before it deals damage", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Black Knight", c.opp); c.opp.setLife(1, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 1, 0, "Trample")) { return "1 trample damage was counted though Black Knight kills the attacker first"; }
                    c.opp.setLife(1, null);
                    for (Card k : new java.util.ArrayList<>(c.opp.getCreaturesInPlay())) { c.game.getAction().exile(k, null, forge.game.ability.AbilityKey.newMap()); }
                    c.bf("Grizzly Bears", c.opp);
                    return lethalPump(c, overrunInHand(c), 1, 0, "Trample") ? null : "a Bear without first strike takes 2 of the 3, 1 gets through on 1 life: lethal";
                }));
        // blockers shared between two tramplers: Sentinel Spider (reach) blocks either, Grizzly Bears only the ground one. Spider on the flier and Bears on the ground
        // attacker leaves 3 + 7 = 10; Spider on the ground one leaves 5 + 7 = 12
        l.add(new Scenario("pump-all-allocation", "The lethal pump check gives the blockers to the attackers where they take the most", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", c.ai); c.bf("Serra Angel", c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Overrun", c.ai); c.bf("Sentinel Spider", c.opp); c.bf("Grizzly Bears", c.opp); },
                c -> {
                    c.opp.setLife(11, null);
                    if (lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "11 life was called lethal though the best blocks leave 10"; }
                    c.opp.setLife(10, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? null : "10 gets through the best blocks on 10 life: lethal";
                }));
        // a trampler can be blocked by as many creatures as there are: a 5/5 (Bears +3/+3) by five 1/1s takes all 5 of its damage
        l.add(new Scenario("pump-all-five-blockers", "The lethal pump check lets every blocker block one trampler", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Overrun", c.ai); c.bf("Elvish Mystic", 5, c.opp); c.opp.setLife(1, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "1 trample damage was counted though five 1/1 blockers take all 5"; }
                    c.game.getAction().exile(c.opp.getCreaturesInPlay().get(0), null, forge.game.ability.AbilityKey.newMap());
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? null : "four 1/1 blockers take 4 of the 5, 1 gets through on 1 life: lethal";
                }));
        // double strike: Bears as a 3/2 double strike trampler deal 3 in the first step, at the same time as Black Knight (first strike) kills them: 3 - 2 = 1 gets through, not the 6 - 2 = 4 of both steps
        l.add(new Scenario("pump-all-double-strike", "The lethal pump check counts only the first step of a double strike trampler that a first strike blocker kills", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Black Knight", c.opp); c.opp.setLife(2, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 1, 0, "Trample", "Double Strike")) { return "4 damage was counted on 2 life though the attacker dies after its first strike damage: 1 gets through"; }
                    c.opp.setLife(1, null);
                    return lethalPump(c, overrunInHand(c), 1, 0, "Trample", "Double Strike") ? null : "1 gets through on 1 life: lethal";
                }));
        // Pet Sehlat cannot attack alone
        l.add(new Scenario("pump-all-sehlat", "The lethal pump check does not count a creature that cannot attack alone when it would", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Pet Sehlat", c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Overrun", c.ai); c.opp.setLife(7, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "a Pet Sehlat attacking alone was counted"; }
                    c.bf("Grizzly Bears", c.ai).setSickness(false);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? null : "Sehlat with a Bear can attack: 7 + 5 on 7 life is lethal";
                }));
        // Pendelhaven Elder taps for its own ability, so only the other 1/1 attacks: 2 damage, not the 4 of both
        l.add(new Scenario("pump-all-tap-cost", "The lethal pump check leaves out the creature that the ability taps", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Pendelhaven Elder", c.ai); c.bf("Elvish Mystic", c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.opp.setLife(4, null); },
                c -> {
                    final Card elder = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Pendelhaven Elder")).findFirst().get();
                    final SpellAbility pump = elder.getSpellAbilities().stream().filter(a -> a.getApi() == forge.game.ability.ApiType.PumpAll).findFirst().get();
                    if (lethalPump(c, pump, 1, 2)) { return "4 damage on 4 life was counted though the Elder is tapped for the ability"; }
                    c.opp.setLife(2, null);
                    return lethalPump(c, pump, 1, 2) ? null : "the other 1/1 deals 2 on 2 life: lethal";
                }));
        // damage that is doubled for the player only (Curse of Bloodletting on the opponent): a 5/5 trampler against a 2/2 gives the blocker 2 and the player 3, doubled 6, not 10 - 2
        l.add(new Scenario("pump-all-player-damage", "The lethal pump check doubles only the damage that is left over for the player", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai); c.hand("Overrun", c.ai); c.bf("Grizzly Bears", c.opp); c.opp.setLife(7, null);
                       c.bf("Curse of Bloodletting", c.ai).attachToEntity(c.opp, null, true); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "8 damage was counted on 7 life though only the 3 left over for the player are doubled"; }
                    c.opp.setLife(6, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? null : "3 doubled to 6 on 6 life is lethal";
                }));
        // damage by toughness (Belligerent Brontodon): Akiri (0/3, first strike) deals 3 first and kills the 11/2 trampler; without it Akiri deals 0 and 2 get through
        l.add(new Scenario("pump-all-toughness-first-strike", "The lethal pump check takes the first strike damage of a blocker from its toughness under Belligerent Brontodon", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Akiri, Line-Slinger", c.opp); c.bf("Belligerent Brontodon", c.opp); c.opp.setLife(2, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 9, 0, "Trample")) { return "2 damage was counted on 2 life though Akiri deals 3 first strike damage by toughness and kills the attacker"; }
                    for (Card k : new java.util.ArrayList<>(c.opp.getCreaturesInPlay())) { if (k.getName().startsWith("Belligerent")) { c.game.getAction().exile(k, null, forge.game.ability.AbilityKey.newMap()); } }
                    return lethalPump(c, overrunInHand(c), 9, 0, "Trample") ? null : "Akiri deals 0 without the Brontodon: 11 - 3 gets through on 2 life, lethal";
                }));
        // infect: Triumph of the Hordes makes three 3/3 infect tramplers, 9 poison counters; lethal only with one counter there already
        l.add(new Scenario("pump-all-infect", "The lethal pump check counts poison from infect attackers", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", 3, c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Triumph of the Hordes", c.ai); c.opp.setLife(20, null); },
                c -> {
                    if (lethalPump(c, spellInHand(c, "Triumph of the Hordes"), 1, 1, "Trample", "Infect")) { return "9 poison counters were called lethal"; }
                    c.opp.setPoisonCounters(1, null);
                    return lethalPump(c, spellInHand(c, "Triumph of the Hordes"), 1, 1, "Trample", "Infect") ? null : "9 poison counters on top of 1 are lethal";
                }));
        // deathtouch and trample: a 5/5 deathtouch trampler needs only 1 damage for a 4/4 blocker, 4 get through
        l.add(new Scenario("pump-all-deathtouch-trample", "The lethal pump check lets a deathtouch trampler assign 1 damage to each blocker", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Sentinel Spider", c.opp); c.opp.setLife(5, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 3, 3, "Trample", "Deathtouch")) { return "4 gets through on 5 life, that is not lethal"; }
                    c.opp.setLife(4, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample", "Deathtouch") ? null : "4 gets through the Spider on 4 life: lethal";
                }));
        // Vorinclex halves the counters that its opponents put: an 8/2 infect trampler against Vorinclex and a 1/1 leaves 1 over when both block, halved to 0 poison
        l.add(new Scenario("pump-all-vorinclex", "The lethal pump check halves the poison of an infect trampler under Vorinclex", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Triumph of the Hordes", c.ai); c.bf("Vorinclex, Monstrous Raider", c.opp); c.bf("Elvish Mystic", c.opp); c.opp.setLife(20, null); c.opp.setPoisonCounters(9, null); },
                c -> {
                    if (lethalPump(c, spellInHand(c, "Triumph of the Hordes"), 6, 0, "Trample", "Infect")) { return "1 poison counter was counted though Vorinclex halves the last one to 0"; }
                    for (Card k : new java.util.ArrayList<>(c.opp.getCardsIn(ZoneType.Battlefield))) { if (k.getName().startsWith("Vorinclex")) { c.game.getAction().exile(k, null, forge.game.ability.AbilityKey.newMap()); } }
                    return lethalPump(c, spellInHand(c, "Triumph of the Hordes"), 6, 0, "Trample", "Infect") ? null : "without Vorinclex 7 poison counters get through the Elf: lethal";
                }));
        // toxic sets nothing off when the damage is prevented (Fog)
        l.add(new Scenario("pump-all-toxic-fog", "The lethal pump check gives no toxic poison when combat damage is prevented", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.hand("Fog", c.opp); c.opp.setLife(20, null); c.opp.setPoisonCounters(8, null); },
                c -> {
                    if (!lethalPump(c, overrunInHand(c), 0, 0, "Toxic:3")) { return "toxic 3 on 8 poison counters is lethal"; }
                    final SpellAbility fog = c.opp.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Fog")).findFirst().get().getSpellAbilities().get(0);
                    fog.setActivatingPlayer(c.opp);
                    c.game.getStack().add(fog);
                    c.resolveAll();
                    return lethalPump(c, overrunInHand(c), 0, 0, "Toxic:3") ? "toxic was counted though all combat damage is prevented" : null;
                }));
        // damage that is marked already: Sentinel Spider (4/4) with 3 damage needs 1 more, so a 5/5 trampler gets 4 through
        l.add(new Scenario("pump-all-marked-blocker", "The lethal pump check takes the damage marked on a blocker off what the trampler must assign", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Sentinel Spider", c.opp).setDamage(3); c.opp.setLife(4, null); },
                c -> {
                    if (!lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "4 gets through the damaged Spider on 4 life: lethal"; }
                    c.opp.setLife(5, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? "5 life was called lethal though 4 gets through" : null;
                }));
        // a Craw Wurm (6/4) with 2 damage as a 9/4 trampler: Black Knight's first strike 2 kills it before it deals any damage; unharmed it survives and 7 get through
        l.add(new Scenario("pump-all-marked-attacker", "The lethal pump check takes the damage marked on the attacker into account for first strike", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", c.ai).setDamage(2); c.hand("Overrun", c.ai); c.bf("Black Knight", c.opp); c.opp.setLife(7, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 3, 0, "Trample")) { return "7 trample damage was counted though first strike finishes the damaged attacker"; }
                    for (Card k : c.ai.getCreaturesInPlay()) { k.setDamage(0); }
                    return lethalPump(c, overrunInHand(c), 3, 0, "Trample") ? null : "unharmed it survives the first strike and 7 get through: lethal";
                }));
        // Two-Headed Giant: 15 poison counters lose, not 10
        l.add(new Scenario("pump-all-poison-threshold", "The lethal pump check uses the poison counters that lose the game", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", 3, c.ai); for (Card k : c.ai.getCreaturesInPlay()) { k.setSickness(false); } c.hand("Triumph of the Hordes", c.ai); c.game.getRules().setPoisonCountersToLose(15); c.opp.setPoisonCounters(1, null); },
                c -> {
                    if (lethalPump(c, spellInHand(c, "Triumph of the Hordes"), 1, 1, "Trample", "Infect")) { return "9 + 1 poison counters were called lethal when 15 lose"; }
                    c.opp.setPoisonCounters(6, null);
                    return lethalPump(c, spellInHand(c, "Triumph of the Hordes"), 1, 1, "Trample", "Infect") ? null : "9 + 6 poison counters lose at 15";
                }));
        // only one creature can attack (Silent Arbiter): the infect Elf that gives the last poison counter, not the Craw Wurm that deals more life damage
        l.add(new Scenario("pump-all-poison-attacker", "The lethal pump check picks the attacker that wins by poison when only one can attack", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Craw Wurm", c.ai); c.bf("Glistener Elf", c.ai); c.hand("Overrun", c.ai); c.bf("Silent Arbiter", c.opp); c.opp.setLife(20, null); c.opp.setPoisonCounters(9, null); },
                c -> {
                    return lethalPump(c, overrunInHand(c), 0, 0, "Flying") ? null : "the Elf attacking alone gives the 10th poison counter, that is lethal";
                }));
        // each damage step of a double striker is its own event for Vorinclex: a 1/1 infect double striker puts 1 counter twice, each halved to 0, not 2 halved to 1
        l.add(new Scenario("pump-all-vorinclex-double-strike", "The lethal pump check halves the poison of each damage step of a double striker on its own", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Glistener Elf", c.ai); c.hand("Overrun", c.ai); c.bf("Vorinclex, Monstrous Raider", c.opp); c.opp.setLife(20, null); c.opp.setPoisonCounters(9, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 0, 0, "Double Strike", "Flying")) { return "two poison counters were halved once to 1 though each of the two steps is halved to 0"; }
                    for (Card k : new java.util.ArrayList<>(c.opp.getCardsIn(ZoneType.Battlefield))) { if (k.getName().startsWith("Vorinclex")) { c.game.getAction().exile(k, null, forge.game.ability.AbilityKey.newMap()); } }
                    return lethalPump(c, overrunInHand(c), 0, 0, "Double Strike", "Flying") ? null : "without Vorinclex 2 poison counters on 9 are lethal";
                }));
        // a double strike trampler whose blocker dies in the first step deals excess damage in both steps: toxic 1 is set off twice
        l.add(new Scenario("pump-all-toxic-double-strike", "The lethal pump check sets off toxic in each damage step that reaches the player", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai).setSickness(false); c.hand("Overrun", c.ai); c.bf("Elvish Mystic", c.opp); c.opp.setLife(20, null); c.opp.setPoisonCounters(8, null); },
                c -> {
                    return lethalPump(c, overrunInHand(c), 0, 0, "Double Strike", "Trample", "Toxic:1") ? null : "the Mystic dies in the first step and toxic is set off in both: 2 on 8 poison counters is lethal";
                }));
        // Platinum Emperion: the opponent's life cannot change, but poison counters can be put on them
        l.add(new Scenario("pump-all-no-life-loss-poison", "The lethal pump check still counts poison when the opponent's life cannot change", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Glistener Elf", c.ai); c.hand("Overrun", c.ai); c.bf("Platinum Emperion", c.opp); c.opp.setPoisonCounters(8, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 0, 0, "Flying")) { return "1 poison counter on 8 is not lethal"; }
                    c.opp.setPoisonCounters(9, null);
                    return lethalPump(c, overrunInHand(c), 0, 0, "Flying") ? null : "the Elf gives the 10th poison counter: lethal though the life total cannot change";
                }));
        // Doubling Season only doubles counters that an effect puts on a permanent: infect damage to the player gives 1 counter, not 2
        l.add(new Scenario("pump-all-doubling-season", "The lethal pump check does not let Doubling Season double the poison of infect damage", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Glistener Elf", c.ai); c.hand("Overrun", c.ai); c.bf("Doubling Season", c.opp); c.opp.setPoisonCounters(8, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 0, 0, "Flying")) { return "the poison counter was doubled to 2 by Doubling Season, which only doubles what an effect puts on a permanent"; }
                    c.opp.setPoisonCounters(9, null);
                    return lethalPump(c, overrunInHand(c), 0, 0, "Flying") ? null : "the Elf gives the 10th poison counter: lethal";
                }));
        // both players control Vorinclex and the opponent chooses the order: their halving first takes the one counter to 0, nothing is left to double
        l.add(new Scenario("pump-all-vorinclex-both", "The lethal pump check lets the defending player order the replacement effects of the counters", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Glistener Elf", c.ai); c.hand("Overrun", c.ai); c.bf("Vorinclex, Monstrous Raider", c.ai).setSickness(true); c.bf("Vorinclex, Monstrous Raider", c.opp); c.opp.setPoisonCounters(9, null); },
                c -> {
                    if (lethalPump(c, overrunInHand(c), 0, 0, "Flying")) { return "1 was doubled to 2 and halved to 1 though the opponent halves it to 0 first"; }
                    for (Card k : new java.util.ArrayList<>(c.opp.getCardsIn(ZoneType.Battlefield))) { if (k.getName().startsWith("Vorinclex")) { c.game.getAction().exile(k, null, forge.game.ability.AbilityKey.newMap()); } }
                    return lethalPump(c, overrunInHand(c), 0, 0, "Flying") ? null : "with only the AI's Vorinclex the counter is doubled to 2: lethal";
                }));
        // Vigor prevents the first strike damage to the Bears and puts that many counters on them: three Black Knights deal 6, the 5/5 trampler becomes 11/11 and 5 get through
        l.add(new Scenario("pump-all-vigor", "The lethal pump check does not let first strike damage kill an attacker that Vigor protects", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai); c.bf("Vigor", c.ai).setSickness(true); c.hand("Overrun", c.ai); c.bf("Black Knight", 3, c.opp); c.opp.setLife(5, null); },
                c -> {
                    if (!lethalPump(c, overrunInHand(c), 3, 3, "Trample")) { return "Vigor prevents the 6 first strike damage and gives the Bears 6 counters: 5 get through on 5 life, lethal"; }
                    c.opp.setLife(6, null);
                    return lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? "6 life was called lethal though 5 get through" : null;
                }));
        // Everlasting Torment: damage cannot be prevented, so Vigor does nothing and the three Black Knights' first strike kills the Bears before they deal damage
        l.add(new Scenario("pump-all-vigor-torment", "The lethal pump check does not count Vigor's prevention when damage cannot be prevented", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Grizzly Bears", c.ai); c.bf("Vigor", c.ai).setSickness(true); c.hand("Overrun", c.ai); c.bf("Black Knight", 3, c.opp); c.bf("Everlasting Torment", c.opp); c.opp.setLife(5, null); },
                c -> lethalPump(c, overrunInHand(c), 3, 3, "Trample") ? "Vigor was counted as preventing the first strike damage though Everlasting Torment makes it unpreventable" : null));
        // #13073: Fireball with 7 lands against a player on 5 life: X=5 at the player alone is lethal, not X=5 split between the player and a creature
        l.add(new Scenario("13073-fireball-lethal", "Fireball goes at the player alone when that is lethal, not split with a creature (#13073)", Fid.EXACT, "MAIN1", true,
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Swamp", 3, c.ai); c.hand("Fireball", c.ai); c.bf("Whirling Dervish", c.opp); c.opp.setLife(5, null); },
                c -> {
                    final SpellAbility sa = c.playOf("Fireball");
                    if (sa == null) { return "AI did not cast Fireball" + c.why("Fireball"); }
                    if (sa.getTargets().size() != 1 || !sa.getTargets().contains(c.opp)) {
                        return "Fireball targeted " + sa.getTargets() + " instead of the player alone";
                    }
                    // {5}{R}: X is what kills, one land stays untapped
                    return sa.getXManaCostPaid() != null && sa.getXManaCostPaid() == 5 ? null
                            : "Fireball was cast with X=" + sa.getXManaCostPaid() + ", not the 5 that is lethal";
                }));
        // damage that is doubled (Furnace of Rath): 5 life dies to 3 damage, so X=3, not the 5 of the life total
        l.add(new Scenario("13073-fireball-furnace", "Fireball pays X=3 for a player on 5 life under Furnace of Rath", Fid.EXACT, "MAIN1", true,
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Swamp", 3, c.ai); c.hand("Fireball", c.ai); c.bf("Furnace of Rath", c.opp); c.opp.setLife(5, null); },
                c -> {
                    final SpellAbility sa = c.playOf("Fireball");
                    if (sa == null) { return "AI did not cast Fireball" + c.why("Fireball"); }
                    if (sa.getTargets().size() != 1 || !sa.getTargets().contains(c.opp)) { return "Fireball targeted " + sa.getTargets(); }
                    return sa.getXManaCostPaid() != null && sa.getXManaCostPaid() == 3 ? null
                            : "Fireball was cast with X=" + sa.getXManaCostPaid() + ", the doubled damage needs only 3";
                }));
        // Crater's Claws deals X plus 2 with a creature of power 4 or more: 5 life dies to X=3
        l.add(new Scenario("13073-claws-ferocious", "Crater's Claws pays X=3 for a player on 5 life when ferocious (X plus 2)", Fid.EXACT, "MAIN1", true,
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Swamp", 3, c.ai); c.hand("Crater's Claws", c.ai); c.bf("Craw Wurm", c.ai); c.opp.setLife(5, null); },
                c -> {
                    final SpellAbility sa = c.playOf("Crater's Claws");
                    if (sa == null) { return "AI did not cast Crater's Claws" + c.why("Crater's Claws"); }
                    if (!sa.getTargets().contains(c.opp)) { return "Crater's Claws targeted " + sa.getTargets(); }
                    return sa.getXManaCostPaid() != null && sa.getXManaCostPaid() == 3 ? null
                            : "Crater's Claws was cast with X=" + sa.getXManaCostPaid() + ", ferocious needs only 3";
                }));
        // four lands pay at most X=3, which is 5 damage with ferocious: exactly lethal on 5 life, so the early-game hold for more damage must not apply
        l.add(new Scenario("13073-claws-ferocious-hold", "Crater's Claws is cast for exactly lethal on 5 life from four lands when ferocious (X=3 plus 2)", Fid.EXACT, "MAIN1", true,
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Swamp", 2, c.ai); c.hand("Crater's Claws", c.ai); c.bf("Craw Wurm", c.ai); c.opp.setLife(5, null); },
                c -> {
                    final SpellAbility sa = c.playOf("Crater's Claws");
                    if (sa == null) { return "AI held Crater's Claws, X=3 plus 2 is lethal on 5 life" + c.why("Crater's Claws"); }
                    if (!sa.getTargets().contains(c.opp)) { return "Crater's Claws targeted " + sa.getTargets(); }
                    return sa.getXManaCostPaid() != null && sa.getXManaCostPaid() == 3 ? null
                            : "Crater's Claws was cast with X=" + sa.getXManaCostPaid() + ", four lands and ferocious make lethal with 3";
                }));
        // seven lands pay at most X=6 ({X}{R}), so 8 damage with ferocious cannot kill 9 life: the bonus must not be counted twice
        // when working out the most X there is (that gave 10 damage and X=7, more than the mana can pay)
        l.add(new Scenario("13073-claws-ferocious-cap", "Crater's Claws never pays more than X=6 from seven lands for a player on 9 life when ferocious", Fid.EXACT, "MAIN1", true,
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Swamp", 3, c.ai); c.hand("Crater's Claws", c.ai); c.bf("Craw Wurm", c.ai); c.opp.setLife(9, null); },
                c -> {
                    final SpellAbility sa = c.playOf("Crater's Claws");
                    if (sa == null) { return null; } // holding it is fine, 8 damage does not kill 9 life; paying more than the mana allows is what is wrong
                    final Integer x = sa.getXManaCostPaid();
                    return x != null && x > 6 ? "Crater's Claws was cast with X=" + x + ", seven lands pay at most 6" : null;
                }));
        // two planeswalkers on 3 loyalty: both as targets cost {1} more and take 2 each (X=5 of 7 lands), neither dies
        l.add(new Scenario("13073-fireball-walkers", "Fireball does not aim at two planeswalkers that would each take 2 of their 3 loyalty", Fid.EXACT, "MAIN1", true,
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Swamp", 3, c.ai); c.hand("Fireball", c.ai);
                    c.counters(c.bf("Jace Beleren", c.opp), CounterEnumType.LOYALTY, 3);
                    c.counters(c.bf("Liliana of the Veil", c.opp), CounterEnumType.LOYALTY, 3); },
                c -> {
                    final SpellAbility sa = c.playOf("Fireball");
                    if (sa == null) { return null; } // holding it is fine, killing neither is what is wrong
                    int walkers = 0;
                    for (final Card k : sa.getTargets().getTargetCards()) {
                        if (k.isPlaneswalker()) { walkers++; }
                    }
                    return walkers >= 2 ? "Fireball targeted both planeswalkers, 2 damage each: " + sa.getTargets() : null;
                }));
        // Griselbrand: pay 7 life, draw seven. Not into a hand that is already full (the cleanup step throws the cards away), not again and
        // again until the life or the library is gone
        l.add(play("griselbrand-empty-hand", "Griselbrand refills an empty hand when the life and the library can take it", Fid.APPROX, "MAIN2", true, "Griselbrand",
                c -> { c.bf("Griselbrand", c.ai); c.ai.setLife(40, null); for (int i = 0; i < 30; i++) { c.lib("Plains", c.ai); } }));
        l.add(noPlay("griselbrand-full-hand", "control: Griselbrand does not draw seven more into a hand of seven", Fid.EXACT, "MAIN2", true, "Griselbrand",
                c -> { c.bf("Griselbrand", c.ai); c.ai.setLife(40, null); for (int i = 0; i < 30; i++) { c.lib("Plains", c.ai); }
                       for (int i = 0; i < 7; i++) { c.hand("Island", c.ai); } }));
        // #13049: Pay {E}{E}, sacrifice Gonti's Machinations: the opponent loses 3 and the AI gains 3, with 10 life and 3 energy
        l.add(play("13049", "Gonti's Machinations is spent as soon as there is the energy for it, not only for lethal", Fid.EXACT, M1, true, "Gonti's Machinations",
                c -> { c.bf("Gonti's Machinations", c.ai); c.ai.setCounters(CounterEnumType.ENERGY, 3); c.ai.setLife(10, null); }));
        l.add(noPlay("13049-one-energy", "control: Gonti's Machinations cannot be paid with one energy", Fid.EXACT, M1, true, "Gonti's Machinations",
                c -> { c.bf("Gonti's Machinations", c.ai); c.ai.setCounters(CounterEnumType.ENERGY, 1); c.ai.setLife(10, null); }));
        l.add(noPlay("13049-no-life-loss", "control: Gonti's Machinations is kept while the opponent cannot lose life (Platinum Emperion)", Fid.EXACT, M1, true, "Gonti's Machinations",
                c -> { c.bf("Gonti's Machinations", c.ai); c.ai.setCounters(CounterEnumType.ENERGY, 3); c.ai.setLife(10, null); c.bf("Platinum Emperion", c.opp); }));
        // Smothering Tithe: whenever the AI draws, it may pay {2} or they get a Treasure; and a 3 mana counterspell is not the answer to that
        l.add(new Scenario("tithe-pays", "the AI pays {2} for Smothering Tithe when the mana is not needed for anything in its hand", Fid.APPROX, "DRAW", true,
                c -> { c.bf("Smothering Tithe", c.opp); c.bf("Plains", 4, c.ai); },
                c -> {
                    final String broken = drawIntoTithe(c);
                    if (broken != null) { return broken; }
                    c.resolveAll();
                    return hasTreasure(c) ? "the AI let them have a Treasure instead of paying {2}" : null;
                }));
        l.add(new Scenario("tithe-unaffordable", "control for the Treasure check: with no mana to pay {2} the opponent must get the Treasure", Fid.APPROX, "DRAW", true,
                c -> c.bf("Smothering Tithe", c.opp),
                c -> {
                    final String broken = drawIntoTithe(c);
                    if (broken != null) { return broken; }
                    c.resolveAll();
                    return hasTreasure(c) ? null : "no Treasure although the AI could not pay: the scenario does not see the token, trace:" + c.trace;
                }));
        l.add(new Scenario("tithe-keeps-mana", "control: the AI does not pay {2} for Smothering Tithe when that leaves too little for the 3 mana white spell in its hand", Fid.APPROX, "DRAW", true,
                c -> { c.bf("Smothering Tithe", c.opp); c.bf("Plains", 4, c.ai); c.hand("Glorious Anthem", c.ai); },
                c -> {
                    // asked before the draw: afterwards the Plains are tapped and the answers say nothing
                    final SpellAbility anthem = c.ai.getCardsIn(ZoneType.Hand).get(0).getFirstSpellAbility();
                    anthem.setActivatingPlayer(c.ai);
                    final String before = "before the draw: untapped Plains " + CardLists.count(c.ai.getCardsIn(ZoneType.Battlefield), k -> k.isLand() && !k.isTapped())
                            + ", mana estimate " + ComputerUtilMana.getAvailableManaEstimate(c.ai)
                            + ", Anthem printed cost: " + anthem.getPayCosts().getTotalMana();
                    final String broken = drawIntoTithe(c);
                    if (broken != null) { return broken; }
                    // what the check in TokenAi sees for every spell in hand, with the Tithe trigger on the stack
                    final StringBuilder seen = new StringBuilder();
                    for (final Card h : c.ai.getCardsIn(ZoneType.Hand)) {
                        for (final SpellAbility s : h.getSpellAbilities()) {
                            if (s.getActivatingPlayer() == null) { s.setActivatingPlayer(c.ai); }
                            final forge.game.mana.ManaCostBeingPaid now = s.getPayCosts() == null ? null
                                    : ComputerUtilMana.calculateManaCost(s.getPayCosts(), s, c.ai, true, 0, false);
                            seen.append("[").append(h).append(" / ").append(s).append(": isSpell ").append(s.isSpell())
                                    .append(", payCosts ").append(s.getPayCosts())
                                    .append(", cost now ").append(now).append(" cmc ").append(now == null ? -1 : now.getConvertedManaCost())
                                    .append(", payable ").append(now != null && ComputerUtilMana.canPayManaCost(now, s, c.ai, false))
                                    .append(", estimate ").append(ComputerUtilMana.getAvailableManaEstimate(c.ai)).append("] ");
                        }
                    }
                    // what TokenAi itself answers for the trigger on the stack, before anything resolves
                    String asked;
                    try {
                        final SpellAbility top = c.game.getStack().peekAbility();
                        final SpellAbility inner = top instanceof forge.game.trigger.WrappedAbility
                                ? ((forge.game.trigger.WrappedAbility) top).getWrappedAbility() : top;
                        final Cost unless = new Cost(inner.getParam("UnlessCost"), true);
                        asked = "stack top " + top + ", api " + inner.getApi() + ", activator " + inner.getActivatingPlayer() + ", ai " + c.ai
                                + ", cost parts " + unless.getCostParts() + ", TokenAi pays: "
                                + SpellApiToAi.Converter.get(inner).willPayUnlessCost(c.ai, inner, unless, false, new FCollection<>(c.ai));
                    } catch (final RuntimeException e) {
                        asked = "asking TokenAi threw " + e;
                    }
                    c.resolveAll();
                    return hasTreasure(c) ? null : "the AI paid {2} and could no longer cast Glorious Anthem; " + asked + "; spells seen: " + seen + "; " + before + "; untapped Plains left: "
                            + CardLists.count(c.ai.getCardsIn(ZoneType.Battlefield), k -> k.isLand() && !k.isTapped())
                            + ", hand: " + c.ai.getCardsIn(ZoneType.Hand) + ", trace:" + c.trace;
                }));
        l.add(new Scenario("tithe-alternate-face",
                "the AI keeps mana for the castable back face of Mila, Crafty Companion",
                Fid.APPROX, "DRAW", true,
                c -> {
                    c.bf("Smothering Tithe", c.opp);
                    c.bf("Mountain", 6, c.ai);
                    c.hand("Mila, Crafty Companion", c.ai);
                },
                c -> {
                    final String broken = drawIntoTithe(c);
                    if (broken != null) { return broken; }
                    c.resolveAll();
                    return hasTreasure(c) ? null
                            : "the AI paid {2} and left itself unable to cast Lukka, Wayward Bonder ({4}{R}{R}); trace: " + c.trace;
                }));
        l.add(new Scenario("tithe-colors", "the AI pays {2} for Smothering Tithe when its Counterspell could not be cast with four Plains anyway", Fid.APPROX, "DRAW", true,
                c -> { c.bf("Smothering Tithe", c.opp); c.bf("Plains", 4, c.ai); c.hand("Counterspell", c.ai); },
                c -> {
                    final String broken = drawIntoTithe(c);
                    if (broken != null) { return broken; }
                    c.resolveAll();
                    return hasTreasure(c) ? "the AI gave a Treasure to keep two Plains for a Counterspell it cannot cast" : null;
                }));
        l.add(new Scenario("tithe-disallow", "Disallow is not cast at the trigger of Smothering Tithe when paying {2} is cheaper", Fid.APPROX, "DRAW", true,
                c -> { c.bf("Smothering Tithe", c.opp); c.bf("Island", 3, c.ai); c.hand("Disallow", c.ai); },
                c -> {
                    final String broken = drawIntoTithe(c);
                    if (broken != null) { return broken; }
                    return c.plays("Disallow") ? "Disallow was cast at the Tithe trigger" + c.why("Disallow") : null;
                }));
        l.add(new Scenario("4278", "Up the Beanstalk before the 5+ cost spell (should be the first play)", Fid.EXACT, M1, true,
                c -> { c.bf("Forest", 10, c.ai); c.hand("Up the Beanstalk", c.ai); c.hand("Craterhoof Behemoth", c.ai); },
                c -> { final SpellAbility sa = c.first();
                    return sa != null && sa.getHostCard().getName().equals("Up the Beanstalk") ? null
                            : "first play was " + sa + c.why("Up the Beanstalk") + c.why("Craterhoof Behemoth"); }));
        l.add(noPlay("4299", "Preordain in the player's upkeep under Teferi, Time Raveler", Fid.EXACT, "UPKEEP", false, "Preordain",
                c -> { c.bf("Island", 2, c.ai); c.hand("Preordain", c.ai); c.bf("Teferi, Time Raveler", c.opp); }));
        l.add(noPlay("4325", "Angel's Grace against non-lethal damage", Fid.APPROX, M1, false, "Angel's Grace",
                c -> { c.bf("Plains", c.ai); c.hand("Angel's Grace", c.ai); c.stack(c.opp, "Lightning Bolt", c.ai); }));
        l.add(new Scenario("4443", "kicked Bloodchief's Thirst on a 2-mana creature (kicker only for a 3+ mana value target)", Fid.APPROX, M1, true,
                c -> { c.bf("Swamp", 4, c.ai); c.hand("Bloodchief's Thirst", c.ai); c.hand("Smallpox", c.ai); c.bf("Giant Ox", c.opp); c.bf("Grizzly Bears", c.opp); },
                c -> { final SpellAbility sa = c.playOf("Bloodchief's Thirst"); return sa != null && sa.isKicked() ? "cast kicked on a creature of mana value 2 or less" : null; }));
        l.add(noPlay("5891", "flickering Grief when the player has no cards in hand", Fid.APPROX, M1, true, "Ephemerate",
                c -> { c.bf("Plains", c.ai); c.hand("Ephemerate", c.ai); c.bf("Grief", c.ai); }));

        // ---------------- AI doesn't use ability ...
        l.add(play("4391", "Waker of Waves in hand with three lands, one of them blue (it can never be cast)", Fid.EXACT, "MAIN2", true, "Waker of Waves",
                c -> { c.bf("Island", c.ai); c.bf("Mountain", 2, c.ai); c.hand("Waker of Waves", c.ai); c.lib("Island", c.ai); c.lib("Mountain", c.ai); }));
        l.add(activates("5904", "Unstable Amulet with energy to spend", "Unstable Amulet", c -> c.ai.setCounters(CounterEnumType.ENERGY, 4)));
        l.add(new Scenario("5935", "channel ability that does not deal damage (Boseiju at an artifact)", Fid.APPROX, M1, true,
                c -> { c.bf("Forest", 2, c.ai); c.hand("Boseiju, Who Endures", c.ai); c.bf("Sol Ring", c.opp); },
                c -> c.plays().stream().anyMatch(sa -> sa.getHostCard().getName().equals("Boseiju, Who Endures") && sa.isAbility()) ? null : "channel not used"));
        l.add(new Scenario("6108", "The Underworld Cookbook: discard the fatty for the reanimation spell (should activate The Underworld Cookbook)", Fid.APPROX, "MAIN2", true,
                c -> { c.bf("Swamp", 3, c.ai); /* too little mana to cast Emrakul: it can only be discarded */ c.bf("The Underworld Cookbook", c.ai); c.hand("Goryo's Vengeance", c.ai); c.hand("Griselbrand", c.ai); /* (not Emrakul: its own trigger shuffles it out of the graveyard the moment it is discarded) */ c.bf("Grizzly Bears", c.opp); },
                c -> c.plays("The Underworld Cookbook") ? null : "AI never activated The Underworld Cookbook" + c.why("The Underworld Cookbook")));
        l.add(play("6719", "Catapult Captain can kill the opponent by sacrificing a 0/6", Fid.EXACT, M1, true, "Catapult Captain",
                c -> { c.bf("Swamp", 3, c.ai); c.bf("Catapult Fodder", c.ai).changeCardState("Transform", null, null); /* the Captain is its back face */ c.bf("Giant Ox", c.ai); c.opp.setLife(6, null); }));
        l.add(play("4022", "Stoneforge Mystic with an equipment in hand (activate, don't attack)", Fid.EXACT, M1, true, "Stoneforge Mystic",
                c -> { c.bf("Plains", 2, c.ai); c.bf("Stoneforge Mystic", c.ai); c.hand("Batterskull", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(new Scenario("4023", "Stoneforge Mystic fetches the best equipment (Batterskull, not Bonesplitter)", Fid.APPROX, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.bf("Stoneforge Mystic", c.ai); c.hand("Bonesplitter", c.ai); c.hand("Batterskull", c.ai); },
                c -> {
                    final SpellAbility sa = c.playOf("Stoneforge Mystic");
                    if (sa == null) { return "no activation"; }
                    c.resolve(sa);
                    return c.ai.getCardsIn(ZoneType.Battlefield).stream().anyMatch(k -> k.getName().equals("Batterskull")) ? null : "did not put Batterskull in play";
                }));
        l.add(new Scenario("4087", "fetchland: the shockland it fetches should come in untapped when the mana is needed", Fid.APPROX, M1, true,
                c -> { c.bf("Wooded Foothills", c.ai); c.bf("Mountain", c.ai); c.hand("Grizzly Bears", c.ai); c.lib("Stomping Ground", c.ai); },
                c -> {
                    final SpellAbility fetch = c.playOf("Wooded Foothills");
                    if (fetch == null) { return "AI did not crack the fetchland"; }
                    c.resolve(fetch);
                    for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Stomping Ground")) { return k.isTapped() ? "shockland entered tapped" : null; }
                    }
                    return "no shockland fetched";
                }));
        l.add(play("4116", "Arbor Elf untapping a Forest to cast Grizzly Bears", Fid.EXACT, M1, true, "Arbor Elf",
                c -> { final Card f = c.bf("Forest", c.ai); c.bf("Forest", c.ai); c.bf("Arbor Elf", c.ai); f.setTapped(true); c.hand("Savannah Lions", c.ai); c.hand("Grizzly Bears", c.ai); }));
        l.add(new Scenario("4131", "Wrenn and Six at low loyalty with no X/1 targets (should not use the -1)", Fid.EXACT, M1, true,
                c -> { final Card w = c.bf("Wrenn and Six", c.ai); c.counters(w, CounterEnumType.LOYALTY, 2); c.bf("Grizzly Bears", c.opp); },
                c -> c.plays().stream().anyMatch(sa -> sa.getHostCard().getName().equals("Wrenn and Six") && sa.getDescription().contains("1 damage")) ? "used the -1" : null));
        l.add(play("4169", "Agatha's Soul Cauldron in response to Unearth", Fid.APPROX, M1, false, "Agatha's Soul Cauldron",
                c -> { c.bf("Agatha's Soul Cauldron", c.ai); final Card bears = c.gy("Grizzly Bears", c.opp); c.stack(c.opp, "Unearth", bears); }));
        l.add(noPlay("4373", "Giver of Runes is not activated before combat", Fid.APPROX, M1, true, "Giver of Runes",
                c -> { c.bf("Giver of Runes", c.ai); c.bf("Grizzly Bears", c.ai); c.bf("Assault Formation", c.ai); c.bf("Forest", 2, c.ai); }));
        l.add(new Scenario("4373-attack", "Giver of Runes beside Grizzly Bears: the AI still attacks into an empty board", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Giver of Runes", c.ai); c.bf("Grizzly Bears", c.ai); c.bf("Assault Formation", c.ai); c.bf("Forest", 2, c.ai); },
                c -> c.attackers().isEmpty() ? "AI did not attack into an empty board" : null));
        l.add(new Scenario("decayed-not-thrown-away", "A decayed 5/5 does not attack an empty board for 5 of 20 (it would be sacrificed)", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Rot-Curse Rakshasa", c.ai); },
                c -> c.attackers().isEmpty() ? null : "attacked with a decayed creature for no lethal"));
        l.add(new Scenario("decayed-for-lethal", "A decayed 5/5 does attack when it is lethal", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Rot-Curse Rakshasa", c.ai); c.opp.setLife(5, null); },
                c -> c.attackers().isEmpty() ? "did not attack for lethal with the decayed creature" : null));
        l.add(new Scenario("13014", "Seal of Fire is used before Skewer the Critics so Spectacle is available", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", 7, c.ai); c.hand("Seal of Fire", c.ai); c.hand("Skewer the Critics", c.ai); c.bf("Grizzly Bears", c.opp); },
                c -> {
                    final Card seal = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Seal of Fire")).findFirst().orElse(null);
                    final Card skewer = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Skewer the Critics")).findFirst().orElse(null);
                    if (seal == null || skewer == null) { return "setup did not put both cards in hand"; }

                    final List<SpellAbility> before = new SpellAbilityPicker(c.ai).getCandidateSpellsAndAbilities();
                    if (before.stream().anyMatch(sa -> sa.getHostCard().equals(skewer))) {
                        return "Skewer was still offered at its full cost while Seal of Fire could enable Spectacle";
                    }
                    if (before.stream().noneMatch(sa -> sa.getHostCard().equals(seal) && sa.isSpell())) {
                        return "Seal of Fire was not offered as the enabling play";
                    }
                    final SpellAbility skewerSpell = skewer.getFirstSpellAbility();
                    skewerSpell.setActivatingPlayer(c.ai);
                    if (c.controller().canPlaySa(skewerSpell) != AiPlayDecision.AnotherTime) {
                        return "classic AI did not defer Skewer while Seal of Fire could enable Spectacle";
                    }

                    final SpellAbility castSeal = seal.getFirstSpellAbility();
                    castSeal.setActivatingPlayer(c.ai);
                    c.resolve(castSeal);
                    final List<SpellAbility> afterCastSeal = new SpellAbilityPicker(c.ai).getCandidateSpellsAndAbilities();
                    final SpellAbility sealDamage = afterCastSeal.stream()
                            .filter(sa -> sa.getHostCard().equals(seal) && sa.isActivatedAbility() && sa.getApi() == ApiType.DealDamage)
                            .findFirst().orElse(null);
                    if (sealDamage == null) { return "Seal of Fire's damage activation was not offered after it entered"; }
                    sealDamage.setActivatingPlayer(c.ai);
                    sealDamage.resetTargets();
                    sealDamage.getTargets().add(c.opp);
                    if (!ComputerUtil.playStack(sealDamage, c.ai, c.game)) {
                        return "Seal of Fire's damage activation could not be put on the stack";
                    }
                    c.resolveAll();
                    if (c.ai.getOpponentLostLifeThisTurn() <= 0) { return "Seal of Fire's damage activation resolved without causing opponent life loss"; }

                    final List<SpellAbility> after = new SpellAbilityPicker(c.ai).getCandidateSpellsAndAbilities();
                    return after.stream().anyMatch(sa -> sa.getHostCard().equals(skewer) && sa.isSpectacle())
                            ? null : "Skewer's Spectacle ability was not offered after Seal of Fire dealt damage";
                }));
        l.add(new Scenario("13014-mana-reserved", "do not spend the only red source on Seal of Fire when Skewer needs it", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", c.ai); c.bf("Island", c.ai); c.bf("Plains", c.ai);
                    c.hand("Seal of Fire", c.ai); c.hand("Skewer the Critics", c.ai); },
                c -> {
                    final Card skewer = c.ai.getCardsIn(ZoneType.Hand).stream()
                            .filter(card -> "Skewer the Critics".equals(card.getName())).findFirst().orElse(null);
                    if (skewer == null) { return "Skewer the Critics is missing"; }
                    final SpellAbility cast = skewer.getFirstSpellAbility();
                    cast.setActivatingPlayer(c.ai);
                    return c.controller().canPlaySa(cast) == AiPlayDecision.AnotherTime
                            ? "deferred Skewer even though using Seal would leave no red mana for its Spectacle cost" : null;
                }));
        l.add(new Scenario("mandatory-damage-target-prevention", "mandatory damage still chooses a legal target if all opposing creatures prevent damage", Fid.EXACT, M1, true,
                c -> { c.bf("The Wanderer", c.opp); c.bf("Grizzly Bears", c.opp); c.hand("Lightning Bolt", c.ai); },
                c -> {
                    final Card bears = c.opp.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Grizzly Bears".equals(card.getName())).findFirst().orElse(null);
                    final Card bolt = c.ai.getCardsIn(ZoneType.Hand).stream()
                            .filter(card -> "Lightning Bolt".equals(card.getName())).findFirst().orElse(null);
                    if (bears == null || bolt == null) { return "mandatory damage target setup is incomplete"; }
                    final SpellAbility sa = bolt.getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final Card chosen = new forge.ai.ability.DamageDealAi().chooseSingleEntity(c.ai, sa,
                            java.util.Collections.singletonList(bears), false, null, java.util.Collections.emptyMap());
                    return chosen == bears ? null : "mandatory damage target selection returned " + chosen + " instead of its only legal target";
                }));
        l.add(new Scenario("mandatory-damage-trigger-target-prevention", "mandatory ETB damage trigger still chooses a legal creature that prevents damage", Fid.EXACT, M1, true,
                c -> { c.bf("The Wanderer", c.opp); c.bf("Grizzly Bears", c.opp); c.bf("Nova Hellkite", c.ai); },
                c -> {
                    final Card bears = c.opp.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Grizzly Bears".equals(card.getName())).findFirst().orElse(null);
                    final Card hellkite = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Nova Hellkite".equals(card.getName())).findFirst().orElse(null);
                    if (bears == null || hellkite == null) { return "mandatory damage trigger setup is incomplete"; }
                    final SpellAbility trigger = hellkite.getTriggers().stream()
                            .filter(t -> "TrigDamage".equals(t.getMapParams().get("Execute")))
                            .map(t -> t.ensureAbility()).findFirst().orElse(null);
                    if (trigger == null) { return "Nova Hellkite's mandatory damage trigger is missing"; }
                    trigger.setActivatingPlayer(c.ai);
                    final SpellAbility ability = trigger instanceof forge.game.trigger.WrappedAbility
                            ? ((forge.game.trigger.WrappedAbility) trigger).getWrappedAbility() : trigger;
                    ability.setActivatingPlayer(c.ai);
                    return c.shouldRunAiTrigger(ability, true) && c.target(ability) == bears ? null
                            : "mandatory damage trigger did not retain its only legal target when prevention made it unable to deal damage";
                }));
        l.add(new Scenario("paralyze-does-not-pay-for-weak-creature", "AI does not pay {4} to untap a low-value creature even with abundant spare mana", Fid.EXACT, "UPKEEP", true,
                c -> { c.richMana(); c.bf("Memnite", c.ai).setTapped(true); },
                c -> {
                    final Card memnite = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Memnite".equals(card.getName())).findFirst().orElse(null);
                    return memnite != null && !c.wouldPayParalyze(memnite) ? null
                            : "AI agreed to spend four mana to untap a low-value Memnite";
                }));
        l.add(new Scenario("paralyze-pays-for-buffed-evasive-creature", "AI pays {4} to free a counter-grown creature made unblockable by an aura", Fid.EXACT, "UPKEEP", true,
                c -> {
                    c.richMana();
                    final Card bears = c.bf("Grizzly Bears", c.ai);
                    c.counters(bears, CounterEnumType.P1P1, 1);
                    c.bf("Aqueous Form", c.ai).attachToEntity(bears, null, true);
                    bears.setTapped(true);
                },
                c -> {
                    final Card bears = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Grizzly Bears".equals(card.getName())).findFirst().orElse(null);
                    return bears != null && c.wouldPayParalyze(bears) ? null
                            : "AI declined to spend four mana on a counter-grown creature with unblockable evasion";
                }));
        l.add(new Scenario("paralyze-preserves-spare-mana", "AI keeps four mana available instead of spending it to untap a modest evasion creature", Fid.EXACT, "UPKEEP", true,
                c -> {
                    c.bf("Plains", 4, c.ai);
                    final Card bears = c.bf("Grizzly Bears", c.ai);
                    c.counters(bears, CounterEnumType.P1P1, 1);
                    c.bf("Aqueous Form", c.ai).attachToEntity(bears, null, true);
                    bears.setTapped(true);
                },
                c -> {
                    final Card bears = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Grizzly Bears".equals(card.getName())).findFirst().orElse(null);
                    return bears != null && !c.wouldPayParalyze(bears) ? null
                            : "AI spent all available mana to untap a creature that was not valuable enough to justify it";
                }));
        l.add(new Scenario("paralyze-does-not-pay-through-stun-counter", "AI does not pay {4} when a stun counter would absorb the untap", Fid.EXACT, "UPKEEP", true,
                c -> {
                    c.richMana();
                    final Card bears = c.bf("Baneslayer Angel", c.ai);
                    c.counters(bears, CounterEnumType.STUN, 1);
                    bears.setTapped(true);
                },
                c -> {
                    final Card bears = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Baneslayer Angel".equals(card.getName())).findFirst().orElse(null);
                    return bears != null && !c.wouldPayParalyze(bears) ? null
                            : "AI paid for an untap that would only remove a stun counter";
                }));
        // #7477 / #3994: Crystal Barricade stops noncombat damage to their other creatures, and a Bolt does not kill the 0/4 itself
        l.add(noPlay("7477", "burn is not cast when the only creature it could hurt is the Crystal Barricade that survives it", Fid.EXACT, M1, true, "Lightning Bolt",
                c -> { c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Birds of Paradise", c.opp); c.bf("Crystal Barricade", c.opp); }));
        l.add(noPlay("3994-barricade", "Lightning Bolt at a 0/4 Crystal Barricade that keeps their other creature safe", Fid.EXACT, M1, true, "Lightning Bolt",
                c -> { c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Crystal Barricade", c.opp); c.bf("Grizzly Bears", c.opp); }));
        l.add(noPlay("3994-barricade-prowess", "A prowess creature is no reason to Bolt a 0/4 Crystal Barricade in the main phase", Fid.APPROX, M1, true, "Lightning Bolt",
                c -> { c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Monastery Swiftspear", c.ai); c.bf("Crystal Barricade", c.opp); c.bf("Grizzly Bears", c.opp); }));
        // ComputerUtilCard.useRemovalNow decides whether a removal spell is cast now with MyRandom (chance < value): a Bolt at a vanilla
        // Grizzly Bears is held about a third of the time. The control pins every draw to 0 (the chance succeeds), or it is flaky.
        l.add(new Scenario("3994-killable", "control: a Lightning Bolt still goes at a creature it kills (should play Lightning Bolt)", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Grizzly Bears", c.opp); },
                c -> {
                    final java.util.Random previous = forge.util.MyRandom.getRandom();
                    // MyRandom wraps what it is given and draws only delegate.nextInt(): that is the one method to override (every
                    // nextFloat/nextInt(bound)/nextDouble of the wrapper is computed from it), so 0 makes every chance roll succeed
                    forge.util.MyRandom.setRandom(new java.util.Random(0) {
                        @Override public int nextInt() { return 0; }
                    });
                    try {
                        return c.plays("Lightning Bolt") ? null : "AI did not play/activate Lightning Bolt" + c.why("Lightning Bolt");
                    } finally {
                        forge.util.MyRandom.setRandom(previous);
                    }
                }));
        l.add(noPlay("13011", "Ephemerate does not blink a creature whose ETB trigger is disabled", Fid.EXACT, M1, true, "Ephemerate",
                c -> { c.bf("Doorkeeper Thrull", c.opp); c.bf("Quantum Riddler", c.ai); c.bf("Plains", c.ai); c.hand("Ephemerate", c.ai); }));
        l.add(play("13011-protection", "Ephemerate still saves a creature from removal while ETB triggers are disabled", Fid.APPROX, M1, false, "Ephemerate",
                c -> { c.bf("Doorkeeper Thrull", c.opp); c.bf("Plains", c.ai); final Card bears = c.bf("Grizzly Bears", c.ai); c.hand("Ephemerate", c.ai); c.stack(c.opp, "Lightning Bolt", bears); }));
        l.add(noPlay("12930-ephemerate", "Ephemerate in its own upkeep with a Grizzly Bears to blink: wait for the main phase", Fid.APPROX, "UPKEEP", true, "Ephemerate",
                c -> { c.bf("Grizzly Bears", c.ai); c.bf("Plains", c.ai); c.hand("Ephemerate", c.ai); }));
        l.add(noPlay("12930-kozileks-command", "Kozilek's Command in the player's draw step with a creature to exile: not now", Fid.APPROX, "DRAW", false, "Kozilek's Command",
                c -> { c.bf("Wastes", 4, c.ai); c.bf("Grizzly Bears", c.opp); c.hand("Kozilek's Command", c.ai); }));
        l.add(noPlay("12934-thraben-charm-yard", "Thraben Charm does not choose its graveyard-exile mode for a lone fetch land", Fid.APPROX, M1, true, "Thraben Charm",
                c -> { c.bf("Plains", c.ai); c.bf("Plains", c.ai); c.hand("Thraben Charm", c.ai); c.gy("Wooded Foothills", c.opp); }));
        l.add(new Scenario("12934-endurance-fetch", "Endurance resolves its mandatory ETB trigger without targeting a lone fetch land", Fid.APPROX, M1, true,
                c -> { c.gy("Wooded Foothills", c.opp); c.bf("Endurance", c.ai); },
                c -> {
                    final Card endurance = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Endurance".equals(card.getName())).findFirst().orElse(null);
                    if (endurance == null) { return "Endurance is missing"; }
                    final SpellAbility etb = c.triggerAbility(endurance, "TrigBottom");
                    if (etb == null) { return "Endurance's ETB ability is missing"; }
                    etb.setActivatingPlayer(c.ai);
                    if (!c.shouldRunAiTrigger(etb, true)) { return "AI declined Endurance's mandatory ETB trigger"; }
                    final Player target = etb.getTargets().getFirstTargetedPlayer();
                    return target == null ? null : "Endurance targeted " + target + " with only a fetch land to exile";
                }));
        l.add(new Scenario("12934-endurance-creature", "Endurance still targets a graveyard containing a creature worth protecting", Fid.APPROX, M1, true,
                c -> { c.gy("Griselbrand", c.opp); c.bf("Endurance", c.ai); },
                c -> {
                    final Card endurance = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Endurance".equals(card.getName())).findFirst().orElse(null);
                    if (endurance == null) { return "Endurance is missing"; }
                    final SpellAbility etb = c.triggerAbility(endurance, "TrigBottom");
                    if (etb == null) { return "Endurance's ETB ability is missing"; }
                    etb.setActivatingPlayer(c.ai);
                    if (!c.shouldRunAiTrigger(etb, true)) { return "AI declined Endurance's mandatory ETB trigger"; }
                    final Player target = etb.getTargets().getFirstTargetedPlayer();
                    return target == c.opp ? null : "Endurance should target the opponent's valuable graveyard, chose " + target;
                }));
        // The attack is declared in the declare attackers step: AiController.declareAttackers only commits the land creatures
        // (commitAttackers) in that phase, so a MAIN1 scenario never reaches the path that sent the Arbor in.
        l.add(new Scenario("12927-dryad-arbor", "Dryad Arbor does not attack into Lyra Dawnbringer (it is just killed)", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Gladecover Scout", c.ai); c.bf("Lyra Dawnbringer", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Dryad Arbor")) ? "Dryad Arbor attacked into Lyra" : null));
        l.add(new Scenario("12927-dryad-arbor-flatmc-off", "Same board with the plain heuristics only (no Monte Carlo): the Arbor stays home", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Gladecover Scout", c.ai); c.bf("Lyra Dawnbringer", c.opp); c.game.AI_FLAT_MONTE_CARLO = false; },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Dryad Arbor")) ? "Dryad Arbor attacked into Lyra without the rollouts" : null));
        // the report's own board: the other creatures stay home and the land creature goes in alone
        l.add(new Scenario("12927-dryad-arbor-alone", "Dryad Arbor is not sent into a Serra Angel alone while the other creatures stay home", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Gladecover Scout", c.ai); c.bf("Slippery Bogle", c.ai); c.bf("Serra Angel", c.opp); },
                c -> {
                    final List<Card> attackers = c.attackers();
                    return attackers.stream().anyMatch(a -> a.getName().equals("Dryad Arbor")) ? "Dryad Arbor attacked into the Serra Angel: " + attackers : null;
                }));
        // controls: the guard only refuses a plain gift, it is not a ban on land creatures attacking
        l.add(new Scenario("12927-control-no-blockers", "control: nothing can block, the Dryad Arbor still attacks", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Dryad Arbor")) ? null : "Dryad Arbor stayed home against an empty board"));
        l.add(new Scenario("12927-control-harmless-blocker", "control: the only blocker is a 0/8 wall that cannot kill it, the Dryad Arbor still attacks", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Wall of Stone", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Dryad Arbor")) ? null : "Dryad Arbor stayed home against a blocker that cannot hurt it"));
        // Flat MC must not call back an attacker the basic heuristics chose when the full legal block is harmless.
        l.add(new Scenario("FMC-attack-20-power", "Flat MC keeps a 20/20 that survives every legal block", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.game.AI_FLAT_MONTE_CARLO = true;
                    final Card giant = c.bf("Grizzly Bears", c.ai);
                    c.counters(giant, CounterEnumType.P1P1, 18);
                    c.bf("Grizzly Bears", c.opp);
                },
                c -> {
                    final Card giant = c.ai.getCreaturesInPlay().stream()
                            .filter(card -> "Grizzly Bears".equals(card.getName()) && card.getCounters(CounterEnumType.P1P1) == 18)
                            .findFirst().orElse(null);
                    final List<Card> attackers = c.attackers();
                    return giant != null && attackers.contains(giant) ? null
                            : "Flat MC withdrew the 20/20 even though no legal block can kill it: " + attackers;
                }));
        // A normal-damage deathtouch block kills the trampler only after its assigned excess damage has also been dealt.
        l.add(new Scenario("FMC-attack-20-power-trample", "Flat MC keeps a 20/20 trampler that deals lethal damage through a deathtouch blocker", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.game.AI_FLAT_MONTE_CARLO = true;
                    final Card dreadmaw = c.bf("Colossal Dreadmaw", c.ai);
                    c.counters(dreadmaw, CounterEnumType.P1P1, 14);
                    c.bf("Savannah Lions", c.ai);
                    final Card support = c.bf("Grizzly Bears", c.ai);
                    c.counters(support, CounterEnumType.P1P1, 29);
                    c.bf("Deadly Recluse", c.opp);
                    c.opp.setLife(18, null); // two damage assigned to the blocker, eighteen trample damage is lethal
                },
                c -> {
                    final Card dreadmaw = c.ai.getCreaturesInPlay().stream()
                            .filter(card -> "Colossal Dreadmaw".equals(card.getName())).findFirst().orElse(null);
                    final List<Card> attackers = c.attackers();
                    return dreadmaw != null && attackers.contains(dreadmaw) ? null
                            : "Flat MC withdrew the 20/20 trampler even though it assigns lethal trample damage: " + attackers;
                }));
        // a creature with zero power and no effect of its own has no reason to attack: another attacker's "Whenever ~ attacks" must not make it one
        l.add(new Scenario("zero-power-attacker", "Spellskite (0/4) stays home when Goblin Guide, with an attack trigger of its own, attacks", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Goblin Guide", c.ai); c.bf("Spellskite", c.ai); },
                c -> {
                    final List<Card> attackers = c.attackers();
                    if (attackers.stream().noneMatch(a -> a.getName().equals("Goblin Guide"))) { return "setup: Goblin Guide did not attack, the scenario proves nothing: " + attackers; }
                    return attackers.stream().anyMatch(a -> a.getName().equals("Spellskite")) ? "Spellskite attacked with no power and no effect: " + attackers : null;
                }));
        l.add(new Scenario("zero-power-attacker-alone", "Spellskite (0/4) alone never attacks", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Spellskite", c.ai); },
                c -> c.attackers().isEmpty() ? null : "Spellskite attacked alone: " + c.attackers()));
        l.add(new Scenario("zero-power-battle-cry", "control: Spellskite attacks next to a battle cry creature, which gives it +1/+0", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Accorder Paladin", c.ai); c.bf("Spellskite", c.ai); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Spellskite")) ? null : "Spellskite stayed home although battle cry makes it a 1/4 attacker"));
        l.add(new Scenario("zero-power-aerial-guide", "Spellskite (0/4) stays home next to Aerial Guide: flying is no damage", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Aerial Guide", c.ai); c.bf("Spellskite", c.ai); },
                c -> {
                    final List<Card> attackers = c.attackers();
                    if (attackers.stream().noneMatch(a -> a.getName().equals("Aerial Guide"))) { return "setup: Aerial Guide did not attack, the scenario proves nothing: " + attackers; }
                    return attackers.stream().anyMatch(a -> a.getName().equals("Spellskite")) ? "Spellskite attacked for a trigger that adds no power: " + attackers : null;
                }));
        l.add(new Scenario("zero-power-doran", "control: Doran, the Siege Tower (0/5, damage equal to toughness) attacks into an empty board", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Doran, the Siege Tower", c.ai); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Doran, the Siege Tower")) ? null : "Doran stayed home although it deals 5 damage"));
        // the attack trigger of another attacker can aim at the candidate: Wildwood Mentor puts +X/+X on another attacking creature
        l.add(new Scenario("zero-power-targeted-trigger", "Spellskite (0/4) attacks next to Wildwood Mentor, whose trigger pumps another attacker", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Wildwood Mentor", c.ai); c.bf("Spellskite", c.ai); },
                c -> {
                    final List<Card> attackers = c.attackers();
                    if (attackers.stream().noneMatch(a -> a.getName().equals("Wildwood Mentor"))) { return "setup: Wildwood Mentor did not attack, the scenario proves nothing: " + attackers; }
                    return attackers.stream().anyMatch(a -> a.getName().equals("Spellskite")) ? null : "Spellskite stayed home although Wildwood Mentor's trigger would pump it: " + attackers;
                }));
        // Manabarbs: the lands that pay for a spell cost life, and the AI ran into it until it died
        l.add(noPlay("manabarbs-low-life", "At 3 life under Manabarbs the AI does not pay four lands for a Hill Giant", Fid.APPROX, "MAIN2", true, "Hill Giant",
                c -> { c.ai.setLife(3, null); c.bf("Mountain", 4, c.ai); c.hand("Hill Giant", c.ai); c.bf("Manabarbs", c.opp); }));
        l.add(play("manabarbs-healthy", "At 20 life under Manabarbs a cheap creature is still cast", Fid.APPROX, "MAIN2", true, "Savannah Lions",
                c -> { c.bf("Plains", 3, c.ai); c.hand("Savannah Lions", c.ai); c.bf("Manabarbs", c.opp); }));
        l.add(play("manabarbs-answer", "At 4 life the AI still casts Disenchant on the Manabarbs", Fid.APPROX, M1, true, "Disenchant",
                c -> { c.ai.setLife(4, null); c.bf("Plains", 2, c.ai); c.hand("Disenchant", c.ai); c.bf("Manabarbs", c.opp); }));
        l.add(play("manabarbs-creature-mana", "Mana from a creature costs no life: the Elf pays the {G} of a Scryb Sprites", Fid.APPROX, "MAIN2", true, "Scryb Sprites",
                c -> { c.ai.setLife(3, null); c.bf("Plains", c.ai); c.bf("Llanowar Elves", c.ai); c.hand("Scryb Sprites", c.ai); c.bf("Manabarbs", c.opp); }));
        // review of the Manabarbs patch: the estimate is the payment that the AI would make (colours, creature mana, multi-mana lands),
        // the life budget buys the cheapest lands first, and only a removal that is really aimed at the source is exempt
        l.add(new Scenario("manabarbs-estimate-colour", "A white spell needs a Plains tapped: the Elves cannot pay the {W}, so it costs a life", Fid.APPROX, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.bf("Forest", 2, c.ai); c.bf("Llanowar Elves", c.ai); c.bf("Manabarbs", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Savannah Lions", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int d = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return d == 1 ? null : "{W} should cost 1 life, the estimate is " + d;
                }));
        l.add(new Scenario("manabarbs-estimate-elves", "The Elves pay the {G} of Grizzly Bears, one land pays the {1}", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Llanowar Elves", c.ai); c.bf("Manabarbs", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int d = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return d == 1 ? null : "the Elves and one land pay it (1 life), the estimate is " + d;
                }));
        l.add(new Scenario("manabarbs-estimate-multi", "A land that makes two mana is tapped once: Mind Stone ({2}) from Ancient Tomb costs Manabarbs 1 plus its own 2", Fid.APPROX, M1, true,
                c -> { c.bf("Ancient Tomb", c.ai); c.bf("Manabarbs", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Mind Stone", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int d = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return d == 3 ? null : "Mind Stone ({2}) from the Tomb is one tap: Manabarbs 1 + the Tomb's own 2, the estimate is " + d;
                }));
        l.add(new Scenario("manabarbs-pain-colourless", "Karplusan Forest tapped for its colourless ability costs only Manabarbs (1), Mountain 1 more", Fid.APPROX, M1, true,
                c -> { c.bf("Karplusan Forest", c.ai); c.bf("Mountain", c.ai); c.bf("Manabarbs", c.opp); c.hand("Mind Stone", c.ai); },
                c -> {
                    final SpellAbility sa = c.hand("Mind Stone", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int d = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return d == 2 ? null : "the colourless ability should cost 1 and the Mountain 1, the estimate is " + d;
                }));
        l.add(new Scenario("manabarbs-pain-coloured", "The {G} of Karplusan Forest also hurts (1 + 1), Mountain adds 1", Fid.APPROX, M1, true,
                c -> { c.bf("Karplusan Forest", c.ai); c.bf("Mountain", c.ai); c.bf("Manabarbs", c.opp); c.hand("Grizzly Bears", c.ai); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int d = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return d == 3 ? null : "Forest {G} (2) + Mountain (1) expected, the estimate is " + d;
                }));
        l.add(new Scenario("manabarbs-pain-river", "Underground River's coloured ability counts its own damage under Manabarbs", Fid.APPROX, M1, true,
                c -> { c.bf("Underground River", c.ai); c.bf("Island", c.ai); c.bf("Manabarbs", c.opp); c.hand("Mind Stone", c.ai); },
                c -> {
                    final SpellAbility sa = c.hand("Mind Stone", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int d = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return d == 2 ? null : "colourless River (1) + Island (1) expected, the estimate is " + d;
                }));
        l.add(new Scenario("manabarbs-gorm-needs-two", "Gorm the Great must be blocked by two creatures: one blocker cannot stop it", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(6, null); c.bf("Forest", 2, c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp);
                       c.bf("Glorious Anthem", 2, c.opp); c.bf("Gorm the Great", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the lone Bears was counted as blocking Gorm";
                }));
        l.add(new Scenario("manabarbs-dictate-threat", "Dictate of the Twin Gods doubles the next attack: a 3/3 hits for 6", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(10, null); c.bf("Forest", 2, c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp);
                       c.bf("Dictate of the Twin Gods", c.opp); c.bf("Hill Giant", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the doubled combat damage was not in the reserve";
                }));
        l.add(new Scenario("manabarbs-doomed-blocker", "A Grizzly Bears with lethal damage marked does not block next turn", Fid.APPROX, "MAIN2", true,
                c -> { c.ai.setLife(6, null); c.bf("Forest", 2, c.ai); c.bf("Grizzly Bears", c.ai).setDamage(2); c.hand("Grizzly Bears", c.ai);
                       c.bf("Manabarbs", c.opp); c.bf("Craw Wurm", c.opp); },
                c -> {
                    SpellAbility sa = null;
                    for (final Card k : c.ai.getCardsIn(ZoneType.Hand)) { sa = k.getFirstSpellAbility(); }
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the dying Bears was counted as a blocker";
                }));
        l.add(new Scenario("manabarbs-indestructible-blocker", "A Darksteel Myr with lethal damage marked survives and still blocks the Hill Giant", Fid.APPROX, "MAIN2", true,
                c -> { c.ai.setLife(5, null); c.bf("Mountain", c.ai); c.bf("Plains", c.ai); c.bf("Darksteel Myr", c.ai).setDamage(1); c.hand("Boros Swiftblade", c.ai);
                       c.bf("Manabarbs", c.opp); c.bf("Hill Giant", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Boros Swiftblade", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? "the indestructible Myr was dropped as a blocker" : null;
                }));
        l.add(new Scenario("manabarbs-doran-threat", "Under Doran, the Siege Tower a 0/5 deals 5 in combat: it is a threat", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(7, null); c.bf("Forest", 2, c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp); c.bf("Doran, the Siege Tower", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "Doran assigns damage by toughness: 5 next turn was not in the reserve";
                }));
        l.add(new Scenario("manabarbs-arcades-defender", "Under Arcades a Wall of Stone attacks for its toughness", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(8, null); c.bf("Forest", 2, c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp); c.bf("Arcades, the Strategist", c.opp); c.bf("Wall of Stone", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the defender that Arcades lets attack was left out of the reserve";
                }));
        l.add(new Scenario("manabarbs-regenerating-victim", "A Hill Giant with a regeneration shield is not removed by a Lightning Bolt: it still attacks", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(4, null); c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Manabarbs", c.opp); c.bf("Hill Giant", c.opp).incShieldCount(); },
                c -> {
                    final SpellAbility sa = c.hand("Lightning Bolt", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Hill Giant")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the shielded Hill Giant was counted as removed by the Bolt";
                }));
        l.add(new Scenario("deathtouch-plan-stays-consistent", "The Craw Wurm that stays home does not send a Grizzly Bears alone into the blocker meant for it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Craw Wurm", c.ai); c.bf("Grizzly Bears", c.ai); c.bf("Typhoid Rats", c.opp); },
                c -> {
                    final boolean bears = c.attackers().stream().anyMatch(a -> a.getName().equals("Grizzly Bears"));
                    final boolean wurm = c.attackers().stream().anyMatch(a -> a.getName().equals("Craw Wurm"));
                    return bears && !wurm ? "the Bears went in alone against the blocker that was counted as busy with the Wurm" : null;
                }));
        // ---- pumps that cannot matter: Chameleon Colossus pumped while it was tapped when the opponent attacked
        final Setup tappedColossus = c -> {
            c.bf("Forest", 4, c.ai); c.bf("Chameleon Colossus", c.ai).setTapped(true);
            final Card att = c.bf("Hill Giant", c.opp);
            final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(noPlay("pump-tapped-after-blocks", "A tapped Colossus is no blocker: no +4/+4 once the blockers are declared", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Chameleon Colossus", tappedColossus));
        l.add(noPlay("pump-tapped-before-blocks", "A tapped Colossus cannot block: no +4/+4 when the attackers are declared", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", false,
                "Chameleon Colossus", tappedColossus));
        l.add(noPlay("pump-after-combat", "No +4/+4 in the second main phase: nothing is left to fight", Fid.APPROX, "MAIN2", true, "Chameleon Colossus",
                c -> { c.bf("Forest", 4, c.ai); c.bf("Chameleon Colossus", c.ai); c.bf("Hill Giant", c.opp); }));
        l.add(noPlay("pump-spell-tapped", "Giant Growth on a tapped creature of the AI's, with a Hill Giant attacking", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false, "Giant Growth",
                c -> { tappedColossus.run(c); c.hand("Giant Growth", c.ai); }));
        l.add(play("pump-blocker-in-combat", "The Colossus that blocks a Craw Wurm is pumped: that is the fight", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false, "Chameleon Colossus",
                c -> {
                    c.bf("Forest", 4, c.ai);
                    final Card blocker = c.bf("Chameleon Colossus", c.ai);
                    final Card att = c.bf("Craw Wurm", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(play("sakura-tribe-elder-after-block", "Sakura-Tribe Elder cashes in after blocking a creature that would kill it", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false, "Sakura-Tribe Elder", c -> {
                    c.bf("Forest", c.ai); c.lib("Forest", c.ai);
                    final Card blocker = c.bf("Sakura-Tribe Elder", c.ai);
                    final Card attacker = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp);
                    combat.addAttacker(attacker, c.ai);
                    combat.addBlocker(attacker, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("sakura-tribe-elder-keeps-profitable-trade", "Sakura-Tribe Elder does not sacrifice itself when its block also kills the attacker", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false, "Sakura-Tribe Elder", c -> {
                    c.lib("Forest", c.ai);
                    final Card blocker = c.bf("Sakura-Tribe Elder", c.ai);
                    final Card attacker = c.bf("Sakura-Tribe Elder", c.opp);
                    final Combat combat = new Combat(c.opp);
                    combat.addAttacker(attacker, c.ai);
                    combat.addBlocker(attacker, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("sakura-tribe-elder-stays-to-stop-trample", "Sakura-Tribe Elder blocks a trampler instead of sacrificing itself and letting all damage through", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false, "Sakura-Tribe Elder", c -> {
                    c.lib("Forest", c.ai);
                    final Card blocker = c.bf("Sakura-Tribe Elder", c.ai);
                    final Card attacker = c.bf("Colossal Dreadmaw", c.opp);
                    final Combat combat = new Combat(c.opp);
                    combat.addAttacker(attacker, c.ai);
                    combat.addBlocker(attacker, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(play("spore-frog-after-block-trample", "Spore Frog uses its combat-damage prevention after blocking a trampler", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false, "Spore Frog", c -> {
                    c.ai.setLife(4, null);
                    final Card blocker = c.bf("Spore Frog", c.ai);
                    final Card attacker = c.bf("Colossal Dreadmaw", c.opp);
                    final Combat combat = new Combat(c.opp);
                    combat.addAttacker(attacker, c.ai);
                    combat.addBlocker(attacker, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("goblin-legionnaire-insufficient-trample-prevention", "Goblin Legionnaire does not sacrifice itself for a two-damage shield that still leaves lethal trample damage", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false, "Goblin Legionnaire", c -> {
                    c.ai.setLife(2, null);
                    c.bf("Plains", c.ai); // can pay the white activation cost
                    final Card blocker = c.bf("Goblin Legionnaire", c.ai);
                    final Card attacker = c.bf("Colossal Dreadmaw", c.opp);
                    final Combat combat = new Combat(c.opp);
                    combat.addAttacker(attacker, c.ai);
                    combat.addBlocker(attacker, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        // ---- bounce: a tempo play, not for the creature that gives them another trigger
        l.add(noPlay("bounce-vendilion-clique", "Unsummon on a Vendilion Clique: they cast it again and look at another hand", Fid.APPROX, M1, true, "Unsummon",
                c -> { c.bf("Island", 2, c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Unsummon", c.ai); c.bf("Vendilion Clique", c.opp); }));
        l.add(noPlay("bounce-mulldrifter", "Unsummon on a Mulldrifter: they draw two cards again", Fid.APPROX, M1, true, "Unsummon",
                c -> { c.bf("Island", 2, c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Unsummon", c.ai); c.bf("Mulldrifter", c.opp); }));
        l.add(noPlay("bounce-snapcaster", "Unsummon on a Snapcaster Mage: flash and a trigger", Fid.APPROX, M1, true, "Unsummon",
                c -> { c.bf("Island", 2, c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Unsummon", c.ai); c.bf("Snapcaster Mage", c.opp); }));
        l.add(play("bounce-saves-blocker", "Unsummon on the Craw Wurm that would kill the blocker", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false, "Unsummon",
                c -> {
                    c.bf("Island", c.ai); c.hand("Unsummon", c.ai);
                    final Card blocker = c.bf("Grizzly Bears", c.ai);
                    final Card att = c.bf("Craw Wurm", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(new Scenario("bounce-value", "Which permanents of the opponent a bounce is worth a card for", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Vendilion Clique", c.opp); c.bf("Mulldrifter", c.opp); c.bf("Snapcaster Mage", c.opp);
                    c.bf("Llanowar Elves", c.opp); c.bf("Craw Wurm", c.opp); c.bf("Forest", c.opp); c.bf("Gaea's Revenge", c.opp);
                    c.counters(c.bf("Grizzly Bears", c.opp), CounterEnumType.P1P1, 2);
                },
                c -> {
                    final StringBuilder bad = new StringBuilder();
                    final java.util.Map<String, Boolean> expected = new java.util.HashMap<>();
                    expected.put("Vendilion Clique", false);   // flash and a trigger
                    expected.put("Mulldrifter", false);        // draws two again
                    expected.put("Snapcaster Mage", false);    // flash and a trigger
                    expected.put("Llanowar Elves", false);     // costs one mana to cast again
                    expected.put("Craw Wurm", true);           // six mana for a vanilla body
                    expected.put("Gaea's Revenge", true);      // flash alone is no reason: five mana to cast again, no trigger
                    expected.put("Forest", true);              // a land drop
                    expected.put("Grizzly Bears", true);       // loses its counters
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        final Boolean want = expected.get(k.getName());
                        if (want != null && BounceValue.worthBouncing(c.ai, k) != want) { bad.append(k.getName()).append(" expected ").append(want).append("; "); }
                    }
                    return bad.length() == 0 ? null : bad.toString();
                }));
        // ---- counterspells: not for a bluff, for what matters
        final Setup baitOnStack = c -> {
            c.bf("Island", 2, c.ai); c.hand("Counterspell", c.ai);
            final Card tapped = c.bf("Hill Giant", c.opp); tapped.setTapped(true);
            c.bf("Mountain", c.opp);
            c.stack(c.opp, "Giant Growth", tapped);
        };
        l.add(noPlay("counter-bait-pump", "Giant Growth on a tapped creature outside combat is a bluff: no Counterspell", Fid.APPROX, M1, false, "Counterspell", baitOnStack));
        l.add(play("counter-creature", "A Craw Wurm on the stack is worth the Counterspell", Fid.APPROX, M1, false, "Counterspell",
                c -> { c.bf("Island", 2, c.ai); c.hand("Counterspell", c.ai); c.stack(c.opp, "Craw Wurm"); }));
        l.add(new Scenario("counter-pump-in-combat", "A Giant Growth on the creature that is blocked is no bluff, on the tapped one it is", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> {
                    c.bf("Island", 2, c.ai); c.hand("Counterspell", c.ai);
                    final Card att = c.bf("Hill Giant", c.opp);
                    final Card idle = c.bf("Grizzly Bears", c.opp); idle.setTapped(true);
                    final Card blocker = c.bf("Craw Wurm", c.ai);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                    c.stack(c.opp, "Giant Growth", att);
                },
                c -> {
                    final SpellAbility pump = c.game.getStack().peekAbility();
                    if (PlayRelevance.isBait(c.ai, pump)) { return "the pump on the attacker in combat was taken for a bluff"; }
                    final Card idle = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Grizzly Bears")).findFirst().get();
                    return PlayRelevance.combatRelevant(idle) ? "a tapped creature that is not in the fight counted as part of it" : null;
                }));
        l.add(new Scenario("shock-pays-for-curve", "Plenty of life and a four-drop that needs the untapped land: pay", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == true ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-dual-source", "A dual land only pays for one coloured shard", Fid.EXACT, M1, true,
                c -> { c.bf("Underground Sea", c.ai); c.hand("Baleful Strix", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? "the AI counted Underground Sea as both a blue and a black mana source" : null;
                }));
        l.add(new Scenario("shock-phyrexian-life-budget", "Do not spend life on a shockland if it is needed for a Phyrexian cost", Fid.EXACT, M1, true,
                c -> { c.ai.setLife(12, null); c.bf("Mountain", 3, c.ai); c.hand("Phyrexian Metamorph", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? "the AI paid 2 life for the Foundry and left no life to pay Phyrexian Metamorph's blue symbol" : null;
                }));
        l.add(new Scenario("shock-karns-sylex-phyrexian", "Do not use the life alternative for Phyrexian Metamorph under Karn's Sylex", Fid.EXACT, M1, true,
                c -> { c.ai.setLife(14, null); c.bf("Mountain", 2, c.ai); c.bf("Karn's Sylex", c.ai); c.bf("Grizzly Bears", c.opp);
                       c.hand("Phyrexian Metamorph", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? "the AI treated Metamorph's Phyrexian blue symbol as payable with life despite Karn's Sylex" : null;
                }));
        l.add(new Scenario("shock-low-life", "At 11 life the Foundry enters tapped, whatever is in hand", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(11, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-just-enough-life", "At 12 life the four-drop is worth it (10 is the floor)", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(12, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == true ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-burn-in-hand", "Lightning Helix is held for their turn: no life for an untapped land", Fid.APPROX, M1, true,
                c -> { c.bf("Plains", c.ai); c.hand("Lightning Helix", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-flash-creature", "A flash creature is held too: Vendilion Clique does not make it worth the life", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 2, c.ai); c.hand("Vendilion Clique", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-threatened", "Their Craw Wurm and Hill Giant hit for nine: stay above 14, so 15 life does not pay", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(15, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai); c.bf("Craw Wurm", c.opp); c.bf("Hill Giant", c.opp); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-threat-handled", "The same board at 20 life pays", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(20, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai); c.bf("Craw Wurm", c.opp); c.bf("Hill Giant", c.opp); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == true ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-one-drop-healthy", "With 20 life even a one-drop on curve is worth it", Fid.APPROX, M1, true,
                c -> { c.hand("Grim Lavamancer", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == true ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-one-drop-low", "With 13 life a one-drop is not worth 2 life", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(13, null); c.hand("Grim Lavamancer", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-nothing-to-cast", "No card that needs the land this turn: tapped", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("shock-aura-no-creature", "An Aura with nothing to enchant is no reason to pay", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 2, c.ai); c.hand("Rancor", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        // 12929 (again): an opposing creature is no target for Rancor, so the shockland must still enter tapped
        l.add(new Scenario("12929-aura-opp-creature-only", "Rancor and a 2-drop in hand, only the opponent has a creature: the shockland enters tapped", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Birds of Paradise", c.opp); c.hand("Rancor", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI paid 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        // 12986: Malevolent Rumble's Spawn pays for a second spell, so the third Overgrown Tomb is worth the two life
        l.add(new Scenario("12986-rumble-shockland", "Two Tombs and Malevolent Rumble with Emperor of Bones in hand: the third Tomb is worth two life", Fid.APPROX, M1, true,
                c -> { c.bf("Overgrown Tomb", 2, c.ai); c.hand("Malevolent Rumble", c.ai); c.hand("Emperor of Bones", c.ai); c.hand("Overgrown Tomb", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Overgrown Tomb")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? null : "the AI let the third Overgrown Tomb enter tapped (life " + c.ai.getLife() + ")";
                }));
        l.add(play("12986-rumble-first", "With three untapped lands, Malevolent Rumble is cast before Emperor of Bones: the Spawn pays for it", Fid.APPROX,
                M1, true, "Malevolent Rumble", c -> {
                    c.bf("Overgrown Tomb", 3, c.ai); c.hand("Malevolent Rumble", c.ai); c.hand("Emperor of Bones", c.ai);
                    c.lib("Forest", 4, c.ai);
                }));
        // a curse Aura (Pacifism: AttachAILogic Curse, no IsCurse parameter) goes on an opponent's creature, a buff Aura on the AI's own
        l.add(new Scenario("aura-curse-opp-creature", "Pacifism in hand and an opposing creature: the shockland is worth the two life", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", c.ai); c.bf("Birds of Paradise", c.opp); c.hand("Pacifism", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == true ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        // a hexproof creature matches Pacifism's ValidTgts but cannot be targeted, so it is no reason to pay for the shockland
        l.add(new Scenario("aura-curse-opp-hexproof-only", "Pacifism in hand and only an opposing hexproof creature: the shockland enters tapped", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", c.ai); c.bf("Gladecover Scout", c.opp); c.hand("Pacifism", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI paid 2 life for the Sacred Foundry to cast Pacifism on a hexproof creature (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("aura-curse-own-creature-only", "Pacifism in hand and only an own creature: it is no reason to pay for the shockland", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", c.ai); c.bf("Birds of Paradise", c.ai); c.hand("Pacifism", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays == false ? null : "the AI " + (pays ? "paid" : "did not pay") + " 2 life for the Sacred Foundry (life " + c.ai.getLife() + ")";
                }));
        // 12982: a spell that only aims at the AI's own permanents is no reason to pay for the land
        l.add(new Scenario("12982-ephemerate-fountain", "Hallowed Fountain and Ephemerate on turn one with no creature: the Fountain enters tapped", Fid.APPROX, M1, true,
                c -> { c.hand("Ephemerate", c.ai); c.hand("Hallowed Fountain", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Hallowed Fountain")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? "the AI paid 2 life for a Hallowed Fountain with only Ephemerate and no creature" : null;
                }));
        // 12984: a Plains and green one-drops
        l.add(new Scenario("12984-wrong-colour-land", "A Plains and green one-drops is no keep", Fid.APPROX, M1, true,
                c -> { for (int i = 0; i < 20; i++) { c.lib("Forest", c.ai); c.lib("Llanowar Elves", c.ai); } },
                c -> {
                    for (final String n : new String[] { "Plains", "Llanowar Elves", "Llanowar Elves", "Elvish Mystic", "Elvish Mystic", "Fyndhorn Elves" }) { c.hand(n, c.ai); }
                    final DeckPlan plan = DeckPlan.forSetting("auto", c.ai);
                    return OpeningHand.keep(c.ai, c.ai.getCardsIn(ZoneType.Hand), 0, true, plan, 4) ? "kept a Plains with green one-drops" : null;
                }));
        l.add(new Scenario("shock-colour-sources", "Swamp, Forest and a Sacred Foundry for Geralf's Messenger: one black source is not BBB", Fid.APPROX, M1, true,
                c -> { c.bf("Swamp", c.ai); c.bf("Forest", c.ai); c.hand("Geralf's Messenger", c.ai); c.hand("Sacred Foundry", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? "paid 2 life for a Sacred Foundry that cannot make black for Geralf's Messenger" : null;
                }));
        l.add(new Scenario("shock-colour-sources-enough", "Two Swamps and an Overgrown Tomb for Geralf's Messenger: the third black source is worth the life", Fid.APPROX, M1, true,
                c -> { c.bf("Swamp", 2, c.ai); c.hand("Geralf's Messenger", c.ai); c.hand("Overgrown Tomb", c.ai); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Overgrown Tomb")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    final boolean pays = new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null);
                    return pays ? null : "did not pay 2 life for the third black source (life " + c.ai.getLife() + ")";
                }));
        l.add(new Scenario("12984-hybrid-keep", "Three Plains and Kitchen Finks: the hybrid cost is white, a keep", Fid.APPROX, M1, true,
                c -> { for (int i = 0; i < 20; i++) { c.lib("Plains", c.ai); c.lib("Kitchen Finks", c.ai); } },
                c -> {
                    for (final String n : new String[] { "Plains", "Plains", "Plains", "Kitchen Finks", "Kitchen Finks", "Plains", "Kitchen Finks" }) { c.hand(n, c.ai); }
                    final DeckPlan plan = DeckPlan.forSetting("auto", c.ai);
                    return OpeningHand.keep(c.ai, c.ai.getCardsIn(ZoneType.Hand), 0, true, plan, 4) ? null : "sent back Plains and Kitchen Finks, a hybrid cost that white pays";
                }));
        // ---- which creatures a pump can still matter to (before / after the attackers and the blockers are declared)
        l.add(new Scenario("relevance-attacker-before-declaring", "Own turn, declare attackers, none declared yet: the untapped Colossus can still attack", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Chameleon Colossus", c.ai); c.game.getPhaseHandler().setCombat(new Combat(c.ai)); },
                c -> PlayRelevance.combatRelevant(c.ai.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "an untapped creature that can attack was ruled out"));
        l.add(new Scenario("relevance-blocker-before-blocks", "Their declare attackers: the untapped Colossus can still block", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", false,
                c -> { c.bf("Chameleon Colossus", c.ai); final Card att = c.bf("Craw Wurm", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> PlayRelevance.combatRelevant(c.ai.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "an untapped creature that can block was ruled out"));
        l.add(new Scenario("relevance-tapped-before-blocks", "Their declare attackers: the tapped Colossus cannot block", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", false,
                c -> { c.bf("Chameleon Colossus", c.ai).setTapped(true); final Card att = c.bf("Craw Wurm", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> PlayRelevance.combatRelevant(c.ai.getCardsIn(ZoneType.Battlefield).get(0)) ? "a tapped creature counted as a blocker" : null));
        l.add(new Scenario("relevance-blockers-declared", "After the blocks the one that blocks is in the fight, the one that stays out is not", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { final Card blocker = c.bf("Craw Wurm", c.ai); c.bf("Grizzly Bears", c.ai); final Card att = c.bf("Hill Giant", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker); c.game.getPhaseHandler().setCombat(combat); },
                c -> {
                    for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
                        final boolean want = k.getName().equals("Craw Wurm");
                        if (PlayRelevance.combatRelevant(k) != want) { return k.getName() + (want ? " blocks and was ruled out" : " does not block and was counted"); }
                    }
                    return null;
                }));
        l.add(new Scenario("relevance-main-phase", "Before combat an untapped creature can matter, a tapped one cannot", Fid.APPROX, M1, true,
                c -> { c.bf("Chameleon Colossus", c.ai); c.bf("Grizzly Bears", c.ai).setTapped(true); },
                c -> {
                    for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
                        final boolean want = k.getName().equals("Chameleon Colossus");
                        if (PlayRelevance.combatRelevant(k) != want) { return k.getName() + " was judged " + !want; }
                    }
                    return null;
                }));
        l.add(new Scenario("pump-in-response-to-burn", "A pump in response to burn is not outside combat: the toughness can save the creature", Fid.APPROX, M1, true,
                c -> { c.bf("Forest", c.ai); final Card giant = c.bf("Hill Giant", c.ai); giant.setTapped(true); c.hand("Giant Growth", c.ai); c.stack(c.opp, "Lightning Bolt", giant); },
                c -> {
                    final SpellAbility sa = c.hand("Giant Growth", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return PlayRelevance.pointlessPump(c.ai, sa) == null ? null : "a pump with burn on the stack was thrown out";
                }));
        l.add(new Scenario("counter-pump-in-response", "The opponent's pump in response to burn is not a bluff", Fid.APPROX, M1, false,
                c -> { c.bf("Island", 2, c.ai); c.hand("Counterspell", c.ai); final Card g = c.bf("Hill Giant", c.opp); g.setTapped(true);
                       c.stack(c.opp, "Lightning Bolt", c.ai); c.stack(c.opp, "Giant Growth", g); },
                c -> PlayRelevance.isBait(c.ai, c.game.getStack().peekAbility()) ? "a pump on top of a spell was taken for a bluff" : null));
        // ---- bounce: the attacker that is lethal, and the one that is not
        l.add(new Scenario("bounce-lethal-attacker", "A Vendilion Clique that is lethal is worth bouncing: without it the AI lives", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setLife(3, null); final Card clique = c.bf("Vendilion Clique", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(clique, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.worthBouncing(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "the lethal Clique was refused"));
        l.add(new Scenario("bounce-irrelevant-attacker", "A Vendilion Clique beside a Craw Wurm that is lethal anyway: bouncing it saves nothing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setLife(5, null); final Card clique = c.bf("Vendilion Clique", c.opp); final Card wurm = c.bf("Craw Wurm", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(clique, c.ai); combat.addAttacker(wurm, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> {
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Vendilion Clique") && BounceValue.worthBouncing(c.ai, k)) { return "bounced the Clique although the Wurm kills anyway"; }
                    }
                    return null;
                }));
        l.add(aimed("bounce-prefers-craw-wurm", "Mulldrifter and Craw Wurm: the Wurm is the one to send back", Fid.APPROX, M1, true, "Unsummon", "Craw Wurm",
                c -> { c.bf("Island", 2, c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Unsummon", c.ai); c.bf("Mulldrifter", c.opp); c.bf("Craw Wurm", c.opp); }));
        // ---- which spell on the stack is worth the counterspell
        l.add(new Scenario("counter-value-removal-aim", "A Terminate on the AI's creature outranks a Terminate on their own", Fid.APPROX, M1, false,
                c -> { c.bf("Grizzly Bears", c.ai); c.bf("Hill Giant", c.opp); c.hand("Terminate", c.opp); c.hand("Terminate", c.opp); },
                c -> {
                    final Card mine = c.ai.getCardsIn(ZoneType.Battlefield).get(0), theirs = c.opp.getCardsIn(ZoneType.Battlefield).get(0);
                    final java.util.List<Card> terminates = new java.util.ArrayList<>(c.opp.getCardsIn(ZoneType.Hand));
                    final SpellAbility onMine = terminates.get(0).getFirstSpellAbility(), onTheirs = terminates.get(1).getFirstSpellAbility();
                    onMine.setActivatingPlayer(c.opp); onMine.getTargets().add(mine);
                    onTheirs.setActivatingPlayer(c.opp); onTheirs.getTargets().add(theirs);
                    return PlayRelevance.stackValue(c.ai, onMine) > PlayRelevance.stackValue(c.ai, onTheirs) ? null
                            : "removal on their own creature was valued like removal on the AI's";
                }));
        // ---- shocklands: what the opponent can really hit for next turn
        l.add(new Scenario("shock-tapped-attackers-untap", "Their tapped Craw Wurm and Hill Giant untap before they attack: 15 life does not pay", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(15, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai);
                       c.bf("Craw Wurm", c.opp).setTapped(true); c.bf("Hill Giant", c.opp).setTapped(true); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    return new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null)
                            ? "paid with nine power ready to untap against 15 life" : null;
                }));
        l.add(new Scenario("shock-blockers-cover", "Two untapped Grizzly Bears stop the Wurm and the Giant: 12 life pays", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(12, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai);
                       c.bf("Grizzly Bears", 2, c.ai); c.bf("Craw Wurm", c.opp); c.bf("Hill Giant", c.opp); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    return new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null)
                            ? null : "refused although the blockers stop everything";
                }));
        l.add(new Scenario("shock-defender-ignored", "A Wall of Stone cannot attack: it adds nothing to the threat", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(12, null); c.bf("Mountain", 3, c.ai); c.hand("Hill Giant", c.ai); c.hand("Sacred Foundry", c.ai); c.bf("Wall of Stone", c.opp); },
                c -> {
                    final Card land = c.ai.getCardsIn(ZoneType.Hand).stream().filter(k -> k.getName().equals("Sacred Foundry")).findFirst().get();
                    final SpellAbility re = land.getReplacementEffects().get(0).ensureAbility();
                    re.setActivatingPlayer(c.ai);
                    return new forge.ai.ability.TapAi().willPayUnlessCost(c.ai, re, AbilityUtils.calculateUnlessCost(re, "PayLife<2>", false), false, null)
                            ? null : "a defender was counted as an attacker";
                }));
        // ---- who can still take part in a fight: summoning sickness and defender are no part of it
        l.add(new Scenario("relevance-sick-and-defender", "Before combat on their own turn a summoning-sick creature and a Wall of Stone cannot attack: a pump is wasted on them", Fid.APPROX, M1, true,
                c -> { c.bf("Chameleon Colossus", c.ai).setSickness(true); c.bf("Wall of Stone", c.ai); },
                c -> {
                    for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
                        if (PlayRelevance.combatRelevant(k)) { return k.getName() + " cannot attack but was counted"; }
                    }
                    return null;
                }));
        l.add(new Scenario("pump-keyword-only", "Arnjlot's Ascent grants flying and no P/T: it is not a combat pump to be thrown out", Fid.APPROX, "MAIN2", true,
                c -> { c.bf("Arnjlot's Ascent", c.ai); c.bf("Hill Giant", c.ai).setTapped(true); },
                c -> {
                    final Card ascent = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Arnjlot's Ascent")).findFirst().get();
                    final SpellAbility sa = ascent.getSpellAbilities().stream().filter(SpellAbility::isActivatedAbility).findFirst().get();
                    sa.setActivatingPlayer(c.ai);
                    return PlayRelevance.pointlessPump(c.ai, sa) == null ? null : "a keyword grant was classified as a +X/+X pump";
                }));
        // ---- a blocked trampler can still be lethal; a blocked one without trample cannot
        l.add(new Scenario("bounce-blocked-trampler", "Ghalta (12/12 trample) blocked by a Grizzly Bears still kills the AI at 5: worth bouncing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setLife(5, null); final Card bears = c.bf("Grizzly Bears", c.ai); final Card ghalta = c.bf("Ghalta, Stampede Tyrant", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(ghalta, c.ai); combat.addBlocker(ghalta, bears); c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.worthBouncing(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "the lethal blocked trampler was refused"));
        l.add(new Scenario("bounce-blocked-no-trample", "A Crested Herdcaller (trample) blocked by a Craw Wurm deals nothing through: with an ETB it is not worth bouncing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setLife(5, null); final Card wurm = c.bf("Craw Wurm", c.ai); final Card herd = c.bf("Crested Herdcaller", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(herd, c.ai); combat.addBlocker(herd, wurm); c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.worthBouncing(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? "bounced an attacker that the block stops completely" : null));
        l.add(new Scenario("bounce-lethal-infect", "An unblocked infect attacker that takes the AI from 9 to 10 poison is worth bouncing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setPoisonCounters(9, c.opp); final Card elf = c.bf("Glistener Elf", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(elf, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.savesTheCombat(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "the lethal poison attacker was not recognized"));
        l.add(new Scenario("bounce-poison-danger-floor", "An infect attack from 7 to 8 poison crosses the AI's nonlethal danger floor", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setPoisonCounters(7, c.opp); final Card elf = c.bf("Glistener Elf", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(elf, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.savesTheCombat(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "the nonlethal poison danger was not recognized"));
        l.add(new Scenario("bounce-blocked-infect-trampler", "Blightsteel Colossus still deals lethal poison through a Grizzly Bears blocker", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setPoisonCounters(9, c.opp); final Card blocker = c.bf("Grizzly Bears", c.ai); final Card colossus = c.bf("Blightsteel Colossus", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(colossus, c.ai); combat.addBlocker(colossus, blocker); combat.setBlocked(colossus, true);
                       c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.savesTheCombat(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "the blocked infect trampler's poison damage was missed"));
        l.add(new Scenario("bounce-double-strike-lethal", "An unblocked double-striker that deals lethal damage is worth bouncing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.ai.setLife(2, null); final Card blade = c.bf("Boros Swiftblade", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(blade, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> BounceValue.savesTheCombat(c.ai, c.opp.getCardsIn(ZoneType.Battlefield).get(0)) ? null : "double-strike damage was not included in the combat forecast"));
        // ---- Zagorka, Mother of Sanctum: the land is not worth an attack that never comes
        final java.util.function.Function<Ctx, SpellAbility> sanctum = c -> {
            final Card z = c.bf("Zagorka, Mother of Sanctum", c.opp);
            return z.getTriggers().get(0).ensureAbility().getAdditionalAbility("RepeatSubAbility");
        };
        l.add(new Scenario("zagorka-declines-with-attackers", "With a Grizzly Bears that can attack next turn the AI does not take the Sanctum", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Forest", 3, c.ai); c.bf("Grizzly Bears", c.ai); },
                c -> new forge.ai.ability.TokenAi().confirmAction(c.ai, sanctum.apply(c), null, "", null) ? "took the land and gave up its attack" : null));
        l.add(new Scenario("zagorka-accepts-without-attackers", "With nothing that could attack the land is free", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Forest", 3, c.ai); },
                c -> new forge.ai.ability.TokenAi().confirmAction(c.ai, sanctum.apply(c), null, "", null) ? null : "refused a free land with no attacker"));
        l.add(new Scenario("zagorka-declines-flooded", "Seven lands already: another adds nothing, no creature or not", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Forest", 7, c.ai); },
                c -> new forge.ai.ability.TokenAi().confirmAction(c.ai, sanctum.apply(c), null, "", null) ? "took a land at seven" : null));
        l.add(new Scenario("zagorka-controller-takes-it", "Her controller always takes the Sanctum", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Forest", 7, c.opp); c.bf("Grizzly Bears", c.opp); },
                c -> new forge.ai.ability.TokenAi().confirmAction(c.opp, sanctum.apply(c), null, "", null) ? null : "Zagorka's controller refused"));
        l.add(new Scenario("temple-of-the-false-god-last", "Turn one with the Temple and four Mountains in hand: the Temple is not the land drop", Fid.APPROX, M1, true,
                c -> { c.hand("Temple of the False God", c.ai); c.hand("Mountain", c.ai); c.hand("Mountain", c.ai); c.hand("Mountain", c.ai);
                       c.hand("Mountain", c.ai); c.hand("Goblin Guide", c.ai); },
                c -> {
                    final List<Card> drops = c.landPlays();
                    return !drops.isEmpty() && drops.get(0).getName().equals("Temple of the False God") ? "played the Temple on turn one" : null;
                }));
        l.add(new Scenario("birthing-ritual-legend-copy", "Phelia in play and another Phelia among the seven: the copy is no reward (legend rule), a different creature is", Fid.APPROX, "END_OF_TURN", true,
                c -> { c.bf("Phelia, Exuberant Shepherd", c.ai); c.lib("Phelia, Exuberant Shepherd", c.ai); c.lib("Grizzly Bears", c.ai); },
                c -> {
                    final Card phelia = c.ai.getCardsIn(ZoneType.Library).stream().filter(k -> k.getName().startsWith("Phelia")).findFirst().get();
                    final Card bears = c.ai.getCardsIn(ZoneType.Library).stream().filter(k -> k.getName().equals("Grizzly Bears")).findFirst().get();
                    final Card inPlay = c.ai.getCardsIn(ZoneType.Battlefield).get(0);
                    if (!forge.ai.ability.DigAi.legendIsAlreadyHere(c.ai, phelia, null)) { return "a second Phelia was thought fine"; }
                    if (forge.ai.ability.DigAi.legendIsAlreadyHere(c.ai, phelia, inPlay)) { return "the Phelia that is sacrificed still counted"; }
                    return forge.ai.ability.DigAi.legendIsAlreadyHere(c.ai, bears, null) ? "a plain creature was called a legend copy" : null;
                }));
        l.add(play("forcefield-unblocked", "Forcefield: one unblocked Hill Giant is a reason to pay one mana", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false, "Forcefield",
                c -> { c.bf("Mountain", 5, c.ai); c.bf("Forcefield", c.ai); final Card att = c.bf("Hill Giant", c.opp);
                       final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.setBlocked(att, false); c.game.getPhaseHandler().setCombat(combat); }));
        l.add(new Scenario("attack-deal-nothing-to-attack-with", "The Second Doctor / Advokist: nothing that could attack, so take the card or the counters", Fid.APPROX, "END_OF_TURN", false,
                c -> { },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) == true ? null : "the deal was judged wrongly (should be taken)"));
        l.add(new Scenario("attack-deal-small-attack", "One Grizzly Bears against 20 life is a small attack: take the card", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Grizzly Bears", c.ai); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) == true ? null : "the deal was judged wrongly (should be taken)"));
        l.add(new Scenario("attack-deal-real-attack", "Three Hill Giants against 20 life and no blockers is the plan: refuse", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Hill Giant", 3, c.ai); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) == false ? null : "the deal was judged wrongly (should be refused)"));
        l.add(new Scenario("attack-deal-blocked-anyway", "Three Hill Giants against three blockers get nowhere: take the card", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Hill Giant", 3, c.ai); c.bf("Hill Giant", 3, c.opp); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) == true ? null : "the deal was judged wrongly (should be taken)"));
        l.add(new Scenario("attack-deal-lethal", "Three Grizzly Bears against 5 life is lethal: refuse", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(5, null); c.bf("Grizzly Bears", 3, c.ai); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) == false ? null : "the deal was judged wrongly (should be refused)"));
        l.add(new Scenario("attack-deal-blocked-lethal", "Three 2/2 attackers against three 3/3 blockers: the nominal six damage is stopped", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(5, null); c.bf("Grizzly Bears", 3, c.ai); c.bf("Hill Giant", 3, c.opp); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) ? null : "suitable blockers stop the nominally lethal attack"));
        l.add(new Scenario("attack-deal-incompatible-blockers", "Three Wind Drakes against three ground blockers: the blockers cannot stop the lethal attack", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(5, null); c.bf("Wind Drake", 3, c.ai); c.bf("Hill Giant", 3, c.opp); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) ? "ground blockers were incorrectly counted against flying attackers" : null));
        l.add(new Scenario("attack-deal-double-strike-lethal", "A double striker deals both combat-damage steps", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(3, null); c.bf("Mirran Crusader", c.ai); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) ? "double-strike damage was counted only once" : null));
        l.add(new Scenario("attack-deal-trample-lethal", "A trampler gets lethal excess damage through its blocker", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(3, null); c.bf("Colossal Dreadmaw", c.ai); c.bf("Grizzly Bears", c.opp); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) ? "trample damage through the blocker was ignored" : null));
        l.add(new Scenario("attack-deal-trample-extra-blockers", "The defender may use multiple blockers to stop a trampler", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(5, null); c.bf("Colossal Dreadmaw", c.ai); c.bf("Grizzly Bears", 3, c.opp); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) ? null : "additional legal blockers were not assigned to stop trample"));
        l.add(new Scenario("attack-deal-assign-as-unblocked", "An attacker that assigns damage as unblocked still hits the player when blocked", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.opp.setLife(5, null); c.bf("Thorn Elemental", c.ai); c.bf("Grizzly Bears", c.opp); },
                c -> AttackRestrictionDeal.worthTaking(c.ai, c.opp) ? "damage-as-unblocked was incorrectly treated as stopped by a blocker" : null));
        // ---- Peace in Our Time: the real beginning-of-combat trigger fires on the AI's turn and the AI answers "may draw"
        final java.util.function.BiFunction<Integer, Boolean, Setup> peaceBoard = (peaceCounters, aiOwnsPeace) -> c -> {
            c.lib("Plains", 10, c.ai);
            c.counters(c.bf("Peace in Our Time", aiOwnsPeace ? c.ai : c.opp), CounterEnumType.PEACE, peaceCounters);
        };
        l.add(new Scenario("peace-lethal-attack", "Peace in Our Time: three Hill Giants against 5 life is lethal, so the AI does not take the card", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.opp.setLife(5, null); c.bf("Hill Giant", 3, c.ai); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-real-attack", "Peace in Our Time: three Hill Giants against 20 life is the plan, so the AI does not take the card", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.bf("Hill Giant", 3, c.ai); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-small-attack", "Peace in Our Time: a lone Grizzly Bears is not worth giving up a card for, so the AI draws", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.bf("Grizzly Bears", c.ai); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-opponents-twelfth-counter", "Peace in Our Time: the draw would put the twelfth counter on the opponent's enchantment, so the AI does not take it", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(11, false).run(c); c.bf("Grizzly Bears", c.ai); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-opponents-eleventh-counter", "Peace in Our Time: control, the eleventh counter on the opponent's enchantment is still fine to give", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(10, false).run(c); c.bf("Grizzly Bears", c.ai); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-own-twelfth-counter", "Peace in Our Time: the draw is the AI's own twelfth counter, so it takes the card even though it would rather attack", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(11, true).run(c); c.bf("Hill Giant", 3, c.ai); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-own-twelfth-counter-lethal", "Peace in Our Time: a lethal attack still beats the AI's own twelfth counter", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(11, true).run(c); c.opp.setLife(5, null); c.bf("Hill Giant", 3, c.ai); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-commander-damage-lethal", "Peace in Our Time: a commander that has dealt 19 damage already kills with 3 more, whatever the life total", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.game.getRules().addAppliedVariant(forge.game.GameType.Commander); c.opp.setLife(40, null);
                       final Card giant = c.bf("Hill Giant", c.ai); giant.setCommander(true); c.opp.addCommanderDamage(giant, 19); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-commander-infect-damage-lethal", "Peace in Our Time: 18 previous commander damage plus 3 Infect damage is lethal without reaching the poison limit", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.game.getRules().addAppliedVariant(forge.game.GameType.Commander); c.opp.setLife(40, null);
                       final Card giant = c.bf("Hill Giant", c.ai); giant.addIntrinsicKeyword("Infect"); giant.setCommander(true);
                       c.opp.addCommanderDamage(giant, 18); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-commander-trample-attack-trigger-lethal", "Peace in Our Time: a blocked trampling commander gets its predicted attack-trigger bonus before commander damage is checked", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.game.getRules().addAppliedVariant(forge.game.GameType.Commander);
                    c.opp.setLife(40, null);
                    final Card commander = c.bf("Grizzly Bears", c.ai);
                    commander.addIntrinsicKeyword("Trample");
                    commander.setCommander(true);
                    c.opp.addCommanderDamage(commander, 19);
                    // Renegade Warlord's battle cry gives other attacking creatures +1/+0. It is a legal,
                    // zero-power attacker here, so its trigger helps the commander without adding damage itself.
                    final Card warlord = c.bf("Renegade Warlord", c.ai);
                    warlord.addIntrinsicKeyword("Flying");
                    warlord.setBasePower(0);
                    c.bf("Memnite", c.opp);
                },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-trample-attack-trigger-life-lethal", "Peace in Our Time: a blocked trampler gets the attack-trigger bonus before ordinary life lethal is checked", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(3, null);
                    final Card trampler = c.bf("Hill Giant", c.ai); // 3 power; battle cry makes 3 trample through a 1/1
                    trampler.addIntrinsicKeyword("Trample");
                    final Card warlord = c.bf("Renegade Warlord", c.ai);
                    warlord.addIntrinsicKeyword("Flying");
                    warlord.setBasePower(0);
                    c.bf("Memnite", c.opp);
                },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-battle-only-trigger-not-counted-against-player",
                "Peace in Our Time: a Battle-only attack pump is not predicted when attacking a player", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.game.getRules().addAppliedVariant(forge.game.GameType.Commander);
                    c.opp.setLife(40, null);
                    final Card frontliner = c.bf("Thrashing Frontliner", c.ai);
                    frontliner.setCommander(true);
                    c.opp.addCommanderDamage(frontliner, 19);
                    c.bf("Memnite", c.opp);
                },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-player-opponent-trigger-counted",
                "Peace in Our Time: an attack trigger restricted to an opponent player is included in the lethal estimate", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(3, null);
                    final Card commander = c.bf("Grizzly Bears", c.ai);
                    commander.addIntrinsicKeyword("Trample");
                    commander.setCommander(true);
                    final Card gahiji = c.bf("Gahiji, Honored One", c.ai);
                    gahiji.setTapped(true); // its trigger still applies, but Gahiji itself is not an attacker
                    c.bf("Memnite", c.opp);
                },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-blocked-trampler-ignores-attacker-unblocked-pump",
                "Peace in Our Time: a blocked trampler does not receive an AttackerUnblocked pump", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(3, null);
                    final Card dwellers = c.bf("Murk Dwellers", c.ai);
                    dwellers.addIntrinsicKeyword("Trample");
                    c.bf("Memnite", c.opp);
                },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-zero-power-unblocked-pump-is-lethal",
                "Peace in Our Time: a zero power attacker is lethal through its AttackerUnblocked pump", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(2, null);
                    c.bf("Murk Dwellers", c.ai).setBasePower(0); // only the unblocked pump deals damage
                },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-zero-power-unblocked-pump-blocked",
                "Peace in Our Time: control: blocked, the zero power attacker gets no pump", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(2, null);
                    c.bf("Murk Dwellers", c.ai).setBasePower(0); // only the unblocked pump deals damage
                    c.bf("Memnite", c.opp);
                },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-phased-out-blocker-does-not-stop-lethal-attack",
                "Peace in Our Time: a phased-out creature cannot block the AI's lethal attack", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(3, null);
                    c.bf("Hill Giant", c.ai);
                    c.bf("Grizzly Bears", c.opp).setPhasedOut(c.opp);
                },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-animated-factory-blocks-lethal-attack",
                "Peace in Our Time: an opponent's animated Mishra's Factory can block the predicted lethal attack when another land pays", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(3, null);
                    c.bf("Hill Giant", c.ai);
                    c.bf("Mishra's Factory", c.opp);
                    c.bf("Mountain", c.opp); // pay for animation without tapping the Factory
                },
                c -> {
                    final Card factory = AiAttackController.getPotentialCombatCreatures(c.opp).stream()
                            .filter(k -> k.isCreature() && "Mishra's Factory".equals(k.getName()))
                            .findFirst().orElse(null);
                    return factory == null || factory.isTapped()
                            ? "setup: the Factory should be available as an untapped blocker" : peaceTrigger(c, true);
                }));
        l.add(new Scenario("peace-animated-factory-taps-itself-to-block",
                "Peace in Our Time: a Factory with no other mana source is not an available blocker", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(3, null);
                    c.bf("Hill Giant", c.ai);
                    c.bf("Mishra's Factory", c.opp); // the opponent's only mana source
                },
                c -> {
                    final String failure = factoryPaysForItself(c, c.opp);
                    return failure != null ? failure : peaceTrigger(c, false);
                }));
        l.add(new Scenario("peace-animated-factory-can-attack-this-turn",
                "Peace in Our Time: the AI includes its own animated Mishra's Factory in the current-turn attack when another land pays", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(2, null);
                    c.bf("Mishra's Factory", c.ai);
                    c.bf("Mountain", c.ai); // pay for animation without tapping the Factory
                },
                c -> {
                    final Card factory = AiAttackController.getPotentialCombatCreatures(c.ai).stream()
                            .filter(k -> k.isCreature() && "Mishra's Factory".equals(k.getName()))
                            .findFirst().orElse(null);
                    return factory == null || factory.isTapped()
                            ? "setup: the Factory should be available as an untapped attacker" : peaceTrigger(c, false);
                }));
        l.add(new Scenario("peace-animated-factory-taps-itself-to-attack",
                "Peace in Our Time: a Factory with no other mana source is not an available attacker", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> {
                    peaceBoard.apply(0, false).run(c);
                    c.opp.setLife(2, null);
                    c.bf("Mishra's Factory", c.ai); // the AI's only mana source
                },
                c -> {
                    final String failure = factoryPaysForItself(c, c.ai);
                    return failure != null ? failure : peaceTrigger(c, true);
                }));
        l.add(new Scenario("peace-nonlethal-infect", "Peace in Our Time: 8 Infect damage against 1 poison counter is not lethal but is worth more than a card", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.opp.setLife(40, null); c.opp.setCounters(CounterEnumType.POISON, 1);
                       final Card giant = c.bf("Hill Giant", c.ai); giant.addIntrinsicKeyword("Infect"); giant.setBasePower(8); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-small-infect", "Peace in Our Time: control, 2 Infect damage is a small attack, so the AI draws", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.opp.setLife(40, null);
                       final Card bears = c.bf("Grizzly Bears", c.ai); bears.addIntrinsicKeyword("Infect"); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-commander-damage-progress", "Peace in Our Time: 3 more damage from a commander that already dealt 10 is real progress towards 21", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.game.getRules().addAppliedVariant(forge.game.GameType.Commander); c.opp.setLife(40, null);
                       final Card giant = c.bf("Hill Giant", c.ai); giant.setCommander(true); c.opp.addCommanderDamage(giant, 10); },
                c -> peaceTrigger(c, false)));
        l.add(new Scenario("peace-commander-damage-per-commander", "Peace in Our Time: control, damage dealt by another commander does not count for the attacking one", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.game.getRules().addAppliedVariant(forge.game.GameType.Commander); c.opp.setLife(40, null);
                       final Card other = c.bf("Grizzly Bears", c.ai); other.setCommander(true); other.setTapped(true); c.opp.addCommanderDamage(other, 10);
                       c.bf("Hill Giant", c.ai).setCommander(true); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-commander-fresh", "Peace in Our Time: control, the same commander with no damage dealt yet is a small attack against 40 life, so the AI draws", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.game.getRules().addAppliedVariant(forge.game.GameType.Commander); c.opp.setLife(40, null); c.bf("Hill Giant", c.ai).setCommander(true); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-commander-damage-not-applied", "Peace in Our Time: control, Brawl has no commander damage, so 19 dealt before changes nothing", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.opp.setLife(40, null); c.game.getRules().addAppliedVariant(forge.game.GameType.Brawl);
                       final Card giant = c.bf("Hill Giant", c.ai); giant.setCommander(true); c.opp.addCommanderDamage(giant, 19); },
                c -> peaceTrigger(c, true)));
        l.add(new Scenario("peace-commander-damage-constructed", "Peace in Our Time: Constructed does not use commander damage as a loss condition", Fid.APPROX, "COMBAT_BEGIN", true,
                c -> { peaceBoard.apply(0, false).run(c); c.opp.setLife(40, null);
                       final Card giant = c.bf("Hill Giant", c.ai); giant.setCommander(true); c.opp.addCommanderDamage(giant, 18); },
                c -> peaceTrigger(c, true)));
        // ---- the real cards that offer "take X, then you can't attack me": The Second Doctor, Orzhov Advokist, Willie Lumpkin
        final java.util.function.Function<Ctx, SpellAbility> doctor = c -> c.bf("The Second Doctor", c.opp).getTriggers().get(0).ensureAbility();
        final java.util.function.Function<Ctx, SpellAbility> advokist = c -> c.bf("Orzhov Advokist", c.opp).getTriggers().get(0).ensureAbility();
        final java.util.function.Function<Ctx, SpellAbility> willie = c -> {
            final SpellAbility effect = c.bf("Willie Lumpkin, Postman", c.opp).getTriggers().get(0).ensureAbility().getSubAbility();
            effect.setActivatingPlayer(c.opp);
            return effect;
        };
        final java.util.function.BiFunction<Ctx, SpellAbility, Boolean> willieDraws = (c, sa) ->
                new forge.ai.ability.EffectAi().willPayUnlessCost(c.ai, sa, forge.game.cost.Cost.Zero, false,
                        new forge.util.collect.FCollection<Player>(c.ai));
        final Setup bigBoard = c -> c.bf("Hill Giant", 3, c.ai);
        final Setup wallOnly = c -> c.bf("Wall of Stone", c.ai); // cannot attack: nothing is given up
        l.add(new Scenario("second-doctor-takes-card-free", "The Second Doctor: with nothing that could attack, the AI draws", Fid.APPROX, "END_OF_TURN", false, wallOnly,
                c -> new forge.ai.ability.DrawAi().confirmAction(c.ai, doctor.apply(c), null, "", null) ? null : "refused a free card"));
        l.add(new Scenario("second-doctor-refuses-card-for-attack", "The Second Doctor: three Hill Giants ready to attack are worth more than a card", Fid.APPROX, "END_OF_TURN", false, bigBoard,
                c -> new forge.ai.ability.DrawAi().confirmAction(c.ai, doctor.apply(c), null, "", null) ? "drew and gave up its attack" : null));
        l.add(new Scenario("advokist-takes-counters-free", "Orzhov Advokist: with only a Wall the AI takes the counters", Fid.APPROX, "END_OF_TURN", false, wallOnly,
                c -> new forge.ai.ability.ChooseCardAi().chooseSingleCard(c.ai, advokist.apply(c), c.ai.getCreaturesInPlay(), true, null, null) != null ? null : "refused free counters"));
        l.add(new Scenario("advokist-refuses-counters-for-attack", "Orzhov Advokist: three Hill Giants ready to attack, so no counters and no restriction", Fid.APPROX, "END_OF_TURN", false, bigBoard,
                c -> new forge.ai.ability.ChooseCardAi().chooseSingleCard(c.ai, advokist.apply(c), c.ai.getCreaturesInPlay(), true, null, null) == null ? null : "took the counters and gave up its attack"));
        l.add(new Scenario("willie-draws-free", "Willie Lumpkin: with nothing that could attack, the AI takes the card", Fid.APPROX, "END_OF_TURN", false, wallOnly,
                c -> willieDraws.apply(c, willie.apply(c)) ? null : "refused a free card"));
        l.add(new Scenario("willie-refuses-card-for-attack", "Willie Lumpkin: three Hill Giants ready to attack are worth more than a card", Fid.APPROX, "END_OF_TURN", false, bigBoard,
                c -> willieDraws.apply(c, willie.apply(c)) ? "drew and gave up its attack" : null));
        l.add(new Scenario("expedition-forest-before-fetch", "Khalni Heart Expedition one mana short: the untapped Forest is the land drop, not the fetch land", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", c.ai); c.hand("Wooded Foothills", c.ai); c.hand("Forest", c.ai); c.hand("Khalni Heart Expedition", c.ai);
                       c.hand("Sakura-Tribe Elder", c.ai); c.lib("Forest", c.ai); c.lib("Mountain", c.ai); },
                c -> {
                    final List<Card> drops = c.landPlays();
                    return !drops.isEmpty() && !drops.get(0).getName().equals("Forest") ? "played " + drops.get(0).getName() + " first" : null;
                }));
        l.add(new Scenario("land-creature-gift", "Dryad Arbor into a Serra Angel that kills it for nothing is a gift to the blocker", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Serra Angel", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Dryad Arbor")) ? "the Arbor was sent into a Serra Angel" : null));
        l.add(new Scenario("land-creature-all-out-gift", "Even at all-out aggression 5, Dryad Arbor stays home when a blocker kills it for free", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Serra Angel", c.opp); },
                c -> {
                    final Card arbor = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Dryad Arbor")).findFirst().get();
                    final AiAttackController attack = new AiAttackController(c.ai);
                    forceAttackAggression(attack, 5);
                    return attack.shouldAttack(arbor, c.opp.getCreaturesInPlay(), new Combat(c.ai), c.opp)
                            ? "the animated land was sent into a free kill at aggression 5" : null;
                }));
        l.add(new Scenario("land-creature-exalted-gate", "Only the dedicated Exalted strategy bypasses the animated-land gift guard", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Dryad Arbor", c.ai); c.bf("Serra Angel", c.opp); },
                c -> {
                    final Card arbor = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Dryad Arbor")).findFirst().get();
                    final Combat combat = new Combat(c.ai);
                    final boolean ordinary = AiAttackController.shouldDeclineLandGift(c.ai, arbor, combat, c.opp, false);
                    final boolean exalted = AiAttackController.shouldDeclineLandGift(c.ai, arbor, combat, c.opp, true);
                    return ordinary && !exalted ? null : "the land-gift guard was not limited to the explicit Exalted path";
                }));
        l.add(new Scenario("manabarbs-budget-order", "With 3 life the two basic lands (1 each) are kept, the nonbasic one (2 with Burning Earth) is dropped", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(3, null); c.bf("Plateau", c.ai); c.bf("Plains", 2, c.ai); c.bf("Manabarbs", c.opp); c.bf("Burning Earth", c.opp); },
                c -> {
                    final CardCollection sources = ComputerUtilMana.getAvailableManaSources(c.ai, true);
                    return sources.size() == 2 && sources.stream().noneMatch(k -> k.getName().equals("Plateau")) ? null
                            : "the cheap lands should buy the mana: " + sources;
                }));
        l.add(new Scenario("manabarbs-removal-other-target", "A Disenchant aimed at another permanent gets no exemption from the cost", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(3, null); c.bf("Plains", 2, c.ai); c.bf("Manabarbs", c.opp); c.bf("Sol Ring", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Disenchant", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Sol Ring")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "aimed at the Sol Ring it is no answer to the Manabarbs, but it was allowed";
                }));
        l.add(new Scenario("manabarbs-removal-aimed", "A Disenchant aimed at the Manabarbs itself is exempt", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(3, null); c.bf("Plains", 2, c.ai); c.bf("Manabarbs", c.opp); c.bf("Sol Ring", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Disenchant", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Manabarbs")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? "aimed at the Manabarbs it should be allowed" : null;
                }));
        // Machine God's Effigy copies as a non-creature: a vanilla 8/8 is only a mana rock then
        l.add(new Scenario("effigy-copy-value", "Machine God's Effigy copies what a non-creature does, not what a creature weighs", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); c.hand("Machine God's Effigy", c.ai); c.bf("Hill Giant", c.opp); c.bf("Mulldrifter", c.opp); c.bf("Glorious Anthem", c.opp); },
                c -> {
                    int bears = 0, drifter = 0;
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Hill Giant")) { bears = forge.ai.ability.CloneAi.nonCreatureCopyValue(c.ai, k); }
                        if (k.getName().equals("Mulldrifter")) { drifter = forge.ai.ability.CloneAi.nonCreatureCopyValue(c.ai, k); }
                    }
                    return bears > 0 ? "a vanilla creature is worth a copy (" + bears + ")" : drifter <= 0 ? "the enters trigger of Mulldrifter is worth nothing" : null;
                }));
        // the reserve is what the opponent hits for next turn: a tapped creature untaps
        l.add(noPlay("manabarbs-tapped-threat", "6 life, a tapped 6/4 on their side: two taps (2 life) would leave 4, not enough for its next attack", Fid.APPROX, "MAIN2", true, "Grizzly Bears",
                c -> { c.ai.setLife(6, null); c.bf("Forest", 2, c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp); c.bf("Craw Wurm", c.opp).setTapped(true); }));
        l.add(play("manabarbs-tapped-small", "6 life, a tapped 1/1 on their side: the same two taps are fine", Fid.APPROX, "MAIN2", true, "Grizzly Bears",
                c -> { c.ai.setLife(6, null); c.bf("Forest", 2, c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp); c.bf("Llanowar Elves", c.opp).setTapped(true); }));
        l.add(new Scenario("manabarbs-spent-dork", "A Llanowar Elves tapped to pay cannot also block the Craw Wurm", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(6, null); c.bf("Forest", c.ai); c.bf("Llanowar Elves", c.ai); c.hand("Grizzly Bears", c.ai); c.bf("Manabarbs", c.opp); c.bf("Craw Wurm", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Grizzly Bears", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the Elf was counted as a blocker even though it pays for the spell";
                }));
        l.add(new Scenario("manabarbs-trample-reserve", "A 2/2 blocker does not absorb all the damage from an 8/8 trampler", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(8, null); c.bf("Forest", 2, c.ai); c.bf("Llanowar Elves", c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Centaur Courser", c.ai); c.bf("Manabarbs", c.opp); c.bf("Terra Stomper", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Centaur Courser", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the estimate treated the Grizzly Bears as stopping all trample damage";
                }));
        l.add(new Scenario("manabarbs-menace-reserve", "A single blocker cannot block the opponent's menace creature", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(5, null); c.bf("Forest", 2, c.ai); c.bf("Llanowar Elves", c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Centaur Courser", c.ai); c.bf("Manabarbs", c.opp); c.bf("Boggart Brute", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Centaur Courser", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "one blocker was incorrectly counted against menace";
                }));
        l.add(new Scenario("manabarbs-removal-threat", "Doom Blade removes the only attacker before the life reserve is calculated", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(5, null); c.bf("Swamp", 2, c.ai); c.hand("Doom Blade", c.ai); c.bf("Manabarbs", c.opp); c.bf("Craw Wurm", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Doom Blade", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Craw Wurm")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? "the removed Craw Wurm was still counted as next-turn damage" : null;
                }));
        l.add(new Scenario("manabarbs-remove-one-source", "Destroying Manabarbs does not ignore a second source such as Burning Earth", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(5, null); c.bf("Plains", c.ai); c.bf("Plateau", c.ai); c.hand("Disenchant", c.ai); c.bf("Manabarbs", c.opp); c.bf("Burning Earth", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Disenchant", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Manabarbs")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "removing only Manabarbs incorrectly granted the life-to-one exception";
                }));
        l.add(new Scenario("manabarbs-remove-source-but-threat-remains", "Removing Manabarbs does not ignore a Craw Wurm that will attack next turn", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(4, null); c.bf("Plains", 2, c.ai); c.hand("Disenchant", c.ai); c.bf("Manabarbs", c.opp); c.bf("Craw Wurm", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Disenchant", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Manabarbs")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "the life-to-one exception ignored the Craw Wurm's next attack";
                }));
        l.add(new Scenario("manabarbs-indestructible-source", "Disenchant does not get the exception when Manabarbs is indestructible", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(4, null); c.bf("Plains", 2, c.ai); c.bf("Serra Angel", c.ai); c.hand("Disenchant", c.ai); c.bf("Manabarbs", c.opp); c.bf("Avacyn, Angel of Hope", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Disenchant", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    for (final Card k : c.opp.getCardsIn(ZoneType.Battlefield)) {
                        if (k.getName().equals("Manabarbs")) { sa.getTargets().add(k); }
                    }
                    return ActivationGuard.tooPainfulToPay(c.ai, sa) ? null : "an indestructible Manabarbs was treated as removed";
                }));
        l.add(new Scenario("manabarbs-ojer-replacement", "Ojer Axonil increases each Manabarbs trigger to its power", Fid.APPROX, M1, true,
                c -> { c.ai.setLife(10, null); c.bf("Mountain", 2, c.ai); c.hand("Mind Stone", c.ai); c.bf("Manabarbs", c.opp); c.bf("Ojer Axonil, Deepest Might", c.opp); },
                c -> {
                    final SpellAbility sa = c.hand("Mind Stone", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    final int damage = ComputerUtilMana.estimateTapDamage(c.ai, sa);
                    return damage == 8 ? null : "expected 8 damage from two taps with Ojer Axonil, estimated " + damage;
                }));
        // review of the Effigy patch: what the AI really becomes when the Effigy enters
        l.add(new Scenario("effigy-picks-etb", "The Effigy becomes a Mulldrifter (its enters trigger) and not the Hill Giant", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); c.bf("Hill Giant", c.opp); c.bf("Mulldrifter", c.opp); c.lib("Island", 8, c.ai); },
                c -> effigyBecame(c, "Mulldrifter")));
        l.add(new Scenario("effigy-declines-vanilla", "Only a vanilla creature on the table: the Effigy stays the rock that it is", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); c.bf("Craw Wurm", c.opp); },
                c -> effigyBecame(c, "Machine God's Effigy")));
        l.add(new Scenario("effigy-own-legend", "The AI has Kiora already: the copy of the opponent's Kiora would be lost to the legend rule", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); c.bf("Kiora, the Rising Tide", c.ai); c.bf("Kiora, the Rising Tide", c.opp); c.bf("Craw Wurm", c.opp); c.lib("Island", 8, c.ai); },
                c -> effigyBecame(c, "Machine God's Effigy")));
        l.add(new Scenario("effigy-copies-opp-legend", "Without a Kiora of its own the AI copies the opponent's one", Fid.APPROX, M1, true,
                c -> { c.bf("Island", 4, c.ai); c.bf("Kiora, the Rising Tide", c.opp); c.bf("Craw Wurm", c.opp); c.lib("Island", 8, c.ai); },
                c -> effigyBecame(c, "Kiora, the Rising Tide")));
        // a deathtouch blocker takes one attacker: it does not hold back a whole army
        l.add(new Scenario("deathtouch-swarm", "Four 2/2s attack into one Typhoid Rats: it can block only one", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Grizzly Bears", 4, c.ai); c.bf("Typhoid Rats", c.opp); },
                c -> c.attackers().size() < 2 ? "only " + c.attackers().size() + " attacked into a single deathtouch blocker" : null));
        l.add(new Scenario("deathtouch-lone", "A lone Hill Giant does not attack into the Typhoid Rats", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Hill Giant", c.ai); c.bf("Typhoid Rats", c.opp); },
                c -> c.attackers().isEmpty() ? null : "the Hill Giant attacked into a deathtouch blocker with nothing else"));
        // review of the deathtouch patch: only the blocks that are possible count, and only blockers that kill and die
        l.add(new Scenario("deathtouch-flyer", "A Serra Angel that the Rats cannot block attacks, the Hill Giant stays", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Serra Angel", c.ai); c.bf("Hill Giant", c.ai); c.bf("Typhoid Rats", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Serra Angel")) ? null : "the flyer did not attack past a ground deathtouch blocker"));
        l.add(new Scenario("deathtouch-protection", "White Knights with protection from black are not blocked by the Rats, they attack", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("White Knight", 2, c.ai); c.bf("Typhoid Rats", c.opp); },
                c -> c.attackers().isEmpty() ? "protection from black attackers stayed home against a black deathtouch blocker" : null));
        l.add(new Scenario("deathtouch-first-strike-wall", "Glissa (first strike, deathtouch) takes ONE Hill Giant: the other two still attack", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Hill Giant", 3, c.ai); c.bf("Glissa Sunslayer", c.opp); },
                c -> c.attackers().size() >= 2 ? null : "only " + c.attackers().size() + " of 3 Hill Giants attacked, she can block only one"));
        l.add(new Scenario("deathtouch-group-damage",
                "Two Grizzly Bears attack together into a Palace Guard with Gorgon's Head: combined damage kills it, but its 1 power only kills one",
                Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.bf("Grizzly Bears", 2, c.ai);

                    final Card guard = c.bf("Palace Guard", c.opp);
                    c.bf("Gorgon's Head", c.opp).attachToEntity(guard, null);
                },
                c -> {
                    final Card guard = c.opp.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> k.getName().equals("Palace Guard"))
                            .findFirst().orElse(null);

                    final Card head = c.opp.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> k.getName().equals("Gorgon's Head"))
                            .findFirst().orElse(null);

                    if (guard == null || head == null || !head.isAttachedToEntity(guard)) {
                        return "Gorgon's Head was not attached to Palace Guard";
                    }

                    if (!guard.hasKeyword("Deathtouch")) {
                        return "Gorgon's Head did not grant deathtouch to Palace Guard";
                    }

                    if (!guard.canBlockAny()) {
                        return "Palace Guard cannot block multiple attackers";
                    }

                    final long attackingBears = c.attackers().stream()
                            .filter(a -> a.getName().equals("Grizzly Bears"))
                            .count();

                    return attackingBears == 2 ? null
                            : "only " + attackingBears
                            + " of 2 Bears attacked; combined damage should kill the Guard";
                }));
        // #5907: removal that hands its victim's controller a land is a card spent to ramp them when it hits a mana dork
        l.add(noPlay("5907-path-hierarch", "Path to Exile against a lone Noble Hierarch only gives them a land", Fid.APPROX, M1, true, "Path to Exile",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Path to Exile", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(noPlay("5907-path-birds", "Path to Exile against a lone Birds of Paradise", Fid.APPROX, M1, true, "Path to Exile",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Path to Exile", c.ai); c.bf("Birds of Paradise", c.opp); }));
        l.add(noPlay("5907-erode-harbinger", "Erode against a lone Treefolk Harbinger only gives them a land", Fid.APPROX, M1, true, "Erode",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Erode", c.ai); c.bf("Treefolk Harbinger", c.opp); }));
        l.add(noPlay("5907-trophy-halfling", "Assassin's Trophy against a lone Delighted Halfling only gives them a land", Fid.APPROX, M1, true, "Assassin's Trophy",
                c -> { c.bf("Swamp", 2, c.ai); c.bf("Forest", 2, c.ai); c.hand("Assassin's Trophy", c.ai); c.bf("Delighted Halfling", c.opp); }));
        l.add(play("5907-path-angel", "Path to Exile still goes at a real threat", Fid.APPROX, M1, true, "Path to Exile",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Path to Exile", c.ai); c.bf("Baneslayer Angel", c.opp); }));
        l.add(aimed("5907-path-angel-not-dork", "Path to Exile at the Angel, not at the mana dork beside it", Fid.APPROX, M1, true, "Path to Exile", "Baneslayer Angel",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Path to Exile", c.ai); c.bf("Noble Hierarch", c.opp); c.bf("Baneslayer Angel", c.opp); }));
        l.add(play("5907-erode-serra", "Erode on a Serra Angel is worth the land", Fid.APPROX, M1, true, "Erode",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Erode", c.ai); c.bf("Serra Angel", c.opp); }));
        l.add(play("4430", "Elvish Piper when a creature is also castable", Fid.EXACT, M1, true, "Elvish Piper",
                c -> { c.bf("Forest", 3, c.ai); c.bf("Elvish Piper", c.ai); c.hand("Grizzly Bears", c.ai); c.hand("Craterhoof Behemoth", c.ai); }));
        l.add(new Scenario("4439", "Might of Old Krosa goes on the creature that is in combat", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> {
                    c.bf("Forest", c.ai); c.hand("Might of Old Krosa", c.ai);
                    final Card blocker = c.bf("Grizzly Bears", c.ai); c.bf("Llanowar Elves", c.ai);
                    final Card att = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                },
                c -> {
                    final SpellAbility sa = c.playOf("Might of Old Krosa");
                    if (sa == null) { return "not cast"; }
                    final Card t = c.target(sa);
                    return t != null && t.getName().equals("Grizzly Bears") ? null : "targeted " + t;
                }));
        // Mischievous Poltergeist (Pay 1 life: Regenerate) blocks something it cannot survive: one shield, paid once
        final Setup poltergeistBlocks = c -> {
            final Card blocker = c.bf("Mischievous Poltergeist", c.ai);
            final Card att = c.bf("Hill Giant", c.opp);
            final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(play("poltergeist-shield", "regenerates the blocker that would die (the first shield is worth the life)", Fid.EXACT, "COMBAT_DECLARE_BLOCKERS", false,
                "Mischievous Poltergeist", poltergeistBlocks));
        l.add(noPlay("poltergeist-shield-up", "no second shield for a blocker that already has one (it drained its life, 1 per pass)", Fid.EXACT, "COMBAT_DECLARE_BLOCKERS", false,
                "Mischievous Poltergeist", c -> { poltergeistBlocks.run(c);
                    c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Mischievous Poltergeist")).forEach(Card::incShieldCount); }));
        // the board before the spell: a creature that cannot hurt the AI (Spellskite, or anything under Moat) is not worth a wipe or removal
        l.add(noPlay("harmless-wrath", "Wrath of God for a lone Spellskite", Fid.EXACT, "MAIN2", true, "Wrath of God",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Wrath of God", c.ai); c.bf("Spellskite", c.opp); }));
        l.add(noPlay("harmless-wrath-moat", "Wrath of God for a creature that cannot attack because of Moat", Fid.EXACT, "MAIN2", true, "Wrath of God",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Wrath of God", c.ai); c.bf("Moat", c.ai); c.bf("Hill Giant", c.opp); }));
        l.add(noPlay("harmless-removal", "Doom Blade for a lone Spellskite", Fid.EXACT, "MAIN2", true, "Doom Blade",
                c -> { c.bf("Swamp", 2, c.ai); c.hand("Doom Blade", c.ai); c.bf("Spellskite", c.opp); }));
        l.add(play("harmful-wrath", "Wrath of God for three Hill Giants is still fine", Fid.EXACT, "MAIN2", true, "Wrath of God",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Wrath of God", c.ai); c.bf("Hill Giant", 3, c.opp); }));
        l.add(play("harmful-removal", "Doom Blade for a Hill Giant is still fine", Fid.EXACT, "MAIN2", true, "Doom Blade",
                c -> { c.bf("Swamp", 2, c.ai); c.hand("Doom Blade", c.ai); c.bf("Hill Giant", c.opp); }));
        // #12895 Crovax the Cursed: flying has to be there when the blockers are declared, and it never sacrifices itself for its own counter
        final Setup crovaxVsSerra = c -> {
            c.bf("Swamp", c.ai);
            c.counters(c.bf("Crovax the Cursed", c.ai), CounterEnumType.P1P1, 6);
            final Card serra = c.bf("Serra Angel", c.opp);
            final Combat combat = new Combat(c.opp); combat.addAttacker(serra, c.ai);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(play("12895-flying-before-blocks", "Crovax gains flying when the Serra Angel attacks, before blockers", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", false,
                "Crovax the Cursed", crovaxVsSerra));
        l.add(noPlay("12895-flying-after-blocks", "no flying for Crovax once the blockers are declared (too late to block)", Fid.EXACT, "COMBAT_DECLARE_BLOCKERS", false,
                "Crovax the Cursed", crovaxVsSerra));
        // keywords that win the fight (after the blocks, only for a creature that is in it) and keywords that decide the block (before it)
        final Setup impBlocks = c -> {
            c.bf("Swamp", c.ai);
            final Card blocker = c.bf("Fetid Imp", c.ai); final Card att = c.bf("Hill Giant", c.opp);
            final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(play("kw-deathtouch-blocker", "Fetid Imp blocks the Hill Giant: deathtouch makes it a trade", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Fetid Imp", impBlocks));
        l.add(noPlay("kw-deathtouch-not-in-combat", "Fetid Imp stays out of the fight: no deathtouch for nothing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Fetid Imp", c -> {
                    c.bf("Swamp", c.ai); c.bf("Fetid Imp", c.ai); final Card att = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(play("kw-indestructible-blocker", "Drudge Sentinel blocks the Hill Giant: indestructible saves it", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Drudge Sentinel", c -> {
                    c.bf("Swamp", 3, c.ai);
                    final Card blocker = c.bf("Drudge Sentinel", c.ai); final Card att = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("kw-indestructible-not-in-combat", "Drudge Sentinel is not in the fight and nothing threatens it", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Drudge Sentinel", c -> {
                    c.bf("Swamp", 3, c.ai); c.bf("Drudge Sentinel", c.ai); final Card att = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        final Setup askariAttacks = c -> {
            c.bf("Mountain", 2, c.ai);
            final Card askari = c.bf("Searing Spear Askari", c.ai); c.bf("Hill Giant", c.opp);
            final Combat combat = new Combat(c.ai); combat.addAttacker(askari, c.opp);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(play("kw-menace-before-blocks", "Searing Spear Askari attacks into a lone Hill Giant: menace before the blockers", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Searing Spear Askari", askariAttacks));
        l.add(noPlay("kw-menace-after-blocks", "no menace once the blockers are declared (too late)", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", true,
                "Searing Spear Askari", askariAttacks));
        // evasion before the blockers has to be worth it: the keyword must dodge the bad blocker, and the mana must be spare
        l.add(play("kw-fear-dodges", "Hooded Kavu attacks into a Hill Giant (red): fear dodges the bad block", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Hooded Kavu", c -> {
                    c.bf("Swamp", c.ai); final Card kavu = c.bf("Hooded Kavu", c.ai); c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.ai); combat.addAttacker(kavu, c.opp);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("kw-fear-black-blocker", "Hooded Kavu against a black Black Knight: fear changes nothing", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Hooded Kavu", c -> {
                    c.bf("Swamp", c.ai); final Card kavu = c.bf("Hooded Kavu", c.ai); c.bf("Black Knight", c.opp);
                    final Combat combat = new Combat(c.ai); combat.addAttacker(kavu, c.opp);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("kw-menace-two-blockers", "Searing Spear Askari against two Hill Giants: they can still double-block", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Searing Spear Askari", c -> {
                    c.bf("Mountain", 2, c.ai); final Card askari = c.bf("Searing Spear Askari", c.ai); c.bf("Hill Giant", c.opp); c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.ai); combat.addAttacker(askari, c.opp);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("kw-menace-mana-wanted", "Searing Spear Askari: the mana is for the Gray Ogre in hand, not for menace", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Searing Spear Askari", c -> {
                    c.bf("Mountain", 3, c.ai); final Card askari = c.bf("Searing Spear Askari", c.ai); c.bf("Hill Giant", c.opp);
                    c.hand("Gray Ogre", c.ai); // {2}{R}: castable with the three Mountains, but not with menace paid for first
                    final Combat combat = new Combat(c.ai); combat.addAttacker(askari, c.opp);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        // X spells: no Epiphany at the Drownyard for X=0 (it reveals one card), a random target stays random
        l.add(noPlay("omarthis-elesh-norn", "Omarthis with four lands under Elesh Norn: X=2 dies as it enters (-2/-2)", Fid.APPROX, "MAIN1", true,
                "Omarthis, Ghostfire Initiate", c -> { c.bf("Mountain", 4, c.ai); c.hand("Omarthis, Ghostfire Initiate", c.ai); c.bf("Elesh Norn, Grand Cenobite", c.opp); }));
        l.add(noPlay("fire-ice-not-at-the-face", "Fire // Ice in the second main phase against a player with no creatures: Fire is not thrown at their face", Fid.APPROX, "MAIN2", true,
                "Fire // Ice", c -> { c.bf("Mountain", c.ai); c.bf("Island", c.ai); c.hand("Fire // Ice", c.ai); c.hand("Grizzly Bears", c.ai); c.hand("Forest", c.ai); c.hand("Island", c.ai); }));
        l.add(play("fire-ice-cantrip-at-their-end", "Ice at the end of the opponent's turn: a card for two mana that were not used", Fid.APPROX, "END_OF_TURN", false,
                "Fire // Ice", c -> { c.bf("Mountain", c.ai); c.bf("Island", c.ai); c.hand("Fire // Ice", c.ai); c.bf("Forest", c.opp); }));
        l.add(noPlay("epiphany-x0", "Epiphany at the Drownyard with a single Island (X=0)", Fid.APPROX, "END_OF_TURN", false,
                "Epiphany at the Drownyard", c -> { c.bf("Island", c.ai); c.hand("Epiphany at the Drownyard", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(new Scenario("goblin-test-pilot", "Goblin Test Pilot's target is random: the AI does not aim it", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Goblin Test Pilot", c.ai); c.bf("Grizzly Bears", c.opp); c.bf("Hill Giant", c.opp); },
                c -> {
                    final SpellAbility sa = c.playOf("Goblin Test Pilot");
                    return sa != null && sa.getTargets() != null && !sa.getTargets().isEmpty() ? "the AI chose the target itself: " + sa.getTargets() : null;
                }));
        // a suspended Rift Bolt that comes out of exile: free, and lost if not cast, so any legal target will do
        l.add(new Scenario("rift-bolt-suspended-cast", "suspended Rift Bolt with only Shalai, Voice of Plenty to aim at (the player is hexproof)", Fid.APPROX, "UPKEEP", true,
                c -> { c.exile("Rift Bolt", c.ai); c.bf("Shalai, Voice of Plenty", c.opp); },
                c -> {
                    final Card bolt = c.ai.getCardsIn(ZoneType.Exile).stream().filter(k -> k.getName().equals("Rift Bolt")).findFirst().get();
                    final forge.game.trigger.Trigger play = bolt.getTriggers().stream()
                            .filter(t -> t.getMode() == forge.game.trigger.TriggerType.CounterRemoved).findFirst().get();
                    final SpellAbility playSa = play.ensureAbility();
                    playSa.setTrigger(play);
                    playSa.setActivatingPlayer(c.ai);
                    if (bolt.hasSuspend() || !"TIME".equals(play.getParam("CounterType"))
                            || !"0".equals(play.getParam("NewCounterAmount"))) {
                        return "scenario did not model the removal of the last TIME counter";
                    }
                    final Card shalai = c.opp.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> k.getName().equals("Shalai, Voice of Plenty")).findFirst().get();
                    if (!ComputerUtil.playNoStack(c.ai, playSa, c.game, true)) {
                        return "the suspended Rift Bolt Play effect did not resolve";
                    }
                    if (c.game.getStack().isEmpty()) {
                        return "the suspended Rift Bolt was not cast; the stack is empty";
                    }
                    final SpellAbility cast = c.game.getStack().peekAbility();
                    return cast != null && "Rift Bolt".equals(cast.getHostCard().getName())
                            && cast.getTargets().contains(shalai) ? null
                            : "the suspended Rift Bolt was not cast targeting Shalai; stack=" + c.game.getStack();
                }));
        l.add(new Scenario("rift-bolt-suspended-crystal-barricade", "suspended Rift Bolt with only Crystal Barricade to aim at (the player is hexproof)", Fid.APPROX,
                "UPKEEP", true, c -> { c.exile("Rift Bolt", c.ai); c.bf("Crystal Barricade", c.opp); },
                c -> {
                    final Card bolt = c.ai.getCardsIn(ZoneType.Exile).stream().filter(k -> k.getName().equals("Rift Bolt")).findFirst().get();
                    final forge.game.trigger.Trigger play = bolt.getTriggers().stream()
                            .filter(t -> t.getMode() == forge.game.trigger.TriggerType.CounterRemoved).findFirst().get();
                    final SpellAbility playSa = play.ensureAbility();
                    playSa.setTrigger(play);
                    playSa.setActivatingPlayer(c.ai);
                    if (bolt.hasSuspend() || !"TIME".equals(play.getParam("CounterType"))
                            || !"0".equals(play.getParam("NewCounterAmount"))) {
                        return "scenario did not model the removal of the last TIME counter";
                    }
                    final Card barricade = c.opp.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> k.getName().equals("Crystal Barricade")).findFirst().get();
                    if (!ComputerUtil.playNoStack(c.ai, playSa, c.game, true)) {
                        return "the suspended Rift Bolt Play effect did not resolve";
                    }
                    if (c.game.getStack().isEmpty()) {
                        return "the suspended Rift Bolt was not cast; the stack is empty";
                    }
                    final SpellAbility cast = c.game.getStack().peekAbility();
                    return cast != null && "Rift Bolt".equals(cast.getHostCard().getName())
                            && cast.getTargets().contains(barricade) ? null
                            : "the suspended Rift Bolt was not cast targeting Crystal Barricade; stack=" + c.game.getStack();
                }));
        l.add(play("scapeshift-valakut-library-lethal", "Scapeshift fetches Valakut and seven Mountains as a lethal batch", Fid.APPROX,
                M1, true, "Scapeshift", c -> {
                    c.richMana(); c.hand("Scapeshift", c.ai); c.lib("Valakut, the Molten Pinnacle", c.ai); c.lib("Mountain", 7, c.ai);
                }));
        l.add(new Scenario("scapeshift-valakut-trigger-batch-resolves",
                "Scapeshift resolves and all seven Valakut triggers target the opponent as a lethal batch", Fid.APPROX, M1, true,
                c -> {
                    // Eight lands are sacrificed: three Mountains and five Forests. The seven fetched Mountains
                    // enter together with Valakut, so each one sees at least five other Mountains.
                    c.bf("Mountain", 3, c.ai);
                    c.bf("Forest", 5, c.ai);
                    c.hand("Scapeshift", c.ai);
                    c.lib("Valakut, the Molten Pinnacle", c.ai);
                    c.lib("Mountain", 7, c.ai);
                },
                c -> {
                    final SpellAbility scapeshift = c.playOf("Scapeshift");
                    if (scapeshift == null) {
                        return "AI did not choose Scapeshift" + c.why("Scapeshift");
                    }
                    if (!ComputerUtil.playStack(scapeshift, c.ai, c.game)) {
                        return "Scapeshift could not be cast";
                    }

                    int valakutTriggers = 0;
                    final List<String> misdirected = new ArrayList<>();
                    for (int i = 0; i < 50; i++) {
                        c.game.getStack().addAllTriggeredAbilitiesToStack();
                        if (c.game.getStack().isEmpty()) {
                            break;
                        }
                        final SpellAbility top = c.game.getStack().peekAbility();
                        c.trace.append(" [resolving ").append(top)
                                .append(top.usesTargeting() ? " -> " + top.getTargets() : "").append(']');
                        final Card source = top.getHostCard();
                        if (top.isTrigger() && top.getApi() == ApiType.DealDamage && source != null
                                && "Valakut, the Molten Pinnacle".equals(source.getName())) {
                            valakutTriggers++;
                            if (top.getTargets() == null || !top.getTargets().contains(c.opp)) {
                                misdirected.add(String.valueOf(top.getTargets()));
                            }
                        }
                        c.game.getStack().resolveStack();
                        c.game.getAction().checkStateEffects(true);
                    }

                    if (valakutTriggers != 7) {
                        return "expected seven simultaneous Valakut triggers, observed " + valakutTriggers
                                + " | " + c.trace;
                    }
                    if (!misdirected.isEmpty()) {
                        return "Valakut triggers were not all aimed at the opponent: " + misdirected;
                    }
                    return c.opp.getLife() <= 0 ? null
                            : "the seven 3-damage triggers did not finish the opponent (life " + c.opp.getLife() + ")";
                }));
        l.add(noPlay("scapeshift-valakut-not-lethal", "Scapeshift waits when its six fetched Mountains only deal 18", Fid.APPROX,
                M1, true, "Scapeshift", c -> {
                    c.richMana(); c.hand("Scapeshift", c.ai); c.bf("Valakut, the Molten Pinnacle", c.ai); c.lib("Mountain", 6, c.ai);
                }));
        // keyword abilities that aim at a creature (Arnjlot's Ascent) follow the same timing, and shields only for a creature in the fight
        l.add(aimed("kw-targeted-flying-block", "Wind Drake attacks: flying for the blocker, in the declare attackers step", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", false,
                "Arnjlot's Ascent", "Grizzly Bears", c -> {
                    c.bf("Island", c.ai); c.bf("Arnjlot's Ascent", c.ai); c.bf("Grizzly Bears", c.ai);
                    final Card drake = c.bf("Wind Drake", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(drake, c.ai);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("kw-targeted-flying-too-late", "the same, once the blockers are declared", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Arnjlot's Ascent", c -> {
                    c.bf("Island", c.ai); c.bf("Arnjlot's Ascent", c.ai); c.bf("Grizzly Bears", c.ai);
                    final Card drake = c.bf("Wind Drake", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(drake, c.ai);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(aimed("kw-targeted-flying-attack", "Hill Giant attacks into a Craw Wurm: flying for the attacker, before the blockers", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Arnjlot's Ascent", "Hill Giant", c -> {
                    c.bf("Island", c.ai); c.bf("Arnjlot's Ascent", c.ai); final Card giant = c.bf("Hill Giant", c.ai); c.bf("Craw Wurm", c.opp);
                    final Combat combat = new Combat(c.ai); combat.addAttacker(giant, c.opp);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("kw-targeted-flying-no-bad-block", "Craw Wurm attacks into a Hill Giant: nobody would block it badly, flying is a waste", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                "Arnjlot's Ascent", c -> {
                    c.bf("Island", c.ai); c.bf("Arnjlot's Ascent", c.ai); final Card wurm = c.bf("Craw Wurm", c.ai); c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.ai); combat.addAttacker(wurm, c.opp);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(noPlay("regenerate-not-in-fight", "Drudge Skeletons is not in the fight: no regeneration shield for nothing", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Drudge Skeletons", c -> {
                    c.bf("Swamp", c.ai); c.bf("Drudge Skeletons", c.ai); final Card att = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        // pacts: free now, {3}{U}{U} at the next upkeep or the game is lost: only when that can be paid
        l.add(noPlay("pact-wrong-colors", "Pact of Negation with five Mountains: {3}{U}{U} could never be paid", Fid.APPROX, M1, false, "Pact of Negation",
                c -> { c.bf("Mountain", 5, c.ai); c.hand("Pact of Negation", c.ai); c.stack(c.opp, "Serra Angel"); }));
        l.add(noPlay("pact-too-few-lands", "Pact of Negation with three Islands: five mana are needed at the upkeep", Fid.APPROX, M1, false, "Pact of Negation",
                c -> { c.bf("Island", 3, c.ai); c.hand("Pact of Negation", c.ai); c.stack(c.opp, "Serra Angel"); }));
        l.add(play("pact-payable", "Pact of Negation with five Islands against a Serra Angel: it can be paid", Fid.APPROX, M1, false, "Pact of Negation",
                c -> { c.bf("Island", 5, c.ai); c.hand("Pact of Negation", c.ai); c.stack(c.opp, "Serra Angel"); }));
        // Regenerate, Animate and Destroy abilities: used when they do something, never when they do nothing
        final Setup skeletonsBlock = c -> {
            c.bf("Swamp", 2, c.ai);
            final Card blocker = c.bf("Drudge Skeletons", c.ai); final Card att = c.bf("Hill Giant", c.opp);
            final Combat combat = new Combat(c.opp); combat.addAttacker(att, c.ai); combat.addBlocker(att, blocker);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(play("regen-blocker", "Drudge Skeletons blocks a Hill Giant: the shield saves it", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Drudge Skeletons", skeletonsBlock));
        l.add(noPlay("regen-shield-up", "Drudge Skeletons already has a shield: no second one", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                "Drudge Skeletons", c -> { skeletonsBlock.run(c);
                    c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Drudge Skeletons")).forEach(Card::incShieldCount); }));
        l.add(noPlay("regen-idle", "Drudge Skeletons with nothing happening: no shield for nothing", Fid.APPROX, M1, true,
                "Drudge Skeletons", c -> { c.bf("Swamp", 2, c.ai); c.bf("Drudge Skeletons", c.ai); c.bf("Hill Giant", c.opp); }));
        l.add(play("regen-in-response", "Lightning Bolt aimed at Drudge Skeletons: regenerate in response", Fid.APPROX, M1, false,
                "Drudge Skeletons", c -> { c.bf("Swamp", 2, c.ai); final Card sk = c.bf("Drudge Skeletons", c.ai); c.stack(c.opp, "Lightning Bolt", sk); }));
        l.add(noPlay("regen-bolt-at-face", "Lightning Bolt aimed at the AI itself: nothing to regenerate", Fid.APPROX, M1, false,
                "Drudge Skeletons", c -> { c.bf("Swamp", 2, c.ai); c.bf("Drudge Skeletons", c.ai); c.stack(c.opp, "Lightning Bolt", c.ai); }));
        l.add(noPlay("animate-already", "Mutavault is a creature already this turn: no second animation", Fid.APPROX, M1, true,
                "Mutavault", c -> {
                    c.bf("Mountain", 3, c.ai); final Card mv = c.bf("Mutavault", c.ai); c.bf("Hill Giant", c.opp);
                    for (final SpellAbility sa : mv.getSpellAbilities()) {
                        if (sa.getApi() == forge.game.ability.ApiType.Animate) { sa.setActivatingPlayer(c.ai); c.resolve(sa); break; }
                    }
                }));
        l.add(noPlay("animate-own-mana", "Mutavault alone: it would tap itself for its own {1} and be a tapped creature", Fid.APPROX, "COMBAT_BEGIN", true,
                "Mutavault", c -> { c.bf("Mutavault", c.ai); }));
        l.add(play("animate-attack", "Mutavault against an empty board: animate it and attack (at the start of combat, where the AI animates)", Fid.APPROX, "COMBAT_BEGIN", true,
                "Mutavault", c -> { c.bf("Mountain", 2, c.ai); c.bf("Mutavault", c.ai); }));
        l.add(noPlay("destroy-no-tapped-creature", "Royal Assassin with only untapped creatures to aim at", Fid.APPROX, M1, true,
                "Royal Assassin", c -> { c.bf("Swamp", c.ai); c.bf("Royal Assassin", c.ai); c.bf("Hill Giant", c.opp); }));
        l.add(play("destroy-tapped-creature", "Royal Assassin with a tapped Hill Giant to destroy", Fid.APPROX, M1, true,
                "Royal Assassin", c -> { c.bf("Swamp", c.ai); c.bf("Royal Assassin", c.ai); c.bf("Hill Giant", c.opp).tap(true, null, null); }));
        l.add(noPlay("destroy-indestructible", "Royal Assassin against a tapped indestructible Darksteel Colossus", Fid.APPROX, M1, true,
                "Royal Assassin", c -> { c.bf("Swamp", c.ai); c.bf("Royal Assassin", c.ai); c.bf("Darksteel Colossus", c.opp).tap(true, null, null); }));
        l.add(noPlay("destroy-own-creature", "Royal Assassin with only its own tapped creature to destroy", Fid.APPROX, M1, true,
                "Royal Assassin", c -> { c.bf("Swamp", c.ai); c.bf("Royal Assassin", c.ai); c.bf("Hill Giant", c.ai).tap(true, null, null); }));
        // Seal of Fire against Shalai, Voice of Plenty: the player is hexproof, the 2 damage cannot kill a 4-toughness flyer
        l.add(noPlay("seal-of-fire-shalai", "Seal of Fire aimed at Shalai that it cannot kill (the player at 2 life is hexproof)", Fid.APPROX, "END_OF_TURN", false,
                "Seal of Fire", c -> { c.bf("Seal of Fire", c.ai); c.bf("Shalai, Voice of Plenty", c.opp); c.opp.setLife(2, null); }));
        l.add(play("seal-of-fire-face", "Seal of Fire for the last 2 life of the opponent", Fid.APPROX, "END_OF_TURN", false,
                "Seal of Fire", c -> { c.bf("Seal of Fire", c.ai); c.opp.setLife(2, null); }));
        l.add(new Scenario("12895-sacrifice-itself", "Crovax alone does not agree to sacrifice a creature (it would be itself)", Fid.EXACT, "UPKEEP", true,
                c -> { c.counters(c.bf("Crovax the Cursed", c.ai), CounterEnumType.P1P1, 3); },
                c -> {
                    final Card crovax = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Crovax the Cursed")).findFirst().get();
                    SpellAbility sac = crovax.getTriggers().get(0).ensureAbility();
                    sac.setActivatingPlayer(c.ai);
                    return ((PlayerControllerAi) c.ai.getController()).confirmAction(sac, null, "", null) ? "agreed to sacrifice Crovax to its own ability" : null;
                }));
        l.add(new Scenario("12895-sacrifice-other", "Crovax with a Grizzly Bears to spare may sacrifice it (the counter is worth a 2/2)", Fid.APPROX, "UPKEEP", true,
                c -> { c.counters(c.bf("Crovax the Cursed", c.ai), CounterEnumType.P1P1, 3); c.bf("Llanowar Elves", c.ai); },
                c -> {
                    final Card crovax = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Crovax the Cursed")).findFirst().get();
                    SpellAbility sac = crovax.getTriggers().get(0).ensureAbility();
                    sac.setActivatingPlayer(c.ai);
                    return ((PlayerControllerAi) c.ai.getController()).confirmAction(sac, null, "", null) ? null : "refused to sacrifice an Elf for a counter";
                }));
        // #12892 Garruk, Veiled Butcher: the -3 discards, even though creature cards in hand match his "creature an opponent controls would die" replacement
        l.add(new Scenario("12892", "Garruk, Veiled Butcher -3: each opponent discards two cards (creature cards in the hand included)", Fid.EXACT, "MAIN1", true,
                c -> { c.counters(c.bf("Garruk, Veiled Butcher", c.ai), CounterEnumType.LOYALTY, 5);
                    c.hand("Grizzly Bears", c.opp); c.hand("Hill Giant", c.opp); },
                c -> {
                    final Card garruk = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Garruk, Veiled Butcher")).findFirst().get();
                    final SpellAbility discard = garruk.getSpellAbilities().stream().filter(a -> a.getDescription().contains("discards two")).findFirst().get();
                    discard.setActivatingPlayer(c.ai);
                    c.resolve(discard);
                    final int left = c.opp.getCardsIn(ZoneType.Hand).size();
                    return left == 0 ? null : "the opponent still has " + left + " cards in hand";
                }));
        l.add(noPlay("4435", "Quicksilver Amulet for a 1-mana creature", Fid.EXACT, M1, true, "Quicksilver Amulet",
                c -> { c.bf("Island", 4, c.ai); c.bf("Quicksilver Amulet", c.ai); c.hand("Mother of Runes", c.ai); }));
        l.add(noPlay("5604", "abilities used as soon as possible for no reason (Mother of Runes, empty board)", Fid.APPROX, M1, true, "Mother of Runes",
                c -> { c.bf("Mother of Runes", c.ai); c.bf("Grizzly Bears", c.ai); }));
        l.add(noPlay("6391", "untapping Sleep-Cursed Faerie in response to any spell", Fid.EXACT, M1, false, "Sleep-Cursed Faerie",
                c -> { c.bf("Island", 3, c.ai); final Card f = c.bf("Sleep-Cursed Faerie", c.ai); f.setTapped(true); c.stack(c.opp, "Brainstorm"); }));
        l.add(noPlay("4348", "sacrificing Undercity Informer for nothing", Fid.APPROX, M1, true, "Undercity Informer",
                c -> { c.bf("Swamp", 2, c.ai); c.bf("Undercity Informer", c.ai); c.bf("Grizzly Bears", c.ai); }));
        // a creature is held for MAIN2 by the AI unless it has a reason to cast it first (PermanentAi "wait for Main2"), so test #7480 there
        l.add(new Scenario("7480", "two ETB triggers (Panharmonicon) must not pick the same target", Fid.APPROX, "MAIN2", true,
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Panharmonicon", c.ai); c.hand("Flametongue Kavu", c.ai); c.bf("Grizzly Bears", c.opp); c.bf("Grizzly Bears", c.opp); },
                c -> {
                    final SpellAbility sa = c.playOf("Flametongue Kavu");
                    if (sa == null) { return "not cast" + c.why("Flametongue Kavu"); }
                    c.resolve(sa);
                    return c.opp.getCreaturesInPlay().isEmpty() ? null : c.opp.getCreaturesInPlay().size() + " creature(s) survived (damage " + c.opp.getCreaturesInPlay().stream().map(x -> String.valueOf(x.getDamage())).collect(Collectors.joining("/")) + "), Kavu in " + c.ai.getCardsIn(forge.game.zone.ZoneType.Battlefield).stream().anyMatch(x -> x.getName().equals("Flametongue Kavu")) + " | stack:" + c.trace;
                }));
        l.add(play("7480", "control: plain Grizzly Bears with two Forests (is ANY creature cast in this harness?)", Fid.APPROX, "MAIN2", true, "Grizzly Bears",
                c -> { c.bf("Forest", 2, c.ai); c.hand("Grizzly Bears", c.ai); }));
        // A/B for #7480: the same board without Panharmonicon, and with only one creature to target
        l.add(play("7480", "control: Flametongue Kavu with two targets and NO Panharmonicon", Fid.APPROX, "MAIN2", true, "Flametongue Kavu",
                c -> { c.bf("Mountain", 4, c.ai); c.hand("Flametongue Kavu", c.ai); c.bf("Grizzly Bears", c.opp); c.bf("Grizzly Bears", c.opp); }));
        l.add(play("7480", "control: Flametongue Kavu with Panharmonicon and one target", Fid.APPROX, "MAIN2", true, "Flametongue Kavu",
                c -> { c.bf("Mountain", 4, c.ai); c.bf("Panharmonicon", c.ai); c.hand("Flametongue Kavu", c.ai); c.bf("Grizzly Bears", c.opp); }));

        // ---------------- combat
        l.add(new Scenario("4264", "attacking a player with protection from creatures", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Grizzly Bears", c.ai); c.effect(c.opp, "Teferi's Protection"); },
                c -> c.attackers().isEmpty() ? null : "attacked into protection"));
        // protection from a chosen player (Guardian Archon, Eon Frolicker, Noble Heritage): the valid list has a comma in it, which crashed the attack check
        l.add(new Scenario("protection-from-player", "attacking a player with protection from the attacking player (comma separated valid list)", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Grizzly Bears", c.ai);
                    c.opp.addChangedKeywords(Arrays.asList("Protection:Player.PlayerUID_" + c.ai.getId() + ":" + c.ai.getName()), new ArrayList<String>(), 1L, 0L); },
                c -> c.attackers().isEmpty() ? null : "attacked into protection from the attacking player"));
        // The Mindskinner: its damage is prevented and milled instead, an attack still does something
        l.add(new Scenario("mindskinner", "The Mindskinner keeps attacking (its damage is replaced by a mill)", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("The Mindskinner", c.ai); },
                c -> c.attackers().stream().anyMatch(k -> k.getName().equals("The Mindskinner")) ? null : "The Mindskinner stayed home"));
        l.add(new Scenario("mindskinner-token", "a creature other than The Mindskinner also attacks while the mill replacement is in play", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("The Mindskinner", c.ai); c.bf("Hill Giant", c.ai); },
                c -> c.attackers().stream().anyMatch(k -> k.getName().equals("Hill Giant")) ? null : "Hill Giant stayed home"));
        // Prismatic: the AI may spend any mana for it, so the colour of its lands must not decide whether it casts it
        l.add(new Scenario("prismatic", "casts a spell with Prismatic using lands of another colour (should play Duress)", Fid.EXACT, "MAIN2", true,
                c -> { c.bf("Island", 3, c.ai); c.hand("Lightning Bolt", c.opp);
                    final Card duress = c.hand("Duress", c.ai);
                    duress.addChangedCardKeywords(Arrays.asList("Prismatic"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null); },
                c -> c.plays("Duress") ? null : "AI did not cast Duress with Prismatic and only Islands" + c.why("Duress")));
        l.add(noPlay("prismatic-control", "control for Prismatic: Duress without it is not payable with Islands", Fid.EXACT, "MAIN2", true, "Duress",
                c -> { c.bf("Island", 3, c.ai); c.hand("Lightning Bolt", c.opp); c.hand("Duress", c.ai); }));
        l.add(new Scenario("4265", "keeps a blocker home against Noble Hierarch's exalted", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.ai.setLife(3, null); c.bf("Grizzly Bears", c.ai); c.bf("Serra Angel", c.ai); c.bf("Noble Hierarch", c.opp); c.bf("Grizzly Bears", c.opp); },
                c -> c.attackers().size() >= 2 ? "attacked with everything while facing lethal exalted damage" : null));
        l.add(new Scenario("4301", "animates Mutavault to block and then actually blocks with it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", false,
                c -> { c.ai.setLife(2, null); c.bf("Mutavault", c.ai); c.bf("Plains", c.ai); final Card a = c.bf("Hill Giant", c.opp);
                    final Combat combat = new Combat(c.opp); combat.addAttacker(a, c.ai); c.game.getPhaseHandler().setCombat(combat); },
                c -> {
                    final SpellAbility sa = c.playOf("Mutavault");
                    if (sa == null) { return "did not animate Mutavault"; }
                    c.resolve(sa);
                    final Card att = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Hill Giant")).findFirst().get();
                    return c.blockers(att).stream().anyMatch(k -> k.getName().equals("Mutavault")) ? null : "animated Mutavault but did not block";
                }));
        l.add(new Scenario("4360", "trampler attacks when the AI is low on life", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.ai.setLife(3, null); c.bf("Colossal Dreadmaw", c.ai); c.bf("Grizzly Bears", c.opp); },
                c -> c.attackers().stream().anyMatch(k -> k.getName().equals("Colossal Dreadmaw")) ? null : "trampler stayed home"));
        l.add(new Scenario("4656", "lone Signal Pest into an untapped blocker", Fid.EXACT, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Signal Pest", c.ai); c.bf("Serra Angel", c.opp); /* Signal Pest can only be blocked by flyers: the blocker has to fly */ },
                c -> c.attackers().isEmpty() ? null : "attacked with " + c.attackers()));

        // ---------------- target / value choices
        l.add(noPlay("4118", "removal spell aimed at its own creature (no opposing creature)", Fid.APPROX, M1, true, "Swords to Plowshares",
                c -> { c.bf("Plains", c.ai); c.hand("Swords to Plowshares", c.ai); c.bf("Grizzly Bears", c.ai); }));
        l.add(aimed("4129", "kill priority: Doran over a 6-toughness vanilla body", Fid.APPROX, M1, true, "Terminate", "Doran, the Siege Tower",
                c -> { c.bf("Swamp", c.ai); c.bf("Mountain", c.ai); c.hand("Terminate", c.ai); c.bf("Doran, the Siege Tower", c.opp); c.bf("Colossal Dreadmaw", c.opp); }));
        l.add(aimed("4171", "kill priority: Zulaport Cutthroat over Serrated Scorpion", Fid.APPROX, M1, true, "Terminate", "Zulaport Cutthroat",
                c -> { c.bf("Swamp", c.ai); c.bf("Mountain", c.ai); c.hand("Terminate", c.ai); c.bf("Serrated Scorpion", c.opp); c.bf("Zulaport Cutthroat", c.opp); }));
        l.add(play("4193", "answering the opponent's Oath of Nissa", Fid.APPROX, M1, true, "Disenchant",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Disenchant", c.ai); c.bf("Oath of Nissa", c.opp); }));
        l.add(noPlay("4208", "suspended Rift Bolt when the player and creatures are untargetable", Fid.APPROX, M1, true, "Rift Bolt",
                c -> { c.bf("Mountain", c.ai); c.hand("Rift Bolt", c.ai); c.bf("Grizzly Bears", c.ai); c.bf("Leyline of Sanctity", c.opp); }));
        l.add(aimed("4225", "kill priority: Elvish Piper over Birds of Paradise", Fid.APPROX, M1, true, "Terminate", "Elvish Piper",
                c -> { c.bf("Swamp", c.ai); c.bf("Mountain", c.ai); c.hand("Terminate", c.ai); c.bf("Birds of Paradise", c.opp); c.bf("Elvish Piper", c.opp); }));
        l.add(new Scenario("4282", "tutor pile early in the game must not be all expensive cards", Fid.APPROX, "END_OF_TURN", false,
                c -> { c.bf("Island", 4, c.ai); c.hand("Gifts Ungiven", c.ai); c.lib("Wurmcoil Engine", c.ai); c.lib("Inferno Titan", c.ai); c.lib("Griselbrand", c.ai); c.lib("Craterhoof Behemoth", c.ai); /* (Emrakul shuffles the graveyard back into the library, the Island with it) */ c.lib("Island", c.ai); },
                c -> {
                    final SpellAbility sa = c.playOf("Gifts Ungiven");
                    if (sa == null) { return "Gifts not cast" + c.why("Gifts Ungiven"); }
                    c.resolve(sa);
                    // the pile has to contain the cheap card (the Island): whichever two cards the opponent leaves, the Island is in hand or in the graveyard, never still in the library
                    final boolean tookCheapCard = Stream.concat(c.ai.getCardsIn(ZoneType.Hand).stream(), c.ai.getCardsIn(ZoneType.Graveyard).stream()).anyMatch(k -> k.getCMC() == 0 && k.isLand());
                    return tookCheapCard ? null : "the pile was only top-end cards" + c.trace;
                }));
        l.add(noPlay("4300", "stealing the player's Pithing Needle that names its own card", Fid.APPROX, M1, true, "Steal Artifact",
                c -> { c.bf("Island", 4, c.ai); c.hand("Steal Artifact", c.ai); c.bf("Sol Ring", c.ai); final Card n = c.bf("Pithing Needle", c.opp); n.setNamedCards(Arrays.asList("Sol Ring")); }));
        l.add(new Scenario("5892", "Surgical Extraction takes the opposing key card (and its copies in hand and library), not its own most expensive one", Fid.APPROX, "END_OF_TURN", false, /* an instant graveyard hate card waits for the opponent's end step (ChangeZoneAi.isPreferredTarget) */
                c -> { c.bf("Swamp", c.ai); c.hand("Surgical Extraction", c.ai); c.gy("Inferno Titan", c.ai); c.gy("Reanimate", c.opp); c.hand("Reanimate", c.opp); c.lib("Reanimate", c.opp); },
                c -> {
                    final SpellAbility sa = c.playOf("Surgical Extraction");
                    if (sa == null) { return "Surgical Extraction not played" + c.why("Surgical Extraction"); }
                    final Card t = c.target(sa);
                    if (t == null || t.getOwner() != c.opp) { return "targeted " + t; }
                    c.resolve(sa);
                    for (final ZoneType z : new ZoneType[] { ZoneType.Graveyard, ZoneType.Hand, ZoneType.Library }) {
                        if (c.opp.getCardsIn(z).stream().anyMatch(k -> k.getName().equals("Reanimate"))) { return "a Reanimate was left in " + z; }
                    }
                    return c.ai.getCardsIn(ZoneType.Graveyard).stream().anyMatch(k -> k.getName().equals("Inferno Titan")) ? null : "exiled its own Inferno Titan";
                }));
        l.add(play("5894", "Tishana's Tidebinder against an activated ability", Fid.APPROX, M1, false, "Tishana's Tidebinder",
                c -> { c.bf("Island", 3, c.ai); c.hand("Tishana's Tidebinder", c.ai); final Card m = c.bf("Mother of Runes", c.opp); /* getSpellAbilities().get(0) is the creature spell: the tap ability is the one that goes on the stack */
                    final SpellAbility sa = m.getSpellAbilities().stream().filter(SpellAbility::isActivatedAbility).findFirst().get(); sa.setActivatingPlayer(c.opp); sa.getTargets().add(m); c.game.getStack().add(sa);
                    if (c.game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); } }));
        l.add(play("eladamri", "Hallowed Moonlight against Eladamri, Korvecdal putting a creature onto the battlefield", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.hand("Grizzly Bears", c.opp); c.eladamriActivated(); }));
        l.add(play("eladamri", "Containment Priest (flash) against Eladamri, Korvecdal putting a creature onto the battlefield", Fid.EXACT, M1, false, "Containment Priest",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Containment Priest", c.ai); c.hand("Grizzly Bears", c.opp); c.eladamriActivated(); }));
        l.add(play("eladamri", "Mistcaller's sacrifice against Eladamri, Korvecdal putting a creature onto the battlefield", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.hand("Grizzly Bears", c.opp); c.eladamriActivated(); }));
        l.add(play("eladamri", "Hallowed Moonlight against Eladamri, Korvecdal with a creature on top of the library (only a land in hand)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.hand("Island", c.opp); c.libraryTop("Grizzly Bears", c.opp); c.eladamriActivated(); }));
        // nothing to put onto the battlefield: only a land in hand and a land on top of the library
        l.add(noPlay("eladamri", "Hallowed Moonlight against Eladamri, Korvecdal with no creature in hand or on top of the library", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.hand("Island", c.opp); c.libraryTop("Island", c.opp); c.eladamriActivated(); }));
        l.add(noPlay("eladamri", "Containment Priest against Eladamri, Korvecdal with no creature in hand or on top of the library", Fid.EXACT, M1, false, "Containment Priest",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Containment Priest", c.ai); c.hand("Island", c.opp); c.libraryTop("Island", c.opp); c.eladamriActivated(); }));
        l.add(noPlay("eladamri", "Mistcaller is kept against Eladamri, Korvecdal with no creature in hand or on top of the library", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.hand("Island", c.opp); c.libraryTop("Island", c.opp); c.eladamriActivated(); }));
        l.add(noPlay("eladamri", "Mistcaller is kept when Takklemaggot returns itself (an Aura, not a creature)", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.opponentStacks("Takklemaggot", "TrigChoose"); }));
        l.add(noPlay("eladamri", "Hallowed Moonlight against Takklemaggot returning itself (not a creature)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.opponentStacks("Takklemaggot", "TrigChoose"); }));
        l.add(play("eladamri", "Hallowed Moonlight against Reanimate (ValidTgts$ Creature)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.opponentReanimates(); }));
        l.add(play("eladamri", "Mistcaller's sacrifice against Reanimate", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.opponentReanimates(); }));
        l.add(play("eladamri", "Hallowed Moonlight against Thrilling Encore (Defined$ ValidGraveyard Creature...)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.creatureDiesThisTurn(c.opp); c.opponentStacksAbility("AB$ ChangeZone | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | Defined$ ValidGraveyard Creature.ThisTurnEnteredFrom_Battlefield | GainControl$ True"); }));
        l.add(play("eladamri", "Mistcaller's sacrifice against Thrilling Encore", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.creatureDiesThisTurn(c.opp); c.opponentStacksAbility("AB$ ChangeZone | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | Defined$ ValidGraveyard Creature.ThisTurnEnteredFrom_Battlefield | GainControl$ True"); }));
        // no creature died this turn: nothing for the Encore to return
        l.add(noPlay("eladamri", "Hallowed Moonlight against Thrilling Encore with no creature that died this turn", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.opponentStacksAbility("AB$ ChangeZone | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | Defined$ ValidGraveyard Creature.ThisTurnEnteredFrom_Battlefield | GainControl$ True"); }));
        l.add(noPlay("eladamri", "Mistcaller is kept against Thrilling Encore with no creature that died this turn", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.opponentStacksAbility("AB$ ChangeZone | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | Defined$ ValidGraveyard Creature.ThisTurnEnteredFrom_Battlefield | GainControl$ True"); }));
        l.add(noPlay("eladamri", "Hallowed Moonlight against a return of nonCreature cards (ValidGraveyard Card.nonCreature)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.gy("Lightning Bolt", c.opp); c.opponentStacksAbility("AB$ ChangeZone | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | Defined$ ValidGraveyard Card.nonCreature | GainControl$ True"); }));
        // a ChangeZoneAll that targets a player moves only that player's cards: creatures in another graveyard do not count
        l.add(noPlay("eladamri", "Hallowed Moonlight against a player-targeted ChangeZoneAll aimed at the AI, whose graveyard has no creature (the opponent's has)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.gy("Grizzly Bears", c.opp); c.opponentStacksAbilityTargeting("AB$ ChangeZoneAll | Cost$ 0 | ValidTgts$ Player | Origin$ Graveyard | Destination$ Battlefield | ChangeType$ Creature", c.ai); }));
        l.add(noPlay("eladamri", "Mistcaller is kept against a player-targeted ChangeZoneAll aimed at the AI, whose graveyard has no creature (the opponent's has)", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.gy("Grizzly Bears", c.opp); c.opponentStacksAbilityTargeting("AB$ ChangeZoneAll | Cost$ 0 | ValidTgts$ Player | Origin$ Graveyard | Destination$ Battlefield | ChangeType$ Creature", c.ai); }));
        l.add(play("eladamri", "Hallowed Moonlight against a player-targeted ChangeZoneAll aimed at the AI, whose graveyard has a creature", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.gy("Grizzly Bears", c.ai); c.opponentStacksAbilityTargeting("AB$ ChangeZoneAll | Cost$ 0 | ValidTgts$ Player | Origin$ Graveyard | Destination$ Battlefield | ChangeType$ Creature", c.ai); }));
        l.add(play("eladamri", "Mistcaller's sacrifice against a player-targeted ChangeZoneAll aimed at the AI, whose graveyard has a creature", Fid.EXACT, M1, false, "Mistcaller",
                c -> { c.bf("Plains", 4, c.ai); c.bf("Mistcaller", c.ai); c.gy("Grizzly Bears", c.ai); c.opponentStacksAbilityTargeting("AB$ ChangeZoneAll | Cost$ 0 | ValidTgts$ Player | Origin$ Graveyard | Destination$ Battlefield | ChangeType$ Creature", c.ai); }));
        l.add(play("eladamri", "Hallowed Moonlight against an untargeted ChangeZoneAll (every graveyard) with a creature only in the opponent's", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.gy("Grizzly Bears", c.opp); c.opponentStacksAbility("AB$ ChangeZoneAll | Cost$ 0 | Origin$ Graveyard | Destination$ Battlefield | ChangeType$ Creature"); }));
        l.add(noPlay("eladamri", "Hallowed Moonlight with no creature entering (empty stack)", Fid.EXACT, M1, false, "Hallowed Moonlight",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Hallowed Moonlight", c.ai); c.bf("Eladamri, Korvecdal", c.opp); }));
        // Asmodeus the Archfiend: the guards are asked directly (the AI's own choice to return the cards is partly a dice roll). The draw
        // is refused when the life cannot cover what is exiled with it, the new cards and the eight-life reserve: 20 life covers 5
        // exiled cards (5 + 7 = 12, leaving exactly the eight-life floor) and not 6 (6 + 7 = 13, leaving 7); the return when the life loss would leave the AI at 0 or less
        l.add(new Scenario("asmodeus", "draw seven with 6 cards already exiled at 20 life (leaves 7, under the floor) is refused", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(20, 6, 0), c -> c.asmodeusRefuses(ApiType.Draw) ? null : "the draw was not refused"));
        l.add(new Scenario("asmodeus", "draw seven with 5 cards already exiled at 20 life (leaves exactly the floor of 8) is allowed", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(20, 5, 0), c -> c.asmodeusRefuses(ApiType.Draw) ? "the draw was refused at exactly the life floor" : null));
        l.add(new Scenario("asmodeus", "draw seven with 4 cards already exiled at 20 life is allowed", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(20, 4, 0), c -> c.asmodeusRefuses(ApiType.Draw) ? "the draw was refused" : null));
        l.add(new Scenario("asmodeus", "draw seven with plenty of life and nothing exiled is allowed", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(40, 0, 0), c -> c.asmodeusRefuses(ApiType.Draw) ? "the draw was refused" : null));
        l.add(new Scenario("asmodeus", "cards exiled by something else do not count against the draw", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(20, 0, 10), c -> c.asmodeusRefuses(ApiType.Draw) ? "the draw was refused" : null));
        l.add(new Scenario("asmodeus", "return 5 exiled cards at 5 life (lethal) is refused", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(5, 5, 0), c -> c.asmodeusRefuses(ApiType.ChangeZoneAll) && !c.plays("Asmodeus the Archfiend") ? null : "the lethal return was not refused"));
        l.add(new Scenario("asmodeus", "return 5 exiled cards at 6 life (leaves 1) is not refused", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(6, 5, 0), c -> c.asmodeusRefuses(ApiType.ChangeZoneAll) ? "the affordable return was refused" : null));
        l.add(new Scenario("asmodeus", "cards exiled by something else do not count against the return", Fid.EXACT, "MAIN2", true,
                c -> c.asmodeusSetup(5, 2, 10), c -> c.asmodeusRefuses(ApiType.ChangeZoneAll) ? "the return was refused" : null));
        l.add(new Scenario("4054", "burn into Unsettled Mariner with exactly one mana (cannot pay the tax)", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Unsettled Mariner", c.opp); },
                c -> { final Card t = c.target(c.playOf("Lightning Bolt")); return t != null && t.getName().equals("Unsettled Mariner") ? "targeted the Mariner" : null; }));
        l.add(new Scenario("4152", "does not play a permanent whose cost equals the Ratchet Bomb counters", Fid.APPROX, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.hand("Silvercoat Lion", c.ai); c.hand("Savannah Lions", c.ai); final Card b = c.bf("Ratchet Bomb", c.opp); c.counters(b, CounterEnumType.CHARGE, 2); },
                c -> { final SpellAbility sa = c.first(); return sa != null && sa.getHostCard().getName().equals("Silvercoat Lion") ? "walked into the bomb" : null; }));
        l.add(new Scenario("4152", "decides normally with The Filigree Sylex on the opposing side", Fid.SMOKE, M1, true,
                c -> { c.richMana(); c.hand("Grizzly Bears", c.ai); c.bf("The Filigree Sylex", c.opp); },
                c -> { c.plays(); return null; }));
        l.add(play("4162", "second The One Ring to reset the burden counters", Fid.EXACT, M1, true, "The One Ring",
                c -> { c.bf("Mountain", 4, c.ai); final Card r = c.bf("The One Ring", c.ai); c.counters(r, CounterEnumType.BURDEN, 5); c.hand("The One Ring", c.ai); }));
        l.add(noPlay("4324", "destroy effect on an indestructible creature (stand-in for Kaldra Compleat)", Fid.APPROX, M1, true, "Doom Blade",
                c -> { c.bf("Swamp", 2, c.ai); c.hand("Doom Blade", c.ai); c.bf("Darksteel Colossus", c.opp); }));
        l.add(new Scenario("5603", "a hand of modal double-faced lands counts as lands in the mulligan decision", Fid.APPROX, M1, true,
                c -> { for (int i = 0; i < 20; i++) { c.lib("Mountain", c.ai); c.lib("Lightning Bolt", c.ai); } },
                c -> {
                    for (final String n : new String[] { "Agadeem's Awakening", "Emeria's Call", "Shatterskull Smashing", "Hagra Mauling", "Lightning Bolt", "Lightning Bolt", "Lightning Bolt" }) { c.hand(n, c.ai); }
                    final DeckPlan plan = DeckPlan.forSetting("auto", c.ai);
                    return OpeningHand.keep(c.ai, c.ai.getCardsIn(ZoneType.Hand), 0, true, plan, 4) ? null : "mulliganed a hand with four MDFC lands";
                }));
        l.add(new Scenario("12929-lands-and-auras", "a hand of lands and Auras for creatures, no creature, is sent back", Fid.APPROX, M1, true,
                c -> { for (int i = 0; i < 20; i++) { c.lib("Plains", c.ai); c.lib("Grizzly Bears", c.ai); } },
                c -> {
                    final CardCollection hand = new CardCollection();
                    for (final String n : new String[] { "Plains", "Plains", "Plains", "Holy Strength", "Holy Strength", "Rancor", "Holy Strength" }) { hand.add(c.hand(n, c.ai)); }
                    final DeckPlan plan = DeckPlan.forSetting("auto", c.ai);
                    if (OpeningHand.keep(c.ai, hand, 0, true, plan, 4)) { return "smart mulligan kept lands and Auras without a creature"; }
                    return ComputerUtil.wantMulligan(c.ai, 0) ? null : "classic mulligan kept lands and Auras without a creature";
                }));
        l.add(noPlay("5860", "edict against a player with nothing to sacrifice", Fid.EXACT, M1, true, "Diabolic Edict",
                c -> { c.bf("Swamp", 2, c.ai); c.hand("Diabolic Edict", c.ai); }));
        l.add(noPlay("5879", "free spell under the opponent's Roiling Vortex", Fid.EXACT, M1, true, "Snuff Out",
                c -> { c.bf("Swamp", c.ai); c.hand("Snuff Out", c.ai); c.bf("Roiling Vortex", c.opp); c.bf("Grizzly Bears", c.opp); }));
        l.add(new Scenario("5890", "As Foretold with a counter and Ancestral Vision in hand: pays {0} for the spell (should not only suspend it)", Fid.EXACT, "MAIN2", true,
                c -> { c.bf("Island", c.ai); final Card a = c.bf("As Foretold", c.ai); c.counters(a, CounterEnumType.TIME, 1); c.hand("Ancestral Vision", c.ai); },
                c -> c.plays().stream().anyMatch(sa -> sa.getHostCard().getName().equals("Ancestral Vision") && !sa.getDescription().contains("Suspend")) ? null : "AI did not cast Ancestral Vision for {0}: plays=" + c.plays() + c.why("Ancestral Vision")));
        l.add(new Scenario("5901", "Guide of Souls: pays the energy for its second ability when attacking", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Guide of Souls", c.ai); c.bf("Grizzly Bears", c.ai); c.ai.setCounters(CounterEnumType.ENERGY, 6); },
                c -> {
                    final Combat combat = new Combat(c.ai);
                    c.ai.getController().declareAttackers(c.ai, combat);
                    c.game.getPhaseHandler().setCombat(combat);
                    if (combat.getAttackers().isEmpty()) { return "AI did not attack"; }
                    final Map<AbilityKey, Object> p = AbilityKey.newMap();
                    p.put(AbilityKey.Attackers, combat.getAttackers());
                    p.put(AbilityKey.AttackingPlayer, c.ai);
                    p.put(AbilityKey.AttackedTarget, new ArrayList<>(combat.getDefenders()));
                    c.game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclared, p, false);
                    c.resolveAll();
                    return c.ai.getCounters(CounterEnumType.ENERGY) < 6 ? null : "energy never spent";
                }));
        l.add(new Scenario("5940", "Calibrated Blast's damage goes to the creature that gives the player hexproof (Shalai, Voice of Plenty)", Fid.APPROX, M1, true,
                c -> { c.bf("Mountain", 3, c.ai); /* {2}{R} */ c.hand("Calibrated Blast", c.ai); c.lib("Serra Angel", c.ai); /* the nonland card to reveal: 5 damage */
                    c.bf("Shalai, Voice of Plenty", c.opp); c.bf("Grizzly Bears", c.opp); },
                c -> {
                    final SpellAbility sa = c.playOf("Calibrated Blast");
                    if (sa == null) { return "AI did not play Calibrated Blast" + c.why("Calibrated Blast"); } // the ability has no target of its own: it is the revealed card's trigger that aims
                    c.resolve(sa);
                    // the revealed card's mana value is the damage: judge the aim (the trigger's target), not the library the harness filled
                    final boolean gone = c.opp.getCardsIn(ZoneType.Battlefield).stream().noneMatch(k -> k.getName().equals("Shalai, Voice of Plenty"));
                    return gone || c.trace.toString().contains("-> [Shalai") ? null : "damage not aimed at Shalai |" + c.trace;
                }));
        l.add(new Scenario("6031", "plays a different Urza's land than the one already in play", Fid.EXACT, M1, true,
                c -> { c.bf("Urza's Tower", c.ai); c.hand("Urza's Tower", c.ai); c.hand("Urza's Mine", c.ai); },
                c -> { final List<Card> p = c.landPlays(); return !p.isEmpty() && p.get(0).getName().equals("Urza's Mine") ? null : "first land drop: " + p; }));
        l.add(new Scenario("6105", "Suppression Field, not Stony Silence, against non-artifact abilities", Fid.EXACT, "MAIN2", true,
                c -> { c.bf("Plains", 2, c.ai); c.hand("Stony Silence", c.ai); c.hand("Suppression Field", c.ai); c.bf("Mother of Runes", c.opp); c.bf("Giver of Runes", c.opp); },
                c -> { final SpellAbility sa = c.first(); return sa != null && sa.getHostCard().getName().equals("Suppression Field") ? null : "first play was " + sa + c.why("Suppression Field") + c.why("Stony Silence"); }));
        l.add(play("6617", "noncreature spell before combat with a prowess creature", Fid.EXACT, M1, true, "Lightning Bolt",
                c -> { c.bf("Mountain", c.ai); c.bf("Monastery Swiftspear", c.ai); c.hand("Lightning Bolt", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(noPlay("7335", "sacrifice-at-end-of-turn haste creature into a player with protection from creatures", Fid.APPROX, M1, true, "Ball Lightning",
                c -> { c.bf("Mountain", 3, c.ai); c.hand("Ball Lightning", c.ai); c.effect(c.opp, "Teferi's Protection"); }));
        l.add(new Scenario("10922", "The Kingpin of Crime: pays 2 life for its attack trigger with two toughness-over-power creatures", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("The Kingpin of Crime", c.ai); c.bf("Pegasus Courser", 2, c.ai); },
                c -> {
                    final Combat combat = new Combat(c.ai);
                    c.ai.getController().declareAttackers(c.ai, combat);
                    c.game.getPhaseHandler().setCombat(combat);
                    if (combat.getAttackers().isEmpty()) { return "AI did not attack"; }
                    final Map<AbilityKey, Object> p = AbilityKey.newMap();
                    p.put(AbilityKey.Attackers, combat.getAttackers());
                    p.put(AbilityKey.AttackingPlayer, c.ai);
                    p.put(AbilityKey.AttackedTarget, new ArrayList<>(combat.getDefenders()));
                    c.game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclared, p, false);
                    c.resolveAll();
                    return c.ai.getLife() < 20 ? null : "life stayed at " + c.ai.getLife() + " with " + combat.getAttackers().size() + " attackers";
                }));
        l.add(play("12058", "Rise and Shine for its normal cost with a Darksteel Relic", Fid.APPROX, M1, true, "Rise and Shine",
                c -> { c.bf("Island", 2, c.ai); c.bf("Darksteel Relic", c.ai); c.hand("Rise and Shine", c.ai); }));
        l.add(play("12058", "solved Case of the Filched Falcon with noncreature artifacts to animate", Fid.APPROX, M1, true, "Case of the Filched Falcon",
                c -> { c.bf("Island", 3, c.ai); c.bf("Darksteel Relic", 2, c.ai); c.bf("Case of the Filched Falcon", c.ai).setSolved(true); }));
        // ---- Flat MC discovery: tap-cost activations must remain legal at the moment they are selected
        l.add(new Scenario("13001", "Tal Shiar Analyst stops pinging after its runaway-activation limit", Fid.APPROX, M1, true,
                c -> { c.bf("Tal Shiar Analyst", c.ai).setSickness(true); },
                c -> {
                    final Card analyst = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Tal Shiar Analyst".equals(k.getName())).findFirst().orElse(null);
                    if (analyst == null) { return "Tal Shiar Analyst is missing"; }
                    final SpellAbility ping = analyst.getSpellAbilities().stream()
                            .filter(sa -> sa.getApi() == ApiType.DealDamage).findFirst().orElse(null);
                    if (ping == null) { return "Tal Shiar Analyst's ping ability is missing"; }
                    ping.setActivatingPlayer(c.ai);
                    final forge.game.cost.CostTap tap = ping.getPayCosts().getCostPartByType(forge.game.cost.CostTap.class);
                    if (tap == null) { return "the ping has no tap cost"; }
                    if (c.controller().isStillCastable(ping)) { return "summoning-sick Analyst was considered castable"; }
                    if (tap.payAsDecided(c.ai, null, ping, false)) { return "the ping paid its tap cost while summoning sick"; }

                    analyst.setSickness(false);
                    if (!c.controller().isStillCastable(ping)) { return "the ping was not payable after summoning sickness ended"; }
                    for (int i = 0; i < RunawayLoop.LIMIT; i++) { RunawayLoop.note(c.ai, ping); }
                    final AiPlayDecision opinion = SpellApiToAi.Converter.get(ping).canPlayWithSubs(c.ai, ping).decision();
                    if (opinion != AiPlayDecision.StopRunawayActivations) {
                        return "the damage AI did not preserve the runaway rejection: " + opinion;
                    }
                    return c.controller().isLegalDiscovery(ping, opinion)
                            ? "FlatMC re-added an ability rejected by the runaway-activation guard" : null;
                }));
        l.add(new Scenario("dvana-tap-cost", "D'Vana Tendi cannot use its untap ability while sick or already tapped", Fid.APPROX, M1, true,
                c -> { c.bf("D'Vana Tendi, Optimistic Ensign", c.ai).setSickness(true); c.bf("Forest", c.ai); },
                c -> {
                    final Card tendi = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "D'Vana Tendi, Optimistic Ensign".equals(k.getName())).findFirst().orElse(null);
                    final Card forest = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Forest".equals(k.getName())).findFirst().orElse(null);
                    if (tendi == null || forest == null) { return "D'Vana Tendi or its target Forest is missing"; }
                    final SpellAbility untap = tendi.getSpellAbilities().stream()
                            .filter(sa -> sa.getApi() == ApiType.Untap).findFirst().orElse(null);
                    if (untap == null) { return "D'Vana Tendi's untap ability is missing"; }
                    untap.setActivatingPlayer(c.ai);
                    untap.getTargets().add(forest);
                    final forge.game.cost.CostTap tap = untap.getPayCosts().getCostPartByType(forge.game.cost.CostTap.class);
                    if (tap == null) { return "the untap ability has no tap cost"; }
                    if (c.controller().isStillCastable(untap)) { return "summoning-sick D'Vana was considered castable"; }
                    if (tap.payAsDecided(c.ai, null, untap, false)) { return "D'Vana paid its tap cost while summoning sick"; }

                    tendi.setSickness(false);
                    if (!c.controller().isStillCastable(untap)) { return "untapped D'Vana was not considered castable"; }
                    tendi.setTapped(true);
                    if (c.controller().isStillCastable(untap)) { return "tapped D'Vana was considered castable"; }
                    return tap.payAsDecided(c.ai, null, untap, false)
                            ? "D'Vana paid its tap cost while already tapped" : null;
                }));
        // ---- Flat MC: equip {0}, counters, wipes, land wipes
        l.add(play("FMC-equip0", "Lightning Greaves (equip {0}) onto a creature that has none", Fid.APPROX, M1, true, "Lightning Greaves",
                c -> { c.bf("Lightning Greaves", c.ai); c.bf("Grizzly Bears", c.ai); c.bf("Grizzly Bears", c.opp); }));
        l.add(noPlay("FMC-equip0", "Lightning Greaves is not moved onto the creature it already equips", Fid.APPROX, M1, true, "Lightning Greaves",
                c -> { final Card g = c.bf("Lightning Greaves", c.ai); final Card b = c.bf("Grizzly Bears", c.ai); g.attachToEntity(b, null); c.bf("Grizzly Bears", c.opp); }));
        // Exercise the cap through two successful payment/stack/resolution cycles, not hand-written counter increments.
        l.add(new Scenario("FMC-equip0", "Lightning Greaves cannot move a third time after two real equip activations", Fid.APPROX, M1, true,
                c -> {
                    final Card g = c.bf("Lightning Greaves", c.ai);
                    final Card first = c.bf("Grizzly Bears", c.ai);
                    final Card second = c.bf("Grizzly Bears", c.ai);
                    final Card third = c.bf("Grizzly Bears", c.ai);
                    c.bf("Grizzly Bears", c.opp);
                    g.attachToEntity(first, null);
                    equipTo(c, g, equipOf(c, g), second);
                    equipTo(c, g, equipOf(c, g), third);
                },
                c -> {
                    final SpellAbility equip = equipOf(c, "Lightning Greaves");
                    if (ActivationGuard.problem(c.ai, equip) == null) {
                        return "guard still allows a third free equip after two successful activations";
                    }
                    return c.plays("Lightning Greaves") ? "Flat MC re-offered Lightning Greaves after the free-equip limit" : null;
                }));
        l.add(new Scenario("FMC-equip0", "control: Lightning Greaves may still move to the other creature before it has moved this turn", Fid.APPROX, M1, true,
                c -> { final Card g = c.bf("Lightning Greaves", c.ai); final Card a = c.bf("Grizzly Bears", c.ai); c.bf("Grizzly Bears", c.ai); g.attachToEntity(a, null); },
                c -> {
                    final SpellAbility equip = equipOf(c, "Lightning Greaves");
                    final String problem = ActivationGuard.problem(c.ai, equip);
                    return problem == null ? null : "the guard refused the first move of the Greaves: " + problem;
                }));
        // Counts are per permanent, but shared by its printed and granted equip abilities.
        l.add(new Scenario("FMC-equip0", "two Lightning Greaves: only the Equipment that actually moved twice is limited", Fid.APPROX, M1, true,
                c -> {
                    final Card g1 = c.bf("Lightning Greaves", c.ai);
                    final Card g2 = c.bf("Lightning Greaves", c.ai);
                    final Card a = c.bf("Grizzly Bears", c.ai);
                    final Card b = c.bf("Serra Angel", c.ai);
                    final Card d = c.bf("Gladecover Scout", c.ai);
                    g1.attachToEntity(a, null);
                    g2.attachToEntity(d, null);
                    equipTo(c, g1, equipOf(c, g1), b);
                    equipTo(c, g1, equipOf(c, g1), a);
                },
                c -> {
                    final Card a = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Grizzly Bears".equals(card.getName())).findFirst().orElse(null);
                    final Card d = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Gladecover Scout".equals(card.getName())).findFirst().orElse(null);
                    final Card moved = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Lightning Greaves".equals(card.getName()) && card.getEquipping() == a)
                            .findFirst().orElse(null);
                    final Card untouched = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Lightning Greaves".equals(card.getName()) && card.getEquipping() == d)
                            .findFirst().orElse(null);
                    if (moved == null || untouched == null) { return "setup did not preserve the two distinct Greaves attachments"; }
                    final String first = ActivationGuard.problem(c.ai, equipOf(c, moved));
                    final String second = ActivationGuard.problem(c.ai, equipOf(c, untouched));
                    if (first == null) { return "the Greaves that moved twice may move again"; }
                    return second == null ? null : "the second Greaves is refused although it never moved: " + second;
                }));
        l.add(new Scenario("FMC-equip0", "control: two successful paid Bonesplitter equips are not subject to the free-equip cap", Fid.APPROX, M1, true,
                c -> {
                    final Card g = c.bf("Bonesplitter", c.ai);
                    c.bf("Plains", 2, c.ai);
                    final Card a = c.bf("Grizzly Bears", c.ai);
                    final Card b = c.bf("Grizzly Bears", c.ai);
                    final Card d = c.bf("Grizzly Bears", c.ai);
                    g.attachToEntity(a, null);
                    equipTo(c, g, equipOf(c, g), b);
                    equipTo(c, g, equipOf(c, g), d);
                },
                c -> {
                    final String problem = ActivationGuard.problem(c.ai, equipOf(c, "Bonesplitter"));
                    return problem == null ? null : "the guard refused a paid equip: " + problem;
                }));
        l.add(new Scenario("FMC-equip0", "Auriok Steelshaper's reduction makes Equip {1} free for the Equipment-wide limit", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Auriok Steelshaper", c.ai);
                    final Card g = c.bf("Bonesplitter", c.ai);
                    final Card a = c.bf("Grizzly Bears", c.ai);
                    final Card b = c.bf("Grizzly Bears", c.ai);
                    final Card d = c.bf("Grizzly Bears", c.ai);
                    g.attachToEntity(a, null);
                    final SpellAbility equip = equipOf(c, g);
                    if (!RunawayLoop.isFreeEquip(c.ai, equip)) {
                        throw new AssertionError("setup: Auriok Steelshaper did not reduce Equip {1} to zero");
                    }
                    equipTo(c, g, equip, b);
                    equipTo(c, g, equip, d);
                },
                c -> {
                    final SpellAbility equip = equipOf(c, "Bonesplitter");
                    if (ActivationGuard.problem(c.ai, equip) == null) {
                        return "two successful zero-mana equips discounted by Auriok Steelshaper were not counted";
                    }
                    return c.plays("Bonesplitter") ? "Flat MC re-offered the discounted free equip after its limit" : null;
                }));
        l.add(new Scenario("FMC-equip0", "Puresteel's granted Equip {0} is covered by the Equipment-wide activation limit", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Puresteel Paladin", c.ai);
                    final Card g = c.bf("Lightning Greaves", c.ai);
                    c.bf("Sol Ring", c.ai);
                    c.bf("Darksteel Relic", c.ai); // three artifacts enable Puresteel's granted equip {0}
                    final Card a = c.bf("Grizzly Bears", c.ai);
                    final Card b = c.bf("Grizzly Bears", c.ai);
                    final Card d = c.bf("Grizzly Bears", c.ai);
                    g.attachToEntity(a, null);
                    // Puresteel grants the Equipment's existing equip ability a zero cost; it does not
                    // create a second SpellAbility on the Equipment.
                    c.game.getAction().checkStateEffects(true);
                    final SpellAbility equip = equipOf(c, g);
                    if (!RunawayLoop.isFreeEquip(c.ai, equip)) {
                        throw new AssertionError("setup: Puresteel did not reduce Lightning Greaves' equip cost to zero");
                    }
                    equipTo(c, g, equip, b);
                    if (!RunawayLoop.exceededEquipByCard(c.ai, equip, 1)) {
                        throw new AssertionError("setup: the first free equip activation was not counted");
                    }
                    equipTo(c, g, equip, d);
                    if (!RunawayLoop.exceededEquipByCard(c.ai, equip, 2)) {
                        throw new AssertionError("setup: the second free equip activation was not counted");
                    }
                },
                c -> {
                    final Card gear = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Lightning Greaves".equals(card.getName())).findFirst().orElse(null);
                    if (gear == null) { return "Lightning Greaves left the battlefield"; }
                    final SpellAbility equip = equipOf(c, gear);
                    if (ActivationGuard.problem(c.ai, equip) == null) {
                        return "Equipment's equip ability remained available after two free activations";
                    }
                    return c.plays("Lightning Greaves") ? "Flat MC re-offered the Equipment after two activations across its equip abilities" : null;
                }));
        l.add(new Scenario("FMC-equip0", "Flat MC preserves AttachAi's target instead of trying an unusable high-value creature", Fid.APPROX, M1, true,
                c -> {
                    c.game.AI_FLAT_MONTE_CARLO = true;
                    final Card steelshaper = c.bf("Auriok Steelshaper", c.ai);
                    steelshaper.setSickness(true); // Haste is useful here; Steelshaper is AttachAi's EquipMe:Once preference.
                    c.bf("Lightning Greaves", c.ai);
                    c.bf("Colossus of Akros", c.ai); // high-value 10/10, but Defender makes it an undesirable target
                    c.bf("Grizzly Bears", c.opp);
                },
                c -> {
                    final SpellAbility equip = c.playOf("Lightning Greaves");
                    if (equip == null) { return "AI did not choose Lightning Greaves" + c.why("Lightning Greaves"); }
                    final Card steelshaper = c.ai.getCreaturesInPlay().stream()
                            .filter(card -> "Auriok Steelshaper".equals(card.getName())).findFirst().orElse(null);
                    if (c.target(equip) != steelshaper) {
                        return "AttachAi's preferred Steelshaper target was replaced with " + c.target(equip);
                    }
                    if (!RunawayLoop.isFreeEquip(c.ai, equip)) {
                        return "setup did not provide a genuinely free Equip {0} activation";
                    }
                    if (!FlatMonteCarloPicker.alternativeTargets(c.ai, equip, 5).isEmpty()) {
                        return "Flat MC still generated alternate targets for an Equipment activation";
                    }
                    if (c.controller().isLegalDiscovery(equip, AiPlayDecision.CantPlayAi)) {
                        return "Flat MC can still rediscover an equip ability rejected by AttachAi";
                    }
                    if (!ComputerUtil.handlePlayingSpellAbility(c.ai, equip, null)) {
                        return "the AI selected the equip target but could not pay/put the activation on the stack";
                    }
                    c.resolveAll();
                    final Card gear = equip.getHostCard();
                    if (gear.getEquipping() != steelshaper) {
                        return "the resolved equip did not leave Lightning Greaves on the selected Steelshaper: " + gear.getEquipping();
                    }
                    return c.plays("Lightning Greaves") ? "Flat MC re-offered the free equip after its first successful activation" : null;
                }));
        l.add(new Scenario("FMC-ozolith", "Ozolith, the Shattered Spire puts its counter on a creature, not on a noncreature artifact", Fid.APPROX, "MAIN1", true,
                c -> { c.bf("Forest", 2, c.ai); c.bf("Ozolith, the Shattered Spire", c.ai); c.bf("Sol Ring", c.ai); c.bf("Darksteel Relic", c.ai); c.bf("Grizzly Bears", c.ai); },
                c -> {
                    final SpellAbility sa = c.playOf("Ozolith, the Shattered Spire");
                    if (sa == null) { return "AI did not activate Ozolith" + c.why("Ozolith, the Shattered Spire"); }
                    final Card got = c.target(sa);
                    return got != null && got.isCreature() ? null : "counter went to " + got;
                }));
        l.add(play("FMC-wrath", "a wrath when the opponent's board is far better than the AI's", Fid.APPROX, "MAIN2", true, "Wrath of God",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Wrath of God", c.ai); c.bf("Grizzly Bears", c.ai);
                    c.bf("Serra Angel", c.opp); c.bf("Baneslayer Angel", c.opp); c.bf("Craterhoof Behemoth", c.opp); }));
        l.add(noPlay("FMC-wrath", "no wrath when the AI's own board is the better one", Fid.APPROX, "MAIN2", true, "Wrath of God",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Wrath of God", c.ai); c.bf("Serra Angel", c.ai); c.bf("Baneslayer Angel", c.ai);
                    c.bf("Grizzly Bears", c.opp); }));
        l.add(play("FMC-armageddon", "Armageddon when the AI's creatures are far ahead and the opponent is on a clock", Fid.APPROX, "MAIN2", true, "Armageddon",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Armageddon", c.ai); c.bf("Serra Angel", c.ai); c.bf("Baneslayer Angel", c.ai);
                    c.bf("Mountain", 5, c.opp); c.bf("Grizzly Bears", c.opp); c.opp.setLife(10, null); }));
        l.add(noPlay("FMC-armageddon", "no Armageddon when the opponent's creatures are ahead", Fid.APPROX, "MAIN2", true, "Armageddon",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Armageddon", c.ai); c.bf("Grizzly Bears", c.ai);
                    c.bf("Mountain", 5, c.opp); c.bf("Serra Angel", c.opp); c.bf("Baneslayer Angel", c.opp); }));
        l.add(play("FMC-armageddon", "Armageddon when the AI's own lands are indestructible", Fid.APPROX, "MAIN2", true, "Armageddon",
                c -> { c.bf("Plains", c.ai); c.bf("Darksteel Citadel", 3, c.ai); c.hand("Armageddon", c.ai); c.hand("Grizzly Bears", c.ai);
                    c.bf("Mountain", 5, c.opp); c.hand("Serra Angel", c.opp); }));
        l.add(noPlay("12765", "a second Aether Vial next to one already in play", Fid.APPROX, M1, true, "Aether Vial",
                c -> { c.bf("Mountain", c.ai); final Card v = c.bf("Aether Vial", c.ai); c.counters(v, CounterEnumType.CHARGE, 1); c.hand("Aether Vial", c.ai); }));
        l.add(noPlay("12766", "Aura on its creature while the opponent's Spellskite can redirect it", Fid.APPROX, M1, true, "Rancor",
                c -> { c.bf("Forest", c.ai); c.bf("Grizzly Bears", c.ai); c.hand("Rancor", c.ai); c.bf("Spellskite", c.opp); }));
        // Spellskite's {U/P} paid with life: the AI redirected every untap of the opponent's land (16 -> 6 life) because only a few cards opt in to a limit
        l.add(noPlay("phyrexian-spellskite-untap", "Spellskite paying 2 life to redirect the untap of the opponent's own land", Fid.EXACT, M1, false, "Spellskite",
                c -> { c.ai.setLife(16, null); c.bf("Mountain", 2, c.ai); c.bf("Spellskite", c.ai);
                    final Card follower = c.bf("Kiora's Follower", c.opp); final Card coast = c.bf("Yavimaya Coast", c.opp);
                    final SpellAbility untap = follower.getSpellAbilities().stream().filter(sa -> sa.getApi() == ApiType.Untap).findFirst().get();
                    untap.setActivatingPlayer(c.opp); untap.getTargets().add(coast); c.game.getStack().add(untap);
                    if (c.game.getStack().isEmpty()) { throw new IllegalStateException("the opponent's ability did not reach the stack"); } }));
        l.add(play("phyrexian-spellskite-bolt", "Spellskite paying 2 life to keep its creature from a Lightning Bolt", Fid.APPROX, M1, false, "Spellskite",
                c -> { c.ai.setLife(16, null); c.bf("Mountain", 2, c.ai); c.bf("Spellskite", c.ai); final Card bears = c.bf("Grizzly Bears", c.ai); c.stack(c.opp, "Lightning Bolt", bears); }));
        l.add(noPlay("phyrexian-spellskite-low-life", "Spellskite paying life at 5 life, even to keep its creature from a Lightning Bolt", Fid.APPROX, M1, false, "Spellskite",
                c -> { c.ai.setLife(5, null); c.bf("Mountain", 2, c.ai); c.bf("Spellskite", c.ai); final Card bears = c.bf("Grizzly Bears", c.ai); c.stack(c.opp, "Lightning Bolt", bears); }));
        l.add(new Scenario("phyrexian-activated-life-floor", "An activated ability's Phyrexian mana never takes the AI below 4 life", Fid.EXACT, M1, true,
                c -> { c.bf("Mountain", 2, c.ai); c.bf("Spellskite", c.ai); },
                c -> {
                    final Card skite = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Spellskite")).findFirst().get();
                    final SpellAbility sa = skite.getSpellAbilities().stream().filter(s -> s.getApi() == ApiType.ChangeTargets).findFirst().get();
                    sa.setActivatingPlayer(c.ai);
                    c.ai.setLife(6, null);
                    if (!ComputerUtilMana.canPayLifeForManaShard(c.ai, sa, 2)) { return "at 6 life, which leaves the 4 that a PayLife cost keeps, the AI refused to pay"; }
                    c.ai.setLife(5, null);
                    if (ComputerUtilMana.canPayLifeForManaShard(c.ai, sa, 2)) { return "at 5 life the AI paid 2 for Spellskite and was left with 3"; }
                    return ComputerUtilMana.canPayLifeForManaShard(c.ai, sa, 4) ? "a second Phyrexian pip would have left 1 life" : null;
                }));
        // a deck that is not built around the graveyard: Nethergoyf (escape) is a card to cast, not one to Thoughtseize away
        l.add(new Scenario("12888", "Thoughtseize aimed at the AI itself to discard Nethergoyf", Fid.EXACT, "MAIN2", true,
                c -> { c.bf("Swamp", 2, c.ai); c.hand("Thoughtseize", c.ai); c.hand("Thoughtseize", c.ai); c.hand("Nethergoyf", c.ai); c.hand("Lightning Bolt", c.opp); },
                c -> {
                    final SpellAbility sa = c.first();
                    if (sa == null || !sa.getHostCard().getName().equals("Thoughtseize") || !sa.usesTargeting()) { return null; }
                    for (final forge.game.GameEntity e : sa.getTargets().getTargetEntities()) {
                        if (e == c.ai) { return "Thoughtseize aimed at the AI itself"; }
                    }
                    return null;
                }));
        l.add(new Scenario("estrid-mask-own-target", "Estrid's Mask uses its friendly attachment preference instead of enchanting an opposing permanent", Fid.EXACT, M1, true,
                c -> {
                    final Card estrid = c.bf("Estrid, the Masked", c.ai);
                    c.counters(estrid, CounterEnumType.LOYALTY, 3);
                    c.bf("Grizzly Bears", c.ai);
                    c.bf("Baneslayer Angel", c.opp);
                },
                c -> {
                    final SpellAbility sa = c.tokenAbility("Estrid, the Masked");
                    if (sa == null) { return "Estrid did not activate its Mask ability" + c.why("Estrid, the Masked"); }
                    final Card target = c.target(sa);
                    return target != null && target.getController() == c.ai ? null : "Mask targeted " + target + " instead of an AI permanent";
                }));
        l.add(new Scenario("estrid-mask-no-friendly-target", "Estrid does not spend loyalty to give an opponent an Umbra Armor Aura when it has no friendly target", Fid.EXACT, M1, true,
                c -> {
                    final Card estrid = c.bf("Estrid, the Masked", c.ai);
                    c.counters(estrid, CounterEnumType.LOYALTY, 3);
                    c.bf("Baneslayer Angel", c.opp);
                },
                c -> {
                    final SpellAbility sa = c.tokenAbility("Estrid, the Masked");
                    return sa == null ? null : "used the Mask ability on " + c.target(sa);
                }));
        l.add(new Scenario("13029", "Conspicuous Snoop with Boggart Harbinger: the Harbinger is cast and puts Kiki-Jiki on top, not Goblin Trashmaster", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Swamp", 3, c.ai);
                    c.bf("Conspicuous Snoop", c.ai);
                    c.hand("Boggart Harbinger", c.ai);
                    c.hand("Sling-Gang Lieutenant", c.ai);
                    c.lib("Goblin Trashmaster", c.ai);
                    c.lib("Kiki-Jiki, Mirror Breaker", c.ai);
                    c.lib("Mountain", 5, c.ai);
                },
                c -> {
                    final SpellAbility cast = c.playOf("Boggart Harbinger");
                    if (cast == null) {
                        return "the Harbinger was not cast, the AI did " + c.plays();
                    }
                    final Card harbinger = cast.getHostCard();
                    final SpellAbility fetch = harbinger.getTriggers().get(0).ensureAbility().copy(c.ai);
                    final CardCollection library = new CardCollection(c.ai.getCardsIn(ZoneType.Library));
                    final Card chosen = forge.ai.ability.ChangeZoneAi.chooseCardToHiddenOriginChangeZone(ZoneType.Library,
                            Arrays.asList(ZoneType.Library), fetch, new CardCollection(CardLists.getValidCards(library, "Card.Goblin", c.ai, harbinger, fetch)),
                            c.ai, c.ai);
                    return chosen != null && "Kiki-Jiki, Mirror Breaker".equals(chosen.getName()) ? null
                            : "the Harbinger would put " + chosen + " on top";
                }));
        l.add(new Scenario("13029-kiki-on-top", "Conspicuous Snoop with Kiki-Jiki on top of the library: the Snoop copies itself, once for each Goblin the opponent's life takes", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Swamp", 3, c.ai);
                    c.bf("Conspicuous Snoop", c.ai);
                    c.bf("Boggart Harbinger", c.ai);
                    c.hand("Sling-Gang Lieutenant", c.ai);
                    c.lib("Mountain", 5, c.ai);
                    final Card kiki = c.lib("Kiki-Jiki, Mirror Breaker", c.ai);
                    c.ai.getZone(ZoneType.Library).remove(kiki);
                    c.ai.getZone(ZoneType.Library).add(kiki, 0);
                    c.opp.setLife(10, null);
                },
                c -> {
                    final SpellAbility sa = c.first();
                    return sa != null && sa.getApi() == ApiType.CopyPermanent && sa.getHostCard() != null
                            && "Conspicuous Snoop".equals(sa.getHostCard().getName()) ? null
                            : "the AI's first play was " + sa + " from " + (sa == null ? null : sa.getHostCard());
                }));
        l.add(new Scenario("13015", "Ugin's Labyrinth does not imprint Nulldrifter when it can be cast", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 4, c.ai);
                    c.bf("Ugin's Labyrinth", c.ai);
                    c.hand("Nulldrifter", c.ai);
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    if (labyrinth == null) { return "Ugin's Labyrinth is missing"; }
                    final SpellAbility imprint = labyrinth.getTriggers().get(0).ensureAbility();
                    imprint.setActivatingPlayer(c.ai);
                    return c.shouldRunAiTrigger(imprint, false) ? "accepted an imprint of castable Nulldrifter" : null;
                }));
        l.add(new Scenario("13015", "Ugin's Labyrinth returns its card at the opponent's end step, not in the AI's main phase", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 3, c.ai);
                    c.uginLabyrinthWithExiled("Nulldrifter");
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.AnotherTime
                            ? null : "Ugin's Labyrinth was not deferred outside the opponent's end step";
                }));
        l.add(new Scenario("13016", "Ugin's Labyrinth returns its card in response to Assassin's Trophy", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 3, c.ai);
                    final Card labyrinth = c.uginLabyrinthWithExiled("Nulldrifter");
                    c.stack(c.opp, "Assassin's Trophy", labyrinth);
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.WillPlay
                            ? null : "Ugin's Labyrinth did not respond to Assassin's Trophy";
                }));
        l.add(new Scenario("13016-bounce", "Ugin's Labyrinth returns its card in response to Boomerang", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 3, c.ai);
                    final Card labyrinth = c.uginLabyrinthWithExiled("Nulldrifter");
                    c.stack(c.opp, "Boomerang", labyrinth);
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.WillPlay
                            ? null : "Ugin's Labyrinth did not respond to Boomerang";
                }));
        l.add(new Scenario("13016", "Ugin's Labyrinth returns its card before Disruptor Flute can name it", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 3, c.ai);
                    c.uginLabyrinthWithExiled("Nulldrifter");
                    c.stack(c.opp, "Disruptor Flute");
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.WillPlay
                            ? null : "Ugin's Labyrinth did not respond to Disruptor Flute";
                }));
        l.add(new Scenario("13016", "Ugin's Labyrinth does not return Nulldrifter when only the Labyrinth itself would provide the missing mana", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", c.ai);
                    c.uginLabyrinthWithExiled("Nulldrifter");
                    c.stack(c.opp, "Disruptor Flute");
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.AnotherTime
                            ? null : "returned Nulldrifter despite not having enough mana after tapping Ugin's Labyrinth";
                }));
        l.add(new Scenario("13016", "Ugin's Labyrinth returns its card in response to Boseiju", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 3, c.ai);
                    final Card labyrinth = c.uginLabyrinthWithExiled("Nulldrifter");
                    final Card boseiju = c.hand("Boseiju, Who Endures", c.opp);
                    final SpellAbility channel = boseiju.getSpellAbilities().stream()
                            .filter(sa -> sa.getApi() == ApiType.Destroy).findFirst().orElse(null);
                    if (channel == null) { throw new AssertionError("Boseiju's channel ability was not found"); }
                    channel.setActivatingPlayer(c.opp);
                    channel.getTargets().add(labyrinth);
                    c.game.getStack().add(channel);
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.WillPlay
                            ? null : "Ugin's Labyrinth did not respond to Boseiju's channel ability";
                }));
        l.add(new Scenario("13016", "Ugin's Labyrinth returns its card at the opponent's end step", Fid.EXACT, "END_OF_TURN", false,
                c -> {
                    c.bf("Island", c.ai); c.bf("Plains", 3, c.ai);
                    c.uginLabyrinthWithExiled("Nulldrifter");
                },
                c -> {
                    final Card labyrinth = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Ugin's Labyrinth".equals(card.getName())).findFirst().orElse(null);
                    final SpellAbility ret = labyrinth == null ? null : c.uginLabyrinthReturn(labyrinth);
                    return ret != null && c.controller().canPlaySa(ret) == AiPlayDecision.WillPlay
                            ? null : "Ugin's Labyrinth did not return its card at the opponent's end step";
                }));
        l.add(new Scenario("13017", "Thought-Knot Seer exiles Serra's Emissary instead of Birds of Paradise", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Wastes", 4, c.ai);
                    c.hand("Birds of Paradise", c.opp);
                    c.hand("Serra's Emissary", c.opp);
                    c.hand("Eladamri's Call", c.opp);
                    c.hand("Opt", c.opp);
                    final SpellAbility cast = c.hand("Thought-Knot Seer", c.ai).getFirstSpellAbility();
                    cast.setActivatingPlayer(c.ai);
                    if (!ComputerUtil.playStack(cast, c.ai, c.game)) {
                        throw new AssertionError("Thought-Knot Seer could not be cast in the regression setup");
                    }
                    c.resolveAll();
                },
                c -> c.opp.getCardsIn(ZoneType.Exile).anyMatch(card -> "Serra's Emissary".equals(card.getName()))
                        ? null : "Thought-Knot Seer exiled " + c.opp.getCardsIn(ZoneType.Exile)
                        + " instead of Serra's Emissary; remaining hand=" + c.opp.getCardsIn(ZoneType.Hand)));
        // #13037: Thought-Knot Seer takes the first card of the OPPONENT's key card list that is in their hand and not in play
        l.add(tksKeyCards("13037", "Thought-Knot Seer exiles the first key card of the list, not the most expensive one (Iona)", "Eladamri, Korvecdal", false,
                c -> { c.hand("Eladamri, Korvecdal", c.opp); c.hand("Serra's Emissary", c.opp); c.hand("Iona, Shield of Emeria", c.opp); c.hand("Champion of Rhonas", c.opp); }));
        l.add(tksKeyCards("13037-in-play", "Thought-Knot Seer skips a key card that is already in play and takes the next one", "Serra's Emissary", false,
                c -> { c.bf("Eladamri, Korvecdal", c.opp); c.hand("Serra's Emissary", c.opp); c.hand("Iona, Shield of Emeria", c.opp); c.hand("Champion of Rhonas", c.opp); }));
        l.add(tksKeyCards("13037-no-key-card", "Control: with no key card in their hand it still takes the most expensive card", "Iona, Shield of Emeria", false,
                c -> { c.hand("Birds of Paradise", c.opp); c.hand("Iona, Shield of Emeria", c.opp); c.hand("Opt", c.opp); }));
        l.add(tksKeyCards("13037-own-list", "The key cards of the AI's own deck do not decide what it takes from the opponent", "Serra's Emissary", true,
                c -> { c.hand("Birds of Paradise", c.opp); c.hand("Serra's Emissary", c.opp); }));
        l.add(new Scenario("nog-ambitious-cadet-promotion-once", "Nog's two promotion stages cannot be paid for repeatedly in one turn", Fid.APPROX, M1, true,
                c -> {
                    c.richMana();
                    c.bf("Nog, Ambitious Cadet", c.ai);
                },
                c -> {
                    final Card nog = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(card -> "Nog, Ambitious Cadet".equals(card.getName())).findFirst().orElse(null);
                    if (nog == null) { return "Nog is missing"; }
                    final SpellAbility scout = nog.getSpellAbilities().stream()
                            .filter(sa -> "Ferengi,Scout".equals(sa.getParam("Types"))).findFirst().orElse(null);
                    if (scout == null) { return "Nog's Rogue-to-Scout promotion ability is missing"; }
                    scout.setActivatingPlayer(c.ai);
                    if (c.controller().canPlaySa(scout) != AiPlayDecision.WillPlay) { return "Nog's Rogue-to-Scout stage was not available"; }
                    c.resolve(scout);
                    final SpellAbility officer = nog.getSpellAbilities().stream()
                            .filter(sa -> "Ferengi,Officer".equals(sa.getParam("Types"))).findFirst().orElse(null);
                    if (officer == null) { return "Nog's Scout-to-Officer promotion ability is missing after the first promotion"; }
                    officer.setActivatingPlayer(c.ai);
                    if (c.controller().canPlaySa(officer) != AiPlayDecision.WillPlay) { return "Nog's Scout-to-Officer stage was not available after the first promotion"; }
                    c.resolve(officer);
                    final SpellAbility officerAgain = nog.getSpellAbilities().stream()
                            .filter(sa -> "Ferengi,Officer".equals(sa.getParam("Types"))).findFirst().orElse(null);
                    return officerAgain != null && c.controller().canPlaySa(officerAgain) == AiPlayDecision.WillPlay
                            ? "Nog still had a useful promotion activation available after becoming an Officer" : null;
                }));
        l.add(noPlay("willowdusk-zero-life-change", "Willowdusk does not pay mana or tap when no life was gained or lost", Fid.EXACT, M1, true,
                "Willowdusk, Essence Seer",
                c -> { c.richMana(); c.bf("Willowdusk, Essence Seer", c.ai); c.bf("Grizzly Bears", c.ai); }));
        l.add(new Scenario("parting-gust-promises-gift", "Parting Gust chooses the Fish gift when exiling an opposing creature", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Plains", 2, c.ai);
                    c.hand("Parting Gust", c.ai);
                    c.bf("Baneslayer Angel", c.opp);
                },
                c -> {
                    final List<SpellAbility> gusts = c.plays().stream()
                            .filter(sa -> sa.getHostCard() != null && "Parting Gust".equals(sa.getHostCard().getName()))
                            .collect(Collectors.toList());
                    if (gusts.isEmpty()) { return "AI did not consider Parting Gust" + c.why("Parting Gust"); }
                    return gusts.stream().allMatch(SpellAbility::isGiftPromised)
                            ? null : "AI considered Parting Gust without promising the Fish gift: " + gusts;
                }));
        l.add(new Scenario("parting-gust-owner-not-controller", "unpromised Parting Gust can exile an opponent-controlled creature owned by the AI", Fid.EXACT, M1, true,
                c -> {
                    c.bf("Plains", 2, c.ai);
                    final Card bears = c.bf("Baneslayer Angel", c.ai);
                    bears.setController(c.opp, c.game.getNextTimestamp());
                    c.hand("Parting Gust", c.ai);
                },
                c -> {
                    final SpellAbility gust = c.ai.getCardsIn(ZoneType.Hand).stream()
                            .filter(card -> "Parting Gust".equals(card.getName())).findFirst().orElseThrow().getFirstSpellAbility();
                    gust.setActivatingPlayer(c.ai);
                    final AiPlayDecision decision = SpellApiToAi.Converter.get(gust).canPlayWithSubs(c.ai, gust).decision();
                    return decision == AiPlayDecision.CantPlayAi
                            ? "rejected the unpaid Gift mode based on current controller instead of owner" : null;
                }));
        l.add(new Scenario("crashing-drawbridge-haste-lethal-ancients", "Crashing Drawbridge grants haste to a lethal Defender attacker under Felothar", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Crashing Drawbridge", c.ai);
                    c.bf("Felothar the Steadfast", c.ai);
                    final Card ancients = c.bf("Indomitable Ancients", c.ai);
                    ancients.setSickness(true);
                    c.opp.setLife(10, null);
                },
                c -> c.plays("Crashing Drawbridge") ? null
                        : "AI did not activate Drawbridge to enable Felothar's lethal toughness-based attack" + c.why("Crashing Drawbridge")));
        l.add(noPlay("willowdusk-zero-life-change", "Willowdusk does not pay {1} and tap when no life was gained or lost", Fid.EXACT, M1, true,
                "Willowdusk, Essence Seer",
                c -> {
                    c.bf("Plains", 2, c.ai);
                    c.bf("Willowdusk, Essence Seer", c.ai);
                    c.bf("Grizzly Bears", c.ai);
                }));
        // Exiling from an opponent's hand or library: ChangeZoneAi's "exiling or bouncing" pick took the opponent's worst card,
        // because PlayerControllerAi passes the AI itself as the zone's player
        l.add(new Scenario("opponent-hidden-zone-pick", "Tidehollow Sculler exiles the castable Shivan Dragon, not Llanowar Elves", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", c.ai); c.bf("Swamp", c.ai); c.bf("Mountain", 6, c.opp); c.hand("Shivan Dragon", c.opp); c.hand("Llanowar Elves", c.opp); c.hand("Forest", c.opp); },
                c -> {
                    final SpellAbility cast = c.hand("Tidehollow Sculler", c.ai).getFirstSpellAbility();
                    cast.setActivatingPlayer(c.ai);
                    c.decisions++; // the enter trigger's target and pick are the AI controller's
                    c.resolve(cast);
                    final List<String> exiled = c.opp.getCardsIn(ZoneType.Exile).stream().map(Card::getName).collect(Collectors.toList());
                    return exiled.equals(List.of("Shivan Dragon")) ? null : "exiled " + exiled;
                }));
        // The same pick from a battlefield with cards of both players: the opponent's best card, never the AI's own,
        // whichever card the shuffle puts first
        l.add(new Scenario("mixed-controller-battlefield-pick", "Drake Familiar returns the opponent's Moat, not the AI's Doubling Season", Fid.EXACT, M1, true,
                c -> { c.bf("Island", 2, c.ai); c.bf("Doubling Season", c.ai); c.bf("Moat", c.opp); c.bf("High Ground", c.opp); },
                c -> {
                    final SpellAbility cast = c.hand("Drake Familiar", c.ai).getFirstSpellAbility();
                    cast.setActivatingPlayer(c.ai);
                    c.decisions++; // the enter trigger's pick is the AI controller's
                    c.resolve(cast);
                    final List<String> returned = c.game.getPlayers().stream().flatMap(p -> p.getCardsIn(ZoneType.Hand).stream())
                            .filter(Card::isEnchantment).map(Card::getName).collect(Collectors.toList());
                    return returned.equals(List.of("Moat")) ? null : "returned " + returned;
                }));

        // ---------------- a {T} ability that is used again and again (Samite Healer, Ley Druid): is the cost really paid?
        l.add(new Scenario("samite-healer-repeat", "Samite Healer prevents damage once: its {T} cost is paid, so it cannot be activated again", Fid.APPROX, M1, false,
                c -> {
                    c.bf("Plains", c.ai);
                    c.bf("Samite Healer", c.ai);
                    final Card elves = c.bf("Llanowar Elves", c.ai); // a 1/1: one prevented damage saves it from Gut Shot
                    c.stack(c.opp, "Gut Shot", elves);
                },
                c -> activatedAtMostOnce(c, "Samite Healer")));
        l.add(new Scenario("ley-druid-repeat", "Ley Druid untaps a land once: its {T} cost is paid, so it cannot untap lands again and again", Fid.APPROX, "MAIN2", true,
                c -> {
                    c.bf("Forest", 3, c.ai);
                    c.bf("Forest", c.ai).setTapped(true);
                    c.bf("Ley Druid", c.ai);
                    c.hand("Giant Spider", c.ai); // {3}{G}: one mana short of four until the Druid untaps the fourth land
                },
                c -> activatedAtMostOnce(c, "Ley Druid")));

        // the reports behind it: Samite Healer, Ley Druid and Prodigal Sorcerer used again and again, always facing lethal damage after blocks. A tapped
        // or summoning-sick source cannot pay its {T}: the heuristics answer "can't play" (not "can't afford") for it, and discovery let that through
        final Setup lethalAttack = c -> {
            c.ai.setLife(3, null);
            final Card att = c.bf("Hill Giant", c.opp);
            final Combat combat = new Combat(c.opp);
            combat.addAttacker(att, c.ai);
            c.game.getPhaseHandler().setCombat(combat);
        };
        l.add(new Scenario("tapper-tapped-lethal", "a tapped Samite Healer facing lethal damage after blocks is not offered, not discovered, not payable", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.bf("Plains", c.ai); c.bf("Samite Healer", c.ai).setTapped(true); lethalAttack.run(c); },
                c -> unpayableTapperIsNeverUsed(c, "Samite Healer")));
        l.add(new Scenario("tapper-sick-lethal", "a summoning-sick Prodigal Sorcerer facing lethal damage after blocks is not offered, not discovered, not payable", Fid.APPROX,
                "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.bf("Island", c.ai); c.bf("Prodigal Sorcerer", c.ai).setSickness(true); lethalAttack.run(c); },
                c -> unpayableTapperIsNeverUsed(c, "Prodigal Sorcerer")));
        l.add(new Scenario("tapper-tapped-ley-druid", "a tapped Ley Druid with a tapped land is not offered, not discovered, not payable", Fid.APPROX, "MAIN2", true,
                c -> {
                    c.bf("Forest", 3, c.ai);
                    c.bf("Forest", c.ai).setTapped(true);
                    c.bf("Ley Druid", c.ai).setTapped(true);
                    c.hand("Giant Spider", c.ai);
                },
                c -> unpayableTapperIsNeverUsed(c, "Ley Druid")));
        l.add(new Scenario("tapper-control", "control: an untapped Samite Healer that is not sick can pay its {T}", Fid.APPROX, "COMBAT_DECLARE_BLOCKERS", false,
                c -> { c.bf("Plains", c.ai); c.bf("Samite Healer", c.ai); lethalAttack.run(c); },
                c -> ComputerUtilCost.canPaySourceStateCost(tapAbilityOf(c, "Samite Healer"), c.ai) ? null
                        : "the guard calls a Samite Healer that can tap unpayable"));

        // ---------------- Bloodline Keeper: the second ability (transform with five Vampires)
        l.add(new Scenario("bloodline-keeper-transform", "with five Vampires Bloodline Keeper is transformed (the {B} ability)", Fid.EXACT, M1, true,
                c -> { c.richMana(); c.bf("Bloodline Keeper", c.ai); c.bf("Vampire Nighthawk", 4, c.ai); },
                c -> bloodlineKeeperTransforms(c) ? null : "AI never offered the transform ability of Bloodline Keeper" + c.why("Bloodline Keeper")));
        l.add(new Scenario("bloodline-keeper-transform-four", "control: with only four Vampires the transform ability is not offered", Fid.EXACT, M1, true,
                c -> { c.richMana(); c.bf("Bloodline Keeper", c.ai); c.bf("Vampire Nighthawk", 3, c.ai); },
                c -> bloodlineKeeperTransforms(c) ? "AI offered the transform ability with only four Vampires" : null));

        // ---------------- Charismatic Conqueror: the AI taps a hasty one-turn creature to deny the token
        l.add(new Scenario("charismatic-conqueror-blitz-hellion", "Blitz Hellion (haste, shuffled away at the end of the turn) is not tapped to deny Charismatic Conqueror's Vampire", Fid.APPROX, M1, true,
                c -> { c.richMana(); c.bf("Charismatic Conqueror", c.opp); },
                c -> {
                    final SpellAbility cast = c.hand("Blitz Hellion", c.ai).getFirstSpellAbility();
                    cast.setActivatingPlayer(c.ai);
                    if (!ComputerUtil.playStack(cast, c.ai, c.game)) {
                        throw new AssertionError("Blitz Hellion could not be cast in the regression setup");
                    }
                    c.resolveAll();
                    final Card hellion = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Blitz Hellion".equals(k.getName())).findFirst().orElse(null);
                    if (hellion == null) { return "Blitz Hellion did not enter the battlefield" + c.trace; }
                    return hellion.isTapped()
                            ? "the AI tapped Blitz Hellion, which has haste and only this turn, to deny a 1/1 lifelink Vampire" + c.trace : null;
                }));

        // ---------------- #13106, #13091, #13103, #13090 (Soul Spike, Solitude, Reprieve, Phelia)
        l.add(noPlay("13106-soul-spike", "Soul Spike is not cast on a Noble Hierarch with Fatal Push and Sovereign's Bite (both black) in hand: exiling them is the cost", Fid.EXACT, M1, false, "Soul Spike",
                c -> { c.bf("Swamp", c.ai); c.hand("Soul Spike", c.ai); c.hand("Fatal Push", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(play("13106-fatal-push", "Fatal Push kills the Noble Hierarch with one Swamp open instead of Soul Spike", Fid.EXACT, M1, false, "Fatal Push",
                c -> { c.bf("Swamp", c.ai); c.hand("Soul Spike", c.ai); c.hand("Fatal Push", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(new Scenario("13091-solitude", "no second Solitude while the triggers of the first one are on the stack", Fid.APPROX, M1, false,
                c -> {
                    c.bf("Forest", 2, c.opp); c.bf("Noble Hierarch", c.opp); c.bf("Eladamri, Korvecdal", c.opp);
                    c.hand("Solitude", 2, c.ai); c.hand("Swords to Plowshares", c.ai); c.hand("Path to Exile", c.ai); // evoke needs no mana
                },
                c -> {
                    final SpellAbility first = c.playOf("Solitude");
                    if (first == null) { throw new SkipException("setup: the AI did not cast the first Solitude at all" + c.why("Solitude")); }
                    c.ctl().playChosenSpellAbility(first);
                    c.game.getStack().resolveStack(); // the creature spell resolves, its triggers wait
                    c.game.getAction().checkStateEffects(true);
                    c.game.getTriggerHandler().runWaitingTriggers();
                    c.game.getStack().addAllTriggeredAbilitiesToStack();
                    if (c.game.getStack().isEmpty()) { throw new SkipException("setup: the triggers of the first Solitude never reached the stack"); }
                    return c.plays("Solitude") ? "AI cast a second Solitude with the triggers of the first one still on the stack" : null;
                }));
        l.add(noPlay("13103-reprieve", "Reprieve is not cast on a Noble Hierarch that the player can cast again with five open Forests", Fid.EXACT, M1, false, "Reprieve",
                c -> { c.bf("Forest", 5, c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Noble Hierarch"); }));
        l.add(new Scenario("13090-phelia-barricade", "Phelia's attack trigger exiles Crystal Barricade, the creature that would block it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Phelia, Exuberant Shepherd", c.ai); c.bf("Crystal Barricade", c.opp); },
                c -> pheliaAimsAt(c, "Crystal Barricade")));
        l.add(new Scenario("13090-phelia-hill-giant-trigger", "Phelia's attack trigger exiles the Hill Giant that would block it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Phelia, Exuberant Shepherd", c.ai); c.bf("Hill Giant", c.opp); },
                c -> pheliaAimsAt(c, "Hill Giant")));
        l.add(new Scenario("13090-phelia-hill-giant-attack", "Phelia attacks into a Hill Giant, because her trigger exiles the blocker", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Phelia, Exuberant Shepherd", c.ai); c.bf("Hill Giant", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().startsWith("Phelia")) ? null : "AI did not attack with Phelia, whose trigger removes the Hill Giant"));
        l.add(play("13106-soul-spike-tapped", "Soul Spike exiles Fatal Push and Sovereign's Bite when the only Swamp is tapped: neither can be cast now", Fid.APPROX, M1, false, "Soul Spike",
                c -> { c.bf("Swamp", c.ai).tap(true, null, null); c.hand("Soul Spike", c.ai); c.hand("Fatal Push", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(play("13103-reprieve-colors", "Reprieve is cast on a Hill Giant: the opponent only has Forests and cannot cast it again", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Forest", 5, c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Hill Giant"); }));

        // ---------------- #13111 review: what the AI can legally do now, not what an ability could do in general
        // 1. Fatal Push with no creature of mana value 2 or less cannot be cast usefully, so it is a fair price for Soul Spike
        l.add(play("13111-soul-spike-push-without-target", "Soul Spike may exile Fatal Push when the only creature has mana value 6 (Push has nothing to kill)", Fid.APPROX, M1, false, "Soul Spike",
                c -> { c.bf("Swamp", c.ai); c.hand("Soul Spike", c.ai); c.hand("Fatal Push", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Craw Wurm", c.opp); }));
        l.add(noPlay("13111-soul-spike-push-has-target", "control: Soul Spike does not exile Fatal Push while a mana value 2 creature is there to kill", Fid.EXACT, M1, false, "Soul Spike",
                c -> { c.bf("Swamp", c.ai); c.hand("Soul Spike", c.ai); c.hand("Fatal Push", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Noble Hierarch", c.opp); }));
        // 2. Culling the Weak: the sacrifice is part of casting it, with the only creature gone it cannot be cast again
        l.add(play("13111-reprieve-culling-sacrificed", "Reprieve on Culling the Weak whose caster sacrificed his only creature: it cannot be recast, one Swamp or not", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Swamp", c.opp); c.bf("Swamp", c.opp).tap(true, null, null); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Culling the Weak"); }));
        l.add(noPlay("13111-reprieve-culling-creature-left", "control: with a creature to sacrifice and a Swamp open Culling the Weak is cast again, no Reprieve", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Swamp", c.opp); c.bf("Swamp", c.opp); c.bf("Grizzly Bears", c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Culling the Weak"); }));
        // 3. Phelia cannot take Guardian of the Guildpact (protection from monocolored) out of the way, so it still blocks and kills her
        l.add(new Scenario("13111-phelia-protection-blocker", "Phelia does not attack into a creature with protection from monocolored: her trigger cannot target it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Phelia, Exuberant Shepherd", c.ai); c.bf("Guardian of the Guildpact", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().startsWith("Phelia")) ? "AI attacked with Phelia into a blocker her trigger cannot exile" : null));
        // alternative costs count as a way to cast: both for the card that would be exiled and for the card that is bounced
        l.add(noPlay("13111-soul-spike-snuff-out-life", "Soul Spike does not exile Snuff Out, castable for 4 life with a Swamp although the Swamp is tapped", Fid.APPROX, M1, false, "Soul Spike",
                c -> { c.bf("Swamp", c.ai).tap(true, null, null); c.hand("Soul Spike", c.ai); c.hand("Snuff Out", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(play("13111-soul-spike-snuff-out-no-swamp", "control: without a Swamp Snuff Out cannot be cast for life, so it may be exiled", Fid.APPROX, M1, false, "Soul Spike",
                c -> { c.bf("Plains", c.ai).tap(true, null, null); c.hand("Soul Spike", c.ai); c.hand("Snuff Out", c.ai); c.hand("Sovereign's Bite", c.ai); c.bf("Noble Hierarch", c.opp); }));
        l.add(noPlay("13111-reprieve-force-of-will-pitch", "Reprieve is not cast on Force of Will: with another blue card and the life it can be cast again without mana", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.hand("Counterspell", c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); forceOfWillOnStack(c); }));
        l.add(play("13111-reprieve-force-of-will-no-blue", "control: without another blue card or mana Force of Will cannot be cast again", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); forceOfWillOnStack(c); }));
        // effects that prohibit casting the returned card count too, whatever mana is open
        // Shock stays castable in every other way (three untapped Mountains, a legal target): the control differs by Abeyance only
        l.add(play("13111-reprieve-abeyance", "Reprieve is cast on Shock after Abeyance: its caster cannot cast instants again this turn", Fid.APPROX, M1, false, "Reprieve",
                c -> {
                    shockOnStack(c);
                    c.castOnStack(c.ai, "Abeyance", c.opp);
                    c.game.getStack().resolveStack();
                    if (c.game.getStack().size() != 1 || !"Shock".equals(c.game.getStack().peekAbility().getHostCard().getName())
                            || c.ai.getCardsIn(ZoneType.Command).stream().noneMatch(k -> k.getName().startsWith("Abeyance"))) {
                        throw new AssertionError("setup: Abeyance did not resolve above Shock");
                    }
                }));
        l.add(noPlay("13111-reprieve-abeyance-control", "control: without Abeyance Shock can be cast again, no Reprieve", Fid.APPROX, M1, false, "Reprieve",
                c -> shockOnStack(c)));
        // the card goes back to its owner, whoever cast it
        l.add(play("13111-reprieve-owner-not-caster", "Reprieve is cast on the AI's own Noble Hierarch that the opponent cast: it returns to the AI, so the opponent's mana does not matter", Fid.APPROX, M1, false, "Reprieve",
                c -> {
                    c.bf("Forest", 5, c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai);
                    final Card card = c.hand("Noble Hierarch", c.ai);
                    final SpellAbility sa = card.getFirstSpellAbility();
                    sa.setActivatingPlayer(c.opp);
                    sa.setHostCard(c.game.getAction().moveToStack(card, sa));
                    c.game.getStack().add(sa);
                    if (c.game.getStack().size() != 1 || !c.ai.equals(sa.getHostCard().getOwner()) || !c.opp.equals(sa.getActivatingPlayer())) {
                        throw new AssertionError("setup: the AI's card is not on the stack as the opponent's spell");
                    }
                }));
        l.add(noPlay("13111-reprieve-omniscience", "Reprieve is not cast on a Noble Hierarch whose owner has Omniscience: it is free to cast again from hand", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Omniscience", c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Noble Hierarch"); }));
        l.add(play("13111-reprieve-no-omniscience", "control: without Omniscience or mana the Noble Hierarch cannot be cast again", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Noble Hierarch"); }));
        l.add(play("13111-reprieve-rule-of-law", "Reprieve is cast under Rule of Law: the Noble Hierarch was the one spell of the turn", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Rule of Law", c.ai); c.bf("Forest", 5, c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Noble Hierarch"); }));
        l.add(noPlay("13111-reprieve-sorcery-speed-only", "control: Teferi's sorcery speed limit does not stop a creature from being cast again in its caster's main phase", Fid.APPROX, M1, false, "Reprieve",
                c -> { c.bf("Teferi, Mage of Zhalfir", c.ai); c.bf("Forest", 5, c.opp); c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai); c.castOnStack(c.opp, "Noble Hierarch"); }));
        // the combat estimate follows the real targeting: Phelia would rather blink her own Elvish Visionary than the blocker
        l.add(new Scenario("13111-phelia-own-etb-first", "Phelia does not attack into a Hill Giant when her trigger would blink her own Elvish Visionary instead", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Phelia, Exuberant Shepherd", c.ai); c.bf("Elvish Visionary", c.ai); c.bf("Hill Giant", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().startsWith("Phelia")) ? "AI attacked with Phelia, counting on an exile that goes to Elvish Visionary" : null));
        // #13104: with only two-drops in hand the tapped shockland and Dryad Arbor are equal on mana; the sick Arbor goes first
        l.add(play("13104-dryad-arbor-first", "Ledgewalker, Daybreak Coronet, Dryad Arbor, Horizon Canopy and Temple Garden in hand on turn one", Fid.APPROX,
                M1, true, "Dryad Arbor", c -> {
                    c.hand("Silhana Ledgewalker", c.ai); c.hand("Daybreak Coronet", c.ai); c.hand("Dryad Arbor", c.ai);
                    c.hand("Horizon Canopy", c.ai); c.hand("Temple Garden", c.ai);
                }));
        // #13125: Domain wants basic land types, a fetch or a land drop that adds none is a wasted one - but not at the cost of the colour a spell in hand is waiting for
        l.add(new Scenario("13125-domain-fetch", "Arid Mesa fetches Indatha Triome (a new basic type) with Leyline Binding in hand, not Temple Garden (nothing new)", Fid.EXACT, M1, true,
                c -> { c.bf("Lush Portico", c.ai); c.bf("Arid Mesa", c.ai); c.hand("Leyline Binding", c.ai); c.lib("Temple Garden", c.ai); c.lib("Indatha Triome", c.ai); c.lib("Plains", c.ai); },
                c -> domainFetchGot(c, "Arid Mesa", "Indatha Triome")));
        l.add(new Scenario("13125-domain-fetch-most-types", "with only Plains in play and Leyline Binding in hand, Arid Mesa fetches the land with the most new basic types (Indatha Triome over Mountain)", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.bf("Arid Mesa", c.ai); c.hand("Leyline Binding", c.ai); c.lib("Mountain", c.ai); c.lib("Indatha Triome", c.ai); },
                c -> domainFetchGot(c, "Arid Mesa", "Indatha Triome")));
        // the Triome is the better land by itself (three colours), so only the Domain rule can send the AI to the Mountain: this one fails without the fix
        l.add(new Scenario("13125-domain-fetch-owned-types", "all of Triome's types are already in play (Plains, Swamp, Forest): Arid Mesa fetches the Mountain, a new type, not the Triome", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", c.ai); c.bf("Swamp", c.ai); c.bf("Forest", c.ai); c.bf("Arid Mesa", c.ai); c.hand("Leyline Binding", c.ai); c.lib("Indatha Triome", c.ai); c.lib("Mountain", c.ai); },
                c -> domainFetchGot(c, "Arid Mesa", "Mountain")));
        l.add(new Scenario("13125-domain-fetch-colour-first", "Arid Mesa fetches the Mountain Ragavan needs, not the Triome that only adds more basic types", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.bf("Arid Mesa", c.ai); c.hand("Leyline Binding", c.ai); c.hand("Ragavan, Nimble Pilferer", c.ai); c.lib("Indatha Triome", c.ai); c.lib("Mountain", c.ai); },
                c -> domainFetchGot(c, "Arid Mesa", "Mountain")));
        // (the red comes from a land in play: a land in hand would be the land drop, which comes before cracking the fetch land)
        l.add(new Scenario("13125-domain-fetch-colour-in-play", "control: the red for Ragavan is already in play (Arena of Glory, no basic type), so Arid Mesa goes for the Triome again", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.bf("Arena of Glory", c.ai); c.bf("Arid Mesa", c.ai); c.hand("Leyline Binding", c.ai); c.hand("Ragavan, Nimble Pilferer", c.ai); c.lib("Mountain", c.ai); c.lib("Indatha Triome", c.ai); },
                c -> domainFetchGot(c, "Arid Mesa", "Indatha Triome")));
        // without Domain nothing here applies: the best land of the list is fetched as before, whatever the hand needs
        l.add(new Scenario("13125-no-domain-fetch", "control: without a Domain card the usual choice is untouched, Arid Mesa fetches the best land (the Triome) even with Ragavan in hand", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.bf("Arid Mesa", c.ai); c.hand("Ragavan, Nimble Pilferer", c.ai); c.lib("Mountain", c.ai); c.lib("Indatha Triome", c.ai); },
                c -> domainFetchGot(c, "Arid Mesa", "Indatha Triome")));
        l.add(new Scenario("13125-domain-land-drop", "land drop with Leyline Binding in hand: the Triome (two new basic types) before a Forest (none)", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.hand("Leyline Binding", c.ai); c.hand("Forest", c.ai); c.hand("Indatha Triome", c.ai); },
                c -> {
                    final List<Card> drops = c.landPlays();
                    return drops.isEmpty() || drops.get(0).getName().equals("Indatha Triome") ? (drops.isEmpty() ? "no land drop" : null) : "played " + drops.get(0).getName() + " first";
                }));
        l.add(new Scenario("13125-domain-land-drop-colour", "land drop: the Mountain Ragavan needs, not the tapped Triome that adds more basic types", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 2, c.ai); c.hand("Leyline Binding", c.ai); c.hand("Ragavan, Nimble Pilferer", c.ai); c.hand("Indatha Triome", c.ai); c.hand("Mountain", c.ai); },
                c -> {
                    final List<Card> drops = c.landPlays();
                    return drops.isEmpty() ? "no land drop" : drops.get(0).getName().equals("Mountain") ? null : "played " + drops.get(0).getName() + " first";
                }));
        // Morningtide's Light: "exile any number of creatures" is removal for good against tokens
        l.add(new Scenario("morningtide-tokens", "Morningtide's Light exiles the opponent's whole board of 10 Elementals and 6 Tentacles", Fid.EXACT, M1, true,
                c -> { c.bf("Plains", 4, c.ai); c.hand("Morningtide's Light", c.ai); bigTokenBoard(c); },
                c -> morningtideExiles(c, 16)));
        l.add(new Scenario("morningtide-tokens-own-etb", "Morningtide's Light goes for the opposing tokens, not for blinking the AI's own Elvish Visionary", Fid.EXACT, "MAIN2", true,
                c -> { c.bf("Plains", 4, c.ai); c.bf("Elvish Visionary", c.ai); c.hand("Morningtide's Light", c.ai); bigTokenBoard(c); },
                c -> morningtideExiles(c, 16)));
        l.add(new Scenario("morningtide-tokens-forced", "a Morningtide's Light that must be cast does not choose zero targets", Fid.APPROX, M1, true,
                c -> bigTokenBoard(c),
                c -> {
                    final SpellAbility sa = c.hand("Morningtide's Light", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    c.gates++;
                    SpellApiToAi.Converter.get(sa).doTrigger(c.ai, sa, true);
                    return sa.getTargets().size() == 16 ? null : "targets: " + sa.getTargets();
                }));
        l.add(noPlay("morningtide-small-tokens", "control: two 1/1 tokens are not worth Morningtide's Light", Fid.APPROX, M1, true, "Morningtide's Light",
                c -> { c.bf("Plains", 4, c.ai); c.hand("Morningtide's Light", c.ai); addTokens("w_1_1_soldier", 2, c.opp); }));
        // Mardu Siegebreaker: the exiled creature is copied by each attack
        l.add(new Scenario("siegebreaker-etb", "Mardu Siegebreaker exiles Elvish Visionary: every copy draws a card", Fid.EXACT, M1, true,
                c -> { c.bf("Elvish Visionary", c.ai); c.bf("Serra Angel", c.ai); c.bf("Runeclaw Bear", c.ai); },
                c -> siegebreakerExiles(c, "Elvish Visionary")));
        l.add(new Scenario("siegebreaker-plain", "without an enter trigger Mardu Siegebreaker exiles the best creature that only fights", Fid.EXACT, M1, true,
                c -> { c.bf("Runeclaw Bear", c.ai); c.bf("Craw Wurm", c.ai); c.bf("Llanowar Elves", c.ai); },
                c -> siegebreakerExiles(c, "Craw Wurm")));
        l.add(new Scenario("siegebreaker-nothing-suitable", "control: a mana creature, a creature with counters and a token stay where they are", Fid.APPROX, M1, true,
                c -> {
                    c.bf("Llanowar Elves", c.ai);
                    c.counters(c.bf("Runeclaw Bear", c.ai), CounterEnumType.P1P1, 3);
                    addToken("w_1_1_soldier", c.ai);
                },
                c -> siegebreakerExiles(c, null)));
        l.add(new Scenario("siegebreaker-keyword-counter", "control: a creature with a flying counter is not exiled (the counter is lost, the copies do not have it)", Fid.APPROX, M1, true,
                c -> { c.bf("Craw Wurm", c.ai).setCounters(CounterType.getType("Flying"), 1); c.bf("Runeclaw Bear", c.ai); },
                c -> siegebreakerExiles(c, "Runeclaw Bear")));
        l.add(new Scenario("siegebreaker-dies-trigger", "Mardu Siegebreaker exiles Blisterpod: every copy makes a Scion when it is sacrificed", Fid.APPROX, M1, true,
                c -> { c.bf("Blisterpod", c.ai); c.bf("Craw Wurm", c.ai); c.bf("Runeclaw Bear", c.ai); },
                c -> siegebreakerExiles(c, "Blisterpod")));
        l.add(new Scenario("siegebreaker-harmful-dies-trigger", "control: Caustic Hound and Soulcage Fiend (each player loses life when they die) are not exiled: every copy would hurt the AI", Fid.APPROX, M1, true,
                c -> { c.bf("Caustic Hound", c.ai); c.bf("Soulcage Fiend", c.ai); c.bf("Craw Wurm", c.ai); },
                c -> siegebreakerExiles(c, "Craw Wurm")));
        // Nut Collector attacked into a blocker that trades with it
        l.add(new Scenario("nut-collector-stays-home", "Nut Collector does not attack into a 1/1 token that can block and kill it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> { c.bf("Nut Collector", c.ai); addTokens("g_1_1_squirrel", 2, c.ai).forEach(k -> k.setSickness(false)); addToken("w_1_1_soldier", c.opp); },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Nut Collector")) ? "Nut Collector attacked into the blocker" : null));
        l.add(new Scenario("nut-collector-lethal", "control: Nut Collector joins an attack that is lethal through the one blocker", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.bf("Nut Collector", c.ai); addTokens("g_1_1_squirrel", 2, c.ai).forEach(k -> k.setSickness(false)); addToken("w_1_1_soldier", c.opp);
                    c.opp.setLife(2, null);
                },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Nut Collector")) ? null : "Nut Collector stayed home from a lethal attack"));
        l.add(new Scenario("nut-collector-walker", "Nut Collector joins an attack that kills the opposing planeswalker through the one blocker", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.bf("Nut Collector", c.ai); addTokens("g_1_1_squirrel", 2, c.ai).forEach(k -> k.setSickness(false)); addToken("w_1_1_soldier", c.opp);
                    c.counters(c.bf("Jace Beleren", c.opp), CounterEnumType.LOYALTY, 1);
                },
                c -> c.attackers().stream().anyMatch(a -> a.getName().equals("Nut Collector")) ? null : "Nut Collector stayed home from an attack that kills the planeswalker"));
        // Phyrexian Dreadnought: total power 12 or greater of the other creatures, exactly
        l.add(new Scenario("dreadnought-exact-12", "Phyrexian Dreadnought stays when the other creatures have exactly 12 power (two Craw Wurms)", Fid.APPROX, M1, true,
                c -> { c.bf("Craw Wurm", 2, c.ai); },
                c -> dreadnoughtStays(c)));
        l.add(new Scenario("dreadnought-exact-12-many", "Phyrexian Dreadnought stays when twelve 1/1s are all the power there is", Fid.APPROX, M1, true,
                c -> addTokens("w_1_1_soldier", 12, c.ai),
                c -> dreadnoughtStays(c)));
        l.add(new Scenario("dreadnought-insufficient-power", "Phyrexian Dreadnought sacrifices itself when the other creatures have only 11 total power", Fid.APPROX, M1, true,
                c -> addTokens("w_1_1_soldier", 11, c.ai),
                c -> dreadnoughtDiesWithoutSacrificingOthers(c)));
        l.add(new Scenario("dreadnought-no-overshoot", "Phyrexian Dreadnought is paid with the cheap creatures, the 6/4 and the bears stay out of it when 12 power is there without them", Fid.APPROX, M1, true,
                c -> { c.bf("Craw Wurm", c.ai); addTokens("w_1_1_soldier", 12, c.ai); },
                c -> {
                    final String failure = dreadnoughtStays(c);
                    if (failure != null) {
                        return failure;
                    }
                    return c.ai.getCardsIn(ZoneType.Battlefield).anyMatch(k -> k.getName().equals("Craw Wurm"))
                            ? null : "the Craw Wurm was sacrificed too";
                }));
        // Dreadnought: the cast decision (the script's NeedsToPlayVar needs 12 power from the other creatures). In Main 2: the AI
        // holds an ordinary creature until then (PermanentAi.checkPhaseRestrictions), which would make the 11 power case pass for
        // the wrong reason and the 12 power case fail before the card's own check is reached
        l.add(new Scenario("dreadnought-cast-with-12", "Phyrexian Dreadnought is cast when the other creatures have 12 power to pay it", Fid.APPROX, "MAIN2", true,
                c -> { c.bf("Mountain", c.ai); c.hand("Phyrexian Dreadnought", c.ai); c.bf("Craw Wurm", 2, c.ai); },
                c -> c.plays("Phyrexian Dreadnought") ? null : "AI did not cast the Dreadnought with 12 power available" + c.why("Phyrexian Dreadnought")));
        l.add(new Scenario("dreadnought-no-cast-with-11", "Phyrexian Dreadnought is not cast when the other creatures only have 11 power", Fid.APPROX, "MAIN2", true,
                c -> { c.bf("Mountain", c.ai); c.hand("Phyrexian Dreadnought", c.ai); addTokens("w_1_1_soldier", 11, c.ai); },
                c -> c.plays("Phyrexian Dreadnought") ? "AI cast a Dreadnought that dies to its own trigger: " + c.plays() : null));
        // Mardu Siegebreaker: a harmful enter trigger (Leveler exiles the library, each copy again) is not worth a copy
        l.add(new Scenario("siegebreaker-harmful-etb", "Mardu Siegebreaker exiles nothing when the only creature with an enter trigger is Leveler", Fid.APPROX, M1, true,
                c -> c.bf("Leveler", c.ai),
                c -> siegebreakerExiles(c, null)));
        l.add(new Scenario("siegebreaker-etb-over-harmful-etb", "Mardu Siegebreaker exiles Elvish Visionary (draws for each copy) and not Leveler", Fid.APPROX, M1, true,
                c -> { c.bf("Leveler", c.ai); c.bf("Elvish Visionary", c.ai); },
                c -> siegebreakerExiles(c, "Elvish Visionary")));
        l.add(new Scenario("siegebreaker-loses-game-etb", "Mardu Siegebreaker exiles nothing when the only creature with an enter trigger is Phage the Untouchable (a copy that was not cast makes its controller lose the game)", Fid.APPROX, M1, true,
                c -> c.bf("Phage the Untouchable", c.ai),
                c -> siegebreakerExiles(c, null)));
        l.add(new Scenario("siegebreaker-skip-turns-etb", "Mardu Siegebreaker exiles nothing when the only creature with an enter trigger is Eater of Days (each copy makes its controller skip two turns)", Fid.APPROX, M1, true,
                c -> c.bf("Eater of Days", c.ai),
                c -> siegebreakerExiles(c, null)));
        // a double striking blocker that a first striking attacker kills in the first strike step does not get its second hit
        l.add(new Scenario("gang-block-double-strike-blocker", "A 6/4 double striker kills the Fencing Ace in the first strike step: the gang block deals the Knight's damage and one hit of the Ace", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    final Card wurm = c.bf("Craw Wurm", c.ai);
                    wurm.addChangedCardKeywords(Arrays.asList("Double Strike"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                    c.bf("Knight of Meadowgrain", c.opp); c.bf("Fencing Ace", c.opp);
                },
                c -> {
                    final Card wurm = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Craw Wurm")).findFirst().get();
                    final Card knight = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Knight of Meadowgrain")).findFirst().get();
                    final Card ace = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Fencing Ace")).findFirst().get();
                    final int expected = ComputerUtilCombat.dealsDamageAsBlocker(wurm, knight) + ComputerUtilCombat.dealsDamageAsBlocker(wurm, ace) / 2;
                    final int actual = AiAttackController.gangDamage(wurm, Arrays.asList(knight, ace));
                    return actual == expected ? null : "the gang block deals " + actual + " to the attacker, expected " + expected
                            + " (the Ace is dead before its second hit)";
                }));
        // a double striking trampler: (6 - 1) in the first strike step and 6 more once the Lions are dead, 11 in all
        for (final int defense : new int[] { 11, 13 }) {
            final boolean lethal = defense == 11;
            l.add(new Scenario("double-strike-trample-battle-" + defense, "A 6/4 double strike trampler blocked by a 2/1 deals 11 to a battle: "
                    + (lethal ? "lethal on 11 defense" : "not lethal on 13 defense"), Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                    c -> {
                        final Card wurm = c.bf("Craw Wurm", c.ai);
                        wurm.addChangedCardKeywords(Arrays.asList("Double Strike", "Trample"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                        final Card battle = c.bf("Invasion of Alara", c.ai);
                        battle.setProtectingPlayer(c.opp);
                        c.counters(battle, CounterEnumType.DEFENSE, defense);
                        c.bf("Savannah Lions", c.opp);
                    },
                    c -> {
                        final Card battle = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.isBattle()).findFirst().get();
                        final Card wurm = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Craw Wurm")).findFirst().get();
                        final AiAttackController attack = new AiAttackController(c.ai);
                        attack.refreshCombatants(battle);
                        return attack.isAttackLethal(wurm, new Combat(c.ai), battle) == lethal ? null
                                : "the double strike trampler was called " + (lethal ? "not lethal on 11" : "lethal on 13") + " defense";
                    }));
        }
        // a double strike trampler that dies in the first strike step does not get its regular damage step
        for (final boolean firstStrikeDeathtouch : new boolean[] { true, false }) {
            l.add(new Scenario("double-strike-trample-vs-" + (firstStrikeDeathtouch ? "first-strike-deathtouch" : "plain") + "-blocker",
                    firstStrikeDeathtouch ? "A 6/4 double strike trampler blocked by a first strike deathtouch 2/1 dies in the first strike step: only 5 trample through"
                            : "Control: the same trampler blocked by a plain 2/1 deals 6 - 1 and then 6 more, 11 in all",
                    Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                    c -> {
                        final Card wurm = c.bf("Craw Wurm", c.ai);
                        wurm.addChangedCardKeywords(Arrays.asList("Double Strike", "Trample"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                        final Card lions = c.bf("Savannah Lions", c.opp);
                        if (firstStrikeDeathtouch) {
                            lions.addChangedCardKeywords(Arrays.asList("First Strike", "Deathtouch"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                        }
                    },
                    c -> {
                        final Card wurm = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Craw Wurm")).findFirst().get();
                        final Card lions = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Savannah Lions")).findFirst().get();
                        final Combat combat = new Combat(c.ai);
                        combat.addAttacker(wurm, c.opp);
                        combat.addBlocker(wurm, lions);
                        final int expected = firstStrikeDeathtouch ? 5 : 11;
                        final int actual = AiAttackController.blockedTramplerDamage(wurm, Arrays.asList(lions), combat);
                        return actual == expected ? null : "the blocked trampler deals " + actual + " to the permanent, expected " + expected;
                    }));
        }
        // a deathtouch trampler needs to assign 1 damage to a blocker, not its toughness
        for (final boolean deathtouch : new boolean[] { true, false }) {
            l.add(new Scenario("double-strike-trample-" + (deathtouch ? "deathtouch" : "plain") + "-vs-bear",
                    deathtouch ? "A 6/4 double strike deathtouch trampler blocked by a 2/2 assigns 1 to it: 5 + 6 = 11 through"
                            : "Control: without deathtouch the same trampler assigns 2 to the 2/2: 4 + 6 = 10 through",
                    Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                    c -> {
                        final Card wurm = c.bf("Craw Wurm", c.ai);
                        wurm.addChangedCardKeywords(deathtouch ? Arrays.asList("Double Strike", "Trample", "Deathtouch")
                                : Arrays.asList("Double Strike", "Trample"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                        c.bf("Runeclaw Bear", c.opp);
                    },
                    c -> {
                        final Card wurm = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Craw Wurm")).findFirst().get();
                        final Card bear = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Runeclaw Bear")).findFirst().get();
                        final Combat combat = new Combat(c.ai);
                        combat.addAttacker(wurm, c.opp);
                        combat.addBlocker(wurm, bear);
                        final int expected = deathtouch ? 11 : 10;
                        final int actual = AiAttackController.blockedTramplerDamage(wurm, Arrays.asList(bear), combat);
                        return actual == expected ? null : "the blocked trampler deals " + actual + " to the permanent, expected " + expected;
                    }));
        }
        // a double strike trampler that regenerates (a shield) from first strike damage is out of combat: no regular damage
        l.add(new Scenario("double-strike-trample-regenerates", "A 6/4 double strike trampler with a regeneration shield, blocked by a 6/4 first striker, deals 6 - 4 = 2: it is removed from combat after the first step", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    final Card wurm = c.bf("Craw Wurm", c.ai);
                    wurm.addChangedCardKeywords(Arrays.asList("Double Strike", "Trample"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                    wurm.incShieldCount();
                    final Card blocker = c.bf("Craw Wurm", c.opp);
                    blocker.addChangedCardKeywords(Arrays.asList("First Strike"), new ArrayList<String>(), false, c.game.getNextTimestamp(), null);
                },
                c -> {
                    final Card wurm = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Craw Wurm")).findFirst().get();
                    final Card blocker = c.opp.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Craw Wurm")).findFirst().get();
                    final Combat combat = new Combat(c.ai);
                    combat.addAttacker(wurm, c.opp);
                    combat.addBlocker(wurm, blocker);
                    final int actual = AiAttackController.blockedTramplerDamage(wurm, Arrays.asList(blocker), combat);
                    return actual == 2 ? null : "the blocked trampler deals " + actual + " to the permanent, expected 2";
                }));
        // a battle is blocked by the player who protects it, not by its controller
        l.add(new Scenario("battle-lethal-uses-protector-blockers", "The lethal check against a battle counts the blockers of the player who protects it", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.bf("Nut Collector", c.ai); c.bf("Craw Wurm", c.ai);
                    final Card battle = c.bf("Invasion of Alara", c.ai);
                    battle.setProtectingPlayer(c.opp);
                    c.counters(battle, CounterEnumType.DEFENSE, 7);
                    c.bf("Runeclaw Bear", c.opp);
                },
                c -> {
                    final Card battle = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.isBattle()).findFirst().get();
                    final Card nut = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Nut Collector")).findFirst().get();
                    final AiAttackController attack = new AiAttackController(c.ai);
                    attack.refreshCombatants(battle);
                    // 1 + 6 = 7 damage is lethal only if the protector's Bear is left out: it blocks and safely kills Nut Collector, 6 get through
                    if (attack.isAttackLethal(nut, new Combat(c.ai), battle)) {
                        return "the attack on the battle was called lethal through the protector's Runeclaw Bear";
                    }
                    return null;
                }));
        l.add(new Scenario("battle-lethal-unblocked", "Control: the same attack on the battle is lethal when its protector has no blockers", Fid.APPROX, "COMBAT_DECLARE_ATTACKERS", true,
                c -> {
                    c.bf("Nut Collector", c.ai); c.bf("Craw Wurm", c.ai);
                    final Card battle = c.bf("Invasion of Alara", c.ai);
                    battle.setProtectingPlayer(c.opp);
                    c.counters(battle, CounterEnumType.DEFENSE, 7);
                },
                c -> {
                    final Card battle = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.isBattle()).findFirst().get();
                    final Card nut = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> k.getName().equals("Nut Collector")).findFirst().get();
                    final AiAttackController attack = new AiAttackController(c.ai);
                    attack.refreshCombatants(battle);
                    return attack.isAttackLethal(nut, new Combat(c.ai), battle) ? null : "1 + 6 unblocked damage should be lethal on 7 defense";
                }));
        // Deadly Dispute: a Food token is a cheaper sacrifice than Skullclamp (did not reproduce, kept as a guard)
        l.add(new Scenario("deadly-dispute-food", "Deadly Dispute sacrifices the Food token, not Skullclamp", Fid.APPROX, M1, true,
                c -> { c.bf("Swamp", 2, c.ai); c.bf("Skullclamp", c.ai); addToken("c_a_food_sac", c.ai); },
                c -> {
                    final SpellAbility sa = c.hand("Deadly Dispute", c.ai).getFirstSpellAbility();
                    sa.setActivatingPlayer(c.ai);
                    c.decisions++;
                    if (!ComputerUtil.playStack(sa, c.ai, c.game)) {
                        return "Deadly Dispute could not be cast";
                    }
                    return c.ai.getCardsIn(ZoneType.Battlefield).anyMatch(k -> k.getName().equals("Skullclamp"))
                            ? null : "Skullclamp was sacrificed: " + c.ai.getCardsIn(ZoneType.Battlefield);
                }));
        // ---------------- AI-dumb reports: combat timing, legendary copies, and multikicker payment
        l.add(noPlay("ai-dumb-arachnogenesis-empty-end-step",
                "Arachnogenesis is not cast in the opponent's end step when no creatures attacked", Fid.EXACT,
                "END_OF_TURN", false, "Arachnogenesis",
                c -> { c.bf("Forest", 3, c.ai); c.hand("Arachnogenesis", c.ai); }));
        l.add(noPlay("ai-dumb-arachnogenesis-stale-combat",
                "Arachnogenesis is not cast from an ended combat snapshot", Fid.EXACT,
                "END_OF_TURN", false, "Arachnogenesis",
                c -> {
                    c.bf("Forest", 3, c.ai); c.hand("Arachnogenesis", c.ai);
                    final Card staleAttacker = c.bf("Grizzly Bears", c.opp);
                    final Combat staleCombat = new Combat(c.opp);
                    staleCombat.addAttacker(staleAttacker, c.ai);
                    c.game.getPhaseHandler().setCombat(staleCombat);
                }));
        l.add(play("ai-dumb-arachnogenesis-active-opponent-combat",
                "Arachnogenesis is cast during the opponent's combat when a creature attacks", Fid.EXACT,
                "COMBAT_DECLARE_ATTACKERS", false, "Arachnogenesis",
                c -> {
                    c.bf("Forest", 3, c.ai); c.hand("Arachnogenesis", c.ai);
                    final Card attacker = c.bf("Grizzly Bears", c.opp);
                    attacker.setTapped(true); // normal attacking creature, rather than an untapped combat placeholder
                    final Combat combat = new Combat(c.opp);
                    combat.addAttacker(attacker, c.ai);
                    c.game.getPhaseHandler().setCombat(combat);
                }));
        l.add(new Scenario("ai-dumb-springheart-legendary",
                "Springheart Nantuko declines to pay for a copy of its own legendary enchanted creature", Fid.EXACT, M1, true,
                c -> {
                    c.richMana();
                    final Card ghalta = c.bf("Ghalta, Primal Hunger", c.ai);
                    final Card springheart = c.bf("Springheart Nantuko", c.ai);
                    springheart.animateBestow();
                    springheart.attachToEntity(ghalta, null, true);
                    c.game.getAction().checkStateEffects(true);
                    final Card land = c.hand("Forest", c.ai);
                    c.game.getAction().moveToPlay(land, c.ai, null, AbilityKey.newMap());
                    c.game.getTriggerHandler().runWaitingTriggers();
                },
                c -> {
                    c.resolveAll();
                    final long insects = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Insect Token".equals(k.getName())).count();
                    final long ghaltas = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Ghalta, Primal Hunger".equals(k.getName())).count();
                    return insects == 1 && ghaltas == 1 ? null
                            : "expected the Insect fallback and one Ghalta; found " + insects + " Insect token(s), "
                                    + ghaltas + " Ghalta permanent(s)" + c.trace;
                }));
        l.add(new Scenario("ai-dumb-springheart-nonlegendary",
                "Springheart Nantuko still pays to copy a nonlegendary enchanted creature", Fid.EXACT, M1, true,
                c -> {
                    c.richMana();
                    final Card bear = c.bf("Grizzly Bears", c.ai);
                    final Card springheart = c.bf("Springheart Nantuko", c.ai);
                    springheart.animateBestow();
                    springheart.attachToEntity(bear, null, true);
                    c.game.getAction().checkStateEffects(true);
                    final Card land = c.hand("Forest", c.ai);
                    c.game.getAction().moveToPlay(land, c.ai, null, AbilityKey.newMap());
                    c.game.getTriggerHandler().runWaitingTriggers();
                },
                c -> {
                    c.resolveAll();
                    final long bears = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Grizzly Bears".equals(k.getName())).count();
                    final long insects = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Insect Token".equals(k.getName())).count();
                    return bears == 2 && insects == 0 ? null
                            : "expected a Grizzly Bears copy, found " + bears + " Grizzly Bears and " + insects + " Insect token(s)" + c.trace;
                }));
        l.add(noPlay("ai-dumb-everflowing-chalice-no-kicker",
                "Everflowing Chalice is not cast when the AI cannot pay any multikicker", Fid.EXACT,
                "MAIN2", true, "Everflowing Chalice",
                c -> c.hand("Everflowing Chalice", c.ai)));
        l.add(new Scenario("ai-dumb-everflowing-chalice-stale-zero",
                "Everflowing Chalice's stale zero multikicker choice is recalculated when the cast is assembled", Fid.EXACT, "MAIN2", true,
                c -> { c.bf("Plains", 4, c.ai); c.hand("Everflowing Chalice", c.ai); },
                c -> {
                    final SpellAbility cast = c.playOf("Everflowing Chalice");
                    if (cast == null) { return "AI did not offer Everflowing Chalice despite having {2}" + c.why("Everflowing Chalice"); }
                    final KeywordInterface multikicker = cast.getHostCard().getKeywords(Keyword.MULTIKICKER).iterator().next();
                    // Model a zero amount retained from a prior feasibility pass. The actual cast-cost assembly must
                    // re-evaluate it against the four untapped Plains instead of silently casting the Chalice for {0}.
                    cast.setOptionalKeywordAmount(multikicker, 0);
                    c.resolve(cast);
                    final Card resolved = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                            .filter(k -> "Everflowing Chalice".equals(k.getName())).findFirst().orElse(null);
                    final int charges = resolved == null ? 0 : resolved.getCounters(CounterEnumType.CHARGE);
                    return charges == 2 ? null : "Chalice entered with " + charges + " charge counters instead of 2" + c.trace;
                }));
        l.add(new Scenario("discord-blacksmiths-skill",
                "Blacksmith's Skill answers Darksteel Mutation on the creature it targets, not on another permanent", Fid.APPROX, "MAIN1", false,
                c -> {
                    // as in a game: without a profile the AI does not count a harmful Aura as a threat
                    ((LobbyPlayerAi) c.ai.getLobbyPlayer()).setAiProfile("Default");
                    final Card threatened = c.bf("Beloved Chaplain", c.ai);
                    c.bf("Grizzly Bears", c.ai); // something else to aim at
                    c.bf("Plains", c.ai);
                    c.hand("Blacksmith's Skill", c.ai);
                    c.castOnStack(c.opp, "Darksteel Mutation", threatened);
                },
                c -> {
                    final SpellAbility skill = c.playOf("Blacksmith's Skill");
                    if (skill == null) { return "AI did not cast Blacksmith's Skill" + c.why("Blacksmith's Skill"); }
                    final Card aimed = c.target(skill);
                    return aimed != null && "Beloved Chaplain".equals(aimed.getName()) ? null : "Blacksmith's Skill targets " + aimed;
                }));
        l.add(noPlay("discord-rise-of-the-deathbringer",
                "Rise of the Deathbringer is not cast to draw with no creatures", Fid.EXACT,
                "MAIN2", true, "Rise of the Deathbringer",
                c -> {
                    c.bf("Swamp", 5, c.ai);
                    c.hand("Rise of the Deathbringer", c.ai);
                    c.bf("Liliana the Repentant", c.opp);
                }));
        l.add(play("discord-rise-of-the-deathbringer-control",
                "control: Rise of the Deathbringer still draws when the AI has a creature", Fid.APPROX,
                "MAIN2", true, "Rise of the Deathbringer",
                c -> {
                    c.bf("Swamp", 5, c.ai);
                    c.bf("Grizzly Bears", c.ai);
                    c.hand("Rise of the Deathbringer", c.ai);
                }));
        return l;
    }

    private void bigTokenBoard(final Ctx c) {
        addTokens("g_5_3_elemental", 10, c.opp);
        addTokens("g_3_3_forest_tentacle", 6, c.opp);
    }

    private static String morningtideExiles(final Ctx c, final int tokens) {
        final SpellAbility sa = c.playOf("Morningtide's Light");
        if (sa == null) {
            return "AI did not cast Morningtide's Light" + c.why("Morningtide's Light");
        }
        final List<Card> chosen = new ArrayList<>(sa.getTargets().getTargetCards());
        return chosen.size() == tokens && chosen.stream().allMatch(k -> k.isToken() && k.getController() == c.opp)
                ? null : "targets: " + chosen;
    }

    /** Phyrexian Dreadnought is cast and its enter trigger resolves: it has to be on the battlefield afterwards. */
    private static String dreadnoughtStays(final Ctx c) {
        c.bf("Mountain", c.ai);
        final SpellAbility cast = c.hand("Phyrexian Dreadnought", c.ai).getFirstSpellAbility();
        cast.setActivatingPlayer(c.ai);
        c.resolve(cast);
        return c.ai.getCardsIn(ZoneType.Battlefield).anyMatch(k -> k.getName().equals("Phyrexian Dreadnought"))
                ? null : "Phyrexian Dreadnought did not stay: " + c.ai.getCardsIn(ZoneType.Battlefield);
    }

    /** With only 11 eligible power, Dreadnought dies and none of the other creatures should be sacrificed. */
    private static String dreadnoughtDiesWithoutSacrificingOthers(final Ctx c) {
        c.bf("Mountain", c.ai);
        final int creaturesBefore = c.ai.getCreaturesInPlay().size();
        final SpellAbility cast = c.hand("Phyrexian Dreadnought", c.ai).getFirstSpellAbility();
        cast.setActivatingPlayer(c.ai);
        c.resolve(cast);

        if (c.ai.getCardsIn(ZoneType.Battlefield).anyMatch(k -> k.getName().equals("Phyrexian Dreadnought"))) {
            return "Phyrexian Dreadnought stayed with only 11 power available";
        }
        if (!c.ai.getCardsIn(ZoneType.Graveyard).anyMatch(k -> k.getName().equals("Phyrexian Dreadnought"))) {
            return "Phyrexian Dreadnought was not found in the graveyard after its trigger resolved";
        }
        return c.ai.getCreaturesInPlay().size() == creaturesBefore ? null
                : "other creatures were sacrificed despite only 11 total power: " + c.ai.getCardsIn(ZoneType.Battlefield);
    }

    /** Mardu Siegebreaker is cast and its enter trigger resolves; null means it should exile nothing. */
    private static String siegebreakerExiles(final Ctx c, final String expected) {
        c.bf("Mountain", 2, c.ai); c.bf("Plains", c.ai); c.bf("Swamp", c.ai);
        final SpellAbility cast = c.hand("Mardu Siegebreaker", c.ai).getFirstSpellAbility();
        cast.setActivatingPlayer(c.ai);
        c.resolve(cast);
        if (c.ai.getCardsIn(ZoneType.Battlefield).stream().noneMatch(k -> k.getName().equals("Mardu Siegebreaker"))) {
            return "setup: Mardu Siegebreaker did not enter";
        }
        final List<String> exiled = c.ai.getCardsIn(ZoneType.Exile).stream().map(Card::getName).collect(Collectors.toList());
        final List<String> wanted = expected == null ? List.of() : List.of(expected);
        return exiled.equals(wanted) ? null : "exiled " + exiled + " instead of " + wanted;
    }

    // ------------------------------------------------------------------------------------------ runner

    @DataProvider(name = "scenarios")
    public Object[][] provide() {
        final List<Object[]> rows = new ArrayList<>();
        for (final Scenario s : scenarios()) {
            if (ONLY.isEmpty() || ONLY.equals(s.issue) || s.issue.startsWith(ONLY + "-")) { rows.add(new Object[] { s }); }
        }
        return rows.toArray(new Object[0][]);
    }

    @Test(dataProvider = "scenarios")
    public void aiBehavesAsReported(final Scenario s) {
        // The AI rolls dice in many places (useRemovalNow, percentTrue ...): every scenario gets its own fixed stream, so that a
        // result is the same on every machine, Java version and run order, and a failure can be repeated (-Dforge.test.seed=N
        // tries another stream: a scenario that is only right for one seed tests the dice, not the AI)
        final java.util.Random previousRandom = forge.util.MyRandom.getRandom();
        forge.util.MyRandom.setRandom(new java.util.Random(Long.getLong("forge.test.seed", 0L) * 31 + s.toString().hashCode()));
        try {
            runScenario(s);
        } finally {
            forge.util.MyRandom.setRandom(previousRandom);
        }
    }

    private void runScenario(final Scenario s) {
        final Game game = initAndCreateGame();
        game.AI_FLAT_MONTE_CARLO = FLAT_MC;
        if (System.getProperty("forge.test.issue") != null) { forge.ai.simulation.FlatMonteCarloPicker.DEBUG = true; } // a single scenario: print what the picker made of it
        game.AI_TIMEOUT = 10;
        final Ctx c = new Ctx(game);
        if (FLAT_MC) { fillLibrary(c.ai, 20); fillLibrary(c.opp, 20); } // rollouts must not deck anyone
        if (!PROFILE.isEmpty()) {
            ((LobbyPlayerAi) c.ai.getLobbyPlayer()).setAiProfile(PROFILE);
        }
        String failure;
        try {
            // phase first: devModeSet ends any combat, so a combat built by the setup must come after it
            game.getPhaseHandler().devModeSet(PhaseType.valueOf(s.phase), s.aiTurn ? c.ai : c.opp);
            s.setup.run(c);
            game.getAction().checkStateEffects(true);
            failure = s.check.run(c);
        } catch (final SkipException e) {
            SUMMARY.add("SKIP   " + s + " -> " + e.getMessage());
            throw e;
        } catch (final Throwable t) {
            SUMMARY.add("ERROR  " + s + " -> " + t);
            throw t;
        }
        // "passes" only proves something when the AI itself was asked: a scenario that went through no decision of the controller
        // called a helper class, which is how #12927 stayed green (-Dforge.test.strictE2E=true fails those)
        final boolean e2e = c.decisions > 0;
        if (failure == null && !e2e && Boolean.getBoolean("forge.test.strictE2E")) {
            failure = "not end to end: no decision of the AI controller was exercised (only helpers, " + c.gates + " gate calls)";
        }
        SUMMARY.add((failure == null ? (e2e ? "OK     " : "OK-HELPER ") : "BUG    ") + s + (failure == null ? "" : " -> " + failure));
        AssertJUnit.assertNull(s + (failure == null ? "" : " -> " + failure), failure); // the reason is in the assertion, not only in the summary
    }

    @Test
    public void peaceInOurTimeDoesNotRechooseTheMultiplayerDefender() {
        final Game game = initAndCreateThreePlayerGame();
        game.AI_FLAT_MONTE_CARLO = FLAT_MC;
        game.AI_TIMEOUT = 10;
        final Ctx c = new Ctx(game);
        final Player otherOpponent = game.getPlayers().get(2);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        c.lib("Plains", 10, c.ai);
        c.bf("Peace in Our Time", c.ai);
        c.bf("Hill Giant", c.ai); // 3 damage is not lethal at 4 life, but is still worth keeping over one card
        c.opp.setLife(4, null);
        otherOpponent.setLife(4, null); // equally preferred: either opponent may be selected
        game.getAction().checkStateEffects(true);

        final java.util.Random previousRandom = forge.util.MyRandom.getRandom();
        try {
            class AlternatingDefenderRandom extends java.util.Random {
                private int choice;
                @Override
                public int nextInt() {
                    // Aggregates.random receives a HashMap key set and samples each item with unbounded nextInt().
                    // This sequence makes consecutive two-item selections alternate their winner.
                    return new int[] { 0, 1, 2, 1 }[choice++ & 3];
                }
                @Override
                public int nextInt(final int bound) {
                    return 0;
                }
            }
            forge.util.MyRandom.setRandom(new AlternatingDefenderRandom());
            final Player first = AiAttackController.choosePreferredDefenderPlayer(c.ai);
            final Player second = AiAttackController.choosePreferredDefenderPlayer(c.ai);
            AssertJUnit.assertNotSame("the regression setup must make consecutive preferred-defender selections differ",
                    first, second);

            forge.util.MyRandom.setRandom(new AlternatingDefenderRandom());
            AssertJUnit.assertNull("a second preferred-defender selection must not turn a worthwhile attack into a free draw",
                    peaceTrigger(c, false));
        } finally {
            forge.util.MyRandom.setRandom(previousRandom);
        }
    }

    @Test
    public void peaceInOurTimeJudgesTheAttackOnTheMonarch() {
        // the default choice is the opponent on lower life, against whom 3 damage is worth keeping; combat goes for the
        // monarch on 20 life instead, against whom it is not, so the card is taken
        peaceAgainstCombatDefender(true, 14, 20, true);
    }

    @Test
    public void peaceInOurTimeJudgesTheAttackOnTheInitiativeHolder() {
        // against the opponent on lower life (the default choice) a 2 power Infect attacker is not worth keeping; combat
        // goes for the initiative holder, whom its 2 poison counters would kill
        peaceAgainstCombatDefender(false, 14, 20, false);
    }

    private void peaceAgainstCombatDefender(final boolean monarch, final int lowLife, final int otherLife,
            final boolean shouldDraw) {
        final Game game = initAndCreateThreePlayerGame();
        game.AI_FLAT_MONTE_CARLO = FLAT_MC;
        game.AI_TIMEOUT = 10;
        final Ctx c = new Ctx(game);
        final Player special = game.getPlayers().get(2);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        c.lib("Plains", 10, c.ai);
        c.bf("Peace in Our Time", c.ai);
        final Card attacker = c.bf(monarch ? "Hill Giant" : "Grizzly Bears", c.ai);
        c.opp.setLife(lowLife, null);
        special.setLife(otherLife, null);
        if (monarch) {
            game.getAction().becomeMonarch(special, null);
        } else {
            attacker.addIntrinsicKeyword("Infect");
            special.setCounters(CounterEnumType.POISON, 8);
            game.getAction().takeInitiative(special, null);
            c.resolveAll(); // venturing into Undercity
        }
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertSame("setup: the default policy should prefer the opponent on lower life",
                c.opp, AiAttackController.choosePreferredDefenderPlayer(c.ai));
        AssertJUnit.assertSame("setup: the combat policy should prefer the other opponent",
                special, AiAttackController.choosePreferredDefenderPlayer(c.ai, true));
        AssertJUnit.assertNull(peaceTrigger(c, shouldDraw));
    }

    @Test
    public void combatForecastRestoresExistingCostMemory() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card reserved = c.bf("Grizzly Bears", c.ai);
        c.bf("Mishra's Factory", c.ai);
        c.bf("Mountain", c.ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, c.ai);
        game.getAction().checkStateEffects(true);
        AiCardMemory.rememberCard(c.ai, reserved, AiCardMemory.MemorySet.PAYS_TAP_COST);
        AiCardMemory.rememberCard(c.ai, reserved, AiCardMemory.MemorySet.PAYS_SAC_COST);

        AiAttackController.getPotentialCombatCreatures(c.ai);

        AssertJUnit.assertTrue("combat forecasting must preserve existing tap-cost reservations",
                AiCardMemory.isRememberedCard(c.ai, reserved, AiCardMemory.MemorySet.PAYS_TAP_COST));
        AssertJUnit.assertTrue("combat forecasting must preserve existing sacrifice-cost reservations",
                AiCardMemory.isRememberedCard(c.ai, reserved, AiCardMemory.MemorySet.PAYS_SAC_COST));
        AiCardMemory.forgetCard(c.ai, reserved, AiCardMemory.MemorySet.PAYS_TAP_COST);
        AiCardMemory.forgetCard(c.ai, reserved, AiCardMemory.MemorySet.PAYS_SAC_COST);
    }

    @Test
    public void combatForecastDoesNotReuseManaSacrificeFodder() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        for (int i = 0; i < 3; i++) {
            final Card relic = c.bf("Darksteel Relic", c.ai);
            relic.addSpellAbility(forge.game.ability.AbilityFactory.getAbility(
                    "AB$ Animate | Cost$ 1 | Defined$ Self | Power$ 2 | Toughness$ 2 "
                            + "| Types$ Artifact,Creature,Golem | SpellDescription$ CARDNAME becomes a 2/2 Golem artifact creature until end of turn.",
                    relic));
        }
        c.bf("Phyrexian Altar", c.ai);
        final List<Card> fodder = addTokens("w_1_1_soldier", 2, c.ai);
        for (final Card token : fodder) {
            token.setSVar("SacMe", "1");
        }

        final List<Card> projectedArtifacts = AiAttackController.getPotentialCombatCreatures(c.ai).stream()
                .filter(k -> k.isCreature() && "Darksteel Relic".equals(k.getName()))
                .collect(Collectors.toList());
        AssertJUnit.assertEquals("two distinct Soldier tokens should pay for exactly two animations",
                2, projectedArtifacts.size());
        AssertJUnit.assertEquals("Phyrexian Altar does not tap, so both projected artifacts remain untapped",
                0, (int) projectedArtifacts.stream().filter(Card::isTapped).count());
    }

    @Test
    public void combatForecastRespectsSorceryTiming() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        c.bf("Mountain", c.ai);
        final java.util.function.BooleanSupplier projected = () -> AiAttackController.getPotentialCombatCreatures(c.ai)
                .stream().anyMatch(k -> k.isCreature() && "Mishra's Factory".equals(k.getName()));

        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("an instant-speed animation counts at beginning of combat", projected.getAsBoolean());
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.opp);
        AssertJUnit.assertTrue("an instant-speed animation counts in an opponent's combat", projected.getAsBoolean());

        animateAbility(factory).getRestrictions().setSorcerySpeed(true);
        AssertJUnit.assertFalse("a sorcery-speed animation is not available in an opponent's combat",
                projected.getAsBoolean());
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        AssertJUnit.assertFalse("a sorcery-speed animation is not available at beginning of combat",
                projected.getAsBoolean());
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, c.ai);
        AssertJUnit.assertTrue("control: the same ability counts in the main phase", projected.getAsBoolean());
    }

    @Test
    public void combatForecastDoesNotReuseFloatingMana() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        c.bf("Mishra's Factory", c.ai);
        c.bf("Mishra's Factory", c.ai);
        final Card wastes = c.bf("Wastes", c.ai);
        final SpellAbility manaAbility = wastes.getManaAbilities().get(0);
        wastes.setTapped(true);
        c.ai.getManaPool().addManaNoEvent(new Mana((byte) ManaAtom.COLORLESS, wastes, manaAbility.getManaPart(), c.ai));

        final List<Card> projectedFactories = AiAttackController.getPotentialCombatCreatures(c.ai).stream()
                .filter(k -> k.isCreature() && "Mishra's Factory".equals(k.getName()))
                .collect(Collectors.toList());
        AssertJUnit.assertEquals("both Factories can animate, but only one can use the single floating mana",
                2, projectedFactories.size());
        AssertJUnit.assertEquals("one projected Factory must be tapped to pay for the other animation", 1,
                (int) projectedFactories.stream().filter(Card::isTapped).count());
        AssertJUnit.assertEquals("only one Factory can remain untapped after one floating mana is reserved", 1,
                (int) projectedFactories.stream().filter(k -> !k.isTapped()).count());
        AssertJUnit.assertEquals("the forecast must restore the real mana pool", 1, c.ai.getManaPool().totalMana());
    }

    @Test
    public void combatForecastReservesAnimationSacrificeCosts() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        final SpellAbility animate = animateAbility(factory);
        final Cost cost = animate.getPayCosts().copy();
        cost.getCostParts().add(new CostSacrifice("1", "CARDNAME", "this permanent"));
        animate.setPayCosts(cost);

        AssertJUnit.assertFalse("a Factory sacrificed as an animation cost cannot be projected as a creature",
                AiAttackController.getPotentialCombatCreatures(c.ai).stream()
                        .anyMatch(k -> k.isCreature() && "Mishra's Factory".equals(k.getName())));
    }

    @Test
    public void combatForecastRejectsUnpayableAnimationSacrificeCosts() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        c.bf("Mountain", c.ai);
        final SpellAbility animate = animateAbility(factory);
        final Cost cost = animate.getPayCosts().copy();
        cost.getCostParts().add(new CostSacrifice("1", "Creature", "a creature"));
        animate.setPayCosts(cost);

        AssertJUnit.assertFalse("host mana cannot make an animation with no legal sacrifice payable",
                AiAttackController.getPotentialCombatCreatures(c.ai).stream()
                        .anyMatch(k -> k.isCreature() && "Mishra's Factory".equals(k.getName())));
    }

    @Test
    public void combatForecastReservesAnimationTapTypeCosts() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        c.bf("Mountain", c.ai);
        final Card creature = c.bf("Grizzly Bears", c.ai);
        creature.setSickness(false);
        final SpellAbility animate = animateAbility(factory);
        final Cost cost = animate.getPayCosts().copy();
        cost.getCostParts().add(new CostTapType("1", "Creature", "a creature", false));
        animate.setPayCosts(cost);

        final List<Card> projected = AiAttackController.getPotentialCombatCreatures(c.ai);
        AssertJUnit.assertFalse("the creature tapped to pay the animation's tap-type cost cannot attack or block",
                projected.contains(creature));
        AssertJUnit.assertTrue("the Factory is still projected after the Mountain and creature pay its costs",
                projected.stream().anyMatch(k -> k.isCreature() && "Mishra's Factory".equals(k.getName())));
    }

    @Test
    public void peaceInOurTimeIgnoresPreventedBlockedTrampleDamage() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        c.lib("Plains", 10, c.ai);
        c.bf("Peace in Our Time", c.ai);
        final Card trampler = c.bf("Craw Wurm", c.ai);
        trampler.addIntrinsicKeyword("Trample");
        c.bf("Solitary Confinement", c.opp);
        c.bf("Memnite", c.opp);
        c.opp.setLife(3, null);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNull("blocked trample damage prevented by Solitary Confinement is not lethal or significant",
                peaceTrigger(c, true));
    }

    @Test
    public void failedCombatForecastLeavesUnpaidCostsAlone() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        c.bf("Mountain", c.ai);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility animate = animateAbility(factory);
        animate.setPayCosts(new Cost("5", true)); // more than the player can pay
        final Set<ManaCostBeingPaid> unpaid = AiCardMemory.getMemorySet(c.ai, AiCardMemory.MemorySetMana.UNPAID_COSTS);
        final ManaCostBeingPaid earlier = new ManaCostBeingPaid(new Cost("G", true).getTotalMana());
        unpaid.clear();
        unpaid.add(earlier);

        AiAttackController.getPotentialCombatCreatures(c.ai);

        AssertJUnit.assertEquals("the forecast must not record its own failed payments",
                Collections.singleton(earlier), new HashSet<>(unpaid));
    }

    private static void addAbility(final Card card, final String script) {
        card.addSpellAbility(forge.game.ability.AbilityFactory.getAbility(script, card));
    }

    private static String golemAnimation(final String cost) {
        return "AB$ Animate | Cost$ " + cost + " | Defined$ Self | Power$ 2 | Toughness$ 2 "
                + "| Types$ Artifact,Creature,Golem | SpellDescription$ CARDNAME becomes a Golem until end of turn.";
    }

    private static boolean projectedAsCreature(final Player player, final Card card) {
        return AiAttackController.getPotentialCombatCreatures(player).stream()
                .anyMatch(k -> k.isCreature() && k.getId() == card.getId());
    }

    /** An attacker that may ignore its blockers can still be blocked, which stops its unblocked triggers. */
    @Test
    public void peaceInOurTimeLetsABlockerStopThePumpOfAnUnstoppableAttacker() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, c.ai);
        c.lib("Plains", 10, c.ai);
        c.bf("Peace in Our Time", c.ai);
        final Card dwellers = c.bf("Murk Dwellers", c.ai);
        dwellers.setBasePower(0); // only the unblocked pump deals damage
        dwellers.addStaticAbility("Mode$ AssignCombatDamageAsUnblocked | ValidCard$ Card.Self | Optional$ True "
                + "| Description$ CARDNAME may assign its combat damage as though it weren't blocked.");
        c.bf("Memnite", c.opp);
        c.opp.setLife(2, null);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNull("a blocked attacker gets no AttackerUnblocked pump, so no attack is given up",
                peaceTrigger(c, true));
    }

    /** The first animation taps the second permanent, whose own animation needs {T}. */
    @Test
    public void combatForecastDoesNotTapAPermanentTwice() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card first = c.bf("Darksteel Relic", c.ai);
        addAbility(first, golemAnimation("tapXType<1/Artifact.Other>"));
        final Card second = c.bf("Darksteel Relic", c.ai);
        addAbility(second, golemAnimation("T"));
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertTrue("control: the first animation is payable", projectedAsCreature(c.ai, first));
        AssertJUnit.assertFalse("a permanent already tapped cannot pay {T}", projectedAsCreature(c.ai, second));
    }

    @Test
    public void combatForecastSkipsHostManaThatConsumesAnotherPermanent() {
        for (final String extra : List.of("Sac<1/Creature>", "tapXType<1/Creature>")) {
            final Game game = initAndCreateGame();
            final Ctx c = new Ctx(game);
            final Card host = c.bf("Darksteel Relic", c.ai);
            addAbility(host, "AB$ Mana | Cost$ T " + extra + " | Produced$ C | SpellDescription$ Add {C}.");
            addAbility(host, golemAnimation("1"));
            addTokens("w_1_1_soldier", 1, c.ai).get(0).setSVar("SacMe", "1");
            game.getAction().checkStateEffects(true);

            AssertJUnit.assertFalse("the forecast can't reserve what " + extra + " takes",
                    projectedAsCreature(c.ai, host));
        }
    }

    /** A mana ability whose tap cost fails must not keep the creature it would have sacrificed. */
    @Test
    public void failedTapCostReleasesTheManaSacrifice() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card working = c.bf("Darksteel Relic", c.ai);
        addAbility(working, "AB$ Mana | Cost$ Sac<1/Creature.token> | Produced$ C | SpellDescription$ Add {C}.");
        final Card broken = c.bf("Darksteel Relic", c.ai);
        addAbility(broken, "AB$ Mana | Cost$ Sac<1/Creature.token> tapXType<1/Elf> | Produced$ C | SpellDescription$ Add {C}.");
        // other abilities make a source more valuable, so the working one is tried last
        addAbility(working, golemAnimation("8"));
        addAbility(working, golemAnimation("9"));
        final Card golem = c.bf("Darksteel Relic", c.ai);
        addAbility(golem, golemAnimation("1"));
        final Card elf = c.bf("Elvish Visionary", c.ai);
        addTokens("w_1_1_soldier", 1, c.ai).get(0).setSVar("SacMe", "1");
        game.getAction().checkStateEffects(true);
        final SpellAbility animate = animateAbility(golem);
        animate.setActivatingPlayer(c.ai);

        // the Elf is already reserved, so only the second mana ability can be activated
        final List<SpellAbility> payment = ComputerUtilMana.getManaAbilitiesToPayCost(
                ComputerUtilMana.calculateManaCost(animate.getPayCosts(), animate, c.ai, true, 0, false),
                animate, c.ai, false, new CardCollection(), null, new CardCollection(elf), new CardCollection(), 0);

        AssertJUnit.assertNotNull("the second mana ability can use the same creature", payment);
        AssertJUnit.assertSame(working, payment.get(0).getHostCard());
    }

    private static final String PAY_LIFE_MANA =
            "AB$ Mana | Cost$ T PayLife<1> | Produced$ C | SpellDescription$ Add {C}.";

    private static long projectedGolems(final Player player) {
        return AiAttackController.getPotentialCombatCreatures(player).stream()
                .filter(k -> k.isCreature() && "Darksteel Relic".equals(k.getName())).count();
    }

    /** Life paid for one projection is gone for the next, whether it paid for mana or for the animation itself. */
    @Test
    public void combatForecastDoesNotSpendTheSameLifeTwice() {
        for (final String where : List.of("host mana", "other mana", "activation cost")) {
            for (final int life : new int[] {2, 3}) {
                final Game game = initAndCreateGame();
                final Ctx c = new Ctx(game);
                for (int i = 0; i < 2; i++) {
                    final Card golem = c.bf("Darksteel Relic", c.ai);
                    addAbility(golem, golemAnimation("activation cost".equals(where) ? "PayLife<1>" : "1"));
                    if ("host mana".equals(where)) {
                        addAbility(golem, PAY_LIFE_MANA);
                    } else if ("other mana".equals(where)) {
                        addAbility(c.bf("Darksteel Pendant", c.ai), PAY_LIFE_MANA);
                    }
                }
                c.ai.setLife(life, null);
                game.getAction().checkStateEffects(true);

                AssertJUnit.assertEquals(where + " at " + life + " life", life - 1, projectedGolems(c.ai));
            }
        }
    }

    /** The other sources can't spend the life that the host's own mana ability needs. */
    @Test
    public void hostManaCountsLifeTogetherWithOtherSources() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card golem = c.bf("Darksteel Relic", c.ai);
        addAbility(golem, golemAnimation("2"));
        addAbility(golem, PAY_LIFE_MANA);
        addAbility(c.bf("Darksteel Relic", c.ai), PAY_LIFE_MANA);
        game.getAction().checkStateEffects(true);
        final SpellAbility animate = animateAbility(golem);
        animate.setActivatingPlayer(c.ai);

        for (final int life : new int[] {2, 3}) {
            c.ai.setLife(life, null);
            final List<SpellAbility> payment = ComputerUtilMana.getManaAbilitiesToPayWithHost(
                    ComputerUtilMana.calculateManaCost(animate.getPayCosts(), animate, c.ai, true, 0, false),
                    animate, c.ai, false, new CardCollection(), null, new CardCollection(), new CardCollection(), 0);
            AssertJUnit.assertEquals("two 1-life sources at " + life + " life", life > 2, payment != null);
        }
    }

    /** A {T} animation can't get its mana from its own host, but another source can pay. */
    @Test
    public void combatForecastDoesNotPayATapAnimationWithItsHost() {
        for (final boolean otherSource : new boolean[] {false, true}) {
            final Game game = initAndCreateGame();
            final Ctx c = new Ctx(game);
            final Card host = c.bf("Darksteel Relic", c.ai);
            addAbility(host, "AB$ Mana | Cost$ T | Produced$ C | SpellDescription$ Add {C}.");
            addAbility(host, golemAnimation("T 1"));
            if (otherSource) {
                c.bf("Wastes", c.ai);
            }
            game.getAction().checkStateEffects(true);

            AssertJUnit.assertEquals("other source: " + otherSource, otherSource, projectedAsCreature(c.ai, host));
        }
    }

    /** Another source's tap cost can't use the host that the animation itself has to tap. */
    @Test
    public void combatForecastDoesNotTapTheHostForAnotherSourcesMana() {
        for (final String cost : List.of("1", "T 1")) {
            final Game game = initAndCreateGame();
            final Ctx c = new Ctx(game);
            final Card host = c.bf("Darksteel Relic", c.ai);
            addAbility(host, golemAnimation(cost));
            addAbility(c.bf("Darksteel Pendant", c.ai),
                    "AB$ Mana | Cost$ tapXType<1/Artifact.Other> | Produced$ C | SpellDescription$ Add {C}.");
            game.getAction().checkStateEffects(true);

            AssertJUnit.assertEquals("animation cost " + cost, "1".equals(cost), projectedAsCreature(c.ai, host));
        }
    }

    @Test
    public void failedMultiPartSacrificeCostReservesNothing() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        c.bf("Grizzly Bears", c.ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility ability = animateAbility(factory);
        ability.setActivatingPlayer(c.ai);
        AiCardMemory.clearMemorySet(c.ai, AiCardMemory.MemorySet.PAYS_SAC_COST);

        AssertJUnit.assertFalse("there is no artifact to sacrifice", ComputerUtilCost.checkForManaSacrificeCost(
                c.ai, new Cost("Sac<1/Creature> Sac<1/Artifact>", true), ability, false));
        AssertJUnit.assertTrue("the creature must not stay reserved",
                AiCardMemory.getMemorySet(c.ai, AiCardMemory.MemorySet.PAYS_SAC_COST).isEmpty());

        c.bf("Darksteel Relic", c.ai);
        AssertJUnit.assertTrue("control: both parts can be paid", ComputerUtilCost.checkForManaSacrificeCost(
                c.ai, new Cost("Sac<1/Creature> Sac<1/Artifact>", true), ability, false));
        AssertJUnit.assertEquals(2, AiCardMemory.getMemorySet(c.ai, AiCardMemory.MemorySet.PAYS_SAC_COST).size());
    }

    @Test
    public void failedMultiPartTapCostReservesNothing() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        final Card factory = c.bf("Mishra's Factory", c.ai);
        c.bf("Grizzly Bears", c.ai);
        c.bf("Hill Giant", c.ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility ability = animateAbility(factory);
        ability.setActivatingPlayer(c.ai);
        final CardCollection tapped = new CardCollection();

        AssertJUnit.assertFalse("there is no artifact to tap", ComputerUtilCost.checkTapTypeCost(c.ai,
                new Cost("tapXType<1/Creature> tapXType<1/Artifact>", true), factory, ability, tapped));
        AssertJUnit.assertTrue("the creature must not stay reserved", tapped.isEmpty());
        AssertJUnit.assertFalse("there is no artifact to tap", ComputerUtilCost.checkTapTypeCost(c.ai,
                new Cost("tapXType<Any/Creature+withTotalPowerGE2> tapXType<1/Artifact>", true), factory, ability,
                tapped));
        AssertJUnit.assertTrue("the crewing creature must not stay reserved", tapped.isEmpty());

        c.bf("Darksteel Relic", c.ai);
        AssertJUnit.assertTrue("control: both parts and the source's own {T} can be paid",
                ComputerUtilCost.checkTapTypeCost(c.ai, new Cost("T tapXType<1/Creature> tapXType<1/Artifact>", true),
                        factory, ability, tapped));
        AssertJUnit.assertEquals("a creature, an artifact and the source", 3, tapped.size());
        AssertJUnit.assertTrue(tapped.contains(factory));
    }

    @Test
    public void flatMcPointlessAttackerUsesTheProposedAttackSet() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        final Card battleCry = addCard("Accorder Paladin", ai);
        final Card spellskite = addCard("Spellskite", ai);
        AssertJUnit.assertTrue("Spellskite must be pointless when Battle Cry's source is not in the planned attack",
                AiAttackController.isPointlessAttacker(ai, spellskite, opponent, Map.of(spellskite, opponent)));
        AssertJUnit.assertFalse("Spellskite is effective when Battle Cry's source is also in the planned attack",
                AiAttackController.isPointlessAttacker(ai, spellskite, opponent, Map.of(battleCry, opponent, spellskite, opponent)));
    }

    @Test
    public void flatMcPointlessAttackerSeesTargetedAttackTriggers() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        final Card mentor = addCard("Wildwood Mentor", ai);
        final Card spellskite = addCard("Spellskite", ai);
        AssertJUnit.assertFalse("Spellskite is worth attacking with when Wildwood Mentor's trigger pumps another attacker",
                AiAttackController.isPointlessAttacker(ai, spellskite, opponent, Map.of(mentor, opponent, spellskite, opponent)));
        AssertJUnit.assertTrue("without Wildwood Mentor in the attack Spellskite is still pointless",
                AiAttackController.isPointlessAttacker(ai, spellskite, opponent, Map.of(spellskite, opponent)));
    }

    @Test
    public void flatMcPointlessAttackerIgnoresTargetedTriggersThatAddNoPower() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        final Card guide = addCard("Aerial Guide", ai); // another attacking creature gains flying: no damage for a 0/4
        final Card spellskite = addCard("Spellskite", ai);
        AssertJUnit.assertTrue("Spellskite gains nothing from Aerial Guide's flying, it is still a pointless attacker",
                AiAttackController.isPointlessAttacker(ai, spellskite, opponent, Map.of(guide, opponent, spellskite, opponent)));
    }

    @Test
    public void upkeepEngineOnlyCountsBenefitsForItsController() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card nutCollector = addCard("Nut Collector", ai);
        final Card daryl = addCard("Daryl, Hunter of Walkers", ai);
        final Card akroanHorse = addCard("Akroan Horse", ai);

        AssertJUnit.assertTrue("Nut Collector creates its upkeep tokens for its controller",
                AiAttackController.isUpkeepEngine(nutCollector));
        AssertJUnit.assertFalse("Daryl creates its upkeep tokens for the targeted opponent",
                AiAttackController.isUpkeepEngine(daryl));
        AssertJUnit.assertFalse("Akroan Horse creates its upkeep tokens for the opponents",
                AiAttackController.isUpkeepEngine(akroanHorse));
    }

    @Test
    public void landGiftCheckOnlyConsidersTheChosenDefendingTeam() {
        final Game game = initAndCreateThreePlayerGame();
        final Player ai = game.getPlayers().get(1);
        final Player chosenDefender = game.getPlayers().get(0);
        final Player otherDefender = game.getPlayers().get(2);
        final Card arbor = addCard("Dryad Arbor", ai);
        addCard("Lyra Dawnbringer", otherDefender);
        final Combat combat = new Combat(ai);

        AssertJUnit.assertFalse("a blocker belonging to another free-for-all opponent cannot block this attack",
                AiAttackController.isGiftToABlocker(ai, arbor, combat, chosenDefender));
        AssertJUnit.assertTrue("the chosen defender's Lyra can kill the Dryad Arbor for free",
                AiAttackController.isGiftToABlocker(ai, arbor, combat, otherDefender));
    }

    @Test
    public void classicMulliganChecksTheHandAfterBottomingItsOnlyCreature() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        // The classic bottoming heuristic only sends uncastable cards back when the profile enables this rule.
        ((LobbyPlayerAi) ai.getLobbyPlayer()).setAiProfile("Default");
        for (int i = 0; i < 20; i++) {
            addCardToZone("Plains", ai, ZoneType.Library);
        }
        final CardCollection hand = new CardCollection();
        for (int i = 0; i < 3; i++) {
            hand.add(addCardToZone("Plains", ai, ZoneType.Hand));
        }
        for (int i = 0; i < 3; i++) {
            hand.add(addCardToZone("Holy Strength", ai, ZoneType.Hand));
        }
        final Card onlyCreature = addCardToZone("Emrakul, the Aeons Torn", ai, ZoneType.Hand);
        hand.add(onlyCreature);
        AssertJUnit.assertTrue("the Default profile should bottom an uncastable creature",
                ComputerUtil.scryWillMoveCardToBottomOfLibrary(ai, onlyCreature));

        final PlayerControllerAi controller = (PlayerControllerAi) ai.getController();
        final CardCollection bottom = controller.classicMulliganBottomCards(hand, 1);
        AssertJUnit.assertTrue("the uncastable high-cost creature should be selected for bottoming", bottom.contains(onlyCreature));
        final CardCollection kept = new CardCollection(hand);
        kept.removeAll(bottom);
        AssertJUnit.assertTrue("the retained hand now contains only lands and creature Auras",
                OpeningHand.hasOnlyLandsAndCreatureAuras(kept));
        AssertJUnit.assertFalse("the classic mulligan must reject the resulting hand", controller.classicMulliganKeepsHand(hand, 1));
    }

    /**
     * The AI is asked for the play of {@code host} again and again, as in a game where it keeps priority, and each play is made
     * through its controller (costs paid, the stack resolved in between). A {T} ability can be used once: every further play
     * means its cost was not really paid.
     */
    /** The {T} ability of the AI's permanent of that name, ready to be judged. */
    private static SpellAbility tapAbilityOf(final Ctx c, final String host) {
        for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
            if (host.equals(k.getName())) {
                for (final SpellAbility sa : k.getSpellAbilities()) {
                    if (sa.isActivatedAbility() && !sa.isManaAbility() && sa.getPayCosts() != null && sa.getPayCosts().hasTapCost()) {
                        sa.setActivatingPlayer(c.ai);
                        return sa;
                    }
                }
            }
        }
        throw new IllegalStateException(host + " has no {T} ability in play");
    }

    /**
     * A {T} ability whose source is tapped or summoning sick must reach nobody: the AI does not offer it, no verdict of the heuristics
     * lets the rollouts' discovery add it, and forced onto the stack anyway it is not paid (no free activation).
     */
    private String unpayableTapperIsNeverUsed(final Ctx c, final String host) {
        final SpellAbility sa = tapAbilityOf(c, host);
        if (ComputerUtilCost.canPaySourceStateCost(sa, c.ai)) {
            throw new AssertionError("setup: " + host + " can pay its {T}, there is nothing to guard");
        }
        final AiController aic = c.controller();
        for (final AiPlayDecision d : AiPlayDecision.values()) {
            if (aic.isLegalDiscovery(sa, d)) {
                return "discovery accepted " + host + " with the verdict " + d + " while its {T} cannot be paid";
            }
        }
        if (c.plays(host)) {
            return "the AI offered " + host + " while its {T} cannot be paid";
        }
        final int onStack = c.game.getStack().size();
        c.ctl().playChosenSpellAbility(sa);
        if (c.game.getStack().size() != onStack) {
            return host + " was put on the stack without paying its {T}";
        }
        return null;
    }

    /**
     * What copying an animated artifact with Gigantoplasm leaves: an artifact that is no creature, with the copy's granted
     * "{X}: CARDNAME has base power and toughness X/X" (permanent). Built from the card, which has no such ability itself.
     */
    private static Card noncreatureGigantoplasm(final Ctx c) {
        final Card giga = c.bf("Gigantoplasm", c.ai);
        final forge.card.CardType artifact = new forge.card.CardType(true);
        artifact.add("Artifact");
        giga.addChangedCardTypes(artifact, null, false, java.util.EnumSet.of(forge.card.RemoveType.CardTypes, forge.card.RemoveType.SubTypes),
                c.game.getNextTimestamp(), 0, true, false);
        giga.setSVar("X", "Count$xPaid");
        giga.addSpellAbility(forge.game.ability.AbilityFactory.getAbility(giga, "Gigantoplasm"));
        if (giga.isCreature()) {
            throw new AssertionError("setup: the Gigantoplasm copy is still a creature");
        }
        return giga;
    }

    /** A Vehicle that is no creature (not crewed) with the "{X}: base power and toughness X/X" a Gigantoplasm copy has. */
    private static Card vehicleWithGigantoplasmAbility(final Ctx c) {
        final Card vehicle = c.bf("Sky Skiff", c.ai);
        vehicle.setSVar("X", "Count$xPaid");
        vehicle.addSpellAbility(forge.game.ability.AbilityFactory.getAbility(
                "AB$ Animate | Cost$ X | Power$ X | Toughness$ X | Duration$ Permanent | SpellDescription$ CARDNAME has base power and toughness of X/X.", vehicle));
        if (vehicle.isCreature()) {
            throw new AssertionError("setup: the Vehicle is a creature");
        }
        return vehicle;
    }

    /** The animate ability of the AI's permanent of that name, ready to be judged. */
    private static SpellAbility animateAbilityOf(final Ctx c, final String host) {
        for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
            if (host.equals(k.getName())) {
                for (final SpellAbility sa : k.getSpellAbilities()) {
                    if (sa.getApi() == forge.game.ability.ApiType.Animate) {
                        sa.setActivatingPlayer(c.ai);
                        return sa;
                    }
                }
            }
        }
        throw new IllegalStateException(host + " has no animate ability in play");
    }

    private String activatedAtMostOnce(final Ctx c, final String host) {
        final PlayerControllerAi pc = c.ctl();
        int activations = 0;
        for (int i = 0; i < 6; i++) {
            final SpellAbility sa = c.playOf(host);
            if (sa == null) { break; }
            pc.playChosenSpellAbility(sa);
            c.resolveAll();
            activations++;
        }
        final Card card = c.ai.getCardsIn(ZoneType.Battlefield).stream().filter(k -> host.equals(k.getName())).findFirst().orElse(null);
        if (activations == 0) {
            throw new SkipException("setup: the AI never activated " + host + ", so there is nothing to repeat" + c.why(host));
        }
        if (card != null && !card.isTapped()) { return host + " was activated " + activations + " time(s) and is still untapped" + c.trace; }
        return activations > 1 ? host + " was activated " + activations + " times in a row" + c.trace : null;
    }

    /** The opponent's Shock at the AI, with the mana to cast it again, and Reprieve in the AI's hand. */
    private static void shockOnStack(final Ctx c) {
        c.bf("Mountain", 3, c.opp);
        c.lib("Plains", 3, c.ai); // for the card Abeyance draws
        c.bf("Plains", 2, c.ai); c.hand("Reprieve", c.ai);
        c.castOnStack(c.opp, "Shock", c.ai);
    }

    /**
     * The opponent's Force of Will countering the AI's Divination. It needs that target: a spell without one never gets on the
     * stack, and "should NOT play Reprieve" would then pass with nothing to return. Divination is no creature and cheaper than
     * Force of Will, so Reprieve's AI picks Force of Will.
     */
    private static void forceOfWillOnStack(final Ctx c) {
        c.castOnStack(c.ai, "Divination");
        c.castOnStack(c.opp, "Force of Will", c.game.getStack().peekAbility());
        if (c.game.getStack().size() != 2 || !"Force of Will".equals(c.game.getStack().peekAbility().getHostCard().getName())) {
            throw new AssertionError("setup: Force of Will is not on the stack above Divination");
        }
    }

    /** Crack the fetch land and see which land it put onto the battlefield. */
    private static String domainFetchGot(final Ctx c, final String fetchLand, final String wanted) {
        final SpellAbility fetch = c.playOf(fetchLand);
        if (fetch == null) { return "AI did not crack " + fetchLand; }
        c.resolve(fetch);
        final List<String> lands = new ArrayList<>();
        for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) {
            if (k.isLand()) { lands.add(k.getName()); }
        }
        return lands.contains(wanted) ? null : "fetched something else than " + wanted + ": " + lands;
    }

    /** Phelia is attacking: what does the AI aim her attack trigger at? */
    private String pheliaAimsAt(final Ctx c, final String wanted) {
        final Card phelia = c.ai.getCardsIn(ZoneType.Battlefield).stream()
                .filter(k -> k.getName().startsWith("Phelia")).findFirst().orElse(null);
        if (phelia == null) { return "Phelia is missing"; }
        final Combat combat = new Combat(c.ai);
        combat.addAttacker(phelia, c.opp);
        c.game.getPhaseHandler().setCombat(combat);
        final SpellAbility trigger = c.triggerAbility(phelia, "TrigExile");
        if (trigger == null) { return "Phelia's attack trigger is missing"; }
        trigger.setActivatingPlayer(c.ai);
        if (!c.shouldRunAiTrigger(trigger, false)) { return "AI did not use Phelia's trigger at all"; }
        final Card got = trigger.getTargets() == null ? null : trigger.getTargets().getFirstTargetedCard();
        return got != null && wanted.equals(got.getName()) ? null : "Phelia's trigger aimed at " + got + " instead of " + wanted;
    }

    private static boolean bloodlineKeeperTransforms(final Ctx c) {
        for (final SpellAbility sa : c.plays()) {
            if (sa.getHostCard() != null && "Bloodline Keeper".equals(sa.getHostCard().getName()) && sa.getApi() == ApiType.SetState) {
                return true;
            }
        }
        return false;
    }

    /** Craw Wurm is the better creature, but its controller is not attacked: it cannot block Phelia. */
    @Test
    public void pheliaPredictionIgnoresTheCreaturesOfAPlayerWhoIsNotAttacked() {
        final Game game = initAndCreateThreePlayerGame();
        final Ctx c = new Ctx(game);
        final Player bystander = game.getPlayers().get(2);
        final Card phelia = c.bf("Phelia, Exuberant Shepherd", c.ai);
        final Card giant = c.bf("Hill Giant", c.opp);
        c.bf("Craw Wurm", bystander);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, c.ai);
        game.getAction().checkStateEffects(true);

        final CardCollection predicted = AiAttackController.blockersRemovedByAttackTrigger(phelia, new CardCollection(giant), c.opp);
        AssertJUnit.assertTrue("the estimate did not expect the Hill Giant to be exiled: " + predicted, predicted.contains(giant));
        AssertJUnit.assertNull("the real trigger must agree with the estimate", pheliaAimsAt(c, "Hill Giant"));
    }

    /**
     * Phelia only counts on her trigger removing a blocker when the trigger has no condition (#13090): a condition param
     * that is missing from CONDITION_KEYS makes a conditional trigger look unconditional, e.g. one whose second SVar check fails.
     */
    @Test
    public void pheliaConditionKeysCoverEveryConditionParamOfTheEngine() {
        // params that only refine another one (IsPresent's zone, SVarCompare's comparator): the param they belong to is the condition
        final java.util.Set<String> modifiers = java.util.Set.of("DefinedPlayerCompare", "LifeAmount", "PresentCompare", "PresentCompare2",
                "PresentDefined", "PresentPlayer", "PresentPlayer2", "PresentZone", "PresentZone2", "SVarCompare",
                "SecondSVarCompare", "Secondary");
        AssertJUnit.assertTrue(AiAttackController.isConditionKey("CheckSVar"));
        AssertJUnit.assertTrue("a trigger whose second SVar check fails looks unconditional", AiAttackController.isConditionKey("CheckSecondSVar"));
        for (final String key : forge.game.CardTraitBase.OPTIONAL_PARAMS) {
            if (!modifiers.contains(key)) {
                AssertJUnit.assertTrue("condition param " + key + " is not in AiAttackController.CONDITION_KEYS", AiAttackController.isConditionKey(key));
            }
        }
    }

    @Test
    public void neganTargetsTheOpponentWhoHasCreaturesToSacrifice() {
        final Game game = initAndCreateThreePlayerGame();
        game.AI_FLAT_MONTE_CARLO = FLAT_MC;
        game.AI_TIMEOUT = 10;
        final Player human = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Player rival = game.getPlayers().get(2);
        addCard("Mountain", ai); addCard("Mountain", ai); addCard("Mountain", ai); addCard("Plains", ai); addCard("Swamp", ai); // {2}{R}{W}{B}
        addCard("Forest", human); addCard("Island", human); // nothing but a couple of lands: no creature to sacrifice
        addCard("Serra Angel", rival);
        addCard("Wurmcoil Engine", rival);
        final SpellAbility cast = addCardToZone("Negan, the Cold-Blooded", ai, ZoneType.Hand).getFirstSpellAbility();
        cast.setActivatingPlayer(ai);
        AssertJUnit.assertTrue("Negan could not be cast in the regression setup", ComputerUtil.playStack(cast, ai, game));
        game.getStack().resolveStack();
        game.getAction().checkStateEffects(true);
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertFalse("setup: the enter trigger of Negan never reached the stack", game.getStack().isEmpty());
        final SpellAbility trigger = game.getStack().peekAbility();
        final Player aimed = trigger.getTargets() == null ? null : trigger.getTargets().getFirstTargetedPlayer();
        AssertJUnit.assertNotNull("Negan's trigger has no player as its target", aimed);
        AssertJUnit.assertEquals("Negan's trigger went at " + aimed + ", the player with nothing but lands, instead of the one with creatures",
                rival, aimed);
    }

    /** Every target the Flat Monte Carlo target selector offers for the ability, one after the other. */
    private static List<Card> targetsOffered(final SpellAbility sa) {
        final PossibleTargetSelector selector = new PossibleTargetSelector(sa, sa, 0);
        final List<Card> offered = new ArrayList<>();
        while (selector.selectNextTargets()) {
            offered.add(sa.getTargets().getFirstTargetedCard());
        }
        return offered;
    }

    /** Issue #9808: Repurposing Bay sacrificed a 0 mana permanent with no artifact of mana value 1 in the library. */
    @Test
    public void repurposingBaySacrificesTheArtifactThatHasAnUpgrade() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bay = addCard("Repurposing Bay", ai);
        final Card thopter = addCard("Ornithopter", ai);
        final Card stone = addCard("Mind Stone", ai);
        addCardToZone("Worn Powerstone", ai, ZoneType.Library); // mana value 3: only Mind Stone leads to it
        addCards("Island", 3, ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility upgrade = firstActivatedAbility(bay, ai);
        AssertJUnit.assertTrue(forge.ai.ability.ChangeZoneAi.planSacAndUpgrade(ai, upgrade));
        final forge.game.card.CardCollection options = new forge.game.card.CardCollection();
        options.add(thopter);
        options.add(stone);
        AssertJUnit.assertSame(stone, ComputerUtil.getCardPreference(ai, bay, "SacCost", options, upgrade));
    }

    /** Issue #9808: with no upgrade for anything it could sacrifice, the AI does not activate, by discovery either. */
    @Test
    public void repurposingBayIsNotActivatedWithoutAnUpgrade() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card bay = addCard("Repurposing Bay", ai);
        addCard("Ornithopter", ai);
        addCardToZone("Worn Powerstone", ai, ZoneType.Library);
        addCards("Island", 3, ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility upgrade = firstActivatedAbility(bay, ai);
        final AiController controller = ((PlayerControllerAi) ai.getController()).getAi();
        AssertJUnit.assertFalse(controller.isLegalDiscovery(upgrade, AiPlayDecision.CantPlayAi));
    }

    /** Spawning Pod uses SacAndUpgrade with a Type$ and no ChangeType$: the planner must read it, not crash. */
    @Test
    public void spawningPodIsPlannedFromItsType() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card pod = addCard("Spawning Pod", ai);
        addCard("Llanowar Elves", ai);
        addCardToZone("Runeclaw Bear", ai, ZoneType.Library); // mana value 2, one more than the Elves
        addCards("Forest", 1, ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertTrue(forge.ai.ability.ChangeZoneAi.planSacAndUpgrade(ai, firstActivatedAbility(pod, ai)));
    }

    /** Enigmatic Incarnation sacrifices an enchantment: its AI preference has to name what its cost accepts. */
    @Test
    public void enigmaticIncarnationPlansToSacrificeAnotherEnchantment() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card incarnation = addCard("Enigmatic Incarnation", ai);
        final Card library = addCard("Sylvan Library", ai); // mana value 2
        addCardToZone("Centaur Courser", ai, ZoneType.Library); // mana value 3
        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility search = forge.game.ability.AbilityFactory.getAbility(incarnation.getSVar("TrigSearch"), incarnation);
        search.setActivatingPlayer(ai);
        AssertJUnit.assertTrue(forge.ai.ability.ChangeZoneAi.planSacAndUpgrade(ai, search));
        final forge.game.card.CardCollection options = new forge.game.card.CardCollection();
        options.add(library);
        AssertJUnit.assertSame(library, ComputerUtil.getCardPreference(ai, incarnation, "SacCost", options, search));
    }

    /** Report: Nylea, Keen-Eyed revealed the same noncreature card again and again. Flooded, the AI bins a land. */
    @Test
    public void nyleaKeenEyedBinsALandItDoesNotNeed() {
        final Player ai = resolveNyleaOnAForest(6);

        AssertJUnit.assertEquals(1, ai.getCardsIn(ZoneType.Graveyard).size());
        AssertJUnit.assertEquals(5, ai.getCardsIn(ZoneType.Library).size());
    }

    /** Short of lands the AI keeps the land, and then does not pay to reveal it again. */
    @Test
    public void nyleaKeenEyedKeepsANeededLandAndDoesNotRevealItAgain() {
        final Player ai = resolveNyleaOnAForest(3);

        AssertJUnit.assertTrue(ai.getCardsIn(ZoneType.Graveyard).isEmpty());
        final Card nylea = findCardWithName(ai.getGame(), "Nylea, Keen-Eyed");
        AssertJUnit.assertTrue(forge.ai.ability.DigAi.isPayingToSeeKeptCard(ai, firstActivatedAbility(nylea, ai)));
    }

    /** A simulation copy knows the kept card too, and the rollouts' re-deal of hidden cards leaves it on top. */
    @Test
    public void nyleaKeptCardIsKnownInASimulationCopy() {
        final Player ai = resolveNyleaOnAForest(3);
        // something else under it, so that a re-deal has cards to swap with
        for (int i = 0; i < 6; i++) {
            ai.getZone(ZoneType.Library).add(createCard("Runeclaw Bear", ai));
        }

        final forge.ai.simulation.GameCopier copier = new forge.ai.simulation.GameCopier(ai.getGame());
        final Game copy = copier.makeCopy();
        final Player simAi = copier.find(ai);
        AssertJUnit.assertTrue(simAi.isKnownTopCardStillOnTop());

        for (int seed = 0; seed < 20; seed++) {
            forge.ai.simulation.HiddenInfoShuffler.shuffle(copy, copier, ai, new java.util.Random(seed));
            AssertJUnit.assertTrue(simAi.isKnownTopCardStillOnTop());
        }
    }

    /** After a shuffle the card is no longer known to be on top, even if it happens to be there. */
    @Test
    public void nyleaKeptCardIsForgottenOnShuffle() {
        final Player ai = resolveNyleaOnAForest(3);
        AssertJUnit.assertTrue(ai.isKnownTopCardStillOnTop());

        ai.shuffle(null);

        AssertJUnit.assertFalse(ai.isKnownTopCardStillOnTop());
    }

    /** A rearrangement moves the same object within the library: it is forgotten even if it ends up on top again. */
    @Test
    public void nyleaKeptCardIsForgottenWhenTheLibraryIsRearranged() {
        final Player ai = resolveNyleaOnAForest(3);
        final Card kept = ai.getCardsIn(ZoneType.Library).get(0);

        ai.getGame().getAction().moveToLibrary(kept, 0, null);

        AssertJUnit.assertSame(kept, ai.getCardsIn(ZoneType.Library).get(0));
        AssertJUnit.assertFalse(ai.isKnownTopCardStillOnTop());
    }

    /** Moving some other card within the library tells nothing new about the kept one. */
    @Test
    public void nyleaKeptCardIsStillKnownWhenAnotherCardMoves() {
        final Player ai = resolveNyleaOnAForest(3);

        ai.getGame().getAction().moveToBottomOfLibrary(ai.getCardsIn(ZoneType.Library).get(1), null);

        AssertJUnit.assertTrue(ai.isKnownTopCardStillOnTop());
    }

    private Player resolveNyleaOnAForest(final int landsInPlay) {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card nylea = addCard("Nylea, Keen-Eyed", ai);
        addCards("Forest", landsInPlay, ai);
        for (int i = 0; i < 6; i++) {
            addCardToZone("Forest", ai, ZoneType.Library);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility reveal = firstActivatedAbility(nylea, ai);
        reveal.setActivatingPlayer(ai);
        forge.game.ability.AbilityUtils.resolve(reveal);
        return ai;
    }

    private static SpellAbility firstActivatedAbility(final Card card, final Player activator) {
        for (final SpellAbility sa : card.getSpellAbilities()) {
            if (sa.isActivatedAbility() && !sa.isManaAbility()) {
                sa.setActivatingPlayer(activator);
                return sa;
            }
        }
        throw new IllegalStateException("no activated ability on " + card);
    }

    /**
     * Report: the AI (Experimental profile) sacrificed Armor Thrull to put a counter on the sacrificed Armor Thrull, which
     * fizzled. It had three Thrulls: the similar-target skipper keeps the first Thrull and drops the others, so when the first
     * one was the host the only Thrull offered was the one being sacrificed.
     */
    @Test
    public void armorThrullNeverTargetsItselfWhenItIsSacrificed() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Armor Thrull", ai);
        addCard("Armor Thrull", ai);
        addCard("Armor Thrull", ai);
        final Card bears = addCard("Grizzly Bears", ai);
        final List<Card> offered = targetsOffered(firstActivatedAbility(host, ai));
        AssertJUnit.assertFalse("the sacrificed Armor Thrull is offered as its own target: " + offered, offered.contains(host));
        AssertJUnit.assertTrue("Grizzly Bears is not offered as a target: " + offered, offered.contains(bears));
    }

    @Test
    public void armorThrullStillTargetsAnotherThrull() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Armor Thrull", ai);
        final Card other = addCard("Armor Thrull", ai);
        final List<Card> offered = targetsOffered(firstActivatedAbility(host, ai));
        AssertJUnit.assertEquals("only the other Thrull is a target: " + offered, 1, offered.size());
        AssertJUnit.assertSame(other, offered.get(0));
    }

    @Test
    public void loneArmorThrullHasNothingToTarget() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Armor Thrull", ai);
        AssertJUnit.assertTrue("a lone Thrull only has itself to target", targetsOffered(firstActivatedAbility(host, ai)).isEmpty());
    }

    @Test
    public void abilityWithoutSacrificeCostMayTargetItsHost() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card host = addCard("Master Decoy", ai); // {W},{T}: tap target creature
        AssertJUnit.assertTrue("an ability that does not sacrifice its host may still target it",
                targetsOffered(firstActivatedAbility(host, ai)).contains(host));
    }

    /**
     * Report: the AI repeatedly tapped Glissa Sunseeker to destroy artifacts with a non-zero mana value without any mana in
     * its pool, so nothing happened. The script is AI:RemoveDeck:All, which left the play to Flat Monte Carlo's discovery.
     */
    @Test
    public void glissaSunseekerIsNotDiscoveredWithoutMatchingUnspentMana() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card glissa = addCard("Glissa Sunseeker", ai);
        glissa.setSickness(false);
        final Card icy = addCard("Icy Manipulator", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility destroy = firstActivatedAbility(glissa, ai);
        destroy.getTargets().add(icy);
        final AiController controller = ((PlayerControllerAi) ai.getController()).getAi();
        AssertJUnit.assertFalse("an empty pool cannot destroy a permanent of mana value 4",
                controller.isLegalDiscovery(destroy, AiPlayDecision.ConditionsNotMet));
    }

    /** An empty pool matches mana value 0: the Mox is a legal discovery, and the aim is the Mox, not the Icy Manipulator. */
    @Test
    public void glissaSunseekerIsDiscoveredWhenUnspentManaMatches() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card glissa = addCard("Glissa Sunseeker", ai);
        glissa.setSickness(false);
        addCard("Icy Manipulator", opp);
        final Card mox = addCard("Mox Pearl", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility destroy = firstActivatedAbility(glissa, ai);
        final AiController controller = ((PlayerControllerAi) ai.getController()).getAi();
        AssertJUnit.assertTrue("an empty pool destroys a permanent of mana value 0",
                controller.isLegalDiscovery(destroy, AiPlayDecision.ConditionsNotMet));
        AssertJUnit.assertSame(mox, destroy.getTargets().getFirstTargetedCard());
    }

    /** Darksteel Relic matches an empty pool but is indestructible: nothing would happen, so Glissa stays untapped. */
    @Test
    public void glissaSunseekerIsNotDiscoveredForAnIndestructibleArtifact() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card glissa = addCard("Glissa Sunseeker", ai);
        glissa.setSickness(false);
        addCard("Darksteel Relic", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility destroy = firstActivatedAbility(glissa, ai);
        final AiController controller = ((PlayerControllerAi) ai.getController()).getAi();
        AssertJUnit.assertFalse("an indestructible artifact cannot be destroyed",
                controller.isLegalDiscovery(destroy, AiPlayDecision.ConditionsNotMet));
    }

    /** Tormod's Crypt matches an empty pool, but its controller can sacrifice it in response, for free. */
    @Test
    public void glissaSunseekerIsNotDiscoveredForASacrificableArtifact() {
        final Game game = initAndCreateGame();
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card glissa = addCard("Glissa Sunseeker", ai);
        glissa.setSickness(false);
        addCard("Tormod's Crypt", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        final SpellAbility destroy = firstActivatedAbility(glissa, ai);
        final AiController controller = ((PlayerControllerAi) ai.getController()).getAi();
        AssertJUnit.assertFalse("the artifact can be sacrificed in response",
                controller.isLegalDiscovery(destroy, AiPlayDecision.ConditionsNotMet));
    }

    /** The same report, through the AI's own choice of what to play. */
    @Test
    public void glissaSunseekerIsNotActivatedWithoutMatchingUnspentMana() {
        final Game game = initAndCreateGame();
        game.AI_FLAT_MONTE_CARLO = true;
        final Player opp = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card glissa = addCard("Glissa Sunseeker", ai);
        glissa.setSickness(false);
        addCard("Icy Manipulator", opp);
        fillLibrary(ai, 20); // rollouts must not deck anyone
        fillLibrary(opp, 20);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        final List<SpellAbility> plays = ((PlayerControllerAi) ai.getController()).getAi().chooseSpellAbilityToPlay();
        AssertJUnit.assertTrue("Glissa Sunseeker is tapped for nothing: " + plays,
                plays == null || plays.stream().noneMatch(sa -> glissa.equals(sa.getHostCard())));
    }

    @Test
    public void flatMcAttackSafetyIncludesSharedTeamBlockers() {
        final Game game = initAndCreateThreePlayerGame();
        game.getRules().addAppliedVariant(forge.game.GameType.TwoHeadedGiant);
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Player opponentTeammate = game.getPlayers().get(2);
        ai.setTeam(1);
        opponent.setTeam(2);
        opponentTeammate.setTeam(2);

        final Card attacker = addCard("Grizzly Bears", ai);
        addCard("Deadly Recluse", opponentTeammate);
        final AiController controller = new AiController(ai, game);
        AssertJUnit.assertFalse("a creature controlled by the defending player's teammate can kill the attacker",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));
    }

    @Test
    public void flatMcAttackSafetyDoesNotTreatPreventedTrampleDamageAsLethal() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Colossal Dreadmaw", ai);
        attacker.setCounters(CounterEnumType.P1P1, 14); // 20/20 trample
        final Card blocker = addCard("Deadly Recluse", opponent); // kills the trampler, leaving eighteen trample damage
        addCard("Glacial Chasm", opponent); // prevents all damage to the defending player
        opponent.setLife(18, null);
        game.getAction().checkStateEffects(true);
        final Combat combat = new Combat(ai);
        combat.addAttacker(attacker, opponent);
        combat.addBlocker(attacker, blocker);
        AssertJUnit.assertEquals("the raw trample damage is lethal before prevention", 18,
                AiAttackController.blockedTramplerDamage(attacker, List.of(blocker), combat));

        final AiController controller = new AiController(ai, game);
        AssertJUnit.assertFalse("prevented combat damage cannot make the attack lethal",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));
    }

    @Test
    public void flatMcAttackSafetyAppliesBlockLimitToTheWholeDefendingTeam() {
        final Game game = initAndCreateThreePlayerGame();
        game.getRules().addAppliedVariant(forge.game.GameType.TwoHeadedGiant);
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Player opponentTeammate = game.getPlayers().get(2);
        ai.setTeam(1);
        opponent.setTeam(2);
        opponentTeammate.setTeam(2);

        final Card attacker = addCard("Craw Wurm", ai); // 6/4: either 3/3 alone cannot kill it, both together can
        addCard("Hill Giant", opponent);
        addCard("Hill Giant", opponentTeammate);
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        AssertJUnit.assertFalse("both teammates' creatures can gang block and kill the attacker",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));

        addCard("Dueling Grounds", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("only one creature of the whole team can block",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));

        addCard("Deadly Recluse", opponentTeammate);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertFalse("one of the legal single blocks kills the attacker",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));
    }

    @Test
    public void flatMcAttackSafetyIgnoresBlocksThatBreakGroupRestrictions() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Grizzly Bears", ai);
        addCard("Mogg Flunkies", opponent); // 3/3, can't attack or block alone
        addCard("Wall of Wood", opponent); // 0/3
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        AssertJUnit.assertFalse("the Flunkies can block together with the Wall",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));

        addCard("Dueling Grounds", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the Flunkies would have to block alone",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));
    }

    @Test
    public void flatMcAttackSafetyLeavesLuredBlockersOutOfOtherAttacks() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Grizzly Bears", ai);
        final Card lure = addCard("Prized Unicorn", ai); // all creatures able to block it do so
        addCard("Hill Giant", opponent);
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        AssertJUnit.assertFalse("without the Unicorn the Giant is free to block",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));

        attack.addAttacker(lure, opponent);
        AssertJUnit.assertTrue("the Giant has to block the Unicorn",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyKeepsOneBlockerForAnAttackerThatMustBeBlocked() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Craw Wurm", ai); // 6/4: it takes two Giants to kill it
        final Card brute = addCard("Inescapable Brute", ai); // must be blocked if able
        addCard("Hill Giant", opponent);
        addCard("Hill Giant", opponent);
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        attack.addAttacker(brute, opponent);
        AssertJUnit.assertTrue("one Giant has to block the Brute, leaving only one for the Wurm",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));

        addCard("Hill Giant", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertFalse("a third Giant lets two block the Wurm",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyTriesOtherWaysOfMeetingBlockRequirements() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Wind Drake", ai); // 2/2 flyer
        final Card brute = addCard("Inescapable Brute", ai); // must be blocked if able
        final Card angel = addCard("Serra Angel", ai);
        angel.addHiddenExtrinsicKeywords(game.getNextTimestamp(), 0, List.of("CARDNAME must be blocked if able."));
        // the Spiders come first: giving one to the Brute must not be the only thing tried
        addCard("Giant Spider", opponent);
        addCard("Giant Spider", opponent);
        addCard("Hill Giant", opponent);
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        attack.addAttacker(brute, opponent);
        attack.addAttacker(angel, opponent);
        AssertJUnit.assertFalse("the Giant takes the Brute and one Spider the Angel, so the other can block the Drake",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyCountsStandInsAgainstTheTeamBlockLimit() {
        final Game game = initAndCreateThreePlayerGame();
        game.getRules().addAppliedVariant(forge.game.GameType.TwoHeadedGiant);
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Player opponentTeammate = game.getPlayers().get(2);
        ai.setTeam(1);
        opponent.setTeam(2);
        opponentTeammate.setTeam(2);

        final Card attacker = addCard("Grizzly Bears", ai);
        final Card brute = addCard("Inescapable Brute", ai); // must be blocked if able
        addCard("Deadly Recluse", opponent);
        addCard("Hill Giant", opponentTeammate);
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        attack.addAttacker(brute, opponent);
        AssertJUnit.assertFalse("one teammate's creature takes the Brute, the other's blocks the Bears",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));

        addCard("Dueling Grounds", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the team's only block has to go to the Brute",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyLetsStandInsSatisfyGroupRestrictions() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Grizzly Bears", ai);
        final Card brute = addCard("Inescapable Brute", ai); // must be blocked if able
        addCard("Mogg Flunkies", opponent); // 3/3, can't attack or block alone
        addCard("Wall of Wood", opponent); // 0/3
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        attack.addAttacker(brute, opponent);
        AssertJUnit.assertFalse("the Wall takes the Brute, so the Flunkies are not alone in blocking the Bears",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyGivesTheOnlyBlockToTheLure() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Wind Drake", ai); // 2/2 flyer
        final Card lure = addCard("Prized Unicorn", ai); // all creatures able to block it do so
        addCard("Hill Giant", opponent); // can block the Unicorn only
        addCard("Cloud Djinn", opponent); // can block only flyers
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        attack.addAttacker(lure, opponent);
        AssertJUnit.assertFalse("the Djinn blocks the Drake while the Giant blocks the Unicorn",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));

        addCard("Dueling Grounds", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the only block has to be the Giant on the Unicorn",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyLuresOnlyTheCreaturesNamed() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Grizzly Bears", ai);
        final Card lure = addCard("Talruum Piper", ai); // all creatures with flying able to block it do so
        addCard("Wind Drake", opponent);
        addCard("Deadly Recluse", opponent); // no flying
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        final Combat attack = new Combat(ai);
        attack.addAttacker(lure, opponent);
        AssertJUnit.assertFalse("the Recluse is free to block the Bears",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));

        addCard("Dueling Grounds", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the only block has to be the Drake on the Piper",
                controller.safeAgainstEveryBlock(attacker, opponent, attack));
    }

    @Test
    public void flatMcAttackSafetyHonorsTheAttackersOwnBlockRequirement() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Talruum Piper", ai); // 3/3, all creatures with flying able to block it do so
        addCard("Wind Drake", opponent); // 2/2 flyer
        addCard("Deadly Recluse", opponent); // reach and deathtouch, no flying
        game.getAction().checkStateEffects(true);
        final AiController controller = new AiController(ai, game);
        AssertJUnit.assertFalse("the Recluse can block along with the Drake",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));

        addCard("Dueling Grounds", opponent);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertTrue("the only block has to be the Drake",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));
    }

    @Test
    public void flatMcAttackSafetyKeepsRequiredBlocksWhenManyBlockersAreAvailable() {
        final Game game = initAndCreateGame();
        final Player opponent = game.getPlayers().get(0);
        final Player ai = game.getPlayers().get(1);
        final Card attacker = addCard("Talruum Piper", ai); // flying creatures able to block it must do so
        addCard("Wind Drake", opponent); // the required flying blocker cannot kill the Piper
        for (int i = 0; i < 12; i++) {
            addCard("Deadly Recluse", opponent); // each can kill the Piper, but none satisfies its flying requirement
        }
        addCard("Dueling Grounds", opponent); // only one creature can block each combat
        game.getAction().checkStateEffects(true);

        final AiController controller = new AiController(ai, game);
        AssertJUnit.assertTrue("the search must not fall back to requirement-blind blocks after exceeding its old assignment estimate",
                controller.safeAgainstEveryBlock(attacker, opponent, new Combat(ai)));
    }

    /** The draw mode of Rise of the Deathbringer with its Charm as parent, as it is looked at when a mode is chosen. */
    private static AbilitySub riseDrawMode(final Ctx c, final Card rise) {
        final SpellAbility charm = rise.getFirstSpellAbility();
        charm.setActivatingPlayer(c.ai);
        final AbilitySub draw = (AbilitySub) forge.game.ability.AbilityFactory.getAbility(rise, "DBDraw");
        draw.setParent(charm);
        draw.setActivatingPlayer(c.ai);
        return draw;
    }

    @Test
    public void riseOfTheDeathbringerDrawModeIsAcceptableWhenTheAiCanDraw() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        c.lib("Plains", 20, c.ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, c.ai);
        c.bf("Swamp", 5, c.ai);
        c.bf("Grizzly Bears", c.ai);
        final Card rise = c.hand("Rise of the Deathbringer", c.ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertTrue("setup: the AI can draw", c.ai.canDraw());
        final AbilitySub draw = riseDrawMode(c, rise);
        AssertJUnit.assertTrue(SpellApiToAi.Converter.get(draw).chkDrawbackWithSubs(c.ai, draw).willingToPlay());
    }

    @Test
    public void riseOfTheDeathbringerDrawModeIsNotChosenWhenADrawRestrictionStopsTheAiFromDrawing() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        c.lib("Plains", 20, c.ai);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, c.ai);
        c.bf("Spirit of the Labyrinth", c.opp); // each player can't draw more than one card each turn
        c.bf("Swamp", 5, c.ai);
        c.bf("Grizzly Bears", c.ai);
        final Card rise = c.hand("Rise of the Deathbringer", c.ai);
        game.getAction().checkStateEffects(true);
        c.ai.drawCards(1); // the turn's one draw is used up
        AssertJUnit.assertFalse("setup: the AI cannot draw", c.ai.canDraw());

        final AbilitySub draw = riseDrawMode(c, rise);
        AssertJUnit.assertFalse(SpellApiToAi.Converter.get(draw).chkDrawbackWithSubs(c.ai, draw).willingToPlay());
    }

    @Test
    public void saveFromRemovalIgnoresATargetLeftOnTheAbility() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, c.ai);
        final Card left = c.bf("Grizzly Bears", c.ai);
        final Card threatened = c.bf("Grizzly Bears", c.ai);
        final Card oppBears = c.bf("Grizzly Bears", c.opp);
        game.getAction().checkStateEffects(true);

        // up to two creatures of the AI, total mana value 2 or less: the creature already chosen (mana value 2) leaves no
        // room for another one, so canTarget() refuses the threatened one for as long as the old target stays chosen
        final SpellAbility save = forge.game.ability.AbilityFactory.getAbility("AB$ Pump | Cost$ 0 | ValidTgts$ Creature.YouCtrl"
                + " | TargetMin$ 0 | TargetMax$ 2 | MaxTotalTargetCMC$ 2 | KW$ Indestructible", left);
        save.setActivatingPlayer(c.ai);
        save.getTargets().add(left);

        final SpellAbility kill = forge.game.ability.AbilityFactory.getAbility("AB$ Destroy | Cost$ 0 | ValidTgts$ Creature", oppBears);
        kill.getTargets().add(threatened);
        kill.setActivatingPlayer(c.opp);
        game.getStack().add(kill);
        AssertJUnit.assertFalse("setup: the destroy ability is on the stack", game.getStack().isEmpty());
        AssertJUnit.assertTrue("setup: the creature is threatened",
                ComputerUtil.predictThreatenedObjects(c.ai, save, true).contains(threatened));

        final AiAbilityDecision decision = ComputerUtilCard.canPumpAgainstRemoval(c.ai, save);

        AssertJUnit.assertTrue("the threatened creature is saved", decision.willingToPlay());
        AssertJUnit.assertTrue(save.getTargets().contains(threatened));
        AssertJUnit.assertFalse("the target left over is gone", save.getTargets().contains(left));
    }

    /** What the AI makes of the Loam in hand right now: the play decision, whether it can be played and paid, hand size. */
    private static String whyNotLoam(final Ctx c) {
        Card card = null;
        for (final Card k : c.ai.getCardsIn(ZoneType.Hand)) {
            if (k.getName().equals("Life from the Loam")) {
                card = k;
                break;
            }
        }
        if (card == null) {
            return "Loam not in hand";
        }
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(c.ai);
        sa.resetTargets();
        return "decision=" + c.controller().canPlaySa(sa) + ", api=" + SpellApiToAi.Converter.get(sa).canPlayWithSubs(c.ai, sa).decision()
                + ", failedBefore=" + c.controller().hasFailedToCast(sa) + ", canPlay=" + sa.canPlay()
                + ", hand=" + c.ai.getCardsIn(ZoneType.Hand).size() + ", maxHand=" + c.ai.getMaxHandSize()
                + ", phase=" + c.ai.getGame().getPhaseHandler().getPhase()
                + ", targets=" + sa.getTargets();
    }

    /**
     * The Gitrog Monster + Life from the Loam, the deck of the reported "Waiting for The Gitrog Monster..." freeze: a land
     * that reaches the graveyard draws a card, the draw is dredged (Loam comes back), the AI casts Loam again, and so on.
     * Each cycle is driven through the real engine (draw replacement, triggers, the AI's own play decision) and has to end:
     * the stack must empty, and a Loam the AI chose to cast must have a legal targeting (the "no legal targets" line in
     * the report).
     */
    private void gitrogLoamCycles(final int librarySize, final int cycles, final boolean loamComesBack) {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        // Main 2: ChangeZoneAi does not return cards from the graveyard to the hand before it with more than one card in hand
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, c.ai);
        c.bf("The Gitrog Monster", c.ai);
        c.bf("Forest", 3, c.ai);
        c.gy("Life from the Loam", c.ai);
        c.gy("Forest", c.ai);
        c.lib("Forest", librarySize, c.ai);
        game.getAction().checkStateEffects(true);

        final StringBuilder log = new StringBuilder();
        int loamCasts = 0;
        for (int cycle = 0; cycle < cycles; cycle++) {
            final int libBefore = c.ai.getCardsIn(ZoneType.Library).size();
            c.ai.drawCards(1);
            int steps = 0;
            for (; steps < 200; steps++) {
                game.getStack().addAllTriggeredAbilitiesToStack();
                if (game.getStack().isEmpty()) { break; }
                game.getStack().resolveStack();
                game.getAction().checkStateEffects(true);
            }
            log.append("\n cycle ").append(cycle).append(": library ").append(libBefore).append("->")
                    .append(c.ai.getCardsIn(ZoneType.Library).size()).append(", stack steps ").append(steps)
                    .append(", Loam in hand ").append(c.ai.getCardsIn(ZoneType.Hand).anyMatch(k -> k.getName().equals("Life from the Loam")))
                    .append(", graveyard ").append(c.ai.getCardsIn(ZoneType.Graveyard).size());
            AssertJUnit.assertTrue("the stack never emptied: a draw / dredge / Gitrog loop" + log, steps < 200);

            // a land in hand is played before any spell is looked at (and the play comes back alone), and the AI does not
            // return cards to a full hand: the lands the draws and Loam put there are not what this test is about
            for (final Card k : new ArrayList<>(c.ai.getCardsIn(ZoneType.Hand))) {
                if (k.isLand()) {
                    game.getAction().moveTo(ZoneType.Exile, k, null, AbilityKey.newMap());
                }
            }
            final SpellAbility loam = c.playOf("Life from the Loam");
            if (loam == null) {
                log.append(" | no Loam play: ").append(whyNotLoam(c)).append(", plays=").append(c.plays());
            }
            if (loam != null) {
                AssertJUnit.assertTrue("the AI chose Loam but its targeting is not legal (the 'no legal targets' line)" + log
                        + "\n targets: " + loam.getTargets(), game.getStack().hasLegalTargeting(loam));
                AssertJUnit.assertTrue("Loam could not be put on the stack" + log, ComputerUtil.playStack(loam, c.ai, game));
                int loamSteps = 0;
                for (; loamSteps < 200 && !(game.getStack().isEmpty()); loamSteps++) {
                    game.getStack().resolveStack();
                    game.getAction().checkStateEffects(true);
                    game.getStack().addAllTriggeredAbilitiesToStack();
                }
                AssertJUnit.assertTrue("the stack never emptied after Loam" + log, game.getStack().isEmpty());
                loamCasts++;
                log.append(" | Loam cast");
            }
            // untap for the next cycle and get rid of the extra lands in hand (the AI does not return cards to a full hand)
            for (final Card k : c.ai.getCardsIn(ZoneType.Battlefield)) { k.setTapped(false); }
            if (c.ai.getCardsIn(ZoneType.Graveyard).anyMatch(k -> k.getName().equals("Life from the Loam")) == false
                    && c.ai.getCardsIn(ZoneType.Hand).anyMatch(k -> k.getName().equals("Life from the Loam")) == false) {
                break; // Loam is gone: nothing left to dredge
            }
        }
        System.out.println("gitrogLoamCycles(library=" + librarySize + "): Loam cast " + loamCasts + " times" + log);
        // the AI has the mana and lands in the graveyard to return: a run in which it never casts Loam proves nothing
        // with a library too short to dredge the AI draws instead and Loam never comes back to the hand
        AssertJUnit.assertTrue("the AI never cast Life from the Loam, so the cycle was not exercised" + log, !loamComesBack || loamCasts > 0);
    }

    @Test(timeOut = 180000)
    public void gitrogMonsterWithLifeFromTheLoamBigLibraryTerminates() { gitrogLoamCycles(30, 12, true); }

    @Test(timeOut = 180000)
    public void gitrogMonsterWithLifeFromTheLoamLibraryAtTheDredgeCutoffTerminates() { gitrogLoamCycles(9, 12, true); }

    @Test(timeOut = 180000)
    public void gitrogMonsterWithLifeFromTheLoamShortLibraryTerminates() { gitrogLoamCycles(5, 12, false); }

    /**
     * "AI looped too much with: [Return up to three target land cards ...]": a play that could not be put on the stack
     * (the AI noted the failed cast) must not be handed back by chooseSpellAbilityToPlay again in the same turn, whichever
     * way the play is chosen, or the priority loop asks again 999 times.
     */
    @Test(timeOut = 120000)
    public void aFailedCastIsNeverChosenAgainThisTurn() {
        final Game game = initAndCreateGame();
        final Ctx c = new Ctx(game);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, c.ai);
        c.bf("Forest", 3, c.ai);
        c.bf("The Gitrog Monster", c.ai);
        c.gy("Forest", c.ai);
        c.gy("Swamp", c.ai);
        c.gy("Forest", c.ai); // "up to three": with fewer lands than that to return the AI holds Loam back (ChangeZoneAi.isPreferredTarget)
        c.lib("Forest", 20, c.ai);
        final Card loam = c.hand("Life from the Loam", c.ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNotNull("setup: before any failure the AI must want to cast Life from the Loam: " + whyNotLoam(c), c.playOf("Life from the Loam"));
        final SpellAbility sa = loam.getFirstSpellAbility();
        sa.setActivatingPlayer(c.ai);
        c.controller().noteFailedCast(AiController.castKey(sa));
        for (int i = 0; i < 5; i++) {
            AssertJUnit.assertNull("Life from the Loam was chosen again after its cast failed this turn", c.playOf("Life from the Loam"));
        }
    }

    /** Builds a game with an opposing Drannith Magistrate and a lethal Lightning Bolt in the AI's hand. */
    private Game magistrateGame(final boolean fullSimulation) {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        ai.setTeam(0);
        opponent.setTeam(1);
        final AiController brain = ((PlayerControllerAi) ai.getController()).getAi();
        if (fullSimulation) {
            brain.setUseSimulation(AIOption.USE_FULL_SIMULATION);
        } else {
            game.AI_FLAT_MONTE_CARLO = true;
            brain.setFlatMonteCarloOverride(true);
        }
        opponent.setLife(3, null);
        addCard("Drannith Magistrate", opponent);
        addCard("Mountain", ai);
        addCardToZone("Lightning Bolt", ai, ZoneType.Hand);
        for (int i = 0; i < 10; i++) {
            addCardToZone("Mountain", ai, ZoneType.Library);
            addCardToZone("Plains", opponent, ZoneType.Library);
        }
        game.getAction().checkStateEffects(true);
        return game;
    }

    /** The first spell of the named card in the given zone of the AI, with the AI as its caster. */
    private static SpellAbility magistrateSpell(final Player ai, final ZoneType zone) {
        final SpellAbility sa = ai.getCardsIn(zone).stream().filter(k -> k.getName().equals("Lightning Bolt"))
                .findFirst().get().getFirstSpellAbility();
        sa.setActivatingPlayer(ai);
        return sa;
    }

    /** Magistrate allows a spell from hand and forbids one from the graveyard. */
    @Test(timeOut = 120000)
    public void drannithMagistrateRestrictsOnlySpellsFromOutsideTheHand() {
        final Game game = magistrateGame(false);
        final Player ai = game.getPlayers().get(1);
        addCardToZone("Lightning Bolt", ai, ZoneType.Graveyard);

        AssertJUnit.assertTrue(ComputerUtilAbility.checkRestrictions(magistrateSpell(ai, ZoneType.Hand), ai));
        AssertJUnit.assertFalse(ComputerUtilAbility.checkRestrictions(magistrateSpell(ai, ZoneType.Graveyard), ai));
    }

    /** The checks behind Monte Carlo's extra candidates accept a spell in hand under Magistrate. */
    @Test(timeOut = 120000)
    public void drannithMagistrateLeavesHandSpellADiscoveryCandidate() {
        final Game game = magistrateGame(false);
        final Player ai = game.getPlayers().get(1);
        final SpellAbility spell = magistrateSpell(ai, ZoneType.Hand);

        AssertJUnit.assertNull(forge.ai.simulation.LegalityGuard.problem(ai, spell));
        AssertJUnit.assertTrue(((PlayerControllerAi) ai.getController()).getAi().isStillCastable(spell));
    }

    /** The Monte Carlo AI casts a lethal spell from hand under Magistrate. */
    @Test(timeOut = 120000)
    public void drannithMagistrateMonteCarloAiCastsFromHand() {
        final Game game = magistrateGame(false);
        playUntilNextTurn(game);
        AssertJUnit.assertEquals(0, countCardsWithName(game, "Lightning Bolt", ZoneType.Hand));
    }

    /** The full simulation AI casts a lethal spell from hand under Magistrate. */
    @Test(timeOut = 120000)
    public void drannithMagistrateSimulationAiCastsFromHand() {
        final Game game = magistrateGame(true);
        playUntilNextTurn(game);
        AssertJUnit.assertEquals(0, countCardsWithName(game, "Lightning Bolt", ZoneType.Hand));
    }

    /** Without a threat Akiri keeps the mana. */
    @Test(timeOut = 120000)
    public void akiriHoldsWithoutThreat() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        equipSplitter(addCard("Runeclaw Bear", ai), ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
    }

    /** The creature chosen is the one a destroy spell targets, not the best one. */
    @Test(timeOut = 120000)
    public void akiriSavesTheTargetedCreature() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        Card bear = addCard("Runeclaw Bear", ai);
        Card dreadmaw = addCard("Colossal Dreadmaw", ai);
        equipSplitter(bear, ai);
        equipSplitter(dreadmaw, ai);
        Card murder = addCardToZone("Murder", opp, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        SpellAbility kill = murder.getFirstSpellAbility();
        kill.setActivatingPlayer(opp);
        kill.getTargets().add(bear);
        game.getStack().add(kill);

        SpellAbility save = choiceAbility(akiri, ai);
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, save));
        AssertJUnit.assertEquals(bear, choiceMade(ai, save, bear, dreadmaw));
    }

    /** A creature about to die blocking is saved as well. */
    @Test(timeOut = 120000)
    public void akiriSavesFromCombat() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        Card bear = addCard("Runeclaw Bear", ai);
        equipSplitter(bear, ai);
        Card attacker = addCard("Colossal Dreadmaw", opp);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, opp);
        game.getAction().checkStateEffects(true);
        Combat combat = new Combat(opp);
        combat.addAttacker(attacker, ai);
        combat.addBlocker(attacker, bear);
        game.getPhaseHandler().setCombat(combat);

        SpellAbility save = choiceAbility(akiri, ai);
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, save));
        AssertJUnit.assertEquals(bear, choiceMade(ai, save, bear));
    }

    /** Six lands against twelve: the opponent alone loses lands. */
    @Test(timeOut = 120000)
    public void sylexCountsExcessLands() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card sylex = addCard("Urza's Sylex", ai);
        addCards("Plains", 6, ai);
        addCards("Forest", 12, game.getPlayers().get(0));
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(sylex, ai)));
    }

    /** An even board is left alone. */
    @Test(timeOut = 120000)
    public void sylexHoldsOnEvenBoard() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card sylex = addCard("Urza's Sylex", ai);
        addCards("Plains", 6, ai);
        addCards("Forest", 6, game.getPlayers().get(0));
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(sylex, ai)));
    }

    /** What a teammate would lose counts against activating. */
    @Test(timeOut = 120000)
    public void sylexCountsAllies() {
        Game game = initAndCreateThreePlayerGame();
        Player opp = game.getPlayers().get(0);
        Player ai = game.getPlayers().get(1);
        Player ally = game.getPlayers().get(2);
        opp.setTeam(0);
        ai.setTeam(1);
        ally.setTeam(1);
        Card sylex = addCard("Urza's Sylex", ai);
        addCards("Plains", 6, ai);
        addCards("Forest", 12, opp);
        addCards("Colossal Dreadmaw", 2, ally);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(sylex, ai)));
    }

    /** Koh takes the creature with an ability, not the biggest one. */
    @Test(timeOut = 120000)
    public void kohChoosesUsableAbility() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card koh = addCard("Koh, the Face Stealer", ai);
        Card big = exiledBy("Colossal Dreadmaw", koh, ai);
        Card useful = exiledBy("Prodigal Sorcerer", koh, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility pick = choiceAbility(koh, ai);
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, pick));
        AssertJUnit.assertEquals(useful, choiceMade(ai, pick, big, useful));
    }

    /** An enters trigger gives Koh nothing. */
    @Test(timeOut = 120000)
    public void kohIgnoresEntersTrigger() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card koh = addCard("Koh, the Face Stealer", ai);
        exiledBy("Elvish Visionary", koh, ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(koh, ai)));
    }

    /** A haste warp creature is cast for its attack, but not when combat is skipped. */
    @Test(timeOut = 120000)
    public void warpHonorsSkippedCombat() {
        for (boolean skipped : new boolean[] {false, true}) {
            Game game = initAndCreateGame();
            Player ai = game.getPlayers().get(1);
            addCards("Mountain", 2, ai);
            Card mechan = addCardToZone("Red Tiger Mechan", ai, ZoneType.Hand);
            if (skipped) {
                Card blocker = addCard("Plains", ai);
                blocker.addReplacementEffect(ReplacementHandler.parseReplacement(
                        "Event$ BeginPhase | ActiveZones$ Battlefield | ValidPlayer$ You | Phase$ BeginCombat | Skip$ True",
                        blocker, true));
            }
            game.getAction().checkStateEffects(true);

            AssertJUnit.assertEquals(!skipped, choiceDecision(ai, warpCast(mechan, ai)) == AiPlayDecision.WillPlay);
        }
    }

    /** Loading Zone does nothing in the one turn it would stay. */
    @Test(timeOut = 120000)
    public void warpHoldsIdleEnchantment() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Forest", 1, ai);
        Card zone = addCardToZone("Loading Zone", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, warpCast(zone, ai)));
    }

    /** Eusocial Engineering is worth warping while a land drop is left. */
    @Test(timeOut = 120000)
    public void warpPlaysLandfallWithLandDrop() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Forest", 2, ai);
        addCardToZone("Forest", ai, ZoneType.Hand);
        Card engineering = addCardToZone("Eusocial Engineering", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, warpCast(engineering, ai)));
    }

    /** A temporary noncreature permanent adds nothing to the board score. */
    @Test(timeOut = 120000)
    public void evaluatorIgnoresWarpedEnchantment() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card zone = addCard("Loading Zone", ai);
        zone.addChangedSVars(Collections.singletonMap("EndOfTurnLeavePlay", "Warp"), game.getNextTimestamp(), 0);

        AssertJUnit.assertEquals(0, new GameStateEvaluator().evalCard(game, ai, zone));
    }

    private void equipSplitter(Card creature, Player p) {
        Card splitter = addCard("Bonesplitter", p);
        splitter.attachToEntity(creature, null);
        AssertJUnit.assertTrue(creature.isEquipped());
    }

    private Card exiledBy(String name, Card source, Player p) {
        Card card = addCardToZone(name, p, ZoneType.Exile);
        card.setExiledWith(source);
        source.addExiledCard(card);
        return card;
    }

    private static SpellAbility choiceAbility(Card card, Player p) {
        for (SpellAbility sa : card.getSpellAbilities()) {
            if (sa.isActivatedAbility() && !sa.isManaAbility()) {
                sa.setActivatingPlayer(p);
                return sa;
            }
        }
        throw new AssertionError("no ability on " + card);
    }

    private static SpellAbility warpCast(Card card, Player p) {
        for (SpellAbility sa : card.getSpellAbilities()) {
            if (sa.isWarp()) {
                sa.setActivatingPlayer(p);
                return sa;
            }
        }
        throw new AssertionError("no warp on " + card);
    }

    private static AiPlayDecision choiceDecision(Player p, SpellAbility sa) {
        return ((PlayerControllerAi) p.getController()).getAi().canPlaySa(sa);
    }

    private static Card choiceMade(Player p, SpellAbility sa, Card... options) {
        CardCollection list = new CardCollection();
        Collections.addAll(list, options);
        return p.getController().chooseSingleEntityForEffect(list, sa, "", true, null);
    }

    /** Akiri leaves a creature alone that would have no toughness without its only Equipment. */
    @Test(timeOut = 120000)
    public void akiriKeepsTheEquipmentKeepingACreatureAlive() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        Card germ = addCard("Walking Ballista", ai);
        addCard("Batterskull", ai).attachToEntity(germ, null);
        game.getAction().checkStateEffects(true);
        murderOnStack(game, germ);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
    }

    /** With two Equipment Akiri takes off the one the creature survives without. */
    @Test(timeOut = 120000)
    public void akiriUnattachesTheSafeEquipment() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        Card germ = addCard("Walking Ballista", ai);
        Card skull = addCard("Batterskull", ai);
        skull.attachToEntity(germ, null);
        equipSplitter(germ, ai);
        game.getAction().checkStateEffects(true);
        murderOnStack(game, germ);

        SpellAbility save = choiceAbility(akiri, ai);
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, save));
        Card splitter = germ.getEquippedBy().stream().filter(e -> !e.equals(skull)).findFirst().get();
        AssertJUnit.assertEquals(splitter, choiceMade(ai, save.getSubAbility(), skull, splitter));
    }

    /** Weftstalker Ardent is warped when an artifact can follow it. */
    @Test(timeOut = 120000)
    public void warpCountsATriggerOnLaterPermanents() {
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Weftstalker Ardent", "Mountain", 2, null, "Bonesplitter"));
        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, warpDecision("Weftstalker Ardent", "Mountain", 2, null, null));
        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, warpDecision("Weftstalker Ardent", "Mountain", 1, null, "Bonesplitter"));
    }

    /** Loading Zone is warped when counters are about to be put on a creature. */
    @Test(timeOut = 120000)
    public void warpCountsACounterDoubler() {
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Loading Zone", "Forest", 2, "Runeclaw Bear", "Battlegrowth"));
        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, warpDecision("Loading Zone", "Forest", 2, "Runeclaw Bear", null));
    }

    /** Exalted Sunborn is warped when a token maker can follow it. */
    @Test(timeOut = 120000)
    public void warpCountsATokenDoubler() {
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Exalted Sunborn", "Plains", 4, null, "Raise the Alarm"));
        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, warpDecision("Exalted Sunborn", "Plains", 4, null, null));
    }

    /** Memorial Team Leader is warped for its bonus when another creature can attack. */
    @Test(timeOut = 120000)
    public void warpCountsABonusForAttackers() {
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Memorial Team Leader", "Mountain", 2, "Runeclaw Bear", null));
        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, warpDecision("Memorial Team Leader", "Mountain", 2, null, null));
    }

    /** Anticausal Vestige is warped for what it does as it leaves. */
    @Test(timeOut = 120000)
    public void warpCountsALeavesTrigger() {
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Anticausal Vestige", "Wastes", 4, null, null));
    }

    private AiPlayDecision warpDecision(String name, String land, int lands, String onBattlefield, String alsoInHand) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards(land, lands, ai);
        if (onBattlefield != null) {
            addCard(onBattlefield, ai).setSickness(false);
        }
        if (alsoInHand != null) {
            addCardToZone(alsoInHand, ai, ZoneType.Hand);
        }
        Card card = addCardToZone(name, ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);
        return choiceDecision(ai, warpCast(card, ai));
    }

    private void murderOnStack(Game game, Card target) {
        Player opp = game.getPlayers().get(0);
        SpellAbility kill = addCardToZone("Murder", opp, ZoneType.Hand).getFirstSpellAbility();
        kill.setActivatingPlayer(opp);
        kill.getTargets().add(target);
        game.getStack().add(kill);
    }

    /** With power and toughness switched, Bonesplitter is what gives a 0/3 its toughness. */
    @Test(timeOut = 120000)
    public void akiriHandlesSwitchedPowerAndToughness() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        Card wall = addCard("Wall of Wood", ai);
        equipSplitter(wall, ai);
        wall.addChangedCardKeywords(Collections.singletonList("CARDNAME's power and toughness are switched"), null, false,
                game.getNextTimestamp(), null);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertEquals(2, wall.getNetToughness());
        murderOnStack(game, wall);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
        // the check leaves the Equipment where it was
        AssertJUnit.assertTrue(wall.isEquipped());
        AssertJUnit.assertEquals(2, wall.getNetToughness());
    }

    /** Sliver Weftwinder is a Sliver, so warping it gets its own granted enters ability. */
    @Test(timeOut = 120000)
    public void warpCountsAGrantedTrigger() {
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Sliver Weftwinder", "Wastes", 3, null, null));
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, warpDecision("Sliver Weftwinder", "Wastes", 5, null, "Muscle Sliver"));
    }

    /** The premise of the test above: the granted ability triggers as Weftwinder itself enters. */
    @Test(timeOut = 120000)
    public void sliverWeftwinderTriggersOnItsOwnEntry() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card weftwinder = addCardToZone("Sliver Weftwinder", ai, ZoneType.Hand);
        game.getAction().checkStateEffects(true);

        game.getAction().moveToPlay(weftwinder, null, AbilityKey.newMap());
        game.getTriggerHandler().runWaitingTriggers();
        game.getStack().addAllTriggeredAbilitiesToStack();

        AssertJUnit.assertEquals(1, game.getStack().size());
    }

    /** A bonus that only equipped creatures get is lost with the last Equipment (Kemba, Kha Enduring). */
    @Test(timeOut = 120000)
    public void akiriCountsBonusesThatNeedEquipment() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        addCard("Kemba, Kha Enduring", ai);
        Card ballista = addCard("Walking Ballista", ai);
        equipSplitter(ballista, ai);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertEquals(1, ballista.getNetToughness());
        murderOnStack(game, ballista);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
    }

    /** Deciding on Akiri does not set off state triggers. */
    @Test(timeOut = 120000)
    public void akiriDecisionRunsNoStateTriggers() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        Card bear = addCard("Runeclaw Bear", ai);
        equipSplitter(bear, ai);
        game.getAction().checkStateEffects(true);
        murderOnStack(game, bear);
        // holds only while nothing is equipped
        Card watcher = addCard("Wastes", ai);
        watcher.setSVar("Fired", "DB$ GainLife | LifeAmount$ 1");
        watcher.addTrigger(TriggerHandler.parseTrigger(
                "Mode$ Always | TriggerZones$ Battlefield | IsPresent$ Card.equipped+YouCtrl | PresentCompare$ EQ0 | Execute$ Fired",
                watcher, true));
        game.getTriggerHandler().resetActiveTriggers();

        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
    }

    /** A bonus for flyers is lost with the Equipment that grants flying (Favorable Winds). */
    @Test(timeOut = 120000)
    public void akiriCountsBonusesThatNeedAGrantedKeyword() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        addCard("Favorable Winds", ai);
        Card ballista = addCard("Walking Ballista", ai);
        addCard("Fleetfeather Sandals", ai).attachToEntity(ballista, null);
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertEquals(1, ballista.getNetToughness());
        murderOnStack(game, ballista);

        AssertJUnit.assertNotSame(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
    }

    /** A creature with toughness of its own is still saved when only the flying bonus goes. */
    @Test(timeOut = 120000)
    public void akiriStillSavesACreatureThatOutlivesTheFlyingBonus() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Card akiri = addCard("Akiri, Fearless Voyager", ai);
        addCard("Plains", ai);
        addCard("Favorable Winds", ai);
        Card bear = addCard("Runeclaw Bear", ai);
        addCard("Fleetfeather Sandals", ai).attachToEntity(bear, null);
        game.getAction().checkStateEffects(true);
        murderOnStack(game, bear);

        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, choiceDecision(ai, choiceAbility(akiri, ai)));
    }

    @AfterClass
    public void printSummary() {
        System.out.println("===== AI report scenarios (profile: " + (PROFILE.isEmpty() ? "default" : PROFILE) + ", FlatMC: " + FLAT_MC + ") =====");
        for (final String line : SUMMARY) { System.out.println(line); }
    }
}