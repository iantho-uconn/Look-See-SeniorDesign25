package looksee.angelll.com.models

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SuppressionCache private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("LookSeeSuppressionPrefs", Context.MODE_PRIVATE)

    private var inactiveIds = mutableSetOf<String>()
    private var hiddenMapIds = mutableSetOf<String>()
    private var locallyModifiedIds = mutableSetOf<String>()
    private val displayNames = mutableMapOf<String, String>()
    private val coordinates = mutableMapOf<String, Pair<Double, Double>>()

    private val scope = CoroutineScope(Dispatchers.IO)

    init {
        inactiveIds.addAll(prefs.getStringSet(INACTIVE_KEY, emptySet()) ?: emptySet())
        hiddenMapIds.addAll(prefs.getStringSet(HIDDEN_KEY, emptySet()) ?: emptySet())
        locallyModifiedIds.addAll(prefs.getStringSet(MODIFIED_KEY, emptySet()) ?: emptySet())
    }

    @Synchronized
    fun isInactive(id: String): Boolean {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return false
        return inactiveIds.contains(trimmed)
    }

    @Synchronized
    fun isHidden(id: String): Boolean {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return false
        return hiddenMapIds.contains(trimmed)
    }

    @Synchronized
    fun isLocallyModified(id: String): Boolean {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return false
        return locallyModifiedIds.contains(trimmed)
    }

    @Synchronized
    fun update(inactive: Set<String>, hidden: Set<String>, modified: Set<String>) {
        inactiveIds.clear()
        inactiveIds.addAll(inactive)

        hiddenMapIds.clear()
        hiddenMapIds.addAll(hidden)

        locallyModifiedIds.clear()
        locallyModifiedIds.addAll(modified)

        val inactiveCopy = inactiveIds.toSet()
        val hiddenCopy = hiddenMapIds.toSet()
        val modifiedCopy = locallyModifiedIds.toSet()

        scope.launch {
            prefs.edit().apply {
                putStringSet(INACTIVE_KEY, inactiveCopy)
                putStringSet(HIDDEN_KEY, hiddenCopy)
                putStringSet(MODIFIED_KEY, modifiedCopy)
                apply()
            }
        }
    }

    @Synchronized
    fun getInitialInactive(): Set<String> = inactiveIds.toSet()

    @Synchronized
    fun getInitialHidden(): Set<String> = hiddenMapIds.toSet()

    @Synchronized
    fun getInitialModified(): Set<String> = locallyModifiedIds.toSet()

    @Synchronized
    fun getDisplayName(id: String): String? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        displayNames[trimmed]?.let { return it }
        val saved = prefs.getString("${DISPLAY_NAME_PREFIX}${trimmed}", null)?.trim()?.takeIf { it.isNotEmpty() }
        if (saved != null) {
            displayNames[trimmed] = saved
        }
        return saved
    }

    @Synchronized
    fun setDisplayName(id: String, displayName: String) {
        val trimmed = id.trim()
        val nameTrimmed = displayName.trim()
        if (trimmed.isEmpty() || nameTrimmed.isEmpty()) return
        displayNames[trimmed] = nameTrimmed
        scope.launch {
            prefs.edit().putString("${DISPLAY_NAME_PREFIX}${trimmed}", nameTrimmed).apply()
        }
    }

    @Synchronized
    fun getCoordinates(id: String): Pair<Double, Double>? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        coordinates[trimmed]?.let { return it }

        val latBitsKey = "${LAT_BITS_PREFIX}${trimmed}"
        val lonBitsKey = "${LON_BITS_PREFIX}${trimmed}"
        if (prefs.contains(latBitsKey) && prefs.contains(lonBitsKey)) {
            val lat = Double.fromBits(prefs.getLong(latBitsKey, 0L))
            val lon = Double.fromBits(prefs.getLong(lonBitsKey, 0L))
            if (lat.isFinite() && lon.isFinite()) {
                val pair = Pair(lat, lon)
                coordinates[trimmed] = pair
                return pair
            }
        }

        // Legacy Float fallback
        val lat = prefs.getFloat("${LAT_PREFIX}${trimmed}", Float.NaN)
        val lon = prefs.getFloat("${LON_PREFIX}${trimmed}", Float.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        val pair = Pair(lat.toDouble(), lon.toDouble())
        coordinates[trimmed] = pair
        return pair
    }

    @Synchronized
    fun setCoordinates(id: String, latitude: Double, longitude: Double) {
        val trimmed = id.trim()
        if (trimmed.isEmpty() || !latitude.isFinite() || !longitude.isFinite()) return
        coordinates[trimmed] = Pair(latitude, longitude)
        scope.launch {
            prefs.edit()
                .putLong("${LAT_BITS_PREFIX}${trimmed}", latitude.toRawBits())
                .putLong("${LON_BITS_PREFIX}${trimmed}", longitude.toRawBits())
                .remove("${LAT_PREFIX}${trimmed}")
                .remove("${LON_PREFIX}${trimmed}")
                .apply()
        }
    }

    companion object {
        private const val INACTIVE_KEY = "looksee_inactive_landmark_ids"
        private const val HIDDEN_KEY = "looksee_hidden_map_landmark_ids"
        private const val MODIFIED_KEY = "looksee_locally_modified_landmark_ids"
        private const val DISPLAY_NAME_PREFIX = "looksee_display_name_"
        private const val LAT_PREFIX = "looksee_lat_"
        private const val LON_PREFIX = "looksee_lon_"
        private const val LAT_BITS_PREFIX = "looksee_lat_bits_"
        private const val LON_BITS_PREFIX = "looksee_lon_bits_"

        @Volatile
        private var INSTANCE: SuppressionCache? = null

        fun shared(context: Context): SuppressionCache {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SuppressionCache(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}