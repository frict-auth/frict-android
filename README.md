# frict-android

The Frict approver app: push 2FA for Authentik. Server, protocol and plan:
[frict-server](https://github.com/frict-auth/frict-server).
Privacy policy: <https://privacy.frict.app/>.

## License

Frict is free, open-source software, licensed under the
[GNU GPL v3.0](LICENSE). It is provided as is, without warranty of any kind,
and without any promise of support. Suggestions and bug reports are welcome
as GitHub issues: <https://github.com/frict-auth/frict-android/issues>.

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
- [docs/release.md](docs/release.md): release setup.
