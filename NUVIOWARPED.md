# NuvioWarped

Personal fork of [NuvioTV](https://github.com/NuvioMedia/NuvioTV) with Cloudflare WARP built in.
The WARP helper comes from [AnantPlay](https://github.com/AnantPlay/android) (MIT, `native/warp/`).

- **In the app:** Settings › Advanced › Cloudflare WARP. Off by default. Only Nuvio's own traffic
  goes through WARP (a local proxy, no VPN). Local network addresses and the "direct domains" list
  always connect directly; if WARP cannot connect, Nuvio connects directly and shows a message.
- **Not covered:** the built-in torrent engine's peer traffic, the built-in Usenet engine and
  external players.
- **Package:** `com.nuvio.tv.warp` ("Nuvio WARP"), so it installs next to official Nuvio.

## Releases

`.github/workflows/nuviowarped-release.yml` runs every 6 hours. For the newest NuvioTV release it
replays the WARP commits of `warp` on top of that release's tag, builds signed APKs and publishes a
release with the same tag. The in-app updater (full flavor) reads this repository's releases.

If the WARP commits stop applying, the run fails: rebase `warp` onto the new upstream tag by hand.

### Secrets

| Secret | Value |
| --- | --- |
| `NUVIO_RELEASE_KEYSTORE_BASE64` | The keystore file, base64 encoded |
| `NUVIO_RELEASE_KEY_ALIAS` | Key alias |
| `NUVIO_RELEASE_KEY_PASSWORD` | Key password |
| `NUVIO_RELEASE_STORE_PASSWORD` | Keystore password |
| `LOCAL_PROPERTIES_BASE64` | Optional: a `local.properties` with your own API keys, base64 encoded |

Keep a copy of the keystore and its passwords: without them, updates cannot be installed over the
existing app.
