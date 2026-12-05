# Garmin OAuth 2 Migration: Operations and Compatibility

Last updated: 2026-12-05. The one-time OAuth 1 token migration is complete for
accounts with usable credentials. This runbook records current behavior and the
remaining recovery cases; the temporary migration CLI and backfill script have
been removed.

## Current Behavior

- New links and relinks use OAuth 2 authorization-code PKCE (S256), single-use
  state, and a ten-minute user-bound session. There is no OAuth 1 signup fallback.
- OAuth 2 credentials are encrypted with the existing `thirdparty.clientkey.key`.
  The account's `garmin_userid` is verified before linking.
- Bearer downloads and row-locked rotating-token refresh are used for migrated
  accounts. Daily maintenance refreshes tokens nearing their expiry.
- The PING handler accepts both `userId` and legacy `userAccessToken`. If the
  legacy field is present, it remains the account lookup key; it does not select
  download authentication. Retain the legacy token column/index lookup until
  Garmin's callback format no longer sends that field. OAuth 2 failures never
  fall back to OAuth 1 for an account marked as migrated.
- Do not remove the OAuth 1 lookup credentials or notification support based on
  a 30-day timer. Garmin support advised that removal may be delayed; tokenless
  notifications use `userId` when Garmin begins sending them.
- Activity callbacks must remain HTTPS on port 443 at the configured exact
  allowlisted Garmin hosts. Preserve the callback URL supplied by Garmin and do
  not log it. The callback handler acknowledges before asynchronous processing,
  so there is no durable recovery queue.

## Migration Outcome

The production migration on 2026-12-05 processed 645 remaining records:

- 523 migrated, with OAuth 2 identity and permissions verified.
- 114 disabled records could not be migrated because Garmin IDs or OAuth 1
  secrets were missing and OAuth 1 ID lookup returned HTTP 401.
- 8 disabled records returned HTTP 401 during OAuth 1 token exchange.

The final audit found no enabled OAuth 1-only accounts, incomplete OAuth 2 token
pairs, or reconnect-required flags. The eight exchange failures have a started
marker but no completion marker, and no OAuth 2 tokens. This marker is an
intentional guard against repeating an exchange with an uncertain remote outcome.
Do not clear it or retry OAuth 1 automatically. For any of these disabled users
who wants sync, they should reconnect using OAuth 2. Their profile currently
shows Garmin as not linked because activity permission is disabled.

Private backup and audit files are stored outside the repository under
`/home/rainer/cubetrek-backups/garmin-before-all-20261205-214915.*`. Keep those
files according to the operator's backup-retention policy; they contain
sensitive connection data.

## Verification

Successful production imports confirmed OAuth 2 for legacy notifications
(`auth=OAuth2, identity=userAccessToken`) and tokenless notifications
(`auth=OAuth2, identity=userId`). No-GPS activities are ignored as expected.
Monitor successful imports and `garmin_oauth2reconnect_required`; ask users to
reconnect through OAuth 2 if a refresh token expires or is rejected.

The schema columns and migration timestamps remain in the database. Keep them
for authentication selection and auditability; removing their entity mappings
would not remove existing database columns and should be a separate planned
schema change. Keep OAuth 1 credentials for account lookup until Garmin's
notification transition is complete. The OAuth 1 ID-backfill script and
OAuth 1-to-OAuth 2 exchange tools are no longer part of the application.
