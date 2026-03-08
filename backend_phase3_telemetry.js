/**
 * CEBO Backend — Phase 3: Backend Telemetry Processing & Geospatial Database
 * 
 * Implements:
 * - Comprehensive server-side location validation
 * - Geospatial indexing and queries
 * - Distance-based searches (nearby buses)
 * - Route matching (optional)
 * - ETA calculation foundation
 */

const express = require('express');
const router = express.Router();
const mongoose = require('mongoose');

// ═══════════════════════════════════════════════════════════════════════════
// PHASE 3: MONGODB TRACKING LOGS SCHEMA WITH GEOSPATIAL SUPPORT
// ═══════════════════════════════════════════════════════════════════════════

/**
 * TrackingLog collection with geospatial indexing
 * Stores real-time location data for buses
 */
const TrackingLogSchema = new mongoose.Schema({
  // Bus identification
  busId: {
    type: String,
    required: true,
    index: true,
    trim: true
  },
  driverId: {
    type: String,
    required: true,
    index: true,
    trim: true
  },
  routeId: String,
  vehicleType: String,  // Bus type (AC, Non-AC, etc.)

  // Location data (GeoJSON for geospatial queries)
  location: {
    type: {
      type: String,
      enum: ['Point'],
      default: 'Point'
    },
    coordinates: {
      type: [Number],  // [longitude, latitude]
      required: true,
      validate: {
        validator: function(value) {
          return value.length === 2 &&
            value[0] >= -180 && value[0] <= 180 &&
            value[1] >= -90 && value[1] <= 90;
        },
        message: 'Invalid coordinates'
      }
    }
  },

  // Movement data
  speed: {
    type: Number,
    required: true,
    min: 0,
    max: 150  // m/s (540 km/h, reasonable upper bound)
  },
  heading: {
    type: Number,
    min: 0,
    max: 360
  },
  accuracy: {
    type: Number,
    required: true,
    min: 0,
    max: 500
  },

  // Source & quality metadata
  locationSource: {
    type: String,
    enum: ['GNSS', 'CELL_TOWER', 'FUSED', 'UNKNOWN'],
    default: 'GNSS'
  },
  confidenceFlag: {
    type: String,
    enum: ['LEGITIMATE', 'DEGRADED', 'SUSPICIOUS'],
    default: 'LEGITIMATE'
  },

  // Device metadata
  batteryPercentage: {
    type: Number,
    min: 0,
    max: 100
  },
  networkType: String,  // 4G, 5G, WiFi, etc.
  signalStrength: Number,

  // Timestamps
  deviceTimestamp: {
    type: Date,
    required: true
  },
  serverTimestamp: {
    type: Date,
    default: Date.now,
    index: true
  },

  // Data quality metrics
  isAnomaly: Boolean,
  anomalyReason: String,
  isOfflineBuffered: {
    type: Boolean,
    default: false
  }
}, {
  timestamps: true,
  collection: 'tracking_logs'
});

// ═══════════════════════════════════════════════════════════════════════════
// GEOSPATIAL INDEXES (CRITICAL for Phase 3)
// ═══════════════════════════════════════════════════════════════════════════

// 2dsphere index for geospatial queries (nearby buses, distance calculations)
TrackingLogSchema.index({ location: '2dsphere' });

// Compound index: busId + timestamp (recent locations per bus)
TrackingLogSchema.index({ busId: 1, serverTimestamp: -1 });

// Driver tracking index
TrackingLogSchema.index({ driverId: 1, serverTimestamp: -1 });

// TTL index: auto-delete records older than 30 days
TrackingLogSchema.index(
  { serverTimestamp: 1 },
  { expireAfterSeconds: 30 * 24 * 60 * 60 }
);

// Route-based search
TrackingLogSchema.index({ routeId: 1, serverTimestamp: -1 });

const TrackingLog = mongoose.model('TrackingLog', TrackingLogSchema);

// ═══════════════════════════════════════════════════════════════════════════
// PHASE 3: COMPREHENSIVE SERVER-SIDE VALIDATION
// ═══════════════════════════════════════════════════════════════════════════

/**
 * Advanced validation with anomaly detection
 */
class LocationValidator {
  /**
   * Validate incoming location packet
   */
  static validate(packet) {
    const errors = [];

    // 1. Required fields
    if (!packet.busId) errors.push('Missing busId');
    if (!packet.driverId) errors.push('Missing driverId');
    if (packet.latitude === undefined) errors.push('Missing latitude');
    if (packet.longitude === undefined) errors.push('Missing longitude');
    if (packet.speed === undefined) errors.push('Missing speed');
    if (packet.accuracy === undefined) errors.push('Missing accuracy');
    if (!packet.timestamp) errors.push('Missing timestamp');

    if (errors.length > 0) {
      return { valid: false, errors };
    }

    // 2. Coordinate validation
    const { latitude, longitude } = packet;
    if (!this.isValidLatitude(latitude)) {
      errors.push(`Invalid latitude: ${latitude} (must be -90 to 90)`);
    }
    if (!this.isValidLongitude(longitude)) {
      errors.push(`Invalid longitude: ${longitude} (must be -180 to 180)`);
    }

    // 3. Speed validation
    if (!this.isValidSpeed(packet.speed)) {
      errors.push(`Invalid speed: ${packet.speed} m/s (max 150 km/h = 41.67 m/s)`);
    }

    // 4. Accuracy validation
    if (!this.isValidAccuracy(packet.accuracy)) {
      errors.push(`Invalid accuracy: ${packet.accuracy}m (must be 0-500m)`);
    }

    // 5. Heading validation (optional)
    if (packet.heading !== undefined && !this.isValidHeading(packet.heading)) {
      errors.push(`Invalid heading: ${packet.heading}° (must be 0-360)`);
    }

    // 6. Timestamp validation
    if (!this.isValidTimestamp(packet.timestamp)) {
      errors.push('Timestamp too old (> 60 seconds)');
    }

    // 7. Battery validation (optional)
    if (packet.batteryPercentage !== undefined && !this.isValidBattery(packet.batteryPercentage)) {
      errors.push(`Invalid battery: ${packet.batteryPercentage}% (must be 0-100)`);
    }

    return {
      valid: errors.length === 0,
      errors: errors.length > 0 ? errors : undefined
    };
  }

  // Validation helper methods
  static isValidLatitude(lat) {
    return typeof lat === 'number' && lat >= -90 && lat <= 90;
  }

  static isValidLongitude(lon) {
    return typeof lon === 'number' && lon >= -180 && lon <= 180;
  }

  static isValidSpeed(speed) {
    const MAX_BUS_SPEED = 150 / 3.6;  // 150 km/h → m/s
    return typeof speed === 'number' && speed >= 0 && speed <= MAX_BUS_SPEED;
  }

  static isValidAccuracy(accuracy) {
    return typeof accuracy === 'number' && accuracy >= 0 && accuracy <= 500;
  }

  static isValidHeading(heading) {
    return typeof heading === 'number' && heading >= 0 && heading <= 360;
  }

  static isValidTimestamp(timestamp) {
    const now = Date.now();
    const diff = Math.abs(now - timestamp);
    const maxAge = 60 * 1000;  // 60 seconds
    return diff <= maxAge;
  }

  static isValidBattery(battery) {
    return typeof battery === 'number' && battery >= 0 && battery <= 100;
  }
}

// ═══════════════════════════════════════════════════════════════════════════
// PHASE 3: ANOMALY DETECTION
// ═══════════════════════════════════════════════════════════════════════════

/**
 * Detect suspicious movement patterns
 */
class AnomalyDetector {
  /**
   * Check for impossible movements
   */
  static async checkMovementAnomaly(driverId, currentLocation) {
    try {
      // Get last valid location
      const lastLocation = await TrackingLog.findOne({ driverId })
        .sort({ serverTimestamp: -1 });

      if (!lastLocation) {
        return { isAnomaly: false };  // First location
      }

      const [lon1, lat1] = lastLocation.location.coordinates;
      const { longitude: lon2, latitude: lat2, timestamp: ts2 } = currentLocation;
      const ts1 = lastLocation.deviceTimestamp.getTime();

      // Calculate distance
      const distance = this.haversine(lat1, lon1, lat2, lon2);
      const timeDiff = (ts2 - ts1) / 1000;  // seconds

      if (timeDiff <= 0) {
        return { isAnomaly: false };  // Invalid time diff
      }

      // Check for impossible speed
      const calculatedSpeed = distance / timeDiff;
      const maxBusSpeed = 150 / 3.6;  // m/s

      if (calculatedSpeed > maxBusSpeed) {
        return {
          isAnomaly: true,
          reason: `Impossible movement: ${(calculatedSpeed * 3.6).toFixed(1)} km/h`,
          calculatedSpeed,
          distance,
          timeDiff
        };
      }

      return { isAnomaly: false };

    } catch (error) {
      console.error(`Anomaly detection error: ${error.message}`);
      return { isAnomaly: false };
    }
  }

  /**
   * Haversine formula for distance between coordinates
   */
  static haversine(lat1, lon1, lat2, lon2) {
    const R = 6371000;  // Earth radius in meters
    const dLat = (lat2 - lat1) * Math.PI / 180;
    const dLon = (lon2 - lon1) * Math.PI / 180;
    const a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
      Math.cos(lat1 * Math.PI / 180) * Math.cos(lat2 * Math.PI / 180) *
      Math.sin(dLon / 2) * Math.sin(dLon / 2);
    const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    return R * c;
  }
}

// ═══════════════════════════════════════════════════════════════════════════
// PHASE 3: GEOSPATIAL QUERIES
// ═══════════════════════════════════════════════════════════════════════════

/**
 * GET /api/buses/nearby
 * Find buses near a passenger's location
 * 
 * Query params:
 * - latitude: passenger latitude
 * - longitude: passenger longitude
 * - radius: search radius in meters (default 5000m = 5km)
 * - limit: max results (default 10)
 */
router.get('/buses/nearby', verifyToken, async (req, res) => {
  try {
    const { latitude, longitude, radius = 5000, limit = 10 } = req.query;

    // Validate input
    if (!latitude || !longitude) {
      return res.status(400).json({
        error: 'Missing latitude and longitude'
      });
    }

    if (!LocationValidator.isValidLatitude(parseFloat(latitude)) ||
      !LocationValidator.isValidLongitude(parseFloat(longitude))) {
      return res.status(400).json({
        error: 'Invalid coordinates'
      });
    }

    // Query: find buses within radius
    const nearbyBuses = await TrackingLog.aggregate([
      {
        $geoNear: {
          near: {
            type: 'Point',
            coordinates: [parseFloat(longitude), parseFloat(latitude)]
          },
          distanceField: 'distance',
          maxDistance: parseInt(radius),  // meters
          spherical: true
        }
      },
      {
        $group: {
          _id: '$busId',
          driverId: { $first: '$driverId' },
          routeId: { $first: '$routeId' },
          location: { $first: '$location' },
          distance: { $first: '$distance' },
          speed: { $first: '$speed' },
          heading: { $first: '$heading' },
          accuracy: { $first: '$accuracy' },
          timestamp: { $first: '$serverTimestamp' }
        }
      },
      {
        $sort: { distance: 1 }
      },
      {
        $limit: parseInt(limit)
      }
    ]);

    return res.json({
      count: nearbyBuses.length,
      center: { latitude: parseFloat(latitude), longitude: parseFloat(longitude) },
      radius,
      buses: nearbyBuses.map(bus => ({
        busId: bus._id,
        driverId: bus.driverId,
        routeId: bus.routeId,
        latitude: bus.location.coordinates[1],
        longitude: bus.location.coordinates[0],
        distance: Math.round(bus.distance),  // meters
        speed: bus.speed,
        heading: bus.heading,
        accuracy: bus.accuracy,
        timestamp: bus.timestamp
      }))
    });

  } catch (error) {
    console.error(`Nearby buses error: ${error.message}`);
    return res.status(500).json({
      error: 'Failed to find nearby buses'
    });
  }
});

/**
 * GET /api/buses/:busId/tracking
 * Get recent location history for a bus
 * 
 * Query params:
 * - limit: number of recent locations (default 50)
 * - hours: look back hours (default 1)
 */
router.get('/buses/:busId/tracking', verifyToken, async (req, res) => {
  try {
    const { busId } = req.params;
    const limit = parseInt(req.query.limit) || 50;
    const hours = parseInt(req.query.hours) || 1;

    const since = new Date(Date.now() - hours * 60 * 60 * 1000);

    const locations = await TrackingLog.find({
      busId,
      serverTimestamp: { $gte: since }
    })
      .sort({ serverTimestamp: -1 })
      .limit(limit)
      .select('location speed accuracy heading serverTimestamp confidenceFlag');

    return res.json({
      busId,
      period: `${hours} hour(s)`,
      count: locations.length,
      locations: locations.map(loc => ({
        latitude: loc.location.coordinates[1],
        longitude: loc.location.coordinates[0],
        speed: loc.speed,
        accuracy: loc.accuracy,
        heading: loc.heading,
        timestamp: loc.serverTimestamp,
        confidence: loc.confidenceFlag
      }))
    });

  } catch (error) {
    return res.status(500).json({
      error: 'Failed to fetch tracking history'
    });
  }
});

/**
 * GET /api/routes/:routeId/buses
 * Get all active buses on a route
 */
router.get('/routes/:routeId/buses', verifyToken, async (req, res) => {
  try {
    const { routeId } = req.params;

    // Get most recent location per bus on this route
    const buses = await TrackingLog.aggregate([
      {
        $match: { routeId }
      },
      {
        $sort: { serverTimestamp: -1 }
      },
      {
        $group: {
          _id: '$busId',
          driverId: { $first: '$driverId' },
          location: { $first: '$location' },
          speed: { $first: '$speed' },
          heading: { $first: '$heading' },
          accuracy: { $first: '$accuracy' },
          timestamp: { $first: '$serverTimestamp' },
          batteryPercentage: { $first: '$batteryPercentage' }
        }
      },
      {
        $sort: { timestamp: -1 }
      }
    ]);

    return res.json({
      routeId,
      busCount: buses.length,
      buses: buses.map(bus => ({
        busId: bus._id,
        driverId: bus.driverId,
        latitude: bus.location.coordinates[1],
        longitude: bus.location.coordinates[0],
        speed: bus.speed,
        heading: bus.heading,
        accuracy: bus.accuracy,
        battery: bus.batteryPercentage,
        timestamp: bus.timestamp
      }))
    });

  } catch (error) {
    return res.status(500).json({
      error: 'Failed to fetch route buses'
    });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// PHASE 3: DISTANCE CALCULATION ENDPOINT
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/distance/calculate
 * Calculate distance between two points
 * 
 * Request body:
 * {
 *   point1: { latitude, longitude },
 *   point2: { latitude, longitude }
 * }
 */
router.post('/distance/calculate', (req, res) => {
  try {
    const { point1, point2 } = req.body;

    if (!point1 || !point2) {
      return res.status(400).json({ error: 'Missing points' });
    }

    const distance = AnomalyDetector.haversine(
      point1.latitude,
      point1.longitude,
      point2.latitude,
      point2.longitude
    );

    return res.json({
      point1,
      point2,
      distance: {
        meters: Math.round(distance),
        kilometers: (distance / 1000).toFixed(2)
      }
    });

  } catch (error) {
    return res.status(500).json({ error: 'Distance calculation failed' });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// PHASE 3: ADMIN ANALYTICS
// ═══════════════════════════════════════════════════════════════════════════

/**
 * GET /api/admin/analytics
 * Fleet-wide analytics (admin only)
 */
router.get('/admin/analytics', verifyToken, verifyRole(['admin']), async (req, res) => {
  try {
    const oneHourAgo = new Date(Date.now() - 60 * 60 * 1000);

    // Active buses
    const activeBuses = await TrackingLog.distinct('busId', {
      serverTimestamp: { $gte: oneHourAgo }
    });

    // Average speed
    const speedStats = await TrackingLog.aggregate([
      { $match: { serverTimestamp: { $gte: oneHourAgo } } },
      {
        $group: {
          _id: null,
          avgSpeed: { $avg: '$speed' },
          maxSpeed: { $max: '$speed' },
          minSpeed: { $min: '$speed' }
        }
      }
    ]);

    // Accuracy stats
    const accuracyStats = await TrackingLog.aggregate([
      { $match: { serverTimestamp: { $gte: oneHourAgo } } },
      {
        $group: {
          _id: null,
          avgAccuracy: { $avg: '$accuracy' },
          maxAccuracy: { $max: '$accuracy' }
        }
      }
    ]);

    return res.json({
      period: 'Last 1 hour',
      activeBuses: activeBuses.length,
      totalLocations: await TrackingLog.countDocuments({
        serverTimestamp: { $gte: oneHourAgo }
      }),
      speedStats: speedStats[0] || {},
      accuracyStats: accuracyStats[0] || {}
    });

  } catch (error) {
    return res.status(500).json({ error: 'Analytics failed' });
  }
});

// Export
module.exports = {
  router,
  TrackingLog,
  LocationValidator,
  AnomalyDetector
};
