package forge.gamemodes.rogue.effect;

import forge.game.player.RegisteredPlayer;
import forge.gamemodes.rogue.RogueRun;
import forge.gamemodes.rogue.path.NodePlanebound;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;

/**
 * Composite dispatcher implementing RogueEffect.
 * Iterates active effects from all sources (e.g. echo, descension, event).
 */
public enum RogueEffectComposite implements RogueEffect {

    INSTANCE;

    /** Returns all active effects from all sources */
    public static List<RogueEffect> getAllEffects(RogueRun run) {
        List<RogueEffect> effects = new ArrayList<>(run.getActiveAetherEffects());
        int descLevel = run.getDescensionLevel();
        for (int l = 1; l <= descLevel; l++) {
            DescensionLevel dl = DescensionLevel.forLevel(l);
            if (dl != null) effects.add(dl);
        }
        if (run.getEndlessLevel() > 0) effects.add(EndlessMode.INSTANCE);
        effects.addAll(run.getActiveCustomRunModifications());
        effects.addAll(run.getActiveEventEffects());
        effects.addAll(run.getActiveChestEffects());
        effects.addAll(run.getActiveWoundEffects());
        effects.addAll(run.getActiveWrathfulEffects());
        effects.addAll(run.getActiveCursedEffects());
        effects.addAll(run.getActiveNPCEffects());
        return effects;
    }

    private static void forEachEffect(RogueRun run, Consumer<RogueEffect> action) {
        for (RogueEffect e : getAllEffects(run))
            action.accept(e);
    }

    @Override
    public void onMatchStart(RegisteredPlayer human, RegisteredPlayer opponent, RogueRun run) {
        forEachEffect(run, e -> e.onMatchStart(human, opponent, run));
    }

    @Override
    public void onBeforeMatchSetup(MatchSetupContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeMatchSetup(ctx, run));
    }

    @Override
    public void onRunStart(RogueRun run, Consumer<EffectResultContext> handleResult) {
        forEachEffect(run, e -> {
            if (e.appliesOnRunStart(run)) {
                e.onRunStart(run, handleResult);
            }
        });
    }

    @Override
    public void onBeforeGainLife(GainLifeContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeGainLife(ctx, run));
    }

    @Override
    public void onMatchWin(RogueRun run) {
        onMatchWin(run, (effect, gainedLife) -> {});
    }

    /** Reports the actual life gained from each effect after applying it. */
    public void onMatchWin(RogueRun run, ObjIntConsumer<RogueEffect> onLifeGained) {
        forEachEffect(run, effect -> {
            int lifeBefore = run.getCurrentLife();
            effect.onMatchWin(run);
            int gainedLife = run.getCurrentLife() - lifeBefore;
            if (gainedLife > 0) {
                onLifeGained.accept(effect, gainedLife);
            }
        });
    }

    /** Whether losing now would revive the player rather than end the run; changes nothing. */
    public boolean wouldRevive(RogueRun run) {
        return getAllEffects(run).stream().anyMatch(RogueEffect::revivesOnDefeat);
    }

    @Override
    public void onDefeat(DefeatContext ctx, RogueRun run) {
        for (RogueEffect e : getAllEffects(run)) {
            e.onDefeat(ctx, run);
            if (ctx.revived) return;
        }
    }

    @Override
    public void onCardReward(CardRewardContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onCardReward(ctx, run));
    }

    @Override
    public void onCardSelection(CardSelectionContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onCardSelection(ctx, run));
    }

    @Override
    public void onCardOfferReroll(int goldCost, RogueRun run) {
        forEachEffect(run, e -> e.onCardOfferReroll(goldCost, run));
    }

    @Override
    public void onBeforeNpcBoons(ChoiceRerollContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeNpcBoons(ctx, run));
    }

    @Override
    public void onBeforeChestLoot(ChoiceRerollContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeChestLoot(ctx, run));
    }

    @Override
    public void onBeforeEvent(ChoiceRerollContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeEvent(ctx, run));
    }

    @Override
    public void onChoiceReroll(ChoiceRerollContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onChoiceReroll(ctx, run));
    }

    @Override
    public void afterPathGeneration(RogueRun run) {
        forEachEffect(run, e -> e.afterPathGeneration(run));
        CustomRunModification.applyPlaneboundModifications(run, null);
    }

    @Override
    public void onBeforeRewards(MatchRewardContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeRewards(ctx, run));
    }

    @Override
    public void onPathUpdate(PathUpdateContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onPathUpdate(ctx, run));
    }

    @Override
    public void onPathNodeReroll(PathUpdateContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onPathNodeReroll(ctx, run));
        if (run.getCurrentNode() instanceof NodePlanebound node) {
            CustomRunModification.applyPlaneboundModifications(run, node);
        }
    }

    @Override
    public void onBeforeSanctum(SanctumContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeSanctum(ctx, run));
    }

    @Override
    public void onBeforeBazaar(BazaarContext ctx, RogueRun run) {
        forEachEffect(run, e -> e.onBeforeBazaar(ctx, run));
    }

    @Override
    public void onSanctumChoice(SanctumContext.SanctumChoice choice, RogueRun run) {
        forEachEffect(run, e -> e.onSanctumChoice(choice, run));
    }
}
