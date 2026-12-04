package kr.opsalert.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kr.opsalert.data.db.AppDatabase
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME)
            .addCallback(AppDatabase.seedCallback)
            .addMigrations(kr.opsalert.data.db.Migrations.MIGRATION_2_3)
            .build()

    @Provides fun categoryDao(db: AppDatabase) = db.categoryDao()
    @Provides fun templateDao(db: AppDatabase) = db.templateDao()
    @Provides fun messageDao(db: AppDatabase) = db.messageDao()
    @Provides fun alertDao(db: AppDatabase) = db.alertDao()
    @Provides fun levelConfigDao(db: AppDatabase) = db.levelConfigDao()
    @Provides fun tagDao(db: AppDatabase) = db.tagDao()
    @Provides fun conditionDao(db: AppDatabase) = db.conditionDao()
    @Provides fun baselineDao(db: AppDatabase) = db.baselineDao()
    @Provides fun incidentDao(db: AppDatabase) = db.incidentDao()
    @Provides fun blackoutDao(db: AppDatabase) = db.blackoutDao()
    @Provides fun dashboardDao(db: AppDatabase) = db.dashboardDao()
}
