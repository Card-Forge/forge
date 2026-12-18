package forge.game.keyword;

import forge.card.MagicColor;
import forge.util.Lang;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;

public class CustomKeywordWithType extends CustomKeyword implements KeywordWithTypeInterface {
    protected String type = null;
    protected String descType = null;
    protected String reminderType = null;

    @Override
    public String getValidType() { return type; }
    @Override
    public String getTypeDescription() { return descType; }

    @Override
    protected void parse(String details) {
        String k[];
        if (details.contains(":")) {
            k = details.split(":");
            type = k[0];
            descType = k[1];
        } else {
            MagicColor.Color color = MagicColor.Color.fromName(details);
            if (color != null) {
                type = "Card." + StringUtils.capitalize(color.getName());
                descType = color.getName();
            } else if (getKeyword() == Keyword.PARTNER_WITH) {
                // a card name, and a name can have a comma of its own ("Owen Grady, Raptor Trainer")
                type = details;
                descType = details;
            } else {
                type = details;
                descType = Lang.getInstance().buildValidDesc(Arrays.asList(type.split(",")), false);
            }
        }

        reminderType = descType;
    }

    @Override
    public String applyTokensToText(String text) {
        text = super.applyTokensToText(text);
        text = text.replaceAll("KEYWORDTYPEDESCRIPTION", getTypeDescription());
        text = text.replaceAll("KEYWORDTYPE", type);
        return text;
    }

    @Override
    protected String formatReminderText() {
        String reminderText = super.formatReminderText();
        reminderText = String.format(reminderText, reminderType);
        return reminderText;
    }
}
