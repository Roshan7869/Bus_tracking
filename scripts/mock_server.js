/**
 * CEBO Bus Tracking — Real-Time Mock Server v2.1
 * ================================================
 * Full-featured local backend with:
 *   - REST API for all Android Retrofit endpoints (exact path match)
 *   - POST telemetry ingestion from the driver app
 *   - Socket.IO /user namespace for live passenger map updates
 *
 * Socket.IO events (matches SocketEvent.kt):
 *   CLIENT → SERVER:  "user:joinRoute"      { routeNo: String }
 *   SERVER → CLIENT:  "user:routeJoined"    Array<Bus>
 *   SERVER → CLIENT:  "bus:locationUpdated" Bus
 *   SERVER → CLIENT:  "bus:routeUpdated"    Array<Bus>  (after bulk sync)
 */

'use strict';

const express = require('express');
const cors = require('cors');
const http = require('http');
const { Server } = require('socket.io');
const fs = require('fs');
const path = require('path');

// ─── Config ───────────────────────────────────────────────────────────────────
const PORT = 3000;
const HOST = '0.0.0.0';
const DB_PATH = path.join(__dirname, '../data/db.json');

console.log('🚌 Starting CEBO Real-Time Bus Tracking Server v2.1...\n');

// ─── Load DB ──────────────────────────────────────────────────────────────────
let db = {};
try {
    db = JSON.parse(fs.readFileSync(DB_PATH, 'utf8'));
    console.log(`✅ Loaded db.json:`);
    console.log(`   Routes: ${db.getAllBusRoutes?.length ?? 0}`);
    console.log(`   Stops : ${db.getAllBusStops?.length ?? 0}`);
    console.log(`   Buses : ${db.getAllBuses?.length ?? 0}`);
} catch (e) {
    console.error('❌ Failed to read data/db.json:', e.message);
    process.exit(1);
}

// ─── In-memory live state: Map<busId, LiveEntry> ─────────────────────────────
const busLiveState = new Map();

// Pre-seed from static DB so passengers immediately see bus positions
if (Array.isArray(db.getAllBuses)) {
    for (const bus of db.getAllBuses) {
        // db.json bus schema: { id, route_id, headsign, city, lat, lon }
        if (bus.id && bus.lat != null) {
            busLiveState.set(bus.id, {
                busId: bus.id,
                driverId: null,
                latitude: bus.lat,
                longitude: bus.lon,
                speedKmph: 0,
                headingDegree: 0,
                accuracyMeters: 10,
                locationSource: 'STATIC',
                satelliteCount: null,
                timestampUnix: Date.now(),
                batteryPercentage: 100,
                networkType: 'UNKNOWN',
                confidenceFlag: null,
                routeNo: bus.route_id ?? null,
            });
        }
    }
    console.log(`   ⚡ Pre-seeded ${busLiveState.size} buses from static DB.`);
}

// ─── Express + HTTP server ────────────────────────────────────────────────────
const app = express();
const server = http.createServer(app);

app.use(cors());
app.use(express.json());

// ─── Response helpers ─────────────────────────────────────────────────────────
const ok = (data, msg = 'Success') => ({ success: true, message: msg, data });
const err = (msg = 'Not found', d = null) => ({ success: false, message: msg, data: d });

// ─── Auth endpoints (Mocked) ──────────────────────────────────────────────────
app.post('/auth/registerUser', (req, res) => {
    const { email, password, name, phone, userType } = req.body;
    console.log(`[POST] registerUser → ${email} (${userType || 'passenger'})`);

    // Simulate generic success returning a mocked token
    res.json(ok({
        token: "mock-jwt-token-7a8b9c",
        userType: userType || "passenger"
    }, "Registration successful"));
});

app.post('/auth/signInUser', (req, res) => {
    const { email, password } = req.body;
    console.log(`[POST] signInUser → ${email}`);

    // Determine user type from email just so we can test both flows locally
    const isDriver = email.toLowerCase().includes('driver');

    res.json(ok({
        token: "mock-jwt-token-1x2y3z",
        userType: isDriver ? "driver" : "passenger"
    }, "Login successful"));
});

// ─── BusRoute endpoints ───────────────────────────────────────────────────────
app.get('/busRoute/getAllBusRoutes', (req, res) => {
    const data = db.getAllBusRoutes ?? [];
    console.log(`[GET] getAllBusRoutes → ${data.length}`);
    res.json(ok(data));
});

app.get('/busRoute/getBusRoute', (req, res) => {
    const { routeNo } = req.query;
    const route = (db.getAllBusRoutes ?? []).find(r => r.short_name === routeNo || r.id === routeNo);
    if (!route) return res.status(404).json(err(`Route not found: ${routeNo}`));
    console.log(`[GET] getBusRoute → ${routeNo}`);
    res.json(ok(route));
});

// ─── BusStop endpoints ────────────────────────────────────────────────────────
app.get('/busStop/getAllBusStops', (req, res) => {
    const data = db.getAllBusStops ?? [];
    console.log(`[GET] getAllBusStops → ${data.length}`);
    res.json(ok(data));
});

app.get('/busStop/getBusStop', (req, res) => {
    const { stopNo } = req.query;
    const stop = (db.getAllBusStops ?? []).find(s => s.stop_id === stopNo || s.stopNo === stopNo);
    if (!stop) return res.status(404).json(err(`Stop not found: ${stopNo}`));
    console.log(`[GET] getBusStop → ${stopNo}`);
    res.json(ok(stop));
});

app.get('/busStop/getNearbyBusStops', (req, res) => {
    const lat = parseFloat(req.query.lat);
    const lng = parseFloat(req.query.lng);
    const stops = db.getAllBusStops ?? [];
    // Return up to 20 closest stops (simple Euclidean sort — good enough for mock)
    const sorted = stops
        .filter(s => s.location?.lat && s.location?.lng)
        .map(s => ({ ...s, _dist: Math.hypot(s.location.lat - lat, s.location.lng - lng) }))
        .sort((a, b) => a._dist - b._dist)
        .slice(0, 20);
    console.log(`[GET] getNearbyBusStops (${lat.toFixed(4)}, ${lng.toFixed(4)}) → ${sorted.length}`);
    res.json(ok(sorted));
});

// ─── Bus endpoints ────────────────────────────────────────────────────────────
app.get('/bus/getAllBuses', (req, res) => {
    const merged = (db.getAllBuses ?? []).map(b => mergeWithLive(b));
    console.log(`[GET] getAllBuses → ${merged.length}`);
    res.json(ok(merged));
});

// db.json uses 'id' as vehicle number
app.get('/bus/getBusByVehicleNo', (req, res) => {
    const { vehNo } = req.query;
    const bus = (db.getAllBuses ?? []).find(b => b.id === vehNo);
    if (!bus) return res.status(404).json(err(`Bus not found: ${vehNo}`));
    res.json(ok(mergeWithLive(bus)));
});

// db.json uses 'route_id' to link bus → route
app.get('/bus/getBusesForRoute', (req, res) => {
    const { routeNo } = req.query;
    // route_id in db.json is like "hyderabad_47100"; short_name is "47100"
    const buses = (db.getAllBuses ?? [])
        .filter(b => b.route_id === routeNo
            || b.route_id?.endsWith(`_${routeNo}`)
            || b.route_id === routeNo)
        .map(b => mergeWithLive(b));
    console.log(`[GET] getBusesForRoute(${routeNo}) → ${buses.length}`);
    res.json(ok(buses));
});

app.get('/bus/getBusesForStop', (req, res) => {
    const { stopNo } = req.query;
    const stop = (db.getAllBusStops ?? []).find(s => s.stop_id === stopNo || s.id === stopNo);
    const routeIds = stop?.routes ?? [];
    const buses = (db.getAllBuses ?? [])
        .filter(b => routeIds.includes(b.route_id))
        .map(b => mergeWithLive(b));
    console.log(`[GET] getBusesForStop(${stopNo}) → ${buses.length}`);
    res.json(ok(buses));
});

// db.json buses have flat lat/lon fields at the top level
app.get('/bus/getNearbyBuses', (req, res) => {
    const lat = parseFloat(req.query.lat);
    const lng = parseFloat(req.query.lng);
    const buses = (db.getAllBuses ?? [])
        .map(b => mergeWithLive(b))
        .filter(b => b.location?.lat != null && b.location?.lng != null)
        .map(b => ({ ...b, _dist: Math.hypot(b.location.lat - lat, b.location.lng - lng) }))
        .sort((a, b) => a._dist - b._dist)
        .slice(0, 15)
        .map(({ _dist, ...b }) => b);  // strip internal _dist field
    console.log(`[GET] getNearbyBuses (${lat.toFixed(4)}, ${lng.toFixed(4)}) → ${buses.length}`);
    res.json(ok(buses));
});

// ─── Tracking REST endpoints ──────────────────────────────────────────────────

// Single telemetry packet from driver app
app.post('/tracking/location', (req, res) => {
    const packet = req.body;
    if (!packet?.busId) {
        return res.status(400).json(err('busId is required'));
    }
    ingestPacket(packet);
    console.log(`[POST] tracking/location busId=${packet.busId} ` +
        `(${packet.latitude?.toFixed(5)}, ${packet.longitude?.toFixed(5)}) ` +
        `${packet.speedKmph?.toFixed(1)} km/h`);
    res.json(ok(null, 'Packet received'));
});

// Bulk offline sync from driver app
app.post('/tracking/location/bulk', (req, res) => {
    const packets = req.body;
    if (!Array.isArray(packets) || packets.length === 0) {
        return res.status(400).json(err('Expected non-empty array'));
    }

    // Per-bus keep only the most recent packet to avoid replaying stale history
    const latestPerBus = new Map();
    for (const p of packets) {
        if (!p.busId) continue;
        const ex = latestPerBus.get(p.busId);
        if (!ex || p.timestampUnix > ex.timestampUnix) latestPerBus.set(p.busId, p);
    }

    const toUpdate = Array.from(latestPerBus.values());
    for (const p of toUpdate) ingestPacket(p, true);

    // After batch, fire bus:routeUpdated to each affected route room
    const routesUpdated = new Set(toUpdate.map(p => busLiveState.get(p.busId)?.routeNo).filter(Boolean));
    for (const routeNo of routesUpdated) {
        userNs.to(`route:${routeNo}`).emit('bus:routeUpdated', getBusesForRoute(routeNo));
    }

    console.log(`[POST] tracking/location/bulk — ${packets.length} pkts, ${toUpdate.length} buses, ${routesUpdated.size} routes broadcast`);
    res.json(ok(null, `${packets.length} packets synced`));
});

// Live snapshot (useful for debugging / admin dashboards)
app.get('/tracking/live', (req, res) => {
    const snapshot = Array.from(busLiveState.values()).filter(b => b.latitude != null);
    res.json(ok(snapshot));
});

// Health check
app.get('/health', (req, res) => {
    res.json({
        status: 'healthy',
        activeSessions: busLiveState.size,
        timestamp: new Date().toISOString(),
    });
});

// 404 fallback
app.use((req, res) => {
    console.warn(`[404] ${req.method} ${req.url}`);
    res.status(404).json(err(`Not found: ${req.method} ${req.url}`));
});

// ─── Socket.IO ────────────────────────────────────────────────────────────────
const io = new Server(server, {
    cors: { origin: '*' },
    transports: ['websocket', 'polling'],
});

// /user namespace — Android connects with: IO.socket("${socketBaseUrl}/user?token=$token")
const userNs = io.of('/user');

userNs.on('connection', (socket) => {
    const token = socket.handshake.query.token;
    console.log(`[Socket ⚡] Connected  id=${socket.id}  token=${token?.substring(0, 20)}...`);

    // user:joinRoute — passenger selects a route to watch
    socket.on('user:joinRoute', (data) => {
        try {
            const routeNo = (typeof data === 'string') ? data : data?.routeNo;
            if (!routeNo) { socket.emit('error', { message: 'routeNo required' }); return; }

            // Leave old route rooms
            for (const room of socket.rooms) {
                if (room !== socket.id && room.startsWith('route:')) {
                    socket.leave(room);
                    console.log(`[Socket] ${socket.id} left ${room}`);
                }
            }

            socket.join(`route:${routeNo}`);
            console.log(`[Socket] ${socket.id} joined route:${routeNo}`);

            // Send current state immediately
            const buses = getBusesForRoute(routeNo);
            socket.emit('user:routeJoined', buses);
            console.log(`[Socket] user:routeJoined → ${buses.length} buses on ${routeNo}`);
        } catch (e) {
            console.error('[Socket] user:joinRoute error:', e.message);
        }
    });

    socket.on('disconnect', (reason) => {
        console.log(`[Socket ❌] Disconnected  id=${socket.id}  reason=${reason}`);
    });
});

// ─── Helpers ──────────────────────────────────────────────────────────────────

/**
 * Ingest a TrackingPacket from the driver:
 * - Updates in-memory live state
 * - Emits bus:locationUpdated to the route room (unless isBulk)
 */
function ingestPacket(packet, isBulk = false) {
    // db.json 'id' field is the vehicle number / busId
    const staticBus = (db.getAllBuses ?? []).find(b => b.id === packet.busId);
    const routeNo = packet.routeNo ?? staticBus?.route_id ?? busLiveState.get(packet.busId)?.routeNo ?? null;

    const prev = busLiveState.get(packet.busId) ?? {};
    const updated = { ...prev, ...packet, routeNo, receivedAt: Date.now() };
    busLiveState.set(packet.busId, updated);

    if (isBulk) return; // bulk caller handles broadcast

    const payload = buildBusPayload(updated, staticBus);
    if (routeNo) {
        userNs.to(`route:${routeNo}`).emit('bus:locationUpdated', payload);
        console.log(`[Socket] bus:locationUpdated → route:${routeNo} busId=${packet.busId}`);
    } else {
        // route unknown — broadcast to ALL connected consumers
        userNs.emit('bus:locationUpdated', payload);
        console.log(`[Socket] bus:locationUpdated (broadcast) busId=${packet.busId}`);
    }
}

/**
 * Get all buses on a given route (by route_id or short_name like "47100"),
 * merged with their live coordinates.
 */
function getBusesForRoute(routeNo) {
    return (db.getAllBuses ?? [])
        .filter(b => b.route_id === routeNo || b.route_id?.endsWith(`_${routeNo}`))
        .map(b => buildBusPayload(busLiveState.get(b.id) ?? {}, b));
}

/** Merge static bus DB entry with live tracking state. */
function mergeWithLive(staticBus) {
    // db.json uses 'id' as the bus identifier
    const live = busLiveState.get(staticBus.id);
    if (!live || live.latitude == null) return buildBusPayload({}, staticBus);
    return buildBusPayload(live, staticBus);
}

/**
 * Build the unified Bus payload the Android app expects.
 * db.json schema: { id, route_id, headsign, city, lat, lon }
 * We normalise into a consistent shape with a nested `location` object,
 * plus an Android-friendly `vehNo` alias for the bus ID.
 */
function buildBusPayload(live, staticBus) {
    const base = staticBus ?? {};
    // db.json uses flat lat/lon; live state uses latitude/longitude
    const baseLat = base.lat ?? null;
    const baseLng = base.lon ?? null;
    return {
        // Preserve all original static fields
        ...base,
        // Android-normalised convenience aliases
        vehNo: base.id ?? live.busId,
        routeId: base.route_id ?? live.routeNo,
        // Nested location object consumed by map rendering
        location: {
            lat: live.latitude ?? baseLat,
            lng: live.longitude ?? baseLng,
            heading: live.headingDegree ?? 0,
            speed: live.speedKmph ?? 0,
            accuracy: live.accuracyMeters ?? 0,
            source: live.locationSource ?? 'STATIC',
            updatedAt: live.timestampUnix ?? null,
        },
        driver: live.driverId ?? null,
        battery: live.batteryPercentage ?? null,
        confidence: live.confidenceFlag ?? null,
    };
}

// ─── Listen ───────────────────────────────────────────────────────────────────
server.listen(PORT, HOST, () => {
    console.log(`\n🚀 CEBO Real-Time Server is live!`);
    console.log(`   REST API  → http://localhost:${PORT}`);
    console.log(`   Socket.IO → ws://localhost:${PORT}/user`);
    console.log(`\n📍 Quick tests:`);
    console.log(`   http://localhost:${PORT}/busRoute/getAllBusRoutes`);
    console.log(`   http://localhost:${PORT}/bus/getAllBuses`);
    console.log(`   http://localhost:${PORT}/tracking/live`);
    console.log(`   http://localhost:${PORT}/health`);
    console.log(`\n⏳ Waiting for Android app connections...\n`);
});
