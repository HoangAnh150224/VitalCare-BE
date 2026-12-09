--liquibase formatted sql

--changeset vitalcare:154-monitoring-cycle
--comment How often a monitored patient's readings are kept: the phone syncs the band every cycle and stores one averaged reading per cycle (abnormal ones are kept as they are), instead of one row every 10 seconds. The doctor sets it on the monitoring order; 10 minutes unless changed.
ALTER TABLE monitoring_order ADD COLUMN cycle_minutes integer NOT NULL DEFAULT 10
    CONSTRAINT ck_monitoring_order_cycle CHECK (cycle_minutes IN (1, 5, 10, 30));
--rollback ALTER TABLE monitoring_order DROP COLUMN cycle_minutes;
