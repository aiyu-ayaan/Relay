package com.aiyu.relay

import com.aiyu.relay.core.model.AppEnv
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal object EnvModule {
    @Provides
    fun env() = AppEnv(dev = BuildConfig.DEV, defaultPort = BuildConfig.DEFAULT_PORT, mdnsType = BuildConfig.MDNS_TYPE)
}
