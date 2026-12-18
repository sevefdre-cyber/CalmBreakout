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

## Backtest : stratégie « Qualité »
Onglet **Backtest** : peu de trades, chacun visant une grosse envolée comme INIT (13/12/2026) et ALGO (03/12/2026) en 1h.
- Boîte de calme : le prix reste dans une boîte étroite pendant 12 à 24 h (EMA7, EMA25 et EMA99 enchevêtrées).
- Cassure : bougie verte qui clôture au-dessus de la boîte, bien plus grande que les bougies de la boîte, avec un gros volume et une clôture près du plus haut.
- Momentum : la clôture doit avoir gagné un minimum sur les 2 à 3 dernières bougies (cassure rapide). C'est le feu vert avant tout ordre ; il s'applique aussi au scanner (Réglages : « Momentum sur » et « Momentum min », 0 = désactivé).
- Pas de poursuite si le prix est déjà trop haut. Stop sous la bougie de cassure ; résultats en R (1 R = le risque pris).
- Sortie : après +1 R, le stop suit et ne rend qu'une part du gain maximal ; sortie si +1 R n'est pas atteint dans le délai.
Trois réglages fixes (Strict, Équilibré, Souple) sont comparés, sans optimisation : les 70 % anciens et les 30 % récents sont affichés séparément.
« Analyser un jeton » rejoue un réglage sur un jeton et explique pourquoi chaque grosse hausse est prise ou ratée.
Cette stratégie n'est pas encore branchée au scanner en direct, qui utilise toujours la logique EMA7/EMA25.

## Calme calculé dès le démarrage
Au lancement du scan, l'historique de chaque jeton (durée de calme exigée + 150 bougies de chauffe des EMA, 250 à 1 000 bougies) est chargé et rejoué :
le calme déjà atteint dans le passé et l'armement sont connus tout de suite, sans attendre de nouvelles bougies. Si des bougies sont manquées
(coupure réseau, veille, écart entre le chargement et le flux), elles sont rattrapées par REST avant de continuer. Si vous modifiez l'écart ou la durée de calme
dans Réglages, l'état de tous les jetons est recalculé depuis l'historique, sans redémarrer le scan.

## Stratégie
- Écart = (EMA7 − EMA25) / EMA25 × 100.
- Calme : |écart| ≤ seuil pendant N bougies. Le jeton est alors « armé ».
- Entrée : jeton armé, écart ≥ seuil d'entrée et croissant (achat au marché).
- Sortie : l'écart recule de « repli de sortie » depuis son pic (ou repasse sous 0), ou stop-loss.

## Sortie FPV (force de poussée de volume)
Après l'ouverture d'une position, le scanner ouvre un flux de transactions (aggTrade) pour ce jeton et compare chaque seconde, sur la dernière seconde de la bougie en cours (Réglages : « Sortie FPV », 1 = dernière seconde, 0 = off) :
- FPVa = momentum haussier × volume acheteur ajouté à la bougie pendant cette seconde (achats au marché, en USDT) ;
- FPVv = momentum baissier × volume vendeur ajouté à la bougie pendant cette seconde (ventes au marché).
Le momentum est la somme des hausses (ou des baisses) du prix d'une transaction à l'autre pendant la seconde. Tant que FPVa ≥ FPVv, la position est gardée ; dès que FPVa < FPVv, elle est clôturée (raison « Force vendeuse > acheteuse »). Stop-loss, break-even et stops suiveurs restent actifs ; si le flux de transactions est coupé, la sortie par écart EMA reprend.
Un volume minimum (achats + ventes, 200 USDT par défaut) est exigé dans la fenêtre : en dessous, la FPV ne décide pas et la position est gardée.
La fenêtre de calcul est glissante sur 10 s par défaut (réglable ; 1 s = très bruité). On ne sort que si FPVv > 1,3 × FPVa (hystérésis réglable ; 1 = dès que FPVv > FPVa).
FPVa et FPVv sont lissées par une EMA (période 5 par défaut, réglable de 0 à 30 ; 0 ou 1 = brut) : un gros ordre isolé ne suffit plus à déclencher la sortie. La décision n'est prise qu'après autant de secondes que la période.
