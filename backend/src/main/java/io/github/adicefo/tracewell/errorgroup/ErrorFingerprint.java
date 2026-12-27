package io.github.adicefo.tracewell.errorgroup;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Which error group an entry belongs to: entries with the same fingerprint in a project are one group.
 * <p>
 * Only ERROR and FATAL entries are grouped. The fingerprint is a SHA-256 over a normalized description:
 * <ul>
 *   <li>exception with a Java stack trace: the exception class plus the top {@value #TOP_FRAMES} frames of the
 *       outermost exception, as {@code package.Class.method} (no file or line number, so a redeploy that only
 *       moves code keeps its groups; generated names like lambdas are normalized too);</li>
 *   <li>exception without frames: the exception class plus the normalized message;</li>
 *   <li>no exception: the normalized message, in which numbers, UUIDs and hex ids are replaced by placeholders,
 *       so "order 1234 failed" and "order 5678 failed" are one group.</li>
 * </ul>
 * The exception message is left out when there are frames: it often holds ids and values, while the
 * class and the place it was thrown from say what the error is.
 *
 * @param hash  hex SHA-256, stored in {@code log_entries.fingerprint} and {@code error_groups.fingerprint}
 * @param title short readable name for the group, built from the same normalized input
 */
public record ErrorFingerprint(String hash, String title) {

    static final int TOP_FRAMES = 5;
    static final int MAX_TITLE_LENGTH = 300;
    // Messages can be 32 KB; the start says what happened, a long tail is usually a dump of variable data.
    static final int MAX_NORMALIZED_MESSAGE_LENGTH = 1000;

    private static final Set<String> GROUPED_LEVELS = Set.of("ERROR", "FATAL");

    private static final Pattern UUID = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    // Hashes, object ids, addresses: 8+ hex characters with at least one digit (so plain words like
    // "deadline" or "accepted" stay), with or without 0x.
    private static final Pattern HEX = Pattern.compile("\\b(?:0[xX])?(?=[0-9a-fA-F]*\\d)[0-9a-fA-F]{8,}\\b");
    // Integers, decimals, versions and IPs as one placeholder, also inside identifiers (user42, ord-1234).
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,:]\\d+)*");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    // Frame normalization, applied to "package.Class.method" (the "(File.java:12)" part is already cut off):
    // JDK 21 hidden-class lambdas carry an address ("Foo$$Lambda/0x0000020001234567.run"),
    private static final Pattern HIDDEN_CLASS_ADDRESS = Pattern.compile("/0x[0-9a-fA-F]+");
    // module or class loader prefixes ("java.base/", "app//", "java.base@21.0.2/") depend on the runtime,
    private static final Pattern MODULE_PREFIX = Pattern.compile("^[^/]*/+");
    // and counters in generated names ("$$Lambda$14", "lambda$run$0", "Foo$1", "GeneratedMethodAccessor12",
    // "$$SpringCGLIB$$0") change between builds or runs.
    private static final Pattern GENERATED_COUNTER = Pattern.compile("(\\$|Accessor)\\d+");

    /** Empty for levels that are not grouped. Expects the stored (already normalized) values. */
    public static Optional<ErrorFingerprint> of(String level, String message, String exceptionClass,
                                                String stackTrace) {
        if (!GROUPED_LEVELS.contains(level)) {
            return Optional.empty();
        }
        String normalizedMessage = normalizeMessage(message);
        if (exceptionClass == null) {
            return Optional.of(new ErrorFingerprint(
                    sha256("message\n" + normalizedMessage),
                    title(firstLine(normalizedMessage))));
        }
        List<String> frames = topFrames(stackTrace);
        if (frames.isEmpty()) {
            return Optional.of(new ErrorFingerprint(
                    sha256("exception\n" + exceptionClass + "\n" + normalizedMessage),
                    title(normalizedMessage.isEmpty()
                            ? simpleName(exceptionClass)
                            : simpleName(exceptionClass) + ": " + firstLine(normalizedMessage))));
        }
        return Optional.of(new ErrorFingerprint(
                sha256("exception\n" + exceptionClass + "\n" + String.join("\n", frames)),
                title(simpleName(exceptionClass) + " in " + shortFrame(frames.getFirst()))));
    }

    static String normalizeMessage(String message) {
        if (message == null) {
            return "";
        }
        String normalized = UUID.matcher(message).replaceAll("<uuid>");
        normalized = HEX.matcher(normalized).replaceAll("<hex>");
        normalized = NUMBER.matcher(normalized).replaceAll("<num>");
        // Keeps line breaks (the title uses the first line) but folds runs of spaces and tabs.
        normalized = normalized.lines()
                .map(line -> WHITESPACE.matcher(line).replaceAll(" ").strip())
                .filter(line -> !line.isEmpty())
                .collect(Collectors.joining("\n"));
        return truncate(normalized, MAX_NORMALIZED_MESSAGE_LENGTH);
    }

    /**
     * The first frames of the outermost exception, in the format of Java's {@code printStackTrace} (which is
     * also what Logback sends): lines starting with {@code at}, up to the first {@code Caused by:}.
     */
    static List<String> topFrames(String stackTrace) {
        List<String> frames = new ArrayList<>(TOP_FRAMES);
        if (stackTrace == null) {
            return frames;
        }
        for (String line : (Iterable<String>) stackTrace.lines()::iterator) {
            String trimmed = line.strip();
            if (trimmed.startsWith("Caused by:") || trimmed.startsWith("Suppressed:")) {
                break;
            }
            if (trimmed.startsWith("at ")) {
                String frame = normalizeFrame(trimmed.substring(3));
                if (!frame.isEmpty()) {
                    frames.add(frame);
                }
                if (frames.size() == TOP_FRAMES) {
                    break;
                }
            }
        }
        return frames;
    }

    static String normalizeFrame(String frame) {
        int location = frame.indexOf('(');
        String method = (location >= 0 ? frame.substring(0, location) : frame).strip();
        method = HIDDEN_CLASS_ADDRESS.matcher(method).replaceAll("");
        method = MODULE_PREFIX.matcher(method).replaceFirst("");
        return GENERATED_COUNTER.matcher(method).replaceAll("$1");
    }

    /** {@code com.example.shop.Checkout.pay} becomes {@code Checkout.pay}. */
    private static String shortFrame(String frame) {
        int methodDot = frame.lastIndexOf('.');
        int classDot = methodDot > 0 ? frame.lastIndexOf('.', methodDot - 1) : -1;
        return frame.substring(classDot + 1);
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private static String firstLine(String text) {
        int end = text.indexOf('\n');
        return end < 0 ? text : text.substring(0, end);
    }

    private static String title(String text) {
        String title = truncate(text.strip(), MAX_TITLE_LENGTH);
        return title.isEmpty() ? "(empty message)" : title;
    }

    /** Cuts to {@code max} characters without splitting a surrogate pair. */
    private static String truncate(String value, int max) {
        if (value.length() <= max) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }

    private static String sha256(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // Every Java runtime must provide SHA-256.
            throw new IllegalStateException(e);
        }
    }
}
