package com.example.cardrecognition.di

import com.example.cardrecognition.card.NfcIsoDepTransport
import com.example.cardrecognition.card.SimulatorBridgeTransport
import com.example.cardrecognition.data.remote.VaultApiClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideSimulatorTransport(
        okHttpClient: OkHttpClient,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): SimulatorBridgeTransport = SimulatorBridgeTransport(okHttpClient, ioDispatcher)

    @Provides
    @Singleton
    fun provideNfcTransport(
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): NfcIsoDepTransport = NfcIsoDepTransport(ioDispatcher)

    @Provides
    @Singleton
    fun provideVaultApiClient(
        okHttpClient: OkHttpClient,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): VaultApiClient = VaultApiClient(okHttpClient, ioDispatcher)
}
