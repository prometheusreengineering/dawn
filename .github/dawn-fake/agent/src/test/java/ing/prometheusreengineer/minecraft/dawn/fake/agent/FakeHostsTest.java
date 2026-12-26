package ing.prometheusreengineer.minecraft.dawn.fake.agent;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class FakeHostsTest {
    @Test
    void matchesListedHostsOnly() {
        FakeHosts fake = FakeHosts.parse(" api.dawn.gg , misc-api.dawn.gg,", "127.0.0.1");
        assertEquals(Set.of("api.dawn.gg", "misc-api.dawn.gg"), fake.hosts());
        assertTrue(fake.matches("api.dawn.gg"));
        assertTrue(fake.matches("API.Dawn.GG."));
        assertFalse(fake.matches("cdn.dawn.gg"));
        assertFalse(fake.matches("dawn.gg"));
    }

    @Test
    void emptyMatchesNothing() {
        FakeHosts fake = FakeHosts.parse("", "127.0.0.1");
        assertTrue(fake.hosts().isEmpty());
        assertFalse(fake.matches(""));
    }

    @Test
    void addressIsALiteral() {
        assertArrayEquals(new byte[] {127, 0, 47, 1}, FakeHosts.parse("a", "127.0.47.1").address().getAddress());
        assertEquals(16, FakeHosts.parse("a", "::1").address().getAddress().length);
        assertThrows(IllegalArgumentException.class, () -> FakeHosts.parse("a", "localhost"));
    }
}
