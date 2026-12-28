-- 18/12/26 · order-service · create the database
-- Run: psql -h localhost -U postgres -f "order-service/scripts/SQL scripts/01_create_database.sql"
-- Then run 02_create_tables.sql and 03_seed_data.sql on the new database.

CREATE DATABASE algotrade_order_db
    ENCODING 'UTF8'
    LOCALE 'C'
    LOCALE_PROVIDER builtin
    BUILTIN_LOCALE 'C.UTF-8'      -- the same sorting on Windows, Linux and AWS
    TEMPLATE template0;
