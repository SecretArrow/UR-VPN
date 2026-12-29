package dev.urvpn.tunnel.core;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

public class FreshIpPolicyTest {
    private static ProviderEntry p(String id) {
        try {
            return ProviderEntry.from(new JSONObject().put("client_id", id));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test public void planSkipsTriedAndDuplicates() {
        List<ProviderEntry> plan = FreshIpPolicy.plan(Arrays.asList(p("a"), p("b"), p("a"), p("c")),
                new HashSet<>(Collections.singletonList("b")), 5);
        assertEquals(2, plan.size());
        assertEquals("a", plan.get(0).clientId);
        assertEquals("c", plan.get(1).clientId);
    }

    @Test public void planHonoursLimit() {
        List<ProviderEntry> plan = FreshIpPolicy.plan(Arrays.asList(p("a"), p("b"), p("c")), null, 2);
        assertEquals(2, plan.size());
    }

    @Test public void planEmpty() {
        assertTrue(FreshIpPolicy.plan(null, null, 3).isEmpty());
        assertTrue(FreshIpPolicy.plan(Collections.emptyList(), new HashSet<>(Collections.singletonList("a")), 3).isEmpty());
    }

    @Test public void verdicts() {
        assertEquals(FreshIpPolicy.Verdict.ACCEPT, FreshIpPolicy.verdict("1.2.3.4", false, true));
        assertEquals(FreshIpPolicy.Verdict.REJECT_USED, FreshIpPolicy.verdict("1.2.3.4", true, true));
        assertEquals(FreshIpPolicy.Verdict.ACCEPT, FreshIpPolicy.verdict("1.2.3.4", true, false));
        assertEquals(FreshIpPolicy.Verdict.UNVERIFIED, FreshIpPolicy.verdict("", false, true));
        assertEquals(FreshIpPolicy.Verdict.ACCEPT, FreshIpPolicy.verdict("", false, false));
    }
}
