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
        return prefs.getString("${DISPLAY_NAME_PREFIX}${trimmed}", null)
    }

    fun setDisplayName(id: String, displayName: String) {
        val trimmed = id.trim()
        val nameTrimmed = displayName.trim()
        if (trimmed.isEmpty() || nameTrimmed.isEmpty()) return
        scope.launch {
            prefs.edit().putString("${DISPLAY_NAME_PREFIX}${trimmed}", nameTrimmed).apply()
        }
    }

    @Synchronized
    fun getCoordinates(id: String): Pair<Double, Double>? {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        val lat = prefs.getFloat("${LAT_PREFIX}${trimmed}", Float.NaN)
        val lon = prefs.getFloat("${LON_PREFIX}${trimmed}", Float.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        return Pair(lat.toDouble(), lon.toDouble())
    }

    fun setCoordinates(id: String, latitude: Double, longitude: Double) {
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            prefs.edit()
                .putFloat("${LAT_PREFIX}${trimmed}", latitude.toFloat())
                .putFloat("${LON_PREFIX}${trimmed}", longitude.toFloat())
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

        @Volatile
        private var INSTANCE: SuppressionCache? = null

        fun shared(context: Context): SuppressionCache {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SuppressionCache(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
