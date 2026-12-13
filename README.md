# Calm Breakout (Android)

Scanner de jetons spot Binance (hors stablecoins) qui repère les phases de calme
(EMA7 et EMA25 quasi superposées) et trade la cassure sur la **testnet**.

## Compiler avec GitHub Actions
1. Créez un dépôt GitHub et poussez ce dossier à la racine.
2. Onglet **Actions** > workflow *Build APK* (il se lance à chaque push, ou via *Run workflow*).
3. En fin d'exécution, téléchargez l'artifact **CalmBreakout-debug-apk** et installez l'APK.

## Première utilisation
1. Créez des clés sur https://testnet.binance.vision (connexion GitHub) et alimentez le compte testnet.
2. Réglages > saisissez les clés > *Tester la connexion*.
3. Scan > *Démarrer le scan*. Acceptez les notifications et l'exemption de batterie.

## Stratégie
- Écart = (EMA7 − EMA25) / EMA25 × 100.
- Calme : |écart| ≤ seuil pendant N bougies. Le jeton est alors « armé ».
- Entrée : jeton armé, écart ≥ seuil d'entrée et croissant (achat au marché).
- Sortie : l'écart recule de « repli de sortie » depuis son pic (ou repasse sous 0), ou stop-loss.
