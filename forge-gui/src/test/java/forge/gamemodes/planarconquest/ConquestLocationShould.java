package forge.gamemodes.planarconquest;

import org.testng.annotations.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ConquestLocation} is a coordinate on the conquest map: two locations built from the same
 * plane, region, row and column point at the same spot and must act as one key in a {@link HashSet}
 * or {@link HashMap} (e.g. tracking visited/unlocked locations). That only holds when equals() and
 * hashCode() agree. These need no running game.
 */
public class ConquestLocationShould {

    // A null plane keeps the test free of game-model setup. equals() compares the plane by reference,
    // so two locations are equal when they share the same plane object, and null == null satisfies that.
    private static ConquestLocation at(final int regionIndex, final int row, final int col) {
        return new ConquestLocation(null, regionIndex, row, col);
    }

    @Test
    public void giveEqualLocationsTheSameHashCode() {
        assertThat(at(1, 2, 3)).isEqualTo(at(1, 2, 3));
        assertThat(at(1, 2, 3).hashCode()).isEqualTo(at(1, 2, 3).hashCode());
    }

    @Test
    public void beFoundInAHashSetByAnEqualLocation() {
        final Set<ConquestLocation> visited = new HashSet<>();
        visited.add(at(1, 2, 3));

        assertThat(visited).contains(at(1, 2, 3));
        assertThat(visited).doesNotContain(at(1, 2, 4));
    }

    @Test
    public void resolveToTheSameValueThroughAHashMapKey() {
        final Map<ConquestLocation, String> map = new HashMap<>();
        map.put(at(0, 0, 0), "start");

        assertThat(map.get(at(0, 0, 0))).isEqualTo("start");
    }
}
