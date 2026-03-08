/**
 * CEBO Backend — Phase 2 Completion: Mock Location Rejection & Audit Trail
 * 
 * Implements:
 * - POST /api/tracking/location with mock validation
 * - Security audit trail for spoofing attempts
 * - Logging and monitoring
 */

const express = require('express');
const router = express.Router();

// ═══════════════════════════════════════════════════════════════════════════
// 1. TRACKING LOCATION ENDPOINT WITH MOCK REJECTION
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/tracking/location
 * 
 * Receive location update from driver app
 * Validates data integrity, rejects mock locations
 * 
 * Request body:
 * {
 *   busId: string,
 *   driverId: string,
 *   latitude: number,
 *   longitude: number,
 *   speed: number (m/s),
 *   heading: number (degrees),
 *   accuracy: number (meters),
 *   locationSource: string,
 *   timestamp: number (Unix ms),
 *   batteryPercentage: number,
 *   networkType: string,
 *   isMockLocation: boolean,        // NEW: Mock flag from mobile
 *   confidenceFlag: string          // NEW: Quality indicator
 * }
 */
router.post('/location', verifyToken, verifyRole(['driver']), async (req, res) => {
  try {
    const {
      busId,
      driverId,
      latitude,
      longitude,
      speed,
      heading,
      accuracy,
      locationSource,
      timestamp,
      batteryPercentage,
      networkType,
      isMockLocation,          // NEW: From mobile detector
      confidenceFlag
    } = req.body;

    // ═══════════════════════════════════════════════════════════════════════
    // CRITICAL FIX #1: Reject mock locations
    // ═══════════════════════════════════════════════════════════════════════

    if (isMockLocation === true || confidenceFlag === 'MOCK_LOCATION_DETECTED') {
      logger.warn(`[SECURITY] Mock location detected from driver ${driverId}`);

      // Log spoofing attempt to security audit
      await logSecurityEvent({
        type: 'MOCK_LOCATION_DETECTED',
        driverId,
        busId,
        latitude,
        longitude,
        timestamp: new Date(),
        severity: 'HIGH',
        details: {
          isMockLocation,
          confidenceFlag,
          locationSource,
          accuracy
        }
      });

      // Increment spoofing attempt counter for driver
      await incrementSpoofingCounter(driverId);

      // Return 403 Forbidden
      return res.status(403).json({
        error: 'Mock location detected. Location packet rejected.',
        confidence: confidenceFlag || 'MOCK_LOCATION_DETECTED',
        timestamp: new Date().toISOString(),
        message: 'Your location appears to be spoofed. Please disable mock location apps and try again.'
      });
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Server-side validation (happens AFTER mock check)
    // ═══════════════════════════════════════════════════════════════════════

    // Validate required fields
    const validation = validateLocationPacket({
      busId,
      driverId,
      latitude,
      longitude,
      speed,
      accuracy,
      timestamp
    });

    if (!validation.valid) {
      logger.warn(`Validation failed: ${validation.error}`);
      return res.status(400).json({
        error: 'Invalid location packet',
        details: validation.error
      });
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Anomaly detection (detect impossible movements)
    // ═══════════════════════════════════════════════════════════════════════

    const anomaly = await detectAnomalies(driverId, {
      latitude,
      longitude,
      speed,
      timestamp
    });

    if (anomaly.detected) {
      logger.warn(`Anomaly detected: ${anomaly.reason}`);
      
      // Log anomaly but don't reject (could be legitimate edge case)
      await logSecurityEvent({
        type: 'MOVEMENT_ANOMALY',
        driverId,
        busId,
        severity: 'MEDIUM',
        details: anomaly
      });
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Store location if all checks pass
    // ═══════════════════════════════════════════════════════════════════════

    const trackingLog = new TrackingLog({
      busId,
      driverId,
      location: {
        type: 'Point',
        coordinates: [longitude, latitude]  // GeoJSON format
      },
      speed,
      heading,
      accuracy,
      locationSource,
      batteryPercentage,
      networkType,
      timestamp: new Date(timestamp),
      confidenceFlag: confidenceFlag || 'LEGITIMATE',
      isMockLocation: false  // We already rejected mocks
    });

    await trackingLog.save();

    // Broadcast to real-time subscribers
    broadcastLocationUpdate(busId, {
      busId,
      latitude,
      longitude,
      speed,
      heading,
      timestamp,
      confidenceFlag
    });

    logger.info(`Location stored: ${busId} at ${latitude}, ${longitude}`);

    return res.json({
      message: 'Location received',
      id: trackingLog._id,
      confidence: confidenceFlag || 'LEGITIMATE'
    });

  } catch (error) {
    logger.error(`Tracking endpoint error: ${error.message}`);
    return res.status(500).json({
      error: 'Failed to process location',
      details: error.message
    });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. VALIDATION FUNCTION
// ═══════════════════════════════════════════════════════════════════════════

function validateLocationPacket(data) {
  const { busId, driverId, latitude, longitude, speed, accuracy, timestamp } = data;

  // Required fields
  if (!busId || !driverId) {
    return { valid: false, error: 'Missing busId or driverId' };
  }

  // Coordinate validation
  if (typeof latitude !== 'number' || latitude < -90 || latitude > 90) {
    return { valid: false, error: 'Invalid latitude (must be -90 to 90)' };
  }

  if (typeof longitude !== 'number' || longitude < -180 || longitude > 180) {
    return { valid: false, error: 'Invalid longitude (must be -180 to 180)' };
  }

  // Speed validation (buses shouldn't exceed 150 km/h = 41.67 m/s)
  const maxSpeed = 150 / 3.6;  // 41.67 m/s
  if (speed < 0 || speed > maxSpeed) {
    return { valid: false, error: `Invalid speed: ${speed} m/s (max ${maxSpeed})` };
  }

  // Accuracy validation
  if (accuracy < 0 || accuracy > 500) {
    return { valid: false, error: 'Invalid accuracy (should be 0-500 meters)' };
  }

  // Timestamp validation (should be recent)
  const now = Date.now();
  const diff = Math.abs(now - timestamp);
  const maxAge = 60 * 1000;  // 60 seconds
  if (diff > maxAge) {
    return { valid: false, error: 'Timestamp too old (> 60 seconds)' };
  }

  return { valid: true };
}

// ═══════════════════════════════════════════════════════════════════════════
// 3. ANOMALY DETECTION
// ═══════════════════════════════════════════════════════════════════════════

async function detectAnomalies(driverId, currentLocation) {
  try {
    // Get last location
    const lastLocation = await TrackingLog.findOne({ driverId })
      .sort({ timestamp: -1 });

    if (!lastLocation) {
      return { detected: false };  // First location, can't compare
    }

    const { latitude: lat1, longitude: lon1 } = lastLocation.location.coordinates.reverse();
    const { latitude: lat2, longitude: lon2, timestamp: ts2, speed } = currentLocation;
    const ts1 = lastLocation.timestamp.getTime();

    // Calculate distance between points (Haversine formula)
    const distance = calculateDistance(lat1, lon1, lat2, lon2);
    const timeDiff = (ts2 - ts1) / 1000;  // seconds

    // Check for impossible movement
    const maxBusSpeed = 150 / 3.6;  // m/s
    const calculatedSpeed = distance / timeDiff;

    if (calculatedSpeed > maxBusSpeed && timeDiff > 0) {
      return {
        detected: true,
        reason: `Impossible movement: ${(calculatedSpeed * 3.6).toFixed(1)} km/h (max ${150} km/h)`,
        calculatedSpeed,
        maxSpeed: maxBusSpeed
      };
    }

    return { detected: false };

  } catch (error) {
    logger.error(`Anomaly detection error: ${error.message}`);
    return { detected: false };
  }
}

function calculateDistance(lat1, lon1, lat2, lon2) {
  const R = 6371000;  // Earth radius in meters
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) *
    Math.sin(dLon / 2) * Math.sin(dLon / 2);
  const c = 2 * Math.asin(Math.sqrt(a));
  return R * c;
}

function toRad(deg) {
  return deg * Math.PI / 180;
}

// ═══════════════════════════════════════════════════════════════════════════
// 4. SECURITY AUDIT TRAIL
// ═══════════════════════════════════════════════════════════════════════════

const SecurityAuditSchema = new mongoose.Schema({
  type: {
    type: String,
    enum: ['MOCK_LOCATION_DETECTED', 'MOVEMENT_ANOMALY', 'INVALID_PACKET', 'SPOOFING_ATTEMPT'],
    required: true
  },
  driverId: {
    type: String,
    required: true,
    index: true
  },
  busId: String,
  latitude: Number,
  longitude: Number,
  severity: {
    type: String,
    enum: ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'],
    default: 'MEDIUM'
  },
  timestamp: {
    type: Date,
    default: Date.now,
    index: true
  },
  details: mongoose.Schema.Types.Mixed,
  resolved: {
    type: Boolean,
    default: false
  }
});

const SecurityAudit = mongoose.model('SecurityAudit', SecurityAuditSchema);

/**
 * Log security event (mock detection, anomalies, etc.)
 */
async function logSecurityEvent(event) {
  try {
    const audit = new SecurityAudit(event);
    await audit.save();
    logger.warn(`Security event logged: ${event.type} for driver ${event.driverId}`);
  } catch (error) {
    logger.error(`Failed to log security event: ${error.message}`);
  }
}

/**
 * Track spoofing attempts per driver
 */
async function incrementSpoofingCounter(driverId) {
  try {
    // Count spoofing attempts in last 24 hours
    const oneDayAgo = new Date(Date.now() - 24 * 60 * 60 * 1000);
    const count = await SecurityAudit.countDocuments({
      type: 'MOCK_LOCATION_DETECTED',
      driverId,
      timestamp: { $gte: oneDayAgo }
    });

    logger.warn(`Driver ${driverId}: ${count} spoofing attempts in 24h`);

    // Alert if too many attempts
    if (count > 5) {
      logger.error(`[ALERT] Driver ${driverId} has ${count} mock location attempts!`);
      // TODO: Trigger alert to admin
    }
  } catch (error) {
    logger.error(`Failed to update spoofing counter: ${error.message}`);
  }
}

// ═══════════════════════════════════════════════════════════════════════════
// 5. BULK LOCATION UPLOAD (optional, for offline buffering)
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/tracking/location/bulk
 * Upload multiple buffered locations at once
 */
router.post('/location/bulk', verifyToken, verifyRole(['driver']), async (req, res) => {
  try {
    const { locations } = req.body;

    if (!Array.isArray(locations) || locations.length === 0) {
      return res.status(400).json({ error: 'Invalid locations array' });
    }

    const results = {
      success: 0,
      rejected: 0,
      errors: []
    };

    // Process each location
    for (const location of locations) {
      try {
        // Check for mock
        if (location.isMockLocation) {
          results.rejected++;
          await logSecurityEvent({
            type: 'MOCK_LOCATION_DETECTED',
            driverId: location.driverId,
            busId: location.busId,
            severity: 'HIGH',
            details: location
          });
          continue;
        }

        // Validate
        const validation = validateLocationPacket(location);
        if (!validation.valid) {
          results.rejected++;
          results.errors.push(validation.error);
          continue;
        }

        // Store
        const trackingLog = new TrackingLog({
          busId: location.busId,
          driverId: location.driverId,
          location: {
            type: 'Point',
            coordinates: [location.longitude, location.latitude]
          },
          speed: location.speed,
          heading: location.heading,
          accuracy: location.accuracy,
          locationSource: location.locationSource,
          batteryPercentage: location.batteryPercentage,
          networkType: location.networkType,
          timestamp: new Date(location.timestamp),
          confidenceFlag: location.confidenceFlag || 'LEGITIMATE'
        });

        await trackingLog.save();
        results.success++;

      } catch (error) {
        results.rejected++;
        results.errors.push(error.message);
      }
    }

    return res.json({
      message: 'Bulk upload complete',
      success: results.success,
      rejected: results.rejected,
      total: locations.length
    });

  } catch (error) {
    logger.error(`Bulk location error: ${error.message}`);
    return res.status(500).json({ error: 'Bulk upload failed' });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 6. GET RECENT LOCATIONS (for testing)
// ═══════════════════════════════════════════════════════════════════════════

/**
 * GET /api/tracking/location/:busId
 * Get recent locations for a bus
 */
router.get('/location/:busId', verifyToken, async (req, res) => {
  try {
    const { busId } = req.params;
    const limit = parseInt(req.query.limit) || 50;

    const locations = await TrackingLog.find({ busId })
      .sort({ timestamp: -1 })
      .limit(limit)
      .select('busId driverId location speed accuracy timestamp confidenceFlag');

    return res.json({
      busId,
      count: locations.length,
      locations
    });

  } catch (error) {
    return res.status(500).json({ error: 'Failed to fetch locations' });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 7. REAL-TIME BROADCAST (via Socket.IO)
// ═══════════════════════════════════════════════════════════════════════════

function broadcastLocationUpdate(busId, location) {
  // Broadcast to all passengers watching this bus
  io.to(`bus-${busId}`).emit('bus-location-update', {
    busId,
    latitude: location.latitude,
    longitude: location.longitude,
    speed: location.speed,
    heading: location.heading,
    timestamp: location.timestamp,
    confidence: location.confidenceFlag
  });
}

// ═══════════════════════════════════════════════════════════════════════════
// TrackingLog MongoDB Schema
// ═══════════════════════════════════════════════════════════════════════════

const TrackingLogSchema = new mongoose.Schema({
  busId: {
    type: String,
    required: true,
    index: true
  },
  driverId: {
    type: String,
    required: true,
    index: true
  },
  location: {
    type: {
      type: String,
      enum: ['Point'],
      default: 'Point'
    },
    coordinates: {
      type: [Number],  // [longitude, latitude]
      required: true
    }
  },
  speed: {
    type: Number,
    required: true
  },
  heading: Number,
  accuracy: {
    type: Number,
    required: true
  },
  locationSource: String,
  batteryPercentage: Number,
  networkType: String,
  timestamp: {
    type: Date,
    default: Date.now,
    index: true
  },
  confidenceFlag: {
    type: String,
    default: 'LEGITIMATE'
  },
  isMockLocation: {
    type: Boolean,
    default: false
  }
});

// Create geospatial index
TrackingLogSchema.index({ location: '2dsphere' });

// TTL index: auto-delete records older than 30 days
TrackingLogSchema.index({ timestamp: 1 }, { expireAfterSeconds: 30 * 24 * 60 * 60 });

const TrackingLog = mongoose.model('TrackingLog', TrackingLogSchema);

module.exports = {
  router,
  TrackingLog,
  SecurityAudit,
  logSecurityEvent
};
