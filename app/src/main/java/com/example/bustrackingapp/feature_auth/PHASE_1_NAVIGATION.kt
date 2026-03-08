/**
 * CEBO Mobile App — Role-Based Home Screen Navigation
 * Phase 1: Passenger vs Driver app routing
 * 
 * After login, users are routed to their role-specific screen:
 * - Drivers → Tracking Console
 * - Passengers → Bus Map
 */

package com.example.bustrackingapp.feature_home.presentation

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.example.bustrackingapp.core.domain.repository.UserPrefsRepository
import com.example.bustrackingapp.feature_auth.presentation.LoginScreen
import com.example.bustrackingapp.feature_bus.presentation.BusMapScreen
import com.example.bustrackingapp.feature_tracking.presentation.TrackingConsoleScreen
import javax.inject.Inject

/**
 * HomeScreenNavigation
 * 
 * Composable that determines which screen to show based on:
 * 1. Authentication status (token exists)
 * 2. User role (driver/passenger)
 */
@Composable
fun HomeScreenNavigation(
    navController: NavController,
    userPrefsRepository: UserPrefsRepository
) {
    // Collect authentication state
    val token by userPrefsRepository.getToken.collectAsState(initial = "")
    val userRole by userPrefsRepository.getUserRole.collectAsState(initial = "")

    when {
        // Case 1: No token → Show login
        token.isBlank() -> {
            LoginScreen(navController = navController)
        }

        // Case 2: Token exists but role not loaded → Show loading
        token.isNotBlank() && userRole.isBlank() -> {
            CircularProgressIndicator()
        }

        // Case 3: Driver role → Show tracking console
        userRole == "driver" -> {
            TrackingConsoleScreen(navController = navController)
        }

        // Case 4: Passenger role → Show bus map
        userRole == "passenger" -> {
            BusMapScreen(navController = navController)
        }

        // Case 5: Unknown role → Show error
        else -> {
            ErrorScreen(
                message = "Unknown user role: $userRole",
                onRetry = {
                    // Clear tokens and show login
                    userPrefsRepository.clearTokens()
                    navController.navigate("login") {
                        popUpTo("home") { inclusive = true }
                    }
                }
            )
        }
    }
}

---

/**
 * CEBO Mobile App — Enhanced Login ViewModel
 * Phase 1: Save user role on successful login
 */

package com.example.bustrackingapp.feature_auth.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.bustrackingapp.core.domain.repository.UserPrefsRepository
import com.example.bustrackingapp.feature_auth.data.remote.api.AuthApiService
import com.example.bustrackingapp.feature_auth.data.remote.api.LoginRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authService: AuthApiService,
    private val userPrefsRepository: UserPrefsRepository
) : ViewModel() {

    private val _state = MutableStateFlow<LoginUiState>(LoginUiState.Initial)
    val state = _state.asStateFlow()

    fun login(email: String, password: String) {
        viewModelScope.launch {
            _state.value = LoginUiState.Loading

            try {
                // Call login API
                val response = authService.login(
                    LoginRequest(email = email, password = password)
                )

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null) {
                        // ═══════════════════════════════════════════════════════
                        // CRITICAL FIX #3: Save token with expiry information
                        // ═══════════════════════════════════════════════════════

                        // Save access token (with expiry)
                        userPrefsRepository.saveToken(
                            body.accessToken,
                            body.expiresIn
                        )

                        // Save refresh token for token renewal
                        userPrefsRepository.saveRefreshToken(body.refreshToken)

                        // Save user role for navigation
                        userPrefsRepository.saveUserRole(body.role)

                        // Save user ID
                        userPrefsRepository.saveUserId(body.userId)

                        _state.value = LoginUiState.Success(
                            userId = body.userId,
                            role = body.role,
                            name = body.name
                        )
                    } else {
                        _state.value = LoginUiState.Error("Empty response body")
                    }
                } else {
                    _state.value = LoginUiState.Error(
                        "Login failed: ${response.code()} ${response.message()}"
                    )
                }
            } catch (e: Exception) {
                _state.value = LoginUiState.Error(
                    "Login error: ${e.message}"
                )
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            userPrefsRepository.clearTokens()
            _state.value = LoginUiState.Initial
        }
    }
}

sealed class LoginUiState {
    object Initial : LoginUiState()
    object Loading : LoginUiState()
    data class Success(
        val userId: String,
        val role: String,
        val name: String
    ) : LoginUiState()
    data class Error(val message: String) : LoginUiState()
}

---

/**
 * CEBO Mobile App — Tracking Console (Driver Only)
 * Phase 1: Shows tracking status and controls
 */

package com.example.bustrackingapp.feature_tracking.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController

@Composable
fun TrackingConsoleScreen(
    navController: NavController,
    viewModel: TrackingConsoleViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.TopStart
    ) {
        Column {
            // Header
            Text(
                text = "🚌 Driver Tracking Console",
                style = MaterialTheme.typography.headlineMedium
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Tracking Status
            when (state) {
                is TrackingState.Idle -> {
                    Button(onClick = { viewModel.startTracking() }) {
                        Text("Start Tracking")
                    }
                }

                is TrackingState.Tracking -> {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Status: Tracking Active")
                            Text("Speed: ${(state as TrackingState.Tracking).speed} km/h")
                            Text("Latitude: ${(state as TrackingState.Tracking).latitude}")
                            Text("Longitude: ${(state as TrackingState.Tracking).longitude}")
                            Text("Accuracy: ${(state as TrackingState.Tracking).accuracy}m")

                            Spacer(modifier = Modifier.height(16.dp))

                            Button(
                                onClick = { viewModel.stopTracking() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text("Stop Tracking")
                            }
                        }
                    }
                }

                is TrackingState.Error -> {
                    Text(
                        text = "Error: ${(state as TrackingState.Error).message}",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Logout Button
            Button(
                onClick = { viewModel.logout() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary
                )
            ) {
                Text("Logout")
            }
        }
    }
}

---

/**
 * CEBO Mobile App — Bus Map Screen (Passenger Only)
 * Phase 1: Shows live bus locations
 */

package com.example.bustrackingapp.feature_bus.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController

@Composable
fun BusMapScreen(
    navController: NavController,
    viewModel: BusMapViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.TopStart
    ) {
        Column {
            // Header
            Text(
                text = "🗺️ Live Bus Map",
                style = MaterialTheme.typography.headlineMedium
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Map Area
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(400.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Box(contentAlignment = Alignment.Center) {
                    // TODO: Integrate Google Maps or Osmdroid
                    Text("Map rendering here")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Bus List
            when (state) {
                is BusMapState.Loading -> {
                    CircularProgressIndicator()
                }

                is BusMapState.Success -> {
                    val buses = (state as BusMapState.Success).buses
                    Text("Buses nearby: ${buses.size}")
                    // TODO: Show bus list
                }

                is BusMapState.Error -> {
                    Text(
                        text = "Error: ${(state as BusMapState.Error).message}",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Logout Button
            Button(
                onClick = { viewModel.logout() }
            ) {
                Text("Logout")
            }
        }
    }
}

---

/**
 * Login ViewModel with role-based navigation
 */

package com.example.bustrackingapp.feature_auth.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.bustrackingapp.core.domain.repository.UserPrefsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RoleBasedNavigationViewModel @Inject constructor(
    private val userPrefsRepository: UserPrefsRepository
) : ViewModel() {

    private val _navigationEvent = MutableSharedFlow<NavigationEvent>()
    val navigationEvent = _navigationEvent.asSharedFlow()

    fun navigateBasedOnRole() {
        viewModelScope.launch {
            userPrefsRepository.getUserRole.collect { role ->
                val event = when (role) {
                    "driver" -> NavigationEvent.NavigateToTracking
                    "passenger" -> NavigationEvent.NavigateToBusMap
                    else -> NavigationEvent.NavigateToLogin
                }
                _navigationEvent.emit(event)
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            userPrefsRepository.clearTokens()
            _navigationEvent.emit(NavigationEvent.NavigateToLogin)
        }
    }
}

sealed class NavigationEvent {
    object NavigateToLogin : NavigationEvent()
    object NavigateToTracking : NavigationEvent()
    object NavigateToBusMap : NavigationEvent()
}
