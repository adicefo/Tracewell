package io.github.adicefo.tracewell.demo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Places one random order per tick. The MDC fields become Tracewell properties, so one order's
 * lines can be found with {@code prop=orderId=ord-12345}.
 */
@Component
public class OrderSimulator {

    private static final Logger log = LoggerFactory.getLogger(OrderSimulator.class);
    private static final List<String> REGIONS = List.of("eu", "us", "apac");
    private static final List<String> SKUS = List.of("SKU-COFFEE", "SKU-MUG", "SKU-GRINDER", "SKU-FILTER");

    private final InventoryService inventory;
    private final PaymentService payments;
    private final DiscountService discounts;
    private final String tracewellUrl;

    public OrderSimulator(InventoryService inventory, PaymentService payments, DiscountService discounts,
                          @Value("${tracewell.url}") String tracewellUrl) {
        this.inventory = inventory;
        this.payments = payments;
        this.discounts = discounts;
        this.tracewellUrl = tracewellUrl;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void started() {
        // The URL only, never the API key.
        log.info("Demo shop started, sending logs to {}", tracewellUrl);
    }

    @Scheduled(fixedDelayString = "${tracewell.demo.interval}")
    public void placeOrder() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String orderId = "ord-" + random.nextInt(10_000, 100_000);
        MDC.put("orderId", orderId);
        MDC.put("customerId", "cust-" + random.nextInt(1, 51));
        MDC.put("region", REGIONS.get(random.nextInt(REGIONS.size())));
        try {
            String sku = SKUS.get(random.nextInt(SKUS.size()));
            int quantity = random.nextInt(1, 4);
            log.debug("Cart loaded: {} x {}", quantity, sku);

            inventory.reserve(sku, quantity);
            BigDecimal total = BigDecimal.valueOf(random.nextDouble(5, 250)).setScale(2, RoundingMode.HALF_UP);
            // Most customers enter a coupon code, some don't.
            total = discounts.apply(total, random.nextInt(10) < 7 ? "WINTER10" : null);
            payments.charge(orderId, total);

            log.info("Order {} placed: {} x {}, total {} EUR", orderId, quantity, sku, total);
        } catch (OutOfStockException e) {
            // An expected business outcome: a warning, no stack trace.
            log.warn("Order {} rejected: {}", orderId, e.getMessage());
        } catch (PaymentFailedException e) {
            log.error("Payment failed for order {}", orderId, e);
        } catch (RuntimeException e) {
            log.error("Unexpected error while placing order {}", orderId, e);
        } finally {
            MDC.clear();
        }
    }
}
