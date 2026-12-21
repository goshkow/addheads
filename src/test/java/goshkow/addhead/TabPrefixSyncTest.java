package goshkow.addhead;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression tests for stale player-list prefixes after a group change. */
class TabPrefixSyncTest {

    private static final String HEAD = "%rel_addhead_tab_head%";
    private static final String VIP = "&aVIP&7 | &a";

    @Test
    void groupChangeReplacesOurStoredPrefix() {
        assertTrue(TabApiBridge.needsPrefixSync(HEAD + "&7", VIP));
        assertEquals(VIP, TabApiBridge.selectBasePrefix(HEAD + "&7", VIP));
    }

    @Test
    void unchangedPrefixIsNotResent() {
        assertFalse(TabApiBridge.needsPrefixSync(HEAD + VIP, VIP));
    }

    @Test
    void prefixesFromOtherPluginsAreKept() {
        assertFalse(TabApiBridge.needsPrefixSync("&cEvent ", VIP));
        assertEquals("&cEvent ", TabApiBridge.selectBasePrefix("&cEvent ", VIP));
    }

    @Test
    void missingValuesAreSafe() {
        assertFalse(TabApiBridge.needsPrefixSync(null, VIP));
        assertFalse(TabApiBridge.needsPrefixSync(HEAD + VIP, null));
        assertEquals("", TabApiBridge.selectBasePrefix(null, null));
    }
}
