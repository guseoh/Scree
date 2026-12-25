package io.github.guseoh.scree.sample;

import io.github.guseoh.scree.capture.CallSiteResolver;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CallSiteResolverTest {

    @Test
    void resolvesFirstNonInfrastructureApplicationFrame() {
        String callSite = CallSiteResolver.resolveApplicationCallSite();
        assertNotNull(callSite);
        assertTrue(callSite.startsWith("io.github.guseoh.scree.sample.CallSiteResolverTest.resolvesFirstNonInfrastructureApplicationFrame("),
                "Unexpected callSite: " + callSite);
        assertTrue(callSite.contains("CallSiteResolverTest.java:"));
    }
}
