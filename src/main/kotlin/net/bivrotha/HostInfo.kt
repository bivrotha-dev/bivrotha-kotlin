package net.bivrotha

/**
 * The typed app context an event carries (EV-21): `context.surface`, `app`, `os`, `device` and
 * `screen`. Only facts about the app and the device model, never an identifier: no advertising id,
 * serial, IMEI or account. Build one yourself, or let [detect] read what Android offers.
 */
data class HostInfo(
    /** web, ios, android, extension, desktop, server, tv or other. */
    val surface: String = "other",
    val osName: String? = null,
    val osVersion: String? = null,
    val deviceModel: String? = null,
    val deviceManufacturer: String? = null,
    /** mobile, tablet, desktop, tv, wearable, console or other. */
    val deviceType: String? = null,
    val appName: String? = null,
    val appVersion: String? = null,
    val appBuild: String? = null,
    /** The package name on Android. */
    val appNamespace: String? = null,
    /** Where the install came from: "store", "sideload", or the installer's package name. */
    val installSource: String? = null,
    val screenWidth: Int? = null,
    val screenHeight: Int? = null,
    val screenDensity: Double? = null,
) {
    /** The `context` fields this describes, ready to merge into an event's context. */
    internal fun contextFields(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val s = { v: String? -> v?.trim()?.takeIf { it.isNotEmpty() }?.take(128) }
        out["surface"] = surface
        val app = linkedMapOf("name" to s(appName), "version" to s(appVersion), "build" to s(appBuild),
            "namespace" to s(appNamespace), "installSource" to s(installSource)).filterValues { it != null }
        if (app.isNotEmpty()) out["app"] = app
        val os = linkedMapOf("name" to s(osName), "version" to s(osVersion)).filterValues { it != null }
        if (os.isNotEmpty()) out["os"] = os
        val device = linkedMapOf("model" to s(deviceModel), "manufacturer" to s(deviceManufacturer), "type" to s(deviceType))
            .filterValues { it != null }
        if (device.isNotEmpty()) out["device"] = device
        val screen = linkedMapOf<String, Any?>("width" to screenWidth?.takeIf { it > 0 },
            "height" to screenHeight?.takeIf { it > 0 }, "density" to screenDensity?.takeIf { it > 0 }).filterValues { it != null }
        if (screen.isNotEmpty()) out["screen"] = screen
        return out
    }

    companion object {
        /**
         * What the platform offers. On Android, `android.os.Build` gives the OS and device model; pass
         * the app's `Context` (as [context]) to add the app name, version, build, package, install
         * source and the screen size. Android is read by reflection, so this module needs no Android
         * dependency. Anywhere else (a plain JVM) the OS name and version are the only facts and the
         * surface is "other". Every read is best effort: a missing one is left out.
         */
        fun detect(context: Any? = null): HostInfo {
            val build = runCatching { Class.forName("android.os.Build") }.getOrNull()
                ?: return HostInfo(osName = System.getProperty("os.name"), osVersion = System.getProperty("os.version"))
            fun str(c: Class<*>, f: String) = runCatching { c.getField(f).get(null) as? String }.getOrNull()
            val release = runCatching { str(Class.forName("android.os.Build\$VERSION"), "RELEASE") }.getOrNull()
            var h = HostInfo(
                surface = "android", osName = "Android", osVersion = release,
                deviceModel = str(build, "MODEL"), deviceManufacturer = str(build, "MANUFACTURER"), deviceType = "mobile",
            )
            // no Context given: the running Application, so the app's version and build are known without one
            val ctxApp = context ?: runCatching {
                Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null)
            }.getOrNull() ?: return h
            runCatching {
                val ctx = Class.forName("android.content.Context")
                val pkg = ctx.getMethod("getPackageName").invoke(ctxApp) as String
                h = h.copy(appNamespace = pkg)
                val pm = ctx.getMethod("getPackageManager").invoke(ctxApp)
                val info = pm.javaClass.getMethod("getPackageInfo", String::class.java, Int::class.javaPrimitiveType).invoke(pm, pkg, 0)
                h = h.copy(
                    appVersion = info.javaClass.getField("versionName").get(info) as? String,
                    appBuild = runCatching { info.javaClass.getMethod("getLongVersionCode").invoke(info).toString() }
                        .getOrNull() ?: runCatching { info.javaClass.getField("versionCode").get(info).toString() }.getOrNull(),
                )
                val installer = runCatching { pm.javaClass.getMethod("getInstallerPackageName", String::class.java).invoke(pm, pkg) as? String }.getOrNull()
                h = h.copy(installSource = when (installer) { null -> "sideload"; "com.android.vending" -> "store"; else -> installer })
                val label = ctx.getMethod("getApplicationInfo").invoke(ctxApp)
                val name = pm.javaClass.getMethod("getApplicationLabel", label.javaClass).invoke(pm, label)
                h = h.copy(appName = name?.toString())
            }
            runCatching {
                val res = Class.forName("android.content.Context").getMethod("getResources").invoke(ctxApp)
                val dm = res.javaClass.getMethod("getDisplayMetrics").invoke(res)
                h = h.copy(
                    screenWidth = dm.javaClass.getField("widthPixels").getInt(dm),
                    screenHeight = dm.javaClass.getField("heightPixels").getInt(dm),
                    screenDensity = dm.javaClass.getField("density").getFloat(dm).toDouble(),
                )
                val conf = res.javaClass.getMethod("getConfiguration").invoke(res)
                if (conf.javaClass.getField("smallestScreenWidthDp").getInt(conf) >= 600) h = h.copy(deviceType = "tablet")
            }
            return h
        }
    }
}
