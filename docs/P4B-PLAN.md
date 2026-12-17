# P4b — Messagerie privée chiffrée — Conception technique

> **Statut 16/12 : plan rédigé et ancré sur le code existant** (API vérifiées :
> EnvelopeV2, PresenceRecord, PeerRegistry, TransmissionQueue, GossipEngine,
> AlertCrypto, SQLDelight 2.4). Prêt à implémenter ; **maquettes Stitch
> obligatoires avant l'UI** (règle projet). P4a n'est pas commité (attente
> utilisateur) ni validé hardware — la recette P4b s'empilera sur celle de
> P4a (`docs/DEMO-P4A.md`).

Phase suivante du phasage arbitré le 16/12 (P4a identité/alertes → **P4b
messagerie** → P4c Wi-Fi P2P). Objectif : messages **privés 1-à-1 chiffrés
de bout en bout** (X25519 + AES-256-GCM) circulant sur le maillage BLE
existant, sans serveur ni réseau.

Hors périmètre P4b : perfect forward secrecy, groupes, accusés de lecture,
pièces jointes, store-and-forward hors ligne, validation de sécurité mutuelle
hors fingerprint TOFU.

## 1. Clés d'identité X25519

- Chaque appareil génère une paire **X25519** au premier lancement ; la clé
  privée reste sur l'appareil (DataStore `mesh_keys`, séparé de
  `mesh_identity`), la clé publique (32 o) est annoncée aux pairs.
- La clé publique X25519 devient l'**identité stable** de l'appareil (le
  deviceId BLE est une RPA rotative — cf. P4a).
- **Fingerprint** affiché dans l'UI : 4 premiers octets de
  `SHA-256(clé publique)` en hexadécimal (8 caractères), confiance
  « TOFU » (trust on first use), cohérent avec l'écran Device Identity.
- Crypto : BouncyCastle 1.87 déjà intégré (Ed25519). **Décision 16/12 :
  API légère BC** — `X25519PrivateKeyParameters`/`X25519PublicKeyParameters`
  + accord `X25519Agreement` (`org.bouncycastle.crypto.agreement`), pas de
  JCE `KeyAgreement("XDH")` (même famille d'objets que `AlertCrypto`, pas de
  provider à enregistrer) ; AES-GCM via `GCMBlockCipher(AESEngine())` +
  `AEADParameters`. Abstraction injectée côté commonMain
  (`fun interface MessageDecryptor`, cf. §8).

## 2. Annonce via PRESENCE — extension rétro-compatible

Le record PRESENCE actuel est `1 + N + 4` (nameLen, name, role, version).
Extension : **ajouter la clé publique X25519 (32 o) en queue** quand
disponible :

```
1 + N + 4            → record « ancien » (pas de clé)
1 + N + 4 + 32       → record avec clé X25519
```

- La **taille discrimine** les deux formats — aucun octet de drapeau nécessaire,
  `decode` reste strict.
- Record avec clé pour un nom de 9 car. : 46 o → enveloppe 49 o → **3 trames**
  (vs 1 aujourd'hui) ; burst PRESENCE 600 ms = 3 rounds → 9 trames, inchangé
  côté timing.
- `PeerRegistry.Entry` gagne `x25519Pub: ByteArray?`.
- PRESENCE reste **non signé** (indicateur d'affichage) ; l'auth réelle des
  messages vient de l'ECDH (§4). Un attaquant peut annoncer une clé pour une
  identité fake — les messages envoyés à cette identité ne lui parviennent
  que s'il détient la clé privée annoncée ; le fingerprint TOFU permet la
  vérification manuelle.

## 3. Enveloppe message — `TYPE_MESSAGE = 0x03`

Réutilisation de `EnvelopeV2` (transport-agnostic — les mêmes octets passeront
sur le socket Wi-Fi P4c). ⚠️ `EnvelopeV2.wrap`/`unwrap` valident actuellement
`type ∈ {0x01 ALERT, 0x02 PRESENCE}` : étendre les deux (le `require` de `wrap`
et le filtre de `unwrap`) pour accepter `0x03`. Body du message :

| Offset | Taille | Champ             | Notes                          |
|--------|--------|-------------------|--------------------------------|
| 0      | 8      | msgId u64 LE      | aléatoire, dédup + liaison     |
| 8      | 32     | senderX25519Pub   | identité stable de l'émetteur  |
| 40     | 12     | nonce             | aléatoire par message (GCM)    |
| 52     | L      | ciphertext        | L = taille du texte clair      |
| 52+L   | 16     | tag GCM           | ajouté par `GCMBlockCipher`    |

Dérivation de clé :

- `sharedSecret = X25519(senderX25519Pub, recipientX25519Priv)` (symétrique :
  le destinataire recalcule avec sa clé privée).
- `aesKey = HKDF-SHA256(sharedSecret, info = "blackout-dm-v1", L = 32)`
  (`HKDFBytesGenerator` BC ; pas de salt).
- **AAD = msgId (8 o)** — lie l'identifiant au ciphertext (anti-substitution).
- Pas de signature Ed25519 par défaut : l'AES-GCM sous secret partagé à deux
  authentifie déjà contre les tiers ; contrainte « envoyer le minimum
  d'informations possibles ». Signature optionnelle = upgrade documenté.

Tailles typiques (texte clair ≤ 500 o) :

| Cas                        | body   | enveloppe | trames | durée  |
|----------------------------|--------|-----------|--------|--------|
| message court 40 car.      | 108 o  | 111 o     | 6      | ~1,1 s |
| message typique 100 car.   | 168 o  | 171 o     | 9      | ~1,6 s |
| message long 500 car.      | 568 o  | 571 o     | 29     | ~5,2 s |

## 4. Acheminement — flood sur le gossip existant

Le transport est connectionless (advertisements) : le message est **inondé**
comme une alerte, mais chiffré — seuls les destinataires décodables le
consomment.

- Relay : single-forward par (msgId, sourceId), comme les alertes.
- **Hop count limité à 2** (`maxMessageHops`, plus strict que les alertes ≤ 3 :
  les DM n'ont pas besoin d'aller loin, et chaque relais vu est une métadonnée).
- Dédup par msgId : **set en mémoire** (`seenMessages`) — pas la table SQL
  `seen_alerts` (réservée aux alertId) ; les msgId sont aléatoires 64 bits,
  une collision avec un alertId est négligeable et les deux namespaces
  cohabitent sans préfixe. Le set est volatil (redémarrage app = un possible
  re-relai isolé, sans impact — les messages sont éphémères en démo).
- **Destinataire** : tentative de déchiffrement avec `recipientX25519Priv` +
  `senderX25519Pub` en header → succès : stockage + notif locale ; échec
  (AEADBadTagException) : **discard silencieux** (pas notre message / clé
  absente).
- `TransmissionQueue` : nouveau `TransmissionKind.MESSAGE` → écran
  Transmissions inchangé (progression chunk i/n, retry FAILED).
- Réponses : le fil de conversation stocke le **fingerprint** du pair ; pour
  répondre, résolution fingerprint → `PeerRegistry` → `x25519Pub`. Si le pair
  n'est plus au registre (TTL 90 s, RPA) : échec propre « peer key unknown »,
  le message reste en file pour retry.

## 5. Stockage local — SQLDelight `messages`

```sql
CREATE TABLE messages (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  peerFingerprint TEXT NOT NULL,   -- hex 8 car. (SHA-256 du X25519 pub)
  peerName TEXT NOT NULL,           -- snapshot d'affichage (peut périmer)
  direction INTEGER NOT NULL,       -- 0 = IN, 1 = OUT
  text TEXT NOT NULL,
  sentAtMs INTEGER NOT NULL,
  readAtMs INTEGER                  -- NULL = non lu
);
```

- **Texte clair au repos** (l'appareil est de confiance ; limitation
  documentée). Alternative chiffrée-at-rest écartée pour la démo.
- Ordre dans le fil : `sentAtMs` (horloge murale — décalage possible entre
  téléphones, acceptable en démo).
- Non-lus = `direction = IN AND readAtMs IS NULL` (badge dans la liste).

**Migration de schéma (SQLDelight 2.4)** : le projet n'a aujourd'hui ni
`version` ni fichier `.sqm` — ajouter une table sans migration casserait
`blackout.db` existant (téléphones déjà installés). Procédure :

1. Nouveau `Messages.sq` à côté de `Alerts.sq` (définit le schéma cible v2).
2. `1.sqm` **dans le même dossier** (SQLDelight nomme les fichiers `.sqm`
   d'après la version *source* : `1.sqm` = migration v1 → v2) contenant le
   `CREATE TABLE messages (…)`.
3. `version.set(2)` dans le bloc `sqldelight.databases.create("BlackoutDb")`
   de `shared/build.gradle.kts`.
4. `AndroidSqliteDriver(BlackoutDb.Schema, context, "blackout.db")` applique
   la migration automatiquement (SQLiteOpenHelper.onUpgrade →
   `Schema.migrate`) — les données P4a existantes sont conservées.
5. Vérifier avec la tâche `verifySqlDelightMigration` (option
   `verifyMigrations.set(true)`).

## 6. UI — maquettes Stitch obligatoires

Deux écrans nouveaux (design system sombre `assets/d958aed371b349ca8aeacca07b6115b3`),
sous l'ombrelle Mesh comme les écrans P4a — **barre d'onglets inchangée** :

1. **MessagesScreen** — liste des conversations : nom du pair, chip
   fingerprint, aperçu du dernier message, heure relative, badge non-lu.
   Entrée vide → « No conversations yet — pair from the network registry ».
2. **ThreadScreen** — bulles (miennes à droite / pair à gauche), header
   nom + fingerprint, champ de saisie + envoi (texte clair ≤ 500 car.).

Points d'entrée : carte « Messages » dans MeshScreen + action « Message »
sur chaque ligne du **Network Registry** (table DHT). Routes :
`MESH_MESSAGES`, `MESH_THREAD/{fingerprint}`.

## 7. Tests

- Crypto : roundtrip chiffrement/déchiffrement ; clé du mauvais destinataire
  → échec AEAD ; AAD/msgId altéré → échec ; unicité du nonce.
- PRESENCE : decode des deux formats (avec/sans clé) ; registry peuplé
  `x25519Pub`.
- Gossip : flood message — dédup msgId, discard silencieux des non-
  destinataires, limite hop 2, relay single-forward.
- Queue : progression `TransmissionKind.MESSAGE`, retry.
- Store messages : insert, liste par fil, non-lus, marquage lecture.

## 8. Ordre d'implémentation — mapping code vérifié (16/12)

API existantes vérifiées le 16/12 ; le mapping ci-dessous est exact.

### Lot 1 — commonMain (câble pur, testable sans BC)

| Fichier | Changement |
|---|---|
| `p2p/EnvelopeV2.kt` | + `TYPE_MESSAGE = 0x03` ; accepter dans `wrap` (require) et `unwrap` (filtre). |
| `p2p/PresenceRecord.kt` | + champ `x25519Pub: ByteArray? = null` ; `encodedSize`/`encode` ajoutent 32 o en queue si présent ; `decode` accepte `1+N+4` (ancien) **ou** `1+N+4+32` (avec clé), strict le reste. |
| `p2p/MessageBody.kt` (nouveau) | Codec pur : `encode(msgId, senderPub, nonce, ciphertext, tag)` / `decode` → `[msgId u64][senderPub 32][nonce 12][ct L][tag 16]`. |
| `p2p/MessageCrypto.kt` (nouveau, commonMain) | `fun interface MessageDecryptor { fun decrypt(msgId: Long, senderPub: ByteArray, body: ByteArray): String? }` — même pattern que `AlertV2Verifier` (`PinnedKeys.kt`) : le moteur commonMain ne voit jamais BouncyCastle. |
| `p2p/PeerRegistry.kt` | `Entry` + `x25519Pub: ByteArray? = null` ; `applyPresence` le recopie. |
| `p2p/TransmissionQueue.kt` | + `TransmissionKind.MESSAGE` (rien d'autre : la file est transport-agnostic, `start()` marque déjà tout non-RELAY en BROADCASTING). |
| `p2p/GossipEngine.kt` | `LocalDevice` + `x25519Pub: ByteArray?` ; `GossipConfig` + `maxMessageHops = 2` ; constructeur + `decryptor: MessageDecryptor`, `messageStore: MessageStore`, `onMessage: suspend (fingerprint, text, sentAtMs) -> Unit` ; `handleEnvelope` : branche `TYPE_MESSAGE` ; `handleMessage` : dédup msgId (set en mémoire `seenMessages` + `relayedMessages` par (msgId, sourceId)), déchiffrement (échec AEAD → discard silencieux), stockage, notif, relais hop+1 ≤ 2 ; `sendPresence` inclut la clé ; API publique `suspend fun sendMessage(body: ByteArray, label: String): Long` (body déjà chiffré, comme `publishSignedAlert` reçoit un body déjà signé — le chiffrement se fait côté app). |
| `data/MessageStore.kt` (nouveau) | Interface + `InMemoryMessageStore` (miroir d'`AlertStore`/`InMemoryAlertStore`). |
| `sha256.kt` (nouveau, expect/actual) | `internal expect fun sha256Bytes(bytes: ByteArray): ByteArray` — fingerprint commun ; actual androidMain via `java.security.MessageDigest`. |
| `sqldelight/.../db/Messages.sq` + `1.sqm` | Table + requêtes (`insertMessage`, `selectThread`, `selectConversations`, `markRead`, `unreadCount`, `clearAll`) + migration v1→v2 (§5). |

### Lot 2 — androidMain

| Fichier | Changement |
|---|---|
| `p2p/MessageCrypto.kt` (nouveau, objet `MessageCrypto`) | BC : `X25519PrivateKeyParameters.generate()` / `.encoded`, accord `X25519Agreement` (`org.bouncycastle.crypto.agreement.X25519Agreement`), `HKDFBytesGenerator` (info `"blackout-dm-v1"`, pas de salt), `GCMBlockCipher(AESEngine())` + `AEADParameters(key, 96, nonce, aad=msgId)`. `encrypt(priv, recipientPub, msgId, plaintext): ByteArray`, `decrypt(priv, senderPub, body): String?` (catch `InvalidCipherTextException` → null). Pattern `AlertCrypto`. |
| `sha256.kt` actual | `MessageDigest.getInstance("SHA-256")`. |
| `data/SqlMessageStore.kt` (nouveau) | Impl SQLDelight ; fab via `createMessageStore(context)` à côté de `createAlertStore` (`AlertStores.kt`). |

### Lot 3 — app (MeshService + identité)

| Fichier | Changement |
|---|---|
| `mesh/MeshIdentity.kt` | + clé X25519 persistée (DataStore `mesh_keys`, base64, générée une fois via `SecureRandom`) + `x25519Pub()`/fingerprint affiché. |
| `mesh/MeshService.kt` | Fabrique le `MessageDecryptor` (clôture sur `MessageCrypto` + clé privée locale) ; construit `GossipEngine` avec `messageStore`/`decryptor`/`onMessage` (notif + badge) ; `sendMessage(peerFingerprint, text)` : résolution fingerprint → `registry.peers()` → `x25519Pub` (absente → échec propre « peer key unknown »), chiffrement, `engine.sendMessage(body, "Message to <name>")`. |
| `data/AppStores.kt` | + singleton `messageStore(context)` (miroir d'`alertStore`). |
| `navigation/BlackoutApp.kt` | Routes `MESH_MESSAGES`, `MESH_THREAD/{fingerprint}`. |
| UI | **Maquettes Stitch d'abord** (MessagesScreen, ThreadScreen — design system sombre `assets/d958aed371b349ca8aeacca07b6115b3`), puis écrans Compose ; carte « Messages » dans MeshScreen + action « Message » sur chaque ligne du Network Registry. |

### Lot 4 — tests, build, recette

1. Tests : codec MessageBody (roundtrip, troncature), PresenceRecord deux
   formats, `MessageCrypto` (roundtrip ECDH, mauvaise clé → null, AAD altéré →
   null, nonce unique), GossipEngine (flood message : dédup, discard
   non-destinataire, hop 2, relais), MessageStore (fil, non-lus, lecture).
2. `./gradlew :shared:testDebugUnitTest :shared:assembleDebug :app:assembleDebug`
   + versionCode 5 / `0.5.0-p4b`.
3. Recette hardware : extension de `docs/DEMO-P4A.md` (T7 messages 1-à-1,
   T8 fingerprint/filtre, T9 relay message).

## 9. Risques & arbitrages

- **Pas de forward secrecy** (ECDH statique-statique) : le compromis d'une
  clé privée expose l'historique des messages. Acceptable pour la démo, à
  documenter ; ratchet Signal-style hors périmètre.
- **Flood = métadonnées** : tous les pairs du maillage voient le ciphertext
  et la structure de relais ; le contenu est chiffré.
- **Texte clair au repos** sur l'appareil (cf. §5).
- **PRESENCE non signé** : une identité fake peut avoir une clé fake ; le
  fingerprint TOFU est le garde-fou manuel.
- `0xB10A` toujours non alloué SIG (cf. P4a).