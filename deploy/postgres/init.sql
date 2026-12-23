-- Runs once, on an empty data directory. The auditor reads the core's tables and writes only to its own schema.
\getenv core_pw CORE_DB_PASSWORD
\getenv auditor_pw AUDITOR_DB_PASSWORD
-- An unset password leaves its placeholder unexpanded, so the statement fails and the database does not start.
CREATE ROLE core_app LOGIN PASSWORD :'core_pw';
CREATE ROLE auditor LOGIN PASSWORD :'auditor_pw';
GRANT CREATE ON SCHEMA public TO core_app;
CREATE SCHEMA audit AUTHORIZATION auditor;
ALTER DEFAULT PRIVILEGES FOR ROLE core_app IN SCHEMA public GRANT SELECT ON TABLES TO auditor;
