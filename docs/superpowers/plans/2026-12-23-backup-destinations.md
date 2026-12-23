# Backup Destinations Plan (#41)

**Spec:** `docs/superpowers/specs/2026-12-23-remote-backups-design.md`

Each part is its own pull request. Tests come first in every part.

## Part 1: Several destinations, folders only

- `BackupSettings.destinations` replaces `folderUri` and `unmeteredOnly`. An old folder becomes the destination `first`, which keeps the old job name and the old result, so a scheduled backup continues after the update without opening the app.
- `BackupRunner.run(targetId, automatic)`: automatic runs wait for each other, manual ones report that a backup is running. Results are stored per destination.
- One WorkManager job per destination, with its own Wi-Fi rule and retries. Failure notifications name the destination.
- Backups screen: list with Back up now, Edit and Remove; Back up all now; the same folder is refused. Removing a destination cancels its job and gives up folder access.
- LAN page: number of destinations and how many failed.

## Part 2: WebDAV and rclone

- Destination type and server details, password in `SecretStore` under the destination ID and deleted with it.
- `BackupDestination.close()`, called after each run.
- `WebDavDestination` on OkHttp: uploads from a temporary file, no redirects, HTTP only on private networks.
- Server form with Test and save; restore by choosing a destination and one of its backups.
- Shared destination tests against a server inside the unit tests. One real `rclone serve webdav` run by hand.

## Part 3: FTPS and FTP

- `FtpDestination` on commons-net, explicit TLS with host name checks by default; plain FTP only on private networks.

## Part 4: SMB

- Trial of smbj on Android first. If Bouncy Castle conflicts, stop and leave the issue open for SMB.
