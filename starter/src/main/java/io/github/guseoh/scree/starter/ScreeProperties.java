package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.capture.CaptureConfig;
import io.github.guseoh.scree.capture.CaptureControlFilter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Configuration properties for Scree Spring Boot auto-configuration.
 * All dynamic control endpoints remain disabled by default for safety.
 */
@ConfigurationProperties(prefix = "scree")
public class ScreeProperties {
    private boolean enabled = true;
    private Duration drainTimeout = CaptureConfig.DEFAULT_DRAIN_TIMEOUT;
    private final Captures captures = new Captures();
    private final Control control = new Control();
    private final LockPolling lockPolling = new LockPolling();
    private final StaticCapture capture = new StaticCapture();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Duration getDrainTimeout() {
        return drainTimeout;
    }

    public void setDrainTimeout(Duration drainTimeout) {
        this.drainTimeout = drainTimeout == null ? CaptureConfig.DEFAULT_DRAIN_TIMEOUT : drainTimeout;
    }

    public Captures getCaptures() {
        return captures;
    }

    public Control getControl() {
        return control;
    }

    public LockPolling getLockPolling() {
        return lockPolling;
    }

    public StaticCapture getCapture() {
        return capture;
    }

    public static class Captures {
        private Path dir = Path.of(System.getProperty("user.home"), ".scree", "captures");

        public Path getDir() {
            return dir;
        }

        public void setDir(Path dir) {
            this.dir = dir;
        }
    }

    public static class Control {
        private boolean enabled = false;
        private String basePath = CaptureControlFilter.DEFAULT_BASE_PATH;
        private boolean allowInProd = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBasePath() {
            return basePath;
        }

        public void setBasePath(String basePath) {
            this.basePath = basePath;
        }

        public boolean isAllowInProd() {
            return allowInProd;
        }

        public void setAllowInProd(boolean allowInProd) {
            this.allowInProd = allowInProd;
        }
    }

    public static class LockPolling {
        private boolean enabled = true;
        private String url;
        private String username;
        private String password;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class StaticCapture {
        private Path path;
        private int capacity = CaptureConfig.DEFAULT_CAPACITY;
        private String label = "static-capture";

        public Path getPath() {
            return path;
        }

        public void setPath(Path path) {
            this.path = path;
        }

        public int getCapacity() {
            return capacity;
        }

        public void setCapacity(int capacity) {
            this.capacity = capacity;
        }

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label;
        }
    }
}
