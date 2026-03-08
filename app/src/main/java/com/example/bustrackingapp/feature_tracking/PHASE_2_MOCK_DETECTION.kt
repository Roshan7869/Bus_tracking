/**
 * CEBO Mobile App — Mock Location Detection
 * Phase 2: Security Fix #1 - Prevent GPS Spoofing
 * 
 * Detects and flags mock/spoofed location data from test apps
 * or malicious users trying to spoof their location
 * 
 * Methods:
 * 1. Check MockLocationListener (Android framework)
 * 2. Verify provider status and accuracy
 * 3. Cross-check with expected movement patterns
 * 4. Flag suspicious locations
 */

package com.example.bustrackingapp.feature_tracking.domain

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import com.example.bustrackingapp.core.util.LoggerUtil
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Confidence level enum - includes mock detection flag
 * PHASE 2: Added MOCK_LOCATION_DETECTED level
 */
enum class ConfidenceLevel {
    HIGH,
    MEDIUM,
    LOW,
    DEGRADED,
    MOCK_LOCATION_DETECTED,  // NEW: Indicates spoofed location
}

/**
 * Mock Location Detector
 * 
 * Detects if location is from a mock provider (GPS spoofing)
 * 
 * CVSS 7.5: GPS Spoofing Risk
 * Impact: Attacker can report false location, manipulate fleet tracking
 * Mitigation: Detect mock locations and flag/reject them
 */
@Singleton
class MockLocationDetector @Inject constructor(
    private val context: Context
) {

    private val logger = LoggerUtil("MockLocationDetector")
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    /**
     * Check if location is from a mock provider
     * 
     * Returns:
     * true  = Location is mocked (spoofed)
     * false = Location appears legitimate
     */
    fun isMockLocation(location: Location?): Boolean {
        if (location == null) return false

        // ═══════════════════════════════════════════════════════════════
        // Method 1: Check provider mock flag (Android 8+)
        // ═══════════════════════════════════════════════════════════════
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val isMocked = location.isMock
            logger.debug("Location.isMock = $isMocked")
            if (isMocked) {
                logger.warn("Mock location detected via Location.isMock")
                return true
            }
        }

        // ═══════════════════════════════════════════════════════════════
        // Method 2: Check LocationManager.isLocationEnabled()
        // ═══════════════════════════════════════════════════════════════
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val isEnabled = locationManager.isLocationEnabled
            if (!isEnabled) {
                logger.warn("Location services disabled")
                return true  // Can't verify legitimacy
            }
        }

        // ═══════════════════════════════════════════════════════════════
        // Method 3: Check provider name
        // ═══════════════════════════════════════════════════════════════
        val provider = location.provider ?: "unknown"
        
        // Suspicious providers
        val suspiciousProviders = listOf(
            "mock",
            "test",
            "fake",
            "debug"
        )
        
        if (suspiciousProviders.contains(provider.lowercase())) {
            logger.warn("Suspicious provider name: $provider")
            return true
        }

        // ═══════════════════════════════════════════════════════════════
        // Method 4: Verify accuracy is realistic
        // ═══════════════════════════════════════════════════════════════
        val accuracy = location.accuracy
        
        // Unrealistic accuracies often indicate mock data
        if (accuracy < 0) {
            logger.warn("Negative accuracy (mock indicator): $accuracy")
            return true
        }
        
        if (accuracy == 0f) {
            logger.warn("Zero accuracy (potential mock): $accuracy")
            return true
        }
        
        // Extremely high accuracy (< 1 meter) is suspicious
        if (accuracy < 1f) {
            logger.warn("Unrealistically high accuracy: ${accuracy}m (potential mock)")
            return true
        }

        // ═══════════════════════════════════════════════════════════════
        // Method 5: Check satellite count for GNSS
        // ═══════════════════════════════════════════════════════════════
        if (provider == "gps") {
            val extras = location.extras
            if (extras != null) {
                val satellites = extras.getInt("satellites", 0)
                if (satellites == 0) {
                    logger.warn("GPS with no satellites (mock indicator)")
                    return true
                }
            }
        }

        // ═══════════════════════════════════════════════════════════════
        // Method 6: Verify time consistency
        // ═══════════════════════════════════════════════════════════════
        val locationTime = location.time
        val systemTime = System.currentTimeMillis()
        val timeDiff = Math.abs(systemTime - locationTime)
        
        // Location timestamp should be recent (< 10 seconds old)
        if (timeDiff > 10_000) {
            logger.warn("Location timestamp too old: ${timeDiff}ms")
            // Note: Don't mark as mock, could be legitimate delay
        }

        logger.debug("Location appears legitimate (provider=$provider, accuracy=$accuracy)")
        return false
    }

    /**
     * Check if app has mock location permission or mock apps are installed
     * 
     * Note: This requires allowing MockLocation in manifest
     */
    fun hasMockPermission(): Boolean {
        // Try to get mock location status from system
        return try {
            val settings = android.provider.Settings.Secure.getInt(
                context.contentResolver,
                "allow_mock_location",
                0
            )
            settings == 1
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Detailed mock location diagnostics
     * Returns map of checks and results
     */
    fun getMockLocationDiagnostics(location: Location?): Map<String, Any> {
        if (location == null) {
            return mapOf(
                "isMocked" to true,
                "reason" to "Location is null"
            )
        }

        val diagnostics = mutableMapOf<String, Any>()
        
        // Check 1: Framework mock flag
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            diagnostics["isMock"] = location.isMock
        }

        // Check 2: Provider name
        diagnostics["provider"] = location.provider ?: "unknown"

        // Check 3: Accuracy
        diagnostics["accuracy"] = location.accuracy
        diagnostics["accuracyRealistic"] = location.accuracy >= 1f

        // Check 4: Satellite count
        val satellites = location.extras?.getInt("satellites", -1) ?: -1
        diagnostics["satellites"] = satellites
        diagnostics["hasSatellites"] = satellites > 0

        // Check 5: Timestamp
        diagnostics["locationTime"] = location.time
        diagnostics["systemTime"] = System.currentTimeMillis()
        diagnostics["timeDiff"] = Math.abs(System.currentTimeMillis() - location.time)

        // Check 6: Altitude
        diagnostics["hasAltitude"] = location.hasAltitude()
        if (location.hasAltitude()) {
            diagnostics["altitude"] = location.altitude
        }

        // Check 7: Bearing
        diagnostics["hasBearing"] = location.hasBearing()
        if (location.hasBearing()) {
            diagnostics["bearing"] = location.bearing
        }

        // Overall mock check
        diagnostics["isMocked"] = isMockLocation(location)

        return diagnostics
    }
}

---

/**
 * Enhanced LocationQualityEvaluator with Mock Detection
 * Phase 2: Integrates mock location detection
 */

package com.example.bustrackingapp.feature_tracking.domain

import android.location.Location
import com.example.bustrackingapp.core.util.LoggerUtil
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class LocationQualityEvaluator @Inject constructor(
    private val mockLocationDetector: MockLocationDetector
) {

    private val logger = LoggerUtil("LocationQualityEvaluator")

    /**
     * Evaluate location quality and confidence
     * 
     * PHASE 2: Added mock location detection
     */
    fun evaluateLocation(
        location: Location?,
        previousLocation: Location?
    ): LocationQuality {
        if (location == null) {
            return LocationQuality(
                confidenceLevel = ConfidenceLevel.LOW,
                qualityScore = 0f,
                reason = "Location is null"
            )
        }

        // ═══════════════════════════════════════════════════════════════
        // CRITICAL FIX #1: Check for mock location
        // ═══════════════════════════════════════════════════════════════
        if (mockLocationDetector.isMockLocation(location)) {
            logger.error("MOCK LOCATION DETECTED - Rejecting location")
            return LocationQuality(
                confidenceLevel = ConfidenceLevel.MOCK_LOCATION_DETECTED,
                qualityScore = 0f,
                reason = "Mock location detected (GPS spoofing attempt)",
                isMockLocation = true,
                diagnostics = mockLocationDetector.getMockLocationDiagnostics(location)
            )
        }

        // ═══════════════════════════════════════════════════════════════
        // Standard quality checks
        // ═══════════════════════════════════════════════════════════════

        val provider = location.provider ?: "unknown"
        val accuracy = location.accuracy
        val speed = location.speed  // m/s

        // Check 1: Provider type
        val isGnss = provider == "gps"
        val isCellTower = provider == "network"
        val isFused = provider == "fused"

        // Check 2: Accuracy
        val isAccurate = accuracy <= 10f  // < 10 meters
        val isDegraded = accuracy in 10.1f..30f
        val isPoor = accuracy > 30f

        // Check 3: Speed validation (sanity check)
        val maxBusSpeed = 150f / 3.6f  // 150 km/h → m/s ≈ 41.67 m/s
        val isSpeedValid = speed < maxBusSpeed

        if (!isSpeedValid) {
            logger.warn("Unrealistic speed detected: ${speed * 3.6} km/h (mock indicator)")
            return LocationQuality(
                confidenceLevel = ConfidenceLevel.MOCK_LOCATION_DETECTED,
                qualityScore = 0f,
                reason = "Unrealistic speed: ${speed * 3.6} km/h",
                isMockLocation = true
            )
        }

        // Check 4: Movement validation (if previous location exists)
        if (previousLocation != null) {
            val distance = location.distanceTo(previousLocation)
            val timeDiff = (location.time - previousLocation.time) / 1000f  // seconds
            
            if (timeDiff > 0) {
                val calculatedSpeed = distance / timeDiff  // m/s
                val expectedSpeed = 50f / 3.6f  // 50 km/h average
                
                // If movement is impossible (too fast), flag as mock
                if (calculatedSpeed > maxBusSpeed) {
                    logger.warn("Impossible movement speed: ${calculatedSpeed * 3.6} km/h")
                    return LocationQuality(
                        confidenceLevel = ConfidenceLevel.MOCK_LOCATION_DETECTED,
                        qualityScore = 0f,
                        reason = "Impossible movement detected (speed: ${calculatedSpeed * 3.6} km/h)",
                        isMockLocation = true
                    )
                }
            }
        }

        // ═══════════════════════════════════════════════════════════════
        // Determine confidence level
        // ═══════════════════════════════════════════════════════════════

        val confidenceLevel = when {
            isGnss && isAccurate -> ConfidenceLevel.HIGH
            isGnss && isDegraded -> ConfidenceLevel.MEDIUM
            isGnss && isPoor -> ConfidenceLevel.LOW
            isFused && isAccurate -> ConfidenceLevel.MEDIUM
            isFused && isDegraded -> ConfidenceLevel.LOW
            isCellTower -> ConfidenceLevel.DEGRADED
            else -> ConfidenceLevel.LOW
        }

        val qualityScore = when {
            isAccurate && isGnss -> 0.95f
            isDegraded && isGnss -> 0.80f
            isPoor && isGnss -> 0.60f
            isAccurate && isFused -> 0.85f
            isDegraded && isFused -> 0.70f
            isCellTower -> 0.40f
            else -> 0.20f
        }

        logger.debug(
            "Location quality: provider=$provider, accuracy=$accuracy, " +
            "confidence=$confidenceLevel, score=$qualityScore"
        )

        return LocationQuality(
            confidenceLevel = confidenceLevel,
            qualityScore = qualityScore,
            reason = "Accuracy: ${accuracy}m, Provider: $provider",
            isMockLocation = false
        )
    }
}

/**
 * Location quality data class
 */
data class LocationQuality(
    val confidenceLevel: ConfidenceLevel,
    val qualityScore: Float,  // 0.0 - 1.0
    val reason: String,
    val isMockLocation: Boolean = false,
    val diagnostics: Map<String, Any>? = null
)

---

/**
 * Enhanced TrackingPacket with mock location flag
 * Phase 2: Indicates if location is potentially spoofed
 */

package com.example.bustrackingapp.feature_tracking.domain.model

import java.io.Serializable

data class TrackingPacket(
    val busId: String,
    val driverId: String,
    val latitude: Double,
    val longitude: Double,
    val speed: Float,           // m/s
    val heading: Float,         // degrees 0-360
    val accuracy: Float,        // meters
    val locationSource: String, // GNSS, CELL_TOWER, FUSED
    val timestamp: Long,        // Unix epoch
    val batteryPercentage: Int,
    val networkType: String,
    
    // NEW: Mock location flag
    val isMockLocation: Boolean = false,
    val confidenceFlag: String = "LEGITIMATE"  // LEGITIMATE or MOCK_LOCATION_DETECTED
) : Serializable

---

/**
 * Integration in BusTrackingForegroundService
 * Phase 2: Flag locations with mock detection status
 */

package com.example.bustrackingapp.feature_tracking.service

// In BusTrackingForegroundService.onLocationChanged():

private fun createTrackingPacket(location: Location): TrackingPacket {
    // Evaluate location quality
    val quality = locationQualityEvaluator.evaluateLocation(
        location,
        lastLocation
    )

    // Check for mock location
    val isMocked = quality.isMockLocation
    
    if (isMocked) {
        logger.error("Mock location detected! Will be flagged and rejected by server")
    }

    val packet = TrackingPacket(
        busId = busId,
        driverId = driverId,
        latitude = location.latitude,
        longitude = location.longitude,
        speed = location.speed,
        heading = location.bearing,
        accuracy = location.accuracy,
        locationSource = getLocationSource(location.provider),
        timestamp = System.currentTimeMillis(),
        batteryPercentage = getBatteryPercentage(),
        networkType = getNetworkType(),
        
        // PHASE 2: Add mock location flag
        isMockLocation = isMocked,
        confidenceFlag = if (isMocked) "MOCK_LOCATION_DETECTED" else "LEGITIMATE"
    )

    return packet
}

/**
 * Before sending packet to server, check mock flag
 */
private fun sendTrackingPacket(packet: TrackingPacket) {
    // If mock location detected, still send but mark it
    if (packet.isMockLocation) {
        logger.warn("Sending packet with mock location flag to backend")
        // Backend will log, reject, or flag this for audit
    }

    trackingApiService.reportLocation(packet)
        .subscribeOn(Schedulers.io())
        .observeOn(AndroidSchedulers.mainThread())
        .subscribe(
            { response ->
                logger.info("Location sent successfully")
            },
            { error ->
                logger.error("Failed to send location: ${error.message}")
                // Buffer for later transmission
            }
        )
}
