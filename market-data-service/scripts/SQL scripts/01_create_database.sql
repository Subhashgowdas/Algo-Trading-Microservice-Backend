-- 23/12/26 · market-data-service · create the database
-- Run: psql -h localhost -U postgres -f "market-data-service/scripts/SQL scripts/01_create_database.sql"
-- Then run 02_create_tables.sql on the new database.

CREATE DATABASE algotrade_market_db
    ENCODING 'UTF8'
    LOCALE 'C'
    LOCALE_PROVIDER builtin
    BUILTIN_LOCALE 'C.UTF-8'      -- the same sorting on Windows, Linux and AWS
    TEMPLATE template0;
