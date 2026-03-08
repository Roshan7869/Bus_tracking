package com.example.bustrackingapp.feature_tracking.data.repository

import com.example.bustrackingapp.feature_tracking.domain.model.TrackingPacket
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseTrackingRepository @Inject constructor(
    private val database: FirebaseDatabase
) {
    private val trackingRef = database.getReference("live_tracking")

    suspend fun updateLocation(packet: TrackingPacket): Result<Unit> {
        return try {
            trackingRef.child(packet.busId).setValue(packet).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun observeBusLocation(busId: String) = trackingRef.child(busId)
}
