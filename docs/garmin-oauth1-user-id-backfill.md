# Garmin OAuth 1 Backfill (Historical)

The one-time Garmin OAuth 1 user-ID backfill is complete. Its script has been
removed. New and reconnected accounts obtain `garmin_userid` through OAuth 2.

Some disabled legacy records could not be backfilled because Garmin returned
HTTP 401. Do not retry their OAuth 1 credentials. If an owner wants Garmin sync,
have them reconnect through the OAuth 2 flow.

See the [OAuth 2 migration runbook](garmin-oauth2-migration.md) for current
notification compatibility and retained legacy fields.
