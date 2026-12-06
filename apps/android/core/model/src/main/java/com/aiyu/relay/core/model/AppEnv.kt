package com.aiyu.relay.core.model

/**
 * The build flavor, provided by `:app` so library modules need no flavors of their own.
 * `dev` talks only to the desktop's dev profile; `prod` only to an installed Relay.
 */
data class AppEnv(val dev: Boolean, val defaultPort: Int, val mdnsType: String)
