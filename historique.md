# CalmBreakout — HISTORIQUE

Application Android (Kotlin, Jetpack Compose) qui scanne les jetons spot Binance, repère les phases de calme et trade la cassure. Les versions sont livrées en zip (`CalmBreakout_N.zip`) et compilées par GitHub Actions (aucun compilateur Kotlin dans l'environnement de travail de Claude : chaque version est non compilée tant que le build GitHub n'a pas réussi).

Instruction de reprise : lire cet historique, puis continuer sur la dernière version (CalmBreakout_19).

---

## Versions 13 à 17 (conversations précédentes)

### Version 14 — recherche aléatoire
- Mode « Recherche des seuils » : **Aléatoire (balayages)** (par défaut) ou **Grille classique**.
- Réglages : 20 k / 100 k / 250 k / 500 k combinaisons, 10 / 20 / 50 balayages, panier de 100 / 150 / 250 jetons.
- À chaque balayage, tirage de jetons dans le panier et lot de seuils tirés au hasard. Les 40 meilleurs de chaque balayage sont recontrôlés sur tout le panier, puis les 30 meilleurs sur 8 autres tirages (mesure de robustesse, exportée en CSV et JSON).
- Les 30 % de données récentes ne servent jamais à choisir un réglage.
- Jetons délistés exclus (GLMR, GNS, HEI, MOVR), forçage de FRAX conservés.
- Avertissement : plus on teste de combinaisons, plus le meilleur score peut être de la chance.

### Version 15 — calme calculé dès le démarrage
- Le scanner charge la durée de calme exigée + 150 bougies de chauffe (entre 250 et 1 000) et rejoue chaque jeton bougie par bougie, avec les mêmes règles que le backtest.
- Nouvelle tentative en cas d'échec de chargement, résumé dans le journal (« Historique rejoué : N/M jetons · calme déjà atteint : X · armés : Y »).
- Rattrapage par REST des bougies manquées (coupure réseau, veille), bougies reçues mises en attente puis appliquées dans l'ordre.
- Recalcul immédiat de l'état de tous les jetons quand on change les seuils de calme dans Réglages.
- Un jeton déjà armé peut déclencher un achat dès la première bougie en direct.

### Constat sur les résultats du backtest (Explosion, 1 h, 80 jetons, 381 jours)
- Réglages par défaut : 693 trades, 26 % gagnants, médiane −1,5 % par trade, profit factor 0,82, total −224 %.
- 9 trades à plus de +20 % faisaient presque tout le résultat positif (sans le meilleur : −404 %).
- Les 8 réglages optimisés échouaient à la validation (+0,25 R en optimisation, −0,20 R en validation ; corrélation 0,17). Un seul « validé » (0,05 R, profit factor 1,07), non distinguable de zéro.
- 57 % des trades ayant atteint +3 % finissaient perdants.
- Conclusion : optimiser davantage ne corrige pas le problème (le meilleur score est surtout de la chance).
- Pistes proposées : optimisation glissante, filtre de marché BTC, stratégie « Boîte de calme », résultats moins trompeurs (médiane, total sans les meilleurs trades).
- Remarque de l'utilisateur : le problème vient de seuils et réglages qui ne donnent rien, pas de la stratégie ; l'étude INIT montrait des calmes à 1,4–2 % d'écart EMA.

### Version 16
- Version intermédiaire utilisée comme base de la 17.

### Version 17 — seuils et réglages du backtest
- Nouvelle sortie **« Repli du gain max »** : le stop suit le plus haut et sort quand le prix a rendu un pourcentage de son gain maximal (active après +1 % de gain, 0 = désactivée par défaut). Présente dans le backtest, le scanner en direct, les Réglages, mémorisée par intervalle, exportée en JSON.
- Tirages concentrés sur la zone observée : la moitié des tirages avec calme de 0,8 à 3 % d'écart EMA pendant 24 à 96 h.
- Sorties testées : repli du gain 0 / 10 / 15 / 20 / 25 / 30 %, suivi du pic incluant 15 et 20 %.
- Classement par robustesse (coefficient de 0,25 à 1).
- Grille classique élargie (calmes de 1, 2, 3 %, durées jusqu'à 72 h, entrées de 2 à 8 %).
- Réglages par défaut du scanner inchangés (0,15 à 0,3 % de calme).

---

## Version 18 — passage au mode Demo de Binance

Ordre : basculer de `testnet.binance.vision` vers `demo.binance.com` et appliquer l'API au WebSocket.

- REST : `https://demo-api.binance.com` (heure serveur, règles des paires, solde, ordres signés).
- WebSocket : `wss://demo-stream.binance.com/stream` (utilisé quand « Données du marché réel » est désactivé).
- Constantes renommées (`DEMO_REST`, `DEMO_WS`), fonction `demoRules()`, textes de l'application et README mis à jour (Demo Trading).
- Les anciennes clés testnet ne fonctionnent plus : créer des clés HMAC_SHA256 dans la gestion des API de demo.binance.com.
- Avec « Marché réel » activé (par défaut), le flux de bougies reste `stream.binance.com` ; seuls les ordres passent par le Demo.
- Binance annonce des maintenances du mode Demo pendant lesquelles les bougies peuvent être périmées. Les prix du Demo sont proches du réel, mais pas identiques.

---

## Version 19 — stratégie « Qualité » et nettoyage du backtest

Demande : travailler sur la qualité des trades et non la quantité, exploiter seulement les exemples des captures d'écran **INIT/USDT (1h, 13/12/2026)** et **ALGO/USDT (1h, 03/12/2026)** ; un seul trade gagnant doit valoir mieux que 20 perdants ; nettoyer le backtest de tout le superflu.

### Stratégie (fichier `Quality.kt`)
1. **Boîte de calme** : le prix reste dans une boîte étroite pendant 12 à 24 h (EMA7, EMA25 et EMA99 enchevêtrées).
2. **Cassure** : bougie verte qui clôture au-dessus de la boîte, bien plus grande que les bougies de la boîte, avec gros volume et clôture près du plus haut.
3. **Pas de poursuite** si le prix est déjà trop haut au-dessus de la boîte.
4. **Stop** sous la bougie de cassure ; résultats en R (1 R = le risque pris).
5. **Sortie** : après +1 R, le stop suit et ne rend qu'une part du gain maximal (35 à 45 %) ; sortie si +1 R n'est pas atteint dans le délai.
6. Trois réglages fixes comparés, sans optimisation : **Strict** (24 h, boîte 8 %), **Équilibré** (18 h, 11 %), **Souple** (12 h, 15 %). Valeurs estimées à partir des captures, non ajustées sur des données. Pourcentages donnés pour 1 h, ajustés à l'intervalle (racine du temps).
7. Frais 0,10 % et glissement 0,05 % par côté ; entrée à l'ouverture de la bougie suivante ; validation sur les 30 % récents.

### Backtest allégé
- Supprimé : ancienne stratégie EMA et Explosion dans le backtest, recherche aléatoire, grille, affinage, robustesse, mode « Mouvementés / Mixte » (biais : tri sur l'amplitude du jour, donc sur des jetons déjà partis), CSV d'historique, étude de durée de calme, export JSON, fichier `Explosion.kt`.
- Conservé : jetons les plus échangés, intervalle, profondeur (2 000 / 5 000 / 10 000), nombre de jetons (40 / 80 / 150), export CSV des résultats, des trades et de l'analyse d'un jeton.
- Cartes de résultat : total, optimisation, validation, gain moyen sur perte moyenne (« 1 gagnant compense X perdants »), nombre de perdants compensés par le meilleur trade, total sans le meilleur trade, avertissement sous 15 trades.
- **Vérifier sur un jeton** : rejoue un réglage sur un jeton et explique pourquoi chaque grosse hausse est prise ou manquée (boîte trop large, volume, poursuite, risque…).
- Rappel : compenser 20 perdants exige environ +20 R par gagnant (par exemple +100 % avec un stop à 5 %), ce qui est rare.

### Limite connue
Le scanner en direct utilise toujours la logique EMA7/EMA25. Le brancher sur la stratégie Qualité demande des bougies complètes (ouverture, plus haut, plus bas), que le flux actuel ne fournit pas. À faire seulement si le backtest montre un avantage réel.

### Erreur de build (journal `6_Build_debug_APK`)
- Cause : l'ancien `Explosion.kt` était resté dans le dépôt GitHub (36 erreurs, plus un conflit de déclaration `MIN_RISK` avec `Quality.kt`).
- Correction : supprimer `app/src/main/java/com/calmbreakout/Explosion.kt` (ou vider le dossier `app/src/main/java/com/calmbreakout/` et y recopier le contenu du zip), puis relancer le build. Aucune autre erreur dans le journal.

---

## Version 21 — filtre de Momentum (feu vert avant tout ordre)

Demande : filtrer les cassures lentes ; la cassure doit être rapide ; le filtre de momentum donne le feu vert d'exécution, dans la stratégie, le backtest et le scanner.

- **Mesure** : hausse en % de la clôture sur les N dernières bougies (calculée sur les clôtures seulement, donc identique en backtest et en direct).
- **Backtest / stratégie Qualité** : nouveaux champs `momBars` et `momPct` dans chaque réglage (Strict : 2 bougies ≥ 5 % ; Équilibré : 3 bougies ≥ 4 % ; Souple : 3 bougies ≥ 3 %, valeurs 1 h ajustées en racine du temps). Nouvelle raison de refus « cassure trop lente » dans l'analyse d'un jeton.
- **Scanner** : Réglages « Momentum sur N barres » et « Momentum min % » (mémorisés par intervalle), activés par défaut (15 m : 3 bougies ≥ 2,0 % ; 30 m : ≥ 2,8 % ; 1 h : ≥ 4,0 %). Mettre 0 pour désactiver. En mode « signal à la clôture » la mesure se fait sur les clôtures ; en mode direct, la bougie en cours est incluse.
- Attention : activé par défaut, il réduit fortement le nombre d'achats du scanner (qualité plutôt que quantité).

---

## Version 22 — vérification des jetons sur Demo

- Au démarrage du scan, le moteur compare les jetons éligibles aux paires USDT en statut TRADING de `demo-api.binance.com` (exchangeInfo) et ne garde que celles qui existent. Les autres sont ignorées (pas d'historique téléchargé, pas de flux) et le journal indique leur nombre et quelques exemples.
- Si la liste Demo est vide ou indisponible, aucun filtre n'est appliqué (le scan ne s'arrête pas).
- Le badge « Surveillance seule » est supprimé de l'écran Scan, ainsi que le champ `tradable` du modèle.

---

## Version 23 — sortie FPV (force de poussée de volume)

Constat : le scanner fonctionne comme prévu. Premier trade du journal : WCTUSDT acheté à 0,02379 à 12:04:14, revendu 22 s plus tard à 0,02339 (−1,79 %), raison « Écart EMA décroissant ». La capture montre une bougie avec une mèche haute isolée (0,02409) : entrée au sommet d'un pic, puis retour du prix.

Demande : stratégie de sortie par FPVa = Momentum × Volume acheteur contre FPVv = Momentum × Volume vendeur ; garder tant que FPVa ≥ FPVv, sortir dès que FPVa < FPVv.

- Remarque : avec un seul momentum commun, il s'annule dans la comparaison (on ne comparerait que les volumes) et change de signe si le prix baisse. Implémentation retenue : momentum haussier = somme des hausses du prix (%) sur la fenêtre, momentum baissier = somme des baisses ; FPVa = haussier × volume acheteur, FPVv = baissier × volume vendeur.
- Volume acheteur = volume exécuté par des acheteurs au marché (champ `Q` du flux de bougies, en USDT), volume vendeur = le reste. Le flux bougies donne une mise à jour toutes les 1 à 2 s.
- Nouveau fichier `Fpv.kt` (suivi par position, remis à zéro à l'ouverture), flux enrichi (`quote`, `buyQuote`), réglage global « Sortie FPV : fenêtre » (1 s par défaut depuis la version 25, 0 = off).
- Chauffe de quelques secondes après l'ouverture : seuls les stops sur le prix agissent. Remplace la sortie « écart EMA décroissant » quand elle est active ; sans données récentes (> 15 s), retour à la sortie classique. Stop-loss, break-even, stops suiveurs et repli du gain restent actifs.
- Le journal affiche les valeurs au moment de la sortie (FPVa, FPVv, hausse/baisse, achats/ventes).
- Non reproduit dans le backtest : il travaille sur des bougies, sans le détail intra-bougie.

---

## Version 24 — FPV mesurée chaque seconde sur la bougie en cours

Précision de l'utilisateur : la FPV se calcule chaque seconde, sur la même bougie, à chaque variation de volume, à partir des dernières valeurs de variation du volume en fonction du momentum ; ce n'est pas une FPV sur 24 h.

- La version 23 s'appuyait sur le flux de bougies (une mise à jour toutes les 2 s en 15 min). Remplacée par un flux de transactions (`FlowStream.kt`, aggTrade) ouvert seulement pour les positions : abonnement dès l'ordre d'achat, désabonnement à la clôture, reconnexion automatique, positions reprises au démarrage incluses.
- `Fpv.kt` : chaque transaction alimente la seconde en cours (volume acheteur si l'acheteur est preneur de liquidité, sinon vendeur, en USDT ; dernier prix). Fenêtre glissante sur les N dernières secondes (10 s par défaut) : momentum haussier/baissier = somme des hausses/baisses du prix d'une seconde à l'autre ; FPVa = haussier × volume acheteur ; FPVv = baissier × volume vendeur.
- Évaluation chaque seconde (`fpvTick`) : on garde tant que FPVa ≥ FPVv, on sort dès que FPVa < FPVv (raison « Force vendeuse > acheteuse »). Chauffe de 2,5 s après l'ouverture. Sans flux de transactions connecté, retour à la sortie par écart EMA.
- Retrait des champs de volume ajoutés au flux de bougies en version 23 (plus utilisés).

---

## Version 25 — FPV sur la dernière seconde

Précision de l'utilisateur : FPVa = momentum haussier × volume acheteur ajouté à la bougie pendant la dernière seconde ; FPVv = momentum baissier × volume vendeur (volume « perdant ») ajouté à la bougie pendant la dernière seconde.

- `Fpv.kt` réécrit : transactions regroupées par tranches de 100 ms ; la mesure porte sur la dernière seconde glissante (réglage « Sortie FPV » : 1 par défaut = dernière seconde, plus grand = plus lissé, 0 = off).
- Momentum haussier/baissier = somme des hausses/baisses du prix d'une transaction à l'autre pendant la fenêtre (les deux camps peuvent être non nuls).
- Volume acheteur = volume ajouté par des achats au marché ; volume vendeur = volume ajouté par des ventes au marché.
- Évaluation chaque seconde ; chauffe de 2 s après l'ouverture ; aucune transaction dans la fenêtre = FPVa = FPVv = 0, position gardée.
- Risque connu : sur une seule seconde la mesure est très sensible au bruit ; les sorties peuvent être rapides. À ajuster en observant les trades Demo.

---

## Version 26 — vérification de la stratégie FPV sur les trades réels (Demo)

Journal `journal_tradesFPV.csv` (3 trades, 18/12/2026, total −0,72 USDT) et capture du journal de l'app.

| Trade | Tenue | Prix entrée → sortie | PnL affiché | Remarque |
|---|---|---|---|---|
| UNIUSDT | 11 s | 4,132 → 4,124 (−0,19 %) | −0,40 % | flux 15 576 achats / 24 445 ventes USDT ; frais aller-retour 0,2 % |
| RKLBBUSDT | 5 s | 57,79 → 57,86 (+0,12 %) | −2,82 % | achats 0 / ventes 10 USDT ; perte due à un reliquat invendu, pas au prix |
| USARBUSDT | 21 s | 4,98 → 4,97 (−0,20 %) | −0,45 % | achats 0 / ventes 23 USDT |

Constats :
1. **Défaut de calcul du PnL (sans lien avec la FPV)** : la quantité vendue est arrondie au pas de lot (0,33 au lieu de 0,33966 pour RKLBB). Le reliquat (≈ 0,56 USDT) restait compté comme une perte : −0,555 USDT affiché alors que le prix a monté de 0,12 %. Corrigé : le PnL ne compte que la part vendue, et le journal indique le reliquat non vendu.
2. **Décisions sur des flux dérisoires** : RKLBB et USARB sont sortis sur 10 et 23 USDT de ventes, 0 achat (FPVa = 0 dès qu'aucune hausse n'est mesurée, une seule petite vente suffit à sortir). Corrigé : nouveau réglage « Sortie FPV : volume minimum dans la fenêtre » (200 USDT par défaut) ; en dessous, la FPV ne décide pas et la position est gardée (stops sur le prix actifs).
3. **Sorties en quelques secondes** : sur les 3 trades, la FPV a clôturé 5 à 21 s après l'achat, à perte à cause des frais (0,2 % aller-retour). Après une cassure rapide, une pause avec FPVv > FPVa est fréquente. Non modifié (conforme à la règle demandée) ; pistes : durée minimale de tenue, marge (sortir seulement si FPVv > 1,5 × FPVa), fenêtre plus longue.
4. Échantillon trop petit (3 trades) pour juger la stratégie.

---

## Version 27 — moins de faux signaux de sortie FPV

Demande : lisser FPVa et FPVv par une courte moyenne mobile (EMA 5 ou 9) et exiger un volume minimum pour valider la sortie.

- `Fpv.kt` : nouvelle méthode `smooth` : EMA de période N (réglage « Sortie FPV : lissage EMA », 5 par défaut, 0 ou 1 = brut) appliquée à FPVa et FPVv, mise à jour à chaque évaluation (une par seconde). La sortie n'est décidée qu'après N évaluations.
- `Engine.kt` (`fpvTick`) : la comparaison FPVa < FPVv se fait sur les valeurs lissées ; le journal affiche les valeurs lissées et brutes.
- Filtre de volume : le volume minimum dans la fenêtre (version 26, 200 USDT) était déjà en place ; il reste obligatoire pour valider le signal. Aucun changement de logique.
- Non compilé ni testé (pas de compilateur Kotlin ici) ; à valider sur le prochain build et sur des trades Demo.

---

## Version 28 — hystérésis et fenêtre FPV plus longue

Demande : (1) ne pas sortir sur 50,1 % contre 49,9 % : exiger FPVv > 1,3 × FPVa ; (2) allonger la fenêtre de calcul à 10–15 s.

- Nouveau réglage « Sortie FPV : seuil FPVv / FPVa » (1,3 par défaut, de 1 à 5). Condition de sortie : FPVv lissée > seuil × FPVa lissée. Si FPVa = 0 et FPVv > 0, la sortie reste possible (si le volume minimum est atteint).
- Fenêtre glissante par défaut : 10 s (avant : 1 s). Les réglages déjà enregistrés gardent leur ancienne valeur : à remettre à 10 dans Réglages. La chauffe après ouverture est de 10 s avec cette fenêtre.
- L'EMA (version 27) et le volume minimum restent actifs. Journal : « FPVv x > 1,30 × FPVa y ».
- Non compilé ni testé.

---

## Prochaines étapes possibles
1. Relancer le build GitHub Actions après suppression de `Explosion.kt` ; corriger les éventuelles erreurs restantes (code jamais compilé en local).
2. Tester **INIT** et **ALGO** en 1h (profondeur 5 000 ou plus) dans « Vérifier sur un jeton » ; ajuster les seuils si ces deux exemples sont manqués.
3. Lancer le backtest sur 80 jetons et regarder la période de validation ; ne retenir un réglage que s'il est « Validé » et que le total sans le meilleur trade reste raisonnable.
4. Si un avantage réel apparaît : brancher la stratégie Qualité sur le scanner en direct (bougies complètes).
5. Pistes déjà évoquées : filtre de marché BTC, optimisation glissante.
