package com.pinnacar.app

/** Outcome of decrypting + routing one ciphertext (LAN maps these to HTTP bodies). */
enum class IngestResult {
    /** Pin delivered (ack published separately for ntfy). LAN body: acked */
    OK,
    /** Device denylisted. LAN: 403 revoked */
    REVOKED,
    /** Device blocked on HU. LAN: 403 blocked */
    BLOCKED,
    /** Approve declined this time. LAN: 403 rejected */
    REJECTED,
    /** Ping handled; LAN body: pong */
    PONG,
    /** Pair request waiting for HU Approve. LAN body: pending */
    PENDING,
    /** Pair approved (or already ALLOWED). LAN body: pair-ok */
    PAIR_OK,
    /** Dropped / ignored (bad crypto, control echo). LAN: 204 empty */
    DROPPED
}
