package com.example.bustrackingapp.feature_auth.data.repository

import com.example.bustrackingapp.core.data.remote.dto.ApiResponse
import com.example.bustrackingapp.feature_auth.data.remote.api.AuthApiService
import com.example.bustrackingapp.feature_auth.data.remote.dto.response.AuthResponse
import com.example.bustrackingapp.feature_auth.data.remote.dto.request.SignInUserRequest
import com.example.bustrackingapp.feature_auth.data.remote.dto.request.SignUpUserRequest
import com.example.bustrackingapp.feature_auth.domain.repository.AuthRepository
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class AuthRepositoryImpl(
    private val authApiService: AuthApiService,
    private val firebaseAuth: FirebaseAuth,
    private val defaultDispatcher: CoroutineDispatcher
) : AuthRepository{

    override suspend fun signInUser(requestBody: SignInUserRequest): ApiResponse<AuthResponse> =  withContext(defaultDispatcher){
        authApiService.signInUser(requestBody)
    }

    override suspend fun signUpUser(requestBody: SignUpUserRequest): ApiResponse<AuthResponse> = withContext(defaultDispatcher){
        authApiService.signUpUser(requestBody)
    }

    override suspend fun signInWithGoogle(credential: AuthCredential): Result<FirebaseUser?> = withContext(defaultDispatcher) {
        try {
            val result = firebaseAuth.signInWithCredential(credential).await()
            Result.success(result.user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun getCurrentUser(): FirebaseUser? = firebaseAuth.currentUser

    override fun signOut() {
        firebaseAuth.signOut()
    }
}
