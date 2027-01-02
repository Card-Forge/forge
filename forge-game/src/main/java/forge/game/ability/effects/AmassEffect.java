package forge.game.ability.effects;

import java.util.Map;

import org.apache.commons.lang3.mutable.MutableBoolean;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;

import forge.card.CardType;
import forge.game.Game;
import forge.game.GameEntityCounterTable;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CardZoneTable;
import forge.game.card.CounterEnumType;
import forge.game.card.token.TokenInfo;
import forge.game.event.GameEventCombatChanged;
import forge.game.event.GameEventTokenCreated;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Lang;
import forge.util.Localizer;

public class AmassEffect extends TokenEffectBase {
    public static final String[] OPTIONAL_PARAMS = {
        "AddTriggersFrom", "AtEOT", "AtEOTCondition", "AtEOTDesc", "AtEOTTrig", "AttachAfter",
        "AttachedTo", "CleanupForEach", "Defined", "ForEach", "ImprintTokens", "Num",
        "PumpDuration", "PumpKeywords", "RememberAmass", "RememberOriginalTokens",
        "RememberSource", "RememberTokens", "TokenAttacking", "TokenBlocking", "TokenRemembered",
        "TokenTapped", "WithCountersAmount", "WithCountersType",
    };
    public static final String[][] REQUIRED_PARAMS = {{"Type"}};

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder("Amass ");
        final Card card = sa.getHostCard();
        final int amount = AbilityUtils.calculateAmount(card, sa.getParamOrDefault("Num", "1"), sa);
        final String type = sa.getParam("Type");

        sb.append(CardType.getPluralType(type)).append(" ").append(amount).append(" (Put ");

        sb.append(Lang.nounWithNumeral(amount, "+1/+1 counter"));

        // TODO fix reminder after CR
        sb.append(" on an Army you control. If you don't control one, create a 0/0 black " + type + " Army creature token first.)");

        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        final Player amasser = getTargetPlayers(sa).getFirst();
        if (amasser == null) {
            return;
        }
        final int amount = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("Num", "1"), sa);
        final String type = sa.getParam("Type");

        // create army token if needed
        if (!amasser.getCardsIn(ZoneType.Battlefield).anyMatch(CardPredicates.isType("Army"))) {
            CardZoneTable triggerList = new CardZoneTable();
            MutableBoolean combatChanged = new MutableBoolean(false);

            StringBuilder sb = new StringBuilder("b_0_0_");
            sb.append(sa.getOriginalParam("Type").toLowerCase()).append("_army");

            Card result = TokenInfo.getProtoType(sb.toString(), sa, amasser, false);
            if (result == null) //Custom Amass type.
                result = TokenInfo.getProtoType("b_0_0_army", sa, amasser, false);
            // need to alter the token to add the Type from the Parameter
            result.setCreatureTypes(Lists.newArrayList(type, "Army"));
            result.setName(type + " Army Token");
            result.setTokenSpawningAbility(sa);

            makeTokenTable(makeTokenTableInternal(amasser, result, 1), false, triggerList, combatChanged, sa);

            triggerList.triggerChangesZoneAll(game, sa);

            game.fireEvent(new GameEventTokenCreated());

            if (combatChanged.isTrue()) {
                game.updateCombatForView();
                game.fireEvent(new GameEventCombatChanged());
            }
        }

        CardCollectionView tgtCards = CardLists.getType(amasser.getCardsIn(ZoneType.Battlefield), "Army");
        if (tgtCards.isEmpty()) {
            return;
        }

        Map<String, Object> params = Maps.newHashMap();
        params.put("CounterType", CounterEnumType.P1P1);
        params.put("Amount", amount);
        Card tgt = amasser.getController().chooseSingleEntityForEffect(tgtCards, sa, Localizer.getInstance().getMessage("lblChooseAnArmy"), false, params);

        if (sa.hasParam("RememberAmass")) {
            source.addRemembered(tgt);
        }

        GameEntityCounterTable table = new GameEntityCounterTable();
        tgt.addCounter(CounterEnumType.P1P1, amount, amasser, table);
        table.replaceCounterEffect(game, sa);
        // 01.44a If it isn’t a [subtype], it becomes a [subtype] in addition to its other types.
        if (!tgt.getType().hasCreatureType(type)) {
            final Card eff = createEffect(sa, amasser, "Amass Effect", source.getImageKey());
            eff.setRenderForUI(false);
            eff.addRemembered(tgt);

            String s = "Mode$ Continuous | Affected$ Card.IsRemembered | EffectZone$ Command | AddType$ " + type;
            eff.addStaticAbility(s);

            // marked so that a copy of the game gives the card the same cleanup
            eff.setSVar("EffectDuration", "UntilRememberedLeavesPlay");
            tgt.addLeavesPlayCommand(() -> game.getAction().exileEffect(eff));
            game.getAction().moveToCommand(eff, sa);
        }
    }

}
