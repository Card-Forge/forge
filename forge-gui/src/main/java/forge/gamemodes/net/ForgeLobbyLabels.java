package forge.gamemodes.net;

import forge.gamemodes.net.ForgeLobbyClient.Announcement;
import forge.gamemodes.net.ForgeLobbyClient.Room;
import forge.util.Localizer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Arrays;
import java.util.stream.Collectors;

import forge.game.GameType;
import forge.game.GameFormat;
import forge.model.FModel;

/** Localizes directory labels while preserving the API's wire values. */
public final class ForgeLobbyLabels {
    public static final int MAX_DESCRIPTION_LENGTH = 240;
    public enum Language {
        SPANISH("Español", "Es", "es"),
        ENGLISH("Inglés", "En", "en"),
        PORTUGUESE("Portugués", "Pt", "pt"),
        FRENCH("Francés", "Fr", "fr"),
        GERMAN("Alemán", "De", "de"),
        OTHER("Otro", "Other", "");

        private final String apiValue;
        private final String labelSuffix;
        private final String locale;

        Language(final String apiValue, final String labelSuffix, final String locale) {
            this.apiValue = apiValue;
            this.labelSuffix = labelSuffix;
            this.locale = locale;
        }

        public String apiValue() {
            return this == OTHER ? "und" : locale;
        }

        @Override
        public String toString() {
            return label("lblForgeLobbyLanguage" + labelSuffix);
        }

        public static Language forLocale(final String locale) {
            final String language = Locale.forLanguageTag(locale.replace('_', '-')).getLanguage();
            for (final Language value : values()) {
                if (value.locale.equals(language) && value != OTHER) {
                    return value;
                }
            }
            return ENGLISH;
        }
    }

    private ForgeLobbyLabels() {}

    public static String publication(final Announcement room) {
        return label("lblForgeLobbyPublicationSummary", room.name(), room.format(),
                room.players(), room.capacity(), room.port()) + "\n\n" + label("lblForgeLobbyConsent");
    }

    public static String defaultDescription(final Announcement room) {
        final String text = label("lblForgeLobbyDefaultDescription", format(room.format()), room.capacity());
        if (text.length() <= MAX_DESCRIPTION_LENGTH) {
            return text;
        }
        final int limit = MAX_DESCRIPTION_LENGTH - 1;
        final int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end) + "…";
    }

    public static String roomName(final Room room) {
        return room.name() == null || room.name().trim().isEmpty() ? room.connectionAddress() : room.name();
    }

    public static String roomFormat(final Room room) {
        return format(room.format());
    }

    public static String room(final Room room) {
        return label("lblForgeLobbyRoomEntry", roomFormat(room), listedHost(room),
                label("lblForgeLobbyAvailable", room.availableSlots()));
    }

    public static String listedHost(final Room room) {
        final String format = roomFormat(room);
        final String name = roomName(room);
        final int separator = name.lastIndexOf('·');
        String listName = name;
        if (separator > 0) {
            final String suffix = name.substring(separator + 1).strip();
            final String prefix = name.substring(0, separator).strip();
            if (!prefix.isEmpty() && (suffix.equalsIgnoreCase(format) || suffix.equalsIgnoreCase(room.format()))) {
                listName = prefix;
            }
        }
        return listName;
    }

    public static String roomDetails(final Room room, final Locale locale) {
        final String facts = label("lblForgeLobbyRoomDetails", roomName(room), format(room.format()), status(room),
                value(room.capacity()), value(room.players()), room.availableSlots(), language(room.language()),
                value(room.version()), lastActivity(room.updatedAt(), locale), room.connectionAddress());
        return room.description() == null || room.description().trim().isEmpty()
                ? facts : facts + "\n\n" + label("lblForgeLobbyDescription") + "\n" + room.description();
    }

    public static String legacyLanguage(final String code) {
        for (final Language value : Language.values()) {
            if (value.apiValue().equals(code)) {
                return value.apiValue;
            }
        }
        return code;
    }

    static String formatId(final String name) {
        return Arrays.stream(name.split(" \\+ "))
                .map(part -> part.toLowerCase(Locale.ROOT).replace(' ', '-'))
                .collect(Collectors.joining("+"));
    }

    private static String formatPart(final String id) {
        for (final GameType type : GameType.values()) {
            if (formatId(type.getEnglishName()).equals(id)) {
                return type.getEnglishName();
            }
        }
        for (final GameFormat format : FModel.getFormats().getOrderedList()) {
            if (formatId(format.getName()).equals(id)) {
                return format.getName();
            }
        }
        return switch (id) {
            case "limited" -> "Limited";
            case "booster-draft" -> "Booster Draft";
            case "sealed" -> "Sealed";
            default -> id;
        };
    }

    private static String format(final String name) {
        if (name != null && name.equals(name.toLowerCase(Locale.ROOT))) {
            return Arrays.stream(name.split("\\+", -1))
                    .map(ForgeLobbyLabels::formatPart)
                    .map(ForgeLobbyLabels::displayFormat)
                    .collect(Collectors.joining(" + "));
        }
        return displayFormat(name);
    }

    private static String displayFormat(final String name) {
        return switch (name == null ? "" : name) {
            case "Commander" -> label("lblCommander");
            case "Standard" -> label("lblStandard");
            case "Constructed" -> label("lblConstructed");
            case "Modern", "Pauper", "Legacy", "Vintage" -> label("lblForgeLobbyFormat" + name);
            case "Otro", "" -> label("lblOther");
            default -> name;
        };
    }

    public static String status(final Room room) {
        return switch (room.status() == null ? "" : room.status()) {
            case "open" -> label("lblForgeLobbyStatusOpen");
            case "full" -> label("lblForgeLobbyStatusFull");
            case "started" -> label("lblForgeLobbyStatusStarted");
            default -> label("lblForgeLobbyUnspecified");
        };
    }

    private static String language(final String language) {
        for (final Language option : Language.values()) {
            if ((option.apiValue().equals(language) || option.apiValue.equals(language))) {
                return option.toString();
            }
        }
        return value(language);
    }

    private static String value(final Object value) {
        return value == null || value.toString().trim().isEmpty() ? label("lblForgeLobbyUnspecified") : value.toString();
    }

    private static String lastActivity(final String updatedAt, final Locale locale) {
        if (updatedAt != null) {
            try {
                return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                        .withLocale(locale).withZone(ZoneId.systemDefault()).format(Instant.parse(updatedAt));
            } catch (final DateTimeParseException e) {
                return label("lblForgeLobbyUnspecified");
            }
        }
        return label("lblForgeLobbyUnspecified");
    }

    private static String label(final String key, final Object... arguments) {
        return Localizer.getInstance().getMessage(key, arguments);
    }
}
