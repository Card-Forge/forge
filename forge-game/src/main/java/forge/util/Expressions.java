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
package forge.util;


/**
 * AllZoneUtil contains static functions used to get CardLists of various cards
 * in various zones.
 * 
 * @author dennis.r.friedrichsen (slapshot5 on slightlymagic.net)
 * @version $Id: AllZoneUtil.java 17567 2012-10-18 14:10:15Z Max mtg $
 */
public abstract class Expressions {


    /**
     * <p>
     * compare.
     * </p>
     * 
     * @param leftSide
     *            a int.
     * @param comp
     *            a {@link java.lang.String} object.
     * @param rightSide
     *            a int.
     * @return a boolean.
     * @since 1.0.15
     */
    public static boolean compare(final int leftSide, final String comp, final int rightSide) {
        return compare((long) leftSide, comp, (long) rightSide);
    }

    /**
     * Same as the int version, for values that can leave the int range (e.g. power + toughness) and must be
     * compared exactly instead of being clamped first.
     */
    public static boolean compare(final long leftSide, final String comp, final long rightSide) {
        // should this function be somewhere else?
        // leftSide COMPARED to rightSide:
        if (comp.contains("LT")) {
            return leftSide < rightSide;
        } else if (comp.contains("LE")) {
            return leftSide <= rightSide;
        } else if (comp.contains("EQ")) {
            return leftSide == rightSide;
        } else if (comp.contains("GE")) {
            return leftSide >= rightSide;
        } else if (comp.contains("GT")) {
            return leftSide > rightSide;
        } else if (comp.contains("NE")) {
            return leftSide != rightSide;
        } else if (comp.contains("M2")) {
            return (leftSide % 2) == (rightSide % 2); // they are equal modulo 2
        }

        return false;
    }

    public static String operatorName(final String comp) {
        // should this function be somewhere else?
        // leftSide COMPARED to rightSide:
        if (comp.contains("LT")) {
            return " less than ";
        } else if (comp.contains("LE")) {
            return " less or equal to ";
        } else if (comp.contains("EQ")) {
            return " equal to ";
        } else if (comp.contains("GT")) {
            return " greater than ";
        } else if (comp.contains("GE")) {
            return " greater or equal to ";
        } else if (comp.contains("NE")) {
            return " not equal to ";
        } else if (comp.contains("M2")) {
            return " is modulo 2 equal to"; // should not show this to players
        }
        return " ? ";
    }

}
