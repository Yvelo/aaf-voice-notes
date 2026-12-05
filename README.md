# AAF Voice Notes

Application Android : une **bulle flottante Record On / Off** au-dessus des autres apps enregistre le micro, découpe l'audio en segments (30 s par défaut, réglable), les fait transcrire via **OpenRouter** et ajoute le texte au fil de l'eau dans un **Google Doc** créé pour chaque session dans le Drive de l'utilisateur. On peut compléter le Doc en parallèle depuis le téléphone.

**Télécharger la dernière version :**
https://github.com/Yvelo/aaf-voice-notes/releases/latest/download/aaf-voice-notes.apk

---

## Utilisation

| Geste | Effet |
|---|---|
| Toucher la bulle | **Record On** (nouvelle session → nouveau Google Doc) / **Record Off** |
| Appui long sur la bulle | Ouvre le Google Doc de la session dans l'app Google Docs |
| Glisser la bulle | La déplace (la position est mémorisée) |
| Notification | Record On/Off, Ouvrir le Doc, Fermer la bulle |

- Bulle **bleu foncé** = prête, **rouge** = enregistrement (l'anneau suit le niveau du micro).
- Pastille **bleue** = nombre de segments en attente de transcription ; pastille **orange « ! »** = problème (réseau, clé, compte). Le détail s'affiche dans la notification.
- Chaque segment est ajouté en fin de document sous la forme **`HH:mm:ss`** texte. Si vous écrivez dans le dernier paragraphe, la transcription suivante démarre un nouveau paragraphe (rien n'est fusionné avec votre texte).
- **Rien n'est perdu hors ligne** : les segments attendent sur le téléphone et partent dès que le réseau revient, dans l'ordre.
- Copie locale du texte : `transcripts/` dans le stockage privé de l'app.

### Réglages (dans l'app, par utilisateur)

- **Compte Google** : choisi sur le téléphone, modifiable à tout moment (« Changer de compte »).
- **Clé API OpenRouter** (personnelle ou clé AAF commune).
- **Modèle de transcription** : `openai/whisper-large-v3` par défaut (tout modèle STT d'OpenRouter).
- **Langue** : `fr` par défaut ; vide = détection automatique.
- **Durée des segments** (5–300 s) et **coupure sur une pause** (le segment se termine au premier silence après la durée cible, au plus +8 s, pour ne pas couper les mots).
- **Ignorer les segments silencieux** (évite les « hallucinations » de Whisper du type « Sous-titres réalisés par… »).
- **Relecture par Claude** (option) : ponctuation, noms propres, termes techniques, sans reformuler — modèle `anthropic/…` via OpenRouter.
- **Dossier Drive** (créé à la racine de Mon Drive s'il n'existe pas), **titre du Doc** (`AAAAMMJJ HHMM Notes vocales`), **modèle Google Doc** (par défaut le modèle AAF ; Doc vierge si le compte n'y a pas accès).

---

## Installation sur un téléphone

1. Ouvrir le lien de téléchargement ci-dessus sur le téléphone, puis le fichier `aaf-voice-notes.apk`.
2. Android demande d'autoriser l'installation depuis le navigateur / Drive (« sources inconnues ») : accepter.
3. Ouvrir **AAF Voice Notes** et suivre l'écran : autoriser le micro et les notifications, l'affichage par-dessus les autres apps, la batterie sans restriction ; choisir le compte Google ; coller la clé OpenRouter ; **Tester** ; **Afficher la bulle**.

Mise à jour : retélécharger l'APK depuis le même lien et l'installer par-dessus (réglages conservés).

> Samsung / Xiaomi / Huawei : en plus, mettre l'app en « Non restreinte » / « Pas d'optimisation » dans les réglages de batterie de l'app, sinon le système peut couper l'enregistrement écran éteint.

---

## Mise en place (une seule fois, administrateur)

### 1. Client OAuth Google (pour que l'app écrive dans le Drive de chacun)

Dans la console Google Cloud, avec un compte aaf.lu :

1. Créer un projet (ex. `aaf-voice-notes`).
2. **API et services → Bibliothèque** : activer **Google Drive API** et **Google Docs API**.
3. **Écran de consentement OAuth** : type **Interne** (seuls les comptes aaf.lu ; aucune validation Google nécessaire). Nom de l'app : AAF Voice Notes. Champ d'application : `https://www.googleapis.com/auth/drive`.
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
