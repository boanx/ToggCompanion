package com.togg.companion.core;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
public class HomeCardLayoutTest {
    private List<String> flatten(List<List<String>> rows) { List<String> keys = new ArrayList<>(); for (List<String> row : rows) keys.addAll(row); return keys; }
    @Test public void wideCardsKeepChosenPositionAmongGridCards() {
        assertEquals(Arrays.asList("location", "tires", "abrp", "battery", "odometer", "drive", "12v", "climate"),
                flatten(HomeCardLayout.rows("location,tires,abrp,battery,odometer,drive,12v,climate", HomeCardLayout.DEFAULT_ORDER, 2)));
    }
    @Test public void hiddenWideCardsStayHiddenAndDoNotChangeOrder() {
        assertEquals(Arrays.asList("tires", "battery"), flatten(HomeCardLayout.rows("location,tires,abrp,battery", "tires,battery", 2)));
    }
    @Test public void upgradePreservesHiddenExistingCardsAndAddsOnlyNewCards() {
        assertEquals("battery,odometer,climate,abrp", HomeCardLayout.upgradeVisible("battery,drive,tires,location,12v", "battery"));
        assertEquals("location,battery,drive,tires,12v,odometer,climate,abrp", HomeCardLayout.order("location,battery,drive,tires,12v"));
    }
    @Test public void upgradeFromV2AddsClimateWhilePreservingHiddenCards() {
        String v2Order = "odometer,battery,drive,tires,location,12v,abrp";
        String v2Visible = "odometer,battery,location";
        assertEquals("odometer,battery,location,climate", HomeCardLayout.upgradeVisible(v2Order, v2Visible));
        assertEquals("odometer,battery,drive,tires,location,12v,abrp,climate", HomeCardLayout.order(v2Order));
    }
    @Test public void oneColumnAndTwoColumnsPreserveSameDisplayOrder() {
        String order = "tires,location,battery,drive,climate,abrp,12v,odometer";
        assertEquals(flatten(HomeCardLayout.rows(order, HomeCardLayout.DEFAULT_ORDER, 1)), flatten(HomeCardLayout.rows(order, HomeCardLayout.DEFAULT_ORDER, 2)));
    }
    @Test public void defaultLayoutPacksHeroCardsAndBalancedGridRows() {
        assertFalse(HomeCardLayout.fullWidth("battery"));
        assertFalse(HomeCardLayout.fullWidth("tires"));
        assertFalse(HomeCardLayout.fullWidth("location"));
        assertFalse(HomeCardLayout.fullWidth("abrp"));
        List<List<String>> rows = HomeCardLayout.rows(HomeCardLayout.DEFAULT_ORDER, HomeCardLayout.DEFAULT_VISIBLE, 2);
        assertEquals(Arrays.asList(
                Arrays.asList("battery", "tires"),
                Arrays.asList("odometer", "drive"),
                Arrays.asList("climate", "12v")
        ), rows);
    }
    @Test public void optionalCardsAndReorderedHeroCardsRespectSavedOrder() {
        List<List<String>> rows = HomeCardLayout.rows(
                "abrp,tires,location,drive,battery,odometer,climate,12v",
                "abrp,tires,location,drive,battery,odometer",
                2);
        assertEquals(Arrays.asList(
                Arrays.asList("abrp", "tires"),
                Arrays.asList("location", "drive"),
                Arrays.asList("battery", "odometer")
        ), rows);
    }
}
