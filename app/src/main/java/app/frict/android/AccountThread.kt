package app.frict.android

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/** Most requests in flight at once from polls and FID updates. */
private const val NETWORK_THREADS = 16

/** One thread for writes to the saved accounts and to Keystore, so no two run at once. */
val accountThread: ExecutorService = Executors.newSingleThreadExecutor()

/** Polls and FID updates. */
val networkThreads: ScheduledExecutorService = Executors.newScheduledThreadPool(NETWORK_THREADS)

/** Requests the user waits on, such as answers, which never queue behind polls. */
val requestThreads: ExecutorService = Executors.newCachedThreadPool()

fun approvals(account: Account) = Approvals(
    account = account,
    api = DeviceApi("https://${account.host}"),
    deviceSigner = keystoreSigner(account.keys.device),
    unixSeconds = { System.currentTimeMillis() / 1000 },
)

/** Asks [removal]'s server to remove its enrollment, signed with its device_key. Blocks. */
fun tellRemoved(removal: PendingRemoval) = removeEnrollment(
    api = DeviceApi("https://${removal.host}"),
    userId = removal.userId,
    deviceSigner = keystoreSigner(removal.deviceKey),
    unixSeconds = { System.currentTimeMillis() / 1000 },
)
