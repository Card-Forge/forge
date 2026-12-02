package forge.gamemodes.limited;

import java.util.List;
import java.util.stream.Collectors;

import com.google.common.collect.Lists;

import forge.card.CardRulesPredicates;
import forge.card.ColorSet;
import forge.deck.DeckFormat;
import forge.deck.generation.DeckGenPool;
import forge.item.PaperCard;
import forge.item.PaperCardPredicates;
import forge.model.FModel;

/**
 * Created by maustin on 28/02/2018.
 */
public class CardThemedCommanderDeckBuilder extends CardThemedDeckBuilder {

    public CardThemedCommanderDeckBuilder(PaperCard commanderCard0, PaperCard partner0, final List<PaperCard> dList, boolean isForAI, DeckFormat format) {
        super(new DeckGenPool(FModel.getMagicDb().getCommonCards().getUniqueCards()), format);
        this.availableList = dList;
        keyCard = commanderCard0;
        secondKeyCard = partner0;
        // remove Unplayables
        if(isForAI) {
            this.aiPlayables = availableList.stream()
                    .filter(PaperCardPredicates.fromRules(CardRulesPredicates.IS_KEPT_IN_AI_DECKS))
                    .collect(Collectors.toList());
        }else{
            this.aiPlayables = Lists.newArrayList(availableList);
        }
        this.availableList.removeAll(aiPlayables);
        targetSize=format.getMainRange().getMinimum();
        colors = keyCard.getRules().getColorIdentity();
        if (secondKeyCard != null && !format.equals(DeckFormat.Oathbreaker)) {
            colors = ColorSet.combine(colors, secondKeyCard.getRules().getColorIdentity());
            targetSize--;
        }
        numSpellsNeeded = ((Double)Math.floor(targetSize*(getCreaturePercentage()+getSpellPercentage()))).intValue();
        numCreaturesToStart = ((Double)Math.ceil(targetSize*(getCreaturePercentage()))).intValue();
        landsNeeded = ((Double)Math.ceil(targetSize*(getLandPercentage()))).intValue();
        if (logColorsToConsole) {
            System.out.println(keyCard.getName());
            System.out.println("Pre Colors: " + colors.toEnumSet().toString());
        }
        findBasicLandSets();
    }

    @Override
    protected void generateTargetCMCs() {
        if (format != DeckFormat.TinyLeadersReborn) {
            super.generateTargetCMCs();
            return;
        }
        targetCMCs = new java.util.HashMap<>();
        targetCMCs.put(1, (int) Math.round(numSpellsNeeded * 0.30));
        targetCMCs.put(2, (int) Math.round(numSpellsNeeded * 0.40));
        targetCMCs.put(3, numSpellsNeeded - targetCMCs.get(1) - targetCMCs.get(2));
        // Keep all existing curve keys available for the base builder.
        for (int i = 4; i <= 6; i++) { targetCMCs.put(i, 0); }
    }

    @Override
    protected void addKeyCards(){
        //do nothing as keycards are commander/partner and are added by the DeckGenUtils
    }

    @Override
    protected void addLandKeyCards(){
        //do nothing as keycards are commander/partner and are added by the DeckGenUtils
    }

    @Override
    protected void addThirdColorCards(int num) {
        //do nothing as we cannot add extra colours beyond commanders
    }

    @Override
    protected void updateColors(){
        //do nothing as we cannot deviate from commander colours
    }
    /**
     * Generate a descriptive name.
     *
     * @return name
     */
    @Override
    protected String generateName() {
        return keyCard.getName() +" based commander deck";
    }

}
