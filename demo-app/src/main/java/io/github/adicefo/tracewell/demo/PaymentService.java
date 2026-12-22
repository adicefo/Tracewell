package io.github.adicefo.tracewell.demo;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Pretends to call a payment provider: usually fine, sometimes slow, declined or timing out. */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    public void charge(String orderId, BigDecimal amount) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int outcome = random.nextInt(100);
        if (outcome < 5) {
            throw new PaymentFailedException("Payment provider did not answer for order " + orderId,
                    new SocketTimeoutException("Read timed out after 2000 ms"));
        }
        if (outcome < 10) {
            throw new PaymentFailedException("Card declined for order " + orderId + ": insufficient funds", null);
        }
        int latencyMillis = random.nextInt(20, 3_000);
        if (latencyMillis > 2_000) {
            log.warn("Payment provider answered slowly: {} ms", latencyMillis);
        }
        log.debug("Charged {} EUR in {} ms", amount, latencyMillis);
    }
}
