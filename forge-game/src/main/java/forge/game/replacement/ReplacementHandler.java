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
package forge.game.replacement;

import java.util.*;

import com.google.common.collect.Maps;
import forge.game.card.*;
import forge.game.phase.PhaseType;

import org.apache.commons.lang3.StringUtils;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Multiset;
import com.google.common.collect.Sets;

import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameEntityCounterTable;
import forge.game.GameLogEntryType;
import forge.game.IHasSVars;
import forge.game.event.GameEventAddLog;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.Spell;
import forge.game.spellability.SpellAbility;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.Localizer;
import forge.util.TextUtil;
import forge.util.collect.FCollectionView;
import forge.util.Visitor;
import forge.util.SaturatingMath;

public class ReplacementHandler {
    private final Game game;

    private Set<ReplacementEffect> hasRun = Sets.newHashSet();

    // List of all replacement effect candidates for DamageDone event, in APNAP order
    private final List<Map<ReplacementEffect, List<Map<AbilityKey, Object>>>> replaceDamageList = new ArrayList<>();

    /**
     * ReplacementHandler.
     * @param gameState
     */
    public ReplacementHandler(Game gameState) {
        game = gameState;
    }

    public List<ReplacementEffect> getReplacementList(final ReplacementType event, final Map<AbilityKey, Object> runParams, final ReplacementLayer layer) {
        // only the ETB (Moved to battlefield) path needs a prelist; avoid allocating one for every check
        final boolean etbCheck = isEtbCheck(event, runParams);
        final CardCollection preList = etbCheck ? new CardCollection() : null;
        Card affectedLKI = null;
        boolean lookedAhead = false;
        Card affectedCard = null;

        if (etbCheck) {
            // if it was caused by an replacement effect, use the already calculated RE list
            // otherwise the RIOT card would cause a StackError
            final ReplacementEffect causeRE = (ReplacementEffect) runParams.get(AbilityKey.ReplacementEffect);
            if (causeRE != null && !causeRE.getOtherChoices().isEmpty()
                    && ReplacementType.Moved.equals(causeRE.getMode()) && layer != null && layer.equals(causeRE.getLayer())) {
                // only return for same layer
                return causeRE.getOtherChoices();
            }

            // CR 614.12 ETB replacements look at what the card would be on the battlefield
            affectedCard = (Card) runParams.get(AbilityKey.Affected);
            // must force cache the CardState ETB replacements so the LKI copies them
            affectedCard.getReplacementEffects();
            affectedLKI = CardCopyService.getLKICopy(affectedCard);
            affectedLKI.setLastKnownZone(affectedCard.getController().getZone(ZoneType.Battlefield));

            // need to apply Counters to check its future state on the battlefield
            @SuppressWarnings("unchecked")
            Map<Optional<Player>, Multiset<CounterType>> etbCounters = (Map<Optional<Player>, Multiset<CounterType>>) runParams.get(AbilityKey.CounterMap);
            affectedLKI.putEtbCounters(etbCounters, runParams);
            preList.add(affectedLKI);
            // CR 614.12 only continuous effects that already exist apply
            Set<Card> entering = null;
            CardZoneTable table = (CardZoneTable) runParams.get(AbilityKey.InternalTriggerTable);
            if (table != null && table.containsColumn(ZoneType.Battlefield)) {
                entering = Sets.newHashSet(Iterables.concat(table.column(ZoneType.Battlefield).values()));
            }
            // the lookahead (and the reset below) is a full static check: skip both when it provably changes nothing
            lookedAhead = game.getAction().canStaticLookaheadChangeAnything(ZoneType.Battlefield, affectedLKI, affectedCard);
            if (lookedAhead) {
                game.getStaticEffects().clearStaticEffectsOfLKI(preList, Maps.newHashMap());
                game.getAction().checkStaticAbilities(false, Sets.newHashSet(), preList, entering);
            }

            runParams.put(AbilityKey.Affected, affectedLKI);
        }

        final List<ReplacementEffect> possibleReplacers = Lists.newArrayList();

        // Round up Static replacement effects
        game.forEachCardInGame(crd -> {
            Card c = preList == null ? crd : preList.get(crd);

            // only when not prelist
            boolean noLKIstate = c != crd || event != ReplacementType.Moved || c.isImmutable() || runParams.get(AbilityKey.LastStateBattlefield) == null;

            // most cards have no replacement effects: skip them before the zone lookup and iterator creation.
            // The collection is fetched once and reused below (it can be rebuilt on every call).
            final Card firstCard = c;
            final FCollectionView<ReplacementEffect> firstEffects = c.getReplacementEffects();
            if (noLKIstate && firstEffects.isEmpty()) {
                return true;
            }

            Zone cardZone = game.getZoneOf(c);

            // all tap/untap/produce mana replacements are active from the battlefield or the
            // command zone (e.g. Ood Sphere); skip other zones - this is a major hot path, as
            // canTap/canUntap run a cantHappenCheck per mana source per AI cost check, and
            // groupSourcesByManaColor runs a ProduceMana check per mana ability on top of that
            // (performance mode only, in case a custom card wants one active from elsewhere)
            if (Spell.isPerformanceMode()
                    && (event == ReplacementType.Tap || event == ReplacementType.Untap
                    || event == ReplacementType.ProduceMana)
                    && cardZone != null
                    && cardZone.getZoneType() != ZoneType.Battlefield
                    && cardZone.getZoneType() != ZoneType.Command) {
                return true;
            }

            if (!noLKIstate) {
                Card lastState = ((CardCollectionView) runParams.get(AbilityKey.LastStateBattlefield)).get(c);
                if (lastState != c) {
                    // use LKI because it has the right RE from the state before the effect started
                    c = lastState;
                    cardZone = lastState.getLastKnownZone();
                } else if (cardZone != null && cardZone.is(ZoneType.Battlefield)) {
                    // no LKI found so it shouldn't apply, this can happen during simultaneous zone changes
                    return true;
                }
            }

            // the collection is a cached FCollection (a List): index it to avoid allocating an Iterator per card
            final FCollectionView<ReplacementEffect> effects = c == firstCard ? firstEffects : c.getReplacementEffects();
            if (effects instanceof List<?>) {
                @SuppressWarnings("unchecked")
                final List<ReplacementEffect> list = (List<ReplacementEffect>) effects;
                for (int i = 0; i < list.size(); i++) {
                    if (!collectReplacer(list.get(i), event, runParams, layer, cardZone, possibleReplacers)) {
                        return false;
                    }
                }
                return true;
            }
            for (final ReplacementEffect replacementEffect : effects) {
                if (!collectReplacer(replacementEffect, event, runParams, layer, cardZone, possibleReplacers)) {
                    return false;
                }
            }
            return true;
        }, affectedCard != null && affectedCard.isInZone(ZoneType.Sideboard));

        if (affectedLKI != null) {
            // need to set the Host Card there so it is not connected to LKI anymore?
            // need to be done after canReplace check
            for (final ReplacementEffect re : affectedLKI.getReplacementEffects()) {
                re.setHostCard(affectedCard);
            }
            // need to copy stored keywords from lki into real object to prevent the replacement effect from making new ones
            affectedCard.setStoredKeywords(affectedLKI.getStoredKeywords(), true);
            affectedCard.setStoredReplacements(affectedLKI.getStoredReplacements());
            if (affectedCard.getCastSA() != null && affectedCard.getCastSA().getKeyword() != null) {
                // need to readd the CastSA Keyword into the Card
                affectedCard.addKeywordForStaticAbility(affectedCard.getCastSA().getKeyword());
            }
            runParams.put(AbilityKey.Affected, affectedCard);
            runParams.put(AbilityKey.NewCard, CardCopyService.getLKICopy(affectedLKI));

            if (lookedAhead) {
                game.getAction().checkStaticAbilities(false);
            }
        }

        return possibleReplacers;
    }

    /**
     * Adds the replacement effect to possibleReplacers if it applies.
     * @return false if the scan must stop (a CantHappen effect was found), true to continue
     */
    private boolean collectReplacer(final ReplacementEffect replacementEffect, final ReplacementType event,
        final Map<AbilityKey, Object> runParams, final ReplacementLayer layer, final Zone cardZone,
        final List<ReplacementEffect> possibleReplacers) {
        if (!replacementEffect.hasRun()
                && (layer == null || replacementEffect.getLayer() == layer)
                && replacementEffect.modeCheck(event, runParams)
                && (hasRun.isEmpty() || !hasRun.contains(replacementEffect))
                && !possibleReplacers.contains(replacementEffect)
                && replacementEffect.zonesCheck(cardZone)
                && replacementEffect.requirementsCheck(game)
                && replacementEffect.canReplace(runParams)) {
            possibleReplacers.add(replacementEffect);
            if (layer == ReplacementLayer.CantHappen) {
                return false;
            }
        }
        return true;
    }

    public boolean cantHappenCheck(final ReplacementType event, final Map<AbilityKey, Object> runParams) {
        return !getReplacementList(event, runParams, ReplacementLayer.CantHappen).isEmpty();
    }

    /**
     *
     * Runs any applicable replacement effects.
     *
     * @param runParams
     *            the run params,same as for triggers.
     * @return ReplacementResult, an enum that represents what happened to the replacement effect.
     */
    public ReplacementResult run(ReplacementType event, final Map<AbilityKey, Object> runParams) {
        final Object affected = runParams.get(AbilityKey.Affected);
        Player decider = null;

        // Figure out who decides which of multiple replacements to apply
        // as well as whether or not to apply optional replacements.
        if (affected instanceof Player) {
            decider = (Player) affected;
        } else {
            decider = ((Card) affected).getController();
        }

        // The ETB lookahead is a full static check (plus a reset), so do it once for all layers instead of once per layer.
        // The lists stay valid only until something was actually replaced: after a layer had replacers to choose from
        // (and so may have changed the game), the remaining layers are computed fresh again.
        Map<ReplacementLayer, List<ReplacementEffect>> precomputed = null;
        if (isEtbCheck(event, runParams)) {
            final ReplacementEffect causeRE = (ReplacementEffect) runParams.get(AbilityKey.ReplacementEffect);
            if (causeRE == null || causeRE.getOtherChoices().isEmpty()) {
                precomputed = new EnumMap<>(ReplacementLayer.class);
                for (final ReplacementEffect re : getReplacementList(event, runParams, null)) {
                    precomputed.computeIfAbsent(re.getLayer(), k -> new ArrayList<>()).add(re);
                }
            }
        }

        // try out all layer
        for (ReplacementLayer layer : ReplacementLayer.values()) {
            List<ReplacementEffect> known = null;
            if (precomputed != null) {
                known = new ArrayList<>(precomputed.getOrDefault(layer, Collections.emptyList()));
                if (layer == ReplacementLayer.CantHappen && known.size() > 1) {
                    known = new ArrayList<>(known.subList(0, 1)); // a scan for CantHappen stops at the first one
                }
            }
            final boolean hadReplacers = known != null && !known.isEmpty();
            ReplacementResult res = run(event, runParams, layer, decider, known);
            if (res != ReplacementResult.NotReplaced) {
                return res;
            }
            if (hadReplacers) {
                precomputed = null; // the game may have changed
            }
        }

        return ReplacementResult.NotReplaced;
    }

    private static boolean isEtbCheck(final ReplacementType event, final Map<AbilityKey, Object> runParams) {
        return ReplacementType.Moved.equals(event) && ZoneType.Battlefield.equals(runParams.get(AbilityKey.Destination));
    }

    private ReplacementResult run(final ReplacementType event, final Map<AbilityKey, Object> runParams, final ReplacementLayer layer, final Player decider, final List<ReplacementEffect> known) {
        final List<ReplacementEffect> possibleReplacers = known != null ? known : getReplacementList(event, runParams, layer);

        if (possibleReplacers.isEmpty()) {
            return ReplacementResult.NotReplaced;
        }

        ReplacementEffect chosenRE;
        // "can't" is never a choice
        if (layer == ReplacementLayer.CantHappen) {
            chosenRE = possibleReplacers.get(0);
        } else {
            chosenRE = decider.getController().chooseSingleReplacementEffect(possibleReplacers);
        }

        possibleReplacers.remove(chosenRE);

        chosenRE.setHasRun(true);
        hasRun.add(chosenRE);
        chosenRE.setOtherChoices(possibleReplacers);
        ReplacementResult res = executeReplacement(runParams, chosenRE, decider);
        if (res == ReplacementResult.NotReplaced) {
            if (!possibleReplacers.isEmpty()) {
                res = run(event, runParams);
            }
            chosenRE.setHasRun(false);
            hasRun.remove(chosenRE);
            chosenRE.setOtherChoices(null);
            return res;
        }

        // Log there
        String message = chosenRE.getDescription();
        if (!StringUtils.isEmpty(message)) {
            game.fireEvent(new GameEventAddLog(GameLogEntryType.EFFECT_REPLACED, message));
        }

        // if its updated, try to call event again
        if (res == ReplacementResult.Updated) {
            Map<AbilityKey, Object> params = AbilityKey.newMap(runParams);
            params.remove(AbilityKey.ReplacementResult);

            // CR 614.16
            if (params.containsKey(AbilityKey.EffectOnly)) {
                params.put(AbilityKey.EffectOnly, true);
            }
            ReplacementResult result = run(event, params);
            switch (result) {
                case NotReplaced:
                case Updated: {
                    runParams.putAll(params);
                    // effect was updated
                    runParams.put(AbilityKey.ReplacementResult, ReplacementResult.Updated);
                    break;
                }
                default:
                    // effect was replaced with something else
                    res = result;
                    runParams.put(AbilityKey.ReplacementResult, result);
                    break;
            }
        }

        chosenRE.setHasRun(false);
        hasRun.remove(chosenRE);
        chosenRE.setOtherChoices(null);

        return res;
    }

    /**
     *
     * Runs a single replacement effect.
     *
     * @param replacementEffect
     *            the replacement effect to run
     */
    private ReplacementResult executeReplacement(final Map<AbilityKey, Object> runParams,
        final ReplacementEffect replacementEffect, final Player decider) {
        Card host = replacementEffect.getHostCard();
        // AlternateState for OriginsPlaneswalker
        // FaceDown for cards like Necropotence
        if (host.hasAlternateState() || host.isFaceDown()) {
            host = game.getCardState(host);
        }

        // TODO: the source of replacement effect should be the source of the original effect
        SpellAbility effectSA = replacementEffect.ensureAbility();
        if (effectSA != null) {
            SpellAbility tailend = effectSA;
            do {
                replacementEffect.setReplacingObjects(runParams, tailend);
                //set original Params to update them later
                tailend.setReplacingObject(AbilityKey.OriginalParams, runParams);
                tailend.setReplacingObjectsFrom(runParams, AbilityKey.InternalTriggerTable, AbilityKey.SimultaneousETB);
                tailend = tailend.getSubAbility();
            } while (tailend != null);

            effectSA.setLastStateBattlefield((CardCollectionView) Objects.requireNonNullElse(runParams.get(AbilityKey.LastStateBattlefield), game.getLastStateBattlefield()));
            effectSA.setLastStateGraveyard((CardCollectionView) Objects.requireNonNullElse(runParams.get(AbilityKey.LastStateGraveyard), game.getLastStateGraveyard()));
            if (replacementEffect.isIntrinsic()) {
                effectSA.setIntrinsic(true);
                effectSA.changeText();
            }
            effectSA.setReplacementEffect(replacementEffect);
        }

        // Decider gets to choose whether or not to apply the replacement.
        if (replacementEffect.hasParam("Optional")) {
            Player optDecider = decider;
            if (replacementEffect.hasParam("OptionalDecider")) {
                optDecider = AbilityUtils.getDefinedPlayers(host, replacementEffect.getParam("OptionalDecider"), effectSA).get(0);
            }

            String name = Objects.requireNonNullElse(host.getRenderForUI() ? host.getCardForUi() : null, host).getTranslatedName();
            String effectDesc = TextUtil.fastReplace(replacementEffect.getDescription(), "CARDNAME", name);
            final String question = runParams.containsKey(AbilityKey.Card)
                ? Localizer.getInstance().getMessage("lblApplyCardReplacementEffectToCardConfirm", name, runParams.get(AbilityKey.Card).toString(), effectDesc)
                : Localizer.getInstance().getMessage("lblApplyReplacementEffectOfCardConfirm", name, effectDesc);
            GameEntity affected = (GameEntity) runParams.get(AbilityKey.Affected);
            boolean confirmed = optDecider.getController().confirmReplacementEffect(replacementEffect, effectSA, affected, question);
            if (!confirmed) {
                return ReplacementResult.NotReplaced;
            }
        }

        boolean isPrevent = "True".equals(replacementEffect.getParam("Prevent"));
        if (isPrevent || replacementEffect.hasParam("PreventionEffect")) {
            if (Boolean.TRUE.equals(runParams.get(AbilityKey.NoPreventDamage))) {
                // If can't prevent damage, result is not replaced
                // But still put "prevented" amount for buffered SA
                if (replacementEffect.hasParam("AlwaysReplace")) {
                    setPreventedAmount(runParams, replacementEffect, (int) runParams.get(AbilityKey.DamageAmount));
                } else {
                    setPreventedAmount(runParams, replacementEffect, 0);
                }
                return ReplacementResult.NotReplaced;
            }
            if (isPrevent) {
                return ReplacementResult.Prevented; // Nothing should replace the event.
            }
        }

        if ("True".equals(replacementEffect.getParam("Skip"))) {
            return ReplacementResult.Skipped;
        }
        Player player = host.getController();

        if (effectSA != null) {
            ApiType apiType = effectSA.getApi();
            final SpellAbility replacingSA = getDamageReplacingAbility(effectSA);
            if (replacementEffect.getMode() == ReplacementType.DamageDone && replacingSA != null) {
                apiType = replacingSA.getApi();
            }
            if (replacementEffect.getMode() != ReplacementType.DamageDone || replacingSA != null) {
                effectSA.setActivatingPlayer(host.getController());
                player.getController().playSpellAbilityNoStack(effectSA, true);
            } else {
                // The SA if buffered, but replacement result should be set to Replaced
                runParams.put(AbilityKey.ReplacementResult, ReplacementResult.Replaced);
            }

            // these ones are special for updating
            if (apiType == ApiType.ReplaceToken || apiType == ApiType.ReplaceEffect || apiType == ApiType.ReplaceMana) {
                runParams.put(AbilityKey.ReplacementResult, ReplacementResult.Updated);
            }
        }

        if (replacementEffect.hasParam("ReplacementResult")) {
            return ReplacementResult.valueOf(replacementEffect.getParam("ReplacementResult")); // Event is replaced without SA.
        }

        // if the spellability is a replace effect then its some new logic
        // if ReplacementResult is set in run params use that instead
        if (runParams.containsKey(AbilityKey.ReplacementResult)) {
            return (ReplacementResult) runParams.get(AbilityKey.ReplacementResult);
        }

        return ReplacementResult.Replaced;
    }

    private void getPossibleReplaceDamageList(PlayerCollection players, final boolean isCombat, final CardDamageTable damageMap, final SpellAbility cause) {
        for (Map.Entry<GameEntity, Map<Card, Integer>> et : damageMap.columnMap().entrySet()) {
            final GameEntity target = et.getKey();
            int playerIndex = target instanceof Player ? players.indexOf(((Player) target)) :
                                players.indexOf(((Card) target).getController());
            if (playerIndex == -1) continue;
            Map<ReplacementEffect, List<Map<AbilityKey, Object>>> replaceCandidateMap = replaceDamageList.get(playerIndex);
            for (Map.Entry<Card, Integer> e : et.getValue().entrySet()) {
                Card source = e.getKey();
                Integer damage = e.getValue();
                if (damage > 0) {
                    boolean prevention = source.canDamagePrevented(target, isCombat) &&
                                            (cause == null || !cause.hasParam("NoPrevention"));
                    final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(target);
                    repParams.put(AbilityKey.DamageSource, source);
                    repParams.put(AbilityKey.DamageAmount, damage);
                    repParams.put(AbilityKey.IsCombat, isCombat);
                    repParams.put(AbilityKey.NoPreventDamage, !prevention);
                    if (cause != null) {
                        repParams.put(AbilityKey.Cause, cause);
                    }

                    List<ReplacementEffect> reList = getReplacementList(ReplacementType.DamageDone, repParams, ReplacementLayer.Other);
                    for (ReplacementEffect re : reList) {
                        if (!replaceCandidateMap.containsKey(re)) {
                            replaceCandidateMap.put(re, new ArrayList<>());
                        }
                        List<Map<AbilityKey, Object>> runParamList = replaceCandidateMap.get(re);
                        runParamList.add(repParams);
                    }
                }
            }
        }
    }

    private void runSingleReplaceDamageEffect(ReplacementEffect re, Map<AbilityKey, Object> runParams, Map<ReplacementEffect, List<Map<AbilityKey, Object>>> replaceCandidateMap,
                                              Map<ReplacementEffect, List<Map<AbilityKey, Object>>> executedDamageMap, Player decider, final CardDamageTable damageMap, final CardDamageTable preventMap) {
        List<Map<AbilityKey, Object>> executedParamList = executedDamageMap.get(re);
        ApiType apiType = re.getOverridingAbility() != null ? re.getOverridingAbility().getApi() : null;
        if ((apiType == ApiType.ReplaceDamage || apiType == ApiType.ReplaceSplitDamage) && re.getHostCard().isImmutable()
                && !game.getCardsIn(ZoneType.Command).contains(re.getHostCard())) {
            return; // "the next N damage" was used up by another part of the same source's damage
        }
        Card source = (Card) runParams.get(AbilityKey.DamageSource);
        GameEntity target = (GameEntity) runParams.get(AbilityKey.Affected);
        int damage = (int) runParams.get(AbilityKey.DamageAmount);
        Map<String, String> mapParams = re.getMapParams();

        ReplacementResult res = executeReplacement(runParams, re, decider);
        GameEntity newTarget = (GameEntity) runParams.get(AbilityKey.Affected);
        int newDamage = (int) runParams.get(AbilityKey.DamageAmount);

        // ReplaceSplitDamage will split the damage event into two event, so need to create run params for old event
        // (original run params is changed for new event)
        Map<AbilityKey, Object> oldParams = null;

        if (res != ReplacementResult.NotReplaced) {
            // Remove this event from other possible replacers
            Iterator<Map.Entry<ReplacementEffect, List<Map<AbilityKey, Object>>>> itr = replaceCandidateMap.entrySet().iterator();
            while (itr.hasNext()) {
                Map.Entry<ReplacementEffect, List<Map<AbilityKey, Object>>> entry = itr.next();
                if (entry.getKey() == re) continue;
                if (entry.getValue().contains(runParams)) {
                    entry.getValue().remove(runParams);
                    if (entry.getValue().isEmpty()) {
                        itr.remove();
                    }
                }
            }
            // Add updated event to possible replacers
            if (res == ReplacementResult.Updated || apiType == ApiType.ReplaceSplitDamage) {
                Map<ReplacementEffect, List<Map<AbilityKey, Object>>> newReplaceCandidateMap = replaceCandidateMap;
                if (!target.equals(newTarget)) {
                    PlayerCollection players = game.getPlayersInTurnOrder();
                    int playerIndex = newTarget instanceof Player ? players.indexOf(((Player) newTarget)) :
                                       players.indexOf(((Card) newTarget).getController());
                    newReplaceCandidateMap = replaceDamageList.get(playerIndex);
                }

                List<ReplacementEffect> reList = getReplacementList(ReplacementType.DamageDone, runParams, ReplacementLayer.Other);
                for (ReplacementEffect newRE : reList) {
                    // Skip if this has already been executed by given replacement effect
                    if (executedDamageMap.containsKey(newRE) && executedDamageMap.get(newRE).contains(runParams)) {
                        continue;
                    }
                    if (!newReplaceCandidateMap.containsKey(newRE)) {
                        newReplaceCandidateMap.put(newRE, new ArrayList<>());
                    }
                    List<Map<AbilityKey, Object>> runParamList = newReplaceCandidateMap.get(newRE);
                    runParamList.add(runParams);
                }
            }
            // Add old updated event too for ReplaceSplitDamage
            if (apiType == ApiType.ReplaceSplitDamage && res == ReplacementResult.Updated) {
                oldParams = AbilityKey.newMap(runParams);
                oldParams.put(AbilityKey.Affected, target);
                oldParams.put(AbilityKey.DamageAmount, damage - newDamage);
                List<ReplacementEffect> reList = getReplacementList(ReplacementType.DamageDone, oldParams, ReplacementLayer.Other);
                for (ReplacementEffect newRE : reList) {
                    if (!replaceCandidateMap.containsKey(newRE)) {
                        replaceCandidateMap.put(newRE, new ArrayList<>());
                    }
                    List<Map<AbilityKey, Object>> runParamList = replaceCandidateMap.get(newRE);
                    runParamList.add(oldParams);
                }
            }
        }

        @SuppressWarnings("unchecked")
        Map<ReplacementEffect, ReplacementResult> resultMap = (Map<ReplacementEffect, ReplacementResult>) runParams.get(AbilityKey.ReplacementResultMap);
        resultMap.put(re, res);

        // Update damage map and prevent map
        switch (res) {
            case NotReplaced:
                break;
            case Updated:
                if (apiType == ApiType.ReplaceSplitDamage) {
                    // the new target can be the same one
                    damageMap.put(source, target, -newDamage);
                    damageMap.put(source, newTarget, newDamage);
                } else if (target.equals(newTarget)) { // check if this is still the affected card or player
                    damageMap.put(source, target, newDamage - damage);
                } else {
                    damageMap.remove(source, target);
                    damageMap.put(source, newTarget, newDamage);
                }
                if (apiType == ApiType.ReplaceDamage) {
                    preventMap.put(source, target, damage - newDamage);
                    // Record prevented amount
                    setPreventedAmount(runParams, re, damage - newDamage);
                }
                break;
            default:
                final Integer total = damageMap.get(source, target);
                if (total != null && total > damage) {
                    damageMap.put(source, target, -damage); // the other part of the source's damage stays
                } else {
                    damageMap.remove(source, target);
                }
                if (apiType == ApiType.ReplaceDamage ||
                        (mapParams.containsKey("Prevent") && mapParams.get("Prevent").equals("True")) ||
                        mapParams.containsKey("PreventionEffect")) {
                    preventMap.put(source, target, damage);
                    // Record prevented amount
                    setPreventedAmount(runParams, re, damage);
                }
                if (apiType == ApiType.ReplaceSplitDamage) {
                    damageMap.put(source, newTarget, newDamage);
                }
        }

        // Put run params into executed param list so this replacement effect won't handle them again
        // (For example, if the damage is redirected back)
        executedParamList.add(runParams);
        if (apiType == ApiType.ReplaceSplitDamage) {
            executedParamList.add(oldParams);
        }

        // Log the replacement effect
        if (res != ReplacementResult.NotReplaced) {
            String message = re.getDescription();
            if (!StringUtils.isEmpty(message)) {
                game.fireEvent(new GameEventAddLog(GameLogEntryType.EFFECT_REPLACED, message));
            }
        }
    }

    /**
     * The ability of the chain that changes the damage event itself, so what comes before it can't be buffered.
     * Not always the first one, e.g. Goblin Bowling Team rolls a die for the new amount.
     */
    private static SpellAbility getDamageReplacingAbility(SpellAbility sa) {
        for (; sa != null; sa = sa.getSubAbility()) {
            final ApiType apiType = sa.getApi();
            if (apiType == ApiType.ReplaceDamage || apiType == ApiType.ReplaceSplitDamage || apiType == ApiType.ReplaceEffect) {
                return sa;
            }
        }
        return null;
    }

    private void executeReplaceDamageBufferedSA(Map<ReplacementEffect, List<Map<AbilityKey, Object>>> executedDamageMap) {
        for (Map.Entry<ReplacementEffect, List<Map<AbilityKey, Object>>> entry : executedDamageMap.entrySet()) {
            ReplacementEffect re = entry.getKey();
            if (re.getOverridingAbility() == null) {
                continue;
            }
            SpellAbility bufferedSA = re.getOverridingAbility();
            final SpellAbility replacingSA = getDamageReplacingAbility(bufferedSA);
            if (replacingSA != null) {
                bufferedSA = replacingSA.getSubAbility();
                if (bufferedSA == null) {
                    continue;
                }
            }

            List<Map<AbilityKey, Object>> executedParamList = entry.getValue();
            if (executedParamList.isEmpty()) {
                continue;
            }

            Map<String, String> mapParams = re.getMapParams();
            boolean isPrevention = (mapParams.containsKey("Prevent") && mapParams.get("Prevent").equals("True")) || mapParams.containsKey("PreventionEffect");
            boolean executePerSource = mapParams.containsKey("ExecuteMode") && mapParams.get("ExecuteMode").equals("PerSource");
            boolean executePerTarget = mapParams.containsKey("ExecuteMode") && mapParams.get("ExecuteMode").equals("PerTarget");

            while (!executedParamList.isEmpty()) {
                Map<AbilityKey, Object> runParams = AbilityKey.newMap();
                List<Card> damageSourceList = new ArrayList<>();
                List<GameEntity> affectedList = new ArrayList<>();
                int damageSum = 0;

                Iterator<Map<AbilityKey, Object>> itr = executedParamList.iterator();
                while (itr.hasNext()) {
                    Map<AbilityKey, Object> executedParams = itr.next();

                    @SuppressWarnings("unchecked")
                    Map<ReplacementEffect, ReplacementResult> resultMap = (Map<ReplacementEffect, ReplacementResult>) executedParams.get(AbilityKey.ReplacementResultMap);
                    ReplacementResult res = resultMap.get(re);
                    if (res == ReplacementResult.NotReplaced && (!isPrevention || Boolean.FALSE.equals(executedParams.get(AbilityKey.NoPreventDamage)))) {
                        itr.remove();
                        continue;
                    }

                    Card source = (Card) executedParams.get(AbilityKey.DamageSource);
                    if (executePerSource && !damageSourceList.isEmpty() && !damageSourceList.contains(source)) {
                        continue;
                    }

                    GameEntity target = (GameEntity) executedParams.get(AbilityKey.Affected);
                    if (executePerTarget && !affectedList.isEmpty() && !affectedList.contains(target)) {
                        continue;
                    }

                    itr.remove();
                    int damage = isPrevention ? getPreventedAmount(executedParams, re) : (int) executedParams.get(AbilityKey.DamageAmount);
                    if (!damageSourceList.contains(source)) {
                        damageSourceList.add(source);
                    }
                    if (!affectedList.contains(target)) {
                        affectedList.add(target);
                    }
                    damageSum += damage;
                }

                if (damageSum > 0) {
                    runParams.put(AbilityKey.DamageSource, damageSourceList.size() > 1 ? damageSourceList : damageSourceList.get(0));
                    runParams.put(AbilityKey.Affected, affectedList.size() > 1 ? affectedList : affectedList.get(0));
                    runParams.put(AbilityKey.DamageAmount, damageSum);

                    re.setReplacingObjects(runParams, re.getOverridingAbility());
                    bufferedSA.setActivatingPlayer(re.getHostCard().getController());
                    AbilityUtils.resolve(bufferedSA);
                }
            }
        }
    }

    // several effects may each prevent a part of the same damage
    @SuppressWarnings("unchecked")
    private static Map<ReplacementEffect, Integer> getPreventedAmounts(Map<AbilityKey, Object> runParams) {
        return (Map<ReplacementEffect, Integer>) runParams.getOrDefault(AbilityKey.PreventedAmount, Map.of());
    }

    private static int getPreventedAmount(Map<AbilityKey, Object> runParams, ReplacementEffect re) {
        return getPreventedAmounts(runParams).getOrDefault(re, 0);
    }

    private static void setPreventedAmount(Map<AbilityKey, Object> runParams, ReplacementEffect re, int amount) {
        // a copy, because the two parts of a split damage start with the same map
        final Map<ReplacementEffect, Integer> amounts = new HashMap<>(getPreventedAmounts(runParams));
        amounts.put(re, amount);
        runParams.put(AbilityKey.PreventedAmount, amounts);
    }

    public void runReplaceDamage(final boolean isCombat, final CardDamageTable damageMap, final CardDamageTable preventMap,
                                 final GameEntityCounterTable counterTable, final SpellAbility cause) {
        PlayerCollection players = game.getPlayersInTurnOrder();
        for (int i = 0; i < players.size(); i++) {
            replaceDamageList.add(new HashMap<>());
        }

        // Map of all executed replacement effect for DamageDone event, including run params
        Map<ReplacementEffect, List<Map<AbilityKey, Object>>> executedDamageMap = new HashMap<>();

        // First, gather all possible replacement effects
        getPossibleReplaceDamageList(players, isCombat, damageMap, cause);

        // Next, handle replacement effects in APNAP order
        // Handle "Prevented this way" and abilities like "Phantom Nomad", by buffer the replaced SA
        // and only run them after all prevention and redirection effects are processed.
        while (true) {
            Player decider = null;
            Map<ReplacementEffect, List<Map<AbilityKey, Object>>> replaceCandidateMap = null;
            for (int i = 0; i < players.size(); i++) {
                if (replaceDamageList.get(i).isEmpty()) continue;
                decider = players.get(i);
                replaceCandidateMap = replaceDamageList.get(i);
                break;
            }
            if (replaceCandidateMap == null) {
                break;
            }

            List<ReplacementEffect> possibleReplacers = new ArrayList<>(replaceCandidateMap.keySet());
            // TODO should be able to choose different order for each entity
            ReplacementEffect chosenRE = decider.getController().chooseSingleReplacementEffect(possibleReplacers);
            List<Map<AbilityKey, Object>> runParamList = replaceCandidateMap.get(chosenRE);

            if (!executedDamageMap.containsKey(chosenRE)) {
                executedDamageMap.put(chosenRE, new ArrayList<>());
            }

            // Run all possible events for chosen replacement effect
            chosenRE.setHasRun(true);
            SpellAbility effectSA = chosenRE.getOverridingAbility();
            ApiType apiType = null;
            SpellAbility bufferedSA = effectSA;
            final SpellAbility replacingSA = getDamageReplacingAbility(effectSA);
            boolean needRestoreSubSA = false;
            boolean needDivideShield = false;
            boolean needChooseSource = false;
            int shieldAmount = 0;
            if (effectSA != null) {
                apiType = effectSA.getApi();
                // Temporary remove sub ability from ReplaceDamage, ReplaceSplitDamage and ReplaceEffect API so they could be run later
                if (replacingSA != null) {
                    bufferedSA = replacingSA.getSubAbility();
                    if (bufferedSA != null) {
                        needRestoreSubSA = true;
                        replacingSA.setSubAbility(null);
                    }
                }

                // Determine if need to divide shield among affected entity and
                // determine if the prevent next N damage shield is large enough to replace all damage
                if ((chosenRE.hasParam("PreventionEffect") && chosenRE.getParam("PreventionEffect").equals("NextN"))
                        || apiType == ApiType.ReplaceSplitDamage) {
                    if (apiType == ApiType.ReplaceDamage) {
                        shieldAmount = AbilityUtils.calculateAmount(effectSA.getHostCard(), effectSA.getParamOrDefault("Amount", "1"), effectSA);
                    } else if (apiType == ApiType.ReplaceSplitDamage) {
                        shieldAmount = AbilityUtils.calculateAmount(effectSA.getHostCard(), effectSA.getParamOrDefault("VarName", "1"), effectSA);
                    }
                    int damageAmount = 0;
                    boolean hasMultipleSource = false;
                    boolean hasMultipleTarget = false;
                    Card firstSource = null;
                    GameEntity firstTarget = null;
                    for (Map<AbilityKey, Object> runParams : runParamList) {
                        // Only count damage that can be prevented
                        if (apiType == ApiType.ReplaceDamage && Boolean.TRUE.equals(runParams.get(AbilityKey.NoPreventDamage))) continue;
                        damageAmount += (int) runParams.get(AbilityKey.DamageAmount);
                        if (firstSource == null) {
                            firstSource = (Card) runParams.get(AbilityKey.DamageSource);
                        } else if (!firstSource.equals(runParams.get(AbilityKey.DamageSource))) {
                            hasMultipleSource = true;
                        }
                        if (firstTarget == null) {
                            firstTarget = (GameEntity) runParams.get(AbilityKey.Affected);
                        } else if (!firstTarget.equals(runParams.get(AbilityKey.Affected))) {
                            hasMultipleTarget = true;
                        }
                    }
                    if (damageAmount > shieldAmount && runParamList.size() > 1) {
                        if (hasMultipleSource)
                            needChooseSource = true;
                        if (effectSA.hasParam("DivideShield") && hasMultipleTarget)
                            needDivideShield = true;
                    }
                }
            }

            // Ask the decider to divide shield among affected damage target
            Map<GameEntity, Integer> shieldMap = null;
            if (needDivideShield) {
                Map<GameEntity, Integer> affected = new HashMap<>();
                for (Map<AbilityKey, Object> runParams : runParamList) {
                    GameEntity target = (GameEntity) runParams.get(AbilityKey.Affected);
                    Integer damage = (Integer) runParams.get(AbilityKey.DamageAmount);
                    affected.merge(target, damage, SaturatingMath::add);
                }
                shieldMap = decider.getController().divideShield(chosenRE.getHostCard(), affected, shieldAmount);
            }

            // CR 615.7
            // If damage would be dealt to the shielded permanent or player by two or more applicable sources at the same time,
            // the player or the controller of the permanent chooses which damage the shield prevents.
            if (needChooseSource) {
                CardCollection sourcesToChooseFrom = new CardCollection();
                for (Map<AbilityKey, Object> runParams : runParamList) {
                    if (apiType == ApiType.ReplaceDamage && Boolean.TRUE.equals(runParams.get(AbilityKey.NoPreventDamage))) continue;
                    sourcesToChooseFrom.add((Card) runParams.get(AbilityKey.DamageSource));
                }
                final String choiceTitle = Localizer.getInstance().getMessage("lblChooseSource") + " ";
                while (shieldAmount > 0 && !sourcesToChooseFrom.isEmpty()) {
                    Card source = decider.getController().chooseSingleEntityForEffect(sourcesToChooseFrom, effectSA, choiceTitle, null);
                    sourcesToChooseFrom.remove(source);
                    Iterator<Map<AbilityKey, Object>> itr = runParamList.iterator();
                    while (itr.hasNext()) {
                        Map<AbilityKey, Object> runParams = itr.next();
                        if (source.equals(runParams.get(AbilityKey.DamageSource))) {
                            itr.remove();
                            if (shieldMap != null) {
                                GameEntity target = (GameEntity) runParams.get(AbilityKey.Affected);
                                if (shieldMap.containsKey(target) && shieldMap.get(target) > 0) {
                                    Integer dividedShieldAmount = shieldMap.get(target);
                                    runParams.put(AbilityKey.DividedShieldAmount, dividedShieldAmount);
                                    shieldAmount -= dividedShieldAmount;
                                } else {
                                    continue;
                                }
                            } else {
                                shieldAmount -= (int) runParams.get(AbilityKey.DamageAmount);
                            }
                            if (!runParams.containsKey(AbilityKey.ReplacementResultMap)) {
                                Map<ReplacementEffect, ReplacementResult> resultMap = new HashMap<>();
                                runParams.put(AbilityKey.ReplacementResultMap, resultMap);
                            }
                            runSingleReplaceDamageEffect(chosenRE, runParams, replaceCandidateMap, executedDamageMap, decider, damageMap, preventMap);
                        }
                    }
                }
            } else {
                for (Map<AbilityKey, Object> runParams : runParamList) {
                    if (shieldMap != null) {
                        GameEntity target = (GameEntity) runParams.get(AbilityKey.Affected);
                        if (shieldMap.containsKey(target) && shieldMap.get(target) > 0) {
                            Integer dividedShieldAmount = shieldMap.get(target);
                            runParams.put(AbilityKey.DividedShieldAmount, dividedShieldAmount);
                        } else {
                            continue;
                        }
                    }
                    if (!runParams.containsKey(AbilityKey.ReplacementResultMap)) {
                        Map<ReplacementEffect, ReplacementResult> resultMap = new HashMap<>();
                        runParams.put(AbilityKey.ReplacementResultMap, resultMap);
                    }
                    runSingleReplaceDamageEffect(chosenRE, runParams, replaceCandidateMap, executedDamageMap, decider, damageMap, preventMap);
                }
            }

            // Restore temporary removed SA
            if (needRestoreSubSA) {
                replacingSA.setSubAbility((AbilitySub)bufferedSA);
            }
            chosenRE.setHasRun(false);
            replaceCandidateMap.remove(chosenRE);
        }

        replaceDamageList.clear();

        // Finally, run all buffered SA to finish the replacement processing
        executeReplaceDamageBufferedSA(executedDamageMap);
    }

    /**
     *
     * Creates an instance of the proper replacement effect object based on raw
     * script.
     *
     * @param repParse
     *            A raw line of script
     * @param host
     *            The cards that hosts the replacement effect.
     * @return A finished instance
     */
    public static ReplacementEffect parseReplacement(final String repParse, final Card host, final boolean intrinsic) {
        return parseReplacement(repParse, host, intrinsic, host);
    }
    public static ReplacementEffect parseReplacement(final String repParse, final Card host, final boolean intrinsic, final IHasSVars sVarHolder) {
        return ReplacementHandler.parseReplacement(AbilityFactory.getMapParams(repParse), host, intrinsic, sVarHolder);
    }

    /**
     *
     * Creates an instance of the proper replacement effect object based on a
     * parsed script.
     *
     * @param mapParams
     *            The parsed script
     * @param host
     *            The card that hosts the replacement effect
     * @return The finished instance
     */
    private static ReplacementEffect parseReplacement(final Map<String, String> mapParams, final Card host, final boolean intrinsic, final IHasSVars sVarHolder) {
        final ReplacementType rt = ReplacementType.smartValueOf(mapParams.get("Event"));
        ReplacementEffect ret = rt.createReplacement(mapParams, host, intrinsic);

        String activeZones = mapParams.get("ActiveZones");
        if (null != activeZones) {
            ret.setActiveZone(EnumSet.copyOf(ZoneType.listValueOf(activeZones)));
        }

        if (mapParams.containsKey("ReplaceWith") && sVarHolder != null) {
            ret.setOverridingAbility(AbilityFactory.getAbility(host, mapParams.get("ReplaceWith"), sVarHolder));
        }

        if (sVarHolder instanceof CardState) {
            ret.setCardState((CardState)sVarHolder);
        } else if (sVarHolder instanceof CardTraitBase) {
            ret.setCardState(((CardTraitBase)sVarHolder).getCardState());
        }
        return ret;
    }

    /**
     * Helper function to check if a phase would be skipped for AI.
     */
    public boolean wouldPhaseBeSkipped(final Player player, final PhaseType phase) {
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(player);
        repParams.put(AbilityKey.Phase, phase);
        List<ReplacementEffect> list = getReplacementList(ReplacementType.BeginPhase, repParams, ReplacementLayer.Control);
        if (list.isEmpty()) {
            return false;
        }
        return true;
    }

    /**
     * Helper function to check if an extra turn would be skipped for AI.
     */
    public boolean wouldExtraTurnBeSkipped(final Player player) {
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(player);
        repParams.put(AbilityKey.ExtraTurn, true);
        List<ReplacementEffect> list = getReplacementList(ReplacementType.BeginTurn, repParams, ReplacementLayer.Other);
        if (list.isEmpty()) {
            return false;
        }
        return true;
    }

    /**
     * Helper function to get total prevention shield amount (limited to "prevent next N damage effects")
     * @param o Affected game entity object
     * @return total shield amount
     */
    public int getTotalPreventionShieldAmount(GameEntity o) {
        final List<ReplacementEffect> list = Lists.newArrayList();
        game.forEachCardInGame(new Visitor<Card>() {
            @Override
            public boolean visit(Card c) {
                for (final ReplacementEffect re : c.getReplacementEffects()) {
                    if (re.getMode() == ReplacementType.DamageDone
                            && re.getLayer() == ReplacementLayer.Other
                            && re.hasParam("PreventionEffect")
                            && re.zonesCheck(game.getZoneOf(c))
                            && re.getOverridingAbility() != null
                            && re.getOverridingAbility().getApi() == ApiType.ReplaceDamage
                            && re.matchesValidParam("ValidTarget", o)) {
                        list.add(re);
                    }
                }
                return true;
            }

        });

        int totalAmount = 0;
        for (ReplacementEffect re : list) {
            SpellAbility sa = re.getOverridingAbility();
            if (sa.hasParam("Amount")) {
                String varValue = sa.getParam("Amount");
                if (StringUtils.isNumeric(varValue)) {
                    totalAmount += Integer.parseInt(varValue);
                } else {
                    varValue = sa.getSVar(varValue);
                    if (varValue.startsWith("Number$")) {
                        totalAmount += Integer.parseInt(varValue.substring(7));
                    }
                }
            }
        }
        return totalAmount;
    }

    /**
     * Helper function to check if combat damage is prevented this turn (fog effect)
     * @return true if there is some resolved fog effect
     */
    public final boolean isPreventCombatDamageThisTurn() {
        // a fog effect can only be active from a zone in STATIC_ABILITIES_SOURCE_ZONES
        // (zonesCheck below rejects other zones), so don't scan libraries and hands
        for (final Card c : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final ReplacementEffect re : c.getReplacementEffects()) {
                if (re.getMode() == ReplacementType.DamageDone
                        && re.getLayer() == ReplacementLayer.Other
                        && "True".equals(re.getParam("Prevent"))
                        && "True".equals(re.getParam("IsCombat"))
                        && !re.hasParam("ValidSource") && !re.hasParam("ValidTarget")
                        && re.zonesCheck(game.getZoneOf(c))) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isReplacing() {
        return !hasRun.isEmpty();
    }
}
