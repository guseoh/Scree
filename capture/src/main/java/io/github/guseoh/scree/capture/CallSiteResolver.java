package io.github.guseoh.scree.capture;

import java.util.List;

/**
 * Walk stacks on slow releases and, when explicitly enabled, on acquisition and SQL execution.
 */
public final class CallSiteResolver {
    private static final boolean TRACE = Boolean.getBoolean("scree.callSites");

    static boolean enabled() {
        return TRACE;
    }

    static String diagnosticSite() {
        return TRACE ? resolveApplicationCallSite() : null;
    }

    private static final StackWalker WALKER = StackWalker.getInstance();
    private static final List<String> INFRA_PREFIXES = List.of(
            "java.", "javax.", "jdk.", "sun.", "jakarta.",
            "org.springframework.", "org.hibernate.", "org.apache.",
            "com.zaxxer.hikari.", "com.mysql.", "org.h2.", "org.postgresql.",
            "io.github.guseoh.scree.capture.", "io.github.guseoh.scree.starter.",
            "org.junit.", "worker.org.gradle."
    );

    private CallSiteResolver() {}

    public static String resolveApplicationCallSite() {
        try {
            return WALKER.walk(frames -> frames
                    .filter(f -> !isInfrastructure(f.getClassName()))
                    .findFirst()
                    .map(CallSiteResolver::formatFrame)
                    .orElse(null));
        } catch (Throwable ignored) {
            return null; // the lease release is still recorded, without a call site
        }
    }

    private static boolean isInfrastructure(String className) {
        if (className == null) {
            return true;
        }
        for (String prefix : INFRA_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return className.contains("$$SpringCGLIB$$") || className.contains("$Proxy");
    }

    private static String formatFrame(StackWalker.StackFrame frame) {
        String file = frame.getFileName();
        int line = frame.getLineNumber();
        if (file != null && line > 0) {
            return frame.getClassName() + "." + frame.getMethodName() + "(" + file + ":" + line + ")";
        }
        return frame.getClassName() + "." + frame.getMethodName();
    }
}
