-- A failed refund moved no money, so the customer may retry it with a new idempotency key.
-- A payment can therefore collect any number of failed refunds, but at most one refund that has not
-- failed: pending, waiting on an unknown provider outcome, waiting on the ledger, or succeeded.
DROP INDEX ux_refund_record_payment_id;

CREATE UNIQUE INDEX ux_refund_record_payment_id_not_failed
    ON refund_record (payment_id)
    WHERE status <> 'FAILED';
