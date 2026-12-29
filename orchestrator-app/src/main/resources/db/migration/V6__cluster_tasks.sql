CREATE TABLE cluster_tasks (
    name         text        PRIMARY KEY,
    owner        text        NOT NULL,
    locked_until timestamptz NOT NULL
);
