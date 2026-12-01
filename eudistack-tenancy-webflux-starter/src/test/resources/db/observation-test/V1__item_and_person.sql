CREATE TABLE item (
    id   BIGSERIAL PRIMARY KEY,
    name TEXT NOT NULL
);
INSERT INTO item (name) VALUES ('n');

CREATE TABLE person (
    id    BIGSERIAL PRIMARY KEY,
    email TEXT NOT NULL UNIQUE
);
INSERT INTO person (email) VALUES ('x@y.es');
