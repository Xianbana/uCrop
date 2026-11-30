package com.yalantis.ucrop;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class PromotionPopupEventsTest {
    @Test public void recordsEachAcceptedClickAndOnlyOneActualShowAndClose() {
        List<String> events = new ArrayList<>();
        PromotionPopupEvents tracker = new PromotionPopupEvents((name, reason) -> events.add(name));
        tracker.shown(); tracker.shown(); tracker.clicked(); tracker.clicked();
        tracker.dismissed(); tracker.dismissed(); tracker.clicked();
        assertEquals(Arrays.asList("show", "click", "click", "close"), events);
    }

    @Test public void storeNavigationAndLifecycleCleanupDoNotCountAsUserClose() {
        List<String> events = new ArrayList<>();
        PromotionPopupEvents tracker = new PromotionPopupEvents((name, reason) -> events.add(name));
        tracker.shown(); tracker.clicked(); tracker.suppressClose(); tracker.dismissed();
        assertEquals(Arrays.asList("show", "click"), events);
    }

    @Test public void failedStoreNavigationStillAllowsUserToClose() {
        List<String> events = new ArrayList<>();
        PromotionPopupEvents tracker = new PromotionPopupEvents((name, reason) -> {
            events.add(name);
            if (name.equals("close")) assertEquals("user", reason);
        });
        tracker.clicked(); tracker.dismissed(); // Nothing was shown yet.
        tracker.shown(); tracker.clicked(); tracker.suppressClose(); tracker.allowUserClose(); tracker.dismissed();
        assertEquals(Arrays.asList("show", "click", "close"), events);
    }
}
