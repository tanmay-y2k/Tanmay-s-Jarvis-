package com.example.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.example.nlp.FuzzyMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Represents an installed launchable Android application discovered via PackageManager.
 */
data class InstalledApp(
    val label: String,
    val packageName: String,
    val aliases: List<String> = emptyList()
)

sealed class AppLaunchLookupResult {
    data class ExactMatch(val app: InstalledApp) : AppLaunchLookupResult()
    data class Ambiguous(val options: List<InstalledApp>) : AppLaunchLookupResult()
    data object NotFound : AppLaunchLookupResult()
}

/**
 * Smart Application Launcher using Android's official PackageManager + <queries> launcher filter.
 *
 * - Maps spoken English & Hinglish app names (including pronunciation variants) to real package names.
 * - Supports multi-app disambiguation when multiple installed apps match.
 * - Dynamically refreshes the cached app list whenever apps are installed or removed.
 */
class AppLauncherManager(private val context: Context) {

    private val _installedApps = MutableStateFlow<List<InstalledApp>>(emptyList())
    val installedApps: StateFlow<List<InstalledApp>> = _installedApps.asStateFlow()

    // Popular Indian & global app pronunciation aliases mapped to keywords / package substrings
    private val aliasMap: Map<String, List<String>> = mapOf(
        "whatsapp" to listOf("whats app", "watsapp", "wa", "whatsapp messenger"),
        "youtube" to listOf("u tube", "you tube", "yt"),
        "instagram" to listOf("insta", "ig"),
        "chrome" to listOf("google chrome", "browser"),
        "calculator" to listOf("calc", "calci", "hisab"),
        "camera" to listOf("cam", "photo", "selfie"),
        "settings" to listOf("setting", "phone settings"),
        "phone" to listOf("dialer", "call", "keypad"),
        "messages" to listOf("sms", "messaging", "text"),
        "contacts" to listOf("contact", "phonebook"),
        "maps" to listOf("google maps", "map", "navigation"),
        "gmail" to listOf("mail", "email"),
        "play store" to listOf("google play", "playstore", "store"),
        "google pay" to listOf("gpay", "tez"),
        "phonepe" to listOf("phone pe", "phone pay"),
        "paytm" to listOf("pay tm"),
        "spotify" to listOf("music"),
        "gallery" to listOf("photos", "google photos", "album"),
        "clock" to listOf("alarm", "timer", "stopwatch"),
        "files" to listOf("file manager", "my files")
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_PACKAGE_ADDED ||
                action == Intent.ACTION_PACKAGE_REMOVED ||
                action == Intent.ACTION_PACKAGE_REPLACED
            ) {
                ioScope.launch { runCatching { refreshInstalledAppsSync() } }
            }
        }
    }

    init {
        // Load installed apps off the Main thread so cold start stays snappy on Snapdragon 435
        ioScope.launch { runCatching { refreshInstalledAppsSync() } }
        registerPackageWatcher()
    }

    fun trimCache() {
        // Release cached app list under severe memory pressure; findMatchingApp reloads lazily if needed
        _installedApps.value = emptyList()
    }

    private fun registerPackageWatcher() {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(packageChangeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(packageChangeReceiver, filter)
            }
        }.onFailure { err ->
            Log.w(TAG, "Could not register package change watcher", err)
        }
    }

    /**
     * Queries all launchable apps on device via PackageManager.
     */
    fun refreshInstalledAppsSync(): List<InstalledApp> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }
        }.getOrDefault(emptyList())

        val seenPackages = mutableSetOf<String>()
        val apps = resolveInfos.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (!seenPackages.add(pkg)) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isEmpty()) return@mapNotNull null

            val lowerLabel = label.lowercase()
            val extraAliases = buildList {
                aliasMap.forEach { (canonical, variants) ->
                    if (lowerLabel.contains(canonical) || pkg.lowercase().contains(canonical.replace(" ", ""))) {
                        add(canonical)
                        addAll(variants)
                    }
                }
            }
            InstalledApp(label = label, packageName = pkg, aliases = extraAliases.distinct())
        }.sortedBy { it.label.lowercase() }

        _installedApps.value = apps
        return apps
    }

    suspend fun refreshInstalledApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        refreshInstalledAppsSync()
    }

    /**
     * Matches a spoken app query against installed launchable apps using exact match,
     * Indian/English aliases, and normalized fuzzy similarity.
     */
    suspend fun findMatchingApp(query: String): AppLaunchLookupResult = withContext(Dispatchers.Default) {
        val apps = _installedApps.value.ifEmpty { refreshInstalledAppsSync() }
        val normQuery = FuzzyMatcher.normalize(query)
        if (normQuery.isEmpty() || apps.isEmpty()) return@withContext AppLaunchLookupResult.NotFound

        // Score each app by its best score across its display label and all known aliases
        val scored = apps.mapNotNull { app ->
            val candidates = listOf(app.label) + app.aliases
            val bestScore = candidates.maxOf { candidate ->
                FuzzyMatcher.similarity(normQuery, candidate)
            }
            if (bestScore >= 0.64) app to bestScore else null
        }.sortedByDescending { it.second }

        if (scored.isEmpty()) return@withContext AppLaunchLookupResult.NotFound

        val top = scored.first()
        if (top.second >= 0.94) {
            // Check if there is an exact tie (e.g., dual WhatsApp / two cameras)
            val nearTies = scored.take(3).filter { it.second >= top.second - 0.03 }
            if (nearTies.size > 1) {
                return@withContext AppLaunchLookupResult.Ambiguous(nearTies.map { it.first })
            }
            return@withContext AppLaunchLookupResult.ExactMatch(top.first)
        }

        val closeMatches = scored.take(3).filter { it.second >= top.second - 0.10 }
        return@withContext if (closeMatches.size > 1) {
            AppLaunchLookupResult.Ambiguous(closeMatches.map { it.first })
        } else {
            AppLaunchLookupResult.ExactMatch(top.first)
        }
    }

    /**
     * Launches an installed application safely via PackageManager.getLaunchIntentForPackage.
     */
    fun launchPackage(packageName: String): Boolean {
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return false
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch app $packageName", e)
            false
        }
    }

    companion object {
        private const val TAG = "AppLauncherManager"
    }
}
