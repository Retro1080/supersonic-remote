package com.supersonic.ma

import kotlinx.serialization.json.Json

val maJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    encodeDefaults = false
}
