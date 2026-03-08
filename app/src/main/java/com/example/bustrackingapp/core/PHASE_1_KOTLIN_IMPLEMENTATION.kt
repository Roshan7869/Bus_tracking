/**
 * CEBO Mobile App — Enhanced User Preferences Repository
 * Phase 1: JWT Token Management with Expiry Tracking
 * 
 * Implements:
 * - Token storage with expiry timestamp
 * - Refresh token persistence
 * - Token validity checking
 */

package com.example.bustrackingapp.core.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * Enhanced UserPrefsRepository with token expiry management
 * CRITICAL FIX #3: JWT Token Expiry & Refresh
 */
interface UserPrefsRepository {
    // Existing
    val getToken: Flow<String>
    
    // NEW: Token expiry tracking
    val getRefreshToken: Flow<String>
    val getTokenExpiry: Flow<Long>  // Unix timestamp (milliseconds)
    val getUserRole: Flow<String>   // "driver" or "passenger"
    val getUserId: Flow<String>
    
    // Existing
    suspend fun saveToken(token: String)
    
    // NEW: Save with expiry information
    suspend fun saveToken(
        token: String,
        expiresInSeconds: Long = 3600  // Default: 1 hour
    )
    
    suspend fun saveRefreshToken(token: String)
    suspend fun saveUserRole(role: String)
    suspend fun saveUserId(userId: String)
    suspend fun clearTokens()
    
    // NEW: Query token validity
    suspend fun isTokenExpired(): Boolean
    suspend fun getTimeUntilExpiry(): Long  // milliseconds
}

---

/**
 * CEBO Mobile App — User Preferences Repository Implementation
 */

package com.example.bustrackingapp.core.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.bustrackingapp.core.domain.repository.UserPrefsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UserPrefsRepositoryImpl @Inject constructor(
    private val dataStore: DataStore<Preferences>
) : UserPrefsRepository {

    companion object {
        // Existing keys
        private val TOKEN_KEY = stringPreferencesKey("auth_token")
        
        // NEW: Token management keys
        private val REFRESH_TOKEN_KEY = stringPreferencesKey("refresh_token")
        private val TOKEN_EXPIRY_KEY = longPreferencesKey("token_expiry_ms")
        private val USER_ROLE_KEY = stringPreferencesKey("user_role")
        private val USER_ID_KEY = stringPreferencesKey("user_id")
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Reading from DataStore
    // ═══════════════════════════════════════════════════════════════════════

    override val getToken: Flow<String> = dataStore.data
        .map { it[TOKEN_KEY] ?: "" }

    override val getRefreshToken: Flow<String> = dataStore.data
        .map { it[REFRESH_TOKEN_KEY] ?: "" }

    override val getTokenExpiry: Flow<Long> = dataStore.data
        .map { it[TOKEN_EXPIRY_KEY] ?: 0L }

    override val getUserRole: Flow<String> = dataStore.data
        .map { it[USER_ROLE_KEY] ?: "" }

    override val getUserId: Flow<String> = dataStore.data
        .map { it[USER_ID_KEY] ?: "" }

    // ═══════════════════════════════════════════════════════════════════════
    // Writing to DataStore
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Save access token with expiry time
     * Called after login or token refresh
     */
    override suspend fun saveToken(token: String, expiresInSeconds: Long) {
        dataStore.edit { prefs ->
            prefs[TOKEN_KEY] = token
            // Calculate expiry time: current time + expiresInSeconds
            prefs[TOKEN_EXPIRY_KEY] = System.currentTimeMillis() + (expiresInSeconds * 1000L)
        }
    }

    /**
     * Save access token (without specifying expiry, defaults to 1 hour)
     */
    override suspend fun saveToken(token: String) {
        saveToken(token, expiresInSeconds = 3600L)  // 1 hour default
    }

    /**
     * Save refresh token for token renewal
     */
    override suspend fun saveRefreshToken(token: String) {
        dataStore.edit { prefs ->
            prefs[REFRESH_TOKEN_KEY] = token
        }
    }

    /**
     * Save user role for role-based navigation
     */
    override suspend fun saveUserRole(role: String) {
        dataStore.edit { prefs ->
            prefs[USER_ROLE_KEY] = role
        }
    }

    /**
     * Save user ID for reference
     */
    override suspend fun saveUserId(userId: String) {
        dataStore.edit { prefs ->
            prefs[USER_ID_KEY] = userId
        }
    }

    /**
     * Clear all tokens (logout)
     */
    override suspend fun clearTokens() {
        dataStore.edit { prefs ->
            prefs.remove(TOKEN_KEY)
            prefs.remove(REFRESH_TOKEN_KEY)
            prefs.remove(TOKEN_EXPIRY_KEY)
            prefs.remove(USER_ROLE_KEY)
            prefs.remove(USER_ID_KEY)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Token Validity Checking
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Check if current token is expired
     * Returns true if expiry time has passed
     */
    override suspend fun isTokenExpired(): Boolean {
        val expiryTime = dataStore.data
            .map { it[TOKEN_EXPIRY_KEY] ?: 0L }
            .map { it > 0L && System.currentTimeMillis() > it }
            .emit(false)  // If no expiry set, assume valid
        
        return expiryTime
    }

    /**
     * Get remaining time until token expires
     * Returns milliseconds until expiry, or 0 if already expired
     */
    override suspend fun getTimeUntilExpiry(): Long {
        val expiryTime = dataStore.data
            .map { it[TOKEN_EXPIRY_KEY] ?: 0L }
            .map { expiryMs ->
                if (expiryMs <= 0) return@map 0L
                val remainingMs = expiryMs - System.currentTimeMillis()
                if (remainingMs < 0) 0L else remainingMs
            }
            .first()  // Get first value from Flow
        
        return expiryTime
    }
}

---

/**
 * CEBO Mobile App — Enhanced AuthInterceptor
 * CRITICAL FIX #3: Auto-refresh tokens before expiry
 * 
 * Flow:
 * 1. Check if token is expired
 * 2. If expired, call refresh endpoint
 * 3. Store new token
 * 4. Retry original request with fresh token
 * 5. If refresh fails, trigger logout
 */

package com.example.bustrackingapp.core.util

import com.example.bustrackingapp.core.domain.repository.UserPrefsRepository
import com.example.bustrackingapp.feature_auth.data.remote.api.AuthApiService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthInterceptor @Inject constructor(
    private val userPrefsRepository: UserPrefsRepository,
    private val authService: AuthApiService
) : Interceptor {

    private val logger = LoggerUtil(c = "AuthInterceptor")

    override fun intercept(chain: Interceptor.Chain): Response {
        try {
            var request = chain.request()
            val url = request.url.toString()

            // Skip authentication for auth endpoints
            if (url.contains("/auth/")) {
                return chain.proceed(request)
            }

            // ═══════════════════════════════════════════════════════════
            // CRITICAL FIX #3: Check token expiry before making request
            // ═══════════════════════════════════════════════════════════

            runBlocking {
                // Get current token and expiry time
                val token = userPrefsRepository.getToken.first()
                val expiryTime = userPrefsRepository.getTokenExpiry.first()
                val now = System.currentTimeMillis()

                logger.debug("Token check: now=$now, expiry=$expiryTime")

                // Check if token is expired or about to expire (within 5 minutes)
                val isExpired = now > expiryTime
                val isExpiringSoon = (expiryTime - now) < (5 * 60 * 1000)  // 5 min buffer

                if (isExpired || isExpiringSoon) {
                    logger.info("Token expired or expiring soon, refreshing...")

                    // Attempt to refresh token
                    val refreshed = refreshAccessToken()

                    if (!refreshed) {
                        logger.error("Token refresh failed, user needs to login")
                        // Token refresh failed - user needs to login again
                        userPrefsRepository.clearTokens()
                        throw UnauthorizedException(
                            "Token expired and refresh failed. Please login again."
                        )
                    }
                }

                // Add (fresh or new) token to request
                val freshToken = userPrefsRepository.getToken.first()
                if (freshToken.isNotBlank()) {
                    request = request.newBuilder()
                        .addHeader("Authorization", "Bearer $freshToken")
                        .build()

                    logger.debug("Request sent with fresh token")
                }
            }

            return chain.proceed(request)

        } catch (e: Exception) {
            logger.error("AuthInterceptor error: ${e.message}")
            throw e
        }
    }

    /**
     * Refresh access token using refresh token
     * Returns true if successful, false otherwise
     */
    private suspend fun refreshAccessToken(): Boolean {
        return try {
            // Get refresh token
            val refreshToken = userPrefsRepository.getRefreshToken.first()

            if (refreshToken.isBlank()) {
                logger.error("No refresh token available")
                return false
            }

            logger.info("Attempting to refresh token...")

            // Call refresh endpoint
            val response = authService.refreshToken(
                RefreshTokenRequest(refreshToken)
            )

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    logger.info("Token refreshed successfully")

                    // Save new tokens
                    userPrefsRepository.saveToken(
                        body.accessToken,
                        body.expiresIn
                    )
                    userPrefsRepository.saveRefreshToken(body.refreshToken)

                    true
                } else {
                    logger.error("Refresh response body is null")
                    false
                }
            } else {
                // Refresh endpoint returned error (e.g., 401)
                logger.error("Refresh endpoint returned ${response.code()}")
                userPrefsRepository.clearTokens()
                false
            }
        } catch (e: Exception) {
            logger.error("Token refresh exception: ${e.message}")
            false
        }
    }
}

/**
 * Request/Response DTOs for token refresh
 */
data class RefreshTokenRequest(
    val refreshToken: String
)

data class AuthResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Long,  // Seconds until expiry
    val userId: String? = null,
    val role: String? = null,
    val name: String? = null
)

/**
 * Custom exception for auth failures
 */
class UnauthorizedException(message: String) : Exception(message)

---

/**
 * CEBO Mobile App — Enhanced Auth API Service
 */

package com.example.bustrackingapp.feature_auth.data.remote.api

import com.example.bustrackingapp.core.util.AuthResponse
import com.example.bustrackingapp.core.util.RefreshTokenRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST

interface AuthApiService {

    @POST("auth/register")
    suspend fun register(
        @Body request: RegisterRequest
    ): Response<RegisterResponse>

    @POST("auth/login")
    suspend fun login(
        @Body request: LoginRequest
    ): Response<LoginResponse>

    // NEW: Token refresh endpoint
    @POST("auth/refresh")
    suspend fun refreshToken(
        @Body request: RefreshTokenRequest
    ): Response<AuthResponse>

    @POST("auth/logout")
    suspend fun logout(): Response<Unit>
}

data class RegisterRequest(
    val name: String,
    val email: String,
    val password: String,
    val role: String,  // "driver" or "passenger"
    val busNumber: String? = null,
    val driverId: String? = null,
    val phone: String? = null
)

data class RegisterResponse(
    val message: String,
    val userId: String,
    val role: String
)

data class LoginRequest(
    val email: String,
    val password: String
)

data class LoginResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Long,
    val userId: String,
    val role: String,
    val name: String,
    val busNumber: String? = null,
    val driverId: String? = null
)
