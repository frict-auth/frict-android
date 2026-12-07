package app.frict.android

import android.app.NotificationManager
import java.util.concurrent.Executor

private val CHALLENGE_ID = Regex("[A-Za-z0-9_-]{22}")

/** A login push (frict-server docs/device-protocol.md, Push): which challenge, for which enrolled user. */
data class LoginPush(val challengeId: String, val userId: String)

/** The login push [data] names; any other field is ignored. Null without a valid challenge and user ID. */
fun parsePush(data: Map<String, String>): LoginPush? {
    val challengeId = data["challenge_id"]?.takeIf { CHALLENGE_ID.matches(it) } ?: return null
    val userId = data["user_id"]?.takeIf { USER_ID.matches(it) } ?: return null
    return LoginPush(challengeId, userId)
}

data class OwnedChallenge(val account: Account, val challenge: Challenge)

/** The one account with [push]'s user ID; null if none or several have it. */
fun pushedAccount(push: LoginPush, accounts: List<Account>): Account? = accounts.singleOrNull { it.userId == push.userId }

/**
 * The challenge [push] names, fetched from the server of the one account with its user ID,
 * and no other. Null, without a request, unless exactly one account has that user ID.
 */
fun pushedChallenge(push: LoginPush, accounts: List<Account>, approvals: (Account) -> Approvals): OwnedChallenge? {
    val account = pushedAccount(push, accounts) ?: return null
    return (approvals(account).open(push.challengeId) as? PollUpdate.Show)?.let { OwnedChallenge(account, it.challenge) }
}

/** Why login notifications can't be shown. */
enum class NotificationsOff { APP, CHANNEL }

/**
 * Whether login notifications can be shown: [appEnabled] is false when the app's
 * notifications are off or their permission is denied; [channelImportance] is the logins
 * channel's, null before it exists.
 */
fun notificationsOff(appEnabled: Boolean, channelImportance: Int?): NotificationsOff? = when {
    !appEnabled -> NotificationsOff.APP
    channelImportance == NotificationManager.IMPORTANCE_NONE -> NotificationsOff.CHANNEL
    else -> null
}

/** What to do with a push. */
sealed interface PushAction {
    data class Malformed(val keys: Set<String>) : PushAction
    data class NoAccount(val userId: String, val matches: Int) : PushAction

    /** For an account removed here whose server still pushes: no notification; ask the server again to remove it. */
    data class RetryRemoval(val removals: List<PendingRemoval>) : PushAction
    data class Off(val reason: NotificationsOff, val account: Account, val challengeId: String) : PushAction
    data class Notify(val account: Account, val challengeId: String) : PushAction
}

/**
 * What to do with a push of [data], without a request to any server: the notification
 * names nothing the server would say, and the app asks for the challenge once opened.
 */
fun pushAction(data: Map<String, String>, accounts: List<Account>, pending: List<PendingRemoval>, off: NotificationsOff?): PushAction {
    val push = parsePush(data) ?: return PushAction.Malformed(data.keys)
    val account = pushedAccount(push, accounts)
        ?: return pending.filter { it.userId == push.userId }.takeIf { it.isNotEmpty() }?.let { PushAction.RetryRemoval(it) }
            ?: PushAction.NoAccount(push.userId, accounts.count { it.userId == push.userId })
    return off?.let { PushAction.Off(it, account, push.challengeId) } ?: PushAction.Notify(account, push.challengeId)
}

/**
 * Starts FCM registration with [register], which reports its failure or null, and sends the
 * FID with [sendFid] only once it succeeded; [failed] gets the reason it didn't.
 */
fun registerThenSendFid(register: (done: (Exception?) -> Unit) -> Unit, sendFid: () -> Unit, failed: (Exception) -> Unit) =
    register { error -> if (error == null) sendFid() else failed(error) }

/**
 * Sends [fid] to every account's server, each request on [executor]; [report] gets what
 * each said. One account's failure, such as a lost device_key, doesn't stop the rest.
 */
fun sendFidToAll(fid: String, accounts: List<Account>, approvals: (Account) -> Approvals, executor: Executor, report: (Account, String) -> Unit) =
    accounts.forEach {
        executor.execute {
            val result = try {
                approvals(it).sendFid(fid).toString()
            } catch (e: Exception) {
                "not sent: ${e.message ?: e.javaClass.simpleName}"
            }
            report(it, result)
        }
    }
