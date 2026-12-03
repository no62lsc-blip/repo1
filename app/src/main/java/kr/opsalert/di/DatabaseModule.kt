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
            .build()

    @Provides fun categoryDao(db: AppDatabase) = db.categoryDao()
    @Provides fun templateDao(db: AppDatabase) = db.templateDao()
    @Provides fun levelRuleDao(db: AppDatabase) = db.levelRuleDao()
    @Provides fun messageDao(db: AppDatabase) = db.messageDao()
    @Provides fun alertDao(db: AppDatabase) = db.alertDao()
    @Provides fun levelConfigDao(db: AppDatabase) = db.levelConfigDao()
    @Provides fun tagDao(db: AppDatabase) = db.tagDao()
}
