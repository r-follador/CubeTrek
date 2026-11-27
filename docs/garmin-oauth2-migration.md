# Garmin OAuth 2 Migration Runbook

Last updated: 2026-11-27 for OAuth 2-only signup after the successful pilot, incorporating Garmin support's
reply shared on 2026-11-25. References:
`OAuth2 Migration Guide_2.pdf`, `OAuth2PKCE_4.pdf`, `OAuth2PKCE 2.0.pdf`,
`Garmin Developer Program_Start_Guide_1.2.1.pdf`, and
`Garmin Developer Program_Start_Guide_2.0_0.pdf` in the repository root.

## Current Behavior

- **All new links and relinks use OAuth 2 after deploying this version. Existing unmigrated accounts continue using OAuth 1.** Deployment does not exchange existing tokens. Accounts with saved OAuth 2 credentials use Bearer downloads immediately, even when a notification still contains `userAccessToken`.
- New connections fetch `/partner-gateway/rest/user/id` using OAuth 2 and save `garmin_userid` before completing the link. Existing OAuth 1 records missing that ID still need the [backfill](garmin-oauth1-user-id-backfill.md).
- OAuth 2 signup uses authorization-code PKCE (S256), a random single-use state, and a ten-minute authorization session bound to the CubeTrek user. The temporary rollout switches and OAuth 1 signup implementation have been removed.
- Signup checks stable Garmin ID ownership. Relinking replaces stale credentials and migration state, clears old OAuth 1 credentials, and does not retain an unrelated old Garmin ID.
- OAuth 2 signup obtains the user ID and granted permissions. Activity ingestion is enabled only when `ACTIVITY_EXPORT` is granted.
- OAuth 2 access/refresh tokens are encrypted using the existing `thirdparty.clientkey.key` converter. Do not change that encryption key during migration.
- Refreshes re-read credentials under a database row lock and save the rotated token pair. Access tokens refresh with a ten-minute margin. Daily maintenance at 03:00 UTC refreshes connections whose refresh token expires within seven days, including permission-disabled users. Unknown refresh expiry is also checked daily. The cron is configurable with `garmin.oauth2.keep-alive-cron`.
- Expired refresh tokens or `invalid_grant` set a reconnect-required flag. Other errors retain credentials for retry. Reconnection must be initiated by the user; the profile's existing link action starts it. The current profile badge does not expose the new reconnect flag, so monitor it using the audit below.

## What the New PING Means

The migration guide explicitly requires using `userId` instead of `userAccessToken`
and using the supplied callback URL unchanged, including its additional token query
parameter. It describes a **30-day overlap after each user's exchange**, not after
Garmin enables the application. However, the pilot's OAuth 1 token still worked on
2026-11-17 following the 2026-10-11 exchange. Garmin support subsequently confirmed
that OAuth 1 token removal can be delayed and that the new notification format follows
actual removal. **Do not wait for token removal or a notification-format change to
start using OAuth 2.** Support explicitly instructed migrated accounts to switch now.

Account lookup and download authentication are separate. If `userAccessToken` is
present, it still identifies the existing connection, even when `userId` is also
present. A tokenless notification identifies the connection by `userId`. The resolved
connection's OAuth 2 credentials select Bearer authentication in either case. An
expired access token is refreshed through the existing row-locked token service.
Unmigrated legacy connections retain OAuth 1 downloads. OAuth 2 failures, incomplete
credentials on an account marked migrated, and reconnect-required accounts do not
silently fall back to OAuth 1. A backfilled Garmin ID alone does not switch a legacy
connection to OAuth 2. Numeric activity IDs are accepted; missing IDs receive a local
logging/filename identifier. The callback URL is not reconstructed.

Activity download outcomes and retry logs now include `auth=OAuth1` or `auth=OAuth2`.
The label follows the selected download authentication. Successful imports also log
the lookup key as `identity=userAccessToken` or `identity=userId`, without its value:

```text
Garmin Connect activity download successful: user=2, track=123456, auth=OAuth2, identity=userAccessToken
```

A successful `auth=OAuth2` import verifies Bearer file downloads, even with a legacy
notification. `identity=userId` additionally confirms the tokenless lookup path. An
error or ignored notification only identifies the selected path; it is not a successful
import. Credentials, authorization headers, and callback URLs are not added to logs.
Deploy the credential-based authentication change before expecting a migrated account
to use OAuth 2 with legacy notifications; the earlier implementation waited for the
notification format to change, which Garmin support clarified is not necessary.

The start guide specifies `deregistrations` and `userPermissionsChange` JSON examples.
Permission opt-out stops ingestion but retains valid credentials. Actual deregistration
clears both token sets. Incoming batches are validated before events are published.

These PDFs do not supply a complete Activity API `activityFiles` OAuth 2 payload.
Garmin support clarified that the activity-file notification only removes the OAuth 1
token field and referred to the latest Activity API specification. Its section 8.1
header example, provided in the reply, names `garmin-client-id`; this identifies the
application, not the user. It does not replace the JSON `userId`, nor require changing
the outgoing Bearer header. The supplied client-ID and forwarded headers are metadata,
not proof of sender identity. Obtain the full current Activity API specification for
the remaining contract details rather than guessing header names.

The older permissions example `{[...]}` is invalid JSON. The 2026-10-11 live pilot
and PKCE 2.0 specification confirm the `{"permissions":["ACTIVITY_EXPORT"]}` wrapper.
The implementation also accepts the bare-array form, but rejects missing or malformed
permission arrays. Backend-only code exchange/refresh, rotating refresh tokens, and
the ten-minute refresh margin still match the new PKCE specification.

Callback downloads only allow HTTPS on port 443 at `healthapi.garmin.com` and
`apis.garmin.com`, without redirects or embedded credentials. If Garmin uses another
host, verify it first and add its exact name to `garmin.callback.allowed-hosts`
(a comma-separated replacement list, not a wildcard). Do not log full callback URLs.

Transient download failures get up to three attempts. No-GPS/rejected files remain
normal ignored uploads. The webhook still acknowledges before asynchronous processing:
**there is no durable queue**, so a process crash or outage beyond those retries can
lose an acknowledged activity. Monitor failures and arrange timely recovery with
Garmin; Start Guide 1.2.1 specified only 24 hours of activity-file availability. Version
2.0 omits that statement without providing a replacement guarantee.

## Preparation for Remaining OAuth 1 Accounts

1. Back up `user_thirdparty_connect` and verify its existing encryption key is available.
2. Apply/review the additive schema in [garmin-oauth2-schema.sql](../scripts/garmin-oauth2-schema.sql), or let the normal application's existing Hibernate update policy add the columns during deployment. The migration CLI deliberately cannot create them.
3. Deploy the OAuth 2-only signup version with the configured client credentials. Check new OAuth 2 links and continued activity sync for existing OAuth 1 connections, including no-GPS files. Users do not need to reconnect just because this version was deployed.
4. Run the user-ID backfill and audit **all** remaining OAuth 1 credentials, including users whose activity-export permission is disabled. Investigate failed/revoked credentials instead of silently counting them as ready.
5. Verify a real pilot activity download using OAuth 2 and token refresh before expanding the rollout. Legacy notifications can exercise Bearer downloads immediately; do not wait for the nominal 30-day overlap. Test tokenless notification parsing as well, then monitor real `identity=userId` notifications when Garmin removes OAuth 1. Verify callback hosts against the Activity API specification or actual notifications.
6. Confirm the existing client's delivery entitlement with Garmin: Start Guide 2.0 lists Starter as up to 1,000 connected users, PUSH-only, one client ID, and no historical access; PING/PULL and historical access are Enterprise capabilities. The support reply did not answer the question about existing callback-based Activity Files access. Do not infer grandfathering or change endpoint delivery modes without clarification.

Hibernate's existing physical naming produces `garmin_oauth2access_token` and
`garmin_oauth2exchange_started_at` (no underscore immediately after `2`). The SQL
and audit below intentionally use those names; do not rename existing token columns.

## Enable OAuth 2 With Garmin

Contact `connect-support@developer.garmin.com` with the consumer key after preparation.
Their enabling the app does not invalidate existing OAuth 1 users. Obtain the new
OAuth 2 secret from the developer portal and configure:

```properties
garmin.oauth2.client-id=YOUR_GARMIN_CLIENT_ID
garmin.oauth2.client-secret=YOUR_NEW_OAUTH2_SECRET
```

Retain `garmin.consumer.key` and `garmin.consumer.secret` for signed token exchange
and the overlap period. Keep all secrets in private configuration. Ensure
`cubetrek.address` produces the registered redirect URI:
`https://YOUR_HOST/profile/connectGarmin-step2`.

OAuth 2 signup is now unconditional; there is no rollout switch or OAuth 1 fallback
for new links. Remove any obsolete `garmin.oauth2.signup-enabled` and
`garmin.oauth2.signup-pilot-user-ids` overrides from deployment configuration; they
no longer affect behavior. Missing OAuth 2 client credentials prevent new connections
instead of creating more OAuth 1 accounts. An OAuth 1 authorization already in progress
at deployment must be restarted using the profile's connect action; established
connections remain intact.

### Signup Pilot Verified

Fresh signup user `4007` completed the OAuth 2 flow and imported track `670426` on
2026-11-27 with `auth=OAuth2, identity=userId`. This confirms the new-account path,
tokenless notification lookup, and Bearer activity download in production. The
temporary per-user allowlist and OAuth 1 signup/session code were removed after
this successful check.

The migration-completed timestamp normally remains NULL for a fresh OAuth 2 signup;
it is not a migrated OAuth 1 connection. Do not run the OAuth 1 token exchange for
these accounts. Continue checking consent accepted/denied, permissions, relinking,
token refresh, permission changes, and deregistration in an isolated test environment.

### Transitional Code Still Required

Keep OAuth 1 account lookup and downloads, signed token exchange, legacy credential
columns, and the backfill/migration tools until the remaining old connections have
been migrated or explicitly resolved. The single-account refresh check remains useful
for validating migration batches. Do not delete OAuth 1 tokens on a fixed 30-day timer:
Garmin's notification cutover can lag, and legacy notifications still use those tokens
for account lookup. Remove this compatibility code only after confirming it is no
longer used. This signup rollout performs no bulk token exchange or schema change.

## Exchange Existing Users

Use **`garminMigrate`, not `bootRun`**. The isolated CLI imports only the required
services and repository, starts no web server or scheduled jobs, forces
`ddl-auto=validate`, and disables SQL/Flyway/Liquibase initialization. The old
`garmin.oauth2.migration.enabled` switch is no longer used.

Dry run (the default) lists candidate connection IDs without calling Garmin or
writing records. It still connects to the database and validates the schema:

```bash
./gradlew garminMigrate --args='--spring.profiles.active=production,secrets --spring.datasource.url=jdbc:postgresql://localhost:5433/cubetrek --garmin.oauth2.migration.dry-run=true'
```

Choose one connection ID from that output for an explicit pilot. The ID refers to
`user_thirdparty_connect.id`, not `users.id` or the Garmin user ID:

```bash
./gradlew garminMigrate --args='--spring.profiles.active=production,secrets --spring.datasource.url=jdbc:postgresql://localhost:5433/cubetrek --garmin.oauth2.migration.dry-run=false --garmin.oauth2.migration.connection-id=123'
```

After verification, omit `connection-id` and use
`--garmin.oauth2.migration.limit=10` for batches, or omit both for all candidates.
The command exits nonzero if any processed connection fails. Limits select by
connection ID; unresolved failures can occupy a limited batch on subsequent runs.

Candidates have OAuth 1 credentials and no migration-completed timestamp. **Having
a backfilled `garmin_userid` is required for a first exchange, not a reason to skip
it.** Permission-disabled connections are included. Successfully migrated rows
retain OAuth 1 credentials during the overlap window.

### Single-Account Refresh Check

After the pilot's token migration completes, the same isolated CLI can explicitly
refresh that one connection. It requires a positive `connection-id` and a completed
migration, never exchanges OAuth 1 tokens, and defaults to dry run. First check
readiness without changing credentials:

```bash
./gradlew garminMigrate --args='--spring.profiles.active=production,secrets --spring.datasource.url=jdbc:postgresql://localhost:5433/cubetrek --garmin.oauth2.migration.verify-refresh=true --garmin.oauth2.migration.connection-id=123 --garmin.oauth2.migration.dry-run=true'
```

With explicit approval for that account, change `dry-run` to `false`. This performs
one real refresh even if the access token is still valid, using the same database
row lock and encrypted persistence as activity downloads. It then re-reads the saved
credentials, checks refresh-token rotation, and queries Garmin's user ID and
permissions with the new access token. It does not alter ingestion permissions or
signup behavior. The standalone check can run locally against the configured
database; it does not require a web application redeployment.

Do not automatically repeat a failed refresh check. Tokens are committed before
identity/permission verification; failures in those later checks leave the new pair
saved. A failure during the refresh itself can have an uncertain outcome, just like
an exchange. Inspect the reported stage and saved state before deciding how to recover.
This check does not validate an activity notification or download. Use the activity
import's `auth` field to verify Bearer downloads; a successful OAuth 1 import alone is
only a legacy sync smoke test, regardless of how long ago the tokens were exchanged.

### Recovery States

Before sending the exchange, the CLI commits `garmin_oauth2exchange_started_at`.
It then saves the issued OAuth 2 token pair in a separate committed transaction
**before** querying user ID or permissions. Completion is recorded only after those
checks succeed.

- Completed timestamp present: skipped on later runs.
- OAuth 2 refresh token present, completion absent: rerun to resume verification using saved tokens; no second exchange.
- Started timestamp present, refresh token absent: outcome is uncertain (for example a timeout or database failure after Garmin issued tokens). Automatic re-exchange is refused. Review with Garmin or have the user reconnect via OAuth 2. Do not simply clear the marker or restore an old database backup and replay exchanges.
- Reconnect required: the saved refresh token has expired or been rejected. User reauthorization is necessary.
- ID mismatch/duplicate: stop and investigate account ownership. The backfilled ID is not overwritten and the row is not marked complete.

There is no atomic transaction spanning Garmin and PostgreSQL. Row locks prevent
ordinary concurrent local refreshes, but cannot recover a rotated token if the process
or database fails between Garmin issuing it and local persistence. These cases may
require reauthorization. Do not run concurrent migration pilots for the same connection.

Audit without displaying token values. The existing encryption converter stores
missing credentials as empty strings as well as NULL, so exclude both:

```sql
SELECT id, user_id, garmin_enabled,
       NULLIF(garmin_userid, '') IS NOT NULL AS has_user_id,
       garmin_oauth2exchange_started_at,
       garmin_oauth2migration_completed_at,
       NULLIF(garmin_oauth2refresh_token, '') IS NOT NULL AS has_oauth2_refresh_token,
       garmin_oauth2refresh_token_expires_at,
       garmin_oauth2reconnect_required
FROM user_thirdparty_connect
WHERE NULLIF(garmin_useraccesstoken, '') IS NOT NULL
   OR NULLIF(garmin_oauth2refresh_token, '') IS NOT NULL
ORDER BY id;
```

Do not roll back migrated credentials to pre-exchange tokens: Garmin may have rotated
or expired them. Keep dual-protocol handling during the transition. The migration guide
states OAuth 1 retires on **2026-12-31**; plan to finish and validate before that date.

## Verification and Remaining Work

Offline checks, without loading the production Spring context:

```bash
./gradlew test --tests 'com.cubetrek.upload.garminconnect.*'
python3 -m unittest discover -s scripts -p 'test_*.py'
```

The tests cover OAuth 2-only signup, PKCE/state, ID persistence, migration recovery, token rotation,
notification parsing, callback validation, retries, and backfill update guards. They
mock Garmin and database access, so they do not prove PostgreSQL lock behavior or the
full live Garmin contract. The 2026-10-11 pilot verified token exchange, encrypted
token persistence, Bearer user-ID lookup, and the permission response shape. A live
single-account refresh check also verified the new client credentials, rotated-token
persistence, and identity/permissions using the refreshed access token. The user
confirmed OAuth 1 activity imports after deployment, including on 2026-11-14. A
read-only OAuth 1 user-ID request still succeeded on 2026-11-17. The support clarification
shared on 2026-11-25 prompted the credential-based download selection change described
above. The user supplied successful OAuth 2 import logs for tracks `670121` and
`670122` on 2026-11-26, both using `identity=userAccessToken`. This verifies live Bearer
file downloads with legacy notifications. Fresh signup user `4007` then imported
track `670426` on 2026-11-27 with `auth=OAuth2, identity=userId`, verifying tokenless
notifications live. Local tests also prevent downgrade on OAuth 2 failure. Next,
deploy the OAuth 2-only signup version, take a fresh backup and read-only connection
audit, then explicitly approve and migrate a small batch of existing OAuth 1 accounts.
Validate concurrency behavior in an isolated staging environment. The ordinary
full test suite contains an application-context test: do not run it against production
configuration with Hibernate schema updates enabled.

Still separate rollout work: remaining live Garmin validation and production exchanges,
operator monitoring, and durable download recovery. If a user-facing account deletion
or Garmin disconnect mechanism is added, call Garmin's `DELETE /user/registration`
before claiming consent is removed; receiving a deregistration webhook is not a
substitute for that outbound call.
