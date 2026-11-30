# Frict

Frict is a Duo-compatible push second factor for self-hosted
[Authentik](https://goauthentik.io), plus an Android app. When someone signs
in, their phone shows the request (username, IP address, site) and they
approve or deny it with their fingerprint or screen lock. Firebase Cloud
Messaging wakes the phone, carrying only random IDs.

frict-server speaks Duo's Auth API, so Authentik's built-in Duo stages point
at it instead of at Duo; Authentik itself is unchanged. Phones enroll by
scanning the QR code Authentik's Duo setup stage shows, and Linux password
logins (console, SSH and sudo) through Authentik's LDAP outpost and SSSD wait
for the same push. The name comes from the Greek φρυκτός (*phryktós*), a
signal fire or beacon.

Frict is approve-only: Authentik's Duo stage can't show a number to match, so
Frict caps and pauses pushes instead of preventing push fatigue. Android
only. The Play build of the app gets pushes only from servers run by its
publisher; on any other server, users open the app to approve. Free software
under the GNU GPL v3, with no support.
[Design and limits](https://github.com/frict-auth/frict-server/blob/main/docs/design.md).

This repository is the Android app. The server, and how to run it, is
[frict-server](https://github.com/frict-auth/frict-server).
Privacy policy: <https://privacy.frict.app/>.

## Build and test

Needs JDK 21 and an Android SDK in `ANDROID_HOME`.

```
./gradlew assembleDebug testDebugUnitTest lintDebug
```

- `scripts/emulator.sh`: headless emulator (KVM) for the instrumented tests and the e2e.
- `scripts/e2e.sh screen-lock|fingerprint`: the app against a real frict-server (needs docker); its header lists what it checks.

## Releases

A squash-merged PR titled `feat:` or `fix:` (Conventional Commits) releases:
semantic-release tags the version, and `.github/workflows/release.yml` builds
the AAB signed with the upload key and publishes it to Play's internal track.
Other titles release nothing. Setup, signing and the first upload:
[docs/release.md](docs/release.md).

## Docs

- [docs/app.md](docs/app.md): behaviour the code must follow.
- [docs/development.md](docs/development.md): dependencies, static analysis, keystores, generated files.

## Contributing

Issues are welcome. There is no promise of review or support, for issues
or pull requests.

## License

Frict is free, open-source software, licensed under the
[GNU GPL v3.0](LICENSE). It is provided as is, without warranty of any kind,
and without any promise of support. Suggestions and bug reports are welcome
as GitHub issues: <https://github.com/frict-auth/frict-android/issues>.
