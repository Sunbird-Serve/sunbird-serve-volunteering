-- IdentityMapping (issue #110, ADR #113).
-- Links an authenticated identity (issuer + subject) to exactly one canonical User ID.
-- The canonical User stays in the user registry; this table stores only the link and its history.
-- No roles, organisation references, volunteer data or contact details are stored here.

-- One row per authenticated identity. ACTIVE rows resolve; REVOKED rows are kept for history.
CREATE TABLE identity.identity_mapping (
    id          uuid         NOT NULL,
    issuer      varchar(512) NOT NULL,
    subject     varchar(255) NOT NULL,
    user_id     varchar(255) NOT NULL,
    status      varchar(16)  NOT NULL,
    created_at  timestamptz  NOT NULL DEFAULT now(),
    updated_at  timestamptz  NOT NULL DEFAULT now(),
    revoked_at  timestamptz,
    CONSTRAINT pk_identity_mapping PRIMARY KEY (id),
    -- One issuer + subject maps to at most one User, ever. Reassignment is an explicit, audited change of this row.
    CONSTRAINT uq_identity_mapping_identity UNIQUE (issuer, subject),
    CONSTRAINT ck_identity_mapping_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT ck_identity_mapping_revoked_at CHECK (
        (status = 'ACTIVE' AND revoked_at IS NULL) OR (status = 'REVOKED' AND revoked_at IS NOT NULL)),
    CONSTRAINT ck_identity_mapping_not_blank CHECK (
        btrim(issuer) <> '' AND btrim(subject) <> '' AND btrim(user_id) <> '')
);

-- Phase 1: a User has at most one active authenticated identity.
CREATE UNIQUE INDEX uq_identity_mapping_active_user ON identity.identity_mapping (user_id) WHERE status = 'ACTIVE';
CREATE INDEX ix_identity_mapping_user ON identity.identity_mapping (user_id);

-- Append-only history. Written by a trigger, so no code path can change a mapping without leaving a record.
CREATE TABLE identity.identity_mapping_event (
    id               bigint        GENERATED ALWAYS AS IDENTITY,
    mapping_id       uuid          NOT NULL,
    event_type       varchar(16)   NOT NULL,
    issuer           varchar(512)  NOT NULL,
    subject          varchar(255)  NOT NULL,
    previous_user_id varchar(255),
    user_id          varchar(255)  NOT NULL,
    actor            varchar(255)  NOT NULL,
    reason           varchar(1000) NOT NULL,
    occurred_at      timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT pk_identity_mapping_event PRIMARY KEY (id),
    CONSTRAINT fk_identity_mapping_event_mapping FOREIGN KEY (mapping_id) REFERENCES identity.identity_mapping (id),
    CONSTRAINT ck_identity_mapping_event_type CHECK (event_type IN ('ESTABLISHED', 'REVOKED', 'REACTIVATED', 'REASSIGNED'))
);
CREATE INDEX ix_identity_mapping_event_identity ON identity.identity_mapping_event (issuer, subject, id);
CREATE INDEX ix_identity_mapping_event_user ON identity.identity_mapping_event (user_id, id);

-- Rules a mapping row must follow, whatever code writes it.
CREATE FUNCTION identity.identity_mapping_guard() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'identity mappings are never deleted; revoke them instead' USING ERRCODE = '23000';
    END IF;

    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'ACTIVE' THEN
            RAISE EXCEPTION 'a new identity mapping must be ACTIVE' USING ERRCODE = '23000';
        END IF;
        NEW.created_at := now();
        NEW.updated_at := now();
        RETURN NEW;
    END IF;

    -- UPDATE
    IF NEW.id <> OLD.id OR NEW.issuer <> OLD.issuer OR NEW.subject <> OLD.subject OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'id, issuer, subject and created_at of an identity mapping are immutable' USING ERRCODE = '23000';
    END IF;

    IF OLD.status = 'ACTIVE' AND NEW.status = 'ACTIVE' THEN
        IF NEW.user_id <> OLD.user_id THEN
            RAISE EXCEPTION 'an active identity mapping cannot be reassigned; revoke it first' USING ERRCODE = '23000';
        END IF;
    ELSIF OLD.status = 'ACTIVE' AND NEW.status = 'REVOKED' THEN
        IF NEW.user_id <> OLD.user_id THEN
            RAISE EXCEPTION 'revoking an identity mapping must not change its user' USING ERRCODE = '23000';
        END IF;
        NEW.revoked_at := COALESCE(NEW.revoked_at, now());
    ELSIF OLD.status = 'REVOKED' AND NEW.status = 'ACTIVE' THEN
        NEW.revoked_at := NULL;
    ELSE
        -- REVOKED -> REVOKED
        IF NEW.user_id <> OLD.user_id OR NEW.revoked_at IS DISTINCT FROM OLD.revoked_at THEN
            RAISE EXCEPTION 'a revoked identity mapping cannot be changed' USING ERRCODE = '23000';
        END IF;
    END IF;

    NEW.updated_at := now();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER identity_mapping_guard
    BEFORE INSERT OR UPDATE OR DELETE ON identity.identity_mapping
    FOR EACH ROW EXECUTE FUNCTION identity.identity_mapping_guard();

-- Every change is recorded with the actor and reason the writing transaction declared
-- (set_config('identity.actor', ...) and set_config('identity.reason', ...), transaction-local).
CREATE FUNCTION identity.identity_mapping_audit() RETURNS trigger AS $$
DECLARE
    v_actor  text := NULLIF(btrim(current_setting('identity.actor', true)), '');
    v_reason text := NULLIF(btrim(current_setting('identity.reason', true)), '');
    v_type   text;
    v_prev   text;
BEGIN
    IF v_actor IS NULL OR v_reason IS NULL THEN
        RAISE EXCEPTION 'identity mapping changes must declare an actor and a reason' USING ERRCODE = '23000';
    END IF;

    IF TG_OP = 'INSERT' THEN
        v_type := 'ESTABLISHED';
        v_prev := NULL;
    ELSIF OLD.status = 'ACTIVE' AND NEW.status = 'REVOKED' THEN
        v_type := 'REVOKED';
        v_prev := OLD.user_id;
    ELSIF OLD.status = 'REVOKED' AND NEW.status = 'ACTIVE' THEN
        v_type := CASE WHEN OLD.user_id = NEW.user_id THEN 'REACTIVATED' ELSE 'REASSIGNED' END;
        v_prev := OLD.user_id;
    ELSE
        RETURN NEW;
    END IF;

    INSERT INTO identity.identity_mapping_event (mapping_id, event_type, issuer, subject, previous_user_id, user_id, actor, reason)
    VALUES (NEW.id, v_type, NEW.issuer, NEW.subject, v_prev, NEW.user_id, v_actor, left(v_reason, 1000));
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER identity_mapping_audit
    AFTER INSERT OR UPDATE ON identity.identity_mapping
    FOR EACH ROW EXECUTE FUNCTION identity.identity_mapping_audit();

-- History is append-only.
CREATE FUNCTION identity.identity_mapping_history_guard() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'identity mapping history is append-only' USING ERRCODE = '23000';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER identity_mapping_event_immutable
    BEFORE UPDATE OR DELETE ON identity.identity_mapping_event
    FOR EACH ROW EXECUTE FUNCTION identity.identity_mapping_history_guard();

CREATE TRIGGER identity_mapping_event_no_truncate
    BEFORE TRUNCATE ON identity.identity_mapping_event
    FOR EACH STATEMENT EXECUTE FUNCTION identity.identity_mapping_history_guard();

CREATE TRIGGER identity_mapping_no_truncate
    BEFORE TRUNCATE ON identity.identity_mapping
    FOR EACH STATEMENT EXECUTE FUNCTION identity.identity_mapping_history_guard();
