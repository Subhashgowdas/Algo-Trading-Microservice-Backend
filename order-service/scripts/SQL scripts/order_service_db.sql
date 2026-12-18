-- order-service database: creates the empty database once (it fails if it already exists; it never drops).
-- Run: psql -h localhost -U postgres -f "order-service/scripts/SQL scripts/order_service_db.sql"
-- The tables and seed data are created by the service itself at startup (Flyway,
-- order-service/src/main/resources/db/migration). Schema changes go there as new V<n>__name.sql files.

-- Builtin C.UTF-8 locale: same sorting on Windows, Linux and Amazon RDS.
CREATE DATABASE algotrade_order_db
    WITH ENCODING = 'UTF8'
         LOCALE = 'C'
         LOCALE_PROVIDER = builtin
         BUILTIN_LOCALE = 'C.UTF-8'
         TEMPLATE = template0;
