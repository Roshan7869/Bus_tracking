package com.example.bustrackingapp.core.util

import com.example.bustrackingapp.BuildConfig
import com.example.bustrackingapp.core.data.remote.dto.ApiResponse
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import retrofit2.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

abstract class ApiHandler {

    private val logger = LoggerUtil(c = "ApiHandler")

    fun <T> makeRequest(
        apiCall: suspend () -> ApiResponse<T>,
        onSuccess: (suspend (T) -> Unit)? = null,
    ): Flow<Resource<T>> = flow {

        try {
            emit(Resource.Loading())

            val apiResponse = apiCall()

            if (BuildConfig.DEBUG) {
                logger.info("res : $apiResponse")
            }

            val data = apiResponse.data

            if (data != null) {
                onSuccess?.invoke(data)
                emit(Resource.Success(data, apiResponse.message))
            } else {
                emit(Resource.Error(apiResponse.message ?: "Empty response data"))
            }

        } catch (e: HttpException) {
            val errorBody = e.response()?.errorBody()?.string()
            val errorResponse = runCatching {
                Gson().fromJson(errorBody, ApiResponse::class.java)
            }.getOrNull()

            if (BuildConfig.DEBUG) {
                logger.error("HttpException $errorResponse")
            }

            val message = errorResponse?.message ?: e.message ?: e.toString()
            emit(Resource.Error(message))

        } catch (e: IOException) {
            if (BuildConfig.DEBUG) {
                logger.error("IOException ${e.message}")
            }

            val message = when (e) {
                is UnknownHostException -> "Server not found. Check DNS or IP address."
                is ConnectException -> "Connection refused. Is the mock server running?"
                is SocketTimeoutException -> "Connection timed out. Server is too slow."
                else -> "Network error — check your connection"
            }
            emit(Resource.Error(message))

        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                logger.error("Exception $e")
            }
            emit(Resource.Error(e.message ?: e.toString()))
        }
    }
}
