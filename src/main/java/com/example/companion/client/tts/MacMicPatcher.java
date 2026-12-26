package com.example.companion.client.tts;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opt-in macOS "microphone permission" patcher, modeled on the proven Simple Voice Chat hack.
 *
 * <p>The official Minecraft Launcher is a hardened-runtime {@code .app} bundle that lacks both
 * {@code NSMicrophoneUsageDescription} (in its Info.plist) and the
 * {@code com.apple.security.device.audio-input} entitlement. Because of that, macOS cannot show a
 * microphone permission prompt for the child java process — the mic silently returns silence. This
 * patcher fixes that by (1) adding the usage-description key to the launcher's Info.plist and
 * (2) stripping the launcher's code signature so macOS accepts the modified bundle.</p>
 *
 * <p><b>This modifies the user's Minecraft Launcher on disk.</b> It is OFF by default and only runs
 * when the user explicitly enables it in the config. It is idempotent: it only patches if the key is
 * missing, so re-running it is a no-op. When a launcher update replaces the bundle, the patch is
 * lost and must be re-enabled/re-applied.</p>
 */
public final class MacMicPatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(MacMicPatcher.class);

    /** The usage-description string added to the launcher's Info.plist. */
    private static final String USAGE_DESCRIPTION =
        "A Minecraft mod (Companion) is requesting access to the microphone.";

    private MacMicPatcher() {}

    /** Whether we've already attempted the patch this session (avoids re-running on every key press). */
    private static boolean attempted = false;

    /** Whether this is running on macOS. */
    public static boolean isMac() {
        final String os = System.getProperty("os.name").toLowerCase();
        return os.contains("mac") || os.contains("darwin");
    }

    /**
     * Applies the launcher patch if (and only if) the user has enabled it in the config, we're on
     * macOS, and the launcher hasn't already been patched. Runs on a background thread so it never
     * blocks the client init. Safe to call repeatedly — it's idempotent.
     */
    public static void patchIfEnabled() {
        if (!isMac()) {
            return;
        }
        // Only attempt once per session (this is also called on every key press as a fallback for
        // the early-init config-timing issue). The flag is set INSIDE the background task, after we
        // confirm the config is loaded, so an early-init call that reads a not-yet-loaded config
        // won't lock us out of a later retry.
        if (attempted) {
            return;
        }
        // Read the config on the background thread so the Forge config is definitely loaded by then
        // (during early client init it may not be). Wrap everything so nothing fails silently.
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            try {
                if (attempted) {
                    return; // another call already handled it
                }
                attempted = true;
                LOGGER.info("Companion: mic-patch hook reached (macOS detected)");
                final boolean enabled = Boolean.TRUE.equals(
                    com.example.companion.CompanionConfig.TTS_PATCH_LAUNCHER.get());
                final Path app = findLauncherApp();
                final boolean patched = app != null && isPatched(app);

                if (!enabled) {
                    // Config is off. If we'd patched before (marker exists), the user turned it off —
                    // clean up the marker so a future re-enable is treated as a fresh patch.
                    if (markerExists()) {
                        deleteMarker();
                        LOGGER.info("Companion: mic-patch disabled in config — removed the patch marker");
                    } else {
                        LOGGER.info("Companion: mic-patch is DISABLED in config — skipping");
                    }
                    return;
                }

                // Config is ON.
                if (app == null) {
                    LOGGER.warn("Companion: mic-patch is enabled but the Minecraft Launcher was not found "
                        + "(looked in /Applications and ~/Applications). Voice input may still be blocked.");
                    return;
                }
                if (patched) {
                    // Already patched — nothing to do. Ensure the marker exists (in case it was lost).
                    writeMarker();
                    LOGGER.info("Companion: launcher is already patched for mic access — nothing to do");
                    return;
                }

                // Config is ON but the patch is MISSING.
                if (markerExists()) {
                    // We patched this launcher before, but a launcher update wiped the patch. Per the
                    // user's preference, do NOT auto-re-patch — just remind them to re-enable it.
                    LOGGER.warn("Companion: the launcher patch is MISSING (a launcher update probably "
                        + "replaced it). To re-apply, toggle 'Patch launcher for mic access' OFF and ON "
                        + "again in Settings, then restart the launcher/game.");
                    return;
                }

                // First-time enable (config ON, patch missing, no marker) — apply the patch.
                LOGGER.info("Companion: mic-patch enabled — patching the Minecraft Launcher for mic access...");
                final boolean ok = patch(app);
                if (ok) {
                    writeMarker(); // record that we patched, so an update-wipe is detected next time
                    LOGGER.info("Companion: launcher patched. RESTART the launcher/game, then macOS should "
                        + "prompt for microphone access the first time you use voice input.");
                } else {
                    LOGGER.error("Companion: launcher patch FAILED. You may need to run the game from a "
                        + "terminal, or use a launcher with mic permission (e.g. PrismLauncher).");
                }
            } catch (final Throwable t) {
                LOGGER.error("Companion: mic-patch threw an unexpected error", t);
            }
        });
    }

    // ---- Patch marker (records that we've patched, so an update-wipe can be detected) ----

    /** The marker file path (in the companion config folder). */
    private static Path markerPath() {
        return net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath()
            .resolve("config").resolve("companion").resolve("stt").resolve(".launcher-patched");
    }

    /** Whether the patch marker exists (we've patched this launcher before). */
    private static boolean markerExists() {
        try {
            return Files.exists(markerPath());
        } catch (final Exception e) {
            return false;
        }
    }

    /** Writes the patch marker. */
    private static void writeMarker() {
        try {
            final Path p = markerPath();
            Files.createDirectories(p.getParent());
            Files.writeString(p, "patched");
        } catch (final IOException e) {
            LOGGER.debug("Companion: could not write patch marker", e);
        }
    }

    /** Deletes the patch marker. */
    private static void deleteMarker() {
        try {
            Files.deleteIfExists(markerPath());
        } catch (final IOException e) {
            LOGGER.debug("Companion: could not delete patch marker", e);
        }
    }

    /**
     * Locates the Minecraft Launcher {@code .app} bundle. Tries the standard install location first,
     * then falls back to a few common spots. Returns null if not found.
     */
    public static Path findLauncherApp() {
        final Path[] candidates = {
            Path.of("/Applications/Minecraft.app"),
            Path.of(System.getProperty("user.home"), "Applications/Minecraft.app"),
        };
        for (final Path candidate : candidates) {
            if (Files.isDirectory(candidate)
                && Files.exists(candidate.resolve("Contents/Info.plist"))) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Whether the launcher has already been patched (i.e. it already has the mic usage description).
     * A patched launcher does not need re-patching.
     */
    public static boolean isPatched(final Path appPath) {
        final Path plist = appPath.resolve("Contents/Info.plist");
        if (!Files.exists(plist)) {
            return false;
        }
        try {
            final String content = Files.readString(plist);
            return content.contains("NSMicrophoneUsageDescription");
        } catch (final IOException e) {
            return false;
        }
    }

    /**
     * Applies the patch: adds {@code NSMicrophoneUsageDescription} to the launcher's Info.plist and
     * strips its code signature. Call from a background thread. Returns true on success.
     *
     * <p>Order matters: strip the signature FIRST, then edit the plist (matching the Simple Voice
     * Chat approach) — editing a signed bundle would invalidate the signature anyway. Finally, we
     * <b>re-sign ad-hoc</b> so the launcher stays launchable (an unsigned bundle can make macOS
     * re-prompt for credentials / refuse to launch). The ad-hoc signature is local-only (not
     * notarized), which is fine for running the game.</p>
     */
    public static boolean patch(final Path appPath) {
        try {
            // 1. Strip the code signature (so macOS accepts the modified bundle).
            if (!removeSignature(appPath)) {
                return false;
            }
            // 2. Add the usage-description key to the Info.plist.
            if (!addUsageDescription(appPath)) {
                return false;
            }
            // 3. Re-sign ad-hoc so the launcher stays launchable and doesn't break.
            if (!resignAdHoc(appPath)) {
                LOGGER.warn("Companion: ad-hoc re-sign failed — the launcher may need to be re-signed "
                    + "manually: codesign --force --deep --sign - <Minecraft.app>");
            }
            LOGGER.info("Companion: patched the Minecraft Launcher for microphone access. "
                + "Restart the launcher/game for it to take effect.");
            return true;
        } catch (final Exception e) {
            LOGGER.error("Companion: failed to patch the Minecraft Launcher", e);
            return false;
        }
    }

    /** Strips the launcher's code signature via {@code codesign --deep --remove-signature}. */
    private static boolean removeSignature(final Path appPath) throws IOException, InterruptedException {
        return runCodesign(appPath, "stripped launcher signature",
            "--verbose", "--deep", "--remove-signature");
    }

    /**
     * Re-signs the launcher ad-hoc ({@code codesign --force --deep --sign -}) so it stays launchable
     * after the signature was stripped and the plist edited. Ad-hoc = signed with a local identity,
     * not notarized; that's fine for running the game and avoids the "unsigned app" credential prompts.
     */
    private static boolean resignAdHoc(final Path appPath) throws IOException, InterruptedException {
        return runCodesign(appPath, "re-signed launcher ad-hoc",
            "--force", "--deep", "--sign", "-");
    }

    /**
     * Runs a codesign command and logs the result. Returns true on success (exit 0). The log message
     * is passed separately so it isn't mistaken for a codesign argument or path.
     */
    private static boolean runCodesign(final Path appPath, final String logMessage, final String... args)
            throws IOException, InterruptedException {
        final java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("codesign");
        for (final String a : args) {
            cmd.add(a);
        }
        cmd.add(appPath.toFile().getAbsolutePath());
        final ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        final Process process = pb.start();
        final String output = readAll(process.getInputStream());
        final int exit = process.waitFor();
        if (exit != 0) {
            LOGGER.error("Companion: codesign failed (exit {}): {}", exit, output);
            return false;
        }
        LOGGER.info("Companion: {}", logMessage);
        return true;
    }

    /**
     * Adds {@code NSMicrophoneUsageDescription} to the launcher's Info.plist. Uses a simple,
     * dependency-free approach: insert the key right before the closing {@code </dict>}. This is
     * safe because the plist is a well-formed XML dict and we only append one key.
     */
    private static boolean addUsageDescription(final Path appPath) throws IOException {
        final Path plist = appPath.resolve("Contents/Info.plist");
        if (!Files.exists(plist)) {
            LOGGER.error("Companion: no Info.plist found at {}", plist);
            return false;
        }
        final String content = Files.readString(plist);
        if (content.contains("NSMicrophoneUsageDescription")) {
            LOGGER.info("Companion: launcher already has NSMicrophoneUsageDescription — nothing to add");
            return true;
        }
        final int closeDict = content.lastIndexOf("</dict>");
        if (closeDict < 0) {
            LOGGER.error("Companion: could not find </dict> in Info.plist — aborting");
            return false;
        }
        final String addition = "    <key>NSMicrophoneUsageDescription</key>\n"
            + "    <string>" + escapeXml(USAGE_DESCRIPTION) + "</string>\n";
        final String patched = content.substring(0, closeDict) + addition + content.substring(closeDict);
        Files.writeString(plist, patched);
        LOGGER.info("Companion: added NSMicrophoneUsageDescription to launcher Info.plist");
        return true;
    }

    /** Escapes a string for safe inclusion in XML. */
    private static String escapeXml(final String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Reads an InputStream fully into a String. */
    private static String readAll(final java.io.InputStream in) throws IOException {
        final StringBuilder sb = new StringBuilder();
        try (final BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(in))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}