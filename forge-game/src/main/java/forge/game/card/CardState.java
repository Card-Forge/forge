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
package forge.game.card;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.collect.Maps;
import forge.card.*;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.CardTraitBase;
import forge.game.GameObject;
import forge.game.IHasSVars;
import forge.game.ability.AbilityFactory;
import forge.game.ability.ApiType;
import forge.game.card.CardView.CardStateView;
import forge.game.cost.Cost;
import forge.game.keyword.IKeywordsChange;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordCollection;
import forge.game.keyword.KeywordInterface;
import forge.game.keyword.KeywordWithType;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.LandAbility;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellPermanent;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.util.CardTranslation;
import forge.util.ITranslatable;
import forge.util.IterableUtil;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;
import forge.util.collect.FSnapshotTable;
import io.sentry.Breadcrumb;
import io.sentry.Sentry;

import org.apache.commons.lang3.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

public class CardState implements GameObject, IHasSVars, ITranslatable {
    private String name = "";
    private CardType type = new CardType(false);
    private CardTypeView changedType = null;
    private ManaCost manaCost = ManaCost.NO_COST;
    // Track mana cost after adjustments from perpetual cost-changing effects for display
    private ManaCost perpetualAdjustedManaCost = null;
    private ColorSet color = ColorSet.C;
    private String oracleText = "";
    private String functionalVariantName = null;
    private String flavorName = null;
    private int basePower = 0;
    private int baseToughness = 0;
    private String basePowerString = null;
    private String baseToughnessString = null;
    private String baseLoyalty = "";
    private String baseDefense = "";
    private KeywordCollection intrinsicKeywords = new KeywordCollection();
    private Set<Integer> attractionLights = null;
    private String powerModifier = "";
    private String toughnessModifier = "";

    private final FCollection<SpellAbility> abilities = new FCollection<>();
    private FCollection<Trigger> triggers = new FCollection<>();
    private FCollection<ReplacementEffect> replacementEffects = new FCollection<>();
    private FCollection<StaticAbility> staticAbilities = new FCollection<>();
    // bumped after every change of staticAbilities (see getStaticAbilities)
    private int staticAbilitiesVersion = 0;
    private volatile StaticAbilitiesCache staticCache = null;
    // bumped after every change of replacementEffects (see getReplacementEffects)
    private int replacementEffectsVersion = 0;
    private volatile ReplacementEffectsCache replacementCacheRules = null;
    private volatile ReplacementEffectsCache replacementCacheNoRules = null;
    private String imageKey = "";
    private Map<String, String> sVars = Maps.newTreeMap();
    private Map<String, SpellAbility> abilityForTrigger = Maps.newHashMap();

    private KeywordCollection cachedKeywords = new KeywordCollection();

    private CardRarity rarity = CardRarity.Unknown;
    private List<CardRarity> additionalRarities = new ArrayList<>();
    private String setCode = CardEdition.UNKNOWN_CODE;
    private List<String> additionalSetCodes = new ArrayList<>();

    private final CardStateView view;
    private final Card card;

    private SpellAbility landAbility;
    private SpellAbility auraAbility;
    private SpellAbility permanentAbility;

    private Map<MagicColor.Color, SpellAbility> landManaAbilities = Maps.newEnumMap(MagicColor.Color.class);

    private ReplacementEffect loyaltyRep;
    private ReplacementEffect defenseRep;
    private ReplacementEffect sagaRep;
    private ReplacementEffect adventureRep;
    private ReplacementEffect omenRep;
    private ReplacementEffect vengeanceRep;

    private SpellAbility manifestUp;
    private SpellAbility cloakUp;

    // wrapped in a List so it can be reused directly
    private List<LandTraitChanges> landTraitChanges = List.of(new LandTraitChanges(this));

    public CardState(Card card, CardStateName name) {
        this(card.getView().createAlternateState(name), card);
    }

    public CardState(CardStateView view0, Card card0) {
        view = view0;
        card = card0;
        view.updateRarity(this);
        view.updateSetCode(this);
    }

    public CardStateView getView() {
        return view;
    }

    public Card getCard() {
        return card;
    }

    public final String getName() {
        return name;
    }
    public final void setName(final String name0) {
        name = name0;
        view.updateName(this);
    }

    public CardStateName getStateName() {
        return this.getView().getState();
    }

    @Override
    public String toString() {
        return name + " (" + view.getState() + ")";
    }

    public CardTypeView getTypeWithChanges() {
        return Objects.requireNonNullElse(this.changedType, getType());
    }

    public void updateTypes() {
        this.changedType = getType().getTypeWithChanges(card.getChangedCardTypes());
    }
    public void updateTypesForView() {
        view.updateType(this);
    }

    public final CardTypeView getType() {
        return type;
    }
    public final void addType(String type0) {
        if (type.add(type0)) {
            updateTypes();
            updateTypesForView();
        }
    }
    public final void addType(Iterable<String> type0) {
        if (type.addAll(type0)) {
            updateTypes();
            updateTypesForView();
        }
    }
    public final void setType(final CardType type0) {
        if (type0 == type) {
            // Logic below would incorrectly clear the type if it's the same object.
            return;
        }
        if (type0.isEmpty() && type.isEmpty()) { return; }
        type.clear();
        type.addAll(type0);
        updateTypes();
        updateTypesForView();
    }

    public final void removeType(final CardType.Supertype st) {
        if (type.remove(st)) {
            updateTypes();
            updateTypesForView();
        }
    }

    public final void removeCardTypes(boolean sanisfy) {
        type.removeCardTypes();
        if (sanisfy) {
            type.sanisfySubtypes();
        }

        updateTypes();
        updateTypesForView();
    }

    public final void setCreatureTypes(Collection<String> ctypes) {
        if (type.setCreatureTypes(ctypes)) {
            updateTypes();
            updateTypesForView();
        }
    }

    public final ManaCost getManaCost() {
        return manaCost;
    }
    public final void setManaCost(final ManaCost manaCost0) {
        manaCost = manaCost0;
        view.updateManaCost(this);
    }

    /**
     * Calculate and save the value of the mana cost adjusted by any perpetual raise/lower cost
     * effects for display.
     */
    public void calculatePerpetualAdjustedManaCost() {
        // If the total amount reduced is more than the generic mana cost,
        // keep track of the extra in case it could be applied to an X cost
        if (getCard() == null || getCard().getGame() == null
                || (manaCost.getGenericCost() == 0 && manaCost.getShardCount(ManaCostShard.X) == 0)) {
            return;
        }

        int genericCostAdjustment = 0;
        for (final StaticAbility stAb : getStaticAbilities()) {
            // Only collect perpetual cost changes to this card (not cost changes that this card applies to other cards)
            if ("Card.Self".equals(stAb.getParam("ValidCard"))) {
                int reduceOrRaise = 0;
                if (stAb.checkMode(StaticAbilityMode.ReduceCost)) {
                    reduceOrRaise = 1;
                } else if (stAb.checkMode(StaticAbilityMode.RaiseCost)) {
                    reduceOrRaise = -1;
                }
                if (reduceOrRaise != 0) {
                    try {
                        genericCostAdjustment += Integer.parseInt(stAb.getParamOrDefault("Amount", "1")) * reduceOrRaise;
                    } catch (NumberFormatException e) {
                        // We only care about adjustments with a specific numeric value
                    }
                }
            }
        }

        if (genericCostAdjustment == 0) {
            return;
        }

        // This doesn't work on hybrid generic costs
        int newGeneric = manaCost.getGenericCost() - genericCostAdjustment;
        // Apply negative cost adjustments to cards with an X cost only.
        // While this could be done for regular cards as well (to potentially offset other cost-increasing effects)
        // it would rarely matter and would require changing the "no_cost" flag in ManaCost from -1
        // otherwise a -1 generic adjustment will get interpreted as "no_cost"
        if (manaCost.getShardCount(ManaCostShard.X) == 0) {
            newGeneric = Math.max(0, newGeneric);
        }

        // Replace the original generic mana cost with the adjusted value
        perpetualAdjustedManaCost = new ManaCost(
                (newGeneric != 0 ? newGeneric + " " : "") +
                        manaCost.getShortString().replace("" + manaCost.getGenericCost(), "")
        );
        view.updateManaCost(this);
    }

    public ManaCost getPerpetualAdjustedManaCost() {
        return perpetualAdjustedManaCost == null ? getManaCost() : perpetualAdjustedManaCost;
    }

    public final ColorSet getColor() {
        return color;
    }
    public final void addColor(final ColorSet color) {
        this.color = ColorSet.combine(this.color, color);
        view.updateColors(card);
    }
    public final void setColor(final ColorSet color) {
        this.color = color;
        view.updateColors(card);
    }

    public String getOracleText() {
        return oracleText;
    }
    public void setOracleText(final String oracleText) {
        this.oracleText = oracleText;
        view.setOracleText(oracleText);
    }

    public String getFunctionalVariantName() {
        return functionalVariantName;
    }
    public void setFunctionalVariantName(String functionalVariantName) {
        if(functionalVariantName != null && functionalVariantName.isEmpty())
            functionalVariantName = null;
        this.functionalVariantName = functionalVariantName;
        view.setFunctionalVariantName(functionalVariantName);
    }

    public String getFlavorName() {
        return flavorName;
    }
    public void setFlavorName(String flavorName) {
        this.flavorName = flavorName;
        view.updateName(this);
    }

    public final int getBasePower() {
        return basePower;
    }
    public final void setBasePower(final int basePower0) {
        if (basePower == basePower0) { return; }
        basePower = basePower0;
        view.updatePower(this);
    }

    public final int getBaseToughness() {
        return baseToughness;
    }
    public final void setBaseToughness(final int baseToughness0) {
        if (baseToughness == baseToughness0) { return; }
        baseToughness = baseToughness0;
        view.updateToughness(this);
    }

    // values that are printed on card
    public final String getBasePowerString() {
        return basePowerString;
    }
    public final String getBaseToughnessString() {
        return baseToughnessString;
    }

    // values that are printed on card
    public final void setBasePowerString(final String s) {
        basePowerString = s;
    }
    public final void setBaseToughnessString(final String s) {
        baseToughnessString = s;
    }

    public final boolean hasPrintedPT() {
        return !StringUtils.isEmpty(basePowerString) || !StringUtils.isEmpty(baseToughnessString);
    }

    public String getBaseLoyalty() {
        return baseLoyalty;
    }
    public final void setBaseLoyalty(final String string) {
        baseLoyalty = string;
        view.updateLoyalty(this);
    }

    public String getBaseDefense() { return baseDefense; }
    public final void setBaseDefense(final String string) {
        baseDefense = string;
        view.updateDefense(this);
    }

    public Set<Integer> getAttractionLights() {
        return this.attractionLights;
    }
    public final void setAttractionLights(Set<Integer> attractionLights) {
        this.attractionLights = attractionLights;
        view.updateAttractionLights(this);
    }

    public String getPowerModifier() {
        return this.powerModifier;
    }
    public void setPowerModifier(String powerModifier) {
        this.powerModifier = powerModifier;
        view.updatePowerModifier(this);
    }
    public String getToughnessModifier() {
        return toughnessModifier;
    }
    public void setToughnessModifier(String toughnessModifier) {
        this.toughnessModifier = toughnessModifier;
        view.updateToughnessModifier(this);
    }

    public final KeywordCollection getCachedKeywords() {
        return cachedKeywords;
    }

    public final Collection<KeywordInterface> getCachedKeyword(final Keyword keyword) {
        return cachedKeywords.getValues(keyword);
    }

    public final void setCachedKeywords(final KeywordCollection col) {
        cachedKeywords = col;
    }

    public final boolean hasKeyword(Keyword key) {
        return cachedKeywords.contains(key);
    }

    public final Collection<KeywordInterface> getIntrinsicKeywords() {
        return intrinsicKeywords.getValues();
    }
    public final boolean hasIntrinsicKeyword(String k) {
        return intrinsicKeywords.contains(k);
    }
    public final boolean hasIntrinsicKeyword(Keyword k) {
        return intrinsicKeywords.contains(k);
    }
    public final void setIntrinsicKeywords(final Iterable<KeywordInterface> intrinsicKeyword0, final boolean lki) {
        intrinsicKeywords.clear();
        for (KeywordInterface k : intrinsicKeyword0) {
            intrinsicKeywords.insert(k.copy(card, lki));
        }
        card.updateKeywordsCache(this);
    }

    public final KeywordInterface addIntrinsicKeyword(final String s, boolean initTraits) {
        if (s.trim().length() == 0) {
            return null;
        }
        KeywordInterface inst = null;
        try {
            inst = intrinsicKeywords.add(s);
        } catch (Exception e) {
            String msg = "CardState:addIntrinsicKeyword: failed to parse Keyword";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", card.getName());
            bread.setData("Keyword", s);
            Sentry.addBreadcrumb(bread);

            //rethrow
            throw new RuntimeException("Error in Keyword " + s + " for card " + card.getName(), e);
        }
        if (inst != null && initTraits) {
            inst.createTraits(card, true);
        }
        return inst;
    }
    public final boolean addIntrinsicKeywords(final Iterable<String> keywords) {
        return addIntrinsicKeywords(keywords, true);
    }
    public final boolean addIntrinsicKeywords(final Iterable<String> keywords, boolean initTraits) {
        boolean changed = false;
        for (String k : keywords) {
            if (addIntrinsicKeyword(k, initTraits) != null) {
                changed = true;
            }
        }
        return changed;
    }

    public final boolean removeIntrinsicKeyword(final String s) {
        return intrinsicKeywords.remove(s);
    }
    public final boolean removeIntrinsicKeyword(final KeywordInterface s) {
        return intrinsicKeywords.remove(s);
    }
    public final boolean removeIntrinsicKeyword(final Keyword k) {
        return intrinsicKeywords.removeAll(k);
    }

    public final FCollectionView<SpellAbility> getSpellAbilities() {
        FCollection<SpellAbility> newCol = new FCollection<>();
        updateSpellAbilities(newCol);
        newCol.addAll(abilities);
        card.updateSpellAbilities(newCol, this);
        return newCol;
    }
    public final FCollectionView<SpellAbility> getManaAbilities() {
        FCollection<SpellAbility> newCol = new FCollection<>();
        updateSpellAbilities(newCol);
        newCol.addAll(abilities);
        card.updateSpellAbilities(newCol, this);
        newCol.removeIf(Predicate.not(SpellAbility::isManaAbility));
        return newCol;
    }
    public final FCollectionView<SpellAbility> getNonManaAbilities() {
        FCollection<SpellAbility> newCol = new FCollection<>();
        updateSpellAbilities(newCol);
        newCol.addAll(abilities);
        card.updateSpellAbilities(newCol, this);
        newCol.removeIf(SpellAbility::isManaAbility);
        return newCol;
    }

    protected final void updateSpellAbilities(FCollection<SpellAbility> newCol) {
        // add Split to Original
        if (getStateName().equals(CardStateName.Original)) {
            if (getCard().hasState(CardStateName.LeftSplit)) {
                CardState leftState = getCard().getState(CardStateName.LeftSplit);
                newCol.addAll(leftState.abilities);
                leftState.updateSpellAbilities(newCol);
            }
            if (getCard().hasState(CardStateName.RightSplit)) {
                CardState rightState = getCard().getState(CardStateName.RightSplit);
                newCol.addAll(rightState.abilities);
                rightState.updateSpellAbilities(newCol);
            }
        }

        // SpellPermanent only for Original State
        switch(getStateName()) {
            case Backside:
                if (!getCard().isModal()) {
                    return;
                }
                break;
            case Original:
            case LeftSplit:
            case RightSplit:
            case SpecializeB:
            case SpecializeG:
            case SpecializeR:
            case SpecializeU:
            case SpecializeW:
                break;
            default:
                return;
        }
        // if card has left or right split, disable intrinsic Spell for original
        if (getStateName().equals(CardStateName.Original) && (getCard().hasState(CardStateName.LeftSplit) || getCard().hasState(CardStateName.RightSplit))) {
            return;
        }

        CardTypeView type = getTypeWithChanges();
        if (type.isLand()) {
            if (landAbility == null) {
                landAbility = new LandAbility(card, this);
            }
            newCol.add(landAbility);
        } else if (type.isAura()) {
            newCol.add(getAuraSpell());
        } else if (type.isPermanent()) {
            if (abilities.anyMatch(s -> (
                    s.isBasicSpell() && s.getSubAbility() == null && (ApiType.PermanentCreature.equals(s.getApi()) || ApiType.PermanentNoncreature.equals(s.getApi())))
            )) {
                return;
            }

            if (permanentAbility == null) {
                permanentAbility = new SpellPermanent(card, this);
            }
            newCol.add(permanentAbility);
        }
    }

    public SpellAbility getLandManaForColor(MagicColor.Color c) {
        return landManaAbilities.computeIfAbsent(c, a -> {
            String abString  = "AB$ Mana | Cost$ T | Produced$ " + a.getShortName() +
                    " | Secondary$ True | SpellDescription$ Add " + a.getSymbol() + ".";
            SpellAbility sa = AbilityFactory.getAbility(abString, this);
            sa.setIntrinsic(true); // always intrinsic
            return sa;
        });
    }

    public List<LandTraitChanges> getLandTraitChanges() { return this.landTraitChanges; }

    record LandTraitChanges(CardState state) implements ICardTraitChanges, IKeywordsChange
    {
        public List<SpellAbility> applySpellAbility(List<SpellAbility> list) {
            if (state.getCard().hasRemoveIntrinsic()) {
                list.clear();
            }
            CardTypeView type = state.getTypeWithChanges();
            if (!type.isLand()) {
                return list;
            }
            for (MagicColor.Color c : MagicColor.Color.values()) {
                if (c.getBasicLandType() == null) {
                    continue;
                }
                if (type.hasSubtype(c.getBasicLandType())) {
                    list.add(state.getLandManaForColor(c));
                }
            }
            return list;
        }
        public List<Trigger> applyTrigger(List<Trigger> list) {
            if (state.getCard().hasRemoveIntrinsic()) {
                list.clear();
            }
            return list;
        }
        public List<ReplacementEffect> applyReplacementEffect(List<ReplacementEffect> list) {
            if (state.getCard().hasRemoveIntrinsic()) {
                list.clear();
            }

            CardTypeView type = state.getTypeWithChanges();
            if (type.isPlaneswalker()) {
                list.add(state.getLoyaltyRep());
            }
            if (type.isBattle()) {
                list.add(state.getDefenseRep());
            }
            if (type.isSaga() && !state.hasKeyword(Keyword.READ_AHEAD)) {
                list.add(state.getSagaRep());
            }
            return list;
        }
        public List<StaticAbility> applyStaticAbility(List<StaticAbility> list) {
            if (state.getCard().hasRemoveIntrinsic()) {
                list.clear();
            }
            return list;
        }
        public void applyKeywords(KeywordCollection list) {
            if (state.getCard().hasRemoveIntrinsic()) {
                list.clear();
            }
        }
        public LandTraitChanges copy(Card host, boolean lki) { return this; }
    }

    public final Iterable<SpellAbility> getIntrinsicSpellAbilities() {
        return IterableUtil.filter(getSpellAbilities(), CardTraitBase::isIntrinsic);
    }

    public final SpellAbility getFirstAbility() {
        return Iterables.getFirst(getIntrinsicSpellAbilities(), null);
    }
    public final SpellAbility getFirstSpellAbility() {
        if (this.card.getCastSA() != null) {
            return this.card.getCastSA();
        }
        return Iterables.getFirst(getNonManaAbilities(), null);
    }

    public final SpellAbility getFirstSpellAbilityWithFallback() {
        SpellAbility sa = getFirstSpellAbility();
        CardTypeView type = getTypeWithChanges();
        if (sa != null || type.isLand()) {
            return sa;
        }
        // this happens if it's transformed backside (e.g. Disturbed)
        if (type.isAura()) {
            return getAuraSpell();
        }
        if (permanentAbility == null) {
            permanentAbility = new SpellPermanent(card, this);
        }
        return permanentAbility;
    }

    public final SpellAbility getAuraSpell() {
        CardTypeView type = getTypeWithChanges();
        if (!type.isAura()) {
            return null;
        }
        if (auraAbility == null) {
            String desc = "";
            String extra = "";
            for (KeywordInterface ki : this.getCachedKeyword(Keyword.ENCHANT)) {
                if (ki instanceof KeywordWithType kwt) {
                    desc = kwt.getTypeDescription();
                }
                break;
            }
            if (hasSVar("AttachAITgts")) {
                extra += " | AITgts$ " + getSVar("AttachAITgts");
            }
            if (hasSVar("AttachAILogic")) {
                extra += " | AILogic$ " + getSVar("AttachAILogic");
            }
            if (hasSVar("AttachAIValid")) { // TODO combine with AttachAITgts
                extra += " | AIValid$ " + getSVar("AttachAIValid");
            }
            String st = "SP$ Attach | ValidTgts$ Card.CanBeEnchantedBy,Player.CanBeEnchantedBy | TgtZone$ Battlefield,Graveyard | ValidTgtsDesc$ " + desc + extra;
            auraAbility = AbilityFactory.getAbility(st, this);
            auraAbility.setIntrinsic(true);
        }
        return this.auraAbility;
    }

    public final boolean hasSpellAbility(final SpellAbility sa) {
        return getSpellAbilities().contains(sa);
    }
    public final boolean hasSpellAbility(final int id) {
        for (SpellAbility sa : getSpellAbilities()) {
            if (id == sa.getId()) {
                return true;
            }
        }
        return false;
    }

    public final boolean addSpellAbility(final SpellAbility a) {
        return abilities.add(a);
    }

    public final FCollectionView<Trigger> getTriggers() {
        FCollection<Trigger> result = new FCollection<>(triggers);
        if (getStateName().equals(CardStateName.Original)) {
            if (getCard().hasState(CardStateName.LeftSplit))
                result.addAll(getCard().getState(CardStateName.LeftSplit).triggers);
            if (getCard().hasState(CardStateName.RightSplit))
                result.addAll(getCard().getState(CardStateName.RightSplit).triggers);
        }
        card.updateTriggers(result, this);
        return result;
    }

    public final boolean hasTrigger(final Trigger t) {
        return getTriggers().contains(t);
    }

    public final boolean hasTrigger(final int id) {
        for (final Trigger t : getTriggers()) {
            if (id == t.getId()) {
                return true;
            }
        }
        return false;
    }

    public final boolean addTrigger(final Trigger t) {
        return triggers.add(t);
    }

    /**
     * The merged static abilities are cached and re-validated on every read: the cache is only reused
     * while all of its inputs are unchanged, so no caller has to invalidate anything. Inputs:
     * this state's own list (and the split halves' lists for the Original state), the card's trait
     * change tables (Layer 3 by text, Layer 6), whether a Layer 4 effect removes intrinsic abilities
     * (land type changes), and the keyword collection.
     */
    public final FCollectionView<StaticAbility> getStaticAbilities() {
        final Object traits = FSnapshotTable.versionOf(card.getChangedCardTraits());
        final Object traitsByText = FSnapshotTable.versionOf(card.getChangedCardTraitsByText());
        if (traits == null || traitsByText == null) {
            return buildStaticAbilities(); // unknown table implementation: never cache
        }

        CardState left = null;
        CardState right = null;
        if (getStateName().equals(CardStateName.Original)) {
            if (getCard().hasState(CardStateName.LeftSplit))
                left = getCard().getState(CardStateName.LeftSplit);
            if (getCard().hasState(CardStateName.RightSplit))
                right = getCard().getState(CardStateName.RightSplit);
        }
        final int leftVersion = left == null ? -1 : left.staticAbilitiesStamp();
        final int rightVersion = right == null ? -1 : right.staticAbilitiesStamp();
        final int ownVersion = staticAbilitiesStamp();
        final boolean removeIntrinsic = card.hasRemoveIntrinsic();
        final KeywordCollection keywords = cachedKeywords;

        final StaticAbilitiesCache cache = staticCache;
        if (cache != null && cache.traits == traits && cache.traitsByText == traitsByText
                && cache.keywords == keywords && cache.removeIntrinsic == removeIntrinsic
                && cache.ownVersion == ownVersion
                && cache.leftVersion == leftVersion && cache.rightVersion == rightVersion) {
            return cache.value.shareCopy();
        }

        // the stamps above were taken before building, so a change during the build is caught on the next read
        final FCollection<StaticAbility> result = buildStaticAbilities();
        staticCache = new StaticAbilitiesCache(result, traits, traitsByText, keywords, removeIntrinsic,
                ownVersion, leftVersion, rightVersion);
        return result.shareCopy();
    }

    /**
     * Cache stamp of the static ability list: the manual counter plus the list's own change stamp, so the cache
     * also notices a mutation that bypasses addStaticAbility/removeStaticAbility/copyFrom (both only ever grow).
     */
    private int staticAbilitiesStamp() {
        return staticAbilitiesVersion + staticAbilities.version();
    }

    private FCollection<StaticAbility> buildStaticAbilities() {
        FCollection<StaticAbility> result = new FCollection<>(staticAbilities);
        if (getStateName().equals(CardStateName.Original)) {
            if (getCard().hasState(CardStateName.LeftSplit))
                result.addAll(getCard().getState(CardStateName.LeftSplit).staticAbilities);
            if (getCard().hasState(CardStateName.RightSplit))
                result.addAll(getCard().getState(CardStateName.RightSplit).staticAbilities);
        }
        card.updateStaticAbilities(result, this);
        return result;
    }

    /** Immutable holder so the cached list and the stamps it was built from are published together. */
    private static final class StaticAbilitiesCache {
        final FCollection<StaticAbility> value;
        final Object traits;
        final Object traitsByText;
        final KeywordCollection keywords;
        final boolean removeIntrinsic;
        final int ownVersion;
        final int leftVersion;
        final int rightVersion;

        StaticAbilitiesCache(FCollection<StaticAbility> value, Object traits, Object traitsByText,
                             KeywordCollection keywords, boolean removeIntrinsic, int ownVersion, int leftVersion, int rightVersion) {
            this.value = value;
            this.traits = traits;
            this.traitsByText = traitsByText;
            this.keywords = keywords;
            this.removeIntrinsic = removeIntrinsic;
            this.ownVersion = ownVersion;
            this.leftVersion = leftVersion;
            this.rightVersion = rightVersion;
        }
    }
    public final boolean addStaticAbility(StaticAbility stab) {
        final boolean changed = staticAbilities.add(stab);
        staticAbilitiesVersion++;
        return changed;
    }
    public final boolean removeStaticAbility(StaticAbility stab) {
        final boolean changed = staticAbilities.remove(stab);
        staticAbilitiesVersion++;
        return changed;
    }

    public FCollectionView<ReplacementEffect> getReplacementEffects() {
        return getReplacementEffects(true);
    }
    /**
     * Cached and re-validated on every read, like getStaticAbilities. Besides the stamps used there, the
     * hidden inputs (type flags, counters, ...) are evaluated on every read as a small bitmask and compared.
     */
    public FCollectionView<ReplacementEffect> getReplacementEffects(boolean rulesHost) {
        final Object traits = FSnapshotTable.versionOf(card.getChangedCardTraits());
        final Object traitsByText = FSnapshotTable.versionOf(card.getChangedCardTraitsByText());
        if (traits == null || traitsByText == null) {
            return buildReplacementEffects(rulesHost); // unknown table implementation: never cache
        }

        CardState left = null;
        CardState right = null;
        if (getStateName().equals(CardStateName.Original)) {
            if (getCard().hasState(CardStateName.LeftSplit))
                left = getCard().getState(CardStateName.LeftSplit);
            if (getCard().hasState(CardStateName.RightSplit))
                right = getCard().getState(CardStateName.RightSplit);
        }
        final int leftVersion = left == null ? -1 : left.replacementEffectsStamp();
        final int rightVersion = right == null ? -1 : right.replacementEffectsStamp();
        final int ownVersion = replacementEffectsStamp();
        final int flags = replacementFlags(rulesHost);
        final KeywordCollection keywords = cachedKeywords;

        final ReplacementEffectsCache cache = rulesHost ? replacementCacheRules : replacementCacheNoRules;
        if (cache != null && cache.traits == traits && cache.traitsByText == traitsByText
                && cache.keywords == keywords && cache.flags == flags
                && cache.ownVersion == ownVersion
                && cache.leftVersion == leftVersion && cache.rightVersion == rightVersion) {
            return cache.value.shareCopy();
        }

        // the stamps above were taken before building, so a change during the build is caught on the next read
        final FCollection<ReplacementEffect> result = buildReplacementEffects(rulesHost);
        final ReplacementEffectsCache fresh = new ReplacementEffectsCache(result, traits, traitsByText, keywords,
                flags, ownVersion, leftVersion, rightVersion);
        if (rulesHost) {
            replacementCacheRules = fresh;
        } else {
            replacementCacheNoRules = fresh;
        }
        return result.shareCopy();
    }

    /** Same as staticAbilitiesStamp(), for the replacement effect list. */
    private int replacementEffectsStamp() {
        return replacementEffectsVersion + replacementEffects.version();
    }

    /** Everything besides the tables, lists and keywords that decides what buildReplacementEffects returns. */
    private int replacementFlags(final boolean rulesHost) {
        int flags = card.hasRemoveIntrinsic() ? 1 : 0; // LandTraitChanges
        final CardTypeView typeWithChanges = getTypeWithChanges(); // LandTraitChanges
        if (typeWithChanges.isPlaneswalker()) flags |= 2;
        if (typeWithChanges.isBattle()) flags |= 4;
        if (typeWithChanges.isSaga()) flags |= 8;
        if (rulesHost) {
            if (type.hasSubtype("Adventure")) flags |= 16;
            if (type.hasSubtype("Omen")) flags |= 32;
            // Card.updateReplacementEffects
            if (card.getCounters(CounterEnumType.SHIELD) > 0) flags |= 64;
            if (card.getCounters(CounterEnumType.STUN) > 0) flags |= 128;
            if (card.getCounters(CounterEnumType.FINALITY) > 0) flags |= 256;
        }
        return flags;
    }

    private FCollection<ReplacementEffect> buildReplacementEffects(final boolean rulesHost) {
        FCollection<ReplacementEffect> result = new FCollection<>(replacementEffects);
        // add Split to Original
        if (getStateName().equals(CardStateName.Original)) {
            if (getCard().hasState(CardStateName.LeftSplit))
                result.addAll(getCard().getState(CardStateName.LeftSplit).replacementEffects);
            if (getCard().hasState(CardStateName.RightSplit))
                result.addAll(getCard().getState(CardStateName.RightSplit).replacementEffects);
        }

        card.updateReplacementEffects(result, this, rulesHost);

        if (!rulesHost) {
            return result;
        }

        // below are global rules
        if (type.hasSubtype("Adventure")) {
            if (this.adventureRep == null) {
                adventureRep = CardFactoryUtil.setupAdventureAbility(this);
            }
            result.add(adventureRep);
        }
        if (type.hasSubtype("Omen")) {
            if (this.omenRep == null) {
                omenRep = CardFactoryUtil.setupOmenAbility(this);
            }
            result.add(omenRep);
        }
        if (type.hasSubtype("Vengeance")) {
            if (this.vengeanceRep == null) {
                vengeanceRep = CardFactoryUtil.setupVengeanceAbility(this);
            }
            result.add(vengeanceRep);
        }

        return result;
    }

    /** Immutable holder so the cached list and the stamps it was built from are published together. */
    private static final class ReplacementEffectsCache {
        final FCollection<ReplacementEffect> value;
        final Object traits;
        final Object traitsByText;
        final KeywordCollection keywords;
        final int flags;
        final int ownVersion;
        final int leftVersion;
        final int rightVersion;

        ReplacementEffectsCache(FCollection<ReplacementEffect> value, Object traits, Object traitsByText,
                                KeywordCollection keywords, int flags, int ownVersion, int leftVersion, int rightVersion) {
            this.value = value;
            this.traits = traits;
            this.traitsByText = traitsByText;
            this.keywords = keywords;
            this.flags = flags;
            this.ownVersion = ownVersion;
            this.leftVersion = leftVersion;
            this.rightVersion = rightVersion;
        }
    }
    public boolean addReplacementEffect(final ReplacementEffect replacementEffect) {
        final boolean changed = replacementEffects.add(replacementEffect);
        replacementEffectsVersion++;
        return changed;
    }

    public final boolean hasReplacementEffect(final ReplacementEffect re) {
        return getReplacementEffects().contains(re);
    }
    public final boolean hasReplacementEffect(final int id) {
        return getReplacementEffect(id) != null;
    }

    public final ReplacementEffect getReplacementEffect(final int id) {
        for (final ReplacementEffect r : getReplacementEffects()) {
            if (id == r.getId()) {
                return r;
            }
        }
        return null;
    }

    public ReplacementEffect getLoyaltyRep() {
        if (loyaltyRep == null) {
            loyaltyRep = CardFactoryUtil.makeEtbCounter("etbCounter:LOYALTY:" + this.baseLoyalty, this, true);
        }
        return loyaltyRep;
    }
    public ReplacementEffect getDefenseRep() {
        if (defenseRep == null) {
            defenseRep = CardFactoryUtil.makeEtbCounter("etbCounter:DEFENSE:" + this.baseDefense, this, true);
        }
        return defenseRep;
    }
    public ReplacementEffect getSagaRep() {
        if (sagaRep == null) {
            sagaRep = CardFactoryUtil.makeEtbCounter("etbCounter:LORE:1", this, true);
        }
        return sagaRep;
    }

    /**
     * Traits this state gets from its card types (CR 305.6, 306.5b, 310.4b, 715.3a) rather than from its text box.
     */
    public boolean isTypeDerivedTrait(final CardTraitBase trait) {
        if (trait == null) {
            return false;
        }
        return trait == loyaltyRep || trait == defenseRep || trait == sagaRep
                || landManaAbilities.containsValue(trait);
    }

    @Override
    public final Map<String, String> getSVars() {
        return sVars;
    }

    @Override
    public final String getSVar(final String var) {
        if (sVars.containsKey(var)) {
            return sVars.get(var);
        }
        return "";
    }

    @Override
    public final boolean hasSVar(final String var) {
        if (var == null) {
            return false;
        }
        return sVars.containsKey(var);
    }

    @Override
    public final void setSVar(final String var, final String str) {
        sVars.put(var, str);
        view.updateFoilIndex(card.getState(CardStateName.Original));
    }

    @Override
    public final void setSVars(final Map<String, String> newSVars) {
        sVars = Maps.newTreeMap();
        sVars.putAll(newSVars);
        view.updateFoilIndex(card.getState(CardStateName.Original));
    }

    @Override
    public final void removeSVar(final String var) {
        sVars.remove(var);
    }

    public final int getFoil() {
        final String foil = getSVar("Foil");
        if (!foil.isEmpty()) {
            return Integer.parseInt(foil);
        }
        return 0;
    }

    public final void copyFrom(final CardState source, final boolean lki) {
        copyFrom(source, lki, null);
    }
    public final void copyFrom(final CardState source, final boolean lki, final CardTraitBase ctb) {
        // Makes a "deeper" copy of a CardState object
        setName(source.getName());
        setType(source.type);
        setManaCost(source.getManaCost());
        setColor(source.getColor());
        setOracleText(source.getOracleText());
        setFunctionalVariantName(source.getFunctionalVariantName());
        setBasePower(source.getBasePower());
        setBaseToughness(source.getBaseToughness());
        setBasePowerString(source.getBasePowerString());
        setBaseToughnessString(source.getBaseToughnessString());
        setBaseLoyalty(source.getBaseLoyalty());
        setBaseDefense(source.getBaseDefense());
        setAttractionLights(source.getAttractionLights());
        setPowerModifier(source.getPowerModifier());
        setToughnessModifier(source.getToughnessModifier());
        setFlavorName(source.getFlavorName());
        setSVars(source.getSVars());

        abilityForTrigger.clear();
        for (Map.Entry<String, SpellAbility> e : source.abilityForTrigger.entrySet()) {
            abilityForTrigger.put(e.getKey(), e.getValue().copy(card, lki));
        }

        abilities.clear();
        for (SpellAbility sa : source.abilities) {
            if (sa.isIntrinsic()) {
                abilities.add(sa.copy(card, lki));
            }
        }

        setIntrinsicKeywords(source.intrinsicKeywords.getValues(), lki);
        setImageKey(source.getImageKey());
        setRarity(source.rarity);
        additionalRarities.clear();
        additionalRarities.addAll(source.additionalRarities);
        setSetCode(source.setCode);
        additionalSetCodes.clear();
        additionalSetCodes.addAll(source.additionalSetCodes);

        Trigger dontCopyTr = null;
        if (ctb != null && ctb.hasParam("DoesntHaveThisAbility")) {
            SpellAbility root = ((SpellAbility) ctb).getRootAbility();
            if (root.isTrigger()) {
                dontCopyTr = root.getTrigger();
            }
        }

        triggers.clear();
        for (Trigger tr : source.triggers) {
            if (tr.equals(dontCopyTr)) {
                continue;
            }
            if (tr.isIntrinsic()) {
                triggers.add(tr.copy(card, lki, false, tr.hasParam("Execute") ? abilityForTrigger.get(tr.getParam("Execute")) : null));
            }
        }
        ReplacementEffect runRE = null;
        if (ctb instanceof SpellAbility sp && sp.isReplacementAbility()
            && source.getCard().equals(ctb.getHostCard())) {
            runRE = sp.getReplacementEffect();
        }

        replacementEffects.clear();
        for (ReplacementEffect re : source.replacementEffects) {
            if (re.isIntrinsic()) {
                ReplacementEffect reCopy = re.copy(card, lki);
                if (re.equals(runRE) && runRE.hasRun()) {
                    // CR 208.2b prevent loop from card copying itself
                    reCopy.setHasRun(true);
                }
                replacementEffects.add(reCopy);
            }
        }

        replacementEffectsVersion++;
        staticAbilities.clear();
        for (StaticAbility sa : source.staticAbilities) {
            if (sa.isIntrinsic()) {
                staticAbilities.add(sa.copy(card, lki));
            }
        }
        staticAbilitiesVersion++;
        if (lki) {
            this.changedType = source.changedType;
            if (source.landAbility != null) {
                landAbility = source.landAbility.copy(card, true);
            }
            if (source.auraAbility != null) {
                auraAbility = source.auraAbility.copy(card, true);
            }
            if (source.permanentAbility != null) {
                permanentAbility = source.permanentAbility.copy(card, true);
            }
            if (source.loyaltyRep != null) {
                loyaltyRep = source.loyaltyRep.copy(card, true);
            }
            if (source.defenseRep != null) {
                defenseRep = source.defenseRep.copy(card, true);
            }
            if (source.sagaRep != null) {
                sagaRep = source.sagaRep.copy(card, true);
            }
            if (source.adventureRep != null) {
                adventureRep = source.adventureRep.copy(card, true);
            }
            if (source.omenRep != null) {
                omenRep = source.omenRep.copy(card, true);
            }
            if (source.vengeanceRep != null) {
                vengeanceRep = source.vengeanceRep.copy(card, true);
            }

            for (Map.Entry<MagicColor.Color, SpellAbility> e : source.landManaAbilities.entrySet()) {
                this.landManaAbilities.put(e.getKey(), e.getValue().copy(card, true));
            }
        }
    }

    public final void addAbilitiesFrom(final CardState source, final boolean lki) {
        for (SpellAbility sa : source.abilities) {
            if (sa.isIntrinsic() && sa.getApi() != ApiType.PermanentCreature && sa.getApi() != ApiType.PermanentNoncreature) {
                abilities.add(sa.copy(card, lki));
            }
        }

        for (KeywordInterface k : source.intrinsicKeywords) {
            intrinsicKeywords.insert(k.copy(card, lki));
        }

        for (Trigger tr : source.triggers) {
            if (tr.isIntrinsic()) {
                triggers.add(tr.copy(card, lki));
            }
        }

        for (ReplacementEffect re : source.replacementEffects) {
            if (re.isIntrinsic()) {
                replacementEffects.add(re.copy(card, lki));
            }
        }
        replacementEffectsVersion++;

        for (StaticAbility sa : source.staticAbilities) {
            if (sa.isIntrinsic()) {
                staticAbilities.add(sa.copy(card, lki));
            }
        }
        staticAbilitiesVersion++;
    }

    public CardState copy(final Card host, CardStateName name, final boolean lki) {
        return copy(host, name, lki, null);
    }
    public CardState copy(final Card host, final CardTraitBase ctb) {
        return copy(host, this.getStateName(), false, ctb);
    }
    public CardState copy(final Card host, CardStateName name, final CardTraitBase ctb) {
        return copy(host, name, false, ctb);
    }
    public CardState copy(final Card host, CardStateName name, final boolean lki, final CardTraitBase ctb) {
        CardState result = new CardState(host, name);
        result.copyFrom(this, lki, ctb);
        return result;
    }

    public CardRarity getRarity() {
        return rarity;
    }
    public void setRarity(CardRarity rarity0) {
        rarity = rarity0;
        view.updateRarity(this);
    }

    public List<CardRarity> getAdditionalRarities() { return additionalRarities; }
    public void addRarity(CardRarity rarity0) {
        additionalRarities.add(rarity0);
        view.updateRarity(this);
    }

    public String getSetCode() {
        return setCode;
    }
    public void setSetCode(String setCode0) {
        setCode = setCode0;
        view.updateSetCode(this);
    }

    public List<String> getAdditionalSetCodes() { return additionalSetCodes; }
    public void addSetCode(String setCode0) {
        additionalSetCodes.add(setCode0);
        view.updateSetCode(this);
    }

    public final String getImageKey() {
        return imageKey;
    }
    public final void setImageKey(final String imageFilename0) {
        imageKey = imageFilename0;
        view.updateImageKey(this);
    }

    /* (non-Javadoc)
     * @see forge.game.GameObject#hasProperty(java.lang.String, forge.game.player.Player, forge.game.card.Card, forge.game.spellability.SpellAbility)
     */
    @Override
    public boolean hasProperty(String property, Player sourceController, Card source, CardTraitBase spellAbility) {
        return CardStateProperty.hasProperty(this, sourceController, source, property, spellAbility);
    }

    public ImmutableList<CardTraitBase> getTraits() {
        return ImmutableList.<CardTraitBase>builder()
                .addAll(abilities)
                .addAll(triggers)
                .addAll(replacementEffects)
                .addAll(staticAbilities)
                .build();
    }

    public void resetOriginalHost(Card oldHost) {
        for (final CardTraitBase ctb : getTraits()) {
            if (ctb.isIntrinsic() && oldHost.equals(ctb.getOriginalHost())) {
                // only update traits with undesired host or SVar lookup would fail
                ctb.setCardState(this);
            }
        }
    }

    public void updateChangedText() {
        for (final CardTraitBase ctb : getTraits()) {
            if (ctb.isIntrinsic()) {
                ctb.changeText();
            }
        }
    }

    public void changeTextIntrinsic(Map<String,String> colorMap, Map<String,String> typeMap) {
        for (final CardTraitBase ctb : getTraits()) {
            if (ctb.isIntrinsic()) {
                ctb.changeTextIntrinsic(colorMap, typeMap);
            }
        }
    }

    public final boolean hasChapter() {
        return getTriggers().anyMatch(Trigger::isChapter);
    }

    public final int getFinalChapterNr() {
        int n = 0;
        for (final Trigger t : getTriggers()) {
            if (t.isChapter()) {
                n = Math.max(n, t.getChapter());
            }
        }
        return n;
    }

    public SpellAbility getManifestUp() {
        if (this.manifestUp == null) {
            manifestUp = CardFactoryUtil.abilityTurnFaceUp(this, new Cost(this.getManaCost(), true), "ManifestUp", "Unmanifest", "manacost");
        }
        return manifestUp;
    }
    public SpellAbility getCloakUp() {
        if (this.cloakUp == null) {
            cloakUp = CardFactoryUtil.abilityTurnFaceUp(this, new Cost(this.getManaCost(), true), "CloakUp", "Uncloak", "manacost");
        }
        return cloakUp;
    }

    public SpellAbility getAbilityForTrigger(String svar) {
        return abilityForTrigger.computeIfAbsent(svar, s -> AbilityFactory.getAbility(getCard(), s, this));
    }

    @Override
    public String getTranslationKey() {
        String displayName = flavorName == null ? name : flavorName;
        if(StringUtils.isNotEmpty(functionalVariantName))
            return displayName + " $" + functionalVariantName;
        return displayName;
    }

    @Override
    public String getUntranslatedType() {
        return getType().toString();
    }

    @Override
    public String getTranslatedName() {
        return CardTranslation.getTranslatedName(this);
    }

    public boolean isWorthy() {
        CardTypeView type = getTypeWithChanges();
        if (!type.isCreature() || !type.isLegendary() || type.hasSubtype("Villain")) {
            return false;
        }
        ColorSet color = getCard().getColor(this);
        return color.hasRed() || color.hasWhite();
    }
}
