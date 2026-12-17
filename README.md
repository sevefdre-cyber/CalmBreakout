# Calm Breakout (Android)

Scanner de jetons spot Binance (hors stablecoins) qui repère les phases de calme
(EMA7 et EMA25 quasi superposées) et trade la cassure sur **Binance Demo Trading** (demo.binance.com).

## Compiler avec GitHub Actions
1. Créez un dépôt GitHub et poussez ce dossier à la racine.
2. Onglet **Actions** > workflow *Build APK* (il se lance à chaque push, ou via *Run workflow*).
3. En fin d'exécution, téléchargez l'artifact **CalmBreakout-debug-apk** et installez l'APK.

## Première utilisation
1. Connectez-vous sur https://demo.binance.com (Demo Trading), créez des clés HMAC_SHA256 dans la gestion des API, et réinitialisez le solde fictif si besoin.
2. Réglages > saisissez les clés > *Tester la connexion*.
3. Scan > *Démarrer le scan*. Acceptez les notifications et l'exemption de batterie.

## Sécurité des clés API
- Les clés saisies dans **Réglages** sont chiffrées sur l'appareil (Android Keystore).
- Option `.env` (build local) : copiez `.env.example` en `.env` et remplissez-le. Le fichier est ignoré par git.
- Option GitHub Secrets : ajoutez `BINANCE_API_KEY` et `BINANCE_API_SECRET` dans Settings > Secrets > Actions.
  Ils ne sont injectés que si le dépôt est **privé**.
- Une valeur injectée au build est contenue dans l'APK : réservez-la aux clés **Demo Trading** (fonds fictifs).
  Ne mettez jamais de clés Binance réelles dans `.env`.

## Backtest et optimisation
Onglet **Backtest** : télécharge l'historique (jusqu'à 3 000 bougies × 60 jetons), rejoue la stratégie avec les mêmes règles
que le scanner, puis cherche les meilleurs seuils (grille d'environ 1 500 combinaisons + affinage local) pour 15m, 30m et 1h.
Les 70 % les plus anciens servent à choisir, les 30 % récents à valider. « Appliquer » enregistre les seuils pour l'intervalle.

## Calme calculé dès le démarrage
Au lancement du scan, l'historique de chaque jeton (durée de calme exigée + 150 bougies de chauffe des EMA, 250 à 1 000 bougies) est chargé et rejoué :
le calme déjà atteint dans le passé et l'armement sont connus tout de suite, sans attendre de nouvelles bougies. Si des bougies sont manquées
(coupure réseau, veille, écart entre le chargement et le flux), elles sont rattrapées par REST avant de continuer. Si vous modifiez l'écart ou la durée de calme
dans Réglages, l'état de tous les jetons est recalculé depuis l'historique, sans redémarrer le scan.

## Recherche aléatoire (100 000+ combinaisons)
Backtest > « Recherche des seuils » > **Aléatoire (balayages)** : 20 k à 500 k combinaisons de seuils tirées au hasard (calme, barres, entrée, repli,
stops, filtres). Le calcul est découpé en **balayages** ; à chacun, la liste de jetons est **retirée au hasard** dans un panier (100 à 250 jetons
téléchargés une fois, réduit automatiquement si la profondeur est grande). Les 40 meilleurs réglages de chaque balayage sont recontrôlés sur tout le panier
(période d'optimisation seulement), puis testés sur 8 autres tirages de jetons : la **robustesse** indique la part de tirages où le réglage reste rentable.
La période de validation (30 % récents) n'est jamais utilisée pour choisir. Avec autant de combinaisons, le meilleur score est en partie de la chance :
ne retenez qu'un réglage « Validé » ET robuste. Exports CSV/JSON : colonne/champ `robustesse`. Fonctionne aussi pour Explosion.

## Analyse d'un jeton
Dans **Backtest > Analyser un jeton**, saisissez par exemple `ALGO` ou `INIT` : l'app rejoue la stratégie sur ce jeton et liste les
trades, le potentiel (plus haut atteint) et les raisons d'un éventuel achat manqué.

## Nouveautés de la stratégie
- Un creux isolé avant la cassure ne désarme plus le signal (il en faut 3 d'affilée).
- Stop suiveur sur le prix, break-even réglable (par défaut plus tardif : 2 % en 15m, 3 % en 30m, 5 % en 1h).
- Confirmation optionnelle : écart croissant sur N bougies, clôture au-dessus des N précédentes.
- Backtest : historique jusqu'à 10 000 bougies, sélection « Liquides / Mouvementés / Mixte », liste des hausses rapides prises ou manquées.

## Stratégie « Explosion » (en test)
Onglet Backtest > Stratégie > Explosion : compression de volatilité (ATR faible), puis grosse bougie verte à fort volume qui clôture
près de son plus haut, confirmée par l'écart EMA7/EMA25. Stop sous la bougie, risque fixe de 1 % du capital, stop suiveur sur l'ATR.
Les résultats sont en R. Elle n'est pas branchée au trading réel tant qu'elle n'est pas validée sur vos données.

## Stratégie
- Écart = (EMA7 − EMA25) / EMA25 × 100.
- Calme : |écart| ≤ seuil pendant N bougies. Le jeton est alors « armé ».
- Entrée : jeton armé, écart ≥ seuil d'entrée et croissant (achat au marché).
- Sortie : l'écart recule de « repli de sortie » depuis son pic (ou repasse sous 0), ou stop-loss.
