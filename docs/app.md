# App behaviour

How the app behaves, with the reason for a choice where it has one.

## Accounts and labels

- The app holds up to 10 accounts (`MAX_ACCOUNTS`), on one server or several;
  an 11th is refused before keys are created or a request is sent, so the
  refusal leaves no keys behind and the activation code unspent.
- Each account is an independent enrollment: its own host, user ID, unlock
  mode, label, and `device_key` and `approval_key` under their own Keystore
  aliases. Removal and key loss affect that account only.
- A link for a user already on this phone (same host and user ID) is refused.
- Every pending request and unlock prompt names its account by label;
  notifications never do, as they can show on the lock screen.
- The label is suggested at enrollment as `<username> @ <hostname>` (username
  from the server's enroll reply, hostname from the link) and can be edited.
  Empty means the suggestion; it is trimmed and cut to 64 characters, and
  never leaves the phone.
- With no label, or no username from the server, an account is named
  `<hostname> · <first 8 characters of user ID>`.
- An enrollment saved by the single-account app becomes the first account on
  first start, its keys kept in place.
- The enrollment screen and the account list show
  `Frict <versionName> (<versionCode>)`.

## Enrollment

- The input is an activation link, `frict://enroll?code=…&host=…&user_id=…`
  (what Authentik's QR code encodes), scanned, opened or pasted.
- "Scan QR code" asks for the camera permission when tapped; if refused, the
  screen says to paste or open the link instead.
- The scanner reads QR codes only (ZXing `QRCodeReader` on CameraX frames)
  and accepts only a code that passes the same check as a pasted link;
  anything else is shown as rejected and never opened. The camera stops at
  the first activation link or when the scanner or app leaves the screen.
  Frames stay in memory; nothing goes over the network.
- Enrolling creates `device_key` and `approval_key` with the activation code
  as attestation challenge and sends the enroll request signed with
  `device_key`, with the Firebase Installation ID (FID) once FCM registration
  has succeeded, else `no-fid` (a build without a Firebase project always
  sends `no-fid` and polls). The account is saved once the server accepts;
  otherwise the new keys are deleted.
- After an enrollment from an opened link, once the account is named, the
  account list says to return to the browser and offers "Back to sign-up",
  which finishes the app's activity. Chrome opens the link in the app's own
  task, so the browser is what shows next. Scanned, pasted or edited links
  get no such offer.

### Unlock modes

Chosen before enrolling and fixed for the key's life, since Keystore sets a
key's authentication when it creates the key:

| Unlock | Key (`setUserAuthenticationParameters(0, …)`) | Needs |
| --- | --- | --- |
| Fingerprint or screen lock (default) | `AUTH_BIOMETRIC_STRONG \| AUTH_DEVICE_CREDENTIAL` | a secure screen lock |
| Fingerprint only | `AUTH_BIOMETRIC_STRONG` | a secure screen lock and an enrolled strong biometric |

- The mode is saved with the account (not a secret) and shown with it.
  Changing it means removing the account and enrolling again with a new
  activation code. An account saved without a mode is "Fingerprint only",
  as keys made before the choice existed were.
- "Fingerprint" means a strong (Class 3) biometric; Class 3 face unlock
  counts.
- Removing the screen lock invalidates either key. Adding a fingerprint, or
  removing them all, invalidates a "Fingerprint only" key; a "Fingerprint or
  screen lock" key survives both.

## Removal

- Remove is reached from the account's menu and asks for confirmation naming
  the account, then sends `/device/v1/remove` signed with its `device_key`.
- On `200`, or `404` (already gone), the app deletes the saved account, then
  its two keys. The keys stay if the account can't be deleted, so no saved
  account is left without its keys.
- If the server can't be reached, fails, or refuses the request (`401`: a
  signature it rejects or a clock it finds off), the app says so and offers
  "Remove anyway". Cancel keeps the account.
- "Remove anyway" deletes the account's label, unlock mode and
  `approval_key`, and keeps its host, user ID and `device_key` as a pending
  removal: the server still holds the enrollment and this install's FID, so
  while another account keeps that FID valid, the removed user's logins would
  otherwise push to this phone for good. A pending removal is not listed,
  polled, sent the FID, or counted toward the 10 accounts.
- On every app start, and on each push for its user ID, the app sends
  `/device/v1/remove` again, signed with the kept `device_key`. On `200` or
  `404` it deletes the pending removal, then the `device_key`; on anything
  else, `401` included, it keeps both and asks again later. If Keystore has
  lost the `device_key`, nothing can be signed, so the pending removal is
  deleted.
- After the last account is removed, the app calls
  `FirebaseInstallations.delete()`, as no account is left to push to, and
  returns to the enrollment screen, whether or not a removal is pending: the
  retry needs no FID, and FCM then rejects the old FID, so the server stops
  pushing to it. Removing any other account keeps the Firebase installation.

## Key loss

- The app checks the `approval_key` each time it comes to the screen and
  before each answer, and the `device_key` on each signed request.
- If Keystore has lost either, that account says so and offers removal from
  its row (the same server-first removal). Without the `device_key` the
  server can't be told, so it ends in "Remove anyway".

## Minimum app version

- Every request sends `Frict-App-Version: <versionCode>`, outside the signed
  bytes: an upgrade nudge, not a security control.
- HTTP 426 with `{"error":"app_update_required","min_version":N}` from any
  account's server shows "Update Frict", whose button opens the Play listing.
  Nothing else happens for that request: no retry, nothing removed or saved,
  no "Remove anyway". That server's next successful poll hides the prompt.

## Push

- Only the debug build (`app.frict.android.dev`) carries a
  `google-services.json` (dev Firebase project). A release build fails without
  `app/src/release/google-services.json` from the prod project; see
  [release.md](release.md).
- The FID belongs to the install, not an account. On every start with an
  account, the app registers with FCM and, once registered, sends the FID to
  each account's `/device/v1/fid`, signed with that account's `device_key`;
  `onRegistered` sends a new FID the same way. A failed registration is logged
  (`FrictPush`) with its reason.
- A push carries a challenge ID and the user ID the server issued at
  enrollment; the app uses nothing else in it.
- If exactly one account has that user ID, the app posts a high-priority
  notification at once, before any request, as FCM expects a visible
  notification for each high-priority message (channel "Sign-in requests"):
  "Sign-in request" / "Tap to approve or deny", locked or not, with no account
  label, host, username, IP or application. It is `VISIBILITY_PRIVATE` with a
  public version saying the same.
- Tapping it opens the app, which asks only that account's server for the
  challenge and shows what the server returns, never the push's contents. A
  notification can outlive its challenge; the app then shows nothing for it.
- A push whose user ID matches no account (or more than one) makes no request
  and posts nothing, so no other server learns of the sign-in. If it matches a
  pending removal, the app only asks that server again to remove it (Removal).
- Each push logs a `FrictPush` line: dropped (and why), not shown because
  notifications are off, or posted.
- Polling still runs; a missed push is found by the next poll.
- The app asks for the notification permission once it has an account. While
  the app's notifications or the "Sign-in requests" channel are off, the
  account list says so, with a button to the app's notification settings.

## Approving

- While open, the app polls each account's `pending`, signed with its
  `device_key`, at the shortest `poll_interval` the servers set (clamped to
  1–60 s), and shows each account's oldest pending challenge with its details
  (account, IP address, Authentik's pushinfo) before anything asks to unlock.
- Approve, Deny (`cancel`) and Not me (`not_me`) each open a BiometricPrompt
  bound to a `Signature` over that account's `approval_key`, allowing what the
  key allows: `BIOMETRIC_STRONG`, plus `DEVICE_CREDENTIAL` for "Fingerprint or
  screen lock" (which then has no negative button: the platform forbids both).
- Only the answer is signed with the prompt's result.
- An answer the server refuses as already answered or expired is shown as
  such, not retried.

## Debug build

- Only the debug build trusts user-installed CAs
  (`app/src/debug/res/xml/network_security_config.xml`); that is how the
  emulator e2e trusts its test CA. Cleartext is refused in every build.
