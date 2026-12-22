# ADR 0010: Modules Refer to Each Other by ID

## Status

Accepted.

## Context

Each module had its own packages, but its JPA entities pointed at other modules' entities: a cart at its owner and products, an order at its customer and products, and a payment at its order. To fill those foreign keys, the cart and order code built stand-in `UserModel` and `ProductModel` objects. The payment code locked orders through the order module's repository and set an order to paid or refunded by calling its entity, so those changes bypassed the order module. ArchUnit checked layers and loops, but nothing stopped one module's database code from using another's.

## Decision

- **An entity holds another module's ID, not its entity.** `PaymentRecord.orderId`, `CustomerOrderRecord.customerId`, `OrderItemRecord.productId`, `CartModel.ownerId` and `CartItemModel.productId` map the same columns as before, so the schema did not change.
- **The database keeps its foreign keys.** A payment still cannot point at an order that does not exist.
- **A module reads or changes another module's data through that module's `application` package.** Payment reads, locks and updates orders through `PaymentOrderPort`, inside its own transaction, so a payment and the order status it changes still commit together. The cart gets product names, prices and availability from the catalog's `CartProductLookupPort`. Cart and checkout check ownership by customer ID, as orders and payments already did.
- **Read-only queries may read another module's tables when they compare data across modules.** Reconciliation reads the payment, refund, webhook and ledger tables. The query that finds unpaid orders to expire, which payment answers for the order module, joins orders with payments. The product listing joins inventory for stock counts.
- **ArchUnit enforces the rule.** `modulesMustNotUseEachOthersInfrastructure` fails when one module's infrastructure uses another's, except for reconciliation's two read-only repositories. Earlier rules already keep `api`, `application` and `domain` code out of every infrastructure package.

## Consequences

- Loading a payment no longer loads its order and customer, and the stand-in entities are gone.
- The order module makes every change to an order's status.
- Loading a cart takes one more query, for its products by ID, and checking cart ownership looks up the caller's customer ID.
- ArchUnit cannot see JPQL strings, so this record lists the read-only queries above.

## Alternatives Considered

- Separate schemas, or no foreign keys between modules' tables: rejected. The keys protect payments and orders, and ADR 0001 chose a modular monolith so that one database transaction can protect a workflow across modules.
- An event that tells the order module a payment succeeded: rejected. The payment and the order's status would no longer change in one transaction.
