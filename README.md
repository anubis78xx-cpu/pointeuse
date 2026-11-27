# Pointeuse

Une pointeuse dans le téléphone : on pointe l'arrivée, les pauses et le départ, l'appli compte les heures du jour, de la semaine et du mois, et les heures supplémentaires.

- Pointage en un appui, notification pendant la journée de travail.
- Récap de la semaine et relevé d'heures (texte ou PDF) à partager.
- Export CSV pour Excel, sauvegarde et restauration en fichier.
- Les heures restent dans le téléphone : rien n'est envoyé ailleurs.

Android (APK), et version web installable sur iPhone.

## Installer

Téléchargez l'APK dans la page **Releases** et ouvrez-le sur le téléphone.

## Construire depuis le code

Toute l'interface est dans `android/app/src/main/assets/index.html`.

1. Créez votre clé de signature et remplissez `android/keystore.properties` (jamais dans git).
2. `python android/build_apk.py` construit l'APK (JDK 17, Gradle 8).
3. `python web/build_web.py` fabrique la version web pour iPhone dans `web/site/`.

Mises à jour automatiques (facultatif) : mettez l'adresse de votre serveur dans la variable `APPS_SERVER`, puis `build_apk.py --publish "notes"`.

## Licence

MIT, voir `LICENSE`.
