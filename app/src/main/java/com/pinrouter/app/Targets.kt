package com.pinrouter.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.annotation.StringRes

data class NavTarget(
    val id: String,
    val label: String,
    val packageName: String?
)

/**
 * Catalog of supported nav apps. Each installed entry becomes a normal pin-card button.
 * Add future apps here.
 */
private data class NavAppSpec(
    val id: String,
    @StringRes val labelRes: Int,
    val packageCandidates: List<String>,
    val launch: (Context, String, String, String, String, String, Prefs) -> Unit
)

object Targets {
    const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
    const val PKG_YANDEX_NAVI = "ru.yandex.yandexnavi"
    const val PKG_YANDEX_NAVI_AUTO = "ru.yandex.yandexnavi.auto"
    const val PKG_YANDEX_MAPS = "ru.yandex.yandexmaps"
    const val PKG_RADARBOT = "com.vialsoft.radarbot_free"

    /** Packages allowed in the Radarbot picker (must stay in sync with manifest `<queries>`). */
    val RADARBOT_PACKAGE_CANDIDATES: List<String> = listOf(PKG_RADARBOT)

    private val catalog: List<NavAppSpec> = listOf(
        NavAppSpec(
            id = "gmaps",
            labelRes = R.string.target_google_maps,
            packageCandidates = listOf(PKG_GOOGLE_MAPS),
            launch = { ctx, pkg, lat, lon, label, enc, prefs ->
                launchGoogleMaps(ctx, pkg, lat, lon, label, enc, prefs.mapsPreviewMode)
            }
        ),
        NavAppSpec(
            id = "ynavi",
            labelRes = R.string.target_yandex_navigator,
            packageCandidates = listOf(PKG_YANDEX_NAVI_AUTO, PKG_YANDEX_NAVI),
            launch = { ctx, pkg, lat, lon, label, enc, _ ->
                launchYandexNavi(ctx, lat, lon, label, enc, pkg)
            }
        ),
        NavAppSpec(
            id = "ymaps",
            labelRes = R.string.target_yandex_maps,
            packageCandidates = listOf(PKG_YANDEX_MAPS),
            launch = { ctx, pkg, lat, lon, label, enc, _ ->
                launchYandexMaps(ctx, pkg, lat, lon, label, enc)
            }
        ),
        NavAppSpec(
            id = "radarbot",
            labelRes = R.string.target_radarbot,
            packageCandidates = listOf(PKG_RADARBOT),
            launch = { ctx, pkg, lat, lon, _, enc, _ ->
                launchGeoOrOpen(ctx, pkg, lat, lon, enc)
            }
        )
    )

    fun installedTargets(context: Context, prefs: Prefs = Prefs(context)): List<NavTarget> {
        val out = mutableListOf<NavTarget>()
        val seenIds = mutableSetOf<String>()
        for (spec in catalog) {
            val pkgs = resolvePackages(spec, prefs)
            val pkg = pkgs.firstOrNull { isInstalled(context, it) } ?: continue
            val label = when {
                spec.id == "ynavi" && pkg == PKG_YANDEX_NAVI ->
                    context.getString(R.string.target_yandex_navigator)
                else -> context.getString(spec.labelRes)
            }
            if (!seenIds.add(spec.id)) continue
            if (out.any { it.label == label }) continue
            out += NavTarget(spec.id, label, pkg)
        }
        return out
    }

    fun isInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun resolveRadarbotPackage(prefs: Prefs): String {
        val configured = prefs.radarbotPackage.trim()
        return configured.ifBlank { PKG_RADARBOT }
    }

    private fun resolvePackages(spec: NavAppSpec, prefs: Prefs): List<String> {
        if (spec.id == "radarbot") {
            val configured = resolveRadarbotPackage(prefs)
            return listOf(configured) + spec.packageCandidates.filter { it != configured }
        }
        return spec.packageCandidates
    }

    fun launch(
        context: Context,
        targetId: String,
        pin: ParsedPin,
        prefs: Prefs
    ) {
        val lat = Parser.formatCoordString(pin.lat)
        val lon = Parser.formatCoordString(pin.lon)
        val label = pin.label.ifBlank { context.getString(R.string.shared_pin) }
        val encodedLabel = Uri.encode(label)
        val spec = catalog.find { it.id == targetId } ?: return
        val pkg = resolvePackages(spec, prefs).firstOrNull { isInstalled(context, it) }
            ?: spec.packageCandidates.firstOrNull()
            ?: return
        spec.launch(context, pkg, lat, lon, label, encodedLabel, prefs)
    }

    private fun launchPackage(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        try {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            }
        } catch (_: Exception) {
        }
    }

    private fun launchGoogleMaps(
        context: Context,
        packageName: String,
        lat: String,
        lon: String,
        label: String,
        encodedLabel: String,
        preview: Boolean
    ) {
        if (preview) {
            val geo = Uri.parse("geo:0,0?q=$lat,$lon($encodedLabel)")
            tryLaunch(context, Intent(Intent.ACTION_VIEW, geo).setPackage(packageName)) ||
                tryLaunch(context, Intent(Intent.ACTION_VIEW, geo))
            return
        }
        val nav = Uri.parse("google.navigation:q=$lat,$lon")
        tryLaunch(context, Intent(Intent.ACTION_VIEW, nav).setPackage(packageName)) ||
            tryLaunch(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$lat,$lon($encodedLabel)")).setPackage(packageName)) ||
            tryLaunch(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($encodedLabel)")))
    }

    private fun launchYandexNavi(
        context: Context,
        lat: String,
        lon: String,
        label: String,
        encodedLabel: String,
        packageName: String
    ) {
        val navi = Uri.parse("yandexnavi://build_route_on_map?lat_to=$lat&lon_to=$lon")
        tryLaunch(context, Intent(Intent.ACTION_VIEW, navi).setPackage(packageName)) ||
            tryLaunch(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($encodedLabel)")).setPackage(packageName)) ||
            tryLaunch(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($encodedLabel)")))
    }

    private fun launchYandexMaps(
        context: Context,
        packageName: String,
        lat: String,
        lon: String,
        label: String,
        encodedLabel: String
    ) {
        val geo = Uri.parse("geo:$lat,$lon?q=$lat,$lon($encodedLabel)")
        tryLaunch(context, Intent(Intent.ACTION_VIEW, geo).setPackage(packageName)) ||
            tryLaunch(context, Intent(Intent.ACTION_VIEW, geo))
    }

    private fun launchGeoOrOpen(
        context: Context,
        packageName: String,
        lat: String,
        lon: String,
        encodedLabel: String
    ) {
        val geo = Uri.parse("geo:$lat,$lon?q=$lat,$lon($encodedLabel)")
        tryLaunch(context, Intent(Intent.ACTION_VIEW, geo).setPackage(packageName)) ||
            run {
                launchPackage(context, packageName)
                true
            }
    }

    private fun tryLaunch(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun placeSearchUri(label: String): Uri {
        val q = Uri.encode(label.ifBlank { "Shared pin" })
        return Uri.parse("geo:0,0?q=$q")
    }
}
