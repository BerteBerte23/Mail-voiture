# Mails auto : application Android Auto

Lit les mails non lus de trois boîtes Gmail au maximum, comme une liste de lecture, depuis l'écran de la voiture.
La version web (`index.html`) reste disponible pour dicter une réponse et classer.

| Fichier | Rôle |
|---|---|
| `CarService.kt` | Ce que voit Android Auto : boîtes, mails, boutons |
| `Tournee.kt` | Mails chargés et texte à prononcer |
| `Debrief.kt` | Résumé par Gemini (désactivé par défaut, boîte par boîte) |
| `Texte.kt` | Nettoyage des mails, identique à la version web |
| `Gmail.kt` | Connexion Google et actions Gmail |
| `Voix.kt` | Fabrication de l'audio avec la voix du téléphone |
| `MainActivity.kt` | Réglages sur le téléphone |

## Dans la voiture

Après chaque mail, l'application attend (10 secondes par défaut, réglable sur le téléphone) : archiver, corbeille, dossier ou laisser.
Sans choix, le mail reste dans la boîte et le suivant démarre. L'onglet « Classer » propose les mêmes actions et les dossiers Gmail en grandes tuiles.
La taille et la place des boutons du lecteur, comme l'affichage partagé avec le GPS, sont décidées par Android Auto.

Le dossier « Déjà lus », en haut de chaque boîte, contient les 25 derniers mails lus encore dans la boîte de réception.

## Installation

1. **Google Cloud**, dans le même projet que la version web : Identifiants > Créer > ID client OAuth > **Android**.
   Nom du package `app.mailvoiture`, et l'empreinte SHA-1 affichée en bas de l'application.
   L'écran de consentement doit autoriser les adresses utilisées et le droit `gmail.modify`.
2. **Application** : ajouter les boîtes, choisir la voix, puis essayer « Lire sur ce téléphone ».
3. **Android Auto** : Paramètres > Version, appuyer une dizaine de fois pour passer en mode développeur,
   puis menu ⋮ > Paramètres développeur > **Sources inconnues**. Activer ensuite « Mails auto » dans « Personnaliser le lanceur ».

## Compilation

Gradle 9, SDK Android 37. `signing.properties` (jamais publié) contient `fichier`, `motDePasse`, `alias`.
Toujours signer avec la même clé : sinon la mise à jour est refusée et l'empreinte SHA-1 change.

    gradle testDebugUnitTest assembleRelease
