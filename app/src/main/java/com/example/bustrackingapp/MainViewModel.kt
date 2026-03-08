package com.example.bustrackingapp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.bustrackingapp.core.domain.repository.UserPrefsRepository
import com.example.bustrackingapp.core.presentation.navigation.ScreenRoutes
import com.example.bustrackingapp.core.util.Constants
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val userPrefsRepository: UserPrefsRepository,
) : ViewModel() {

    private val _startupRoute = MutableStateFlow(ScreenRoutes.SplashScreen.route)
    val startupRoute: StateFlow<String> = _startupRoute.asStateFlow()

    private val _userType = MutableStateFlow(Constants.UserType.passenger)
    val userType: StateFlow<String> = _userType.asStateFlow()

    init {
        resolveStartupRoute()
    }

    private fun resolveStartupRoute() {
        viewModelScope.launch {
            // Read token and userType once from DataStore (first emission)
            userPrefsRepository.getToken.collect { token ->
                _startupRoute.value = if (token.isNotBlank()) {
                    ScreenRoutes.DashboardScreen.route
                } else {
                    ScreenRoutes.AuthScreen.route
                }
                // Stop collecting after first value — we only need the startup state
                return@collect
            }
        }
        viewModelScope.launch {
            userPrefsRepository.getUserType.collect { savedType ->
                _userType.value = savedType.ifBlank { Constants.UserType.passenger }
                return@collect
            }
        }
    }
}
