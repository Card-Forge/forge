package forge.web.campaign;

import com.google.common.primitives.Ints;
import forge.localinstance.properties.AbstractPreferences;
import forge.localinstance.properties.IPreferences.IPref;
import forge.util.Localizer;
import forge.web.protocol.CampaignProtocol.CampaignPrefs;
import forge.web.protocol.CampaignProtocol.PrefRow;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.IntFunction;

/** The preferences of a mode that its page lists, in the page's order. */
public final class CampaignPreferences<P extends Enum<P> & IPref> {
    /** A preference by the keys of its label and group. column is the key of its column in a group shown as a table, or null. */
    public record Field<P>(P pref, String label, String group, String column) {
        public Field(final P pref, final String label, final String group) {
            this(pref, label, group, null);
        }
    }

    private final List<Field<P>> fields;
    /** Why a value is refused, or null when it may be saved. */
    private final BiFunction<P, String, String> refusal;

    public CampaignPreferences(final List<Field<P>> fields, final BiFunction<P, String, String> refusal) {
        this.fields = fields;
        this.refusal = refusal;
    }

    /** Why typed is not a whole number that problem accepts, or null. problem returns why it refuses a number, or null. */
    public static String wholeNumber(final String typed, final IntFunction<String> problem) {
        final Integer number = Ints.tryParse(typed);
        return number == null ? Localizer.getInstance().getMessage("lblEnteraNumber") : problem.apply(number);
    }

    public CampaignPrefs page(final AbstractPreferences<P> prefs, final String title, final String note, final String problem) {
        final Localizer text = Localizer.getInstance();
        final List<PrefRow> rows = new ArrayList<>();
        for (final Field<P> f : fields) {
            rows.add(new PrefRow(f.pref().name(), text.getMessage(f.label()), text.getMessage(f.group()), prefs.getPref(f.pref()),
                    f.column() == null ? null : text.getMessage(f.column())));
        }
        return new CampaignPrefs(text.getMessage(title), rows, text.getMessage(note), problem);
    }

    /** Saves a value the browser sent. Returns why it is refused, or null. */
    public String set(final AbstractPreferences<P> prefs, final String key, final String typed) {
        final String value = typed.trim();
        for (final Field<P> f : fields) {
            if (f.pref().name().equals(key)) {
                final String problem = refusal.apply(f.pref(), value);
                if (problem == null) {
                    prefs.setPref(f.pref(), value);
                    prefs.save();
                }
                return problem;
            }
        }
        return null;
    }
}
