package com.phu.ecommerceapi.payment.application;

import com.phu.ecommerceapi.customer.application.CustomerProfileLookup;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class PaymentLookupService {

    private final PaymentAttemptPersistencePort paymentAttempts;
    private final CustomerProfileLookup customerProfileLookup;

    public PaymentLookupService(
            PaymentAttemptPersistencePort paymentAttempts,
            CustomerProfileLookup customerProfileLookup
    ) {
        this.paymentAttempts = paymentAttempts;
        this.customerProfileLookup = customerProfileLookup;
    }

    @Transactional(readOnly = true)
    public PaymentAttemptResponse getPayment(UUID paymentId, CurrentUser currentUser) {
        long customerId = customerProfileLookup.requireCustomerId(currentUser);
        PaymentAttemptView payment = paymentAttempts.findAttempt(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        if (payment.customerId() != customerId) {
            throw new AccessDeniedException("Payment does not belong to current user");
        }
        return PaymentAttemptResponse.from(payment);
    }
}
