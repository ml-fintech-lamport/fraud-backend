CREATE TABLE customers (
                           customer_id  VARCHAR(12)  PRIMARY KEY,
                           full_name    VARCHAR(200) NOT NULL,
                           country      VARCHAR(2)   NOT NULL,
                           segment      VARCHAR(10)  NOT NULL,
                           status       VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
                           created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           CONSTRAINT customers_id_format CHECK (customer_id ~ '^C-[0-9]{1,10}$'),
    CONSTRAINT customers_segment_check CHECK (segment IN ('RETAIL','PREMIUM','BUSINESS')),
    CONSTRAINT customers_status_check CHECK (status IN ('ACTIVE','SUSPENDED','CLOSED'))
);

CREATE INDEX idx_customers_created_at ON customers (created_at DESC);

CREATE TABLE risk_profiles (
                               customer_id       VARCHAR(12) PRIMARY KEY REFERENCES customers(customer_id),
                               risk_level        VARCHAR(6)  NOT NULL DEFAULT 'LOW',
                               transaction_count INTEGER     NOT NULL DEFAULT 0,
                               alert_count       INTEGER     NOT NULL DEFAULT 0,
                               updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
                               CONSTRAINT risk_level_check CHECK (risk_level IN ('LOW','MEDIUM','HIGH')),
                               CONSTRAINT counters_nonneg CHECK (transaction_count >= 0 AND alert_count >= 0)
);

CREATE INDEX idx_risk_profiles_level ON risk_profiles (risk_level);