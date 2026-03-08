package com.example.bustrackingapp.feature_tracking.service

sealed class TrackingState {
    object Idle : TrackingState()
    data class Tracking(
        val busId: String,
        val driverId: String,
        val isStationary: Boolean = false,
        val lowBatteryAlertSent: Boolean = false,
        val autoStopWarningShown: Boolean = false
    ) : TrackingState()
    object Stopping : TrackingState()
}
