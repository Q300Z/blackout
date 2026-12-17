package com.maalsi.blackout.p2p

/**
 * Codec de cadrage binaire pour les enveloppes échangées sur socket TCP Wi-Fi Direct.
 *
 * Format d'une trame :
 * `[MAGIC_0 (0xB1)][MAGIC_1 (0x0A)][length u32 big-endian][envelope payload]`
 */
object WifiFrameCodec {

    /** Premier octet magique identifiant une trame Blackout Wi-Fi Direct. */
    const val MAGIC_0: Byte = 0xB1.toByte()

    /** Second octet magique identifiant une trame Blackout Wi-Fi Direct. */
    const val MAGIC_1: Byte = 0x0A.toByte()

    /** Second octet magique identifiant une trame keepalive/heartbeat (ping). */
    const val MAGIC_PING_1: Byte = 0x0B.toByte()

    /** Taille fixe de l'en-tête : 2 octets magiques + 4 octets de longueur. */
    const val HEADER_SIZE: Int = 6

    /** Taille minimale autorisée pour une enveloppe. */
    const val MIN_FRAME_BYTES: Int = 4

    /** Taille maximale autorisée pour une enveloppe (64 Kio). */
    const val MAX_FRAME_BYTES: Int = 65_536

    /**
     * Encapsule [envelope] dans une trame préfixée par le magic et sa longueur u32 big-endian.
     *
     * @throws IllegalArgumentException si la taille de [envelope] est hors [MIN_FRAME_BYTES]..[MAX_FRAME_BYTES].
     */
    fun encode(envelope: ByteArray): ByteArray {
        val len = envelope.size
        require(len in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
            "taille d'enveloppe hors bornes : $len (attendu $MIN_FRAME_BYTES..$MAX_FRAME_BYTES)"
        }
        val frame = ByteArray(HEADER_SIZE + len)
        frame[0] = MAGIC_0
        frame[1] = MAGIC_1
        frame[2] = (len ushr 24).toByte()
        frame[3] = (len ushr 16).toByte()
        frame[4] = (len ushr 8).toByte()
        frame[5] = len.toByte()
        envelope.copyInto(frame, destinationOffset = HEADER_SIZE)
        return frame
    }

    /**
     * Génère une trame keepalive/heartbeat dédiée de 2 octets `(MAGIC_0, MAGIC_PING_1)`.
     */
    fun encodePing(): ByteArray = byteArrayOf(MAGIC_0, MAGIC_PING_1)

    /**
     * Décode une trame complète depuis une source bloquante via [readExact].
     *
     * Les trames keepalive `(MAGIC_0, MAGIC_PING_1)` sont ignorées silencieusement afin de
     * lire la trame de données suivante (tout en permettant au socket de réinitialiser son `soTimeout`).
     *
     * Contrat de [readExact] : doit remplir exactement `length` octets dans `buffer` à partir
     * de `offset` et retourner `true`, ou retourner `false` si la fin de flux (EOF) est atteinte
     * avant d'avoir lu les `length` octets demandés.
     *
     * @return Les octets de l'enveloppe, ou `null` uniquement en cas d'EOF propre avant le premier octet.
     * @throws IllegalArgumentException si l'en-tête est tronqué, le magic invalide, la longueur
     *   hors bornes, ou si le flux se termine au milieu du payload.
     */
    fun decodeFrom(readExact: (buffer: ByteArray, offset: Int, length: Int) -> Boolean): ByteArray? {
        val magic = ByteArray(2)
        while (true) {
            // Lecture du premier octet pour distinguer un EOF propre d'une trame tronquée.
            if (!readExact(magic, 0, 1)) {
                return null
            }
            if (!readExact(magic, 1, 1)) {
                throw IllegalArgumentException("en-tête de trame tronqué avant les 2 octets magiques")
            }
            if (magic[0] == MAGIC_0 && magic[1] == MAGIC_PING_1) {
                // Trame keepalive : ignorée silencieusement, on attend la trame suivante.
                continue
            }
            if (magic[0] != MAGIC_0 || magic[1] != MAGIC_1) {
                throw IllegalArgumentException(
                    "magic de trame invalide : 0x${(magic[0].toInt() and 0xFF).toString(16)} " +
                        "0x${(magic[1].toInt() and 0xFF).toString(16)}",
                )
            }
            break
        }

        val lengthBytes = ByteArray(4)
        if (!readExact(lengthBytes, 0, 4)) {
            throw IllegalArgumentException("en-tête de trame tronqué avant les $HEADER_SIZE octets")
        }

        val length = ((lengthBytes[0].toInt() and 0xFF) shl 24) or
            ((lengthBytes[1].toInt() and 0xFF) shl 16) or
            ((lengthBytes[2].toInt() and 0xFF) shl 8) or
            (lengthBytes[3].toInt() and 0xFF)

        if (length !in MIN_FRAME_BYTES..MAX_FRAME_BYTES) {
            throw IllegalArgumentException(
                "longueur de trame hors bornes : $length (attendu $MIN_FRAME_BYTES..$MAX_FRAME_BYTES)",
            )
        }

        val payload = ByteArray(length)
        if (!readExact(payload, 0, length)) {
            throw IllegalArgumentException("payload de trame tronqué (attendu $length octets)")
        }
        return payload
    }
}
