package looksee.angelll.com.viewmodels

import android.util.Base64
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplifyframework.auth.cognito.AWSCognitoAuthSession
import com.amplifyframework.auth.options.AuthFetchSessionOptions
import com.amplifyframework.kotlin.core.Amplify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class UserTier {
    GUEST, AUTHENTICATED, BUSINESS
}

class AuthState : ViewModel() {

    private val _tier = MutableStateFlow(UserTier.GUEST)
    val tier: StateFlow<UserTier> = _tier.asStateFlow()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _didSignOut = MutableStateFlow(false)
    val didSignOut: StateFlow<Boolean> = _didSignOut.asStateFlow()

    fun resolveTier(hasActiveSubscription: Boolean = false) {
        viewModelScope.launch {
            resolveTierSync(hasActiveSubscription)
        }
    }

    suspend fun resolveTierSync(hasActiveSubscription: Boolean = false) {
        try {
            val session = Amplify.Auth.fetchAuthSession()

            if (!session.isSignedIn) {
                _tier.value = UserTier.GUEST
                Log.i("AuthState", "resolveTier -> GUEST (not signed in)")
                return
            }

            // Force refresh to get latest Cognito groups (non-fatal if offline)
            val refreshedSession = try {
                val options = AuthFetchSessionOptions.builder().forceRefresh(true).build()
                Amplify.Auth.fetchAuthSession(options)
            } catch (e: Exception) {
                Log.w("AuthState", "forceRefresh failed, using cached session: ${e.message}")
                session
            }

            // 1. Check JWT cognito:groups claim (standard Cognito User Pool group)
            val inCognitoBusinessGroup = hasBusinessGroupInJwt(refreshedSession)

            // 2. Check legacy custom:group attribute
            val inCustomGroupAttr = try {
                val attributes = Amplify.Auth.fetchUserAttributes()
                attributes.any {
                    it.key.keyString == "custom:group" &&
                            it.value.equals("business-users", ignoreCase = true)
                }
            } catch (e: Exception) {
                Log.w("AuthState", "fetchUserAttributes failed: ${e.message}")
                false
            }

            val isBusiness = hasActiveSubscription || inCognitoBusinessGroup || inCustomGroupAttr
            _tier.value = if (isBusiness) UserTier.BUSINESS else UserTier.AUTHENTICATED

            Log.i(
                "AuthState",
                "resolveTier -> ${_tier.value} (sub=$hasActiveSubscription, jwtGroup=$inCognitoBusinessGroup, customAttr=$inCustomGroupAttr)"
            )
        } catch (e: Exception) {
            Log.e("AuthState", "❌ resolveTier failed: $e")
            _tier.value = if (hasActiveSubscription) UserTier.BUSINESS else UserTier.AUTHENTICATED
        } finally {
            _isReady.value = true
        }
    }

    private fun hasBusinessGroupInJwt(session: com.amplifyframework.auth.AuthSession): Boolean {
        val cognitoSession = session as? AWSCognitoAuthSession ?: return false
        val tokens = cognitoSession.userPoolTokensResult.value ?: return false
        val candidateTokens = listOfNotNull(tokens.idToken, tokens.accessToken)

        for (jwt in candidateTokens) {
            try {
                val parts = jwt.split(".")
                if (parts.size < 2) continue
                val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                val payload = JSONObject(String(payloadBytes))
                val groups = payload.optJSONArray("cognito:groups") ?: continue
                for (i in 0 until groups.length()) {
                    if (groups.optString(i).equals("business-users", ignoreCase = true)) {
                        return true
                    }
                }
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun consumeSignOut() {
        _didSignOut.value = false
    }

    fun signOut(skipAmplifySignOut: Boolean = false) {
        viewModelScope.launch {
            if (!skipAmplifySignOut) {
                try {
                    Amplify.Auth.signOut()
                } catch (e: Exception) {
                    Log.e("AuthState", "❌ AuthState signOut failed: $e")
                }
            }
            _tier.value = UserTier.GUEST
            _isReady.value = true
            _didSignOut.value = true
        }
    }
}