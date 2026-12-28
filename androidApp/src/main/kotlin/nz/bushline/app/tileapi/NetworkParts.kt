package nz.bushline.app.tileapi

/**
 * Puts together what Android says of the default network, a callback at a time: that there is one, what it can do, and
 * whether this app may use it. Android keeps an app out of sight from the network, also for the first moments of a
 * process that another app has started. Asked for anything then, a good network looks broken, so nothing is told of a
 * network before all three are known.
 */
internal class NetworkParts<N : Any, C : Any>(
    /** The active network at the start. Android names none that is blocked. */
    start: N?,
    private val tell: (network: N, can: C, blocked: Boolean) -> Unit,
) {
    private var current = start
    private var can: C? = null
    private var blocked: Boolean? = false

    @Synchronized fun available(network: N) {
        if (network == current) return
        current = network
        can = null
        blocked = null
    }

    @Synchronized fun capabilities(network: N, now: C) {
        if (network != current) return
        can = now
        told()
    }

    @Synchronized fun blocked(network: N, now: Boolean) {
        if (network != current || blocked == now) return
        blocked = now
        told()
    }

    /** Whether that was the default network. */
    @Synchronized fun lost(network: N): Boolean {
        if (network != current) return false
        current = null
        can = null
        return true
    }

    private fun told() {
        tell(current ?: return, can ?: return, blocked ?: return)
    }
}
