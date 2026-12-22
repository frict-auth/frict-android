# Frict

Frict is a self-hosted push second factor: a server that implements the
enrollment-and-push subset of Duo's Auth API, plus apps for iOS and Android.
When someone signs in, their phone shows the request (username, IP address,
site) and they approve or deny it with their fingerprint, face or screen
lock. Firebase Cloud Messaging wakes the phone, carrying only random IDs.

Frict is designed as a stand-in for Duo's service behind
[Authentik](https://goauthentik.io)'s built-in Duo stage: set the stage's API
hostname and leave Authentik otherwise unchanged. It could in theory work with
other Duo Auth API clients, subject to some limitations; details are in
[Design and limits](https://github.com/frict-auth/frict-server/blob/main/docs/design.md#how-it-plugs-into-authentik).
Phones enroll with the Frict app
(not Duo Mobile) by scanning the QR code the client shows, and Linux password
logins (console, SSH and sudo) through Authentik's LDAP outpost and SSSD wait
for the same push. The name comes from the Greek φρυκτός (*phryktós*), a
signal fire or beacon.

Frict is approve-only: Authentik's Duo stage can't show a number to match, so
Frict caps and pauses pushes instead of preventing push fatigue. The store
builds of the apps (Google Play, TestFlight) get pushes only from servers run
by their publisher; on any other server, users open the app to approve. Free software
under the GNU GPL v3, with no support.
[Design and limits](https://github.com/frict-auth/frict-server/blob/main/docs/design.md).

This repository is the Android app. The iOS app is
[frict-ios](https://github.com/frict-auth/frict-ios). The server, and how to run it, is
[frict-server](https://github.com/frict-auth/frict-server).
Privacy policy: <https://privacy.frict.app/>.

## Get the app

Frict for Android is in closed testing on Google Play:

1. Join the testers group: <https://groups.google.com/g/frict-testers>
2. Opt in and install from Play: <https://play.google.com/apps/testing/app.frict.android>

Use the same Google account for both.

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

- [docs/app.md](docs/app.md): how the app behaves and why.
- [docs/development.md](docs/development.md): dependencies, static analysis, keystores, generated files.

## Contributing

Issues are welcome. There is no promise of review or support, for issues
or pull requests.

## License

Frict is free, open-source software, licensed under the
[GNU GPL v3.0](LICENSE). It is provided as is, without warranty of any kind,
and without any promise of support. Suggestions and bug reports are welcome
as GitHub issues: <https://github.com/frict-auth/frict-android/issues>.

Duo is a trademark of Cisco Systems, Inc. Frict is not affiliated with or endorsed by Cisco or Duo.
