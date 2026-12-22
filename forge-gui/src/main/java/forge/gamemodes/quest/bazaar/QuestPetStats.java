package forge.gamemodes.quest.bazaar;

import java.io.File;
import java.util.List;

import forge.util.xml.XmlAlias;
import forge.util.xml.XmlAsAttribute;

import forge.card.CardEdition;
import forge.card.CardRules;
import forge.item.IPaperCard;
import forge.item.PaperToken;
import forge.localinstance.properties.ForgeConstants;
import forge.util.FileUtil;

/** 
 * TODO: Write javadoc for this type.
 *
 */
@XmlAlias(value = "level")
public class QuestPetStats {

    @XmlAsAttribute()
    @XmlAlias(value = "value")
    private int levelValue;

    @XmlAsAttribute()
    @XmlAlias(value = "pic")
    private String picture;

    @XmlAsAttribute()
    private String stats;

    @XmlAsAttribute()
    private String cardFile;

    @XmlAsAttribute()
    private int cost;

    @XmlAsAttribute()
    private String nextLevel;

    private transient PaperToken petCard = null;

    private QuestPetStats() { }

    public final int getLevelValue() {
        return levelValue;
    }

    public final String getPicture() {
        return picture;
    }

    public final String getStats() {
        return stats;
    }

    public final PaperToken getCard() {
        if (null == petCard) {
            List<String> cardLines = FileUtil.readFile(new File(ForgeConstants.BAZAAR_DIR, cardFile));
            CardRules rules = CardRules.fromScript(cardLines);
            petCard = new PaperToken(rules, CardEdition.UNKNOWN, picture, "", IPaperCard.NO_ARTIST_NAME);
        }
        return petCard;
    }

    public final int getCost() {
        return cost;
    }

    public final String getNextLevel() {
        return nextLevel;
    }
}
