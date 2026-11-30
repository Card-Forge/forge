package forge.game.ability;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.testng.annotations.Test;

import forge.StaticData;
import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.card.ICardFace;
import forge.game.Game;
import forge.game.ability.effects.ChooseCardNameEffect;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import static org.testng.Assert.assertEquals;

public class ChooseCardNameEffectTest extends AITest {

    @Test
    public void backFacesUseFrontFaceManaValue() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        List<String> offered = new ArrayList<>();
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public String chooseCardName(SpellAbility sa, Predicate<ICardFace> cpp, String valid, String message) {
                offered.addAll(StaticData.instance().getCommonCards().streamAllFaces().filter(cpp)
                        .map(ICardFace::getName).distinct().sorted().collect(Collectors.toList()));
                return "";
            }
        });
        Card svega = addCard("Svega, the Unconventional", p);
        SpellAbility sa = svega.getSpellAbilities().stream().filter(s -> s.getApi() == ApiType.NameCard).findFirst().get();
        sa.setActivatingPlayer(p);
        sa.setXManaCostPaid(0);

        new ChooseCardNameEffect().resolve(sa);

        // transformed back faces like Garruk, the Veil-Cursed have mana value 4, not 0
        assertEquals(offered, List.of("Garruk the Slayer"));
    }
}
