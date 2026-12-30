package com.oneswap.core;

import com.oneswap.core.EnemyMarks.Book;
import com.oneswap.core.EnemyMarks.Change;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EnemyMarksTest {
    private final Book book = new Book();
    private final UUID a = new UUID(0, 1);
    private final UUID b = new UUID(0, 2);

    @Test
    void onlyOneTogglePerPairOnSamePlayer() {
        assertEquals(Change.NONE, book.press(a, 0));
        assertEquals(Change.ADDED, book.press(a, 350_000_000));
        assertEquals(Change.NONE, book.press(a, 450_000_000));
        assertTrue(book.contains(a));
        assertEquals(Change.REMOVED, book.press(a, 500_000_000));
        assertFalse(book.contains(a));
    }

    @Test
    void expiredClicksMissesAndDifferentTargetsBreakThePair() {
        assertEquals(Change.NONE, book.press(a, 0));
        assertEquals(Change.NONE, book.press(a, 350_000_001));
        assertEquals(Change.NONE, book.press(null, 400_000_000));
        assertEquals(Change.NONE, book.press(a, 500_000_000));
        assertEquals(Change.NONE, book.press(b, 600_000_000));
        assertEquals(Change.ADDED, book.press(b, 700_000_000));
        assertFalse(book.contains(a));
        assertTrue(book.contains(b));
        book.press(a, 800_000_000);
        book.reset();
        assertFalse(book.contains(b));
        assertEquals(Change.NONE, book.press(a, 900_000_000));
    }
}
