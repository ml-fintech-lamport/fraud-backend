ALTER TABLE customers
    ADD CONSTRAINT customers_country_check CHECK (country ~ '^[A-Z]{2}$');