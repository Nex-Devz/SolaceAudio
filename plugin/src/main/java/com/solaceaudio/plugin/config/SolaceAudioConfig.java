package com.solaceaudio.plugin.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import static com.solaceaudio.resolver.TrackResolutionEngine.ISRC_PATTERN;
import static com.solaceaudio.resolver.TrackResolutionEngine.QUERY_PATTERN;

@ConfigurationProperties(prefix = "plugins.solaceaudio")
@Component("solaceAudioConfigBean")
public class SolaceAudioConfig {

    private String[] providers = {
            "dzisrc:" + ISRC_PATTERN,
            "ytsearch:\"" + ISRC_PATTERN + "\"",
            "ytsearch:" + QUERY_PATTERN,
            "jssearch:" + QUERY_PATTERN,
            "scsearch:" + QUERY_PATTERN,
            "bcsearch:" + QUERY_PATTERN
    };
    private final SponsorBlock sponsorblock = new SponsorBlock();
    public SponsorBlock getSponsorblock() { return sponsorblock; }

    public static class SponsorBlock {
        private boolean enabled = true;
        private java.util.List<String> categories = java.util.List.of("sponsor", "selfpromo");
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public java.util.List<String> getCategories() { return categories; }
        public void setCategories(java.util.List<String> categories) { this.categories = categories; }
    }

    private boolean catalogFallback = true;

    public boolean isCatalogFallback() { return catalogFallback; }
    public void setCatalogFallback(boolean enabled) { catalogFallback = enabled; }

    private boolean passthrough = false;
    private final Crossfade crossfade = new Crossfade();

    public Crossfade getCrossfade() {
        return crossfade;
    }

    public boolean isPassthrough() {
        return passthrough;
    }

    public void setPassthrough(boolean passthrough) {
        this.passthrough = passthrough;
    }

    public String[] getProviders() {
        return providers;
    }

    public void setProviders(String[] providers) {
        this.providers = providers;
    }

    /** True-overlap crossfade between the end of a track and the start of the next one. */
    public static class Crossfade {

        private boolean enabled = false;
        private int defaultDurationMs = 5000;
        private String curve = "sinusoidal";
        private String mode = "equalPower";
        private int preloadAheadMs = 1500;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getDefaultDurationMs() {
            return defaultDurationMs;
        }

        public void setDefaultDurationMs(int defaultDurationMs) {
            this.defaultDurationMs = defaultDurationMs;
        }

        public String getCurve() {
            return curve;
        }

        public void setCurve(String curve) {
            this.curve = curve;
        }

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public int getPreloadAheadMs() {
            return preloadAheadMs;
        }

        public void setPreloadAheadMs(int preloadAheadMs) {
            this.preloadAheadMs = preloadAheadMs;
        }
    }
}
