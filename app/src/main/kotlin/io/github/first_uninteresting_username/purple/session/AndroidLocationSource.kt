package io.github.first_uninteresting_username.purple.session

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import io.github.first_uninteresting_username.purple.core.tools.location.LocationFix
import io.github.first_uninteresting_username.purple.core.tools.location.LocationReading
import io.github.first_uninteresting_username.purple.core.tools.location.LocationSource
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone's location from Android's LocationManager (PLAN.md "Location"): no Google Play
 * services. Precision is whatever the user granted in Android's dialog (precise or approximate).
 * Every way it can fail becomes a sentence the model can pass on.
 */
class AndroidLocationSource(
    private val context: Context,
    private val locked: () -> Boolean,
    private val ensurePermissions: suspend (Array<String>) -> Boolean,
) : LocationSource {
    private val manager = context.getSystemService(LocationManager::class.java)

    override suspend fun current(): LocationReading {
        if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            if (locked()) return unavailable("Purple doesn't have location permission yet; the user needs to unlock the phone and allow it.")
            // Android's dialog offers precise or approximate; whichever the user picks is kept.
            ensurePermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                return unavailable("The user hasn't allowed Purple to use location. It can be allowed in Android's settings: Apps → Purple → Permissions → Location.")
            }
        }
        val precise = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!manager.isLocationEnabled) return unavailable("Location is turned off on the phone (Settings → Location).")

        val candidates = if (precise) listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        else listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val providers = candidates.filter { runCatching { manager.hasProvider(it) && manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            return unavailable(
                if (precise) "No location source is on (GPS and network location are off or missing)."
                else "Purple only has approximate location and this phone has no network location source; " +
                    "allowing precise location for Purple, or turning on network location in Settings → Location, fixes it.",
            )
        }

        return try {
            val recent = lastKnown(providers)
            val fix = recent?.takeIf { ageMs(it) < FRESH_MS }
                ?: fresh(providers)
                ?: recent?.takeIf { ageMs(it) < STALE_MS }
                ?: return unavailable("The phone couldn't get a location fix in time (no GPS signal indoors?).")
            LocationReading.Found(
                LocationFix(
                    latitude = fix.latitude,
                    longitude = fix.longitude,
                    accuracyMeters = if (fix.hasAccuracy()) fix.accuracy.toDouble() else null,
                    timeMillis = System.currentTimeMillis() - ageMs(fix),
                    precise = precise,
                ),
            )
        } catch (_: SecurityException) {
            unavailable("Android refused Purple's location request (permission revoked?).")
        }
    }

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun unavailable(message: String) = LocationReading.Unavailable(message)

    private fun ageMs(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000

    // Permission is checked in current() before these run, and SecurityException is caught there.
    @SuppressLint("MissingPermission")
    private fun lastKnown(providers: List<String>): Location? =
        providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.minByOrNull(::ageMs)

    /** A new fix from the first provider that gives one, within [FIX_TIMEOUT_MS] in total. */
    private suspend fun fresh(providers: List<String>): Location? = withTimeoutOrNull(FIX_TIMEOUT_MS) {
        for (p in providers) {
            current(p)?.let { return@withTimeoutOrNull it }
        }
        null
    }

    // Permission is checked in current() before these run, and SecurityException is caught there.
    @SuppressLint("MissingPermission")
    private suspend fun current(provider: String): Location? = suspendCancellableCoroutine { cont ->
        val cancel = CancellationSignal()
        cont.invokeOnCancellation { cancel.cancel() }
        manager.getCurrentLocation(provider, cancel, context.mainExecutor) { loc -> if (cont.isActive) cont.resume(loc) }
    }

    private companion object {
        const val FRESH_MS = 60_000L
        const val STALE_MS = 30 * 60_000L
        const val FIX_TIMEOUT_MS = 20_000L
    }
}
