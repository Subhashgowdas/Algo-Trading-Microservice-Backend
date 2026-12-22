-- 22/12/26 · order-service · the order book: today's orders of a user, newest first, and one order's journal
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/12_22-12-26_order_book.sql"

CREATE INDEX idx_broker_orders_user_created ON broker_orders (user_id, created_at DESC);
CREATE INDEX idx_order_events_order ON order_events (order_id, id) WHERE order_id IS NOT NULL;
