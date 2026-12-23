# Remote Backup Destinations Design

**Issue:** #41
**Status:** Approved 2026-12-23

## Goal

Backups go to any number of destinations: folders on the phone and servers (WebDAV, FTP, SMB, or any storage that rclone supports), in any mix. The user can also restore from each of them.

## Decisions

1. **Any number of destinations, each on its own.** There is no fixed limit, and several of one type are allowed. Each destination gets its own complete, verified backup. If one fails, the others still run, and only the failed one is retried. Backups run one after another, never at the same time.
2. **rclone runs on the user's computer or NAS, not on the phone.** `rclone serve webdav` exposes any rclone backend as WebDAV. The app offers an "rclone" choice with the command to run, and then uses its WebDAV client. That machine must be on during a backup.
3. **The existing safety steps stay.** A backup is written under a `.partial` name, read back, verified and then renamed. For a server this means that every backup is also downloaded once. So "Only on unmetered Wi-Fi" is set per destination: on for a new server, off for a new folder. The user can change it.
4. **Unencrypted connections work only on a private network.** This covers HTTP and plain FTP, with the same address check as Web Sync. SMB is limited to private networks as well.
5. **Certificates must be valid.** There is no switch to ignore certificate errors.
6. **Passwords go into the Android Keystore store** that already holds the backup passphrase. They are never in the settings, backups, logs or the LAN page.

## Protocols

| Protocol | Client | Notes |
|---|---|---|
| WebDAV | OkHttp, already in the app through Coil | `PROPFIND`, `PUT`, `GET`, `MOVE`, `DELETE`; Basic sign-in; redirects are refused, so the password cannot reach another server |
| FTPS, FTP | Apache Commons Net 3.13.0 (new) | Explicit TLS is the default, with host name checks turned on, because the library leaves them off; passive mode |
| SMB 2 and 3 | smbj 0.15.0 (new) | Signing required, encryption when the server offers it; no SMB 1 |

- **WebDAV needs free space on the phone.** Some servers, for example some Nextcloud setups, mishandle uploads of unknown length. So the backup is written to a temporary file first and sent with its size. The phone needs free space for one backup.
- **smbj makes the app bigger.** It needs Bouncy Castle, whose library file is 8.6 MB.
- **Known FTPS limit:** servers that demand TLS session reuse may refuse the data connection. The app shows a clear error.

## Structure

- `BackupDestination` stays the interface. It gains `close()`, and `BackupRunner` closes it after each run.
- `WebDavDestination`, `FtpDestination` and `SmbDestination` are the new implementations.
- `BackupSettings` gains `destinations`, a list. Each entry has an ID, a name, a type, its folder or server details, and its own Wi-Fi rule. Each password is stored under the ID of its destination.
- A folder chosen in an older version becomes the first destination, with its Wi-Fi rule kept.
- Shared by all destinations: daily or weekly, only while charging, encryption with its passphrase, and how many backups to keep. That number counts for each destination separately.
- Each destination has its own scheduled job, so a missing server or Wi-Fi never holds up a folder. Jobs wait for each other. A server job requires a network.
- The last result is stored per destination.

## Screens

- Backups lists the destinations, each with its last result. **Add destination** offers Folder on this phone, WebDAV, rclone, FTP or SMB.
- Each destination has **Back up now**, **Edit** and **Remove**. **Back up all now** runs every one and reports each result.
- Remove asks first. It deletes the saved password and gives up access to the folder, but leaves the backups that are already there.
- The same folder or server path cannot be added twice.
- The server form has **Test and save**. The test signs in, writes a small file, reads it, renames it, deletes it, and saves only if all of that works.
- **Restore from backup** asks for a destination and lists its backups, newest first. Picking a file still works.
- The LAN page shows how many destinations are set and how many of their last backups failed, without names or addresses.

## Errors

Separate messages for: server not found, sign-in refused, certificate not trusted, folder missing, no write permission, server full, and connection lost. Each message and notification names the destination. None contain the password or the full address. A lost connection is retried by the schedule, as today.

## Tests

- Several destinations: one fails and the others finish, only the failed one is retried, old backups are removed per destination, a removed destination loses its password and its job, an old single folder is carried over.
- One shared set of tests runs against every destination: list, create, write, read, rename, delete, names with spaces, missing folder, wrong password, connection cut during a write.
- WebDAV and FTP run against servers inside the unit tests. SMB runs against Samba in Docker, because no small in-process SMB server exists; this check is run by hand.
- rclone: one real `rclone serve webdav` run by hand, including a restore.
- One backup and restore per protocol on the emulator.

## Order of work

1. Several destinations, with folders only.
2. WebDAV and rclone, with the server form and restore from a server.
3. FTPS and FTP.
4. SMB. First a short trial of smbj on Android, because Android ships its own cut-down Bouncy Castle that may conflict. If the trial fails, SMB stops there and the issue stays open for it.

Each step is its own pull request.
