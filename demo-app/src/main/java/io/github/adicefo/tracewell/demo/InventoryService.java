package io.github.adicefo.tracewell.demo;

import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Pretends to check the warehouse: stock is random, so some orders hit low or no stock. */
@Service
public class InventoryService {

    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);

    public void reserve(String sku, int quantity) {
        int inStock = ThreadLocalRandom.current().nextInt(0, 40);
        if (inStock < quantity) {
            throw new OutOfStockException(sku + " is out of stock (" + inStock + " left, " + quantity + " wanted)");
        }
        if (inStock - quantity < 5) {
            log.warn("Stock for {} is low: {} left after this order", sku, inStock - quantity);
        }
        log.debug("Reserved {} x {}", quantity, sku);
    }
}
