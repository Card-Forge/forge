package forge.game.ability.effects;

import java.util.List;
import java.util.Map;

import forge.game.Game;
import forge.game.GameEntityCounterTable;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetRestrictions;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.util.Lang;

public class EarthbendEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder("Earthbend ");
        final Card card = sa.getHostCard();
        final int amount = AbilityUtils.calculateAmount(card, sa.getParamOrDefault("Num", "1"), sa);

        sb.append(amount).append(". (Target land you control becomes a 0/0 creature with haste that's still a land. Put  ");
        sb.append(Lang.nounWithNumeral(amount, "+1/+1 counter"));
        sb.append(" on it. When it dies or is exiled, return it to the battlefield tapped under your control.)");

        return sb.toString();
    }

    @Override
    public void buildSpellAbility(final SpellAbility sa) {
        super.buildSpellAbility(sa);
        TargetRestrictions abTgt = new TargetRestrictions(Map.of("ValidTgtsDesc", "land you control", "ValidTgts", "Land.YouCtrl"));
        sa.setTargetRestrictions(abTgt);
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        final Player pl = sa.getActivatingPlayer();
        int num = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("Num", "1"), sa);

        long ts = game.getNextTimestamp();

        String desc = "When it dies or is exiled, return it to the battlefield tapped.";
        String sbTrigA = "Mode$ ChangesZone | ValidCard$ Card.IsTriggerRemembered | Origin$ Battlefield | Destination$ Graveyard | TriggerDescription$ " + desc;
        String sbTrigB = "Mode$ Exiled | Origin$ Battlefield | ValidCard$ Card.IsTriggerRemembered | TriggerZones$ Battlefield | TriggerDescription$ " + desc;

        final Card typeEffect = AnimateEffectBase.createTypeEffect(sa, ts, " | AddType$ Creature");
        // Earthbend should only target one land
        for (Card c : getTargetCards(sa)) {
            c.addNewPT(0, 0, ts, 0);
            AnimateEffectBase.addTypeEffect(typeEffect, c);
            c.addChangedCardKeywords(List.of("Haste"), null, false, ts, null);
            // counter replacements like Hardened Scales must see the land as a creature
            game.getAction().checkStaticAbilities();

            GameEntityCounterTable table = new GameEntityCounterTable();
            c.addCounter(CounterEnumType.P1P1, num, pl, table);
            table.replaceCounterEffect(game, sa);

            buildTrigger(sa, c, sbTrigA, "Graveyard");
            buildTrigger(sa, c, sbTrigB, "Exile");
        }
        pl.triggerElementalBend(TriggerType.Earthbend);
    }

    protected void buildTrigger(SpellAbility sa, Card c, String sbTrig, String zone) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        String trigSA = "DB$ ChangeZone | Defined$ DelayTriggerRemembered | Origin$ " + zone + " | Destination$ Battlefield | Tapped$ True | GainControl$ You";

        final Trigger trig = TriggerHandler.parseTrigger(sbTrig, source, sa.isIntrinsic());
        final SpellAbility newSa = AbilityFactory.getAbility(trigSA, sa.getHostCard());
        newSa.setIntrinsic(sa.isIntrinsic());
        trig.addRemembered(c);
        trig.setOverridingAbility(newSa);
        trig.setSpawningAbility(sa.copy(sa.getHostCard(), true));
        trig.setKeyword(trig.getSpawningAbility().getKeyword());

        game.getTriggerHandler().registerDelayedTrigger(trig);
    }
}
