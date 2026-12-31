package forge.gamemodes.limited;

import forge.ai.AITest;
import forge.deck.Deck;
import forge.util.storage.StorageBase;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.testng.Assert.assertEquals;

public class CustomLimitedTest extends AITest {
    @Test
    public void userDefinitionsAddToAndReplaceStockOnes() throws IOException {
        final Path stock = Files.createTempDirectory("stock");
        final Path user = Files.createTempDirectory("user");
        write(stock, "a.draft", "Name:Stock only", "DeckFile:Cube", "NumPacks:3");
        write(stock, "b.draft", "Name:Shared", "DeckFile:Cube", "NumPacks:3");
        write(user, "mine.draft", "Name:Shared", "DeckFile:Cube", "NumPacks:5");
        write(user, "new.draft", "Name:User only", "DeckFile:Cube", "NumPacks:4");
        write(user, "broken.draft", "Name:Broken", "DeckFile:Cube", "Booster:many Any");
        write(user, "empty.draft");

        assertEquals(packsByName(stock, user), Map.of("Stock only", 3, "Shared", 5, "User only", 4));
        assertEquals(packsByName(stock, user.resolve("missing")), Map.of("Stock only", 3, "Shared", 3));
    }

    private static Map<String, Integer> packsByName(final Path stock, final Path user) {
        final StorageBase<Deck> cubes = new StorageBase<>("Cubes", null, new TreeMap<>(Map.of("Cube", new Deck("Cube"))));
        return CustomLimited.loadAll(stock.toFile(), user.toFile(), ".draft", cubes).stream()
                .collect(Collectors.toMap(CustomLimited::getName, CustomLimited::getNumPacks));
    }

    private static void write(final Path folder, final String name, final String... lines) throws IOException {
        Files.write(folder.resolve(name), List.of(lines));
    }
}
