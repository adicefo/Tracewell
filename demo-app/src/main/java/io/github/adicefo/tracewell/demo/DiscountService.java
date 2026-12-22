package io.github.adicefo.tracewell.demo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;

@Service
public class DiscountService {

    /**
     * Has a deliberate bug for the demo: a "loyalty check" path sometimes forgets that the coupon can
     * be missing, so a real NullPointerException with a real stack trace shows up in Tracewell.
     */
    public BigDecimal apply(BigDecimal total, String couponCode) {
        boolean loyaltyCheck = ThreadLocalRandom.current().nextInt(10) == 0;
        if (couponCode == null && !loyaltyCheck) {
            return total;
        }
        if (couponCode.trim().equalsIgnoreCase("WINTER10")) {
            return total.multiply(new BigDecimal("0.90")).setScale(2, RoundingMode.HALF_UP);
        }
        return total;
    }
}
