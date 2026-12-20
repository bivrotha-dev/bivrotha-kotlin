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
 *
 * With `lifecycle-process` on the classpath [Bivrotha] does this itself (option `autoLifecycle`);
 * creating an [AppLifecycle] yourself switches the automatic one off, and the cold `app_opened` is
 * sent once per client either way.
 */
class AppLifecycle(private val client: Bivrotha) {
    private var foreground = false
    @Volatile internal var off = false

    init { client.supersedeAuto(this) }

    @Synchronized
    fun onForeground() {
        if (off || foreground) return
        foreground = true
        client.appOpened(cold = client.takeCold())
    }

    @Synchronized
    fun onBackground() {
        if (off || !foreground) return
        foreground = false
        client.appBackgrounded()
    }
}
