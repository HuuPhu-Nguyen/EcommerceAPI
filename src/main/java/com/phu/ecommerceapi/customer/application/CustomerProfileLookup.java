package com.phu.ecommerceapi.customer.application;

import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;

public interface CustomerProfileLookup {

    Optional<CustomerProfile> findCurrentUserProfile(CurrentUser currentUser);

    CustomerProfilePageResponse findProfiles(int page, int size);

    /**
     * Returns the signed-in customer's id, which orders and payments record as their owner.
     */
    default long requireCustomerId(CurrentUser currentUser) {
        if (currentUser == null) {
            throw new AccessDeniedException("Authenticated customer is required");
        }
        return findCurrentUserProfile(currentUser)
                .map(CustomerProfile::customerId)
                .orElseThrow(() -> new NotFoundException("Customer profile not found"));
    }
}
