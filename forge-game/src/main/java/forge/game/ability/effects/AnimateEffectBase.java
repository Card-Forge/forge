/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.game.ability.effects;

import com.google.common.collect.Lists;
import forge.GameCommand;
import forge.card.ColorSet;
import forge.card.mana.ManaCost;
import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardTraitChanges;
import forge.game.card.ICardTraitChanges;
import forge.game.card.perpetual.*;
import forge.game.event.GameEventCardStatsChanged;
import forge.game.keyword.Keyword;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementHandler;
import forge.game.spellability.AbilityStatic;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityContinuous;
import forge.game.staticability.StaticAbilityLayer;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

public abstract class AnimateEffectBase extends SpellAbilityEffect {
    public static final String[] OPTIONAL_PARAMS = {
        "AddAllCreatureTypes", "CantHaveKeyword", "Incorporate", "LeaveBattlefield", "ManaCost",
        "OverwriteColors", "RememberAnimated", "RemoveAllAbilities", "RemoveArtifactTypes",
        "RemoveCreatureTypes", "RemoveEnchantmentTypes", "RemoveLandTypes",
        "RemoveNonManaAbilities", "RemoveSuperTypes", "RemoveThisAbility", "RevertCost",
        "TransferActivator",
    };

    public static void doAnimate(final Card c, final SpellAbility sa, final Integer power, final Integer toughness,
            final Card typeEffect, final ColorSet colors,
            final List<String> keywords, final List<String> removeKeywords, final List<String> hiddenKeywords,
            List<String> abilities, final List<String> triggers, final List<String> replacements, final List<String> stAbs,
            final long timestamp, final String duration) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        final boolean perpetual = "Perpetual".equals(duration);

        Predicate<CardTraitBase> removeAbilities = null;
        boolean removeAllKeywords = false;
        if (sa.hasParam("RemoveAllAbilities")) {
            removeAbilities = e -> true;
            removeAllKeywords = true;
        } else if (sa.hasParam("RemoveNonManaAbilities")) {
            removeAbilities = Predicate.not(CardTraitBase::isManaAbility);
            removeAllKeywords = true;
        } else if (sa.hasParam("RemoveThisAbility")) {
            removeAbilities = e -> sa.getOriginalAbility().equals(e);
        }

        if (sa.hasParam("RememberAnimated")) {
            source.addRemembered(c);
        }

        final boolean wasCreature = c.isCreature();

        // Alchemy "incorporate" cost
        if (sa.hasParam("Incorporate")) {
            final ManaCost incMCost = new ManaCost(sa.getParam("Incorporate"));
            PerpetualIncorporate p = new PerpetualIncorporate(timestamp, incMCost);
            c.addPerpetual(p);
            p.applyEffect(c);
        }
        if (sa.hasParam("ManaCost")) {
            final ManaCost manaCost = new ManaCost(sa.getParam("ManaCost"));
            if (perpetual) {
                PerpetualManaCost p = new PerpetualManaCost(timestamp, manaCost);
                c.addPerpetual(p);
                p.applyEffect(c);
            }
        }
        
        if (typeEffect != null) {
            if (perpetual) {
                final PerpetualTypes p = new PerpetualTypes(timestamp, typeEffect);
                c.addPerpetual(p);
                p.applyEffect(c);
            } else {
                addTypeEffect(typeEffect, c);
            }
            if (sa.hasParam("RemoveLandTypes")) {
                c.updateStateForView();
            }
        }

        if (!keywords.isEmpty() || !removeKeywords.isEmpty() || removeAllKeywords) {
            if (perpetual) {
                c.addPerpetual(new PerpetualKeywords(timestamp, keywords, removeKeywords, removeAllKeywords));
            }
            c.addChangedCardKeywords(keywords, removeKeywords, removeAllKeywords, timestamp, null);
        }

        // do this after changing types in case it wasn't a creature before
        if (power != null || toughness != null) {
            if (perpetual) {
                c.addPerpetual(new PerpetualNewPT(timestamp, power, toughness));
            }
            c.addNewPT(power, toughness, timestamp, 0);
        } else if (!wasCreature && c.isCreature()) {
            c.updatePTforView();
        }

        if (sa.hasParam("CantHaveKeyword")) {
            c.addCantHaveKeyword(timestamp, Keyword.setValueOf(sa.getParam("CantHaveKeyword")));
        }

        if (!hiddenKeywords.isEmpty()) {
            c.addHiddenExtrinsicKeywords(timestamp, 0, hiddenKeywords);
        }

        if (colors != null) {
            final boolean overwrite = sa.hasParam("OverwriteColors");
            if (perpetual) {
                c.addPerpetual(new PerpetualColors(timestamp, colors, overwrite));
            }
            c.addColor(colors, !overwrite, timestamp, null);
        }

        if (sa.hasParam("LeaveBattlefield")) {
            addLeaveBattlefieldReplacement(c, sa, sa.getParam("LeaveBattlefield"));
        }

        // give abilities
        final List<SpellAbility> addedAbilities = Lists.newArrayList();
        for (final String s : abilities) {
            SpellAbility sSA = AbilityFactory.getAbility(c, s, sa);
            addedAbilities.add(sSA);

            if (sa.hasParam("TransferActivator")) {
                sSA.getRestrictions().setActivator("Player.PlayerUID_" + sa.getActivatingPlayer().getId());
            }
        }

        // Grant triggers
        final List<Trigger> addedTriggers = Lists.newArrayList();
        for (final String s : triggers) {
            addedTriggers.add(TriggerHandler.parseTrigger(AbilityUtils.getSVar(sa, s), c, false, sa));
        }

        // give replacement effects
        final List<ReplacementEffect> addedReplacements = Lists.newArrayList();
        for (final String s : replacements) {
            addedReplacements.add(ReplacementHandler.parseReplacement(AbilityUtils.getSVar(sa, s), c, false, sa));
        }

        // give static abilities (should only be used by cards to give
        // itself a static ability)
        final List<StaticAbility> addedStaticAbilities = Lists.newArrayList();
        for (final String s : stAbs) {
            addedStaticAbilities.add(StaticAbility.create(AbilityUtils.getSVar(sa, s), c, sa.getCardState(), false));
        }

        final GameCommand unanimate = new GameCommand() {
            private static final long serialVersionUID = -5861759814760561373L;

            @Override
            public void run() {
                doUnanimate(c, timestamp, typeEffect);

                c.removeChangedSVars(timestamp, 0);
                c.removeChangedName(timestamp, 0);
                c.updateStateForView();
                c.updatePTforView();

                game.fireEvent(new GameEventCardStatsChanged(c));
            }
        };

        if (sa.hasParam("RevertCost")) {
            final ManaCost cost = new ManaCost(sa.getParam("RevertCost"));
            final String desc = sa.getStackDescription();
            final SpellAbility revertSA = new AbilityStatic(c, cost) {
                @Override
                public void resolve() {
                    unanimate.run();
                }
                @Override
                public String getDescription() {
                    return cost + ": End Effect: " + desc;
                }
            };
            addedAbilities.add(revertSA);
        }

        // after unanimate to add RevertCost
        if (removeAbilities != null
                || !addedAbilities.isEmpty() || !addedTriggers.isEmpty()
                || !addedReplacements.isEmpty() || !addedStaticAbilities.isEmpty()) {
            ICardTraitChanges changes = c.addChangedCardTraits(addedAbilities, addedTriggers, addedReplacements,
                addedStaticAbilities, removeAbilities, timestamp, 0);
            if (perpetual) {
                c.addPerpetual(new PerpetualAbilities(timestamp, changes));
                if (changes instanceof CardTraitChanges ctc && ctc.containsCostChange()) {
                    c.calculatePerpetualAdjustedManaCost();
                }
            }
        }

        if (!"Permanent".equals(duration) && !perpetual) {
            if ("UntilAnimatedFaceup".equals(duration)) {
                c.addFaceupCommand(unanimate);
            } else {
                addUntilCommand(sa, unanimate);
            }
        }
    }

    static void doUnanimate(final Card c, final long timestamp, final Card typeEffect) {
        c.removeNewPT(timestamp, 0);

        c.removeChangedCardKeywords(timestamp, 0);

        if (typeEffect != null) {
            removeTypeEffect(typeEffect, c);
        }
        c.removeColor(timestamp, 0);

        c.removeChangedCardTraits(timestamp, 0);

        c.removeCantHaveKeyword(timestamp);

        c.removeHiddenExtrinsicKeywords(timestamp, 0);
    }

    public static String typeParams(final SpellAbility sa, final List<String> addType, final List<String> removeType) {
        final StringBuilder sb = new StringBuilder();
        if (!addType.isEmpty()) {
            sb.append(" | AddType$ ").append(String.join(" & ", addType));
        }
        if (!removeType.isEmpty()) {
            sb.append(" | RemoveType$ ").append(String.join(" & ", removeType));
        }
        if (sa.hasParam("AddAllCreatureTypes"))
            sb.append(" | AddAllCreatureTypes$ True");
        if (sa.hasParam("RemoveSuperTypes"))
            sb.append(" | RemoveSuperTypes$ True");
        if (sa.hasParam("RemoveCardTypes"))
            sb.append(" | RemoveCardTypes$ True");
        if (sa.hasParam("RemoveSubTypes"))
            sb.append(" | RemoveSubTypes$ True");
        if (sa.hasParam("RemoveLandTypes"))
            sb.append(" | RemoveLandTypes$ True");
        if (sa.hasParam("RemoveCreatureTypes"))
            sb.append(" | RemoveCreatureTypes$ True");
        if (sa.hasParam("RemoveArtifactTypes"))
            sb.append(" | RemoveArtifactTypes$ True");
        if (sa.hasParam("RemoveEnchantmentTypes"))
            sb.append(" | RemoveEnchantmentTypes$ True");
        return sb.toString();
    }

    // one effect for all the cards a resolution changes, so CR 613.8 dependencies are judged on the whole effect
    public static Card createTypeEffect(final SpellAbility sa, final long timestamp, final String typeParams) {
        if (typeParams.isEmpty()) {
            return null;
        }
        final Card host = sa.getHostCard();
        final Card eff = createEffect(sa, host, sa.getActivatingPlayer(), host.getName() + "'s Effect", host.getImageKey(), timestamp);
        eff.setRenderForUI(false);
        eff.addStaticAbility("Mode$ Continuous | AffectedDefined$ RememberedLKI | EffectZone$ Command | Timestamp$ " + timestamp + typeParams);
        return eff;
    }

    public static void addTypeEffect(final Card eff, final Card c) {
        if (eff.getZone() == null) {
            eff.getOwner().getZone(ZoneType.Command).add(eff);
        }
        eff.addRemembered(c);
        c.addLeavesPlayCommand(() -> removeTypeEffect(eff, c));
        // apply now so the change shows before the next static check puts it in layer order
        StaticAbilityContinuous.applyContinuousAbility(eff.getStaticAbilities().getFirst(), StaticAbilityLayer.TYPE, CardCollection.EMPTY);
        c.updateTypesForView();
    }

    private static void removeTypeEffect(final Card eff, final Card c) {
        final StaticAbility stAb = eff.getStaticAbilities().getFirst();
        c.removeChangedCardTypes(stAb.getTimestamp(), stAb.getId(), true);
        eff.removeRemembered(c);
        if (!eff.hasRemembered() && eff.isInZone(ZoneType.Command)) {
            c.getGame().getAction().exileEffect(eff);
        }
    }
}
