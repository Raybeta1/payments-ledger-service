-- Accounts hold a cached balance (for row locking and fast reads); the ledger
-- entries are the source of truth and must always sum to the same value.
create table accounts (
    id          uuid primary key,
    owner       varchar(100) not null,
    currency    varchar(3)   not null,
    type        varchar(16)  not null check (type in ('USER', 'SYSTEM')),
    balance     bigint       not null default 0,
    created_at  timestamptz  not null default now(),
    -- Only system (funding) accounts may go negative: they represent money
    -- outside the ledger, so the sum of all balances is always zero.
    constraint user_balance_non_negative check (type = 'SYSTEM' or balance >= 0)
);
create unique index ux_system_account on accounts (owner, currency) where type = 'SYSTEM';
create index ix_accounts_owner on accounts (owner);

create table transfers (
    id               uuid primary key,
    kind             varchar(16) not null check (kind in ('TRANSFER', 'DEPOSIT')),
    from_account_id  uuid        not null references accounts (id),
    to_account_id    uuid        not null references accounts (id),
    amount           bigint      not null check (amount > 0),
    currency         varchar(3)  not null,
    status           varchar(32) not null,
    created_at       timestamptz not null,
    settled_at       timestamptz,
    constraint different_accounts check (from_account_id <> to_account_id)
);

-- Double-entry postings: every transfer writes one DEBIT and one CREDIT of
-- the same amount, in the same database transaction.
create table ledger_entries (
    id           bigserial   primary key,
    transfer_id  uuid        not null references transfers (id),
    account_id   uuid        not null references accounts (id),
    direction    varchar(6)  not null check (direction in ('DEBIT', 'CREDIT')),
    amount       bigint      not null check (amount > 0),
    created_at   timestamptz not null
);
create index ix_entries_account on ledger_entries (account_id, id);
create index ix_entries_transfer on ledger_entries (transfer_id);

-- Idempotency keys are scoped per caller. The unique primary key makes
-- concurrent requests with the same key serialize on the insert; the stored
-- response is replayed for retries.
create table idempotency_keys (
    principal      varchar(100) not null,
    idem_key       varchar(128) not null,
    request_hash   varchar(64)  not null,
    status_code    int,
    response_body  text,
    created_at     timestamptz  not null default now(),
    primary key (principal, idem_key)
);

-- Transactional outbox: events are written in the same transaction as the
-- ledger change and published to Kafka afterwards by the relay.
create table outbox_events (
    id              uuid primary key,
    aggregate_type  varchar(64)  not null,
    aggregate_id    uuid         not null,
    event_type      varchar(64)  not null,
    payload         text         not null,
    created_at      timestamptz  not null default now(),
    published_at    timestamptz
);
create index ix_outbox_unpublished on outbox_events (created_at) where published_at is null;

-- Consumer-side deduplication for at-least-once delivery.
create table processed_events (
    consumer      varchar(64) not null,
    event_id      uuid        not null,
    processed_at  timestamptz not null default now(),
    primary key (consumer, event_id)
);

create table settlements (
    id            uuid primary key,
    transfer_id   uuid        not null unique references transfers (id),
    external_ref  varchar(64) not null,
    settled_at    timestamptz not null
);
