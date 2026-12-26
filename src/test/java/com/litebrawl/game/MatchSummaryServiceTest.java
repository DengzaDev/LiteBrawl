package com.litebrawl.game;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 单局结算的排序与统计逻辑。 */
class MatchSummaryServiceTest {

    @Test
    @DisplayName("击杀降序，同击杀按死亡升序，再同按名字升序")
    void rankingOrder() {
        List<MatchSummaryService.Entry> list = new ArrayList<>(List.of(
                new MatchSummaryService.Entry("Bob", 3, 1),
                new MatchSummaryService.Entry("Alice", 3, 0),
                new MatchSummaryService.Entry("Carol", 5, 4),
                new MatchSummaryService.Entry("Dave", 3, 0),
                new MatchSummaryService.Entry("Eve", 1, 9)
        ));
        MatchSummaryService.sortEntries(list);
        assertEquals(List.of("Carol", "Alice", "Dave", "Bob", "Eve"),
                list.stream().map(MatchSummaryService.Entry::name).toList());
    }

    @Test
    @DisplayName("空列表排序不报错")
    void emptyList() {
        List<MatchSummaryService.Entry> empty = new ArrayList<>();
        MatchSummaryService.sortEntries(empty);
        assertEquals(0, empty.size());
    }
}
