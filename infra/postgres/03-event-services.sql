-- Safe to apply to an existing stack. Existing database and login passwords are preserved.
\getenv audit_owner_password AUDIT_OWNER_PASSWORD
\getenv audit_password AUDIT_DB_PASSWORD
\getenv notification_password NOTIFICATION_DB_PASSWORD
\getenv backup_password BACKUP_DB_PASSWORD
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', role_name, pass)
FROM (VALUES ('audit_owner', :'audit_owner_password'), ('audit_app', :'audit_password'),
             ('notification_app', :'notification_password'), ('backup_reader', :'backup_password')) AS roles(role_name, pass)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = role_name) \gexec
SELECT format('CREATE DATABASE %I OWNER %I', db, owner_name)
FROM (VALUES ('audit_db','audit_owner'), ('notification_db','notification_app')) AS databases(db, owner_name)
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = db) \gexec
REVOKE ALL ON DATABASE audit_db, notification_db FROM PUBLIC;
GRANT CONNECT ON DATABASE audit_db TO audit_app, audit_owner;
GRANT CONNECT ON DATABASE notification_db TO notification_app;

\connect transaction_db
GRANT CONNECT ON DATABASE transaction_db TO backup_reader;
GRANT USAGE ON SCHEMA public TO backup_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO backup_reader;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE transaction_app IN SCHEMA public GRANT SELECT ON TABLES TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE transaction_app IN SCHEMA public GRANT SELECT ON SEQUENCES TO backup_reader;

\connect risk_db
GRANT CONNECT ON DATABASE risk_db TO backup_reader;
GRANT USAGE ON SCHEMA public TO backup_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO backup_reader;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE risk_app IN SCHEMA public GRANT SELECT ON TABLES TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE risk_app IN SCHEMA public GRANT SELECT ON SEQUENCES TO backup_reader;

\connect auth_db
GRANT CONNECT ON DATABASE auth_db TO backup_reader;
GRANT USAGE ON SCHEMA public TO backup_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO backup_reader;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE auth_app IN SCHEMA public GRANT SELECT ON TABLES TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE auth_app IN SCHEMA public GRANT SELECT ON SEQUENCES TO backup_reader;

\connect customer_db
GRANT CONNECT ON DATABASE customer_db TO backup_reader;
GRANT USAGE ON SCHEMA public TO backup_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO backup_reader;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE customer_app IN SCHEMA public GRANT SELECT ON TABLES TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE customer_app IN SCHEMA public GRANT SELECT ON SEQUENCES TO backup_reader;

\connect audit_db
GRANT CONNECT ON DATABASE audit_db TO backup_reader;
GRANT USAGE ON SCHEMA public TO backup_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO backup_reader;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE audit_owner IN SCHEMA public GRANT SELECT ON TABLES TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE audit_owner IN SCHEMA public GRANT SELECT ON SEQUENCES TO backup_reader;

\connect notification_db
GRANT CONNECT ON DATABASE notification_db TO backup_reader;
GRANT USAGE ON SCHEMA public TO backup_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO backup_reader;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE notification_app IN SCHEMA public GRANT SELECT ON TABLES TO backup_reader;
ALTER DEFAULT PRIVILEGES FOR ROLE notification_app IN SCHEMA public GRANT SELECT ON SEQUENCES TO backup_reader;
