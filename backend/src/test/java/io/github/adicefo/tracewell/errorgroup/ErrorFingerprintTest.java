package io.github.adicefo.tracewell.errorgroup;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ErrorFingerprintTest {

    private static final String NPE = "java.lang.NullPointerException";

    // What Logback's ThrowableProxyUtil sends (the same format as printStackTrace).
    private static final String STACK_TRACE = """
            java.lang.NullPointerException: Cannot invoke "String.trim()" because "couponCode" is null
            \tat io.github.adicefo.tracewell.demo.DiscountService.apply(DiscountService.java:21)
            \tat io.github.adicefo.tracewell.demo.OrderSimulator.placeOrder(OrderSimulator.java:62)
            \tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
            \tat java.base/java.lang.reflect.Method.invoke(Method.java:580)
            \tat org.springframework.scheduling.support.ScheduledMethodRunnable.runInternal(ScheduledMethodRunnable.java:130)
            \tat org.springframework.scheduling.support.ScheduledMethodRunnable.run(ScheduledMethodRunnable.java:124)
            """;

    @ParameterizedTest
    @ValueSource(strings = {"TRACE", "DEBUG", "INFO", "WARN"})
    void onlyErrorAndFatalAreGrouped(String level) {
        assertThat(ErrorFingerprint.of(level, "boom", NPE, STACK_TRACE)).isEmpty();
        assertThat(ErrorFingerprint.of("ERROR", "boom", NPE, STACK_TRACE)).isPresent();
        assertThat(ErrorFingerprint.of("FATAL", "boom", NPE, STACK_TRACE)).isPresent();
    }

    @Test
    void hashIsHexSha256AndTheSameForTheSameInput() {
        ErrorFingerprint a = error("boom", NPE, STACK_TRACE);
        ErrorFingerprint b = error("boom", NPE, STACK_TRACE);

        assertThat(a.hash()).matches("[0-9a-f]{64}").isEqualTo(b.hash());
    }

    // --- Exceptions with a stack trace ---

    @Test
    void exceptionMessageAndLineNumbersDoNotMatter() {
        String movedCode = STACK_TRACE.replace("DiscountService.java:21", "DiscountService.java:35")
                .replace("OrderSimulator.java:62", "OrderSimulator.java:70");

        assertThat(error("first message", NPE, STACK_TRACE).hash())
                .isEqualTo(error("another message", NPE, movedCode).hash());
    }

    @Test
    void exceptionClassAndThrowingMethodDoMatter() {
        String base = error("boom", NPE, STACK_TRACE).hash();

        assertThat(error("boom", "java.lang.IllegalStateException", STACK_TRACE).hash()).isNotEqualTo(base);
        assertThat(error("boom", NPE, STACK_TRACE.replace("DiscountService.apply", "DiscountService.remove")).hash())
                .isNotEqualTo(base);
    }

    @Test
    void onlyTheTopFiveFramesCount() {
        String differentSixthFrame = STACK_TRACE.replace("ScheduledMethodRunnable.run(", "SomethingElse.run(");
        String differentFifthFrame = STACK_TRACE.replace("ScheduledMethodRunnable.runInternal(", "SomethingElse.run(");

        assertThat(error("boom", NPE, differentSixthFrame).hash()).isEqualTo(error("boom", NPE, STACK_TRACE).hash());
        assertThat(error("boom", NPE, differentFifthFrame).hash()).isNotEqualTo(error("boom", NPE, STACK_TRACE).hash());
    }

    @Test
    void framesOfCausesAreIgnored() {
        String wrapped = """
                com.example.PaymentFailedException: Payment provider did not answer
                \tat com.example.PaymentService.charge(PaymentService.java:20)
                Caused by: java.net.SocketTimeoutException: Read timed out after %d ms
                \tat com.example.HttpClient.read(HttpClient.java:%d)
                """;

        assertThat(ErrorFingerprint.topFrames(wrapped.formatted(2000, 1)))
                .containsExactly("com.example.PaymentService.charge");
        assertThat(error("boom", "com.example.PaymentFailedException", wrapped.formatted(2000, 1)).hash())
                .isEqualTo(error("boom", "com.example.PaymentFailedException", wrapped.formatted(5000, 99)).hash());
    }

    @Test
    void stackTraceWithoutAtLinesHasNoFrames() {
        assertThat(ErrorFingerprint.topFrames("Traceback (most recent call last):\n  File \"app.py\", line 3"))
                .isEmpty();
        assertThat(ErrorFingerprint.topFrames(null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "com.example.Shop.pay(Shop.java:42)                                  | com.example.Shop.pay",
            "com.example.Shop.pay(Shop.java:42) ~[shop.jar:1.2.3]                | com.example.Shop.pay",
            "com.example.Shop.pay(Unknown Source)                                | com.example.Shop.pay",
            "java.base/java.util.Objects.requireNonNull(Objects.java:233)        | java.util.Objects.requireNonNull",
            "java.base@21.0.2/java.lang.Thread.run(Thread.java:1583)             | java.lang.Thread.run",
            "app//com.example.Shop.pay(Shop.java:42)                             | com.example.Shop.pay",
            "com.example.Shop$$Lambda/0x000001e0010c4a38.run(Unknown Source)     | com.example.Shop$$Lambda.run",
            "com.example.Shop$$Lambda$14/0x0000000800c1a2b0.run(Unknown Source)  | com.example.Shop$$Lambda$.run",
            "com.example.Shop.lambda$placeOrder$0(Shop.java:12)                  | com.example.Shop.lambda$placeOrder$",
            "com.example.Shop$1.run(Shop.java:12)                                | com.example.Shop$.run",
            "jdk.internal.reflect.GeneratedMethodAccessor12.invoke(Unknown Source) | jdk.internal.reflect.GeneratedMethodAccessor.invoke",
            "com.example.Shop$$SpringCGLIB$$0.pay(<generated>)                   | com.example.Shop$$SpringCGLIB$$.pay",
    })
    void framesAreNormalizedToStableNames(String frame, String expected) {
        assertThat(ErrorFingerprint.normalizeFrame(frame)).isEqualTo(expected);
    }

    @Test
    void titleIsTheExceptionAndWhereItWasThrown() {
        assertThat(error("boom", NPE, STACK_TRACE).title()).isEqualTo("NullPointerException in DiscountService.apply");
    }

    // --- Exceptions without frames, and plain error messages ---

    @Test
    void exceptionWithoutFramesUsesClassAndNormalizedMessage() {
        ErrorFingerprint a = error("Order 1234 failed", "com.example.OrderException", null);

        assertThat(a.hash()).isEqualTo(error("Order 98 failed", "com.example.OrderException", "no frames").hash());
        assertThat(a.hash()).isNotEqualTo(error("Order 1234 failed", "com.example.OtherException", null).hash());
        assertThat(a.hash()).isNotEqualTo(error("Order 1234 failed", null, null).hash());
        assertThat(a.title()).isEqualTo("OrderException: Order <num> failed");
    }

    @Test
    void messageWithoutExceptionIsGroupedByItsNormalizedText() {
        ErrorFingerprint a = error("Could not save order ord-1234 for user 42", null, null);

        assertThat(a.hash()).isEqualTo(error("Could not save order ord-77 for user 9", null, null).hash());
        assertThat(a.hash()).isNotEqualTo(error("Could not load order ord-1234 for user 42", null, null).hash());
        assertThat(a.title()).isEqualTo("Could not save order ord-<num> for user <num>");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Timeout after 2000 ms                                       | Timeout after <num> ms",
            "Took 1.25s on 10.0.0.12:5432                                | Took <num>s on <num>",
            "User 3f2c1a9e-7b4d-4c1e-9f0a-2b6d8e1c5a70 not found          | User <uuid> not found",
            "Object at 0x7ffd5e8c3a10 and hash 9f86d081884c7d65          | Object at <hex> and hash <hex>",
            "Deadline accepted, cafebabe stays                           | Deadline accepted, cafebabe stays",
            "  spaces   and\ttabs  folded                                 | spaces and tabs folded",
    })
    void messageNormalizationReplacesVariableParts(String message, String expected) {
        assertThat(ErrorFingerprint.normalizeMessage(message)).isEqualTo(expected);
    }

    @Test
    void titleUsesTheFirstLineAndIsCut() {
        assertThat(error("First line\nsecond line", null, null).title()).isEqualTo("First line");
        assertThat(error("x".repeat(5000), null, null).title()).hasSize(ErrorFingerprint.MAX_TITLE_LENGTH);
    }

    @Test
    void emptyMessagesStillGetATitle() {
        assertThat(error("", null, null).title()).isEqualTo("(empty message)");
        assertThat(error("   ", "com.example.OrderException", null).title()).isEqualTo("OrderException");
    }

    @Test
    void longMessagesAreComparedByTheirStart() {
        String start = "Request failed: " + "a".repeat(ErrorFingerprint.MAX_NORMALIZED_MESSAGE_LENGTH);

        assertThat(error(start + " tail one", null, null).hash()).isEqualTo(error(start + " tail two", null, null).hash());
    }

    private static ErrorFingerprint error(String message, String exceptionClass, String stackTrace) {
        Optional<ErrorFingerprint> fingerprint = ErrorFingerprint.of("ERROR", message, exceptionClass, stackTrace);
        assertThat(fingerprint).isPresent();
        return fingerprint.get();
    }
}
