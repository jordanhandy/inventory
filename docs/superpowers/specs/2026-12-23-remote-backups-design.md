# Remote Backup Destinations Design

**Issue:** #41
**Status:** Waiting for review

## Goal

Backups can go straight to a server: WebDAV, FTP, SMB, or any storage that rclone supports. The user can also restore from there.

## Decisions

1. **One destination at a time:** the folder used today, or one server. Backing up to several places at once is not part of this work.
2. **rclone runs on the user's computer or NAS, not on the phone.** `rclone serve webdav` exposes any rclone backend as WebDAV. The app offers an "rclone" choice with the command to run, and then uses its WebDAV client. That machine must be on during a backup.
3. **The existing safety steps stay.** A backup is written under a `.partial` name, read back, verified and then renamed. For a server this means that every backup is also downloaded once. So choosing a server turns on "Only on unmetered Wi-Fi"; the user can turn it off.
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
- `BackupSettings` gains `remote`: type, address, port, path, share and user name. Setting it clears `folderUri`, and the other way round. Settings saved by older versions keep working.
- The schedule requires a network when a server is set.

## Screens

- Backups shows **Back up to**: Folder on this phone, WebDAV, rclone, FTP or SMB.
- The server form has **Test and save**. The test signs in, writes a small file, reads it, renames it, deletes it, and saves only if all of that works.
- **Restore from backup** offers a list of the backups on the server, newest first, next to picking a file.
- The LAN page shows only that a destination is set, as it does today.

## Errors

Separate messages for: server not found, sign-in refused, certificate not trusted, folder missing, no write permission, server full, and connection lost. None contain the password or the full address. A lost connection is retried by the schedule, as today.

## Tests

- One shared set of tests runs against every destination: list, create, write, read, rename, delete, names with spaces, missing folder, wrong password, connection cut during a write.
- WebDAV and FTP run against servers inside the unit tests. SMB runs against Samba in Docker, because no small in-process SMB server exists; this check is run by hand.
- rclone: one real `rclone serve webdav` run by hand, including a restore.
- One backup and restore per protocol on the emulator.

## Order of work

1. WebDAV and rclone, with the settings, form and server restore.
2. FTPS and FTP.
3. SMB. First a short trial of smbj on Android, because Android ships its own cut-down Bouncy Castle that may conflict. If the trial fails, SMB stops there and the issue stays open for it.

Each step is its own pull request.
