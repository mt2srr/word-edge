package cn.wordedge.app;

import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.Rating;
import io.github.openspacedrepetition.Scheduler;
import io.github.openspacedrepetition.State;

import org.junit.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class MemoryTest {
    private static final Instant START = Instant.parse("2022-11-29T12:30:00Z");

    @Test
    public void matchesUpstreamDefaultParameterSequence() {
        // java-fsrs v1.0.0, FSRSTest.testReviewCard, with fuzzing disabled.
        Scheduler scheduler = Memory.scheduler(90);
        Card card = Card.builder().cardId(1).due(START).build();
        Rating[] ratings = {
                Rating.GOOD, Rating.GOOD, Rating.GOOD, Rating.GOOD, Rating.GOOD, Rating.GOOD,
                Rating.AGAIN, Rating.AGAIN, Rating.GOOD, Rating.GOOD, Rating.GOOD, Rating.GOOD, Rating.GOOD
        };
        List<Long> intervals = new ArrayList<>();
        for (Rating rating : ratings) {
            Instant now = card.getDue();
            card = scheduler.reviewCard(card, rating, now).card();
            intervals.add(Duration.between(now, card.getDue()).toDays());
        }
        assertEquals(List.of(0L, 4L, 14L, 45L, 135L, 372L, 0L, 0L, 2L, 5L, 10L, 20L, 40L), intervals);
    }

    @Test
    public void distinguishesFailureAndDifficultRecall() {
        assertEquals(Rating.AGAIN, Memory.rating(LearningEvent.Result.WRONG));
        assertEquals(Rating.AGAIN, Memory.rating(LearningEvent.Result.HINTED));
        assertEquals(Rating.AGAIN, Memory.rating(LearningEvent.Result.REVEALED));
        assertEquals(Rating.HARD, Memory.rating(LearningEvent.Result.HARD));
        assertEquals(Rating.GOOD, Memory.rating(LearningEvent.Result.RIGHT));

        Scheduler scheduler = Memory.scheduler(90);
        Card fresh = Card.builder().cardId(2).due(START).build();
        Card forgotten = scheduler.reviewCard(fresh, Rating.AGAIN, START).card();
        assertEquals(State.LEARNING, forgotten.getState());
        assertEquals(START.plusSeconds(60), forgotten.getDue());
        Card reviewed = scheduler.reviewCard(fresh, Rating.GOOD, START).card();
        assertEquals(START.plusSeconds(600), reviewed.getDue());
        reviewed = scheduler.reviewCard(reviewed, Rating.GOOD, reviewed.getDue()).card();
        Instant overdue = reviewed.getDue().plus(Duration.ofDays(5));
        Card lapsed = scheduler.reviewCard(reviewed, Rating.AGAIN, overdue).card();
        assertEquals(State.RELEARNING, lapsed.getState());
        assertEquals(overdue.plusSeconds(600), lapsed.getDue());
        Card recalled = scheduler.reviewCard(reviewed, Rating.HARD, overdue).card();
        assertEquals(State.REVIEW, recalled.getState());
        assertTrue(recalled.getDue().isAfter(lapsed.getDue()));
    }
}
