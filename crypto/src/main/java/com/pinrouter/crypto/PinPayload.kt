package com.pinrouter.crypto

data class PinPayload(
    val v: Int,
    val id: String,
    val text: String,
    val label: String,
    val from: String,
    val ts: Long
)
