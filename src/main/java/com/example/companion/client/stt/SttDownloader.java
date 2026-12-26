package com.example.companion.client.stt;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Auto-downloads the Vosk speech-to-text components into {@code config/companion/stt/} on first
 * enable: the Vosk jar (Java bindings + all-platform native libs), the JNA jar, and the speech
 * model for the configured language. Everything is cached; subsequent uses reuse the files.
 */
public final class SttDownloader {
    private static final Logger LOGGER = LoggerFactory.getLogger(SttDownloader.class);

    // NOTE: pinned to 0.3.38 on purpose. The 0.3.45 release has a packaging bug — its Java
    // bindings call vosk_recognizer_set_grm, which is NOT present in its own bundled native lib,
    // causing an UnsatisfiedLinkError on Model construction. 0.3.38's bindings match its native
    // lib exactly (verified via nm), so it works. Do not bump to 0.3.45 until that is fixed.
    private static final String VOSK_VERSION = "0.3.38";
    private static final String JNA_VERSION = "5.14.0";
    private static final String MAVEN_CENTRAL = "https://repo1.maven.org/maven2";
    private static final String VOSK_MODELS_BASE = "https://alphacephei.com/vosk/models";
    private static final String STT_DIR = "stt";

    private SttDownloader() {}

    public static Path sttDir() {
        return Minecraft.getInstance().gameDirectory.toPath()
            .resolve("config").resolve("companion").resolve(STT_DIR);
    }

    public static Path libsDir() {
        return sttDir().resolve("libs");
    }

    public static Path voskJar() {
        return libsDir().resolve("vosk-" + VOSK_VERSION + ".jar");
    }

    public static Path jnaJar() {
        return libsDir().resolve("jna-" + JNA_VERSION + ".jar");
    }

    public static Path nativesDir() {
        return sttDir().resolve("natives");
    }

    public static Path modelDir(final String language, final String size) {
        return sttDir().resolve("models").resolve(language).resolve(size);
    }

    public static boolean areLibsDownloaded() {
        return Files.exists(voskJar()) && Files.exists(jnaJar());
    }

    public static boolean isModelDownloaded(final String language, final String size) {
        // The model zip extracts into a single nested folder (e.g. vosk-model-small-en-us-0.15/),
        // so the actual model files live one level below the size directory.
        final Path dir = modelDir(language, size);
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (final var stream = Files.list(dir)) {
            return stream.anyMatch(p -> Files.exists(p.resolve("conf").resolve("model.conf")));
        } catch (final IOException e) {
            return false;
        }
    }

    /** Returns the directory that actually contains the model files (the nested folder inside). */
    public static Path modelRoot(final String language, final String size) {
        final Path dir = modelDir(language, size);
        try (final var stream = Files.list(dir)) {
            final Path found = stream
                .filter(p -> Files.isDirectory(p) && Files.exists(p.resolve("conf").resolve("model.conf")))
                .findFirst()
                .orElse(null);
            if (found != null) {
                return found;
            }
        } catch (final IOException ignored) {
        }
        // Fall back to the size dir itself (in case the model was placed flat).
        return dir;
    }

    /** Downloads the Vosk + JNA jars (if not cached). Call from a background thread. */
    public static boolean downloadLibs() {
        if (areLibsDownloaded()) {
            return true;
        }
        try {
            Files.createDirectories(libsDir());
            LOGGER.info("STT: downloading Vosk jar...");
            download(MAVEN_CENTRAL + "/com/alphacephei/vosk/" + VOSK_VERSION
                + "/vosk-" + VOSK_VERSION + ".jar", voskJar());
            LOGGER.info("STT: downloading JNA jar...");
            download(MAVEN_CENTRAL + "/net/java/dev/jna/jna/" + JNA_VERSION
                + "/jna-" + JNA_VERSION + ".jar", jnaJar());
            LOGGER.info("STT: libs downloaded");
            return areLibsDownloaded();
        } catch (final Exception e) {
            LOGGER.error("STT: failed to download libs", e);
            return false;
        }
    }

    /** Extracts the platform native lib from the Vosk jar. Call from a background thread. */
    public static boolean extractNativeLib() {
        try {
            final Path natives = nativesDir();
            Files.createDirectories(natives);
            final String platformPath = nativeLibPathInJar();
            if (platformPath == null) {
                LOGGER.error("STT: no native lib for this platform");
                return false;
            }
            final Path target = natives.resolve(new File(platformPath).getName());
            if (Files.exists(target)) {
                return true;
            }
            LOGGER.info("STT: extracting native lib {} ...", platformPath);
            try (final ZipInputStream zis = new ZipInputStream(Files.newInputStream(voskJar()))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.getName().equals(platformPath)) {
                        Files.copy(zis, target, StandardCopyOption.REPLACE_EXISTING);
                        break;
                    }
                }
            }
            LOGGER.info("STT: native lib extracted to {}", target);
            return Files.exists(target);
        } catch (final Exception e) {
            LOGGER.error("STT: failed to extract native lib", e);
            return false;
        }
    }

    /**
     * Downloads + extracts the speech model for the language at the requested accuracy tier.
     * If the language has no model at that tier, it falls back to the small model. Call from a
     * background thread.
     */
    public static boolean downloadModel(final String language, final String size) {
        // Resolve the actual tier to use (fall back to small if the requested tier is unavailable).
        String tier = (size == null || size.isBlank()) ? "small" : size.toLowerCase();
        if (!tier.equals("small") && !tier.equals("medium") && !tier.equals("large")) {
            tier = "small";
        }
        String modelZipName = modelNameFor(language, tier);
        if (modelZipName == null) {
            // No model at this tier — fall back to small.
            LOGGER.info("STT: no '{}' model for '{}', falling back to small", tier, language);
            tier = "small";
            modelZipName = modelNameFor(language, tier);
        }
        if (modelZipName == null) {
            LOGGER.error("STT: no model for language '{}'", language);
            return false;
        }
        if (isModelDownloaded(language, tier)) {
            return true;
        }
        try {
            final Path zipPath = sttDir().resolve(modelZipName);
            final Path target = modelDir(language, tier);
            Files.createDirectories(target.getParent());

            // Download if the zip isn't present. If a PREVIOUS download was interrupted (partial zip),
            // the extraction below will fail — so on failure we delete the bad zip and re-download once.
            if (!Files.exists(zipPath)) {
                LOGGER.info("STT: downloading model {} ...", modelZipName);
                downloadProgress = 0.0; // reset progress for the new download
                download(VOSK_MODELS_BASE + "/" + modelZipName, zipPath);
            }

            try {
                LOGGER.info("STT: extracting model to {} ...", target);
                extractZip(zipPath, target);
                Files.deleteIfExists(zipPath);
                LOGGER.info("STT: model ready");
                return isModelDownloaded(language, tier);
            } catch (final Exception extractError) {
                // The zip is likely incomplete (interrupted download) — delete it and re-download once.
                LOGGER.warn("STT: extraction failed (incomplete zip?) — re-downloading: {}", extractError.getMessage());
                Files.deleteIfExists(zipPath);
                downloadProgress = 0.0;
                download(VOSK_MODELS_BASE + "/" + modelZipName, zipPath);
                LOGGER.info("STT: extracting model to {} ...", target);
                extractZip(zipPath, target);
                Files.deleteIfExists(zipPath);
                LOGGER.info("STT: model ready");
                return isModelDownloaded(language, tier);
            }
        } catch (final Exception e) {
            LOGGER.error("STT: failed to download model for '{}'", language, e);
            return false;
        }
    }

    /**
     * Returns the model zip name for a language at a given accuracy tier, or null if that language
     * has no model at that tier. Tiers:
     * <ul>
     *   <li><b>small</b> — ~40MB, fast, runs anywhere (default).</li>
     *   <li><b>medium</b> — ~130MB, better accuracy (the "lgraph" big-graph variant where available).</li>
     *   <li><b>large</b> — 1.5GB+, best accuracy, needs lots of RAM (server-grade models).</li>
     * </ul>
     * Not every language has a medium/large model; callers should fall back to small.
     */
    private static String modelNameFor(final String language, final String tier) {
        if (language == null) {
            return null;
        }
        final String lang = language.toLowerCase();
        // Small models (all languages).
        final String small = switch (lang) {
            case "en-us", "en_us", "english", "en" -> "vosk-model-small-en-us-0.15.zip";
            case "en-gb", "en_gb", "british" -> "vosk-model-small-en-us-0.15.zip";
            case "en-in", "en_in", "indian" -> "vosk-model-small-en-in-0.4.zip";
            case "de", "de-de", "german" -> "vosk-model-small-de-0.15.zip";
            case "fr", "fr-fr", "french" -> "vosk-model-small-fr-0.22.zip";
            case "es", "es-es", "spanish" -> "vosk-model-small-es-0.42.zip";
            case "it", "it-it", "italian" -> "vosk-model-small-it-0.22.zip";
            case "ja", "ja-jp", "japanese" -> "vosk-model-small-ja-0.22.zip";
            case "ko", "ko-kr", "korean" -> "vosk-model-small-ko-0.22.zip";
            case "cn", "zh", "zh-cn", "chinese" -> "vosk-model-small-cn-0.22.zip";
            case "ru", "ru-ru", "russian" -> "vosk-model-small-ru-0.22.zip";
            case "pt", "pt-br", "portuguese" -> "vosk-model-small-pt-0.3.zip";
            case "nl", "nl-nl", "dutch" -> "vosk-model-small-nl-0.4.zip";
            case "pl", "pl-pl", "polish" -> "vosk-model-small-pl-0.42.zip";
            case "tr", "tr-tr", "turkish" -> "vosk-model-small-tr-0.3.zip";
            case "vi", "vi-vn", "vietnamese" -> "vosk-model-small-vi-0.4.zip";
            default -> null;
        };
        // Medium models: the "lgraph" (big-graph) variants where they exist (~130MB).
        final String medium = switch (lang) {
            case "en-us", "en_us", "english", "en" -> "vosk-model-en-us-0.22-lgraph.zip";
            default -> null;
        };
        // Large models: server-grade high-accuracy models (1.5GB+, lots of RAM).
        final String large = switch (lang) {
            case "en-us", "en_us", "english", "en" -> "vosk-model-en-us-0.22.zip";
            case "cn", "zh", "zh-cn", "chinese" -> "vosk-model-cn-0.22.zip";
            case "ru", "ru-ru", "russian" -> "vosk-model-ru-0.42.zip";
            case "fr", "fr-fr", "french" -> "vosk-model-fr-0.22.zip";
            default -> null;
        };
        return switch (tier) {
            case "medium" -> medium != null ? medium : small;
            case "large" -> large != null ? large : small;
            default -> small;
        };
    }

    private static String nativeLibPathInJar() {
        final String os = System.getProperty("os.name").toLowerCase();
        final String arch = System.getProperty("os.arch").toLowerCase();
        if (os.contains("mac") || os.contains("darwin")) {
            return "darwin/libvosk.dylib";
        }
        if (os.contains("win")) {
            return "win32-x86-64/libvosk.dll";
        }
        if (os.contains("linux")) {
            return arch.contains("aarch64") || arch.contains("arm64")
                ? "linux-aarch64/libvosk.so" : "linux-x86-64/libvosk.so";
        }
        return null;
    }

    /**
     * Download progress for the in-flight model download, as a 0..1 fraction (or -1 if nothing is
     * downloading / the total size is unknown). Read by the config-screen status line to show a
     * percentage. Volatile so the render thread sees updates from the download thread.
     */
    private static volatile double downloadProgress = -1.0;
    /** Total bytes of the in-flight download (for the percentage), or -1 if unknown. */
    private static volatile long downloadTotalBytes = -1L;

    /** The current model-download progress (0..1), or -1 if nothing is downloading. */
    public static double getDownloadProgress() {
        return downloadProgress;
    }

    private static void download(final String url, final Path target)
            throws IOException, InterruptedException {
        final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
        final HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofMinutes(5))
            .GET()
            .build();
        final HttpResponse<InputStream> response = client.send(request,
            HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " for " + url);
        }
        // Track progress: total size from Content-Length, then report the fraction as bytes arrive.
        final long totalBytes = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
        downloadTotalBytes = totalBytes;
        downloadProgress = (totalBytes > 0) ? 0.0 : -1.0;
        Files.createDirectories(target.getParent());
        long downloaded = 0;
        try (final InputStream in = response.body();
             final FileOutputStream out = new FileOutputStream(target.toFile())) {
            final byte[] buf = new byte[65536];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
                downloaded += read;
                if (totalBytes > 0) {
                    downloadProgress = Math.min(1.0, (double) downloaded / totalBytes);
                }
            }
        }
        downloadProgress = 1.0;
    }

    private static void extractZip(final Path zipPath, final Path targetDir) throws IOException {
        try (final ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipPath))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                final Path out = targetDir.resolve(entry.getName()).normalize();
                if (!out.startsWith(targetDir)) {
                    continue; // zip-slip guard
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}