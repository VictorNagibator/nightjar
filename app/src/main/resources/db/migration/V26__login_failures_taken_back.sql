-- A successful login takes its attempt back, which may leave none.
ALTER TABLE login_failures
    DROP CONSTRAINT ck_login_failures_count,
    ADD CONSTRAINT ck_login_failures_count CHECK (failures >= 0);
