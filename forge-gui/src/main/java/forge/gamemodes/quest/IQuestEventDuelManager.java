package forge.gamemodes.quest;

import java.util.List;

public interface IQuestEventDuelManager {
    Iterable<QuestEventDuel> getAllDuels();
    Iterable<QuestEventDuel> getDuels(QuestEventDifficulty difficulty);
    List<QuestEventDuel> generateDuels();
    void randomizeOpponents();
}
