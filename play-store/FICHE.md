# Pointeuse sur le Google Play Store

Fichier à envoyer : `pointeuse/dist/Pointeuse-<version>-play.aab`
(créé par `python pointeuse/android/build_apk.py --bump --play`)

## Fiche du Play Store (à copier dans la Play Console)

**Nom de l'appli** (30 caractères max)
Pointeuse : heures et salaire

**Description courte** (80 caractères max)
Notez vos heures de travail et voyez votre salaire net, heures sup comprises.

**Description complète**
Pointeuse note vos heures de travail en quelques secondes et calcule ce qu'elles vous rapportent.

- Saisie rapide : date, début, fin, pause. Les dernières heures sont reprises automatiquement.
- Salaire net estimé au jour et à la semaine, à partir de votre taux horaire.
- Heures supplémentaires calculées automatiquement (paliers réglables, par exemple 25 % après 35 h et 50 % après 44 h).
- Mode intérim : indemnité de fin de mission, congés payés et prime par jour.
- Statistiques, historique, correction ou suppression d'une saisie.
- Projets ou clients avec leur propre taux.
- Export CSV pour Excel.
- Sauvegarde automatique dans Téléchargements/Pointeuse : vos heures se récupèrent même après une réinstallation.

Aucune inscription, aucune publicité. L'appli fonctionne sans Internet et vos données restent sur votre téléphone.

**Catégorie** : Productivité
**Coordonnées** : votre adresse e-mail de développeur
**Règles de confidentialité** : adresse publique de `confidentialite.html` (voir plus bas)

## Images (dans ce dossier)
- Icône 512 x 512 : `icone-512.png`
- Bannière 1024 x 500 : `banniere-1024x500.png`
- Captures du téléphone : `capture-1-saisie.png`, `capture-2-reglages.png`, `capture-3-restauration.png`
  (la capture des réglages montre la mention du bulletin Manpower : à retirer avant une publication publique)

## Réponses aux questionnaires de la Play Console
- **Sécurité des données** : aucune donnée collectée, aucune donnée partagée. L'appli n'a pas l'autorisation Internet.
- **Accès à l'appli** : toutes les fonctions sont accessibles sans identifiants.
- **Publicités** : non.
- **Classification du contenu** : catégorie « Utilitaire, productivité... », réponses « non » partout.
- **Public cible** : 18 ans et plus.
- **Appli d'actualités / santé / finance / gouvernement** : non.

## Différences avec la version par lien (APK)
- Pas de mise à jour intégrée : c'est le Play Store qui met à jour l'appli.
- Pas d'accès à Internet.
- Google signe l'appli avec sa propre clé (signature d'applications Play). Pour passer de la version
  par lien à celle du Play Store, il faut désinstaller la première. Les heures se récupèrent ensuite avec
  « Restaurer » et le fichier `pointeuse_auto` le plus récent dans Téléchargements/Pointeuse.
