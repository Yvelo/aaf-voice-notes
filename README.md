# Voice Notes

<p align="center"><img src="docs/screenshot.png" alt="Écran principal de Voice Notes" width="300"></p>

Application Android : un bouton **Record On / Off** (dans l'app en écran partagé, dans la notification ou dans une bulle flottante optionnelle) enregistre le micro, découpe l'audio en segments (30 s par défaut, réglable), les fait transcrire via **OpenRouter** et ajoute le texte au fil de l'eau dans un **Google Doc** créé pour chaque session dans le Drive de l'utilisateur. On peut compléter le Doc en parallèle depuis le téléphone.

**Télécharger la dernière version :**
https://github.com/Yvelo/aaf-voice-notes/releases/latest/download/aaf-voice-notes.apk

---

## Utilisation

**Mode recommandé : écran partagé.** Voice Notes en haut, le Google Doc en bas.

1. Ouvrir Voice Notes, puis passer en écran partagé (bouton des apps récentes → icône de l'app → « Écran partagé ») et choisir Google Docs pour l'autre moitié.
2. Toucher **REC** : une nouvelle session démarre et un nouveau Google Doc est créé ; il s'ouvre automatiquement dans l'autre moitié de l'écran (« Ouvrir le Doc » le rouvre à tout moment).
3. Prendre ses notes dans le Doc pendant que la transcription s'ajoute en fin de document. **STOP** termine la session.

Le panneau du haut affiche la durée, le niveau du micro, l'état de la transcription et les dernières lignes transcrites. Record On/Off est aussi disponible dans la notification.

**Écran noir** : le bouton « Écran noir » affiche une page entièrement noire, luminosité au minimum. Le téléphone a l'air éteint mais reste actif et déverrouillé, et l'enregistrement continue. Un point rouge très discret indique qu'il tourne. **Double-tap** pour revenir. Sur un écran OLED, le noir ne consomme presque rien.

**Veille** : pendant l'enregistrement, l'écran reste allumé tant que l'app (même en écran partagé) ou la bulle est visible (réglage « Garder l'écran allumé », activé par défaut). Si l'écran s'éteint quand même (bouton marche, autre app en plein écran), l'enregistrement **continue** : il tourne dans un service de premier plan avec un verrou de veille partiel. Pour que le système ne le coupe pas, autoriser « Ne pas restreindre en arrière-plan » (Réglages de l'app) — et sur Samsung, mettre l'app en « Non restreinte » dans Batterie.

- Chaque segment est ajouté en fin de document sous la forme **`HH:mm:ss`** texte. Si vous écrivez dans le dernier paragraphe, la transcription suivante démarre un nouveau paragraphe (rien n'est fusionné avec votre texte).

**Bulle flottante (optionnelle)** : « Afficher la bulle » ; l'app passe alors en arrière-plan et la bulle apparaît au milieu du bord droit de l'écran, par-dessus les autres apps. Toucher = Record On/Off, appui long = ouvrir le Doc, glisser = déplacer. Android bloque souvent l'affichage par-dessus les autres apps pour une app installée hors Play Store : Paramètres → Applications → Voice Notes → menu ⋮ → « Autoriser les paramètres restreints », puis autoriser l'affichage par-dessus.

- **Rien n'est perdu hors ligne** : les segments attendent sur le téléphone et partent dès que le réseau revient, dans l'ordre.
- Copie locale du texte : `transcripts/` dans le stockage privé de l'app.

### Réglages (dans l'app, par utilisateur)

- **Compte Google** : choisi sur le téléphone, modifiable à tout moment (« Changer de compte »).
- **Clé API OpenRouter** (personnelle ou clé AAF commune).
- **Modèle de transcription** : `openai/whisper-large-v3` par défaut (tout modèle STT d'OpenRouter).
- **Langue parlée** : liste déroulante bien visible sur l'écran principal (français par défaut, anglais, néerlandais, allemand, espagnol, italien ou détection automatique). Un changement s'applique dès le segment suivant, même en cours d'enregistrement.
- **Durée des segments** (5–300 s) et **coupure sur une pause** (le segment se termine au premier silence après la durée cible, au plus +8 s, pour ne pas couper les mots).
- **Ignorer les segments silencieux** (évite les « hallucinations » de Whisper du type « Sous-titres réalisés par… »).
- **Relecture par Claude** (option) : ponctuation, noms propres, termes techniques, sans reformuler — modèle `anthropic/…` via OpenRouter.
- **Dossier Drive** (créé à la racine de Mon Drive s'il n'existe pas), **titre du Doc** (`AAAAMMJJ HHMM Notes vocales`), **modèle Google Doc** (par défaut le modèle AAF ; Doc vierge si le compte n'y a pas accès).

---

## Installation sur un téléphone

1. Ouvrir le lien de téléchargement ci-dessus sur le téléphone, puis le fichier `aaf-voice-notes.apk`.
2. Android demande d'autoriser l'installation depuis le navigateur / Drive (« sources inconnues ») : accepter.
3. Ouvrir **Voice Notes** → Réglages : autoriser le micro et les notifications, la batterie sans restriction ; choisir le compte Google ; coller la clé OpenRouter ; **Tester**. Puis **REC**.

Mise à jour : retélécharger l'APK depuis le même lien et l'installer par-dessus (réglages conservés).

> Samsung / Xiaomi / Huawei : en plus, mettre l'app en « Non restreinte » / « Pas d'optimisation » dans les réglages de batterie de l'app, sinon le système peut couper l'enregistrement écran éteint.

---

## Mise en place (une seule fois, administrateur)

### 1. Client OAuth Google (pour que l'app écrive dans le Drive de chacun)

Dans la console Google Cloud, avec un compte aaf.lu :

1. Créer un projet (ex. `aaf-voice-notes`).
2. **API et services → Bibliothèque** : activer **Google Drive API** et **Google Docs API**.
3. **Écran de consentement OAuth** : type **Interne** (seuls les comptes aaf.lu ; aucune validation Google nécessaire). Nom de l'app : Voice Notes. Champ d'application : `https://www.googleapis.com/auth/drive`.
4. **Identifiants → Créer → ID client OAuth → Android** :
   - Nom du package : `lu.aaf.voicenotes`
   - Empreinte SHA-1 : `90:AF:98:07:72:95:8B:9A:A1:15:3A:B6:C4:23:10:9D:32:66:01:32`

Aucun identifiant ni secret n'est à copier dans l'app : Google reconnaît l'app par son package et sa signature.

> Le modèle AAF (`1ZygpzQoRVXMQe35a9_lB-kvKHtELEXDuTRGxCL0QKEk`) doit être lisible par les utilisateurs (partage « AAF – lecteur »), sinon leurs Docs sont créés vierges.
> Pour des comptes hors aaf.lu, il faudrait passer l'écran de consentement en « Externe » (validation Google requise pour le scope Drive complet).

### 2. Clé de signature (secrets GitHub)

La clé qui signe l'APK n'est **jamais** dans le dépôt. Dans **Settings → Secrets and variables → Actions → New repository secret** :

| Nom | Valeur |
|---|---|
| `KEYSTORE_BASE64` | contenu du fichier `voicenotes.jks.base64.txt` |
| `KEYSTORE_PASSWORD` | contenu du fichier `password.txt` |

Conserver aussi `voicenotes.jks` et le mot de passe en lieu sûr : sans cette clé, impossible de publier une mise à jour installable par-dessus, et l'empreinte SHA-1 du client OAuth changerait.

### 3. Compilation

Chaque push sur `main` (ou **Actions → Build APK → Run workflow**) compile l'APK signé et publie une **Release** ; le lien `releases/latest/download/aaf-voice-notes.apk` pointe toujours vers la dernière.

---

## Architecture

```
BubbleService (service de premier plan, type micro)
 ├─ BubbleView           bulle flottante (TYPE_APPLICATION_OVERLAY)
 ├─ SegmentRecorder      AudioRecord 16 kHz mono → WAV sans trou entre segments, coupure sur pause
 └─ TranscriptionPipeline  file unique et ordonnée, persistée sur disque
      ├─ OpenRouterClient    POST /api/v1/audio/transcriptions (+ relecture Claude optionnelle)
      └─ GoogleDocsClient    Drive v3 (dossier, copie du modèle) + Docs v1 (ajout en fin de corps)
MainActivity               réglages, autorisations, choix du compte (AccountManager + GoogleAuthUtil)
```

L'API Claude n'accepte pas l'audio ; la transcription passe donc par un modèle STT (Whisper par défaut) sur OpenRouter, Claude n'intervenant qu'en relecture optionnelle.
