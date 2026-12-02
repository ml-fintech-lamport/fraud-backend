# Conception – Simulateur de transactions et console frontend

Nov 7, 2026 · @adnane biyoud

## Vue d'ensemble

Ce document complète la conception backend v6 : il reprend le simulateur automatique tel quel, y ajoute la création de transactions à la main, et décrit le frontend React qui pilote le tout. Il s'adresse à P1 (simulateur), P5 (frontend), P2 (cas connus) et P4 (tests de charge).

| Partie | Statut | Section |
| --- | --- | --- |
| Simulateur automatique : fichiers, jeu de données, requête, comportement, scénarios, démonstration | Repris tel quel de la section 17 de la v6 | Simulateur automatique |
| Transaction manuelle : formulaire, cas connus, vérité terrain | Nouveau | Transaction manuelle |
| Console de contrôle : API réservée à `ADMIN`, derrière la Gateway | Nouveau | Console de contrôle du simulateur |
| Frontend React : pages, sécurité, écrans, architecture | Nouveau | Les quatre sections Frontend |
| Calendrier, rôles, preuves d'acceptation, points ouverts | Mis à jour | Plan, rôles et points à valider |

**Règle qui ne change pas.** Seul le compte `SYSTEM` appelle `POST /api/v1/transactions/evaluate`. Un humain ne soumet jamais une transaction avec son propre jeton : il demande au simulateur, qui joue le système de paiement, de le faire. Le contrat de l'API, les rôles et la protection contre le sondage des seuils (principe 1 de la v6) restent donc intacts.

**Trois façons de créer une transaction**, de la plus automatique à la plus précise :

1. Une exécution automatique (`simulator.py`, ou un scénario lancé depuis la console) : des centaines de transactions réelles à un rythme réglé.
2. Une transaction manuelle depuis le formulaire de la console : une seule, avec le client et le montant choisis.
3. Un cas connu en un clic : une transaction préparée dont on connaît la décision attendue, pour la démonstration et les tests d'acceptation.

## Simulateur automatique (repris de la section 17)

Cette section reprend la section 17 de la conception v6 sans changement de fond. Les ajouts (transaction manuelle, console, frontend) sont dans les sections suivantes.

Le système de paiement est externe (principe 1) : aucun vrai paiement n'arrive jamais. Le simulateur le remplace. C'est un client qui se connecte avec le compte `SYSTEM`, rejoue de vraies transactions vers `POST /api/v1/transactions/evaluate` et compare les décisions de la plateforme avec les vraies étiquettes que l'API ne voit jamais. Il sert à tester pendant le développement, à démontrer le projet au professeur et à fournir des données réalistes aux tests de charge de P4.

### Propriétaire et fichiers

Le simulateur appartient au rôle P1, qui connaît le contrat de l'API. P2 fournit le jeu de test, P4 réutilise le même fichier dans k6, P5 affiche ce que le simulateur génère. Le dossier `simulator/` contient trois scripts Python sans dépendance :

| Fichier | Rôle |
| --- | --- |
| `prepare_sample.py` | Extrait `sample_transactions.jsonl` du CSV de test de P2 |
| `seed_customers.py` | Crée les clients de la simulation (`C-0001` à `C-1000`) avec un compte `ADMIN` |
| `simulator.py` | Envoie les transactions, mesure, compare aux étiquettes, écrit `report.json` |

### Jeu de données

- **Source.** Le jeu public choisi par P2 (par exemple un jeu de fraude par carte). On le télécharge depuis sa page, on vérifie sa licence et on cite la source dans le rapport. Aucun scraping.
- **Jeu de test uniquement.** Le simulateur rejoue le fichier de **test** de P2, celui que le modèle n'a jamais vu à l'entraînement. Sinon les résultats de la démonstration seraient trop beaux.
- **Pas de données inventées.** Les features des jeux publics sont souvent anonymisées : on ne peut pas les fabriquer au hasard, on rejoue des lignes réelles. Les features envoyées sont celles de `feature_schema.json` (P2 et P3).
- **Clients.** Ces jeux n'ont généralement pas d'identifiant client. Le simulateur tire `customerId` dans un pool de 1 000 clients (`C-0001` à `C-1000`), que `seed_customers.py` a créés auparavant. C'est une hypothèse de simulation à écrire dans le rapport.
- **Format du fichier.** Une ligne JSON par transaction : `{"id": 17, "amount": 12.5, "features": {"V1": -1.35, "Amount": 12.5}, "label": 0}`. Le champ `label` (0 légitime, 1 fraude) reste dans le simulateur.

### Requête envoyée et réponse attendue

```json
{
  "transactionId": "sim3f9a1c2e-0000001",
  "idempotencyKey": "sim3f9a1c2e-0000001",
  "customerId": "C-0421",
  "amount": 1250.00,
  "currency": "EUR",
  "timestamp": "2026-10-17T12:00:00.000Z",
  "features": { "V1": -1.35, "V2": 0.07, "Amount": 1250.0 }
}
```

```json
{
  "transactionId": "sim3f9a1c2e-0000001",
  "decision": "REVIEW",
  "fraudProbability": 0.47,
  "uncertainty": 0.31,
  "modelVersion": "fraud-clf-v3",
  "reason": "HIGH_UNCERTAINTY"
}
```

Chaque exécution a un identifiant (`sim` suivi de 8 caractères) qui préfixe les `transactionId` : relancer le simulateur ne provoque pas de conflit avec une exécution précédente.

### Ce que fait le simulateur

1. Se connecte avec le compte `SYSTEM` et se réauthentifie dès qu'il reçoit un `401`.
2. Construit chaque requête sans jamais envoyer l'étiquette.
3. Envoie à rythme constant (`--rate`), sans attendre les réponses : si le backend ralentit, le rythme ne baisse pas, comme avec de vrais clients. L'indicateur `envois_en_retard` signale que c'est le simulateur lui-même qui sature.
4. Rejoue une part des requêtes avec la même clé (`--duplicate-ratio`) et vérifie que la décision est identique : c'est la preuve d'idempotence.
5. Compare aux étiquettes et écrit `report.json` : fraudes bloquées, en revue ou manquées, légitimes bloquées ou envoyées en revue à tort, taux de revue et de repli, latences p50, p95 et p99, erreurs HTTP par code.
6. Compte les réponses par pod grâce à l'en-tête `X-Served-By` (`repartition_par_pod` dans le rapport) : c'est la preuve visible de la répartition de charge de Kubernetes.
7. Avec `--metrics-port`, expose `sim_requests_total`, `sim_decisions_total` (décision selon la vraie étiquette) et `sim_latency_seconds` à Prometheus. C'est la source du tableau de bord « performance du modèle » : seul le simulateur connaît la vérité terrain.

### Scénarios

| Scénario | Ce qu'il montre |
| --- | --- |
| `normal` | Trafic stable de 5 req/s pendant 60 s, 2 % de fraudes |
| `spike` | Pic de fraude à 30 % pendant 20 s, puis retour au calme |
| `load` | Paliers de 10, 50 et 150 req/s (un aperçu : les tests de charge sérieux sont ceux de k6) |
| `demo` | 110 s : trafic normal, pic de fraude, panne du `ml-service`, reprise |
| `custom` (défaut) | Un seul palier réglé par `--rate`, `--duration` et `--fraud-ratio` |

### Démonstration au professeur

Trois façons de tester, de la plus simple à la plus complète : Swagger UI (springdoc) pour envoyer une transaction à la main, le simulateur pour un scénario complet, le dashboard de P5 pour voir les décisions arriver et clore un cas de revue.

```bash
export SIM_USER=...  SIM_PASSWORD=...          # compte SYSTEM
export SEED_USER=... SEED_PASSWORD=...         # compte ADMIN
python seed_customers.py --count 1000
python prepare_sample.py --input test.csv --exclude Time --n-legit 2000 --n-fraud 200
python simulator.py --dry-run                  # affiche 3 requêtes sans rien envoyer
python simulator.py --scenario demo
```

Déroulé du scénario `demo` : 30 s de trafic normal, 20 s de pic de fraude, 30 s pendant lesquelles on arrête `ml-service` (le script l'indique ; les décisions passent en `REVIEW` / `FALLBACK`), puis 30 s après sa relance (le circuit breaker se referme et le taux de repli retombe à zéro). Pendant ce temps, un analyste clôt un cas dans le dashboard, et le système de paiement relit la décision finale par `GET /transactions/{id}`.

Preuves d'acceptation : le rapport montre 100 % de rejeux avec une décision identique ; les fraudes manquées, bloquées et envoyées en revue sont comptées séparément ; pendant la panne, le taux de repli approche 100 % et aucune requête ne reçoit d'erreur `5xx`.

Le scénario `demo` ne couvre que le backend. La démonstration de 5 minutes de tout le projet est décrite en section 20 de la v6.

**Limites.** Le simulateur ne remplace pas k6 pour la charge (connexions persistantes par thread, mais un seul processus). Il n'a qu'un compte `SYSTEM`, donc il ne teste pas plusieurs systèmes de paiement. Les données qu'il rejoue sont réelles, mais le trafic est simulé.

## Transaction manuelle

Une transaction manuelle est toujours envoyée par le simulateur, jamais par l'utilisateur : le formulaire de la console demande à l'API de contrôle (rôle `ADMIN`) de construire la requête et de l'envoyer avec le compte `SYSTEM`. Elle sert à démontrer un cas précis, à reproduire un problème et à créer à la demande un cas de revue pour l'analyste.

### Ce que l'utilisateur choisit

| Champ | Choix dans le formulaire | Règle de validation |
| --- | --- | --- |
| Client | Liste avec recherche, alimentée par `GET /api/v1/customers` | Doit exister. `C-0001` à `C-1000` sont actifs ; `C-9001` (suspendu) et `C-9002` (clôturé) servent aux tests |
| Montant | Nombre avec deux décimales | Au moins 0,01 (contrat de `evaluate`) |
| Devise | Trois lettres majuscules, `EUR` par défaut | `^[A-Z]{3}$` (contrat de `evaluate`) |
| Source des features | `SAMPLE` (ligne réelle du jeu de test) ou `CUSTOM` (JSON collé) | Voir ci-dessous |
| Profil (si `SAMPLE`) | `LEGIT`, `FRAUD`, ou une ligne précise par son `sampleId` | `sampleId` existe dans `sample_transactions.jsonl` |
| Features (si `CUSTOM`) | Zone de texte JSON de nombres | 64 clés au plus, nombres finis, noms présents dans `feature_schema.json` |

### Ce que le simulateur ajoute côté serveur

- **`transactionId`** : `man`, 8 caractères, tiret, puis un compteur sur 7 chiffres (`man7c1d9e04-0000001`). Le navigateur ne le choisit pas, ce qui empêche d'écraser ou de rejouer une transaction existante.
- **`idempotencyKey`** : identique au `transactionId`, sauf dans les cas connus de rejeu.
- **`timestamp`** : l'heure du serveur du simulateur.
- **Montant et feature `Amount`** : si les features contiennent `Amount` et que le montant du formulaire est différent, le simulateur aligne `Amount` sur le montant et marque la réponse `featuresAdjusted: true`. La transaction n'est alors plus une ligne réelle : sa vérité terrain devient `UNKNOWN`.
- **Vérité terrain** : l'étiquette de la ligne (`LEGIT`, `FRAUD` ou `UNKNOWN`) ne part jamais vers la plateforme. Elle est renvoyée seulement à la console, pour comparer la décision à la réalité.

### Pourquoi on ne saisit pas les features à la main

Les features des jeux publics sont anonymisées (`V1`, `V2`, ...) : un humain ne peut pas les inventer de façon réaliste, et la règle « pas de données inventées » de la section 17 reste valable. Le mode `SAMPLE` rejoue donc une vraie ligne, et le mode `CUSTOM` est réservé aux essais avancés.

Les transactions manuelles ne sont **pas** comptées dans `sim_decisions_total` : quelques cas choisis à la main fausseraient la matrice de confusion du tableau de bord « performance du modèle ». Elles ont leur propre compteur, `sim_manual_total{decision,reason,status}`.

### Réponse de la console

```json
{
  "transactionId": "man7c1d9e04-0000001",
  "httpStatus": 200,
  "decision": "BLOCK",
  "reason": "HIGH_PROBABILITY",
  "fraudProbability": 0.91,
  "uncertainty": 0.08,
  "modelVersion": "fraud-clf-v3",
  "latencyMs": 142,
  "traceId": "c0a80101-8b5e-4c7a-9a99-4c6e9e1c0001",
  "servedBy": "transaction-service-7d9f6c-x2k4p",
  "groundTruth": "FRAUD",
  "verdict": "FRAUD_BLOCKED",
  "featuresAdjusted": false
}
```

En cas d'erreur de la plateforme (`400`, `409`, `422`, `429`, `503`), `httpStatus` reprend le code, et `error` et `message` reprennent le format `ErrorResponse` de `common.v1.yaml`. Le champ `verdict` classe le résultat comme le rapport automatique : `FRAUD_BLOCKED`, `FRAUD_REVIEWED`, `FRAUD_MISSED`, `LEGIT_APPROVED`, `LEGIT_REVIEWED`, `LEGIT_BLOCKED` ou `UNKNOWN`.

### Cas connus : un clic, une décision attendue

Un cas connu est une recette préparée côté serveur dont on connaît le résultat. Elle est listée dans `known_cases.json`, fourni par P2 (choix des lignes) et P1 (cas d'idempotence et de client). Le fichier contient une vingtaine de cas, valables pour une version de modèle et de règles inscrite dans le fichier : si la plateforme en utilise une autre, la console l'affiche et ne marque pas le cas en échec.

| Cas | Ce que le simulateur envoie | Résultat attendu |
| --- | --- | --- |
| `legit-small` | Ligne légitime sûre, client actif | `200`, `APPROVE`, `LOW_RISK` |
| `fraud-obvious` | Ligne de fraude nette, client actif | `200`, `BLOCK`, `HIGH_PROBABILITY` |
| `ambiguous` | Ligne proche des seuils | `200`, `REVIEW`, `HIGH_UNCERTAINTY` |
| `suspended-customer` | Ligne légitime, client `C-9001` | `200`, `REVIEW`, `CUSTOMER_UNVERIFIED` |
| `closed-customer` | Client `C-9002` | `422`, `VALIDATION_ERROR`, rien n'est écrit |
| `unknown-customer` | Client `C-9999`, absent de la base | `422`, `VALIDATION_ERROR` |
| `replay-same-key` | La même requête deux fois | Deux `200` avec la même décision |
| `key-conflict` | Même clé, montant différent | `409`, `CONFLICT` |
| `invalid-currency` | Devise `eur` en minuscules | `400`, `VALIDATION_ERROR` |
| `invalid-features` | Une feature qui n'est pas un nombre | `400`, `VALIDATION_ERROR` |

Les cas qui envoient volontairement une requête invalide (`invalid-currency`, `invalid-features`, `unknown-customer`) n'existent que côté serveur : le formulaire, lui, refuse ces valeurs avant l'envoi. La panne de `ml-service` ne peut pas se déclencher depuis le navigateur : on l'arrête avec `kubectl` pendant le scénario `demo`.

### Le même outil en ligne de commande

Le script `simulator.py` offre les mêmes fonctions sans la console, pour que P1 teste sans le frontend et pour que la CI rejoue les cas connus :

```bash
python simulator.py send --customer C-0421 --amount 1250 --profile fraud
python simulator.py send --customer C-0421 --sample-id 17
python simulator.py send --known-case ambiguous
python simulator.py known-cases        # rejoue tout, affiche attendu et obtenu, code retour 1 en cas d'écart
```

Swagger UI reste possible pour les développeurs, mais seulement avec un jeton `SYSTEM` obtenu à la main, et seulement en environnement de développement.

## Console de contrôle du simulateur

Le simulateur automatique de la section 2 tourne en ligne de commande. Pour que le frontend le pilote, on ajoute un petit service, `simulator-control` (FastAPI, port 8087), qui lance, arrête et suit les exécutions, et qui envoie les transactions manuelles. Il ne contient aucune logique de décision : il fabrique des requêtes et les envoie à la plateforme comme le ferait un client.

### Chemin d'une requête

1. Le navigateur appelle la Gateway : `https://<gateway>/api/v1/simulator/...` avec le jeton de l'administrateur.
2. La Gateway vérifie le JWT et le rôle `ADMIN`, supprime tout en-tête `X-User-*` entrant, puis transmet à `simulator-control`.
3. `simulator-control` obtient un jeton `SYSTEM` de courte durée auprès d'`auth-service` (identifiants de service lus dans l'environnement, jamais dans le navigateur).
4. Il envoie la transaction à la Gateway sur `POST /api/v1/transactions/evaluate`, comme n'importe quel client. Le flux de décision reste donc le même que pour un vrai client : Gateway, `transaction-service`, `risk-management-service`, `ml-service`.

Règle de sécurité centrale : le navigateur ne reçoit jamais le jeton `SYSTEM`, et aucun jeton `SYSTEM` n'est accepté sur `/api/v1/simulator/**`. Ainsi un compte compromis qui n'a pas le rôle `ADMIN` ne peut pas piloter le simulateur.

### API de contrôle

| Méthode et chemin | Rôle | Fonction |
| --- | --- | --- |
| `POST /api/v1/simulator/runs` | `ADMIN` | Démarre une exécution : scénario, durée, débit, graine aléatoire |
| `GET /api/v1/simulator/runs` | `ADMIN` | Liste les exécutions (en cours et terminées) |
| `GET /api/v1/simulator/runs/{runId}` | `ADMIN` | État, compteurs, latences, matrice de confusion |
| `POST /api/v1/simulator/runs/{runId}/stop` | `ADMIN` | Arrête proprement l'exécution |
| `GET /api/v1/simulator/runs/{runId}/report` | `ADMIN` | Rapport final au format JSON |
| `POST /api/v1/simulator/transactions` | `ADMIN` | Envoie une transaction manuelle (section 3) |
| `GET /api/v1/simulator/known-cases` | `ADMIN` | Liste les cas connus |
| `POST /api/v1/simulator/known-cases/{caseId}/run` | `ADMIN` | Rejoue un cas et compare au résultat attendu |
| `GET /api/v1/simulator/samples` | `ADMIN` | Aperçu paginé du jeu de test (identifiant, étiquette, sans les features brutes) |

Les erreurs reprennent le format `ErrorResponse` de `common.v1.yaml`, avec `traceId` : c'est le contrat commun qui fait foi, y compris pour ce service.

### Règles de protection

- **Une seule exécution à la fois** (`409 CONFLICT` sinon), pour ne pas saturer la plateforme par erreur.
- **Plafonds serveur** : débit maximal et durée maximale par exécution, écrits dans la configuration ; le navigateur peut seulement demander moins.
- **Plafond en dur pour le scénario `load`** : il ne s'active que si la variable d'environnement `SIM_ALLOW_LOAD=true` est posée, donc jamais par défaut.
- **Quotas de la Gateway** : le compte `SYSTEM` a son quota plus élevé, mais les rafales restent limitées ; un `429` est compté et affiché, pas contourné.
- **Validation stricte** : mêmes règles que pour la transaction manuelle (section 3), rejet de tout champ inconnu.
- **Aucun secret dans les réponses** : ni jeton, ni mot de passe, ni chemin de fichier. Les features brutes ne sont jamais renvoyées au navigateur.
- **Piste d'audit** : chaque démarrage, arrêt et transaction manuelle émet un événement vers `audit-service` avec l'identifiant de l'administrateur (`sub`) et le `runId`. L'acteur des transactions elles-mêmes reste `system`, ce qui se distingue par le préfixe `man` du `transactionId`.
- **Docker** : mêmes protections que les autres services (utilisateur non root, système de fichiers en lecture seule, capacités supprimées, limites de mémoire), aucun port publié hors Gateway.

### Métriques exposées

| Métrique | Contenu |
| --- | --- |
| `sim_requests_total{status}` | Requêtes envoyées par code HTTP |
| `sim_decisions_total{decision,reason,truth}` | Décisions des exécutions automatiques, avec la vérité terrain |
| `sim_manual_total{decision,reason,status}` | Transactions manuelles |
| `sim_latency_seconds` | Histogramme de latence bout en bout |
| `sim_run_active` | 1 si une exécution est en cours |

Ces métriques alimentent le tableau de bord Grafana « performance du modèle » et sont reprises dans la console frontend.

## Frontend : pages et rôles

Le frontend est l'application React de P5. Il ne contient aucune règle métier : il affiche ce que renvoie la Gateway et envoie des formulaires validés. Toute décision d'accès est refaite côté serveur ; cacher un bouton n'est qu'un confort, pas une protection.

### Rôles

| Rôle | Qui | Ce qu'il voit |
| --- | --- | --- |
| `CUSTOMER` | Client final | Ses propres informations et ses propres transactions |
| `ANALYST` | Analyste fraude | Transactions, décisions, file de revue, avec droit de trancher |
| `ADMIN` | Administrateur | Tout ce qui précède, plus clients, audit, simulateur, santé du système |

### Pages et accès

| Page | Chemin | Rôles | Contenu |
| --- | --- | --- | --- |
| Connexion | `/login` | Public | Formulaire, messages d'erreur génériques |
| Tableau de bord | `/` | Tous | Résumé selon le rôle |
| Transactions | `/transactions` | `ANALYST`, `ADMIN` | Liste filtrable, détail avec décision, raison, probabilité, incertitude, version du modèle, `traceId` |
| File de revue | `/reviews` | `ANALYST`, `ADMIN` | Décisions `REVIEW` à trancher (approuver ou bloquer, avec motif) |
| Mes transactions | `/me` | `CUSTOMER` | Historique personnel, sans données de modèle |
| Clients | `/customers` | `ADMIN` | Liste, détail, statut |
| Audit | `/audit` | `ADMIN` | Journal en lecture seule, filtres par type, acteur, date |
| Simulateur | `/simulator` | `ADMIN` | Console de la section 7 |
| Système | `/system` | `ADMIN` | État des services, liens vers Grafana |
| Accès refusé | `/403` | Tous | Message neutre |

Si un `CUSTOMER` ou un `ANALYST` tape l'adresse d'une page réservée, il arrive sur `/403`. Les menus n'affichent que ce que le rôle permet. Cette règle d'affichage est vérifiée par un test, mais la vraie barrière reste la Gateway : un `403` y est renvoyé même si quelqu'un appelle l'API directement.

### Qui voit quelles données

- Le `CUSTOMER` ne voit jamais `fraudProbability`, `uncertainty` ni `modelVersion` : ces valeurs aideraient un fraudeur à ajuster ses tentatives.
- L'`ANALYST` voit les décisions et les raisons, mais pas les données personnelles au-delà de l'identifiant client.
- Les adresses e-mail n'apparaissent que sur la page des clients, pour l'`ADMIN`.
- Les `features` brutes ne sont affichées nulle part.

## Frontend : authentification et sécurité

Le navigateur est un environnement hostile : tout ce qu'il stocke peut être volé par une faille XSS. Les règles suivantes limitent les dégâts.

### Jetons

- **Jeton d'accès** (JWT de courte durée) : gardé en mémoire JavaScript seulement, jamais dans `localStorage` ni `sessionStorage`. Un rechargement de page le perd, et on le récupère par le renouvellement.
- **Jeton de renouvellement** : cookie `HttpOnly`, `Secure`, `SameSite=Strict`, limité au chemin de renouvellement. Le JavaScript ne peut pas le lire.
- **Renouvellement** : le frontend appelle le point de renouvellement quand l'API répond `401`, une seule fois, puis rejoue la requête. Si cela échoue, retour à `/login`.
- **Déconnexion** : appel serveur qui révoque le jeton de renouvellement, puis effacement de la mémoire.

Point à valider avec l'équipe : `auth-service` renvoie aujourd'hui le jeton de renouvellement dans le corps JSON. Pour le cookie `HttpOnly`, il faut un changement côté `auth-service` et Gateway (voir section 9). En attendant, le jeton de renouvellement peut rester en mémoire, ce qui est moins pratique mais sans danger de stockage persistant.

### Protection contre les attaques web

| Risque | Règle |
| --- | --- |
| XSS | React échappe par défaut ; interdiction de `dangerouslySetInnerHTML` (règle ESLint bloquante) ; en-tête `Content-Security-Policy` stricte : `default-src 'self'`, aucun script inline, aucune ressource externe |
| CSRF | Le jeton d'accès est envoyé dans `Authorization`, pas dans un cookie ; le cookie de renouvellement est `SameSite=Strict` et ne sert qu'à un point précis |
| Clickjacking | `frame-ancestors 'none'` et `X-Frame-Options: DENY` |
| CORS | Une seule origine autorisée, configurée dans la Gateway (point GW-R15) ; pas de `*` |
| Fuite d'informations | `Referrer-Policy: no-referrer`, pas de jeton ni de donnée personnelle dans les adresses, pas d'informations sensibles dans la console du navigateur |
| Dépendances | `npm ci` avec fichier de verrouillage, `npm audit` dans la CI, pas de CDN : tout est servi par l'image |
| Secrets | Aucun secret dans le code ni dans l'image : le frontend ne connaît que l'adresse de la Gateway |

### Comportement de l'interface

- Les messages d'erreur de connexion sont génériques (« identifiants invalides »), comme le renvoie `auth-service`.
- Inactivité : déconnexion automatique après une durée fixée (15 minutes par défaut), avec avertissement.
- Un `429` affiche le délai avant de réessayer ; les boutons d'envoi sont désactivés pendant l'appel pour éviter les doubles clics.
- Chaque erreur affichée montre le `traceId`, que l'utilisateur peut transmettre au support pour retrouver la trace complète.
- Les actions sensibles (trancher une revue, arrêter une exécution, lancer `load`) demandent une confirmation explicite.

## Frontend : écrans

### Console du simulateur (`/simulator`, `ADMIN`)

L'écran est divisé en quatre zones.

1. **Exécution automatique** : choix du scénario (`normal`, `spike`, `load`, `demo`, `custom`), durée, débit, graine. Boutons Démarrer et Arrêter. Le scénario `load` demande une confirmation et reste grisé si le serveur ne l'autorise pas.
2. **Suivi en direct** : requêtes par seconde, répartition `APPROVE` / `REVIEW` / `BLOCK`, latence p50 et p95, erreurs par code HTTP, matrice de confusion (vérité terrain contre décision). Mise à jour toutes les 2 secondes par interrogation de `GET /runs/{runId}`.
3. **Transaction manuelle** : le formulaire de la section 3, avec recherche de client, bascule `SAMPLE` / `CUSTOM`, et un résultat affiché en carte (décision, raison, probabilité, latence, `traceId`, instance qui a répondu, vérité terrain et verdict).
4. **Cas connus** : tableau des cas avec résultat attendu, bouton Rejouer, et pastille verte ou rouge selon que le résultat obtenu correspond. Un bouton « Tout rejouer » affiche un résumé comme la commande `known-cases`.

Les résultats d'une transaction manuelle apparaissent aussi dans la page Transactions avec une étiquette « manuelle », reconnue par le préfixe `man`. Sans changement de contrat, c'est la seule différence visible.

### Transactions et revue (`ANALYST`, `ADMIN`)

- **Liste** : tri par date, filtres par décision, raison, client, plage de dates ; pagination côté serveur, jamais de chargement complet.
- **Détail** : décision, raison en clair (par exemple « incertitude élevée du modèle »), probabilité et incertitude en jauge, version du modèle, `traceId` avec bouton Copier, lien vers la trace dans Grafana.
- **File de revue** : les `REVIEW` en attente, les plus anciennes d'abord ; l'analyste approuve ou bloque, avec un motif obligatoire de 10 caractères au moins. La décision est révérée côté serveur et auditable. Le point d'API correspondant doit être confirmé avec le coéquipier de `transaction-service` (section 9).

### Clients, audit, système (`ADMIN`)

- **Clients** : liste paginée avec recherche, détail avec statut (`ACTIVE`, `SUSPENDED`, `CLOSED`) ; modification du statut avec confirmation.
- **Audit** : tableau en lecture seule, filtres par type d'événement, acteur et dates, pagination par curseur ; aucun bouton de modification ou de suppression n'existe, car l'API n'en propose pas.
- **Système** : état de chaque service (vert, orange, rouge) à partir des sondes de santé de la Gateway, et liens vers les neuf tableaux de bord Grafana.

### États communs à tous les écrans

Chaque écran gère quatre états : chargement (squelette), vide (message utile), erreur (message, `traceId`, bouton Réessayer) et succès. Les erreurs `401` provoquent un renouvellement, les `403` mènent à `/403`, les `429` et `503` affichent un délai ou un message « service momentanément indisponible ».

### Accessibilité et sobriété

Navigation au clavier, libellés sur tous les champs, contraste suffisant, et un résultat jamais indiqué par la seule couleur (la décision est aussi écrite en toutes lettres). Pas d'animation inutile, pas de bibliothèque lourde : l'application doit rester rapide sur un portable ordinaire pendant la démonstration.

## Frontend : architecture, déploiement et tests

### Choix techniques

| Sujet | Choix | Raison |
| --- | --- | --- |
| Base | React et TypeScript, Vite | Typage qui attrape les erreurs de contrat avant l'exécution |
| Navigation | React Router, routes protégées par rôle | Une seule fonction `RequireRole` réutilisée |
| Données | TanStack Query | Cache, relance et états de chargement standard |
| Formulaires | React Hook Form et Zod | Validation côté navigateur identique aux règles du contrat |
| Client d'API | Un module unique `api/client.ts` | Ajoute le jeton, gère `401`, lit `ErrorResponse` ; aucun appel direct ailleurs |
| Types | Générés depuis les fichiers de `contracts/http/` | Le contrat reste la seule source de vérité |
| Graphiques | Une bibliothèque légère, ou des graphiques intégrés Grafana | Éviter de refaire Grafana ; la console n'affiche que le suivi de l'exécution en cours |

### Arborescence

```text
frontend/
  src/
    api/          client.ts, types générés, un fichier par ressource
    auth/         contexte d'authentification, RequireRole, renouvellement
    pages/        Login, Dashboard, Transactions, Reviews, Me, Customers,
                  Audit, Simulator, System, Forbidden
    components/   tableaux, cartes de décision, formulaires, états vides
    lib/          formats de date et de montant, validation Zod
  nginx.conf      en-têtes de sécurité, repli sur index.html
  Dockerfile
```

### Déploiement

- **Image** : construction en deux étapes. La première compile avec Node ; la seconde ne garde que les fichiers statiques derrière `nginx-unprivileged` (utilisateur non root, système de fichiers en lecture seule, `cap_drop ALL`).
- **Origine** : le plus simple et le plus sûr est de servir le frontend et l'API depuis le même nom d'hôte, la Gateway proxifiant `/api` et un serveur statique servant le reste. Ainsi pas de CORS, et le cookie `SameSite=Strict` fonctionne. Si le frontend reste sur un autre port pendant le développement, on active CORS pour cette origine seulement.
- **Configuration** : adresse de l'API lue au démarrage depuis un fichier `config.json` monté en lecture seule, pas figée dans le code.
- **Kubernetes** : un `Deployment` avec deux réplicas, un `Service` interne, et l'Ingress qui regroupe frontend et Gateway sous le même domaine.

### Tests

| Type | Outil | Ce qu'on vérifie |
| --- | --- | --- |
| Unitaires | Vitest | Validation des formulaires, formats, client d'API (renouvellement une seule fois) |
| Composants | Testing Library | Chaque rôle voit les bons menus ; `/403` pour une page interdite ; états chargement, vide, erreur |
| Bout en bout | Playwright | Connexion, transaction manuelle `legit-small`, cas `suspended-customer`, déconnexion |
| Sécurité | ESLint, `npm audit` | Aucune injection de HTML, aucune vulnérabilité haute dans la CI |
| Accessibilité | axe via Playwright | Aucune violation grave sur les pages principales |

Les tests de bout en bout s'exécutent contre le compose complet, avec la même graine pour un résultat reproductible.

## Plan, rôles et points à valider

### Répartition

| Qui | Travail |
| --- | --- |
| P1 (backend) | Route Gateway `/api/v1/simulator/**` réservée à `ADMIN`, compte `SYSTEM` pour le simulateur, événements d'audit, ajustements d'`auth-service` pour le cookie de renouvellement |
| P2 (ML) | Jeu de test, `feature_schema.json`, `known_cases.json`, vérité terrain |
| P3 (MLOps) | `simulator-control` : API de contrôle, métriques `sim_*`, image Docker, CI |
| P4 (Kubernetes) | Déploiements `simulator-control` et frontend, Ingress commun, test de charge `load` |
| P5 (frontend et observabilité) | Application React, console, tableaux de bord Grafana, tests de bout en bout |

### Ordre de réalisation

1. **Avant le jalon J2 (8 novembre)** : le simulateur en ligne de commande envoie des transactions normales via la Gateway avec un jeton `SYSTEM` ; c'est le chemin critique, rien d'autre ne passe avant.
2. **Ensuite** : transaction manuelle et cas connus en ligne de commande (mêmes fonctions que la console, testables sans frontend).
3. **Puis** : `simulator-control` et ses routes sur la Gateway.
4. **Puis** : le frontend, d'abord connexion et pages de lecture, ensuite la console et la file de revue.
5. **Avant la démonstration** : scénario `demo` de bout en bout, tableaux de bord, tests Playwright.

### Points à valider avec l'équipe

| # | Point | Pourquoi |
| --- | --- | --- |
| 1 | `CUSTOMER_UNVERIFIED` n'est pas dans l'énumération `reason` de `transactions-evaluate.v1.yaml` | Le cas `suspended-customer` l'attend ; il faut l'ajouter au contrat ou changer la raison |
| 2 | La section 18 de la conception précédente parle de Problem Details (RFC 9457), alors que le contrat imposé est `ErrorResponse` de `common.v1.yaml` | Une seule forme d'erreur partout ; le contrat fait foi |
| 3 | Les transactions manuelles apparaissent avec l'acteur `system` dans l'audit | Pour savoir quel administrateur les a lancées, il faut un champ `triggeredBy` dans les événements, donc un changement de contrat à décider avec le coéquipier A |
| 4 | Point d'API de décision pour la file de revue | À définir avec le coéquipier A (`transaction-service`) |
| 5 | Cookie `HttpOnly` pour le jeton de renouvellement | Changement dans `auth-service` et la Gateway ; sinon rester sur le jeton en mémoire |
| 6 | Les exemples de contrat utilisent des adresses e-mail comme acteurs | `audit-service` attend l'identifiant (`sub`) ; à aligner |
| 7 | Les quotas de la Gateway sont par réplica | Avec plusieurs réplicas, le quota réel est multiplié ; à accepter ou à centraliser |
| 8 | Identifiants de service en variables d'environnement | Temporaire ; passer aux secrets Kubernetes montés en fichiers |

### Critères de réussite

- Un administrateur lance `demo` depuis la console et voit les décisions, les latences et la matrice de confusion bouger.
- Une transaction manuelle `legit-small` donne `APPROVE`, et `fraud-obvious` donne `BLOCK`.
- Le cas `suspended-customer` arrive dans la file de revue et l'analyste le tranche.
- Un `CUSTOMER` ou un `ANALYST` ne peut ni ouvrir `/simulator` ni appeler son API (`403`).
- Arrêter `ml-service` pendant `demo` produit des décisions `REVIEW` avec la raison `FALLBACK`, sans aucune erreur visible pour l'utilisateur.
- Chaque démarrage et arrêt d'exécution et chaque transaction manuelle figure dans le journal d'audit.
