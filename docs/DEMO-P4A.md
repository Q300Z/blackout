# P4a — Vérification hardware : identité, alertes v2, file, DHT-lite

Checklist de recette pour l'app « Blackout! » (MAALSI Corp) après le lot P4a
(versionName `0.4.0-p4a`). Le contrat radio complet est décrit dans
`P4A-PLAN.md` ; ce document ne couvre que les **tests manuels sur téléphones**.

Prérequis : deux téléphones (Pixel 9 Pro + 2ᵉ appareil si disponible — le
Galaxy `notre Galaxy de test` était hors d'atteinte fin P3.5), mode avion + Bluetooth
activé sur les deux, permissions BLE + notifications accordées.

## 1. Contrat radio v2 — résumé

- **UUID 16 bits** `0xB10A` (service data) — remplace l'UUID 128 bits v1.
- **Enveloppe** `[version 0x02][type][hopCount][body]` (3 o d'en-tête),
  type `0x01` = ALERT, `0x02` = PRESENCE ; le hop est **hors signature**.
- **AlertV2** : longueur variable, min 87 o (template seul) ; texte libre
  ≤ 200 car. et durée optionnelle flag-gatés ; signature Ed25519 64 o sur
  tout le body (signature à zéro pendant le calcul).
- **Fragmentation** MAX_SLICE 20 o (en-tête `[total][seq]` 2 o), 180 ms
  entre trames ; template 87 o → 5 trames ≈ 0,9 s ; alerte typique
  (211 o) → 11 trames ≈ 2,0 s ; max 331 o → 17 trames ≈ 3,1 s.
- **Gossip** : relay single-forward par (alertId, sourceId), hopCount ≤ 3,
  dédup par alertId ; **révision admin** (revision supérieure, même alertId)
  remplace l'alerte stockée et rouvre le relais.
- **PRESENCE** toutes les 15 s (burst 600 ms si idle) : record `1+N+4` o
  (nom ≤ 32 o, rôle, version app) — alimente la table DHT-lite, **non signé**
  (simple indicateur d'affichage ; l'auth des alertes passe par la clé MAALSI
  épinglée).

## 2. Préparer les appareils

1. Installer `app-debug.apk` sur chaque téléphone.
2. Ouvrir **Device Identity** (écran Mesh) → vérifier un nom « MAALSI-XXXX »
   généré ; le personnaliser (ex. « ALICE », « BOB »).
3. Sur l'appareil de démo : activer **MAALSI master mode** (toggle admin).
4. Vérifier l'écran **Network Registry** (admin) : l'autre téléphone doit
   apparaître avec nom, rôle (user/admin), version d'app (`0.4.0-p4a`),
   « vu il y a X ». L'adresse affichée est un **fallback deviceId/RPA**
   (instable — le nom est l'identifiant principal).

## 3. Scénarios de test

### T1 — Identité & table DHT (PRESENCE)
- [ ] Les deux appareils se voient dans Network Registry en < 20 s.
- [ ] Le nom affiché est celui choisi (pas le deviceId), le rôle et la
      version d'app sont corrects.
- [ ] Après redémarrage BLE (toggle mesh off/on), la table se repeuple.

### T2 — Alerte personnalisée v2 → notification écrasante
- [ ] Depuis **Compose alert** (admin) : texte libre ≤ 200 car. + chip de
      durée (ex. « ≈ 2 h ») → « Queue broadcast ».
- [ ] Sur l'émetteur : la progression chunk i/n apparaît dans
      **Transmissions** et l'alerte part en ~2–3 s.
- [ ] Sur le récepteur : notification **écrasante** (une seule notif
      persistante, ID 0x4C41, remplacée à chaque nouvelle alerte) avec le
      texte libre et la durée.
- [ ] Historique : l'alerte apparaît sur les deux appareils avec statut
      Active, sévérité, catégorie, durée et nom de l'émetteur résolu.
- [ ] Rejouer le même template démo (DM-2) : la notif précédente est bien
      écrasée, pas empilée.

### T3 — Révision admin & résolution
- [ ] Modifier une alerte active (révision +1) : elle est **remplacée**
      (pas dupliquée) dans l'historique et le marquage « rev N » apparaît ;
      le relais rouvre (les pairs voisins reçoivent la révision).
- [ ] « Resolve » sur l'émetteur : statut Resolved dans l'historique,
      notif réceptrrice mise à jour/disparue selon l'état.

### T4 — File d'attente des transmissions
- [ ] Émettre deux alertes d'affilée : la seconde est en attente (QUEUED)
      puis passe à BROADCASTING.
- [ ] Couper le BLE du récepteur en milieu de diffusion → l'item finit en
      FAILED ; **Retry** le relance manuellement.

### T5 — Régression DM-2 (template v1 → v2)
- [ ] Émetteur démo (appui long carte d'état, Mesh) : réception et notif
      normales sur l'autre téléphone, latence ~2–4 s.

### T6 — DM-3 relais (si 3ᵉ appareil disponible)
- [ ] A émet, C relais, B reçoit : hopCount +1 vérifiable dans l'inbox ;
      hopCount = 3 n'est jamais relayé. *(Bloqué fin 2026 : Galaxy
      inaccessible — à refaire dès qu'un 3ᵉ téléphone est disponible.)*

## 4. Limitations connues

- **RPA** : l'adresse BLE pivotante rend l'adresse affiché unreliable ;
  le nom (table DHT) est l'identifiant de démo.
- **PRESENCE non signé** : indicateur d'affichage uniquement ; une alerte
  fake sans la clé MAALSI épinglée est rejetée (testé unitairement).
- **UUID 0xB10A** personnalisé (non alloué SIG) — acceptable pour une démo
  fermée, à re-considérer avant toute publication store.
- **Advertising legacy forcé** (compat Samsung) : invisible aux scanneurs
  n'acceptant que le BLE étendu.
- Mode avion = Wi-Fi coupé : sans objet en P4a (BLE seul), le sera en P4c.

## 5. Commandes

```bash
# Build + tests (JDK 21 Corretto requis)
JAVA_HOME=~/.gradle/jdks/amazon_com_inc_-21-amd64-linux.2 ANDROID_HOME=~/Android/Sdk \
  ./gradlew :shared:testDebugUnitTest :shared:assembleDebug :app:assembleDebug

# Installer sur un appareil branché
adb install -r app/build/outputs/apk/debug/app-debug.apk
```