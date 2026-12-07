package app.frict.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.TimeUnit

private const val TAG = "FrictPush"
private const val LOGIN_CHANNEL = "logins"
private const val FID_TIMEOUT_SECONDS = 30L

const val EXTRA_CHALLENGE_ID = "app.frict.android.CHALLENGE_ID"
const val EXTRA_USER_ID = "app.frict.android.USER_ID"

/**
 * Wakes the app for a login push: a visible notification for each, which FCM expects of a
 * high-priority message. A push names a challenge and a user ID; the notification is posted
 * at once, without a request, if exactly one account has that user ID, and opens the app,
 * which asks that account's server for the challenge. Any other push is dropped.
 *
 * With firebase_messaging_installation_id_enabled, FCM calls onRegistered, never onNewToken.
 */
@SuppressLint("MissingFirebaseInstanceTokenRefresh")
class FrictMessagingService : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) = sendFid(applicationContext, installationId)

    override fun onMessageReceived(message: RemoteMessage) = receivePush(applicationContext, message.data)
}

/** Posts the notification for a push of [data], or logs why not; never throws. */
fun receivePush(context: Context, data: Map<String, String>) {
    try {
        handlePush(context, data)
    } catch (e: Exception) {
        Log.e(TAG, "push not shown: ${e.javaClass.simpleName}: ${e.message}", e)
    }
}

private fun handlePush(context: Context, data: Map<String, String>) {
    val store = PrefsAccountStore(context)
    when (val action = pushAction(data, store.load(), store.pendingRemovals(), notificationsOff(context))) {
        is PushAction.Malformed -> Log.w(TAG, "push dropped: not a login push; data keys ${action.keys}")
        is PushAction.NoAccount -> Log.i(TAG, "push dropped: ${action.matches} accounts here have user ID ${action.userId}, want 1")
        is PushAction.RetryRemoval -> {
            Log.i(TAG, "push dropped: user ID ${action.removals.first().userId} was removed here; asking its server again")
            retryRemovals(context, action.removals)
        }
        is PushAction.Off -> Log.w(TAG, "push not shown: ${describe(action.reason)} (challenge ${action.challengeId}, ${action.account.userId})")
        is PushAction.Notify -> {
            postSignInNotification(context, action.account, action.challengeId)
            Log.i(TAG, "push posted: challenge ${action.challengeId} for ${action.account.userId}")
        }
    }
}

private fun describe(off: NotificationsOff) = when (off) {
    NotificationsOff.APP -> "the app's notifications are disabled or not permitted"
    NotificationsOff.CHANNEL -> "the $LOGIN_CHANNEL notification channel is disabled"
}

/** Asks the server of each of [removals] again to remove its enrollment, and logs what each said. Blocks. */
fun retryRemovals(context: Context, removals: List<PendingRemoval>) =
    retryRemovals(removals, ::tellRemoved, PrefsAccountStore(context), ::deleteKey).forEach { (removal, told) ->
        Log.i(TAG, "pending removal of ${removal.userId} on ${removal.host}: $told")
    }

/** Creates the logins channel, or leaves it as the user set it. */
fun createLoginChannel(context: Context) = context.getSystemService(NotificationManager::class.java)
    .createNotificationChannel(NotificationChannel(LOGIN_CHANNEL, context.getString(R.string.channel_logins), NotificationManager.IMPORTANCE_HIGH))

/** Why login notifications can't be shown now, or null. */
fun notificationsOff(context: Context): NotificationsOff? {
    val notifications = context.getSystemService(NotificationManager::class.java)
    return notificationsOff(notifications.areNotificationsEnabled(), notifications.getNotificationChannel(LOGIN_CHANNEL)?.importance)
}

/**
 * Shows [challengeId] of [account] as a notification that opens the app on it. It names no
 * account and no detail of the sign-in, locked or not: the app shows those once opened.
 */
fun postSignInNotification(context: Context, account: Account, challengeId: String) {
    createLoginChannel(context)
    val open = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_CHALLENGE_ID, challengeId)
        .putExtra(EXTRA_USER_ID, account.userId)
    val notification = signInRequest(context)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(signInRequest(context).build())
        .setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(context, challengeId.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .build()
    context.getSystemService(NotificationManager::class.java).notify(challengeId, 0, notification)
}

private fun signInRequest(context: Context) = Notification.Builder(context, LOGIN_CHANNEL)
    .setSmallIcon(R.drawable.ic_notification)
    .setContentTitle(context.getString(R.string.notify_login))
    .setContentText(context.getString(R.string.notify_login_text))
    .setCategory(Notification.CATEGORY_STATUS)

/** The "Sign-ins reported as not theirs" channel of app versions with alerts. */
const val RETIRED_ALERT_CHANNEL = "alerts"

/** Deletes notification channels no version of the app posts to any more. */
fun deleteRetiredChannels(context: Context) =
    context.getSystemService(NotificationManager::class.java).deleteNotificationChannel(RETIRED_ALERT_CHANNEL)

/** A build without a Firebase project (release, until it has one) runs poll-only. */
private fun hasFirebase(context: Context) = FirebaseApp.getApps(context).isNotEmpty()

/** On every start: registers with FCM and, once registered, sends this installation's FID to every account's server. */
fun startPush(context: Context) {
    if (!hasFirebase(context)) {
        Log.i(TAG, "no Firebase project in this build: poll only")
        return
    }
    registerThenSendFid(
        register = { done -> FirebaseMessaging.getInstance().register().addOnCompleteListener { done(if (it.isSuccessful) null else it.exception ?: Exception("FCM registration cancelled")) } },
        sendFid = {
            FirebaseInstallations.getInstance().id
                .addOnSuccessListener { sendFid(context, it) }
                .addOnFailureListener { Log.w(TAG, "no Firebase Installation ID", it) }
        },
        failed = { Log.w(TAG, "FCM registration failed, FID not sent: ${it.javaClass.simpleName}: ${it.message}", it) },
    )
}

/** This installation's FID once FCM registration succeeds, or null. Blocks; not on the main thread. */
fun registeredFid(context: Context): String? {
    if (!hasFirebase(context)) return null
    try {
        Tasks.await(FirebaseMessaging.getInstance().register(), FID_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    } catch (e: Exception) {
        Log.w(TAG, "FCM registration failed, FID not sent: ${e.javaClass.simpleName}: ${e.message}", e)
        return null
    }
    return try {
        Tasks.await(FirebaseInstallations.getInstance().id, FID_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    } catch (e: Exception) {
        Log.w(TAG, "no Firebase Installation ID", e)
        null
    }
}

/** Sends [fid] to every account's server. */
fun sendFid(context: Context, fid: String) = networkThreads.execute {
    sendFidToAll(fid, PrefsAccountStore(context).load(), ::approvals, networkThreads) { account, result ->
        Log.i(TAG, "FID update for ${account.userId} on ${account.host}: $result")
    }
}

/**
 * Deletes this installation's FID, here and at Firebase, once no account is left to push
 * to. Blocks; not on the main thread.
 */
fun deleteInstallation(context: Context) {
    if (!hasFirebase(context)) return
    try {
        Tasks.await(FirebaseInstallations.getInstance().delete(), FID_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        Log.i(TAG, "Firebase installation deleted")
    } catch (e: Exception) {
        Log.w(TAG, "Firebase installation not deleted", e)
    }
}
