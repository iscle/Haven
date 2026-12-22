package com.github.iscle.haven.di

import com.github.iscle.haven.data.remote.KtorPhotoHttp
import com.github.iscle.haven.data.remote.PhotoHttp
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.DEFAULT
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class WeatherClient

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class GeocodingClient

/** Shared by the photo APIs (Unsplash, Pixabay, Picsum); each builds absolute URLs. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PhotoClient

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
    }

    @Provides
    fun providePhotoHttp(http: KtorPhotoHttp): PhotoHttp = http

    @Provides
    @Singleton
    @PhotoClient
    fun providePhotoHttpClient(): HttpClient = HttpClient(Android) {
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 20_000
            requestTimeoutMillis = 30_000
        }
        // No logging: the Pixabay key travels in the URL and Unsplash's in a header.
    }

    @Provides
    @Singleton
    @WeatherClient
    fun provideWeatherHttpClient(json: Json): HttpClient {
        return HttpClient(Android) {
            install(ContentNegotiation) {
                json(json)
            }
            install(Logging) {
                logger = Logger.DEFAULT
                level = LogLevel.INFO
            }
            defaultRequest {
                url("https://api.open-meteo.com/v1/")
            }
        }
    }

    @Provides
    @Singleton
    @GeocodingClient
    fun provideGeocodingHttpClient(json: Json): HttpClient {
        return HttpClient(Android) {
            install(ContentNegotiation) {
                json(json)
            }
            install(Logging) {
                logger = Logger.DEFAULT
                level = LogLevel.INFO
            }
            defaultRequest {
                url("https://geocoding-api.open-meteo.com/v1/")
            }
        }
    }
}

