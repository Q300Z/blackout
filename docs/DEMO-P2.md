# DM-2 / DM-3 — Protocole de démonstration Bluetooth (P2)

Démonstration hors-ligne du maillage pair-à-pair « Blackout! » (MAALSI Corp) :
des alertes **signées Ed25519** circulent par advertisements BLE entre
téléphones, **sans réseau cellulaire, sans Wi-Fi, sans serveur**.

## 1. Contrat de payload (85 octets, little-endian)

Champs signés (la signature couvre les 85 octets avec les 64 octets de
signature à zéro) :

| Offset | Taille | Champ        | Valeur démo                          |
|--------|--------|--------------|--------------------------------------|
| 0      | 1      | version      | `0x01`                               |
| 1      | 1      | magic        | `0x42`                               |
| 2      | 8      | alertId u64  | aléatoire par diffusion              |
| 10     | 4      | issuedAt u32 | epoch secondes                       |
| 14     | 2      | ttlSec u16   | 6 h ou 12 h selon le template        |
| 16     | 1      | severity     | 0 info / 1 warning / 2 critical      |
| 17     | 1      | category     | 1 outage / 2 shelter / 3 normalizing |
| 18     | 1      | langId       | 1 = EN (2 = FR réservé P3)           |
| 19     | 2      | textRef u16  | 1–3 → `AlertTemplates` (texte local) |
| 21     | 64     | signature    | Ed25519 (clé démo MAALSI embarquée)  |

Cadre de transmission :

- **Envelope** = `[hopCount u8][85 o payload]` = 86 o.
- **Fragmentation** : envelope découpé en trames `[total u8][seq u8][slice]`,
  tranche max 8 o, 11 trames pour 86 o ; réassemblage par
  `FragmentAssembler` (agnostique de la taille de tranche), timeout par
  alerte. Service data 128-bit : UUID maillage
  `9659a312-5a52-4ec1-bd2e-fe6d20bd040b` (démo, pas une allocation SIG).
- **Gossip** : chaque appareil relaye chaque alerte au plus une fois
  (`alertId, sourceId`), `hopCount ≤ 3`, TTL appliqué, dédup par `alertId`
  (table `seen_alerts`, inbox circulaire 512 entrées en SQLDelight).
- **Vérification** : signature Ed25519 contre la clé publique MAALSI
  épinglée (`PinnedKeys`) — toute altération d'un champ invalide l'alerte.

## 2. Préparer les téléphones (DM-2 et DM-3)

1. Installer l'APK debug (`:app:assembleDebug`) sur **chaque** téléphone.
2. **Mode avion activé**, puis **Bluetooth réactivé manuellement** (exigence
   DM : aucune connectivité réseau — le maillage doit fonctionner seul).
3. Ouvrir Blackout! : accepter les permissions demandées (Bluetooth sur
   Android 12+, notifications sur Android 13+ ; la localisation fine n'est
   requise que sur Android ≤ 11 pour le scan BLE).
4. Vérifier la carte d'état sur l'écran **Home → Local mesh** :
   - « Mesh actif » → le service de premier plan tourne (notification
     persistante « Mesh actif »).
   - « Mesh inactif » → lire le détail (Bluetooth éteint, permissions,
     services de localisation).
5. Pour l'émetteur démo : **appui long sur la carte d'état** → la section
   « Émetteur démo (DM-2) » apparaît avec les 3 templates ALERT-1..3.

## 3. DM-2 — liaison directe A → B

1. Téléphone **A** (émetteur) : Local mesh → appui long → **ALERT-1**.
   L'app signe le payload et diffuse ~30 s (interval 100 ms, trames
   séquentielles, set d'advertising maintenu ouvert).
2. Téléphone **B** (récepteur), écran éteint ou lock : la notification
   locale « Grid outage confirmed » arrive en quelques secondes ; l'alerte
   apparaît aussi dans le flux « Alertes reçues cette session » de B.
3. Critères : réception **sans aucun réseau**, dédup (une seule
   notification par alertId même si A rediffuse), texte résolu localement
   via `textRef` (aucun texte dans le payload).

## 4. DM-3 — relais A → B via C → D

1. Trois téléphones : **A** émet, **B** premier relais, **C** destinataire
   final (B et C hors portée de A, à ~5–10 m l'un de l'autre).
2. Même procédure : A diffuse ALERT-2 (« Shelter open nearby »).
3. B reçoit, vérifie la signature, relaye avec `hopCount+1` ; C reçoit
   l'alerte relaysée. Les champs « id … · N saut(s) · TTL … » de C affichent
   `1 saut(s)`.
4. Critères : propagation multi-saut ≤ 3, chaque relais ne relaye **qu'une
   fois** chaque alerte, dédup de bout en bout.

## 5. Limitations et mises en garde connues

- **Publicité étendue BLE 5 vs scanneurs legacy** : si un téléphone rapporte
  `isLeExtendedAdvertisingSupported`, l'app utilise la publicité étendue
  (trames plus grandes, même découpage). Les **scanneurs BLE 4.x ne voient
  pas** les advertisements étendues. Pour une démo mixte (générations
  différentes), garder les téléphones sur la même capacité ou désactiver le
  mode étendu ; le réassemblage est agnostique de la taille de tranche, donc
  le mode legacy fonctionne avec le même code.
- **Relais concurrents** : si un même appareil relaye deux alertes au même
  moment avec un nombre de trames identique, les trames peuvent s'entremêler
  sur le set d'advertising ; le récepteur rejette alors l'enveloppe
  corrompue (échec de vérification de signature, rejet silencieux). Le
  maillage **s'auto-répare** : les autres pairs rediffusent l'alerte et la
  dédup par `alertId` garantit l'exactly-once. Limitation documentée, non
  bloquante pour la démo (un émetteur à la fois).
- **Pas d'OTA testable sans émulateur/physique** : la couche BLE n'est pas
  couverte par les tests unitaires (transport FakeTransport) ; la
  validation physique DM-2/DM-3 reste manuelle.
- Clé de signature **démo** embarquée dans l'APK (`DemoSigningKeys`) :
  uniquement pour la démo scolaire ; la clé d'identité de l'appareil
  (premier lancement, `filesDir/device_identity.key`) est distincte.

## 6. Commandes

```bash
# Build + tests (JDK 21 Corretto requis — le java-21 système est un JRE)
JAVA_HOME=~/.gradle/jdks/amazon_com_inc_-21-amd64-linux.2 \
ANDROID_HOME=~/Android/Sdk \
./gradlew :shared:testDebugUnitTest :shared:assembleDebug :app:assembleDebug

# Installer sur un appareil branché
adb install -r app/build/outputs/apk/debug/app-debug.apk
```