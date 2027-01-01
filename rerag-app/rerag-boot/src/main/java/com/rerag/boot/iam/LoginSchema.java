package com.rerag.boot.iam;

import org.springframework.jdbc.core.JdbcTemplate;

/** Runs under the same PostgreSQL advisory lock as the single-tenant IAM directory. */
final class LoginSchema {
    private LoginSchema() {}

    static void install(JdbcTemplate db) {
        db.execute("""
            create table if not exists iam_password (
              actor text primary key, encoded text not null, recovery bytea, changed timestamptz not null default now());
            create table if not exists iam_invite (
              actor text primary key, digest bytea not null, expires timestamptz not null);
            create table if not exists iam_browser (
              id uuid primary key, actor text not null, digest bytea unique not null, mode text not null,
              created timestamptz not null default now(), seen timestamptz not null default now(),
              expires timestamptz not null, device text not null);
            create index if not exists iam_browser_actor on iam_browser(actor);
            create index if not exists iam_browser_seen on iam_browser(seen);
            create table if not exists iam_login_event (
              id bigserial primary key, created timestamptz not null default now(), actor text not null,
              action text not null, target text not null, remote text not null);
            create index if not exists iam_login_actor on iam_login_event(actor, created desc);
            create table if not exists iam_login_limit (
              subject text primary key, until_at timestamptz not null, attempts integer not null);
            create table if not exists iam_app_key (
              id uuid primary key, actor text not null, label text not null, digest bytea not null unique,
              expires timestamptz not null, created timestamptz not null default now());
            create index if not exists iam_app_key_actor on iam_app_key(actor);
            create table if not exists iam_oidc_request (
              digest bytea primary key, binding bytea not null, nonce text not null, verifier text not null,
              admin_ui boolean not null, expires timestamptz not null);
            """);
    }

    static void disable(JdbcTemplate db, String actor) {
        db.update("delete from iam_browser where actor=?", actor);
        db.update("delete from iam_invite where actor=?", actor);
        db.update("delete from iam_app_key where actor=?", actor);
        db.update("update iam_password set recovery=null where actor=?", actor);
    }
}
