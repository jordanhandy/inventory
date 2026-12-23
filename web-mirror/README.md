# Inventory web mirror

A read-only copy of your inventory on a server you run. Use it to look things up when the phone is not available, and to recover a new phone. The Android app stays the only place where you can change anything.

**The mirror stores everything unencrypted**, including notes, serial numbers and photos. Whoever runs the server can read it.

## Start it

You need Docker with Compose. In this folder:

```bash
echo "SYNC_TOKEN=$(openssl rand -hex 32)" > .env
echo "VIEW_PASSWORD=$(openssl rand -hex 8)" >> .env
chmod 600 .env
docker compose up -d --build
cat .env
```

- `SYNC_TOKEN` goes into the Android app. It can overwrite and export everything, so do not share it.
- `VIEW_PASSWORD` opens the web page. If the page is on the internet, keep the random one: wrong guesses are slowed down, but not blocked, because a block would let strangers lock you out. In `.env`, put a password of your own in single quotes: `VIEW_PASSWORD='...'`. Without them, Compose replaces `$` and what follows it.

By default, the server listens only on this computer (`127.0.0.1`). Choose one way for the phone to reach it.

### HTTPS with Caddy

With a domain that points to the server, put this in Caddy's `Caddyfile`:

```
inventory.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

Address for the app: `https://inventory.example.com`

### HTTPS with Tailscale

With Tailscale on the server and the phone, and HTTPS certificates turned on for your tailnet:

```bash
tailscale serve --bg 8080
```

`tailscale serve status` shows the address for the app.

### Plain HTTP on the home network

Add `BIND_ADDRESS=0.0.0.0` to `.env` and run `docker compose up -d` again. The address is `http://<server address>:8080`. The app accepts plain HTTP only for private addresses.

**Others on the same network can read the sync token, the view password and the inventory.** Do not open this port to the internet.

## Connect the phone

In the app, open **Tools, Web Sync**. Enter the address and the sync token, then press **Test Connection and Save**.

## Recover a phone

Install the app on the new phone, connect it as above, and choose **Restore from Mirror**. If the mirror holds another inventory, the app asks before it changes anything on either side.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `SYNC_TOKEN` | required | At least 32 characters |
| `VIEW_PASSWORD` | required | At least 12 characters, different from the token |
| `BIND_ADDRESS` | `127.0.0.1` | Address that Compose listens on |
| `MAX_DELTA_MB` | `64` | Largest update without files |
| `MAX_FILE_MB` | `2048` | Largest photo, video or document |
| `DATA_DIR`, `PORT` | `./data`, `8080` | Only for running without Docker |

If a reverse proxy limits upload sizes, raise its limit to match.

## Without Docker

Node 24 or newer is enough. There are no packages to install.

```bash
SYNC_TOKEN=... VIEW_PASSWORD=... npm start
npm test
```
