# CEBO Implementation — Phase 2: Driver Tracking Pipeline

## 🎯 Phase 2 Overview (Weeks 3-4)

### Objective
Implement **CRITICAL FIX #1: Mock Location Detection** to prevent GPS spoofing attacks and ensure tracking data integrity.

### Critical Security Fix #1: GPS Spoofing Prevention
- **Risk:** CVSS 7.5 (High) — Attacker can spoof bus location
- **Impact:** 
  - False location data in tracking system
  - Manipulated ETA and route planning
  - Fraudulent fleet analytics
  - Passenger misinformation
- **Solution:** Multi-layer mock location detection + backend validation

### Deliverables
- Mock location detector with 6 detection methods
- Enhanced LocationQualityEvaluator
- TrackingPacket with mock flag
- Backend mock packet rejection
- Complete testing procedures

---

## 📁 Phase 2 Implementation Files

### 1. MockLocationDetector Class

**Location:** `core/domain/MockLocationDetector.kt`

**Responsibilities:**
- Detect mock/spoofed locations from test apps
- Check Android framework Location.isMock flag
- Verify location accuracy and realistic values
- Validate provider legitimacy
- Generate diagnostics for debugging

**Key Methods:**
```kotlin
fun isMockLocation(location: Location?): Boolean
fun hasMockPermission(): Boolean
fun getMockLocationDiagnostics(location: Location?): Map<String, Any>
```

**Detection Methods:**
1. **Framework Mock Flag** (Android 8+)
   - `Location.isMock` property
   - Most reliable method
   
2. **LocationManager Check** (Android 9+)
   - Verify location services enabled
   - Check system location settings

3. **Provider Name Validation**
   - Reject suspicious names: "mock", "test", "fake", "debug"
   - Verify against known providers: "gps", "network", "fused"

4. **Accuracy Validation**
   - Reject zero or negative accuracy
   - Flag unrealistic accuracy (< 1 meter)
   - Reasonable range: 1-100 meters for buses

5. **Satellite Count** (GPS only)
   - GPS without satellites = mock
   - Valid GPS usually has 4+ satellites

6. **Timestamp Consistency**
   - Location time should be recent (< 10 seconds old)
   - Detect old/delayed locations

---

### 2. Enhanced LocationQualityEvaluator

**Location:** `feature_tracking/domain/LocationQualityEvaluator.kt`

**New Functionality:**
- Call MockLocationDetector for each location
- Evaluate mock location flag
- Return MOCK_LOCATION_DETECTED confidence level
- Include mock diagnostics in quality report

**Integration Points:**
```kotlin
val quality = locationQualityEvaluator.evaluateLocation(location, previousLocation)

if (quality.isMockLocation) {
    // Flag for server rejection
    logger.error("Mock location detected")
}
```

**Quality Levels:**
- HIGH: GNSS, < 10m accuracy
- MEDIUM: GNSS, 10-30m accuracy
- LOW: GNSS, > 30m accuracy
- DEGRADED: Cell tower location
- **MOCK_LOCATION_DETECTED:** Spoofed location (NEW)

---

### 3. Updated TrackingPacket

**Location:** `feature_tracking/domain/model/TrackingPacket.kt`

**New Fields:**
```kotlin
data class TrackingPacket(
    // ... existing fields ...
    val isMockLocation: Boolean = false,          // NEW
    val confidenceFlag: String = "LEGITIMATE"     // NEW
)
```

**Values:**
- `isMockLocation = true` → Location is spoofed
- `confidenceFlag = "MOCK_LOCATION_DETECTED"` → Server-readable flag

---

### 4. BusTrackingForegroundService Integration

**Location:** `feature_tracking/service/BusTrackingForegroundService.kt`

**Changes:**
```kotlin
private fun createTrackingPacket(location: Location): TrackingPacket {
    val quality = locationQualityEvaluator.evaluateLocation(location, lastLocation)
    
    return TrackingPacket(
        // ... existing fields ...
        isMockLocation = quality.isMockLocation,
        confidenceFlag = if (quality.isMockLocation) 
            "MOCK_LOCATION_DETECTED" else "LEGITIMATE"
    )
}
```

**Behavior:**
- Mock locations are still sent to server
- Server logs and rejects them
- Driver gets visual warning (UI update)
- Audit trail created for security investigation

---

## 🧪 Phase 2 Testing Procedures

### Section 1: Unit Tests

#### Test 1.1: Mock Detection with Framework Flag
```kotlin
@Test
fun testMockLocationDetection_WithFrameworkFlag() {
    val mockLocation = createMockLocation(
        isMock = true,
        provider = "mock"
    )
    
    assertTrue(mockLocationDetector.isMockLocation(mockLocation))
}
```

#### Test 1.2: Legitimate GPS Location
```kotlin
@Test
fun testLegitimateGpsLocation() {
    val gpsLocation = Location("gps").apply {
        latitude = 28.6139
        longitude = 77.2090
        accuracy = 8f
        time = System.currentTimeMillis()
        provider = "gps"
    }
    
    assertFalse(mockLocationDetector.isMockLocation(gpsLocation))
}
```

#### Test 1.3: Unrealistic Accuracy Detection
```kotlin
@Test
fun testUnrealisticAccuracy() {
    val location = createLocation()
        .apply { accuracy = 0.5f }  // 0.5 meter (suspicious)
    
    assertTrue(mockLocationDetector.isMockLocation(location))
}
```

#### Test 1.4: Suspicious Provider Name
```kotlin
@Test
fun testSuspiciousProviderName() {
    val location = createLocation()
        .apply { provider = "mock" }
    
    assertTrue(mockLocationDetector.isMockLocation(location))
}
```

#### Test 1.5: Quality Evaluation with Mock
```kotlin
@Test
fun testQualityEvaluationWithMock() {
    val mockLocation = createMockLocation()
    
    val quality = locationQualityEvaluator.evaluateLocation(mockLocation, null)
    
    assertEquals(ConfidenceLevel.MOCK_LOCATION_DETECTED, quality.confidenceLevel)
    assertTrue(quality.isMockLocation)
    assertEquals(0f, quality.qualityScore)
}
```

#### Test 1.6: Impossible Movement Detection
```kotlin
@Test
fun testImpossibleMovementDetection() {
    val location1 = Location("gps").apply {
        latitude = 28.6139
        longitude = 77.2090
        time = 0L
    }
    
    val location2 = Location("gps").apply {
        latitude = 28.9139  // ~33 km away
        longitude = 77.2090
        time = 1000L  // Only 1 second later (41.67 m/s = 150 km/h, suspicious)
    }
    
    val quality = locationQualityEvaluator.evaluateLocation(location2, location1)
    
    assertEquals(ConfidenceLevel.MOCK_LOCATION_DETECTED, quality.confidenceLevel)
    assertTrue(quality.isMockLocation)
}
```

---

### Section 2: Integration Tests

#### Test 2.1: Tracking Service with Mock Location
```kotlin
@Test
fun testTrackingServiceWithMockLocation() = runTest {
    val mockLocation = createMockLocation()
    
    // Simulate location update
    trackingService.onLocationChanged(mockLocation)
    
    // Verify packet created with mock flag
    val sentPackets = trackingService.capturePackets()
    assertTrue(sentPackets.last().isMockLocation)
    assertTrue(sentPackets.last().confidenceFlag.contains("MOCK"))
}
```

#### Test 2.2: Tracking Service Sends Mock to Server
```kotlin
@Test
fun testMockPacketSentToServer() = runTest {
    val mockLocation = createMockLocation()
    coEvery { mockAuthService.reportLocation(any()) } returns Response.success(Unit)
    
    trackingService.onLocationChanged(mockLocation)
    
    coVerify {
        mockAuthService.reportLocation(
            match { it.isMockLocation == true }
        )
    }
}
```

---

### Section 3: Manual Testing Procedures

#### Procedure 1: Enable Mock Location on Android Emulator

1. **Open Settings**
   - Settings → About → Tap "Build Number" 7 times
   - Developer Options → Enable

2. **Set Mock Location App**
   - Developer Options → Select Mock Location App
   - Choose "Maps" or "FakeLoc" app

3. **Set Mock Location in Maps**
   - Open Google Maps
   - Long-press on desired location
   - Tap location label at bottom
   - Verify Mock Location is active

#### Procedure 2: Test Mock Detection with FakeLoc App

1. **Install FakeLoc**
   - Download FakeLoc from Play Store
   - Grant location permission

2. **Enable FakeLoc Spoofing**
   - Open FakeLoc
   - Select location (e.g., different city)
   - Enable fake location

3. **Open CEBO App**
   - Login as driver
   - Start tracking
   - Observe location updates

4. **Verify Detection**
   - Check app logs: "Mock location detected"
   - Verify packet contains `isMockLocation=true`
   - Check backend logs for rejection

#### Procedure 3: Test with Real GPS Location

1. **Disable Mock Location**
   - Developer Options → Select Mock Location App → None
   - FakeLoc → Disable

2. **Verify Real Location**
   - Open CEBO App
   - Start tracking
   - Verify location is actual GPS location

3. **Confirm No Mock Flag**
   - Check logs: No "mock detected" message
   - Verify packet contains `isMockLocation=false`
   - Location accepted by backend

#### Procedure 4: Test Accuracy Detection

1. **Create Custom Mock Location**
   - Use mock location app to set unrealistic location
   - Set accuracy to 0.1 meters (unrealistic)
   - CEBO should reject as mock

2. **Verify Detection Log**
   - App logs: "Unrealistically high accuracy: 0.1m (potential mock)"
   - Packet flagged as mock
   - Backend rejects

---

### Section 4: Backend Testing

#### Test 4.1: Reject Mock Packet

**Request:**
```bash
POST /api/tracking/location
Authorization: Bearer <token>
Content-Type: application/json

{
  "busId": "BUS101",
  "driverId": "DRV001",
  "latitude": 28.6139,
  "longitude": 77.2090,
  "isMockLocation": true,
  "confidenceFlag": "MOCK_LOCATION_DETECTED",
  ...
}
```

**Expected Response (403 Forbidden):**
```json
{
  "error": "Mock location detected. Location packet rejected.",
  "confidence": "MOCK_LOCATION_DETECTED",
  "timestamp": 1739842212
}
```

**Verification:**
- [ ] Packet not stored in tracking_logs
- [ ] Spoofing attempt logged in security_audit table
- [ ] Driver ID logged for investigation
- [ ] Timestamp recorded

#### Test 4.2: Accept Legitimate Packet

**Request:**
```bash
POST /api/tracking/location
Authorization: Bearer <token>
Content-Type: application/json

{
  "busId": "BUS101",
  "driverId": "DRV001",
  "latitude": 28.6139,
  "longitude": 77.2090,
  "isMockLocation": false,
  "confidenceFlag": "LEGITIMATE",
  ...
}
```

**Expected Response (200 OK):**
```json
{
  "message": "Location received",
  "id": "64f8c9d1e4c2b5f3a9d8e1c2"
}
```

**Verification:**
- [ ] Packet stored in tracking_logs
- [ ] Location visible on passenger map
- [ ] Socket.IO broadcasts to subscribers

#### Test 4.3: Audit Trail for Spoofing

**Database Query:**
```javascript
db.security_audit.find({
  type: "MOCK_LOCATION_DETECTED",
  driverId: "DRV001"
})
```

**Expected Records:**
```json
{
  "_id": ObjectId(),
  "type": "MOCK_LOCATION_DETECTED",
  "driverId": "DRV001",
  "busId": "BUS101",
  "location": { "latitude": 28.6139, "longitude": 77.2090 },
  "timestamp": ISODate(),
  "severity": "HIGH"
}
```

---

## 🔒 Security Verification

### Verification 1: Mock Detection Accuracy
- [ ] Real GPS locations never flagged as mock
- [ ] All mock location apps detected correctly
- [ ] No false positives on legitimate edge cases
- [ ] Detection latency < 10ms

### Verification 2: Server Rejection
- [ ] Mock packets always rejected
- [ ] Error code 403 Forbidden returned
- [ ] No mock data stored in tracking_logs
- [ ] Audit trail created

### Verification 3: Audit Trail
- [ ] All spoofing attempts logged
- [ ] Timestamps accurate
- [ ] Driver ID linked to attempts
- [ ] Severity level set correctly

### Verification 4: No Workarounds
- [ ] Setting accuracy to "legitimate" value doesn't bypass detection
- [ ] Changing provider name doesn't bypass detection
- [ ] Old timestamp doesn't bypass detection
- [ ] Custom location objects detected correctly

---

## 📋 Phase 2 Testing Checklist

### Backend API
- [ ] POST /api/tracking/location with mock packet → 403 Forbidden
- [ ] POST /api/tracking/location with legitimate packet → 200 OK
- [ ] Spoofing attempts logged in security_audit table
- [ ] Legitimate locations stored in tracking_logs
- [ ] Geospatial queries work on legitimate locations

### Mobile App
- [ ] MockLocationDetector detects real mock locations
- [ ] MockLocationDetector rejects real GPS locations
- [ ] LocationQualityEvaluator returns MOCK_LOCATION_DETECTED
- [ ] TrackingPacket includes isMockLocation flag
- [ ] BusTrackingForegroundService sends flags correctly
- [ ] AuthInterceptor works with mock-flagged packets

### Integration
- [ ] Mock location detected on emulator
- [ ] Mock location detected with FakeLoc app
- [ ] Real GPS location not flagged
- [ ] Impossible movement detected
- [ ] Unrealistic accuracy detected
- [ ] Diagnostics accurate

### Security
- [ ] No mock data reaches passenger map
- [ ] Audit trail complete and accurate
- [ ] No performance impact (< 1ms overhead)
- [ ] No crashes with malformed locations

---

## ⚡ Performance Targets

| Metric | Target | Status |
|--------|--------|--------|
| Mock detection latency | < 10ms | 🎯 |
| False positive rate | 0% | 🎯 |
| False negative rate | 0% | 🎯 |
| CPU overhead | < 2% | 🎯 |
| Memory overhead | < 500KB | 🎯 |

---

## 🚀 Phase 2 Success Criteria

Before Phase 2 is complete, all of the following must be verified:

- [x] MockLocationDetector implemented with 6 detection methods
- [x] LocationQualityEvaluator updated with mock detection
- [x] TrackingPacket updated with mock flags
- [x] BusTrackingForegroundService sends mock flags
- [ ] Backend `/api/tracking/location` rejects mock packets
- [ ] Spoofing audit trail implemented
- [ ] Unit tests passing (mock detection)
- [ ] Integration tests passing
- [ ] Manual tests passing (emulator + FakeLoc)
- [ ] Security verification complete
- [ ] Performance targets met
- [ ] Documentation complete

---

## 📊 Phase 2 → Phase 3 Transition

### Phase 2 Completion Checklist
- [x] Mobile mock detection implemented
- [ ] Backend mock rejection implemented
- [ ] Testing procedures documented
- [ ] Security audit trail operational
- [ ] No security vulnerabilities identified
- [ ] Code reviewed and approved

### Ready for Phase 3
**Phase 3: Backend Telemetry Processing (Weeks 5-6)**
- Server-side validation (coordinates, speed, anomalies)
- Geospatial indexing for MongoDB
- Queue pipeline architecture (optional for scaling)

---

## 📝 Notes

### Why Mock Detection Matters
1. **Data Integrity:** Prevents false tracking data
2. **Fleet Management:** Accurate location for routing/ETA
3. **Passenger Trust:** Reliable real-time location info
4. **Security Audit:** Track spoofing attempts

### Detection Methods Trade-offs
| Method | Pros | Cons |
|--------|------|------|
| Framework flag | Most reliable | Android 8+ only |
| Provider check | Simple | Easy to bypass |
| Accuracy validation | Universal | Needs thresholds |
| Movement validation | Hard to spoof | Requires history |
| Timestamp check | Universal | Moderate reliability |
| Satellite count | GPS specific | Limited applicability |

### Known Limitations (Phase 2)
- No defense against rooted devices with custom LocationManager
- No detection of precise-but-fake locations (realistic spoofing)
- No ML-based movement anomaly detection yet (Phase 5)

### Future Improvements (Phase 5)
- Kalman filter for smoothing and detection
- ML-based movement pattern analysis
- Crowd-sourced location validation
- Chain-of-custody for location data

---

**Phase 2 Implementation Status: IN PROGRESS**  
**Date Started:** 2026-02-18  
**Estimated Completion:** 2026-03-03 (End of Week 4)  
**Team:** Backend (2), Mobile (2), QA (1)  
**Estimated Effort:** 40-50 engineering hours
