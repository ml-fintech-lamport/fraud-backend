-- psql reads secrets from the container environment without interpolating SQL.
\getenv transaction_password TRANSACTION_DB_PASSWORD
\getenv risk_password RISK_DB_PASSWORD
CREATE ROLE transaction_app LOGIN PASSWORD :'transaction_password';
CREATE ROLE risk_app LOGIN PASSWORD :'risk_password';
CREATE DATABASE transaction_db OWNER transaction_app;
CREATE DATABASE risk_db OWNER risk_app;
REVOKE CONNECT ON DATABASE transaction_db FROM PUBLIC;
REVOKE CONNECT ON DATABASE risk_db FROM PUBLIC;
GRANT CONNECT ON DATABASE transaction_db TO transaction_app;
GRANT CONNECT ON DATABASE risk_db TO risk_app;
