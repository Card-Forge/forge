package forge.gamemodes.net;

import forge.game.GameFormat;
import forge.game.GameType;
import forge.gamemodes.net.PublicLobbyClient.Announcement;
import forge.gamemodes.net.PublicLobbyClient.Room;
import forge.model.FModel;
import forge.util.Localizer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Localized text for public lobby rooms, keeping the API's own values on the wire. */
public final class PublicLobbyLabels {
    public static final int MAX_DESCRIPTION_LENGTH = 240;
    public enum Language {
        SPANISH("Es", "es"),
        ENGLISH("En", "en"),
        PORTUGUESE("Pt", "pt"),
        FRENCH("Fr", "fr"),
        ITALIAN("It", "it"),
        JAPANESE("Ja", "ja"),
        KOREAN("Ko", "ko"),
        RUSSIAN("Ru", "ru"),
        CHINESE("Zh", "zh"),
        GERMAN("De", "de"),
        OTHER("", "und");

        private final String labelSuffix;
        private final String locale;

        Language(final String labelSuffix, final String locale) {
            this.labelSuffix = labelSuffix;
            this.locale = locale;
        }

        public String apiValue() {
            return locale;
        }

        @Override
        public String toString() {
            return this == OTHER ? label("lblOther") : label("lblForgeLobbyLanguage" + labelSuffix);
        }

        public static Language forCode(final String code) {
            for (final Language value : values()) {
                if (value.locale.equals(code)) {
                    return value;
                }
            }
            return OTHER;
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

    private PublicLobbyLabels() {}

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
                    .map(PublicLobbyLabels::formatPart)
                    .map(PublicLobbyLabels::displayFormat)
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
            case "" -> label("lblOther");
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

    public static String language(final String code) {
        for (final Language option : Language.values()) {
            if (option.apiValue().equals(code)) {
                return option.toString();
            }
        }
        return code == null || code.isBlank() ? label("lblForgeLobbyUnspecified") : code;
    }

    /** "2 / 4" for an open room, otherwise its status, such as Full or In progress. */
    public static String seats(final Room room) {
        if (!"open".equals(room.status())) {
            return status(room);
        }
        if (room.players() != null && room.capacity() != null) {
            return room.players() + " / " + room.capacity();
        }
        return label("lblForgeLobbyAvailable", room.availableSlots());
    }

    /** Format, seats taken and language, joined for one line of room details. */
    public static String facts(final Room room) {
        final List<String> parts = new ArrayList<>();
        parts.add(roomFormat(room));
        if (room.players() != null && room.capacity() != null) {
            parts.add(label("lblForgeLobbySeatsTaken", room.players(), room.capacity()));
        }
        parts.add(language(room.language()));
        return String.join(" · ", parts);
    }

    private static String label(final String key, final Object... arguments) {
        return Localizer.getInstance().getMessage(key, arguments);
    }
}
