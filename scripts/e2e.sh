#!/usr/bin/env bash
# The app against a real frict-server, which runs at FRICT_SERVER_COMMIT
# behind TLS from a throwaway test CA on 127.0.0.1:443, which the emulator
# reaches as 10.0.2.2. Every server call is Duo-signed, as Authentik makes it.
#
# 1. Enroll: creates an activation (/auth/v2/enroll) and hands the debug app
#    its link, picks MODE's unlock, taps Enroll, and requires
#    /auth/v2/enroll_status to go from waiting to success. fingerprint opens
#    the link; screen-lock scans the server's QR code of it with the emulator's
#    back camera (CAMERA_IMAGE, scripts/emulator.sh's -camera-back image), after
#    refusing the camera once, rejecting a QR code that is not an activation
#    link, and requiring the camera to close when the app leaves the screen and
#    once the link is scanned. The app must suggest the label
#    "<username> @ <host>"; it is saved as suggested. The enrollment screen
#    and the account list must show "Frict <versionName> (<versionCode>)" as
#    the package manager reports them for the installed app.
#    Only an enrollment started from an opened link (fingerprint) must say
#    "Account added. Return to your browser to finish signing in." with a
#    "Back to sign-up" button, and tapping it must finish the app's activity.
#    Rotating the screen after it must keep that button and must not reopen
#    the enrollment form with the used link.
#    The server must hold the app's Firebase Installation ID, registered with
#    Firebase (which the dev API key's package and certificate restriction
#    allows), and get it again on the app's next start.
# 2. Approve: starts a login (/auth/v2/auth), requires the app to show its
#    details before the prompt, taps Approve, unlocks the prompt (screen-lock:
#    types PIN; fingerprint: touches the sensor), and requires /auth to return
#    allow.
# screen-lock only:
# 3. Notifications off: with the notification permission revoked and refused
#    again, the account list must say notifications are off, its button must
#    open the app's notification settings, and once the permission is granted
#    there the warning must be gone on going back to the app.
# 4. Update: with every request answered 426 app_update_required (only if it
#    carries a numeric Frict-App-Version), the app must show "Update Frict",
#    whose button opens the app's Play listing.
# 5. Key lost: removing the screen lock invalidates the approval_key; the app
#    must say so, and tapping the account must explain it and offer only
#    "Remove this account".
# 6. Remove: with the server unreachable, removing must say the
#    server could not be told and offer "Remove anyway"; Cancel keeps the
#    account. With the server back, removal must return to the enrollment
#    screen, and /auth for the user must then get 400, code 40002. The PIN is
#    set again for what runs next.
# fingerprint only, with a second user (the admin account) enrolled beside the
# first, unlocked with fingerprint or screen lock:
# 3. Accounts: the first user's link again must be refused; the admin's link
#    adds a second account, its suggested label replaced by a typed one; both
#    are shown with their labels and unlock modes, and the server must hold
#    the app's FID for both users, again after the next start.
# 4. Push: with the app in the background, starts an admin login. A push
#    naming a user ID no account has must make no request and show nothing.
#    Then hands the app the push frict-server would send, through FCM's
#    receiver as Play services delivers it, with made-up details beside the
#    IDs. The notification must be posted before any request for the
#    challenge, and once it is opened only the admin may ask for the challenge
#    (the TLS front logs each request's signing user ID); it must say only "Sign-in
#    request", with no account label, user ID, username, IP or host, open the
#    app on the challenge with the admin's label and the server's details,
#    never the push's, and Approve must reach /auth. Deny on the
#    first user's next login must reach its /auth.
# 5. Not me: the first user's next login, denied with "Not me": /auth must
#    return deny with status fraud, and the next /auth must be refused because
#    the server paused pushes after the fraud report (FRICT_NOT_ME_COUNT=1).
# 6. Remove one anyway: with the server unreachable, "Remove anyway" on the
#    first user must keep the admin and the app's Firebase installation while
#    the server still holds the first user's device. A push for the first user
#    must show nothing and make the app ask its server to remove it; with the
#    server unreachable the device stays, with it back the next push removes it,
#    and /auth for the user must get 400, code 40002. The admin must still
#    approve.
# 7. Remove the last anyway: with the server unreachable, "Remove anyway" must
#    return to the enrollment screen while the server still holds the device,
#    and delete the app's Firebase installation. The server then removes the
#    device itself, as if the app's earlier request had reached it. With the
#    server back, the app's next start must take its 404 as already gone, and
#    the start after that must not ask again.
#
# Needs docker and a booted, rootable emulator in ANDROID_SERIAL with screen
# lock PIN; fingerprint also needs a strong biometric enrolled
# (scripts/emulator.sh does both).
#
# Usage: PIN=… CAMERA_IMAGE=… scripts/e2e.sh screen-lock|fingerprint
set -Eeuo pipefail
trap 'echo "$0: line $LINENO: \"$BASH_COMMAND\" failed" >&2' ERR

ROOT=$(cd "$(dirname "$0")/.." && pwd)
MODE=${1:?usage: $0 screen-lock|fingerprint}
: "${PIN:?set PIN to the screen lock PIN of the emulator}"
case $MODE in
  screen-lock) MODE_LABEL="Fingerprint or screen lock" ;;
  fingerprint) MODE_LABEL="Fingerprint only" ;;
  *) echo "unknown mode $MODE; want screen-lock or fingerprint" >&2; exit 2 ;;
esac
FRICT_SERVER_COMMIT=${FRICT_SERVER_COMMIT:-b28695d73470056dbcd7832f3e9df711c0232de0}
DIAGNOSTICS_DIR=${DIAGNOSTICS_DIR:-$ROOT/app/build/emulator-diagnostics}
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the booted emulator}"
API_HOST=10.0.2.2
CLIENT_ID=DIFRICTANDROIDE2E000
PACKAGE=app.frict.android.dev
ACTIVITY=app.frict.android.MainActivity
NAME=frict-android-e2e-$$

. "$ROOT/scripts/adb.sh"

work=$(mktemp -d)
rotation=$(adb shell cmd window user-rotation | tr -d '\r')
cleanup() {
  local status=$?
  set +e
  jobs -p | xargs -r kill
  adb shell cmd window user-rotation "$rotation"
  mkdir -p "$DIAGNOSTICS_DIR"
  docker logs "$NAME-server" >"$DIAGNOSTICS_DIR/frict-server.log" 2>&1
  docker logs "$NAME-tls" >"$DIAGNOSTICS_DIR/frict-tls.log" 2>&1
  docker rm -f "$NAME-server" "$NAME-tls" >/dev/null
  docker network rm "$NAME" >/dev/null
  rm -rf "$work"
  exit "$status"
}
trap cleanup EXIT

src=$work/frict-server
git init -q "$src"
git -C "$src" fetch -q --depth 1 https://github.com/frict-auth/frict-server.git "$FRICT_SERVER_COMMIT"
git -C "$src" checkout -q FETCH_HEAD
mkdir "$src/cmd/duo" "$src/cmd/store"
cp "$ROOT/scripts/duo/main.go" "$src/cmd/duo/"
cp "$ROOT/scripts/store/main.go" "$src/cmd/store/"
docker build -q -t "$NAME" "$src" >/dev/null
docker run --rm -v "$src":/src -v "$work":/out -w /src -u "$(id -u):$(id -g)" \
  -e HOME=/tmp -e GOCACHE=/tmp/gocache -e CGO_ENABLED=0 \
  docker.io/library/golang:1.27.4@sha256:5e8afd493a7124a8586e134d9b532731161d4b9becf9dee5a5956b107426f93d sh -c 'go build -o /out/duo ./cmd/duo && go build -o /out/store ./cmd/store'

secrets=$work/secrets
mkdir "$secrets"
openssl ecparam -name prime256v1 -genkey -noout -out "$work/ca.key"
openssl req -x509 -new -key "$work/ca.key" -sha256 -days 2 -subj "/CN=Frict Android e2e throwaway CA" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -out "$secrets/ca.pem"
openssl ecparam -name prime256v1 -genkey -noout -out "$secrets/frict.key"
openssl req -new -key "$secrets/frict.key" -subj "/CN=$API_HOST" -out "$work/frict.csr"
openssl x509 -req -in "$work/frict.csr" -CA "$secrets/ca.pem" -CAkey "$work/ca.key" -CAcreateserial \
  -CAserial "$work/ca.srl" -sha256 -days 2 \
  -extfile <(printf '%s\n' "subjectAltName=IP:$API_HOST" "basicConstraints=critical,CA:FALSE" \
    "keyUsage=critical,digitalSignature" "extendedKeyUsage=serverAuth") \
  -out "$secrets/frict.pem" 2>/dev/null
openssl rand -hex 20 >"$secrets/duo-client-secret"
# tls_conf LOCATION: the TLS front's config, whose location / does LOCATION.
tls_conf() {
  cat >"$work/tls.conf" <<CONF
map \$http_authorization \$frict_user {
    "~^Frict-P256 (?<user>DU[A-Z2-7]{26}):" \$user;
    default -;
}
log_format frict '\$uri \$frict_user \$status';
server {
    listen 443 ssl;
    access_log /dev/stdout frict;
    ssl_certificate     /secrets/frict.pem;
    ssl_certificate_key /secrets/frict.key;
    location / { $1 }
}
CONF
}
PROXY='proxy_pass http://frict-server:8080;'
tls_conf "$PROXY"
chmod 0644 "$secrets"/* "$work/tls.conf"

# The emulator's keys attest to no Google root; the server still checks the
# package and signing certificate.
debug_cert=$(keytool -exportcert -keystore "$ROOT/app/debug.keystore" -storepass android -alias androiddebugkey | sha256sum | cut -d' ' -f1)
# The server runs as this user, so the store helper can open its database.
mkdir "$work/data"
docker network create "$NAME" >/dev/null
docker run -d --name "$NAME-server" --network "$NAME" --network-alias frict-server \
  -u "$(id -u):$(id -g)" -v "$work/data":/data -v "$secrets":/secrets:ro \
  -e FRICT_API_HOSTNAME=$API_HOST -e FRICT_CLIENT_ID=$CLIENT_ID \
  -e FRICT_CLIENT_SECRET_FILE=/secrets/duo-client-secret -e FRICT_DB_PATH=/data/frict.db \
  -e FRICT_NOT_ME_COUNT=1 -e FRICT_ATTESTATION=emulator -e FRICT_APP_PACKAGES=$PACKAGE \
  -e FRICT_APP_SIGNING_CERTS="$debug_cert" "$NAME" >/dev/null
docker run -d --name "$NAME-tls" --network "$NAME" -p 127.0.0.1:443:443 \
  -v "$secrets":/secrets:ro -v "$work/tls.conf":/etc/nginx/conf.d/default.conf:ro \
  docker.io/library/nginx:1.29.3-alpine@sha256:b3c656d55d7ad751196f21b7fd2e8d4da9cb430e32f646adcf92441b72f82b14 >/dev/null

wait_healthy() {
  local i
  for ((i = 0; i < 30; i++)); do
    curl -fsS --cacert "$secrets/ca.pem" --connect-to "::127.0.0.1:443" "https://$API_HOST/healthz" >/dev/null 2>&1 && break
    sleep 1
  done
  curl -fsS --cacert "$secrets/ca.pem" --connect-to "::127.0.0.1:443" "https://$API_HOST/healthz"
  echo
}
wait_healthy

duo() {
  E2E_HOST=$API_HOST E2E_ADDR=127.0.0.1:443 E2E_CA=$secrets/ca.pem E2E_IKEY=$CLIENT_ID \
    E2E_SKEY_FILE=$secrets/duo-client-secret "$work/duo" "$@"
}

store() { E2E_DB=$work/data/frict.db "$work/store" "$@"; }

# installation: the app's saved Firebase installation as "FID STATUS", "-" for
# what it lacks. The file also holds the installation's tokens, so it goes
# straight to python and never into a variable or the log.
installation() {
  adb shell "cat /data/data/$PACKAGE/no_backup/PersistedInstallation.*.json 2>/dev/null; true" | python3 -I -c 'import json, sys
text = sys.stdin.read().strip()
try:
    p = json.loads(text) if text else {}
except ValueError:
    p = {}
print(p.get("Fid") or "-", p.get("Status", "-"))'
}

# app_fid: the FID Firebase Installations saved for the app, once Firebase has
# registered it.
app_fid() {
  local i fid status
  for ((i = 0; i < 60; i++)); do
    read -r fid status <<<"$(installation)"
    # Status 3 is REGISTERED in PersistedInstallation.RegistrationStatus.
    if [[ $status == 3 && $fid != - ]]; then
      echo "$fid"
      return 0
    fi
    sleep 1
  done
  echo "no Firebase-registered FID for $PACKAGE within 60s; FID $([[ $fid == - ]] && echo absent || echo present), status $status" >&2
  return 1
}

# wait_server_fid USER_ID WANT: waits until the server stores WANT as USER_ID's FID.
wait_server_fid() {
  local i got
  for ((i = 0; i < 30; i++)); do
    got=$(store fid "$1")
    [[ $got == "$2" ]] && return 0
    sleep 1
  done
  echo "server FID of $1 after 30s: \"$got\", want the app's" >&2
  return 1
}

# push KEY=VALUE...: delivers a data message to the app the way Play services
# does, through firebase-messaging's receiver (root can send what only Play
# services may).
push() {
  local args=() kv
  for kv in "$@"; do args+=(--es "${kv%%=*}" "${kv#*=}"); done
  adb shell am broadcast -n "$PACKAGE/com.google.firebase.iid.FirebaseInstanceIdReceiver" \
    -a com.google.android.c2dm.intent.RECEIVE --es google.message_id "e2e-$RANDOM" "${args[@]}" >/dev/null
}

# signers PATH: the signing user ID of each request to PATH so far, in order.
signers() {
  docker logs "$NAME-tls" 2>/dev/null | awk -v path="$1" '$1 == path { print $2 }'
}

# notification_extras KEY: the KEY extra (title, text) of each of the app's notifications.
notification_extras() {
  adb shell dumpsys notification --noredact | tr -d '\r' | awk -v pkg="pkg=$PACKAGE " -v key="android.$1=String (" '
    /NotificationRecord\(/ { ours = index($0, pkg) > 0 }
    ours && index($0, key) { sub(/.*android\.[a-z]+=String \(/, ""); sub(/\)$/, ""); print }'
}

# notification_record: the app's notifications as dumpsys shows them unredacted.
notification_record() {
  adb shell dumpsys notification --noredact | tr -d '\r' | awk -v pkg="pkg=$PACKAGE " '
    /NotificationRecord\(/ { ours = index($0, pkg) > 0 }
    ours'
}

# open_login_notification DETAIL...: waits for the app's sign-in notification,
# which must say only "Sign-in request" and show none of DETAIL, and taps it.
open_login_notification() {
  local i detail record
  for ((i = 0; i < 30; i++)); do
    if grep -qxF "Sign-in request" <<<"$(notification_extras title)"; then
      record=$(notification_record)
      grep -qxF "Tap to approve or deny" <<<"$(notification_extras text)" ||
        { echo "the sign-in notification says: $(notification_extras text)" >&2; return 1; }
      for detail in "$@"; do
        ! grep -qiF -- "$detail" <<<"$record" || { echo "the sign-in notification shows \"$detail\":" >&2; echo "$record" >&2; return 1; }
      done
      echo "notification shown, without the account or the sign-in's details"
      adb shell cmd statusbar expand-notifications
      wait_for_text "Sign-in request"
      tap_text "Sign-in request"
      return 0
    fi
    sleep 1
  done
  echo "no sign-in notification from $PACKAGE within 30s; it has: $(notification_extras title) $(notification_extras text)" >&2
  return 1
}

# camera_is APP_STATE: waits until the app has a camera open (open) or none (closed).
camera_is() {
  local i cameras open
  for ((i = 0; i < 15; i++)); do
    cameras=$(adb shell dumpsys media.camera)
    if grep -qF "Client Package Name: $PACKAGE" <<<"$cameras"; then open=open; else open=closed; fi
    [[ $open == "$1" ]] && return 0
    sleep 1
  done
  echo "the app's camera is $open after 15s, want $1" >&2
  return 1
}

# scan_enrollment CAMERA_PNG: has the app scan the activation's QR code,
# CAMERA_PNG, with the back camera, as a user would, and the failure paths
# before it.
scan_enrollment() {
  duo qr "https://$API_HOST/enroll?code=e2e&host=$API_HOST&user_id=$user_id" "$CAMERA_IMAGE"
  adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
  wait_for_text "Scan QR code"
  tap_text "Scan QR code"
  wait_for_text "Don’t allow"
  tap_text "Don’t allow"
  wait_for_text "Without the camera, paste the activation link below or open it as a link on this phone."
  camera_is closed
  echo "camera refused: the app offers the link instead"
  tap_text "Scan QR code"
  wait_for_text "While using the app"
  tap_text "While using the app"
  wait_for_text "That QR code is not a Frict activation link. It was not opened." 30
  camera_is open
  echo "a QR code that is not an activation link is rejected; the camera stays on"
  adb shell input keyevent KEYCODE_HOME
  camera_is closed
  echo "the camera closes when the app leaves the screen"
  # The emulator reads the image each time the camera opens.
  cp "$1" "$CAMERA_IMAGE"
  adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
  wait_for_text "Activation link scanned. Choose how to approve sign-ins, then tap Enroll." 30
  camera_is closed
  echo "activation link scanned; the camera closed"
}

# Android trusts user-added CAs from this directory, named by OpenSSL's old subject hash.
ca_name=$(openssl x509 -subject_hash_old -noout -in "$secrets/ca.pem").0
adb_root
adb push "$secrets/ca.pem" "/data/local/tmp/$ca_name" >/dev/null 2>&1
adb shell "mkdir -p /data/misc/user/0/cacerts-added && mv /data/local/tmp/$ca_name /data/misc/user/0/cacerts-added/ \
  && chown -R system:system /data/misc/user/0/cacerts-added && chmod 644 /data/misc/user/0/cacerts-added/$ca_name \
  && restorecon -R /data/misc/user/0/cacerts-added" >/dev/null 2>&1

(cd "$ROOT" && ./gradlew installDebug --console=plain -q)
adb shell pm clear "$PACKAGE" >/dev/null
# The server is 10.0.2.2, which Android 17 treats as local network.
adb shell pm grant "$PACKAGE" android.permission.ACCESS_LOCAL_NETWORK
adb shell pm grant "$PACKAGE" android.permission.POST_NOTIFICATIONS
echo "Google Play services: $(adb shell dumpsys package com.google.android.gms | tr -d '\r' | sed -n 's/^ *versionName=//p' | head -1)"
installed=$(adb shell dumpsys package "$PACKAGE" | tr -d '\r')
version_line="Frict $(sed -n 's/^ *versionName=//p' <<<"$installed" | head -1) ($(sed -n 's/^ *versionCode=\([0-9]*\).*/\1/p' <<<"$installed" | head -1))"
echo "installed: $version_line"

if [[ $MODE == screen-lock ]]; then
  : "${CAMERA_IMAGE:?set CAMERA_IMAGE to the -camera-back imagefile of the emulator}"
  link=$(duo enroll android-e2e "$work/activation-qr.png")
else
  link=$(duo enroll android-e2e)
fi
user_id=$(sed -n 's/.*[?&]user_id=\([^&]*\).*/\1/p' <<<"$link")
echo "activation for $user_id"
before=$(duo status "$user_id" "$link")
[[ $before == waiting ]] || { echo "enroll_status before the app enrolled: $before, want waiting" >&2; exit 1; }

disable_soft_keyboards
unlock_screen "$PIN"
if [[ $MODE == screen-lock ]]; then
  scan_enrollment "$work/activation-qr.png"
else
  adb shell am start -W -a android.intent.action.VIEW -d "'$link'" "$PACKAGE" >/dev/null
fi
wait_for_text Enroll
scroll_down
wait_for_text "$version_line"
[[ $MODE == fingerprint ]] && tap_text "$MODE_LABEL"

user_label="android-e2e @ $API_HOST"
admin_label="Admin desk"

# label_of USER_ID: the label the app shows for USER_ID's account.
label_of() {
  if [[ $1 == "$user_id" ]]; then echo "$user_label"; else echo "$admin_label"; fi
}

# enroll USER_ID LINK USERNAME: taps Enroll on LINK's form, requires the server
# to report USER_ID enrolled and the label to be suggested as
# "USERNAME @ <host>", and saves USER_ID's label, typing it if it differs.
enroll() {
  local i failed after
  tap_text Enroll
  # Keystore attests through remote key provisioning, which can report no network
  # for a while after boot; the app shows that, and a user would tap Enroll again.
  for ((i = 0; i < 3; i++)); do
    sleep 5
    failed=$(grep -o 'text="Could not create keys:[^"]*"' <<<"$(ui_dump)") || break
    echo "app shows $failed; tapping Enroll again" >&2
    sleep 15
    tap_text Enroll
  done
  for ((i = 0; i < 30; i++)); do
    after=$(duo status "$1" "$2")
    [[ $after == waiting ]] || break
    sleep 1
  done
  echo "enroll_status of $1 after the app enrolled: $after"
  [[ $after == success ]] || { echo "enroll_status of $1 after the app enrolled: $after, want success" >&2; exit 1; }
  wait_for_text "Name this account"
  wait_for_text "$3 @ $API_HOST"
  echo "label suggested: $3 @ $API_HOST"
  if [[ $(label_of "$1") != "$3 @ $API_HOST" ]]; then
    tap_text "$3 @ $API_HOST"
    # Clears the field wherever the tap put the cursor.
    adb shell input keyevent $(printf 'KEYCODE_DEL KEYCODE_FORWARD_DEL %.0s' {1..64})
    adb shell input text "$(label_of "$1" | sed 's/ /%s/g')"
    wait_for_text "$(label_of "$1")"
    echo "label edited to: $(label_of "$1")"
  fi
  tap_text Save
  wait_for_text "$(label_of "$1")"
}
# rotate_keeps_sign_up N: locks the screen at rotation N, which recreates the
# activity, and requires the account list with Back to sign-up, not the
# enrollment form.
rotate_keeps_sign_up() {
  local i screen
  adb shell cmd window user-rotation lock "$1"
  for ((i = 0; i < 30; i++)); do
    screen=$(ui_dump)
    if grep -qF "rotation=\"$1\"" <<<"$screen"; then
      if grep -qiF 'text="Activation link"' <<<"$screen"; then
        echo "rotation $1 reopened the enrollment form:" >&2
        grep -o 'text="[^"]\+"' <<<"$screen" >&2
        exit 1
      fi
      grep -qiF 'text="Back to sign-up"' <<<"$screen" && return 0
    fi
    sleep 1
  done
  echo "no Back to sign-up at rotation $1 within 30s; it shows:" >&2
  grep -o 'rotation="[0-9]"\|text="[^"]\+"' <<<"$screen" >&2
  exit 1
}

enroll "$user_id" "$link" android-e2e
signup_message="Account added. Return to your browser to finish signing in."
if [[ $MODE == fingerprint ]]; then
  wait_for_text "$signup_message"
  wait_for_text "Back to sign-up"
  echo "the link-started enrollment offers Back to sign-up"
  rotate_keeps_sign_up 1
  rotate_keeps_sign_up 0
  echo "rotating keeps Back to sign-up and does not reopen the used link"
elif grep -qiF "text=\"Back to sign-up\"" <<<"$(ui_dump)"; then
  echo "the scanned enrollment offers Back to sign-up" >&2
  exit 1
else
  echo "the scanned enrollment does not offer Back to sign-up"
fi
approves_with() { echo "Approves with ${1,,}"; }
wait_for_desc "$(approves_with "$MODE_LABEL")"
scroll_down
wait_for_text "$version_line"

# unlock_prompt TITLE: answers the prompt titled TITLE the way MODE allows.
unlock_prompt() {
  if [[ $MODE == fingerprint ]]; then
    touch_fingerprint_until_gone "$1"
  else
    enter_pin_until_gone "$1" "$PIN"
  fi
}

fid=$(app_fid)
echo "the app has a Firebase-registered FID"
wait_server_fid "$user_id" "$fid"
echo "the server holds the app's FID after enrollment"

# activity_finished: waits for the app to hold no activity. Live activities
# are the "* Hist" lines; others, such as rotation history, outlive them.
activity_finished() {
  local i live
  for ((i = 0; i < 15; i++)); do
    live=$(adb shell dumpsys activity activities | awk -v a="$PACKAGE/$ACTIVITY" '/\* Hist / && index($0, a)')
    [[ -n $live ]] || return 0
    sleep 1
  done
  echo "the app still holds an activity 15s after Back to sign-up:" >&2
  echo "$live" >&2
  return 1
}

admin_username=android-e2e-admin
if [[ $MODE == fingerprint ]]; then
  scroll_up
  tap_text "Back to sign-up"
  activity_finished
  echo "Back to sign-up finished the app's activity"
  adb shell am start -W -a android.intent.action.VIEW -d "'$link'" "$PACKAGE" >/dev/null
  wait_for_text "Add an account"
  tap_text Enroll
  wait_for_text "This phone already has that account."
  echo "enrolling the same user on the same server again is refused"
  tap_text Cancel
  admin_link=$(duo enroll "$admin_username")
  admin_id=$(sed -n 's/.*[?&]user_id=\([^&]*\).*/\1/p' <<<"$admin_link")
  echo "activation for the admin account $admin_id"
  adb shell am start -W -a android.intent.action.VIEW -d "'$admin_link'" "$PACKAGE" >/dev/null
  wait_for_text "Add an account"
  wait_for_text Enroll
  tap_text "Fingerprint or screen lock"
  enroll "$admin_id" "$admin_link" "$admin_username"
  wait_for_text "$user_label"
  wait_for_desc "$(approves_with "$MODE_LABEL")"
  wait_for_desc "$(approves_with "Fingerprint or screen lock")"
  echo "two accounts, each shown with its label and unlock mode"
  wait_server_fid "$admin_id" "$fid"
  echo "the server holds the app's FID for the admin account"
  store setfid "$admin_id" stale-e2e-fid
fi
store setfid "$user_id" stale-e2e-fid
adb shell am force-stop "$PACKAGE"
adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
wait_server_fid "$user_id" "$fid"
[[ $MODE == screen-lock ]] || wait_server_fid "$admin_id" "$fid"
echo "the server holds the app's FID again for every account after the app's next start"

# start_login [USER_ID USERNAME]: starts a login, by default the first
# user's, in the background; answer waits for its result.
start_login() {
  auth_out=$work/auth-$RANDOM
  login_username=${2:-android-e2e}
  login_label=$(label_of "${1:-$user_id}")
  duo auth "${1:-$user_id}" "$login_username" >"$auth_out" &
  auth_pid=$!
}

# answer ANSWER_BUTTON PROMPT_TITLE WANT: waits for the app to show the started
# login, for its account, answers it through the prompt, and requires /auth's
# "<result> <status>: <status_msg>" to start with WANT.
answer() {
  local got
  # The details must be on screen before anything asks to unlock.
  wait_for_text "Sign-in request" 60
  wait_for_text "For $login_label"
  wait_for_text "From: 203.0.113.7"
  wait_for_text "Application: Frict Android e2e"
  if grep -qE 'mallory|198\.51\.100\.66' <<<"$(ui_dump)"; then
    echo "the app shows details from the push, not the server" >&2
    exit 1
  fi
  tap_text "$1"
  wait_for_text "$2"
  unlock_prompt "$2"
  wait "$auth_pid"
  got=$(<"$auth_out")
  echo "/auth after $1: $got"
  [[ $got == "$3"* ]] || { echo "/auth after $1: $got, want $3" >&2; exit 1; }
}

login() {
  start_login
  answer "$@"
}

# login_as USER_ID USERNAME ANSWER_BUTTON PROMPT_TITLE WANT: login for that user.
login_as() {
  start_login "$1" "$2"
  answer "${@:3}"
}

login Approve "Approve this sign-in" "allow allow:"
wait_for_text "Approved."

# confirm_removal USER_ID: confirms the dialog removing USER_ID's account.
confirm_removal() {
  wait_for_text "Remove $(label_of "$1")?" 5
  tap_text Remove
}

# start_removal USER_ID: picks "Remove…" in the menu of USER_ID's account and
# confirms it. A poll error can appear and move the menu button between the
# dump and the tap, so a tap that opens no menu is retried.
start_removal() {
  local i more
  more="More for $(label_of "$1")"
  for ((i = 0; i < 3; i++)); do
    grep -qiF "content-desc=\"$more\"" <<<"$(ui_dump)" || scroll_down
    tap_desc "$more"
    wait_for_text "Remove…" 5 2>/dev/null && break
  done
  tap_text "Remove…"
  confirm_removal "$1"
}

# server_unreachable: stops the TLS front, so the app's requests are refused.
server_unreachable() {
  docker stop "$NAME-tls" >/dev/null
  echo "server unreachable"
}

# serve LOCATION: reloads the TLS front with LOCATION. The config is bind
# mounted, so it is rewritten in place.
serve() {
  tls_conf "$1"
  docker exec "$NAME-tls" nginx -s reload 2>/dev/null
  sleep 1
}

# removed_on_server USER_ID: /auth for USER_ID must get 400, code 40002.
removed_on_server() {
  local gone
  if gone=$(duo auth "$1" android-e2e 2>&1); then
    echo "/auth after removal: $gone, want HTTP 400 code 40002" >&2
    exit 1
  fi
  echo "/auth after removal: $gone"
  [[ $gone == *"HTTP 400 "*'"code":40002'*'"Invalid request parameters: user_id"'* ]] ||
    { echo "/auth after removal: $gone, want HTTP 400 code 40002 for user_id" >&2; exit 1; }
  echo "the server no longer knows the removed device"
}

if [[ $MODE == screen-lock ]]; then
  notifications_off="Notifications are off for Frict, so sign-in requests show only while Frict is open."
  adb shell pm revoke "$PACKAGE" android.permission.POST_NOTIFICATIONS
  adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
  wait_for_text "Don’t allow"
  tap_text "Don’t allow"
  wait_for_text "$notifications_off"
  tap_text "Notification settings"
  for ((i = 0; i < 15; i++)); do
    top=$(adb shell dumpsys activity activities | tr -d '\r' | grep -m1 'topResumedActivity=' || true)
    [[ $top == *com.android.settings/* ]] && break
    sleep 1
  done
  [[ $top == *com.android.settings/* ]] || { echo "Notification settings opened no Settings screen; top: $top" >&2; exit 1; }
  echo "notifications off: the app warns, and its button opens Settings: $(grep -o 'com.android.settings/[^ }]*' <<<"$top")"
  adb shell pm grant "$PACKAGE" android.permission.POST_NOTIFICATIONS
  adb shell input keyevent KEYCODE_BACK
  wait_for_text "$user_label"
  ! grep -qF "$notifications_off" <<<"$(ui_dump)" || { echo "the warning stays after notifications were allowed again" >&2; exit 1; }
  echo "notifications allowed again: the warning is gone on resume"

  serve 'if ($http_frict_app_version !~ "^[0-9]+$") { return 400 "{\"error\":\"no_app_version\"}"; }
    default_type application/json;
    return 426 "{\"error\":\"app_update_required\",\"min_version\":2147483647}";'
  wait_for_text "Update Frict"
  wait_for_text "This version of Frict is too old for the server. Update it to approve sign-ins."
  adb logcat -c
  tap_text "Update Frict"
  # ActivityTaskManager logs the start, with the URL cut after the host; the
  # window manager logs the whole link it opened.
  started="START u0 {act=android.intent.action.VIEW dat=https://play.google.com/"
  listing="https://play.google.com/store/apps/details?id=$PACKAGE"
  for ((i = 0; i < 15; i++)); do
    log=$(adb logcat -d)
    grep -F "$started" <<<"$log" | grep -qF "($PACKAGE)" && grep -qF "$listing" <<<"$log" && break
    sleep 1
  done
  grep -F "$started" <<<"$log" | grep -qF "($PACKAGE)" && grep -qF "$listing" <<<"$log" ||
    { echo "the app opened no $listing after tapping Update Frict" >&2; exit 1; }
  echo "426 app_update_required: the app shows Update Frict, which opens its Play listing"
  serve "$PROXY"
  adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null

  # Keystore deletes auth-bound keys once the screen lock is gone; the app
  # checks its approval_key whenever it comes back to the screen.
  adb shell locksettings clear --old "$PIN" >/dev/null
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null
  adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
  wait_for_text "This account can't approve sign-ins"
  tap_text "This account can't approve sign-ins"
  wait_for_text "Android invalidated its approval key. With Fingerprint or screen lock, that happens when the screen lock is removed. Remove the account, then enroll again."
  echo "screen lock removed: the app says the approval key is invalidated"

  server_unreachable
  tap_text "Remove this account"
  confirm_removal "$user_id"
  wait_for_text "The server could not be told"
  wait_for_text "Remove anyway"
  tap_text Cancel
  wait_for_text "$user_label"
  echo "unreachable server: the app offers Remove anyway; Cancel keeps the account"
  docker start "$NAME-tls" >/dev/null
  wait_healthy
  start_removal "$user_id"
  wait_for_text "Removed $user_label."
  wait_for_text "Not enrolled"
  echo "removed; back on the enrollment screen"
  removed_on_server "$user_id"
  adb shell locksettings set-pin "$PIN" >/dev/null
  exit 0
fi

# installation_kept FID: the app's Firebase installation must still be FID,
# registered, and the app must not have deleted it.
installation_kept() {
  [[ $(app_fid) == "$1" ]] || { echo "the app's FID changed from $1" >&2; exit 1; }
  if grep -F "Firebase installation deleted" <<<"$(adb logcat -d -s FrictPush:I)"; then
    echo "the app deleted its Firebase installation" >&2
    exit 1
  fi
}

# installation_deleted FID: the app must have deleted its Firebase
# installation, whose ID was FID: Firebase confirmed it, and FID is no longer
# saved as registered.
installation_deleted() {
  local i log fid status
  for ((i = 0; i < 30; i++)); do
    log=$(adb logcat -d -s FrictPush:I)
    grep -qF "Firebase installation deleted" <<<"$log" && break
    sleep 1
  done
  grep -F "Firebase installation deleted" <<<"$log" || { echo "the app did not delete its Firebase installation; FrictPush log: $log" >&2; exit 1; }
  read -r fid status <<<"$(installation)"
  if [[ $fid == "$1" && $status == 3 ]]; then
    echo "the deleted FID is still saved as registered" >&2
    exit 1
  fi
  echo "the app's saved installation after deletion: status $status"
}

adb shell input keyevent KEYCODE_HOME
start_login "$admin_id" "$admin_username"
challenge_id=
for ((i = 0; i < 30; i++)); do
  challenge_id=$(store challenge "$admin_id" 2>/dev/null) && break
  sleep 1
done
[[ -n $challenge_id ]] || { echo "no pending challenge for $admin_id within 30s" >&2; exit 1; }
asked=$(signers /device/v1/challenge | wc -l)
adb logcat -c
push challenge_id="$challenge_id" user_id=DU77777777777777777777777777 username=mallory ipaddr=198.51.100.66
for ((i = 0; i < 30; i++)); do
  grep -qF "push dropped" <<<"$(adb logcat -d -s FrictPush:I)" && break
  sleep 1
done
grep -F "push dropped" <<<"$(adb logcat -d -s FrictPush:I)" ||
  { echo "the app did not drop a push for an unknown user within 30s" >&2; exit 1; }
unknown=$(signers /device/v1/challenge | tail -n +$((asked + 1)))
[[ -z $unknown ]] || { echo "a push for an unknown user made challenge requests as: $unknown" >&2; exit 1; }
[[ -z $(notification_extras title) ]] || { echo "a push for an unknown user showed: $(notification_extras title)" >&2; exit 1; }
echo "a push for an unknown user: no request, no notification"

push challenge_id="$challenge_id" user_id="$admin_id" username=mallory ipaddr=198.51.100.66
echo "login push delivered"
for ((i = 0; i < 30; i++)); do
  [[ -n $(notification_extras title) ]] && break
  sleep 1
done
before_open=$(signers /device/v1/challenge | tail -n +$((asked + 1)))
[[ -n $(notification_extras title) ]] ||
  { echo "no notification within 30s of the push; FrictPush log: $(adb logcat -d -s FrictPush:*)" >&2; exit 1; }
[[ -z $before_open ]] || { echo "challenge requests before the notification was posted, as: $before_open" >&2; exit 1; }
grep -F "push posted" <<<"$(adb logcat -d -s FrictPush:I)"
echo "the notification was posted before any request for the challenge"
open_login_notification "$admin_label" "$admin_id" "$admin_username" 203.0.113.7 mallory 198.51.100.66 "$API_HOST"
answer Approve "Approve this sign-in" "allow allow:"
wait_for_text "Approved."
routed=$(signers /device/v1/challenge | tail -n +$((asked + 1)) | sort -u)
[[ $routed == "$admin_id" ]] ||
  { echo "challenge requests after the admin's push came from: $routed, want only $admin_id" >&2; exit 1; }
echo "only the admin account asked for its pushed challenge"

login Deny "Deny this sign-in" "deny deny:"
wait_for_text "Denied."
echo "approved on the admin account, denied on the first"

login "Not me" "Report this sign-in as not you" "deny fraud:"
wait_for_text "Denied and reported as not you."
paused=$(duo auth "$user_id" android-e2e)
echo "/auth after the fraud report: $paused"
[[ $paused == "deny locked_out: Pushes paused"* ]] ||
  { echo "/auth after the fraud report: $paused, want deny locked_out: Pushes paused…" >&2; exit 1; }

# device_is USER_ID WANT: waits until the server reports USER_ID's device as
# WANT (enrolled or gone).
device_is() {
  local i got
  for ((i = 0; i < 30; i++)); do
    got=$(store device "$1")
    [[ $got == "$2" ]] && return 0
    sleep 1
  done
  echo "device of $1 on the server after 30s: $got, want $2" >&2
  return 1
}

# remove_anyway USER_ID: with the server unreachable, removes USER_ID's
# account with "Remove anyway"; the server must still hold its device.
remove_anyway() {
  server_unreachable
  start_removal "$1"
  wait_for_text "The server could not be told"
  tap_text "Remove anyway"
  wait_for_text "Removed $(label_of "$1")."
  device_is "$1" enrolled
  echo "removed $1 anyway; the server still holds the device"
}

# server_back: starts the TLS front again.
server_back() {
  docker start "$NAME-tls" >/dev/null
  wait_healthy
}

# retried USER_ID OUTCOME: waits for the app to log the server's OUTCOME
# (Removed, NotTold…) of the retried removal of USER_ID.
retried() {
  local i
  for ((i = 0; i < 30; i++)); do
    grep -qF "pending removal of $1 on $API_HOST: $2" <<<"$(adb logcat -d -s FrictPush:I)" && return 0
    sleep 1
  done
  echo "no retried removal of $1 with $2 within 30s; FrictPush log: $(adb logcat -d -s FrictPush:I)" >&2
  return 1
}

adb logcat -c
remove_anyway "$user_id"
wait_for_text "$admin_label"
installation_kept "$fid"
echo "the admin account and the Firebase installation are kept"
pending_push=CCCCCCCCCCCCCCCCCCCCCC
push challenge_id=$pending_push user_id="$user_id"
retried "$user_id" NotTold
device_is "$user_id" enrolled
[[ -z $(notification_extras title) ]] || { echo "a push for a removed account showed: $(notification_extras title)" >&2; exit 1; }
echo "a push for the removed account, server unreachable: no notification, the device stays"
server_back
asked=$(signers /device/v1/remove | wc -l)
adb logcat -c
push challenge_id=$pending_push user_id="$user_id"
retried "$user_id" Removed
device_is "$user_id" gone
retry_signers=$(signers /device/v1/remove | tail -n +$((asked + 1)) | sort -u)
[[ $retry_signers == "$user_id" ]] || { echo "removal requests after the push came from: $retry_signers, want only $user_id" >&2; exit 1; }
[[ -z $(notification_extras title) ]] || { echo "a push for a removed account showed: $(notification_extras title)" >&2; exit 1; }
removed_on_server "$user_id"
echo "a push for the removed account, server back: no notification; the app removed it on the server"
login_as "$admin_id" "$admin_username" Approve "Approve this sign-in" "allow allow:"
echo "the admin account still approves"

remove_anyway "$admin_id"
wait_for_text "Not enrolled"
installation_deleted "$fid"
echo "removing the last account deleted the Firebase installation"
store remove "$admin_id"
device_is "$admin_id" gone
echo "the server removed the admin device without the app"
server_back
adb logcat -c
adb shell am force-stop "$PACKAGE"
adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
retried "$admin_id" AlreadyGone
removed_on_server "$admin_id"
echo "the app's next start took the server's 404 as already gone"
asked=$(signers /device/v1/remove | wc -l)
adb logcat -c
adb shell am force-stop "$PACKAGE"
adb shell am start -W -n "$PACKAGE/$ACTIVITY" >/dev/null
wait_for_text "Not enrolled"
sleep 5
again=$(signers /device/v1/remove | tail -n +$((asked + 1)))
[[ -z $again ]] || { echo "the app asked again to remove, as: $again" >&2; exit 1; }
! grep -F "pending removal" <<<"$(adb logcat -d -s FrictPush:I)" || { echo "a pending removal is left after the server confirmed" >&2; exit 1; }
echo "the start after that asks no server again"
