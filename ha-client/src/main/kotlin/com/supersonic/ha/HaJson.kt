package com.supersonic.ha

import kotlinx.serialization.json.Json

val haJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}
