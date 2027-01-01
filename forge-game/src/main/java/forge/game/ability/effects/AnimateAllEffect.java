package forge.game.ability.effects;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;

import forge.card.ColorSet;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class AnimateAllEffect extends AnimateEffectBase {
    public static final String[] OPTIONAL_PARAMS = {
        "Abilities", "Colors", "Defined", "Duration", "HiddenKeywords", "Keywords", "Power",
        "RemoveTypes", "Replacements", "Toughness", "Triggers", "Types", "Zone", "sVars",
        "staticAbilities",
    };
    public static final String[][] REQUIRED_PARAMS = {{"ValidCards"}};

    @Override
    protected String getStackDescription(SpellAbility sa) {
        return sa.getParamOrDefault("SpellDescription", "Animate all valid cards.");
    }

    @Override
    public void resolve(final SpellAbility sa) {
        final Card host = sa.getHostCard();

        Integer power = null;
        if (sa.hasParam("Power")) {
            power = AbilityUtils.calculateAmount(host, sa.getParam("Power"), sa);
        }
        Integer toughness = null;
        if (sa.hasParam("Toughness")) {
            toughness = AbilityUtils.calculateAmount(host, sa.getParam("Toughness"), sa);
        }
        final Game game = host.getGame();

        // Every Animate event needs a unique time stamp
        final long timestamp = game.getNextTimestamp();

        final List<String> types = Lists.newArrayList();
        if (sa.hasParam("Types")) {
            types.addAll(Arrays.asList(sa.getParam("Types").split(",")));
        }

        final List<String> removeTypes = Lists.newArrayList();
        if (sa.hasParam("RemoveTypes")) {
            removeTypes.addAll(Arrays.asList(sa.getParam("RemoveTypes").split(",")));
        }

        // allow ChosenType - overrides anything else specified
        if (types.contains("ChosenType")) {
            types.clear();
            types.add(host.getChosenType());
        } else if (types.contains("ChosenType2")) {
            types.clear();
            types.add(host.getChosenType2());
        }

        final List<String> keywords = Lists.newArrayList();
        if (sa.hasParam("Keywords")) {
            keywords.addAll(Arrays.asList(sa.getParam("Keywords").split(" & ")));
        }

        final List<String> removeKeywords = Lists.newArrayList();
        if (sa.hasParam("RemoveKeywords")) {
            removeKeywords.addAll(Arrays.asList(sa.getParam("RemoveKeywords").split(" & ")));
        }

        final List<String> hiddenKeywords = Lists.newArrayList();
        if (sa.hasParam("HiddenKeywords")) {
            hiddenKeywords.addAll(Arrays.asList(sa.getParam("HiddenKeywords").split(" & ")));
        }
        // allow SVar substitution for keywords
        for (int i = 0; i < keywords.size(); i++) {
            final String k = keywords.get(i);
            if (host.hasSVar(k)) {
                keywords.add(host.getSVar(k));
                keywords.remove(k);
            }
        }

        // colors to be added or changed to
        ColorSet finalColors = null;
        if (sa.hasParam("Colors")) {
            final String colors = sa.getParam("Colors");
            if (colors.equals("ChosenColor")) {
                finalColors = ColorSet.fromNames(host.getChosenColors());
            } else {
                finalColors = ColorSet.fromNames(colors.split(","));
            }
        }

        // abilities to add to the animated being
        final List<String> abilities = Lists.newArrayList();
        if (sa.hasParam("Abilities")) {
            abilities.addAll(Arrays.asList(sa.getParam("Abilities").split(",")));
        }
        // replacement effects to add to the animated being
        final List<String> replacements = Lists.newArrayList();
        if (sa.hasParam("Replacements")) {
            replacements.addAll(Arrays.asList(sa.getParam("Replacements").split(",")));
        }
        // triggers to add to the animated being
        final List<String> triggers = Lists.newArrayList();
        if (sa.hasParam("Triggers")) {
            triggers.addAll(Arrays.asList(sa.getParam("Triggers").split(",")));
        }

        // sVars to add to the animated being
        final List<String> sVars = Lists.newArrayList();
        if (sa.hasParam("sVars")) {
            sVars.addAll(Arrays.asList(sa.getParam("sVars").split(",")));
        }

        // static abilities to add to the animated being
        final List<String> stAbs = Lists.newArrayList();
        if (sa.hasParam("staticAbilities")) {
            stAbs.addAll(Arrays.asList(sa.getParam("staticAbilities").split(",")));
        }

        Map<String, String> sVarsMap = Maps.newHashMap();
        for (final String s : sVars) {
            sVarsMap.put(s, AbilityUtils.getSVar(sa, s));
        }

        final String valid = sa.getParamOrDefault("ValidCards", "");

        CardCollectionView list;

        List<ZoneType> z = sa.hasParam("Zone") ? ZoneType.listValueOf(sa.getParam("Zone")) : 
            ZoneType.listValueOf("Battlefield");

        if (sa.usesTargeting() || sa.hasParam("Defined")) {
            list = getTargetPlayers(sa).getCardsIn(z);
        } else {
            list = game.getCardsIn(z);
        }

        list = AbilityUtils.filterListByType(list, valid, sa);

        final Card typeEffect = createTypeEffect(sa, timestamp, typeParams(sa, types, removeTypes));
        for (final Card c : list) {
            doAnimate(c, sa, power, toughness, typeEffect, finalColors, keywords, removeKeywords,
                    hiddenKeywords, abilities, triggers, replacements, stAbs, timestamp, sa.getParam("Duration"));

            // give sVars
            if (!sVarsMap.isEmpty() ) {
                c.addChangedSVars(sVarsMap, timestamp, 0);
            }

            game.fireEvent(new GameEventCardStatsChanged(c));
        }
    }

}
