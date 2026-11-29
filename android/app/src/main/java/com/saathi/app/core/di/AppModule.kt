package com.saathi.app.core.di

import android.content.Context
import androidx.room.Room
import com.saathi.app.BuildConfig
import com.saathi.app.core.database.CareContactDao
import com.saathi.app.core.database.ReminderDao
import com.saathi.app.core.database.SaathiDatabase
import com.saathi.app.core.database.SyncMutationDao
import com.saathi.app.core.database.WellnessCheckinDao
import com.saathi.app.core.network.AuthInterceptor
import com.saathi.app.core.network.SaathiApiService
import com.saathi.app.core.network.TokenAuthenticator
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        authInterceptor: AuthInterceptor,
        tokenAuthenticator: TokenAuthenticator,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .authenticator(tokenAuthenticator)
        .addInterceptor(
            HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            }
        )
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideApiService(client: OkHttpClient, json: Json): SaathiApiService =
        Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SaathiApiService::class.java)

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SaathiDatabase =
        Room.databaseBuilder(context, SaathiDatabase::class.java, "saathi.db").build()

    @Provides
    fun provideReminderDao(db: SaathiDatabase): ReminderDao = db.reminderDao()

    @Provides
    fun provideCareContactDao(db: SaathiDatabase): CareContactDao = db.careContactDao()

    @Provides
    fun provideWellnessCheckinDao(db: SaathiDatabase): WellnessCheckinDao = db.wellnessCheckinDao()

    @Provides
    fun provideSyncMutationDao(db: SaathiDatabase): SyncMutationDao = db.syncMutationDao()
}
