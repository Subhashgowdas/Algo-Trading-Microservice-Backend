-- auth-service database: DELETES all data and creates an empty database.
-- Run: psql -h localhost -U postgres -f "auth-service/scripts/SQL scripts/auth_service_db.sql"
-- The tables and seed data are created by the service itself at startup (Flyway,
-- auth-service/src/main/resources/db/migration). Schema changes go there as new V<n>__name.sql files.

DROP DATABASE IF EXISTS algotrade_auth_db WITH (FORCE);

-- Builtin C.UTF-8 locale: same sorting on Windows, Linux and Amazon RDS.
CREATE DATABASE algotrade_auth_db
    WITH ENCODING = 'UTF8'
         LOCALE = 'C'
         LOCALE_PROVIDER = builtin
         BUILTIN_LOCALE = 'C.UTF-8'
         TEMPLATE = template0;
