package forge.game.keyword;

import forge.util.Lang;

public class CustomKeywordWithAmount extends CustomKeyword {
    protected int amount;
    protected boolean withX;
    private String extra = "";

    @Override
    public int getAmount() {
        return amount;
    }
    @Override
    public String getAmountString() {
        return withX ? "X" : String.valueOf(amount);
    }

    public String getTitle() {
        StringBuilder sb = new StringBuilder();
        sb.append(super.getTitle()).append(" ").append(getAmountString());
        return sb.toString();
    }

    @Override
    protected void parse(String details) {
        if (details.startsWith("X")) {
            withX = true;
            if (details.contains(":")) {
                extra = details.split(":")[1];
            }
        } else if (!details.isEmpty()) {
            amount = details.contains(":") ? Integer.parseInt(details.split(":")[0]) : Integer.parseInt(details);
        }
    }

    @Override
    protected String formatReminderText() {
        String reminderText = super.formatReminderText();
        if (withX) {
            StringBuilder result = new StringBuilder(
                    String.format(reminderText.replaceAll("\\%(\\d+\\$)?d", "%$1s"), "X")
            );
            if (!extra.isEmpty() && !extra.contains("$")) {
                result.insert(result.length()-1, extra);
            }
            return result.toString();
        } else {
            return String.format(reminderText, amount);
        }
    }

    @Override
    public String applyTokensToText(String text) {
        text = super.applyTokensToText(text);
        text = text.replaceAll("KEYWORDAMOUNTWORD", Lang.getNumeral(amount));
        text = text.replaceAll("KEYWORDAMOUNT", "" + amount);
        return text;
    }
}
