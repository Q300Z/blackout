package com.maalsi.blackout.p2p

import java.security.MessageDigest

internal actual fun sha256Bytes(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)