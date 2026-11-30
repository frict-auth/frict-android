# Development

## Dependencies

Gradle verifies every artifact it resolves, plugins and build tooling
included, against the sha256 in `gradle/verification-metadata.xml`; an
unlisted or mismatching artifact fails the build. `app/gradle.lockfile` pins
the app's runtime and test classpaths, which is what the `vulnerabilities` CI
job scans with OSV-Scanner. Build tooling is left out of the scan: its
advisories are fixed by bumping AGP or Kotlin, not here.
Plugins resolve from Google and Maven Central only: the Gradle Plugin Portal
serves different bytes for some of the same plugin marker POMs, which would
fail verification whenever it answered first.

After changing a dependency, regenerate both files:

```
rm gradle/verification-metadata.xml
./gradlew --write-verification-metadata sha256 --write-locks --refresh-dependencies \
  assembleDebug testDebugUnitTest lintDebug assembleDebugAndroidTest :app:dependencies
```

The diff of the two files is what the reviewer checks: every new or changed
artifact, with its checksum.

Dependabot proposes Gradle, Actions and npm (semantic-release) updates
monthly, once a release is 7 days old. It updates `gradle.lockfile` but not the verification metadata, so
its Gradle PRs fail CI until someone runs the command above on the Dependabot
branch and pushes the result. It doesn't update the OSV-Scanner image either
(it skips `docker://` references); bump that by hand.

GitHub raises no Dependabot alerts for Gradle, so CI's `vulnerabilities`
(OSV-Scanner on the lockfile) and `codeql` jobs also run on `main` every
Monday at 06:00 UTC.

## Static analysis

The `codeql` CI job runs CodeQL's default Java/Kotlin queries over the
`assembleDebug` build, with dependency verification on, and fails on any
finding. Fix the code; a false positive is suppressed by rule id in
`.github/codeql/codeql-config.yml`, nowhere else.

## Debug keystore

`app/debug.keystore` is committed on purpose and is public: every debug build,
on any machine or CI runner, is signed with the same certificate, so the dev
Firebase API key can be restricted to one SHA-1. It grants nothing a release
build has. `scripts/check-debug-signing.sh` (run in CI) fails if the debug APK
is signed by anything else.

- SHA-1: `39:A8:54:E1:B2:D8:39:B5:96:0C:4D:95:52:B2:7E:9A:18:C0:50:5E`
- SHA-256: `21:6D:CF:50:A3:00:A0:40:6A:2C:A0:14:84:D2:99:70:1C:70:BF:FA:3C:2C:66:6C:6C:60:44:3C:F1:E8:59:BB`

```
keytool -list -v -keystore app/debug.keystore -storepass android
```

## Signing vectors

`app/src/test/resources/signing-vectors.json` is made by frict-server's own
signing and verification code, so the unit tests prove both sides build the
same signed bytes and `Authorization` header. After a protocol change,
regenerate it (needs docker):

```
scripts/gen-signing-vectors.sh ../frict-server
```

## Artwork

Original artwork, GPL-3.0 like the rest of the repo; no fonts, clip art or
third-party assets. `docs/store/gen.py` draws it all: the launcher icon's
vector drawables in `app/src/main/res` and the SVGs in `docs/store/`. The
store PNGs aren't in the APK; they are uploaded by hand in Play Console:

| File | Play asset | Spec |
|---|---|---|
| `docs/store/icon-512.png` | App icon | 512×512, 32-bit sRGB PNG, ≤ 1024 KB, full square: Play masks and shadows it |
| `docs/store/feature-graphic.png` | Feature graphic | 1024×500, 24-bit PNG, no alpha |

Specs: [Play Console Help: preview assets](https://support.google.com/googleplay/android-developer/answer/9866151),
[Google Play icon design specifications](https://developer.android.com/distribute/google-play/resources/icon-design-specifications).

To regenerate, from the repo root:

```
python3 docs/store/gen.py
docker build -t frict-store-render docs/store
docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/docs/store:/store" frict-store-render sh /store/render.sh
```
