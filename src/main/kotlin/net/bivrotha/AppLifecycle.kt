package net.bivrotha

/**
 * App lifecycle events without an Android dependency: `app_opened` (`cold` the first time, then
 * on every return to foreground) and `app_backgrounded` plus a flush. On Android wire it to the
 * process lifecycle:
 *
 * ```
 * val life = AppLifecycle(bivrotha)
 * ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
 *     override fun onStart(owner: LifecycleOwner) = life.onForeground()
 *     override fun onStop(owner: LifecycleOwner) = life.onBackground()
 * })
 * ```
 */
class AppLifecycle(private val client: Bivrotha) {
    private var started = false
    private var foreground = false

    @Synchronized
    fun onForeground() {
        if (foreground) return
        foreground = true
        client.appOpened(cold = !started)
        started = true
    }

    @Synchronized
    fun onBackground() {
        if (!foreground) return
        foreground = false
        client.appBackgrounded()
    }
}
