package forge.card;

import java.util.Map;

/**
 * TODO: Write javadoc for this type.
 *
 */
public interface ICardFace extends ICardCharacteristics, ICardRawAbilites, Comparable<ICardFace> {
    String getFlavorName();

    /**
     * @return this card's flavor name if it has one. Otherwise, the card's Oracle name.
     */
    default String getDisplayName() {
        if (this.getFlavorName() != null)
            return this.getFlavorName();
        return this.getName();
    }

    /** @return the mana value; a transformed back face has its front face's (CR 712.8e) */
    int getManaValue();

    boolean hasFunctionalVariants();
    ICardFace getFunctionalVariant(String variant);
    Map<String, ? extends ICardFace> getFunctionalVariants();
}
