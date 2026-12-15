package com.yalantis.ucrop.interstitial;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class InterstitialPopupEventsTest {
    @Test public void recordsEachAcceptedClickAndOnlyOneActualShowAndClose() {
        List<String> events = new ArrayList<>();
        InterstitialPopupEvents tracker = new InterstitialPopupEvents(events::add);
        tracker.shown(); tracker.shown(); tracker.clicked(); tracker.clicked();
        tracker.dismissed(); tracker.dismissed(); tracker.clicked();
        assertEquals(Arrays.asList("show", "click", "click", "close"), events);
    }

    @Test public void storeNavigationAndLifecycleCleanupDoNotCountAsUserClose() {
        List<String> events = new ArrayList<>();
        InterstitialPopupEvents tracker = new InterstitialPopupEvents(events::add);
        tracker.shown(); tracker.clicked(); tracker.suppressClose(); tracker.dismissed();
        assertEquals(Arrays.asList("show", "click"), events);
    }

    @Test public void failedStoreNavigationStillAllowsUserToClose() {
        List<String> events = new ArrayList<>();
        InterstitialPopupEvents tracker = new InterstitialPopupEvents(events::add);
        tracker.clicked(); tracker.dismissed(); // Nothing was shown yet.
        tracker.shown(); tracker.clicked(); tracker.suppressClose(); tracker.allowUserClose(); tracker.dismissed();
        assertEquals(Arrays.asList("show", "click", "close"), events);
    }
}
