package com.example.bustrackingapp.feature_auth.domain.repository

import com.example.bustrackingapp.core.data.remote.dto.ApiResponse
import com.example.bustrackingapp.feature_auth.data.remote.dto.response.AuthResponse
import com.example.bustrackingapp.feature_auth.data.remote.dto.request.SignInUserRequest
import com.example.bustrackingapp.feature_auth.data.remote.dto.request.SignUpUserRequest
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseUser

interface AuthRepository {
    suspend fun signInUser(requestBody : SignInUserRequest) : ApiResponse<AuthResponse>
    suspend fun signUpUser(requestBody : SignUpUserRequest) : ApiResponse<AuthResponse>
    
    // Firebase Auth
    suspend fun signInWithGoogle(credential: AuthCredential): Result<FirebaseUser?>
    fun getCurrentUser(): FirebaseUser?
    fun signOut()
}
