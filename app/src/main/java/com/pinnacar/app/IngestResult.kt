package com.pinnacar.app

/** Outcome of decrypting + routing one ciphertext (LAN maps these to HTTP bodies). */
enum class IngestResult {
    /** Pin delivered (ack published separately for ntfy). LAN body: acked */
    OK,
    /** Device denylisted. LAN: 403 revoked */
    REVOKED,
    /** Ping handled; LAN body: pong */
    PONG,
    /** Dropped / ignored (blocked, bad crypto, control echo). LAN: 204 empty */
    DROPPED
}
