package forge.game.keyword;

import com.google.common.collect.Maps;
import forge.game.IHasSVars;
import forge.game.ability.AbilityFactory;
import forge.game.ability.IllegalAbilityException;
import forge.game.card.Card;
import forge.game.replacement.ReplacementHandler;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.TriggerHandler;
import io.sentry.Breadcrumb;
import io.sentry.Sentry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public abstract class CustomKeyword extends KeywordInstance<CustomKeyword> {
    protected Reader reader;
    protected Map<String, String> sVars;
    protected Keyword variantOf;

    public String getTitle() {
        return applyTokensToDisplayName(reader.displayName);
    }

    protected void initialize(String original0, Keyword keyword0, String details, Reader reader) {
        super.initialize(original0, keyword0, details);
        this.reader = reader;
        this.variantOf = Keyword.smartValueOf(this.reader.variantOf);
    }

    @Override
    protected void parse(String details) {
        //don't need to merge details for simple keywords
    }

    @Override
    protected String formatReminderText(String reminderText) {
        if (reader.listKeyword) {
            return formatReminderText();
        }
        return "";
    }

    protected String formatReminderText() {
        return applyTokensToReminderText(reader.reminderText);
    }

    @Override
    public boolean redundant(Collection<KeywordInterface> list) {
        if (!reader.isMultipleRedundant) {
            return false;
        }
        for (KeywordInterface i : list) {
            if (i.getOriginal().equals(getOriginal())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isVariantOf(Keyword keyword) {
        return super.isVariantOf(keyword) || keyword == variantOf;
    }

    @Override
    public boolean isVariant() {
        return variantOf != null && variantOf != Keyword.UNDEFINED;
    }

    @Override
    public Keyword getVariantOf() {
        return variantOf;
    }

    @Override
    public boolean isModifiable() {
        return reader.modifiable;
    }

    @Override
    public void createTraits(Card host, boolean intrinsic) {
        this.setHostCard(host);
        this.setIntrinsic(intrinsic);
        try {
            String msg = "CustomKeyword:createTraits: make Traits for Keyword";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", host.getName());
            bread.setData("Keyword", this.getOriginal());
            Sentry.addBreadcrumb(bread);

            // add Extra for debugging
            Sentry.setExtra("Card", host.getName());
            Sentry.setExtra("Keyword", this.getOriginal());

            this.setSVars(Map.of());
            for (Map.Entry<String, String> v : reader.getVariables().entrySet()) {
                String value = applyTokensToTraits(v.getValue());
                this.setSVar(v.getKey(), value);
            }
            for (String r : reader.getReplacements())
                this.addReplacement(ReplacementHandler.parseReplacement(applyTokensToTraits(r), host, intrinsic, this));
            for (String s : reader.getStaticAbilities())
                this.addStaticAbility(StaticAbility.create(applyTokensToTraits(s), host, host.getCurrentState(), intrinsic));
            for (String t : reader.getTriggers())
                this.addTrigger(TriggerHandler.parseTrigger(applyTokensToTraits(t), host, intrinsic, this));
            this.addAbilities(host, reader.abilities, intrinsic);

        } catch (Exception e) {
            String msg = "CustomKeyword:createTraits: failed Traits for Keyword";

            Breadcrumb bread = new Breadcrumb(msg);
            bread.setData("Card", host.getName());
            bread.setData("Keyword", this.getOriginal());
            Sentry.addBreadcrumb(bread);

            //rethrow
            throw new RuntimeException("Error in custom Keyword " + this.getOriginal() + " for card " + host.getName(), e);
        } finally {
            // remove added extra
            Sentry.removeExtra("Card");
            Sentry.removeExtra("Keyword");
        }
    }

    public String applyTokensToText(String text) {
        return text;
    }

    public String applyTokensToTraits(String text) {
        text = text.replaceAll("KEYWORDNAME", getTitle());
        text = text.replaceAll("REMINDERTEXT", "(" + formatReminderText() + ")");
        return applyTokensToText(text);
    }

    public String applyTokensToDisplayName(String text) {
        text = text.replaceAll("KEYWORDNAME", reader.name);
        return applyTokensToText(text);
    }

    public String applyTokensToReminderText(String text) {
        text = text.replaceAll("KEYWORDNAME", getTitle());
        return applyTokensToText(text);
    }

    public final void addAbilities(final Card card, final Iterable<String> abilities, boolean intrinsic) {
        for (String rawAbility : abilities) {
            try {
                final SpellAbility intrinsicAbility = AbilityFactory.getAbility(applyTokensToTraits(rawAbility), card, this);
                this.addSpellAbility(intrinsicAbility);
                intrinsicAbility.setIntrinsic(intrinsic);
                intrinsicAbility.setCardState(card.getCurrentState());
            } catch (Exception e) {
                String msg = "CustomKeyword:addAbilities: crash in raw Ability";

                Breadcrumb bread = new Breadcrumb(msg);
                bread.setData("Card", card.getName());
                bread.setData("Ability", rawAbility);
                Sentry.addBreadcrumb(bread);

                // rethrow the exception with card Name for the user
                throw new IllegalAbilityException("crash in raw Ability, check card script of " + this.getTitle(), e, true);
            }
        }
    }

    @Override
    public boolean listKeyword() {
        return reader.listKeyword;
    }

    @Override
    protected IHasSVars getSVarFallback() {
        return this;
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
    }

    @Override
    public final void setSVars(final Map<String, String> newSVars) {
        sVars = Maps.newTreeMap();
        sVars.putAll(newSVars);
    }

    @Override
    public final void removeSVar(final String var) {
        sVars.remove(var);
    }

    // Reads cardname.txt
    public final static class Reader {
        private String name;
        private String displayName;
        private String type;
        private boolean isMultipleRedundant = false;
        private boolean listKeyword = true;
        private boolean modifiable = false;
        private String variantOf;
        private String reminderText;
        private final List<String> abilities = new ArrayList<>();
        private final List<String> staticAbilities =  new ArrayList<>();
        private final List<String> triggers  = new ArrayList<>();
        private final List<String> replacements  = new ArrayList<>();
        private final Map<String, String> variables = new TreeMap<>();

        public Reader(Iterable<String> script) {
            for (String line : script) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                this.parseLine(line);
            }
            if (displayName == null) {
                displayName = name;
            }
        }

        public String getName() { return name; }

        public String getDisplayName() {
            return displayName;
        }

        public String getType() {
            return type;
        }

        public boolean isMultipleRedundant() {
            return isMultipleRedundant;
        }

        public String getVariantOf() {
            return variantOf;
        }

        public String getReminderText() {
            return reminderText;
        }

        public List<String> getAbilities() {
            return abilities;
        }

        public List<String> getStaticAbilities() {
            return staticAbilities;
        }

        public List<String> getTriggers() {
            return triggers;
        }

        public List<String> getReplacements() {
            return replacements;
        }

        public Map<String, String> getVariables() {
            return variables;
        }

        private void parseLine(String line) {
            int colonPos = line.indexOf(':');
            String key = colonPos > 0 ? line.substring(0, colonPos) : line;
            String value = colonPos > 0 ? line.substring(1 + colonPos).trim() : null;
            switch (key) {
                case "Name": name = value; break;
                case "DisplayName": displayName = value; break;
                case "Type": type = value; break;
                case "IsMultipleRedundant": isMultipleRedundant = Boolean.parseBoolean(value); break;
                case "ListKeyword": listKeyword = Boolean.parseBoolean(value); break;
                case "Modifiable": modifiable = Boolean.parseBoolean(value); break;
                case "VariantOf": variantOf = value; break;
                case "T": triggers.add(value); break;
                case "A": abilities.add(value); break;
                case "R": replacements.add(value); break;
                case "S": staticAbilities.add(value); break;
                case "SVar":
                    if (null == value) throw new IllegalArgumentException("SVar has no variable name");

                    colonPos = value.indexOf(':');
                    String variable = colonPos > 0 ? value.substring(0, colonPos) : value;
                    value = colonPos > 0 ? value.substring(1+colonPos) : null;

                    variables.put(variable, value);
                    break;
                case "ReminderText": reminderText = value;
            }
        }
    }
}
