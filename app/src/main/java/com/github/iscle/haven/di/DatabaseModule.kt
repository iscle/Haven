package com.github.iscle.haven.di

import android.content.Context
import androidx.room.Room
import com.github.iscle.haven.data.local.database.HavenDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    
    @Provides
    @Singleton
    fun provideHavenDatabase(
        @ApplicationContext context: Context
    ): HavenDatabase {
        return Room.databaseBuilder(
            context,
            HavenDatabase::class.java,
            "haven_database"
        )
        .addMigrations(HavenDatabase.MIGRATION_7_8)
        // Older development schemas have no migration path.
        .fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4, 5, 6)
        .build()
    }
    
    @Provides
    @Singleton
    fun provideWallpaperHistoryDao(
        database: HavenDatabase
    ) = database.wallpaperHistoryDao()
    
    @Provides
    @Singleton
    fun providePhotoRotationDao(
        database: HavenDatabase
    ) = database.photoRotationDao()
}



