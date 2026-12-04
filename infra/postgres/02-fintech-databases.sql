-- Add B's supplied databases to fresh or existing local volumes without resetting A's data.
\getenv auth_password AUTH_DB_PASSWORD
\getenv customer_password CUSTOMER_DB_PASSWORD
SELECT format('CREATE ROLE auth_app LOGIN PASSWORD %L', :'auth_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'auth_app') \gexec
SELECT format('CREATE ROLE customer_app LOGIN PASSWORD %L', :'customer_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'customer_app') \gexec
SELECT 'CREATE DATABASE auth_db OWNER auth_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'auth_db') \gexec
SELECT 'CREATE DATABASE customer_db OWNER customer_app'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'customer_db') \gexec
REVOKE CONNECT ON DATABASE auth_db FROM PUBLIC;
REVOKE CONNECT ON DATABASE customer_db FROM PUBLIC;
GRANT CONNECT ON DATABASE auth_db TO auth_app;
GRANT CONNECT ON DATABASE customer_db TO customer_app;
