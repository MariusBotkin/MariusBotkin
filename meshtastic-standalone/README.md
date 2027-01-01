# pluginmeshtastic

Version 2.4.1, modifiée en décembre 2026 à partir de la version 2.1 officielle :
<https://github.com/meshtastic/pluginmeshtastic> (commit 123698f). Licence GPL-3.0, comme l'original.

## En français

Ce plugin relie ATAK 5.9.0 à une radio Meshtastic, en Bluetooth ou en USB, sans l'application Meshtastic.

**Première mise en route**

1. Onglet **Radio** : « Chercher en Bluetooth » puis touche ta radio, ou « Câble USB ».
2. Onglet **Réglages** : « Profil équipe », « Préparer », puis touche le canal principal pour lui donner une clé privée.
3. L'ancienne valeur est barrée à côté de la nouvelle. « Appliquer » : la radio redémarre et le plugin relit ce
   qu'elle a gardé.
4. « Partager », sous les canaux, donne un lien à importer sur les autres radios (plugin ou application Meshtastic).

Toutes les radios du groupe doivent avoir la même région, le même mode radio, le même nom de canal et la même clé.

**Chat**

- L'onglet **Chat** écrit à un canal ou à une seule radio. L'historique est gardé.
- Le chat d'ATAK (« All Chat Rooms » et messages privés) passe aussi par la radio.
- Les gens sans ATAK lisent ces messages dans l'application Meshtastic, et leurs réponses arrivent dans ATAK.
- Par sécurité, rien n'est envoyé sur un canal public (sans clé privée), et les points TAK qui en viennent sont
  ignorés, sauf si tu autorises « TAK sur un canal public » dans Réglages.

**Nœuds**

- L'onglet **Nœuds** liste les radios entendues : quand, à quelle distance, leur batterie et la force du signal.
- Une radio entendue par un relais n'a pas de force de signal, seulement le nombre de relais.
- Les barres mesurent la marge au-dessus de la limite de ton mode radio. En « Long Fast », elles suivent la même
  échelle que l'application Meshtastic ; dans les modes rapides, elles baissent plus tôt.
- Touche une radio pour voir le détail, lui écrire ou la montrer sur la carte.

**Photos et fichiers**

- Onglet **Chat**, l'appareil photo et le trombone. Ou, dans ATAK, « Envoyer » puis « Meshtastic ».
- Il faut cette version du plugin des deux côtés. Une radio sans ATAK ne voit ni les photos ni les fichiers.
- La photo est réduite à 10 Ko au plus (5 Ko environ en « Long Fast ») et perd sa position GPS et sa date.
  Un fichier peut faire jusqu'à 30 Ko une fois compressé, moins dans les modes lents.
- La durée est annoncée avant l'envoi. En « Short Fast », compte moins d'une minute pour une photo.
- Les morceaux perdus sont redemandés. Les messages et les positions passent avant.
- Touche un envoi en cours pour l'arrêter, ou un envoi raté pour le reprendre.
- Les fichiers reçus sont dans `atak/tools/meshtastic`. Rien ne s'ouvre dans ATAK sans que tu le demandes.

**Changements depuis la version 2.1**

- Sécurité (2.4.1) : clés, positions et messages ne sont plus écrits dans le journal du téléphone ; données TAK reçues
  mieux contrôlées ; mot de passe d'équipe de 12 caractères au moins ; clés copiées masquées par Android.
- Ajouté (2.4) : onglet Nœuds, et tout le panneau redessiné : Chat, Nœuds, Radio, Réglages.
- Ajouté (2.3) : photos et petits fichiers par radio.
- Ajouté (2.2) : onglet Chat, passerelle avec les utilisateurs sans ATAK, réglages de la radio, textes en français.
- La connexion ne change plus les réglages de la radio (avant : région US imposée et limite légale coupée).
- Corrigé : liaison USB, blocage de tout envoi TAK sans mot de passe enregistré, messages privés affichés chez
  les autres, rôle « Team Lead » et équipes « Dark Blue » / « Dark Green » perdus avec les anciens firmwares.
- Corrigé (2.3.1) : les paquets de la radio étaient parfois traités dans le désordre. « Appliquer » pouvait alors
  attendre 2 min 30 et annoncer à tort que la radio n'était pas revenue.
- Contourné : les firmwares 2.7.23 à 2.7.26 vident les paquets TAK de l'ancien format ; le plugin utilise le nouveau.

La suite, en anglais, est la notice technique.

ATAK plugin that talks to Meshtastic devices directly over BLE / USB.
No standalone Meshtastic Android app required.

## How this differs from the other Meshtastic ATAK plugin

| | this plugin | atak-plugin (legacy) |
|---|---|---|
| Talks to radio via | BLE/USB GATT, in-process | IMeshService AIDL on the Meshtastic Android app |
| Meshtastic Android app required | no | yes |
| Process boundary | runs inside ATAK | bridges across two apps |
| Provisioning | self-contained | through the Meshtastic app |
| Lockdown firmware (nRF52 builds) | supported | not yet |

## Features

- Direct BLE / USB-Serial PhoneAPI client (no IMeshService dependency)
- Nodes tab: every radio heard, with SNR, RSSI, relays, distance, battery and last contact. The bars show the
  margin above the SNR limit of the current preset
- Chat tab: one conversation per channel or per radio, history kept, delivery status, unread count
- Gateway between ATAK's own chat and plain Meshtastic text messages, for people without ATAK
- Photos and small files, to a channel or one radio (port 256, 200-byte pieces, background priority).
  Receivers ask for the pieces they miss; needs this plugin on both sides (`FileTransfers.kt`)
- Radio settings (region, preset, hops, power, role, names, channels and keys, channel links).
  Nothing is written before "Appliquer"; the plugin reads the radio back afterwards to check
- TAK traffic as TAKPacketV2 on port 78 (firmware 2.7.23+, or as soon as the mesh uses it), converted and zstd-compressed by
  [TAKPacket-SDK](https://github.com/meshtastic/TAKPacket-SDK); oversize events go out as a fragment burst
- Legacy fallback for firmware 2.7.22 and older: TAKPacket on port 72 + chunked GZIP on port 257
  (both are still received on any firmware)
- Auto-reconnect and queue-aware sending
- Optional TAK Server relay, so one phone can bridge a mesh and a TAK Server (see below)
- Lockdown (firmware built with `-DMESHTASTIC_ENABLE_LOCKDOWN=1`): turn it on or off from the
  Réglages tab, unlock with auto-replay on reconnect, per-session time limit, Lock Now

## Architecture

The plugin embeds its own PhoneAPI client: GATT writes go to the ToRadio
characteristic and FromRadio packets come back through GATT notifications,
all inside the ATAK process. This avoids the two-app handoff (and its
lifecycle quirks) that the IMeshService-based plugin inherits from the
Meshtastic Android app.

## Quick start

1. Install the APK, enable the plugin in ATAK.
2. Radio tab → "Chercher en Bluetooth" → pick your device.
3. Réglages tab → "Profil équipe", "Préparer", give the primary channel a private key → "Appliquer".
4. The radio reboots and comes back; the plugin checks what it kept.
5. "Partager" under the channels gives a link to import on the other radios.

Radios that should talk to each other need the same region, preset, channel name and key.
The first connection to a radio asks for its Bluetooth pairing PIN.

## TAK Server relay

Two switches on the Réglages tab, both off by default:

- **De la radio vers le serveur**: CoT received from the mesh is also sent to every connected TAK Server.
- **Du serveur vers la radio**: CoT received from a connected TAK Server is also sent out over the mesh.
  There is no filtering, so a busy server can saturate a LoRa channel.

A UID relayed in either direction is not relayed again for 10 seconds, which stops events
bouncing between two gateways on the same server; it also limits server-to-mesh updates to
one per UID every 10 seconds. The phone's own marker is never relayed.

## Build

Requires the ATAK CIV SDK (5.9), JDK 17 and the Android SDK (platform 35).

```
cp template.local.properties local.properties   # fill sdk.dir, takdev.plugin and sdk.path (ATAK SDK folder)
./gradlew :app:assembleCivDebug
./gradlew :app:assembleCivRelease        # minified, what gets signed
./gradlew :app:testCivDebugUnitTest
scripts/install-dev.sh                   # install the debug APK on attached devices
```

Toolchain: Gradle 8.14.3 (wrapper), Android Gradle Plugin 8.13.0, Kotlin 2.5.0.
After installing over a running ATAK, restart ATAK or accept its "Load plugin" prompt.

To pick up newer Meshtastic protobufs: `scripts/sync-protos.sh /path/to/protobufs`.

## Troubleshooting

- Android asks for a PIN: first connection to that radio. Enter the PIN shown on the radio's screen
  (or its fixed PIN, `123456` by default).
- Stuck on "connexion…": confirm the radio is on and not paired to the Meshtastic Android app or another client (BLE allows only one).
- Lockdown device wants a passphrase: the dialog appears the first time; the plugin caches it (encrypted) per BLE MAC after that.
  If you set a session length, the plugin asks again when it runs out instead of replaying the cached passphrase.
- Nothing sends while the radio is locked: a locked device drops everything except the passphrase.
- No Lockdown buttons on the Réglages tab: the firmware was not built with lockdown (stock builds are not),
  so the device never reports a lockdown state.
- Phones don't see each other: both radios need the same channel name, key, region and preset.

## Dependencies

- ATAK-CIV 5.9.0+, Android 7.0+ (API 24), Bluetooth LE
- org.meshtastic:takpacket-sdk, no.nordicsemi.android:ble, usb-serial-for-android, protobuf-javalite, kotlinx-coroutines

## License

GPL-3.0
The panel uses the B612 typeface, SIL Open Font License 1.1 (`app/src/main/assets/fonts/B612-OFL.txt`).
