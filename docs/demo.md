# Demo Walkthrough

This walkthrough runs a purchase, a replayed payment, a refund, the order and payment lookups, and the audit and reconciliation checks against a local instance. Start the stack as described in [Running Locally](../README.md#running-locally). The script uses fixed idempotency keys, so reset to a clean database before each run:

```powershell
docker compose down -v
docker compose up -d postgres keycloak
```

## Fake Provider Behavior

The local profile uses the fake payment provider. It is deterministic and needs no external account:

| Input | Result |
| --- | --- |
| Payment token `pm_approved` | Approved payment |
| Payment token `pm_card_declined` | Declined payment |
| Payment token `pm_provider_timeout` | Provider timeout |
| Refund reason `customer_request` | Approved refund |
| Refund reason `fake_provider_declined` | Declined refund |
| Refund reason `fake_provider_timeout` | Provider timeout |

A declined refund can be retried: send the refund again with a new `Idempotency-Key`.

## Walkthrough

Run this in PowerShell once the API is up. Any HTTP client can make the same calls.

```powershell
$base = "http://localhost:8080"
$tokenEndpoint = "http://localhost:8081/realms/ecommerce/protocol/openid-connect/token"

function Get-DemoToken($username, $password) {
    (Invoke-RestMethod `
        -Method Post `
        -Uri $tokenEndpoint `
        -ContentType "application/x-www-form-urlencoded" `
        -Body @{
            client_id = "ecommerce-web"
            grant_type = "password"
            username = $username
            password = $password
        }).access_token
}

$customerToken = Get-DemoToken "customer@example.com" "customer-password"
$adminToken = Get-DemoToken "admin@example.com" "admin-password"
$auditorToken = Get-DemoToken "auditor@example.com" "auditor-password"

$customerHeaders = @{ Authorization = "Bearer $customerToken" }
$adminHeaders = @{ Authorization = "Bearer $adminToken" }
$auditorHeaders = @{ Authorization = "Bearer $auditorToken" }

$profile = Invoke-RestMethod -Method Post -Uri "$base/customer/profile/me" -Headers $customerHeaders
$profile

$products = Invoke-RestMethod -Method Get -Uri "$base/products" -Headers $customerHeaders
$products.content

$cart = Invoke-RestMethod -Method Post -Uri "$base/cart" -Headers $customerHeaders

$cart = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/cart/$($cart.cartId)/items" `
    -Headers $customerHeaders `
    -ContentType "application/json" `
    -Body (@{ productId = 501; quantity = 1 } | ConvertTo-Json)

$order = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/checkout" `
    -Headers $customerHeaders `
    -ContentType "application/json" `
    -Body (@{ cartId = $cart.cartId } | ConvertTo-Json)

$paymentHeaders = @{
    Authorization = "Bearer $customerToken"
    "Idempotency-Key" = "demo-payment-001"
}

$paymentBody = @{
    orderId = $order.orderId
    provider = "fake"
    paymentMethodToken = "pm_approved"
} | ConvertTo-Json

$payment = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/payments" `
    -Headers $paymentHeaders `
    -ContentType "application/json" `
    -Body $paymentBody

$paymentReplay = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/payments" `
    -Headers $paymentHeaders `
    -ContentType "application/json" `
    -Body $paymentBody

$refundHeaders = @{
    Authorization = "Bearer $customerToken"
    "Idempotency-Key" = "demo-refund-001"
}

$refund = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/payments/$($payment.paymentId)/refunds" `
    -Headers $refundHeaders `
    -ContentType "application/json" `
    -Body (@{ reason = "customer_request" } | ConvertTo-Json)

$orderView = Invoke-RestMethod -Method Get -Uri "$base/orders/$($order.orderId)" -Headers $customerHeaders
$paymentView = Invoke-RestMethod -Method Get -Uri "$base/payments/$($payment.paymentId)" -Headers $customerHeaders

$ledger = Invoke-RestMethod -Method Get -Uri "$base/ledger/transactions?limit=10" -Headers $auditorHeaders
$audit = Invoke-RestMethod -Method Get -Uri "$base/audit/events?limit=10" -Headers $auditorHeaders
$auditVerification = Invoke-RestMethod -Method Get -Uri "$base/audit/events/verification" -Headers $auditorHeaders
$reconciliation = Invoke-RestMethod -Method Post -Uri "$base/reconciliation/runs" -Headers $adminHeaders

$payment
$paymentReplay
$refund
$orderView
$paymentView
$ledger
$auditVerification
$reconciliation
```

What to look for:

- `$payment.paymentId` and `$paymentReplay.paymentId` match, proving idempotent replay.
- `$payment.provider` and `$refund.provider` are `fake`, proving provider identity is carried in responses.
- `$orderView.status` and `$paymentView.status` are both `REFUNDED`, read back through the order and payment lookups.
- `$ledger` includes payment capture and refund ledger transactions.
- `$auditVerification.verified` is `True`.
- `$reconciliation.healthy` is `True`.

## Optional Stripe Sandbox Run

Enable both providers and keep `fake` as the active default, using Stripe sandbox keys:

```powershell
$env:SPRING_PROFILES_ACTIVE = "local"
$env:PAYMENT_PROVIDER_ACTIVE = "fake"
$env:PAYMENT_PROVIDER_ENABLED = "fake,stripe"
$env:STRIPE_SECRET_KEY = "sk_test_replace_me"
$env:STRIPE_WEBHOOK_SECRET = "whsec_replace_me"
$env:STRIPE_CONNECT_TIMEOUT_MS = "2000"
$env:STRIPE_READ_TIMEOUT_MS = "5000"
.\mvnw.cmd spring-boot:run
```

Forward Stripe webhooks to the API with the Stripe CLI, and copy the `whsec_...` value it prints into `STRIPE_WEBHOOK_SECRET` before starting the API:

```powershell
stripe login
stripe listen --forward-to localhost:8080/payments/provider-webhooks/stripe
```

Synthetic `stripe trigger ...` events are useful for checking signature delivery, but events without this app's metadata may be stored as rejected or reconciliation-required. For a real run, create the payment through the API:

1. Authenticate as `customer@example.com`, create a cart, add a product, and check out.
2. Confirm the checkout response contains both `fake` and `stripe` in `allowedPaymentProviders`.
3. Create a payment with an explicit Stripe provider:

```powershell
$stripePaymentHeaders = @{
    Authorization = "Bearer $customerToken"
    "Idempotency-Key" = "stripe-payment-smoke-001"
}

$stripePaymentBody = @{
    orderId = $order.orderId
    provider = "stripe"
    paymentMethodToken = "pm_card_visa"
} | ConvertTo-Json

$stripePayment = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/payments" `
    -Headers $stripePaymentHeaders `
    -ContentType "application/json" `
    -Body $stripePaymentBody

$stripePayment.provider
$stripePayment.providerPaymentId
```

4. Verify the payment response has `provider` set to `stripe` and a Stripe `providerPaymentId` such as `pi_...`.
5. Let the Stripe CLI forward the provider webhook, or replay the matching event from the Stripe dashboard or CLI.
6. Verify the order state, ledger entries, audit event, provider webhook event, and reconciliation report.
7. Create a refund for the Stripe payment. The refund request body still contains only the reason; the response should contain `provider` set to `stripe` and a Stripe refund id such as `re_...`.
8. Verify reversing ledger entries, audit, provider webhook replay safety, and a healthy reconciliation report.
