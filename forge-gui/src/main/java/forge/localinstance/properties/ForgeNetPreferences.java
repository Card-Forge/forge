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
package forge.localinstance.properties;



public class ForgeNetPreferences extends AbstractPreferences<ForgeNetPreferences.FNetPref> {

    /**
     * Preference identifiers and their default values.
     */
    public enum FNetPref implements AbstractPreferences.IPref {
        NET_PORT("36743"),
        UPnP("ASK"),
        /** What a browser on another machine must give to take the web host's seat. Empty lets anyone with the link take it. */
        WEB_HOST_PASSWORD(""),
        /** The token in the web server's links. Kept between launches so links and bookmarks keep working. Empty until the first launch makes one. */
        WEB_JOIN_TOKEN(""),
        /** The program the web server opens its page in: a path, an app name on macOS, or "default". Empty until the first launch finds one. */
        WEB_BROWSER(""),
        /** Whether the web page opens in a window without tabs or an address bar. Only Chromium browsers have one. */
        WEB_BROWSER_OWN_WINDOW("true"),
        WEB_OPEN_BROWSER("true"),
        WEB_QUIT_WHEN_EMPTY("true"),
        NET_BANDWIDTH_LOGGING("false"),
        NET_LOG_CLEANUP_ENABLED("true"),
        NET_AFK_TIMEOUT("5"),
        NET_LAST_COPIED_URL("");

        private final String strDefaultVal;

        FNetPref(final String s0) {
            this.strDefaultVal = s0;
        }

        @Override
        public String getDefault() {
            return strDefaultVal;
        }
    }

    /** Instantiates a ForgePreferences object. */
    public ForgeNetPreferences() {
        super(ForgeConstants.SERVER_PREFS_FILE, FNetPref.class);
    }

    @Override
    protected FNetPref[] getEnumValues() {
        return FNetPref.values();
    }

    @Override
    protected FNetPref valueOf(final String name) {
        try {
            return FNetPref.valueOf(name);
        }
        catch (final Exception e) {
            return null;
        }
    }
}
