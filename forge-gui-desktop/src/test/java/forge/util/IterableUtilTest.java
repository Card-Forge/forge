package forge.util;

import forge.util.collect.FCollection;
import org.testng.annotations.Test;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;

public class IterableUtilTest {

    @Test(timeOut = 5000)
    public void classFilterUsesSourceIteratorWhenRandomAccessListChanges() throws Exception {
        final SnapshotIteratorList values = new SnapshotIteratorList();
        values.add("first");
        values.add(1);
        values.add("second");

        final Iterator<String> filtered = IterableUtil.filter(values, String.class).iterator();
        assertEquals(filtered.next(), "first");

        // Change the source from another thread while the filtered iterator is still in use.
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            final Future<?> mutation = executor.submit(() -> {
                values.remove(2);
                values.add(2, "third");
            });
            mutation.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        // The in-progress iterator follows the source's snapshot iterator, not its fail-fast spliterator.
        assertEquals(filtered.next(), "second");
        assertFalse(filtered.hasNext());

        // A new iterator sees the updated collection.
        final List<String> current = new ArrayList<>();
        for (final String value : IterableUtil.filter(values, String.class)) {
            current.add(value);
        }
        assertEquals(current, List.of("first", "third"));
    }

    /** A random-access list whose iterator delegates to FCollection's snapshot-on-write iterator. */
    private static final class SnapshotIteratorList extends AbstractList<Object> implements RandomAccess {
        private final FCollection<Object> values = new FCollection<>();

        @Override
        public Object get(final int index) {
            return values.get(index);
        }

        @Override
        public int size() {
            return values.size();
        }

        @Override
        public Iterator<Object> iterator() {
            return values.iterator();
        }

        @Override
        public void add(final int index, final Object element) {
            values.add(index, element);
            modCount++;
        }

        @Override
        public Object remove(final int index) {
            final Object removed = values.remove(index);
            modCount++;
            return removed;
        }
    }
}
