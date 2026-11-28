package app.frict.android

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Polls each saved account on its own loop on [executor], so a slow server delays only
 * its own accounts. Each loop waits the interval its server set, hands every result to
 * [onPoll] as it arrives, and ends when its account is gone or on [stop].
 */
class Poller(
    private val executor: ScheduledExecutorService,
    private val accounts: () -> List<Account>,
    private val approvals: (Account) -> Approvals,
    private val shownId: (Account) -> String?,
    private val onPoll: (Account, Poll) -> Unit,
) {
    private val generation = AtomicInteger()

    /** The generation each running loop belongs to, by device_key alias. */
    private val running = ConcurrentHashMap<String, Int>()

    /** Starts a loop for every saved account that has none running. */
    fun start() = executor.execute {
        val current = generation.get()
        for (account in accounts()) {
            val id = account.keys.device
            if (running.put(id, current) != current) executor.execute { loop(id, current) }
        }
    }

    /** Ends every loop after its request in flight, if any. */
    fun stop() {
        generation.incrementAndGet()
    }

    private fun loop(id: String, loopGeneration: Int) {
        val account = accounts().find { it.keys.device == id }
        if (loopGeneration != generation.get() || account == null) {
            running.remove(id, loopGeneration)
            return
        }
        val poll = try {
            approvals(account).poll(shownId(account))
        } catch (e: Exception) {
            Poll(PollUpdate.Failed(e.message ?: e.javaClass.simpleName), DEFAULT_POLL_SECONDS)
        }
        onPoll(account, poll)
        executor.schedule({ loop(id, loopGeneration) }, poll.nextSeconds, TimeUnit.SECONDS)
    }
}
