/**
 * CEBO Backend — Authentication Routes
 * Phase 1: User Authentication + JWT Token Management
 * 
 * Implements:
 * - User registration (driver/passenger)
 * - Login with JWT tokens
 * - Token refresh mechanism
 * - Role-based access control
 */

const express = require('express');
const jwt = require('jsonwebtoken');
const bcrypt = require('bcrypt');
const router = express.Router();

// MongoDB User Model (Mongoose example)
const UserSchema = new mongoose.Schema({
  userId: {
    type: String,
    unique: true,
    required: true,
  },
  name: {
    type: String,
    required: true,
  },
  email: {
    type: String,
    unique: true,
    required: true,
  },
  password: {
    type: String,
    required: true,
  },
  role: {
    type: String,
    enum: ['driver', 'passenger'],
    required: true,
  },
  // Driver-specific fields
  busNumber: String,
  routeId: String,
  driverId: String,
  phone: String,
  
  // Account status
  status: {
    type: String,
    enum: ['active', 'inactive', 'suspended'],
    default: 'active',
  },
  
  createdAt: {
    type: Date,
    default: Date.now,
  },
  lastLogin: Date,
});

const User = mongoose.model('User', UserSchema);

// Environment variables
const JWT_SECRET = process.env.JWT_SECRET || 'your-secret-key';
const REFRESH_SECRET = process.env.REFRESH_SECRET || 'your-refresh-secret';
const ACCESS_TOKEN_EXPIRY = '1h';        // 1 hour
const REFRESH_TOKEN_EXPIRY = '7d';       // 7 days

// ═══════════════════════════════════════════════════════════════════════════
// 1. USER REGISTRATION
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/auth/register
 * 
 * Register a new user (driver or passenger)
 * 
 * Request body:
 * {
 *   name: string,
 *   email: string,
 *   password: string,
 *   role: 'driver' | 'passenger',
 *   busNumber?: string (driver only),
 *   driverId?: string (driver only),
 *   phone?: string (optional)
 * }
 */
router.post('/register', async (req, res) => {
  try {
    const { name, email, password, role, busNumber, driverId, phone } = req.body;

    // Validation
    if (!name || !email || !password || !role) {
      return res.status(400).json({
        error: 'Missing required fields: name, email, password, role',
      });
    }

    if (!['driver', 'passenger'].includes(role)) {
      return res.status(400).json({
        error: 'Invalid role. Must be "driver" or "passenger"',
      });
    }

    // Check if user already exists
    const existingUser = await User.findOne({ email });
    if (existingUser) {
      return res.status(409).json({
        error: 'User with this email already exists',
      });
    }

    // Hash password
    const hashedPassword = await bcrypt.hash(password, 10);

    // Generate userId
    const userIdPrefix = role === 'driver' ? 'DRV' : 'PSG';
    const userId = `${userIdPrefix}_${Date.now()}`;

    // Create user
    const user = new User({
      userId,
      name,
      email,
      password: hashedPassword,
      role,
      ...(role === 'driver' && {
        busNumber,
        driverId,
      }),
      phone,
    });

    await user.save();

    return res.status(201).json({
      message: 'User registered successfully',
      userId,
      role,
    });
  } catch (error) {
    console.error('Registration error:', error);
    return res.status(500).json({
      error: 'Registration failed',
      details: error.message,
    });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. LOGIN — Generate Tokens
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/auth/login
 * 
 * Authenticate user and return JWT tokens
 * 
 * Request body:
 * {
 *   email: string,
 *   password: string
 * }
 * 
 * Response:
 * {
 *   accessToken: string (1 hour expiry),
 *   refreshToken: string (7 day expiry),
 *   expiresIn: number (seconds),
 *   userId: string,
 *   role: 'driver' | 'passenger',
 *   name: string
 * }
 */
router.post('/login', async (req, res) => {
  try {
    const { email, password } = req.body;

    // Validation
    if (!email || !password) {
      return res.status(400).json({
        error: 'Missing required fields: email, password',
      });
    }

    // Find user
    const user = await User.findOne({ email });
    if (!user) {
      return res.status(401).json({
        error: 'Invalid email or password',
      });
    }

    // Check status
    if (user.status !== 'active') {
      return res.status(403).json({
        error: `Account is ${user.status}`,
      });
    }

    // Verify password
    const passwordMatch = await bcrypt.compare(password, user.password);
    if (!passwordMatch) {
      return res.status(401).json({
        error: 'Invalid email or password',
      });
    }

    // Generate tokens
    const accessToken = jwt.sign(
      {
        userId: user.userId,
        email: user.email,
        role: user.role,
      },
      JWT_SECRET,
      { expiresIn: ACCESS_TOKEN_EXPIRY }
    );

    const refreshToken = jwt.sign(
      {
        userId: user.userId,
      },
      REFRESH_SECRET,
      { expiresIn: REFRESH_TOKEN_EXPIRY }
    );

    // Update last login
    await User.updateOne(
      { userId: user.userId },
      { lastLogin: new Date() }
    );

    return res.json({
      accessToken,
      refreshToken,
      expiresIn: 3600,  // 1 hour in seconds
      userId: user.userId,
      role: user.role,
      name: user.name,
      busNumber: user.busNumber,
      driverId: user.driverId,
    });
  } catch (error) {
    console.error('Login error:', error);
    return res.status(500).json({
      error: 'Login failed',
      details: error.message,
    });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 3. TOKEN REFRESH (CRITICAL FIX #3)
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/auth/refresh
 * 
 * Refresh access token using refresh token
 * 
 * Request body:
 * {
 *   refreshToken: string
 * }
 * 
 * Response:
 * {
 *   accessToken: string (new),
 *   refreshToken: string (same or new),
 *   expiresIn: number (seconds)
 * }
 */
router.post('/refresh', async (req, res) => {
  try {
    const { refreshToken } = req.body;

    if (!refreshToken) {
      return res.status(400).json({
        error: 'Missing refreshToken',
      });
    }

    // Verify refresh token
    let decoded;
    try {
      decoded = jwt.verify(refreshToken, REFRESH_SECRET);
    } catch (error) {
      if (error.name === 'TokenExpiredError') {
        return res.status(401).json({
          error: 'Refresh token expired. Please login again.',
        });
      }
      return res.status(401).json({
        error: 'Invalid refresh token',
      });
    }

    // Find user
    const user = await User.findOne({ userId: decoded.userId });
    if (!user || user.status !== 'active') {
      return res.status(401).json({
        error: 'User not found or account inactive',
      });
    }

    // Generate new access token
    const newAccessToken = jwt.sign(
      {
        userId: user.userId,
        email: user.email,
        role: user.role,
      },
      JWT_SECRET,
      { expiresIn: ACCESS_TOKEN_EXPIRY }
    );

    // Optionally generate new refresh token
    const newRefreshToken = jwt.sign(
      {
        userId: user.userId,
      },
      REFRESH_SECRET,
      { expiresIn: REFRESH_TOKEN_EXPIRY }
    );

    return res.json({
      accessToken: newAccessToken,
      refreshToken: newRefreshToken,
      expiresIn: 3600,  // 1 hour in seconds
    });
  } catch (error) {
    console.error('Token refresh error:', error);
    return res.status(500).json({
      error: 'Token refresh failed',
      details: error.message,
    });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 4. LOGOUT (Optional)
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/auth/logout
 * 
 * Logout user (invalidate tokens on client side)
 * Note: JWT tokens are stateless, so logout is mainly a client operation
 */
router.post('/logout', (req, res) => {
  return res.json({
    message: 'Logged out successfully. Clear tokens on client.',
  });
});

// ═══════════════════════════════════════════════════════════════════════════
// 5. MIDDLEWARE — Verify JWT Token
// ═══════════════════════════════════════════════════════════════════════════

/**
 * Middleware to verify JWT token
 * Usage: router.get('/protected', verifyToken, handler)
 */
const verifyToken = (req, res, next) => {
  const authHeader = req.headers.authorization;
  if (!authHeader) {
    return res.status(401).json({
      error: 'Missing authorization header',
    });
  }

  const token = authHeader.split(' ')[1];  // "Bearer <token>"
  if (!token) {
    return res.status(401).json({
      error: 'Invalid authorization header format',
    });
  }

  try {
    const decoded = jwt.verify(token, JWT_SECRET);
    req.user = decoded;
    next();
  } catch (error) {
    if (error.name === 'TokenExpiredError') {
      return res.status(401).json({
        error: 'Access token expired. Please refresh.',
      });
    }
    return res.status(401).json({
      error: 'Invalid token',
    });
  }
};

// ═══════════════════════════════════════════════════════════════════════════
// 6. MIDDLEWARE — Verify User Role
// ═══════════════════════════════════════════════════════════════════════════

/**
 * Middleware to verify user role
 * Usage: router.get('/driver-only', verifyToken, verifyRole('driver'), handler)
 */
const verifyRole = (allowedRoles) => {
  return (req, res, next) => {
    if (!req.user) {
      return res.status(401).json({
        error: 'User not authenticated',
      });
    }

    if (!allowedRoles.includes(req.user.role)) {
      return res.status(403).json({
        error: `Access denied. Required roles: ${allowedRoles.join(', ')}`,
      });
    }

    next();
  };
};

// ═══════════════════════════════════════════════════════════════════════════
// 7. PROTECTED ROUTE EXAMPLE
// ═══════════════════════════════════════════════════════════════════════════

/**
 * GET /api/auth/me
 * Get current user profile
 */
router.get('/me', verifyToken, async (req, res) => {
  try {
    const user = await User.findOne({ userId: req.user.userId });
    if (!user) {
      return res.status(404).json({
        error: 'User not found',
      });
    }

    return res.json({
      userId: user.userId,
      name: user.name,
      email: user.email,
      role: user.role,
      status: user.status,
      busNumber: user.busNumber,
      driverId: user.driverId,
      lastLogin: user.lastLogin,
    });
  } catch (error) {
    return res.status(500).json({
      error: 'Failed to get user profile',
    });
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 8. DRIVER-ONLY ROUTE EXAMPLE
// ═══════════════════════════════════════════════════════════════════════════

/**
 * POST /api/tracking/start
 * Start tracking (drivers only)
 */
router.post(
  '/tracking/start',
  verifyToken,
  verifyRole(['driver']),
  (req, res) => {
    return res.json({
      message: 'Tracking started',
      userId: req.user.userId,
    });
  }
);

// Export
module.exports = {
  router,
  verifyToken,
  verifyRole,
  User,
};
