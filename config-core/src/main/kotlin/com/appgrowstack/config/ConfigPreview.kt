package com.appgrowstack.config

public data class ConfigPreview(val variants: Map<String, String> = emptyMap()) {
    val isEmpty: Boolean get() = variants.isEmpty()

    public companion object {
        public val None: ConfigPreview = ConfigPreview()
    }
}
