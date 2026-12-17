# P4a — Identité, Alertes v2, File d'attente, DHT-lite — Conception technique

Décisions utilisateur du 16/12 : Wi-Fi P2P brut pour P4c ; on commence par l'identité.
Notifications persistantes écrasantes, historique des alertes, durée approximative
optionnelle, UUID réduit, rôle admin (créer/modifier l'alerte en cours + voir la table
DHT), table DHT = nom/MAC/rôle/version d'app, détails d'envoi dans la file.
**Toute interface neuve = maquette Stitch d'abord.**

---

## 1. Format radio v2 — UUID 16 bits

### Constat (v1)
- UUID service 128 bits (16 octets) + flags (3 o) → **10 o utiles** par advertisement
  legacy 31 o → `MAX_SLICE = 8`, envelope 86 o = 11 chunks ≈ 2 s/passage.

### v2
- UUID service **16 bits** (valeur custom `0xB10A`, réservée à l'app — acceptable pour
  une démo fermée ; à re-considérer si publication Play Store, cf. Risques).
- AD structure : flags (3 o) + 16-bit UUID (4 o d'en-tête) → **24 o de service data**
  par advertisement.
- Chunk : `[total u8][seq u8][slice]` → **`MAX_SLICE = 20`** (marge de sécurité, ratio
  comparable à v1 : 10→8, 24→20).
- Conséquence : envelope v1 (86 o) = **5 chunks** (~0,9 s) ; alerte v2 typique
  (211 o, voir layout minimisé plus bas) = **11 chunks** (~2,0 s à slice 180 ms) —
  vs ~30 chunks pour les gros messages en 128 bits.

### En-tête d'enveloppe v2 (nouveau, remplace `[hop]` seul)
```
[version u8 = 0x02][type u8][hop u8][body…]
type 0x01 = ALERT   (body signé, ci-dessous)
type 0x02 = PRESENCE (record d'identité)
```
- `Envelope.unwrap` v2 : lit version/type, délègue au parser du type.
- Le beacon idle 1 octet `0x00` de v1 **disparaît** : remplacé par le record PRESENCE
  (§4) émis toutes les 15 s.
- **Pas de compatibilité OTA v1↔v2** : le changement d'UUID casse déjà la détection
  croisée ; les deux téléphones de démo sont mis à jour ensemble. Le codec v1 reste
  dans le dépôt pour référence/tests mais n'est plus émis.

### AlertPayload v2 (taille variable, MINIMISÉ — arbitrage utilisateur 16/12 :
### « envoyer le minimum d'informations possibles pour limiter la taille des trames »)
```
offset  size  field
0       1     version = 0x02
1       1     magic   = 0x42
2       8     alertId   u64
10      4     issuedAt  u32 (epoch secondes)
14      2     ttlSec    u16
16      1     severity  u8
17      1     category  u8
18      1     langId    u8 (1 = EN)
19      2     textRef   u16 (template, 0 = texte libre)
21      1     flags     u8  (bit0 hasFreeText, bit1 hasDuration)
22      1     revision  u8  (0 = création ; incrémenté à chaque édition admin)
--- région optionnelle, présente UNIQUEMENT si le flag correspondant ---
23      2     durationMin u16 (si bit1 ; max 65 535 min ≈ 45 j)
25      2     textLen   u16 (≤ 240, si bit0)
27      M     text      UTF-8 (si bit0)
derniers 64   signature Ed25519 (sur le body complet, zone signature à zéro)
```
- **Minimisations appliquées** :
  - ❌ `senderName` retiré de l'alerte signée (~13 o) : le nom vit dans la table DHT
    (records PRESENCE §4) + deviceId du scan ; l'émetteur est de toute façon authentifié
    par la clé MAALSI épinglée. Fallback affichage : deviceId tronqué si le registre
    n'a pas le nom (⚠️ RPA : rotation d'adresse → le nom PRESENCE s'accroche au
    deviceId vu à ce moment ; extension prévue = fingerprint de clé comme node-ID stable).
  - ❌ `durationMin` à taille fixe → flag-gaté : 0 o quand non précisée.
  - Le texte libre est le SEUL variable « charge utile » ; tout le reste est du squelette.
- Tailles (payload / enveloppe +3 o / chunks à 20 o / temps à 180 ms par slice) :
  - Template seule (minimum absolu) : **87 o / 90 o / 5 chunks / ~0,9 s**
  - Typique (texte 120 car. + durée) : **211 o / 214 o / 11 chunks / ~2,0 s**
  - Max (texte 240 car. + durée) : **331 o / 334 o / 17 chunks / ~3,1 s**
- `textRef != 0` : le texte libre est optionnel (template pré-rempli dans le composant).
- Réception : deux alertes même `alertId` → la `revision`/`issuedAt` la plus récente
  remplace l'ancienne (cas « modifier l'alerte en cours »).
- **Signature 64 o = seul poste non réductible** (modèle de confiance : vérification
  publique, signature MAALSI seule ; HMAC 32 o romprait le modèle — clé symétrique).

### Portée transport de l'enveloppe
- L'enveloppe v2 (`[version][type][hop][body]`) est **transport-agnostic** : la
  sérialisation est indépendante du canal.
- **P4a : BLE uniquement** (fragments 20 o, UUID 16 bits, pacing 180 ms — contraintes
  legacy 31 o des advertisements).
- **P4c : Wi-Fi P2P brut** réutilisera la même enveloppe **entière** dans un socket
  (MTU ≈ 1400 o → zéro fragmentation, un seul envoi). Pas de double conception.

## 2. Identité

- **Nom d'appareil** : éditable dans les réglages ; défaut `MAALSI-XXXX` (4 derniers
  caractères de l'deviceId). Persisté DataStore. **Le nom est favorisé partout**
  (liste des pairs, table DHT, émetteur d'alerte) ; deviceId/MAC en fallback quand le
  nom est inconnu.
- **Rôle** : `USER` par défaut ; `ADMIN` si l'app est déclarée admin (§6).
- La signature des alertes reste sur la clé MAALSI épinglée (mode maître) : seul un
  détenteur de la clé produit des alertes valides ; le champ rôle est déclaratif
  (informé par PRESENCE) — note de confiance à afficher côté admin.

## 3. Notifications persistantes écrasantes

- **ID de notification fixe** (`ALERT_NOTIF_ID = 0x4C41` « AL ») : chaque alerte reçue
  ou émise appelle `notify(ALERT_NOTIF_ID, …)` → **écrase la précédente**.
- L'état « résolue » (action admin) met à jour la notification (texte « Resolved ») ;
  « Effacer » la supprime.
- Historique : chaque alerte (création + révisions) est journalisée dans SQLDelight (§5)
  indépendamment de la notification.

## 4. Record PRESENCE (type 0x02) — alimente la table DHT

```
[nameLen u8 ≤ 32][name UTF-8][role u8 (0=user,1=admin)][verMajor u8][verMinor u8][verPatch u8]
```
- Enveloppe ≈ 3 + 4 + nameLen o : **1 chunk** pour un nom ≤ 13 caractères, sinon 2.
- Émis **toutes les 15 s** (remplace le beacon 1 o) et **à chaque découverte d'un pair
  inconnu** (poignée de main).
- Réception → `PeerRegistry` (§7).

## 5. Historique des alertes — SQLDelight

Table `alert_history` :
```
alertId INTEGER PK, issuedAt INTEGER, revision INTEGER, severity INTEGER,
category INTEGER, textRef INTEGER, text TEXT, senderName TEXT,
durationMin INTEGER, status TEXT ('active'|'resolved'|'expired'), updatedAt INTEGER
```
- Upsert par `alertId` (une révision met à jour la ligne, `revision` conservée).
- Écran « Alert history » : liste triée par `issuedAt` desc, badge statut, tap → détail.

## 6. Rôle admin

- Déclaration : réglages → **« MAALSI master mode »** (toggle démo, derrière le même
  secret que le sender démo : appui long). En production : détention de la clé MAALSI.
- Capacités admin :
  - **Créer** une alerte (composant : texte libre ≤ 200 car., durée approximative
    optionnelle, sévérité, template pré-remplissage) ;
  - **Modifier** l'alerte en cours (même alertId, `revision+1`, re-signature,
    rebroadcast) ;
  - **Résoudre** l'alerte en cours (broadcast état résolu + notification mise à jour) ;
  - **Voir la table DHT** complète (§7).
- Non-admin : réception + historique + file d'envoi en lecture seule.

## 7. Table DHT — `PeerRegistry` (DHT-lite gossipé)

- Entrée : `{deviceId (adresse vue au scan), name?, role, appVersion, lastSeenAt, rssi}`.
- Alimentation : scan Kable (deviceId, rssi) + records PRESENCE (nom/rôle/version) +
  senderName des alertes reçues.
- TTL 90 s (réutilise `PEER_TTL_MS`) ; dédoublonnage par deviceId.
- Gossip : chacun diffuse sa propre PRESENCE (portée directe) ; pas de relayage de
  PRESENCE en v1 de P4a (extension : flood + hops).
- Écran « Network » (admin) : table nom / adresse (MAC) / rôle / version app / vu il y a.
- ⚠️ Les RPAs BLE tournent : l'« adresse MAC » affichée est le deviceId vu au scan ;
  le nom reste l'identifiant principal. Extension possible : fingerprint de la clé
  publique comme node-ID stable.

## 8. File d'attente des transmissions

- `TransmissionQueue` (dans MeshService) : item `{id, kind (ALERT|PRESENCE), label,
  state, chunkDone, chunkTotal, startedAt, attempts}`.
- `publishSigned` devient **asynchrone** : mise en file → coroutine worker qui fait le
  broadcast paced (slice 180 ms) → états `QUEUED → BROADCASTING i/n → RELAYING (12 s)
  → DONE | FAILED (tentatives)`.
- UI : section/écran « Transmissions » avec détails par message (progression chunks,
  durée écoulée, tentatives) — maquette Stitch d'abord.
- Le sender démo existant alimente la file au lieu de bloquer l'appelant.

## 9. Interfaces — maquettes Stitch (AVANT implémentation)

Projet existant `projects/17937097211548785612` (assets clair/sombre déjà récupérés).
Maquettes à produire :
1. **Admin alert composer** (créer/éditer : texte ≤ 200, durée optionnelle, sévérité) ;
2. **Alert history** ;
3. **Network / table DHT** (admin) ;
4. **Transmission queue** (détails d'envoi) ;
5. **Identity settings** (nom + rôle + master mode) ;
6. **MeshScreen révisité** (pairs nommés, badge file d'attente, bouton composer si admin).

## 10. Tests

- Codec v2 : roundtrip tailles variables, signature, flags, revision.
- Fragmenter : `MAX_SLICE=20`, envelope 86 o → 5 chunks, 366 o → 19 chunks.
- Enveloppe v2 : wrap/unwrap par type, PRESENCE parse.
- File : machine à états, annulation, échec/tentatives.
- Historique : upsert par alertId, statut résolu/expiré.
- Mise à jour des 30 tests existants (références 86 o / beacon 1 o).

## 11. Risques & arbitrages

- **UUID 16 bits non enregistré SIG** : OK pour démo fermée ; publication store à
  re-considérer (UUID 128 bits custom ou UUID 16 bits assigné).
- **Pas de compatibilité montante v1** : assumé ( UUID changé de toute façon).
- **RPA** : MAC instable → nom prioritaire, fingerprint en extension.
- **Rôle déclaratif** : spoofable ; la sécurité réelle vient de la clé épinglée.
- Samsung : TX power adaptative déjà en place (P3.5), inchangé.