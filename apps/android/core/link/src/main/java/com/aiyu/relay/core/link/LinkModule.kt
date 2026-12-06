package com.aiyu.relay.core.link

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

@Module
@InstallIn(SingletonComponent::class)
abstract class LinkModule {
    /** Each `:feature:<name>` adds its handler with `@IntoSet`; the set may be empty. */
    @Multibinds
    abstract fun featureHandlers(): Set<FeatureHandler>
}
