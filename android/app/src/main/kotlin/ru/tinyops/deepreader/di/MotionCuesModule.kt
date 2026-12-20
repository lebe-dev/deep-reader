package ru.tinyops.deepreader.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import ru.tinyops.deepreader.ui.motioncues.AndroidMotionSensorBridge
import ru.tinyops.deepreader.ui.motioncues.MotionSensorBridge

/** Provides motion sensor bindings for the vehicle motion cues overlay. */
@Module
@InstallIn(SingletonComponent::class)
abstract class MotionCuesModule {
    @Binds
    @Singleton
    abstract fun bindMotionSensorBridge(impl: AndroidMotionSensorBridge): MotionSensorBridge
}
