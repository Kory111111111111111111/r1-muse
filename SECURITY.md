# Privacy and security

This is a community prototype. Do not attach tokens, raw device backups, identifiers, private transcripts or pairing screenshots to issues.

| Data | Destination / retention |
|---|---|
| Muse SDK token, pairing credentials, ElevenLabs key/voice ID | Android Keystore AES-GCM protected app storage; pending plaintext provisioning files deleted after import. Android backup disabled. |
| Voice question with ElevenLabs configured | Audio to ElevenLabs for STT; recognized text to Muse; reply text to ElevenLabs for speech unless quiet. |
| Voice question without ElevenLabs | Audio to Muse; local Android TTS reads replies. Engine/voice availability determines offline speech support. |
| Photo question/translation/follow-up | Resized JPEG and question to Muse after explicit send. Last photo is memory-only. |
| Explicit photo Save | Android shared media gallery, Pictures/Muse. |
| Voice memo | Audio to ElevenLabs, then editable text saved locally. No audio archive; not automatically sent to Muse. |
| Make to-dos | Selected memo text to Muse after confirmation. Reviewed checklist saved separately; original memo retained. |
| Display history, favorites, memos, checklists | App-private local text files, not separately application-encrypted. Android sandbox/storage security still applies. |

Clearing local display history does not delete Muse's server-side conversation or separate favorite copies. Uninstalling/clearing app data loses local content and credentials. `adb install -r` preserves app data only with a compatible signature. Keep signing keys private.

An unlocked bootloader, disabled AVB verification, rooted debugging or removal of screen lock reduces protection. None is hidden behind an app feature; firmware and security settings are separate user decisions. The side-button keylayout replaces native power behavior and depends on the accessibility service for its replacement behavior. The service does not request window-content access.

No stock backup or private signing key is distributed. Report a suspected secret privately to the repository owner before posting reproductions publicly.

## Charm-Style Interface Data

| Data | Destination / retention |
|---|---|
| Avatar still, clips and colour | Fetched from the owner's Muse account; app-private files. |
| Voice notes | Saved app-private until sent to Muse as a voice turn, then deleted. |
| Photos | One tap sends the photo to Muse. A copy stays app-private so the conversation can show it. |
| Pictures and cards from Muse | App-private files and local history. |
| Now playing | Read on the device from Android's media sessions when the owner allows notification access. Not sent anywhere. |
| Links | Opened in an in-app page viewer; the site sees an ordinary browser visit. |
| Local alarms, timers | App-private preferences. Muse can set and cancel them through gadget commands. |
| Today page weather | Open-Meteo call with rounded coordinates, the same one the desk clock uses. No Muse turn. |
| Today page calendar | Today's events read from this device's own calendar after the owner allows the calendar permission. Shown on screen only, never sent to Muse or written to a file. |

The published build is debuggable so the SDK token can be handed over by USB. Anyone holding the unlocked device
and a cable with debugging authorised can read the app's data. Weather for the older desk clock uses Open-Meteo
with rounded coordinates. The app keeps its link to Muse while the screen is dark, so it uses some battery asleep.
