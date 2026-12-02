# Conception backend – Plateforme antifraude MLOps

Oct 10, 2026 · @adnane biyoud · version 5, révisée le 19 oct. 2026 (journal des corrections en section 19, conformité au sujet en section 21, tous les diagrammes UML en section 22)

## À lire d'abord : le backend en bref

Le backend (rôle P1) reçoit les transactions, les valide et les prépare, demande une prédiction au modèle, décide (autoriser, bloquer ou envoyer en revue), puis garde la trace de chaque décision et prévient les analystes. Les quatre autres rôles l'alimentent ou l'utilisent. Ce document est la référence commune : chaque section dit ce qui est fait, par qui, et selon quels contrats.

```mermaid
flowchart LR
    P2["P2 : pipeline ML<br/>modèle, features, seuils de départ, jeu de test"]
    P3["P3 : MLOps et ml-service<br/>POST /predict"]
    P1["P1 : backend<br/>Gateway et six microservices Spring Boot"]
    P4["P4 : Kubernetes, CI/CD, charge<br/>images, sondes, tests de pannes"]
    P5["P5 : dashboard et observabilité<br/>API REST, métriques"]
    P2 -- "modèle, features, seuils" --> P1
    P2 -- "modèle enregistré" --> P3
    P1 <-->|"contrat /predict"| P3
    P1 -- "images, sondes, variables" --> P4
    P1 -- "API REST, métriques" --> P5
```

| Rôle | Ce que le backend lui fournit | Ce que le backend attend de lui | Sections |
| --- | --- | --- | --- |
| P2, pipeline ML | Le format des transactions et des décisions, et les données produites pour juger le modèle en situation réelle | Le modèle retenu, sa liste de features (`feature_schema.json`), ses seuils de départ d'incertitude et de blocage, le jeu de test pour le simulateur | 9, 10, 17 |
| P3, MLOps et service ML | Le contrat d'appel `POST /predict` et le comportement de repli quand le service ne répond pas | Un service FastAPI avec `/health`, `/ready`, `/metrics`, qui charge le modèle enregistré dans MLflow | 9, 10 |
| P4, Kubernetes et CI/CD | Un Dockerfile par module, les ports, sondes, variables et secrets, la topologie RabbitMQ | Les images, les manifestes Kubernetes, le pipeline CI/CD, l'environnement local, les tests de charge et de pannes | 13, 15, 16, 17, 20 |
| P5, dashboard et observabilité | Les API REST (transactions, revue, règles, audit, notifications) et les métriques Prometheus | Le dashboard React, les tableaux de bord Grafana et les règles d'alerte vers Alertmanager | 5 à 12, 17, 18, 20 |

**Par où commencer selon ton rôle.** Tout le monde lit la section 4 (le cycle de vie d'une transaction) et la section 13. P2 et P3 lisent ensuite les sections 9 et 10. P4 lit les sections 13, 15, 16 et 17 (le simulateur sert aussi aux tests de charge). P5 lit les sections 5 à 12, la section 17 et la section 18, qui liste toutes les API. Tous lisent la section 20 (livrables et démonstration) et la section 21, qui relie chaque exigence du sujet à sa preuve et à son vérificateur. La section 22 donne le catalogue de tous les diagrammes UML.

### Une seule source par sujet

Les incohérences de la première version venaient d'une même information écrite à plusieurs endroits. Chaque sujet a donc une section de référence ; les autres sections renvoient vers elle au lieu de la recopier.

| Sujet | Source unique | Ce que font les autres sections |
| --- | --- | --- |
| Endpoints, rôles autorisés, codes de réponse | Section 18 | Les tableaux « Endpoints » des sections 5 à 10 décrivent le comportement ; le script `check_doc.py` vérifie qu'ils concordent avec la section 18 |
| Événements, clés de routage, charges utiles | Catalogue de la section 12 | Les sections 9 et 11 nomment les événements sans recopier leur contenu |
| États d'une transaction et d'une clé d'idempotence | Section 4 | Les sections 8 et 12 renvoient à la machine à états |
| Règle de décision et motifs | Section 9 | Les sections 4, 7 et 8 y renvoient |
| Timeouts, circuit breaker, bulkhead | Section 12 (budget de temps) | La section 15 ne fait que lister les variables correspondantes |
| Variables d'environnement et secrets | Section 15 | Les autres sections citent le nom de la variable |
| Alertes, tableaux de bord, mesures des expériences | Section 12 et `monitoring/alert-rules.yml` | La section 21 renvoie à la section 12 |
| Livrables, README et démonstration | Section 20 | Les autres sections n'en parlent pas |
| Conformité au sujet | Section 21 | `check_doc.py --conformite` vérifie les mots-clés dans les sections citées |
| Diagrammes UML | Sections 2 à 12 pour les diagrammes d'origine, section 22 pour ceux ajoutés | Le dossier `diagrams/` est généré par `extract_diagrams.py`, jamais modifié à la main |

## 1. Principes de conception et vue d'ensemble

Le backend est une chaîne de décision : une transaction arrive, le modèle ML la note, une règle décide (APPROVE, BLOCK ou REVIEW) et chaque décision est tracée. Il ne gère ni comptes, ni soldes, ni exécution d'argent : il répond à la question « cette opération est-elle risquée ? ».

Sept principes guident toute la conception. Chacun a une raison précise, à citer dans le rapport.

| # | Principe | Pourquoi |
| --- | --- | --- |
| 1 | Le système de paiement est externe : un simulateur joue son rôle (compte technique `SYSTEM`) | Dans la vraie vie, la transaction naît ailleurs. Le client n'appelle jamais l'API : un fraudeur pourrait sinon sonder les seuils |
| 2 | Un seul service décide : `risk-management-service` | Les règles sont à un seul endroit, donc faciles à changer, à tester et à auditer |
| 3 | L'incertitude est testée avant la probabilité | Une prédiction incertaine ne doit jamais déclencher seule une action à haut risque : elle part en revue humaine |
| 4 | Synchrone pour la décision, asynchrone pour l'audit et les notifications | Le paiement attend la décision, mais une panne de notification ne doit pas le bloquer |
| 5 | Une base PostgreSQL par service | Aucun service ne lit la base d'un autre : chacun peut évoluer, être répliqué et tomber en panne seul |
| 6 | Repli sûr (fail-safe) : si le ML est indisponible, la transaction part en `REVIEW` | Le système reste disponible sans approuver ni bloquer à l'aveugle |
| 7 | Chaque décision garde la version du modèle et les seuils utilisés | Sans cela, on ne peut pas expliquer une décision prise il y a trois semaines |

Périmètre : le backend comprend l'API Gateway, six microservices Spring Boot (auth, customer, transaction, risk-management, audit, notification) et le service FastAPI d'inférence. Le dashboard React, MLflow, Prometheus et Grafana sont des consommateurs ou des fournisseurs de ce backend, pas des parties de celui-ci.

## 2. Diagramme global du système

Une transaction suit une chaîne synchrone de quatre composants (Gateway, `transaction-service`, `risk-management-service`, `ml-service`), avec en plus une vérification rapide du client auprès de `customer-service`. L'audit, les notifications et le profil client se mettent à jour par événements.

```mermaid
flowchart LR
    SIM(["Simulateur de paiements<br/>rôle SYSTEM"])
    DASH(["Dashboard React<br/>ANALYST, ADMIN"])
    subgraph BACK["Backend"]
        GW["api-gateway :8080"]
        TX["transaction-service :8081"]
        RISK["risk-management-service :8082"]
        CUS["customer-service :8083"]
        AUTH["auth-service :8084"]
        AUD["audit-service :8085"]
        NOT["notification-service :8086"]
        ML["ml-service :8000<br/>FastAPI"]
        MQ{{"RabbitMQ<br/>exchange fraud.events"}}
    end
    DB[("PostgreSQL<br/>une base par service")]
    MLF["MLflow Registry"]
    PRO["Prometheus"]
    SIM --> GW
    DASH --> GW
    GW --> TX
    GW --> RISK
    GW --> CUS
    GW --> AUTH
    GW --> AUD
    GW --> NOT
    TX -- "HTTP, 300 ms" --> CUS
    TX -- "HTTP" --> RISK
    RISK -- "HTTP, circuit breaker" --> ML
    RISK -- "outbox puis publication" --> MQ
    TX -- "outbox : TransactionFailed" --> MQ
    AUTH -- "outbox" --> MQ
    CUS -- "outbox" --> MQ
    MQ --> AUD
    MQ --> NOT
    MQ --> CUS
    MQ --> TX
    MLF -. "modèle champion" .-> ML
    PRO -. "scrape des métriques" .-> BACK
    BACK --- DB
```

Lecture du schéma :

- **Entrées.** Le simulateur (rôle `SYSTEM`) et le dashboard React (rôles `ANALYST` et `ADMIN`) passent tous deux par la Gateway, seule porte exposée.
- **Chaîne synchrone.** Elle va de `transaction-service` à `ml-service`, et la réponse remonte jusqu'au simulateur.
- **Bus d'événements.** `risk-management-service` publie. L'audit, les notifications, le profil client et la finalisation des transactions consomment.
- **Sources et supervision.** MLflow fournit le modèle à `ml-service`, Prometheus lit les métriques de chaque service, et chaque service possède sa base PostgreSQL.
- **Hors du backend.** Le dashboard React, MLflow, Prometheus et Grafana consomment ou alimentent le backend sans en faire partie.

## 3. Services, technologies et rôles

Huit composants backend, chacun avec une responsabilité unique, un port et sa propre base quand il stocke des données.

| Composant | Responsabilité | Technologie | Port | Base |
| --- | --- | --- | --- | --- |
| `api-gateway` | Point d'entrée unique : JWT, limitation de débit, routage | Spring Cloud Gateway | 8080 | aucune |
| `transaction-service` | Reçoit, valide, enregistre les transactions, garantit l'idempotence | Spring Boot, JPA | 8081 | `transaction_db` |
| `risk-management-service` | Appelle le ML, applique les règles de décision, gère la revue humaine | Spring Boot, Resilience4j | 8082 | `risk_db` |
| `customer-service` | Clients et profils de risque | Spring Boot, JPA | 8083 | `customer_db` |
| `auth-service` | Utilisateurs, rôles, émission des tokens JWT | Spring Boot, Spring Security | 8084 | `auth_db` |
| `audit-service` | Journal immuable de toutes les décisions | Spring Boot, JPA | 8085 | `audit_db` |
| `notification-service` | Alertes sur les cas BLOCK et REVIEW | Spring Boot | 8086 | `notification_db` |
| `ml-service` | Inférence : probabilité, incertitude, version du modèle | FastAPI, scikit-learn / XGBoost | 8000 | aucune (modèle en mémoire) |

Technologies communes :

- **Messagerie asynchrone : RabbitMQ.** Pour une équipe d'étudiants, il est plus simple à installer et à exploiter que Kafka, et suffit pour quelques événements par transaction.
- **Migrations de schéma : Flyway**, pour que chaque base soit recréée à l'identique par le pipeline CI/CD.
- **Résilience : Resilience4j** (circuit breaker, timeout, retry) entre `risk-management-service` et `ml-service`.
- **Métriques : Micrometer** sur `/actuator/prometheus` pour Spring Boot, `/metrics` pour FastAPI.
- **Documentation d'API : springdoc-openapi** (Swagger) pour chaque service.

### Acteurs et rôles

Quatre acteurs interagissent avec le backend. Le client final n'en fait pas partie : il n'existe que comme `customer_id`.

| Acteur | Rôle JWT | Ce qu'il fait |
| --- | --- | --- |
| Système de paiement (simulateur) | `SYSTEM` | Soumet les transactions à évaluer, lui seul |
| Analyste fraude | `ANALYST` | Consulte les cas en revue, valide ou refuse |
| Administrateur | `ADMIN` | Gère utilisateurs, clients et seuils de décision, consulte l'audit |
| Superviseur technique (Prometheus) | aucun (réseau interne) | Lit `/metrics` et `/actuator/prometheus` |

La matrice complète des droits (chaque endpoint, chaque rôle, chaque code de réponse) est en section 18, qui en est la seule source. Elle sert aussi de table de vérité au test automatisé de la section 16.

Le compte `SYSTEM` peut lire le statut de ses propres transactions : c'est ainsi que le système de paiement apprend la décision finale d'un cas passé en revue (section 4).

Seul un analyste clôt un cas de revue : un administrateur configure le système mais ne tranche pas les cas, ce qui sépare la configuration de la décision.

## 4. Cycle de vie d'une transaction

Une transaction traverse quatre composants en appels synchrones, avec une vérification rapide du client, puis des événements asynchrones alimentent l'audit et les notifications. Les diagrammes de ce document sont écrits en Mermaid : GitHub les affiche directement dans un `README.md`.

### Diagramme de séquence

```mermaid
sequenceDiagram
    autonumber
    participant P as Système de paiement (simulateur)
    participant G as API Gateway
    participant T as transaction-service
    participant C as customer-service
    participant R as risk-management-service
    participant M as ml-service (FastAPI)
    participant Q as RabbitMQ
    participant A as audit-service
    participant N as notification-service

    P->>G: POST /transactions/evaluate (JWT rôle SYSTEM)
    G->>G: vérifie le JWT, le rôle et la limite de débit, crée le trace_id
    G->>T: transmet la requête
    T->>T: valide les champs
    T->>T: lit la clé d'idempotence (lecture seule)
    alt clé COMPLETED avec le même contenu
        T-->>G: renvoie la décision stockée
    else clé nouvelle ou FAILED
        T->>C: GET /customers/{id} (timeout 300 ms, cache)
        alt client inconnu ou clôturé
            C-->>T: 404 ou statut CLOSED
            T-->>G: 422, rien n'est écrit
        else client actif, suspendu ou service injoignable
            Note over T: customerVerified=false si le client n'est pas actif
            T->>T: écrit la clé IN_PROGRESS et la transaction RECEIVED (une transaction SQL)
            T->>R: POST /internal/risk/assess (customerVerified)
            R->>M: POST /predict (features)
            M-->>R: probabilité, incertitude, model_version
            R->>R: DecisionEngine applique les règles
            R->>R: une transaction SQL : risk_decision, review_case si REVIEW, outbox_events
            R-->>T: décision
            T->>T: statut EVALUATED ou PENDING_REVIEW, clé COMPLETED, réponse mémorisée
            T-->>G: décision
        end
    end
    G-->>P: 200 decision, fraudProbability, uncertainty, modelVersion, reason
    R-)Q: le relais de l'outbox publie TransactionEvaluated (et Blocked ou Review)
    Q-)A: TransactionEvaluated, écrit dans audit_log
    Q-)N: TransactionBlocked ou Review, crée l'alerte
```

### Lecture étape par étape

1. **Gateway.** Elle rejette tout ce qui n'a pas un JWT valide de rôle `SYSTEM`. Pourquoi ici : les services internes ne reçoivent jamais de requête non authentifiée.
2. **Validation et idempotence en lecture.** Le système de paiement peut renvoyer la même requête après un timeout. Si la clé existe déjà avec le même contenu et une réponse stockée, il reçoit cette réponse sans autre appel : un rejeu ne coûte ni appel à `customer-service`, ni écriture.
3. **Vérification du client.** Appel court (300 ms) précédé d'un cache de 5 minutes, qui ne retient que les clients actifs. Client inconnu ou clôturé : `422` avant toute écriture. Client suspendu, ou service injoignable et client absent du cache : la transaction continue avec `customerVerified=false`.
4. **Enregistrement avant décision.** La clé (`IN_PROGRESS`) et la transaction (`RECEIVED`) sont écrites ensemble, dans une seule transaction SQL : si la suite plante, la trace existe. La contrainte d'unicité départage deux requêtes simultanées.
5. **Inférence.** Seul `risk-management-service` appelle le modèle. `ml-service` ne connaît ni clients ni règles : il note des features.
6. **Décision.** Les règles sont lues dans la table `decision_rules` (cache de 10 s), pas écrites en dur : un administrateur peut les modifier sans redéployer.
7. **Événements.** `risk-management-service` écrit la décision, le cas de revue et les événements dans la même transaction SQL (outbox). Un relais les publie ensuite, sans que la réponse l'attende : un audit ou une notification lent ne ralentit jamais le paiement.
8. **Réponse.** Le système de paiement reçoit sa décision pendant que l'audit et les notifications se terminent en arrière-plan.
9. **Suivi du résultat.** Une décision `REVIEW` n'est pas définitive. Le système de paiement relit `GET /api/v1/transactions/{id}` (rôle `SYSTEM`) pour connaître le statut, puis la décision finale (`APPROVED` ou `REJECTED`) dès qu'un analyste a tranché.

### Cas d'erreur et comportement attendu

| Situation | Détectée par | Résultat |
| --- | --- | --- |
| JWT absent ou invalide | Gateway | `401`, aucun service appelé |
| Rôle autre que `SYSTEM` | Gateway / `transaction-service` | `403` |
| Champ manquant, montant négatif | `transaction-service` | `400` avec le détail des erreurs |
| Trop de requêtes | Gateway | `429` |
| Même `idempotencyKey`, même contenu, évaluation terminée | `transaction-service` | `200`, même décision qu'avant, rien recalculé |
| Même clé avec un contenu différent, ou même `transactionId` sous une autre clé | `transaction-service` | `409` |
| Même clé alors que l'évaluation est encore en cours | `transaction-service` | `409` avec `Retry-After: 1` |
| `customerId` inconnu ou client clôturé | `transaction-service` | `422`, rien n'est écrit |
| Client suspendu | `transaction-service` | `200`, évaluée normalement mais avec `customerVerified=false` : `REVIEW` avec le motif `CUSTOMER_UNVERIFIED` si elle aurait été approuvée |
| `customer-service` lent ou en panne, client absent du cache | `transaction-service` | `200`, évaluée sans profil : `REVIEW` avec le motif `CUSTOMER_UNVERIFIED` si elle aurait été approuvée, `BLOCK` ou `REVIEW` habituels sinon |
| `ml-service` lent, en panne ou réponse invalide | Circuit breaker de `risk-management-service` | `200`, décision `REVIEW`, motif `FALLBACK` |
| `risk-management-service` indisponible | Timeout de `transaction-service` | `503` : la transaction reste `RECEIVED`, la clé passe à `FAILED`, le travail de reprise ou un nouvel essai relance l'évaluation |
| `audit-service` ou `notification-service` en panne | File RabbitMQ | Aucun impact sur la réponse, rattrapage au redémarrage |

### Idempotence : états d'une clé

| État | Signification | Requête rejouée avec la même clé |
| --- | --- | --- |
| `IN_PROGRESS` | L'évaluation est en cours | Même contenu : `409` avec `Retry-After: 1`. Si la clé a plus de 120 s (`RECOVERY_AFTER_SECONDS`), elle est considérée comme abandonnée et l'évaluation est reprise |
| `COMPLETED` | La décision est stockée avec la clé | Même contenu : `200` avec la décision stockée. Contenu différent : `409` |
| `FAILED` | L'appel au risque a échoué | L'évaluation est relancée, avec la même transaction et la même clé |

La reprise remet la clé à `IN_PROGRESS` par un `UPDATE` conditionnel sur l'état attendu, pour qu'une seule des requêtes concurrentes la prenne. Les clés de plus de 48 h sont purgées.

**Reprise des transactions restées en `RECEIVED`.** Une transaction reste en `RECEIVED` si le service s'arrête avant la décision et que le système de paiement ne réessaie pas. Un travail planifié, lancé chaque minute, cherche les transactions en `RECEIVED` depuis plus de 2 minutes (valeur de départ) avec `FOR UPDATE SKIP LOCKED`, pour que deux réplicas ne prennent jamais la même ligne. Il relance l'évaluation avec la même clé d'idempotence et l'indicateur `customerVerified` conservé avec la transaction, donc sans effet en double. La décision obtenue est stockée avec la clé et lisible par `GET /api/v1/transactions/{id}` : c'est ainsi que le système de paiement la retrouve.

Après 5 tentatives, la transaction passe dans l'état terminal `FAILED`. `transaction-service` écrit alors l'événement `TransactionFailed` dans son outbox : l'audit garde la trace, `notification-service` alerte les analystes, la métrique `transactions_failed_total` augmente et P5 configure l'alerte Alertmanager correspondante. Preuve d'acceptation : arrêter le service juste après l'enregistrement, le relancer, vérifier que la transaction atteint un état final une seule fois, et que l'épuisement des tentatives produit exactement un événement `TransactionFailed`.

### Machine à états de la transaction

```mermaid
stateDiagram-v2
    [*] --> RECEIVED : requête valide, clé nouvelle
    RECEIVED --> EVALUATED : décision APPROVE ou BLOCK
    RECEIVED --> PENDING_REVIEW : décision REVIEW (incertitude haute, repli ou client non vérifié)
    PENDING_REVIEW --> FINALIZED : un analyste valide ou refuse
    RECEIVED --> FINALIZED : revue clôturée avant la fin de l'appel
    EVALUATED --> [*]
    RECEIVED --> FAILED : reprise épuisée après 5 tentatives
    FAILED --> [*]
    FINALIZED --> [*]
```

Une transaction en `PENDING_REVIEW` n'est ni validée ni bloquée tant qu'un analyste n'a pas tranché. L'événement `ReviewCompleted` fait passer son statut à `FINALIZED` et enregistre la décision finale. Les transitions sont des `UPDATE` conditionnels sur le statut attendu, ce qui rend les événements hors ordre ou rejoués sans danger.

## 5. API Gateway

La Gateway est la seule porte exposée à l'extérieur : elle authentifie, limite le débit et route, mais ne contient aucune logique métier. Pourquoi : si la sécurité est contrôlée à un seul endroit, aucun service interne ne peut être appelé sans token par erreur.

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    PRO(["Prometheus"])
    subgraph GW["API Gateway"]
        U1(["Valider le JWT et le rôle"])
        U2(["Limiter le débit"])
        U3(["Router vers le bon service"])
        U4(["Ajouter un trace_id"])
        U5(["Exposer les métriques"])
    end
    SYS --- U1
    ANA --- U1
    ADM --- U1
    U1 -. inclut .-> U2
    U1 -. inclut .-> U4
    U3 -. suit .-> U1
    PRO --- U5
```

| Cas d'utilisation | Acteur | Résultat |
| --- | --- | --- |
| Valider le JWT et le rôle | SYSTEM, ANALYST, ADMIN | Requête acceptée, ou `401` / `403` |
| Limiter le débit | tous | `429` au-delà du quota de l'identité (voir plus bas) |
| Router vers le bon service | tous | Requête transmise selon le préfixe d'URL |
| Ajouter un trace\_id | tous | Identifiant de corrélation présent dans tous les logs |
| Exposer les métriques | Prometheus | Débit, latence, erreurs par route |

### Diagramme de classes

```mermaid
classDiagram
    class JwtAuthenticationFilter {
        +filter(exchange, chain) Mono~Void~
        -extractToken(request) String
    }
    class JwtValidator {
        -publicKeysByKid : Map~String,PublicKey~
        +validate(token) Claims
        +hasRole(claims, role) boolean
    }
    class CorrelationIdFilter {
        +filter(exchange, chain) Mono~Void~
    }
    class RateLimiterConfig {
        +keyResolver() KeyResolver
        +limitPerMinute : int
    }
    class RouteConfig {
        +routes(builder) RouteLocator
    }
    class SecurityConfig {
        +publicPaths : List~String~
        +securityWebFilterChain(http) SecurityWebFilterChain
    }
    JwtAuthenticationFilter --> JwtValidator : utilise
    SecurityConfig --> JwtAuthenticationFilter : enregistre
    SecurityConfig --> CorrelationIdFilter : enregistre
    RouteConfig --> RateLimiterConfig : applique par route
```

### Table de routage

| Préfixe d'URL | Service cible | Accès |
| --- | --- | --- |
| `/api/v1/auth/**` | `auth-service` | public pour login et refresh, JWT requis pour le reste |
| `/api/v1/transactions/**` | `transaction-service` | JWT requis |
| `/api/v1/review-cases/**`, `/api/v1/decision-rules/**`, `/api/v1/ml/**` | `risk-management-service` | JWT requis (`ml` : `ANALYST` et `ADMIN`) |
| `/api/v1/customers/**` | `customer-service` | JWT requis |
| `/api/v1/audit/**` | `audit-service` | JWT requis, `ADMIN` |
| `/api/v1/notifications/**` | `notification-service` | JWT requis |

`ml-service` n'apparaît pas : il n'est jamais exposé à l'extérieur, seul `risk-management-service` l'appelle sur le réseau interne, y compris pour relayer les projections de visualisation.

**Quotas de débit.** Le quota dépend de l'identité, pas d'un seuil unique. Le compte `SYSTEM` porte tout le trafic du simulateur : son quota est élevé et réglable (`RATE_LIMIT_SYSTEM_PER_MIN`), sinon les tests de charge recevraient des `429` dès les premières secondes. `ANALYST` et `ADMIN` sont limités par `sub` du JWT (`RATE_LIMIT_USER_PER_MIN`). Les routes publiques sont limitées par adresse IP, avec un quota strict sur `/api/v1/auth/login` (5 par minute et par IP au départ, `RATE_LIMIT_LOGIN_PER_MIN`).

**Routes non exposées.** `/internal/**` et `/actuator/**` n'ont aucune route : la Gateway répond `404`. Le corps d'une requête est limité à 256 Ko, chaque route a un timeout de réponse (`ROUTE_TIMEOUT_MS`, 4 s au départ, voir le budget de temps en section 12) et CORS n'autorise que l'origine du dashboard (`ALLOWED_ORIGINS`).

**Point d'attention.** Avec plusieurs réplicas de Gateway, une limite de débit en mémoire s'applique par réplica. Un quota global exige un compteur partagé (Redis). Pour ce projet, le quota par réplica suffit, à condition de le dire dans le rapport.

## 6. auth-service

`auth-service` est le seul service qui connaît les mots de passe et qui signe les tokens JWT. Les autres services ne font que vérifier la signature, ce qui évite de dupliquer la gestion des utilisateurs.

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    subgraph AUTH["auth-service"]
        U1(["Se connecter"])
        U2(["Rafraîchir le token"])
        U3(["Se déconnecter"])
        U4(["Créer un utilisateur"])
        U5(["Activer ou désactiver un utilisateur"])
        U6(["Lister les utilisateurs"])
    end
    SYS --- U1
    SYS --- U2
    ANA --- U1
    ANA --- U2
    ANA --- U3
    ADM --- U1
    ADM --- U3
    ADM --- U4
    ADM --- U5
    ADM --- U6
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Se connecter | Vérifie l'email et le mot de passe hashé (BCrypt), refuse un compte désactivé, renvoie un access token court et un refresh token. Après 5 échecs consécutifs, le compte est verrouillé 15 minutes (valeurs de départ) ; la réponse est la même pour un email inconnu et pour un mauvais mot de passe, et la comparaison se fait à temps constant |
| Rafraîchir le token | Accepte un refresh token non expiré et non révoqué, en émet un nouveau |
| Se déconnecter | Révoque le refresh token |
| Créer un utilisateur | `ADMIN` uniquement : email unique, rôle parmi `SYSTEM`, `ANALYST`, `ADMIN` |
| Activer ou désactiver | `ADMIN` uniquement : un compte désactivé ne peut plus se connecter et ses refresh tokens sont révoqués |

Le compte `SYSTEM` est un compte technique. Les comptes de départ (`SYSTEM`, deux `ANALYST`, un `ADMIN`) sont créés au démarrage par un initialiseur qui lit leurs mots de passe dans des variables secrètes (`BOOTSTRAP_*_PASSWORD`) : aucun mot de passe n'apparaît dans une migration Flyway ni dans le dépôt. Le simulateur se connecte avec ce compte, comme n'importe quel utilisateur, et se réauthentifie dès qu'il reçoit un `401`.

### Diagramme de classes

```mermaid
classDiagram
    class User {
        -Long id
        -String email
        -String passwordHash
        -Role role
        -boolean active
        -int failedLoginCount
        -Instant lockedUntil
        -Instant createdAt
    }
    class Role {
        <<enumeration>>
        SYSTEM
        ANALYST
        ADMIN
    }
    class RefreshToken {
        -Long id
        -String tokenHash
        -String familyId
        -Instant expiresAt
        -boolean revoked
    }
    class AuthController {
        +login(LoginRequest) TokenResponse
        +refresh(RefreshRequest) TokenResponse
        +logout(RefreshRequest) void
    }
    class UserController {
        +create(CreateUserRequest) UserDto
        +list() List~UserDto~
        +setActive(id, boolean) UserDto
    }
    class AuthService {
        +login(email, password) TokenResponse
        +refresh(token) TokenResponse
        +logout(token) void
    }
    class UserService {
        +create(request) User
        +setActive(id, active) User
    }
    class JwtService {
        +generateAccessToken(User) String
        +parse(token) Claims
    }
    class UserRepository {
        <<interface>>
        +findByEmail(email) Optional~User~
    }
    class RefreshTokenRepository {
        <<interface>>
        +findByTokenHash(hash) Optional~RefreshToken~
    }
    User --> Role
    RefreshToken --> User : appartient à
    AuthController --> AuthService
    UserController --> UserService
    AuthService --> JwtService
    AuthService --> UserRepository
    AuthService --> RefreshTokenRepository
    UserService --> UserRepository
```

### Endpoints

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `POST /api/v1/auth/login` | public | Connexion, renvoie access et refresh tokens |
| `POST /api/v1/auth/refresh` | public | Nouveau token à partir d'un refresh token |
| `POST /api/v1/auth/logout` | JWT valide | Révoque le refresh token |
| `POST /api/v1/auth/users` | `ADMIN` | Crée un utilisateur |
| `GET /api/v1/auth/users` | `ADMIN` | Liste les utilisateurs |
| `PATCH /api/v1/auth/users/{id}/status` | `ADMIN` | Active ou désactive |

Le JWT contient l'identifiant de l'utilisateur, son rôle et sa date d'expiration. Décision retenue : signature asymétrique RS256, avec l'identifiant de clé (kid) dans l'en-tête du jeton, pour que seule `auth-service` détienne la clé privée et que la Gateway n'ait besoin que de la clé publique. Les claims obligatoires sont iss, aud, sub, role, iat et exp. Chaque service reçoit les clés publiques montées en fichiers, une par kid : pour une rotation, on ajoute la nouvelle clé partout, auth-service signe ensuite avec elle, puis l'ancienne est retirée quand les jetons qu'elle a signés ont expiré. Le mot de passe n'est jamais stocké en clair ni renvoyé dans une réponse. Durées de départ : access token de 15 minutes (`ACCESS_TOKEN_TTL_MINUTES`), refresh token de 8 heures (`REFRESH_TOKEN_TTL_HOURS`). Chaque service n'accepte que l'algorithme RS256 (liste blanche : `none` et HS256 sont refusés), exige un `kid` connu et vérifie `iss`, `aud` et `exp` à chaque requête.

## 7. customer-service

`customer-service` connaît les clients et tient leur profil de risque à jour à partir des événements du backend. Le client n'y a pas de compte : il est une donnée gérée par un administrateur, jamais un utilisateur de l'API.

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM (interne)"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    EVT(["Événement TransactionEvaluated"])
    subgraph CUS["customer-service"]
        U1(["Créer un client"])
        U2(["Modifier un client"])
        U3(["Consulter un client"])
        U4(["Lister les clients"])
        U5(["Consulter le profil de risque"])
        U6(["Mettre à jour le profil de risque"])
    end
    ADM --- U1
    ADM --- U2
    ADM --- U3
    ADM --- U4
    ANA --- U3
    ANA --- U4
    ANA --- U5
    SYS --- U3
    SYS --- U5
    EVT --- U6
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Créer / modifier un client | `ADMIN` uniquement, `customer_id` unique (ex. `C-4521`). Le statut (`ACTIVE`, `SUSPENDED`, `CLOSED`) se modifie par la même opération et produit un événement `CustomerUpdated` |
| Consulter un client | Lecture seule pour `ANALYST` et pour `transaction-service` (compte `SYSTEM`). La réponse contient le statut, que `transaction-service` interprète (section 8) |
| Mettre à jour le profil de risque | Déclenché par l'événement `TransactionEvaluated` : incrémente le nombre de transactions, et le nombre d'alertes si la décision est `BLOCK` ou `REVIEW`, puis recalcule le niveau de risque. La mise à jour est une seule requête SQL atomique (`UPDATE ... SET transaction_count = transaction_count + 1`), jamais un cycle lire-modifier-écrire en Java, pour ne perdre aucune mise à jour entre réplicas. Un `event_id` déjà présent dans `processed_events` est ignoré, car un compteur n'est pas idempotent par nature |

Le niveau de risque suit une règle documentée dans le rapport. Valeurs de départ, à valider : `HIGH` si le client a au moins 5 alertes et un ratio alertes / transactions d'au moins 20 % ; `MEDIUM` s'il a au moins 2 alertes ou un ratio d'au moins 10 % ; sinon `LOW`. Il sert à l'analyste pour juger un dossier : ni le modèle ML ni `DecisionEngine` ne le lisent.

### Diagramme de classes

```mermaid
classDiagram
    class Customer {
        -Long id
        -String customerId
        -String fullName
        -String country
        -Segment segment
        -CustomerStatus status
        -Instant createdAt
    }
    class CustomerRiskProfile {
        -Long id
        -RiskLevel riskLevel
        -int transactionCount
        -int alertCount
        -Instant updatedAt
        +levelFor(transactionCount, alertCount) RiskLevel
    }
    class Segment {
        <<enumeration>>
        RETAIL
        PREMIUM
        BUSINESS
    }
    class CustomerStatus {
        <<enumeration>>
        ACTIVE
        SUSPENDED
        CLOSED
    }
    class RiskLevel {
        <<enumeration>>
        LOW
        MEDIUM
        HIGH
    }
    class CustomerController {
        +create(CreateCustomerRequest) CustomerDto
        +get(customerId) CustomerDto
        +list(page) Page~CustomerDto~
        +getRiskProfile(customerId) RiskProfileDto
    }
    class CustomerService {
        +create(request) Customer
        +findByCustomerId(customerId) Customer
    }
    class RiskProfileUpdater {
        +onTransactionEvaluated(event) void
    }
    class CustomerRepository {
        <<interface>>
        +findByCustomerId(customerId) Optional~Customer~
    }
    class RiskProfileRepository {
        <<interface>>
        +registerDecision(customerRef, isAlert) int
    }
    class ProcessedEventRepository {
        <<interface>>
        +markProcessed(eventId) boolean
    }
    Customer "1" --> "1" CustomerRiskProfile
    Customer --> Segment
    CustomerRiskProfile --> RiskLevel
    CustomerController --> CustomerService
    CustomerService --> CustomerRepository
    RiskProfileUpdater --> CustomerRepository
    RiskProfileUpdater --> RiskProfileRepository
    RiskProfileUpdater --> ProcessedEventRepository
```

### Endpoints

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `POST /api/v1/customers` | `ADMIN` | Crée un client |
| `PUT /api/v1/customers/{customerId}` | `ADMIN` | Modifie un client |
| `GET /api/v1/customers/{customerId}` | `SYSTEM`, `ANALYST`, `ADMIN` | Détail d'un client |
| `GET /api/v1/customers` | `ANALYST`, `ADMIN` | Liste paginée |
| `GET /api/v1/customers/{customerId}/risk-profile` | `SYSTEM`, `ANALYST`, `ADMIN` | Profil de risque |

**Deux choix de conception à retenir.**

- Un `customer_id` inconnu ou clôturé (`CLOSED`) fait répondre `422` par `transaction-service`, avant toute écriture : on n'évalue pas une transaction pour un client qui n'existe pas ou n'existe plus. Un client suspendu (`SUSPENDED`) est évalué normalement, mais traité comme non vérifié : il part en revue plutôt qu'en approbation. Le simulateur n'utilise que des clients actifs présents dans le seed (section 17).
- Le profil est facultatif, l'existence du client ne l'est pas. Si `customer-service` est indisponible, `transaction-service` s'appuie d'abord sur son cache d'existence de 5 minutes : un client déjà vérifié reste vérifié. Sans cache, la transaction est évaluée sans profil avec `customerVerified=false`, et `risk-management-service` applique la règle `CUSTOMER_UNVERIFIED` (section 9) : une transaction qui aurait été approuvée part en `REVIEW`, une transaction à risque élevé reste bloquée. Le modèle ne dépend pas de `customer-service`, donc sa panne ne bloque pas le paiement : elle le fait relire.

Comme `customer-service` est appelé à chaque évaluation, il a au moins 2 réplicas et un HPA (section 13). Une panne longue enverrait beaucoup de transactions en revue : le compteur `fraud_customer_check_total{outcome="unavailable"}` et la jauge des cas ouverts (section 12) servent à la détecter.

## 8. transaction-service

`transaction-service` est l'entrée métier du système : il valide chaque transaction, l'enregistre avant toute décision et garantit qu'une requête rejouée ne crée jamais de doublon. Il ne décide rien lui-même, il délègue à `risk-management-service`.

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    EVT(["Événement ReviewCompleted"])
    TMR(["Travail planifié"])
    subgraph TX["transaction-service"]
        U1(["Soumettre une transaction à évaluer"])
        U2(["Rejouer une requête sans doublon"])
        U3(["Consulter une transaction"])
        U4(["Lister les transactions"])
        U5(["Finaliser après revue humaine"])
        U6(["Reprendre les transactions bloquées"])
    end
    SYS --- U1
    SYS --- U3
    U1 -. étend .-> U2
    ANA --- U3
    ANA --- U4
    ADM --- U3
    ADM --- U4
    EVT --- U5
    TMR --- U6
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Soumettre une transaction | `SYSTEM` uniquement. Valide les champs, consulte l'idempotence, vérifie le client, enregistre en `RECEIVED`, appelle le risque, met à jour le statut |
| Rejouer une requête | Même `idempotencyKey` et même contenu : renvoie la décision d'origine. Même clé avec un contenu différent, ou même `transactionId` sous une autre clé : `409`. Évaluation encore en cours : `409` avec `Retry-After` |
| Consulter / lister | Détail : `SYSTEM`, `ANALYST` et `ADMIN` (statut, décision, décision finale). Liste avec filtres par statut et par client : `ANALYST` et `ADMIN` |
| Finaliser après revue | Sur `ReviewCompleted`, passe le statut à `FINALIZED` et enregistre la décision finale. Mise à jour conditionnelle, donc sans danger si l'événement arrive deux fois ou avant la fin de l'évaluation |
| Reprendre les transactions bloquées | Travail planifié : relance les transactions `RECEIVED` depuis plus de 2 minutes, puis `FAILED` et événement `TransactionFailed` après 5 tentatives (section 4) |

### Diagramme de classes

```mermaid
classDiagram
    class Transaction {
        -Long id
        -String transactionId
        -String customerId
        -BigDecimal amount
        -String currency
        -Instant occurredAt
        -String merchantCategory
        -Map features
        -boolean customerVerified
        -String decision
        -String finalDecision
        -int attempts
        -TransactionStatus status
        -Instant receivedAt
        +markEvaluated() void
        +markPendingReview() void
        +finalizeReview() void
    }
    class TransactionStatus {
        <<enumeration>>
        RECEIVED
        EVALUATED
        PENDING_REVIEW
        FINALIZED
        FAILED
    }
    class IdempotencyRecord {
        -String idempotencyKey
        -String requestHash
        -IdempotencyState state
        -String responseJson
        -Instant createdAt
        -Instant updatedAt
    }
    class IdempotencyState {
        <<enumeration>>
        IN_PROGRESS
        COMPLETED
        FAILED
    }
    class TransactionRequest {
        <<record>>
        +String transactionId
        +String idempotencyKey
        +String customerId
        +BigDecimal amount
        +String currency
        +Instant timestamp
        +Map features
        +String merchantCategory
    }
    class DecisionResponse {
        <<record>>
        +String transactionId
        +Decision decision
        +double fraudProbability
        +double uncertainty
        +String modelVersion
        +String reason
    }
    class TransactionDto {
        <<record>>
        +String transactionId
        +String customerId
        +BigDecimal amount
        +String currency
        +String status
        +String decision
        +String finalDecision
        +Instant receivedAt
    }
    class TransactionController {
        +evaluate(TransactionRequest) DecisionResponse
        +get(transactionId) TransactionDto
        +list(status, customerId, page) Page~TransactionDto~
    }
    class TransactionService {
        +evaluate(request) DecisionResponse
        +finalizeReview(transactionId) void
    }
    class RiskClient {
        <<interface>>
        +assess(transaction) DecisionResponse
    }
    class CustomerClient {
        <<interface>>
        +check(customerId) CustomerCheck
    }
    class CustomerCheck {
        <<enumeration>>
        VERIFIED
        SUSPENDED
        CLOSED
        UNKNOWN
        UNAVAILABLE
    }
    class ReviewCompletedListener {
        +onReviewCompleted(event) void
    }
    class RecoveryJob {
        +retryStuckTransactions() void
    }
    class TransactionRepository {
        <<interface>>
    }
    class IdempotencyRepository {
        <<interface>>
    }
    Transaction --> TransactionStatus
    TransactionController --> TransactionService
    TransactionService --> TransactionRepository
    TransactionService --> IdempotencyRepository
    TransactionService --> RiskClient
    TransactionService --> CustomerClient
    TransactionService ..> TransactionRequest : reçoit
    TransactionService ..> DecisionResponse : renvoie
    ReviewCompletedListener --> TransactionService
    RecoveryJob --> TransactionService
    CustomerClient ..> CustomerCheck : renvoie
    IdempotencyRepository ..> IdempotencyRecord
```

### Ordre des opérations dans `evaluate`

1. **Valider** les champs (montant positif, devise sur trois lettres, date présente, features présentes avec des nombres finis, 64 clés au plus). Sinon `400`.
2. **Lire la clé d'idempotence** (lecture seule). `COMPLETED` avec le même hash : renvoyer la réponse stockée. Hash différent, ou même `transactionId` sous une autre clé : `409`. `IN_PROGRESS` depuis moins de 120 s : `409` avec `Retry-After: 1`. `IN_PROGRESS` depuis plus de 120 s, ou `FAILED` : on poursuit, c'est une reprise.
3. **Vérifier le client** : cache (clients actifs seulement), puis `customer-service` avec un timeout de 300 ms. `UNKNOWN` ou `CLOSED` : `422`, rien n'est écrit. `SUSPENDED`, ou `UNAVAILABLE` et client absent du cache : `customerVerified=false`. Le motif `CUSTOMER_UNVERIFIED` signifie donc que le client n'est pas en situation normale : suspendu, ou impossible à vérifier.
4. **Écrire** la clé (`IN_PROGRESS`) et la transaction (`RECEIVED`) dans une même transaction SQL. La contrainte d'unicité sur `idempotency_key` départage deux requêtes simultanées : la perdante relit la clé et reprend à l'étape 2. Une reprise remet la clé à `IN_PROGRESS` par un `UPDATE` conditionnel sur son ancien état.
5. **Appeler** `risk-management-service` (timeout `RISK_TIMEOUT_MS`), en dehors de toute transaction SQL, pour ne pas garder une connexion du pool pendant un appel réseau.
6. **Mettre à jour** avec `UPDATE transactions SET status=... WHERE id=? AND status='RECEIVED'`, puis passer la clé à `COMPLETED` avec la réponse. La condition sur `RECEIVED` protège un `ReviewCompleted` arrivé avant la fin de l'appel : l'écouteur accepte `RECEIVED` ou `PENDING_REVIEW` comme point de départ vers `FINALIZED`, et cette mise à jour ne l'écrase pas.

Si l'appel au risque échoue (`503`), la clé passe à `FAILED` et la transaction reste `RECEIVED` : un nouvel essai avec la même clé, ou le travail de reprise, relance l'évaluation. `risk-management-service` est lui aussi idempotent, via l'unicité de `transaction_id` dans `risk_decisions`. Une tâche planifiée purge les clés de plus de 48 h (`IDEMPOTENCY_TTL_HOURS`).

### Endpoints

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `POST /api/v1/transactions/evaluate` | `SYSTEM` | Évalue une transaction, renvoie la décision |
| `GET /api/v1/transactions/{transactionId}` | `SYSTEM`, `ANALYST`, `ADMIN` | Détail, statut, décision et, après revue, décision finale. La réponse (`TransactionDto`) n'expose jamais les `features` |
| `GET /api/v1/transactions` | `ANALYST`, `ADMIN` | Liste paginée, filtres `status` et `customerId` |

Les codes de réponse de `evaluate` sont ceux du tableau de la section 18 ; leur cause est détaillée dans le tableau des cas d'erreur de la section 4.

## 9. risk-management-service

`risk-management-service` est le seul service qui prend des décisions : il appelle le modèle, applique les règles, ouvre les dossiers de revue humaine et publie les événements. Concentrer la décision ici rend les règles faciles à tester, à modifier et à expliquer à l'audit.

### Cas d'utilisation

```mermaid
flowchart LR
    TXS(["transaction-service"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    subgraph RISK["risk-management-service"]
        U1(["Évaluer le risque d'une transaction"])
        U2(["Appliquer les règles de décision"])
        U3(["Basculer en repli si le ML est indisponible"])
        U4(["Publier les événements"])
        U5(["Lister les cas de revue"])
        U6(["Prendre en charge un cas"])
        U7(["Clore un cas : valider ou refuser"])
        U8(["Consulter les règles actives"])
        U9(["Modifier les seuils de décision"])
    end
    TXS --- U1
    U1 -. inclut .-> U2
    U1 -. inclut .-> U4
    U3 -. étend .-> U1
    ANA --- U5
    ADM --- U5
    ANA --- U6
    ANA --- U7
    ANA --- U8
    ADM --- U8
    ADM --- U9
    U7 -. inclut .-> U4
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Évaluer le risque | Appelle `ml-service`, applique les règles (en tenant compte de `customerVerified`), enregistre `risk_decisions`, ouvre un `review_case` si la décision est `REVIEW`, et écrit les événements dans l'outbox dans la même transaction SQL |
| Basculer en repli | Timeout ou circuit breaker ouvert : décision `REVIEW` avec le motif `FALLBACK`, sans probabilité ni incertitude |
| Lister les cas de revue | `ANALYST` et `ADMIN`, avec un filtre sur le statut |
| Prendre en charge un cas | Un analyste s'assigne un cas `OPEN` ; un cas déjà assigné à un autre analyste est refusé |
| Clore un cas | Seul l'analyste assigné clôt, avec une décision finale (`APPROVED` ou `REJECTED`) et un commentaire obligatoire |
| Modifier les seuils | `ADMIN` uniquement. Crée une nouvelle version des règles, l'ancienne est conservée |

### Règle de décision

```mermaid
flowchart TD
    A(["Transaction à décider"]) --> B{"Prédiction valide disponible ?"}
    B -- non --> R1["REVIEW, motif FALLBACK"]
    B -- oui --> C{"incertitude strictement supérieure au seuil d'incertitude ?"}
    C -- oui --> R2["REVIEW, motif HIGH_UNCERTAINTY"]
    C -- non --> D{"probabilité de fraude supérieure ou égale au seuil de blocage ?"}
    D -- oui --> R3["BLOCK, motif HIGH_PROBABILITY"]
    D -- non --> E{"client vérifié ?"}
    E -- non --> R5["REVIEW, motif CUSTOMER_UNVERIFIED"]
    E -- oui --> R4["APPROVE, motif LOW_RISK"]
```

L'incertitude est testée avant la probabilité : c'est le principe central du projet. Une prédiction incertaine, même avec une probabilité élevée, ne bloque jamais seule un paiement. Le contrôle du client vient en dernier : il ne change que les approbations. Une transaction à risque élevé reste bloquée même si le client n'a pas pu être vérifié, et une transaction déjà envoyée en revue garde son motif d'origine.

Exemple : probabilité 0,47 et incertitude 0,31 avec un seuil d'incertitude de 0,25 donnent `REVIEW`, motif `HIGH_UNCERTAINTY`. Avec une incertitude de 0,10 et un seuil de blocage de 0,80, la même transaction est `APPROVE`, ou `REVIEW` avec le motif `CUSTOMER_UNVERIFIED` si le client n'a pas pu être vérifié. Les valeurs de seuil réelles se fixent à partir des courbes de calibration et de la couverture conforme obtenues dans la partie ML. En attendant, le seed contient des valeurs provisoires (0,80 pour le blocage, 0,25 pour l'incertitude), marquées comme telles.

**Précisions de conception.**

- **Comparaisons.** L'incertitude est comparée avec « strictement supérieur », la probabilité avec « supérieur ou égal ». Chaque égalité aux seuils est un cas de test explicite.
- **Prédiction valide.** Probabilité et incertitude sont des nombres finis dans [0, 1] et `model_version` n'est pas vide. Sinon la prédiction est traitée comme absente. Le champ `prediction` (0 ou 1) renvoyé par `ml-service` n'est jamais utilisé : seuls les seuils de `decision_rules` décident.
- **Versions des règles.** Une nouvelle version est une nouvelle ligne immuable. L'activation se fait en une transaction SQL, et un index unique partiel (`CREATE UNIQUE INDEX ... ON decision_rules (active) WHERE active`) garantit qu'une seule version est active. Chaque seuil doit être strictement entre 0 et 1, sinon `400`.
- **Propagation d'un changement.** La version active est mise en cache au plus `RULES_CACHE_TTL_SECONDS` (10 s au départ) : un nouveau seuil s'applique sur tous les réplicas en 10 secondes au plus. Chaque décision enregistre la version réellement appliquée.

### Diagramme de classes

```mermaid
classDiagram
    class RiskDecision {
        -Long id
        -String transactionId
        -String customerId
        -Decision decision
        -Double fraudProbability
        -Double uncertainty
        -String modelVersion
        -DecisionReason reason
        -int rulesVersion
        -Long inferenceMs
        -Instant decidedAt
    }
    class Decision {
        <<enumeration>>
        APPROVE
        BLOCK
        REVIEW
    }
    class DecisionReason {
        <<enumeration>>
        LOW_RISK
        HIGH_PROBABILITY
        HIGH_UNCERTAINTY
        CUSTOMER_UNVERIFIED
        FALLBACK
    }
    class ReviewCase {
        -Long id
        -String transactionId
        -CaseStatus status
        -String assignedAnalyst
        -FinalDecision finalDecision
        -String comment
        -Instant openedAt
        -Instant closedAt
        +claim(analyst) void
        +close(finalDecision, comment) void
    }
    class CaseStatus {
        <<enumeration>>
        OPEN
        CLOSED
    }
    class FinalDecision {
        <<enumeration>>
        APPROVED
        REJECTED
    }
    class DecisionRules {
        -Long id
        -int version
        -double probabilityThreshold
        -double uncertaintyThreshold
        -boolean active
        -String createdBy
        -Instant createdAt
    }
    class Prediction {
        <<record>>
        +double probability
        +double uncertainty
        +String modelVersion
        +long inferenceMs
    }
    class DecisionOutcome {
        <<record>>
        +Decision decision
        +DecisionReason reason
    }
    class RiskController {
        +assess(AssessRequest) DecisionResponse
    }
    class ReviewCaseController {
        +list(status, page) Page~ReviewCaseDto~
        +get(id) ReviewCaseDto
        +claim(id) ReviewCaseDto
        +close(id, CloseCaseRequest) ReviewCaseDto
    }
    class RulesController {
        +current() RulesDto
        +history() List~RulesDto~
        +update(UpdateRulesRequest) RulesDto
    }
    class RiskService {
        +assess(request) DecisionResponse
    }
    class DecisionEngine {
        +decide(prediction, customerVerified, rules) DecisionOutcome
    }
    class MlClient {
        <<interface>>
        +predict(features) Prediction
    }
    class ReviewCaseService {
        +open(decision) ReviewCase
        +claim(id, analyst) ReviewCase
        +close(id, finalDecision, comment) ReviewCase
    }
    class RulesService {
        +active() DecisionRules
        +publishNewVersion(request) DecisionRules
    }
    class EventPublisher {
        <<interface>>
        +publish(event) void
    }
    RiskDecision --> Decision
    RiskDecision --> DecisionReason
    ReviewCase --> CaseStatus
    ReviewCase --> FinalDecision
    RiskController --> RiskService
    ReviewCaseController --> ReviewCaseService
    RulesController --> RulesService
    RiskService --> MlClient
    RiskService --> DecisionEngine
    RiskService --> RulesService
    RiskService --> ReviewCaseService
    RiskService --> EventPublisher
    ReviewCaseService --> EventPublisher
    DecisionEngine ..> DecisionRules : lit
    DecisionEngine ..> DecisionOutcome : renvoie
    MlClient ..> Prediction : renvoie
```

### Appel au modèle et repli

`MlClient` appelle `POST /predict` derrière un circuit breaker Resilience4j avec un timeout court (`ML_TIMEOUT_MS`, 500 ms au départ). Chaque cas d'échec a un traitement précis :

- **Timeout, erreur de connexion, 5xx, appel trop lent.** Ils comptent pour le circuit breaker. La méthode de repli renvoie une prédiction vide, et `DecisionEngine` produit `REVIEW` avec le motif `FALLBACK`.
- **Réponse invalide** (probabilité ou incertitude hors de [0, 1], valeur non numérique, `model_version` vide). Elle est traitée comme un échec : repli, et une ligne de log en niveau ERROR.
- **Erreur 4xx**, par exemple un `422` sur le schéma de features. Repli aussi, mais l'erreur ne compte pas pour le circuit breaker : c'est un bug de contrat à corriger, pas une panne. Elle est comptée dans `fraud_ml_calls_total{outcome="client_error"}`.
- **Nouvelle tentative.** Au plus une, seulement sur une erreur de connexion immédiate, jamais après un timeout : le budget de temps est déjà consommé.
- **Limite de concurrence (bulkhead).** Au plus 50 appels simultanés vers le ML (`ML_MAX_CONCURRENT`). Au-delà, repli immédiat plutôt qu'une file d'attente qui ferait exploser la latence : on délaisse du trafic au lieu de tout ralentir.

Les valeurs de départ du circuit breaker sont en section 12. Elles se règlent pendant les tests de charge et de pannes, puis se notent dans le rapport.

Pourquoi `REVIEW` plutôt que `APPROVE` ou `BLOCK` : approuver à l'aveugle laisse passer la fraude, bloquer à l'aveugle refuse des paiements légitimes. Le repli met la décision entre les mains d'un humain et garde le service disponible.

### Revue humaine et concurrence

- **Prise en charge.** `UPDATE review_cases SET assigned_analyst=? WHERE id=? AND assigned_analyst IS NULL`. Une ligne modifiée : succès. Zéro ligne : `409`, car un autre analyste a pris le cas.
- **Clôture.** Seul l'analyste assigné peut clore. Le commentaire est obligatoire, de 10 à 1 000 caractères (`COMMENT_MAX_LENGTH`). La colonne `version` (verrou optimiste) empêche une double clôture : le second reçoit `409` et recharge le cas.
- **Événement.** La clôture et l'écriture de `ReviewCompleted` dans l'outbox se font dans la même transaction SQL.
- **Suivi.** La jauge `fraud_review_case_oldest_age_seconds` donne l'âge du plus ancien cas ouvert, pour détecter une revue qui prend du retard.

### Relais de l'outbox

Un travail planifié (`OUTBOX_POLL_MS`, 500 ms au départ) lit les lignes non publiées avec `SELECT ... WHERE published_at IS NULL ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED`, publie avec confirmation du broker, puis marque les lignes. Plusieurs réplicas peuvent le lancer sans conflit. La livraison est au moins une fois ; l'ordre global n'est pas garanti et aucun consommateur n'en dépend.

### Événements publiés

`risk-management-service` publie `TransactionEvaluated`, `TransactionBlocked`, `TransactionReview`, `ReviewCompleted` et `RulesChanged`, tous écrits dans l'outbox. Les clés de routage, les consommateurs et les charges utiles sont définis une seule fois, dans le catalogue de la section 12.

### Endpoints

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `POST /internal/risk/assess` | interne (`SYSTEM`) | Appelé par `transaction-service` uniquement, non routé par la Gateway. Le JWT `SYSTEM` reçu est propagé et revérifié. Corps : `transactionId`, `customerId`, `features`, `customerVerified` |
| `GET /api/v1/review-cases` | `ANALYST`, `ADMIN` | Liste paginée, filtre `status` |
| `GET /api/v1/review-cases/{id}` | `ANALYST`, `ADMIN` | Détail d'un cas |
| `POST /api/v1/review-cases/{id}/claim` | `ANALYST` | Prend le cas en charge |
| `PUT /api/v1/review-cases/{id}` | `ANALYST` | Clôt avec décision finale et commentaire |
| `GET /api/v1/decision-rules` | `ANALYST`, `ADMIN` | Règles actives et historique |
| `PUT /api/v1/decision-rules` | `ADMIN` | Publie une nouvelle version des seuils |
| `GET /api/v1/ml/visualizations` | `ANALYST`, `ADMIN` | Liste des projections disponibles, relayée depuis `ml-service` |
| `GET /api/v1/ml/visualizations/{method}` | `ANALYST`, `ADMIN` | Projection `pca`, `tsne` ou `umap`, relayée depuis `ml-service` (`503` si le service est arrêté) |

## 10. ml-service (FastAPI)

`ml-service` fait une seule chose : transformer des features en probabilité de fraude, incertitude et version du modèle. Il ne connaît ni les clients, ni les seuils, ni la base de données, ce qui le rend simple à répliquer et à mettre à jour.

### Cas d'utilisation

```mermaid
flowchart LR
    RSK(["risk-management-service"])
    K8S(["Kubernetes (probes)"])
    PRO(["Prometheus"])
    MLF(["MLflow Model Registry"])
    subgraph ML["ml-service"]
        U1(["Prédire fraude et incertitude"])
        U2(["Valider le schéma des features"])
        U3(["Charger le modèle au démarrage"])
        U4(["Indiquer la version du modèle"])
        U5(["Signaler vivant et prêt"])
        U6(["Exposer les métriques"])
    end
    RSK --- U1
    U1 -. inclut .-> U2
    U1 -. inclut .-> U4
    MLF --- U3
    K8S --- U5
    PRO --- U6
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Prédire | Reçoit les features, renvoie probabilité, incertitude, `model_version` et temps d'inférence |
| Valider le schéma | Refuse (`422`) toute requête dont les features ne correspondent pas aux colonnes de l'entraînement |
| Charger le modèle | Au démarrage, charge en mémoire le modèle de l'alias `champion` du Registry MLflow, avec son scaler et son estimateur d'incertitude |
| Signaler vivant et prêt | `/health` répond tant que le processus tourne ; `/ready` ne répond qu'une fois le modèle chargé |
| Exposer les métriques | Nombre de requêtes, durée d'inférence, erreurs, distribution des incertitudes |

### Contrat de l'endpoint `/predict`

Requête :

```json
{
  "transaction_id": "tx-2026-000123",
  "features": { "V1": -1.35, "V2": 0.07, "Amount": 1250.0 }
}
```

Réponse :

```json
{
  "transaction_id": "tx-2026-000123",
  "prediction": 1,
  "probability": 0.47,
  "uncertainty": 0.31,
  "model_version": "fraud-clf-v3",
  "inference_ms": 12
}
```

La probabilité est celle de la classe fraude, calibrée. Le champ `prediction` (0 ou 1) est purement informatif : `risk-management-service` ne s'en sert jamais. L'incertitude est un nombre entre 0 et 1, plus il est haut, moins le modèle est sûr. La méthode (ensemble, bootstrap ou prédiction conforme) est choisie et validée dans la partie ML ; le service l'applique sans la réinventer, et sa définition exacte est à écrire dans le rapport.

### Diagramme de classes

```mermaid
classDiagram
    class PredictRequest {
        <<pydantic>>
        +str transaction_id
        +dict features
    }
    class PredictResponse {
        <<pydantic>>
        +str transaction_id
        +int prediction
        +float probability
        +float uncertainty
        +str model_version
        +int inference_ms
    }
    class FeatureSchema {
        +list expected_columns
        +validate(features) void
        +to_vector(features) ndarray
    }
    class ModelLoader {
        +load(alias) LoadedModel
    }
    class LoadedModel {
        +model
        +scaler
        +uncertainty_estimator
        +version : str
    }
    class Predictor {
        +predict(request) PredictResponse
    }
    class UncertaintyEstimator {
        <<interface>>
        +estimate(vector) float
    }
    class Metrics {
        +requests_total
        +inference_seconds
        +errors_total
        +uncertainty_histogram
    }
    class PredictRouter {
        +post_predict(PredictRequest) PredictResponse
    }
    class HealthRouter {
        +get_health() dict
        +get_ready() dict
    }
    PredictRouter --> Predictor
    Predictor --> FeatureSchema
    Predictor --> LoadedModel
    Predictor --> Metrics
    ModelLoader --> LoadedModel
    LoadedModel --> UncertaintyEstimator
    HealthRouter --> LoadedModel
    Predictor ..> PredictRequest
    Predictor ..> PredictResponse
```

### Données de visualisation (PCA, t-SNE, UMAP)

Le sujet demande de visualiser les données, les clusters, les valeurs aberrantes, la séparation des classes, les erreurs et le comportement du modèle, puis d'intégrer le résultat au dashboard React. Le chemin des données est le suivant :

1. **P2 calcule** les projections en deux dimensions (PCA, t-SNE, UMAP) sur un échantillon du jeu de test (5 000 points au plus par méthode, pour un fichier léger) et les enregistre comme artefacts MLflow du run de la version du modèle : `viz/pca.json`, `viz/tsne.json`, `viz/umap.json`.
2. **`ml-service` charge** ces artefacts au démarrage, en même temps que le modèle, et les sert en lecture seule.
3. **`risk-management-service` les relaie** au dashboard : `ml-service` reste interne, avec un seul appelant. La Gateway route `/api/v1/ml/**` vers `risk-management-service`.
4. **P5 les affiche** : nuage de points colorable par classe, par issue (TP, FP, FN, TN) ou par incertitude, avec les valeurs aberrantes marquées.

Format d'un fichier de projection :

```json
{
  "method": "umap",
  "modelVersion": "fraud-clf-v3",
  "datasetVersion": "jeu-de-test-2026-11",
  "parameters": { "n_neighbors": 15, "min_dist": 0.1, "seed": 42 },
  "generatedAt": "2026-11-20T10:00:00Z",
  "points": [
    { "id": 17, "x": 1.23, "y": -0.45, "label": 0, "predicted": 0,
      "probability": 0.03, "uncertainty": 0.05, "outcome": "TN", "outlier": false }
  ]
}
```

Règles : `id` est l'indice de la ligne dans le jeu de test, jamais un identifiant de client ; `outcome` est calculé par P2 avec le seuil de référence ; le fichier pèse moins de 1 Mo et respecte le schéma `contracts/visualization.schema.json`, validé en CI ; la réponse porte `Cache-Control: max-age=300`. Si l'artefact manque, la réponse est `404` ; si `ml-service` est arrêté, `risk-management-service` répond `503` avec un message clair : ce n'est pas un chemin critique et il n'a donc pas de repli. Limite à écrire dans le rapport : les projections sont calculées hors ligne, t-SNE et UMAP ne placent pas bien de nouveaux points, donc elles ne se mettent pas à jour en temps réel.

### Endpoints

| Méthode et chemin | Appelant | Description |
| --- | --- | --- |
| `POST /predict` | `risk-management-service` | Inférence |
| `GET /health` | Kubernetes (liveness) | Le processus est vivant |
| `GET /ready` | Kubernetes (readiness) | Le modèle est chargé, le pod peut recevoir du trafic |
| `GET /metrics` | Prometheus | Métriques au format Prometheus |
| `GET /visualizations` | `risk-management-service` | Méthodes disponibles et version du modèle associée |
| `GET /visualizations/{method}` | `risk-management-service` | Projection précalculée (`pca`, `tsne` ou `umap`) |

**Schéma des features.** P2 et P3 publient dans le dépôt un fichier `feature_schema.json` (noms, ordre et types des colonnes), versionné avec `model_version`. `ml-service` s'en sert pour valider les requêtes (`422` en cas d'écart). Le backend ne valide que la forme (nombres finis, 64 clés au plus) : le sens des features appartient à P2 et P3.

**Mise à jour du modèle.** Pour déployer une nouvelle version, on déplace l'alias `champion` vers la nouvelle version dans MLflow, puis on lance un rolling update des pods. Chaque nouveau pod charge le modèle et n'entre dans le load balancer qu'une fois `/ready` vrai, donc le service ne s'interrompt pas. En cas de problème, `kubectl rollout undo` et le déplacement de l'alias en sens inverse ramènent l'ancienne version.

**Sécurité.** `ml-service` n'est pas exposé à l'extérieur : seul `risk-management-service` l'atteint sur le réseau interne du cluster, et une NetworkPolicy peut le garantir.

## 11. audit-service et notification-service

Ces deux services ne participent pas à la décision : ils réagissent aux événements publiés par `risk-management-service`. Cette séparation garantit qu'une panne de l'un ne ralentit ni ne bloque jamais un paiement.

### audit-service

`audit-service` tient le journal qui permet d'expliquer, des semaines plus tard, pourquoi une transaction a été bloquée ou envoyée en revue. Le journal est en ajout seul : aucune modification ni suppression n'est possible.

#### Cas d'utilisation

```mermaid
flowchart LR
    EVT(["Événements du backend"])
    ADM(["ADMIN"])
    subgraph AUD["audit-service"]
        U1(["Enregistrer un événement d'audit"])
        U2(["Ignorer un événement déjà reçu"])
        U3(["Consulter le journal"])
        U4(["Retracer une transaction"])
    end
    EVT --- U1
    U1 -. inclut .-> U2
    ADM --- U3
    ADM --- U4
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Enregistrer un événement | Écoute tous les événements d'audit du catalogue de la section 12 (`user.#`, `customer.#`, `transaction.evaluated`, `transaction.failed`, `review.completed`, `rules.changed`) et écrit une ligne dans `audit_log` |
| Ignorer un doublon | RabbitMQ peut livrer un message deux fois : la contrainte d'unicité sur `event_id` empêche la double écriture |
| Consulter le journal | `ADMIN` uniquement, filtres par date, action et transaction |
| Retracer une transaction | Renvoie, dans l'ordre, toutes les entrées d'une même `transaction_id` : évaluation, revue, décision humaine |

L'immuabilité se garantit à deux niveaux : aucun endpoint de modification, et un utilisateur de base de données qui n'a que les droits `INSERT` et `SELECT` sur `audit_log`.

#### Diagramme de classes

```mermaid
classDiagram
    class AuditEntry {
        -Long id
        -String eventId
        -Instant occurredAt
        -ActorType actorType
        -String actor
        -AuditAction action
        -String transactionId
        -String detailsJson
    }
    class AuditAction {
        <<enumeration>>
        TRANSACTION_EVALUATED
        TRANSACTION_FAILED
        REVIEW_COMPLETED
        RULES_CHANGED
        USER_CREATED
        USER_STATUS_CHANGED
        CUSTOMER_CREATED
        CUSTOMER_UPDATED
    }
    class ActorType {
        <<enumeration>>
        SERVICE
        USER
    }
    class AuditEventListener {
        +onTransactionEvaluated(event) void
        +onReviewCompleted(event) void
        +onRulesChanged(event) void
        +onTransactionFailed(event) void
        +onUserEvent(event) void
        +onCustomerEvent(event) void
    }
    class AuditService {
        +record(event) void
        +search(filter, page) Page~AuditEntry~
        +trace(transactionId) List~AuditEntry~
    }
    class AuditController {
        +search(filter, page) Page~AuditEntryDto~
        +trace(transactionId) List~AuditEntryDto~
    }
    class AuditRepository {
        <<interface>>
        +existsByEventId(eventId) boolean
    }
    AuditEntry --> AuditAction
    AuditEntry --> ActorType
    AuditEventListener --> AuditService
    AuditController --> AuditService
    AuditService --> AuditRepository
```

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `GET /api/v1/audit` | `ADMIN` | Journal paginé, filtres `action`, `transactionId`, `from`, `to` |
| `GET /api/v1/audit/transactions/{transactionId}` | `ADMIN` | Historique complet d'une transaction |

### notification-service

`notification-service` alerte l'équipe d'analystes quand une transaction est bloquée, doit être revue ou a échoué définitivement (`FAILED`). Les notifications sont stockées et affichées dans le dashboard React ; un envoi par email vers un serveur de test (par exemple MailHog) est un canal optionnel.

#### Cas d'utilisation

```mermaid
flowchart LR
    EVT(["Événements du backend"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    subgraph NOT["notification-service"]
        U1(["Créer une alerte BLOCK"])
        U2(["Créer une alerte REVIEW"])
        U3(["Envoyer la notification"])
        U4(["Réessayer un envoi échoué"])
        U5(["Lister les notifications"])
        U6(["Marquer comme lue"])
    end
    EVT --- U1
    EVT --- U2
    U1 -. inclut .-> U3
    U2 -. inclut .-> U3
    U4 -. étend .-> U3
    ANA --- U5
    ANA --- U6
    ADM --- U5
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Créer une alerte | Sur `TransactionBlocked` ou `TransactionReview`, crée une notification pour l'équipe d'analystes. Sur `TransactionFailed`, crée une notification de type `SYSTEM` |
| Envoyer | Statut `PENDING`, puis `SENT` ou `FAILED` selon le résultat de l'envoi |
| Réessayer | Un envoi `FAILED` repart par la file de rejeu de RabbitMQ ; au-delà du nombre d'essais prévu, le message va dans une file d'échecs consultable |
| Lister / marquer lue | `ANALYST` et `ADMIN`, filtre sur les non-lues |

#### Diagramme de classes

```mermaid
classDiagram
    class Notification {
        -Long id
        -String eventId
        -NotificationType type
        -String transactionId
        -String message
        -DeliveryStatus status
        -boolean read
        -Instant createdAt
        -Instant sentAt
    }
    class NotificationType {
        <<enumeration>>
        BLOCK
        REVIEW
        SYSTEM
    }
    class DeliveryStatus {
        <<enumeration>>
        PENDING
        SENT
        FAILED
    }
    class NotificationListener {
        +onTransactionBlocked(event) void
        +onTransactionReview(event) void
        +onTransactionFailed(event) void
    }
    class NotificationService {
        +create(event) Notification
        +list(unreadOnly, page) Page~Notification~
        +markRead(id) Notification
    }
    class NotificationSender {
        <<interface>>
        +send(notification) void
    }
    class InAppSender {
        +send(notification) void
    }
    class EmailSender {
        +send(notification) void
    }
    class NotificationController {
        +list(unread, page) Page~NotificationDto~
        +markRead(id) NotificationDto
    }
    class NotificationRepository {
        <<interface>>
    }
    Notification --> NotificationType
    Notification --> DeliveryStatus
    NotificationListener --> NotificationService
    NotificationController --> NotificationService
    NotificationService --> NotificationRepository
    NotificationService --> NotificationSender
    InAppSender ..|> NotificationSender
    EmailSender ..|> NotificationSender
```

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `GET /api/v1/notifications` | `ANALYST`, `ADMIN` | Liste paginée, filtre `unread` |
| `PATCH /api/v1/notifications/{id}/read` | `ANALYST`, `ADMIN` | Marque une notification comme lue |

## 12. Événements, données, résilience et sécurité

Cette section regroupe ce qui traverse tous les services : la messagerie asynchrone, le modèle de données global, la tolérance aux pannes, la sécurité et l'observabilité.

### Événements et messagerie (RabbitMQ)

Tous les événements passent par un exchange de type topic nommé `fraud.events`. Chaque consommateur a sa propre file, donc un consommateur lent ou en panne n'affecte pas les autres. Le catalogue complet (types, clés de routage, producteurs, consommateurs, charges utiles) est le tableau ci-dessous.

Chaque message porte la même enveloppe : `event_id` (UUID unique), `type`, `schema_version`, `occurred_at`, `trace_id` et `payload`. Trois règles s'appliquent partout :

- **Livraison au moins une fois.** RabbitMQ peut renvoyer un message. Chaque consommateur ignore un `event_id` déjà traité, pour que le traitement soit idempotent.
- **File d'échecs.** Un message qui échoue après les essais prévus part dans la file de messages morts `fraud.events.dlq` (liée à l'exchange `fraud.events.dlx`), consultable et rejouable.
- **Écriture et publication cohérentes.** Décision retenue : le modèle transactional outbox, pour tous les producteurs (tableau plus bas). Le service producteur écrit son changement d'état et l'événement dans la même transaction de base de données, puis un processus publie les événements écrits. Sans cela, un arrêt entre l'écriture et la publication perd silencieusement un événement d'audit.

### Catalogue canonique des événements

Le `type` (PascalCase) sert à la lecture et aux logs ; la clé de routage (minuscules séparées par des points) sert au routage RabbitMQ. Ils restent distincts et ne sont reliés que par ce tableau : aucun code ne déduit l'un de l'autre. L'enveloppe contient aussi `schema_version` (entier, 1 au départ). Ajouter un champ optionnel ne change pas la version ; un changement incompatible l'incrémente et impose une période de double publication. Un consommateur ignore les champs qu'il ne connaît pas.

| Type | Clé de routage | Producteur | Consommateurs (file) | Charge utile obligatoire |
| --- | --- | --- | --- | --- |
| `UserCreated` | `user.created` | `auth-service` | `audit-service` (`audit.q`) | `user_id`, `role`, `created_by` |
| `UserStatusChanged` | `user.status_changed` | `auth-service` | `audit-service` (`audit.q`) | `user_id`, `old_active`, `new_active`, `changed_by` |
| `CustomerCreated` | `customer.created` | `customer-service` | `audit-service` (`audit.q`) | `customer_id`, `created_by` |
| `CustomerUpdated` | `customer.updated` | `customer-service` | `audit-service` (`audit.q`) | `customer_id`, `changed_fields`, `updated_by` |
| `TransactionEvaluated` | `transaction.evaluated` | `risk-management-service` | `audit-service` (`audit.q`), `customer-service` (`customer-profile.q`) | `transaction_id`, `customer_id`, `decision`, `fraud_probability`, `uncertainty`, `model_version`, `rules_version`, `reason` |
| `TransactionBlocked` | `transaction.blocked` | `risk-management-service` | `notification-service` (`notification.q`) | `transaction_id`, `customer_id`, `reason` |
| `TransactionReview` | `transaction.review` | `risk-management-service` | `notification-service` (`notification.q`) | `transaction_id`, `case_id`, `reason` |
| `ReviewCompleted` | `review.completed` | `risk-management-service` | `audit-service` (`audit.q`), `transaction-service` (`transaction-review.q`) | `transaction_id`, `case_id`, `final_decision`, `analyst`, `comment` |
| `RulesChanged` | `rules.changed` | `risk-management-service` | `audit-service` (`audit.q`) | `version`, anciennes et nouvelles valeurs, `author` |
| `TransactionFailed` | `transaction.failed` | `transaction-service` | `audit-service` (`audit.q`), `notification-service` (`notification.q`) | `transaction_id`, `customer_id`, `attempts`, `last_error` |

Chaque message porte aussi `event_id`, `occurred_at` (UTC) et `trace_id`, repris de la Gateway. Les champs des événements sont en `snake_case`, ceux des réponses REST en `camelCase`.

### Liaisons des files

| File | Compte | Clés de routage liées | File d'échecs |
| --- | --- | --- | --- |
| `audit.q` | `svc-audit` | `user.#`, `customer.#`, `transaction.evaluated`, `transaction.failed`, `review.completed`, `rules.changed` | `fraud.events.dlx` |
| `customer-profile.q` | `svc-customer` | `transaction.evaluated` | `fraud.events.dlx` |
| `notification.q` | `svc-notification` | `transaction.blocked`, `transaction.review`, `transaction.failed` | `fraud.events.dlx` |
| `transaction-review.q` | `svc-transaction` | `review.completed` | `fraud.events.dlx` |

Preuve d'acceptation : un test d'intégration publie un message pour chaque clé de routage du catalogue et vérifie que la file prévue le reçoit et qu'aucune autre ne le reçoit.

### Outbox par producteur

| Producteur | Outbox | Événements qui ne doivent jamais être perdus | Raison |
| --- | --- | --- | --- |
| `risk-management-service` | Oui | Tous : décisions, revues, règles | L'audit doit pouvoir prouver chaque décision |
| `auth-service` | Oui | `UserCreated`, `UserStatusChanged` | Traçabilité des comptes |
| `customer-service` | Oui | `CustomerCreated`, `CustomerUpdated` | Traçabilité des clients |
| `transaction-service` | Oui | `TransactionFailed` | Une transaction qui échoue définitivement doit laisser une trace d'audit et alerter |
| `audit-service`, `notification-service` | Sans objet | Aucun événement publié | — |

Le relais de l'outbox lit les lignes non publiées avec `FOR UPDATE SKIP LOCKED`, publie avec confirmation du broker (publisher confirms), puis les marque. Un arrêt entre la publication et le marquage envoie l'événement deux fois : c'est la livraison au moins une fois, d'où l'idempotence des consommateurs sur `event_id`.

### Modèle de données global

Chaque service a sa propre base. Les liens entre bases sont des références logiques par clé métier (`transaction_id`, `customer_id`), jamais des clés étrangères : aucun service ne lit la base d'un autre.

```mermaid
erDiagram
    USERS ||--o{ REFRESH_TOKENS : possede
    CUSTOMERS ||--|| CUSTOMER_RISK_PROFILE : a
    TRANSACTIONS }o--|| CUSTOMERS : "ref logique customer_id"
    TRANSACTIONS ||--o| IDEMPOTENCY_KEYS : "protegee par"
    TRANSACTIONS ||--o| RISK_DECISIONS : "ref logique transaction_id"
    RISK_DECISIONS ||--o| REVIEW_CASES : "ouvre si REVIEW"
    DECISION_RULES ||--o{ RISK_DECISIONS : "version appliquee"
    TRANSACTIONS ||--o{ AUDIT_LOG : "ref logique transaction_id"
    TRANSACTIONS ||--o{ NOTIFICATIONS : "ref logique transaction_id"

    USERS {
        bigint id PK
        string email UK
        string password_hash
        string role
        boolean active
    }
    REFRESH_TOKENS {
        bigint id PK
        bigint user_id FK
        string token_hash UK
        string family_id
        timestamp expires_at
        boolean revoked
    }
    CUSTOMERS {
        bigint id PK
        string customer_id UK
        string full_name
        string country
        string segment
        string status
    }
    CUSTOMER_RISK_PROFILE {
        bigint id PK
        bigint customer_ref FK
        string risk_level
        int transaction_count
        int alert_count
    }
    TRANSACTIONS {
        bigint id PK
        string transaction_id UK
        string customer_id
        decimal amount
        string currency
        string merchant_category
        jsonb features
        boolean customer_verified
        string decision
        string final_decision
        int attempts
        string status
        timestamp received_at
    }
    IDEMPOTENCY_KEYS {
        string idempotency_key PK
        string request_hash
        string state
        jsonb response_json
        timestamp created_at
        timestamp updated_at
    }
    RISK_DECISIONS {
        bigint id PK
        string transaction_id UK
        string decision
        float fraud_probability
        float uncertainty
        string model_version
        string reason
        int rules_version
    }
    REVIEW_CASES {
        bigint id PK
        string transaction_id UK
        string status
        string assigned_analyst
        string final_decision
        int version
        string comment
    }
    DECISION_RULES {
        bigint id PK
        int version UK
        float probability_threshold
        float uncertainty_threshold
        boolean active
    }
    AUDIT_LOG {
        bigint id PK
        string event_id UK
        string action
        string transaction_id
        jsonb details_json
    }
    NOTIFICATIONS {
        bigint id PK
        string event_id UK
        string type
        string status
        boolean read
    }
```

| Base | Tables | Propriétaire |
| --- | --- | --- |
| `auth_db` | `users`, `refresh_tokens` | `auth-service` |
| `customer_db` | `customers`, `customer_risk_profile`, `processed_events`, `outbox_events` | `customer-service` |
| `transaction_db` | `transactions`, `idempotency_keys`, `outbox_events` | `transaction-service` |
| `risk_db` | `risk_decisions`, `review_cases`, `decision_rules`, `outbox_events` | `risk-management-service` |
| `audit_db` | `audit_log` | `audit-service` |
| `notification_db` | `notifications` | `notification-service` |

### Contraintes d'intégrité à poser en base

| Table | Contrainte | Ce qu'elle empêche |
| --- | --- | --- |
| `idempotency_keys` | clé primaire `idempotency_key` | Deux évaluations concurrentes avec la même clé |
| `transactions` | unique `transaction_id` | La même transaction sous deux clés |
| `risk_decisions` | unique `transaction_id` | Deux décisions pour une transaction |
| `review_cases` | unique `transaction_id`, colonne `version` | Deux cas pour une transaction, double clôture |
| `decision_rules` | unique `version`, index unique partiel sur `active` (`WHERE active`) | Deux versions de règles actives en même temps |
| `audit_log`, `notifications` | unique `event_id` | Un événement rejoué écrit deux fois |
| `processed_events` (`customer_db`) | clé primaire `event_id` | Un compteur de profil incrémenté deux fois |
| `refresh_tokens` | unique `token_hash` | Une collision de jetons |

### Résilience

#### Budget de temps

Chaque timeout aval doit être inférieur à celui de l'amont : sinon l'amont abandonne avant d'avoir reçu la réponse de repli de l'aval.

| Appel | Timeout de départ | Variable |
| --- | --- | --- |
| Simulateur vers Gateway (côté client) | 5 s | `--timeout` du simulateur |
| Gateway vers un service, par route | 4 s | `ROUTE_TIMEOUT_MS` |
| `transaction-service` vers `risk-management-service` | 1,8 s | `RISK_TIMEOUT_MS` |
| `transaction-service` vers `customer-service` | 300 ms | `CUSTOMER_TIMEOUT_MS` |
| `risk-management-service` vers `ml-service` | 500 ms (connexion 200 ms) | `ML_TIMEOUT_MS` |

Deux règles justifient ces valeurs. Le timeout du risque doit dépasser celui du ML d'au moins une seconde (écriture en base, repli) : 0,5 s + 1 s de marge, arrondi à 1,8 s. La somme des appels en série sous la Gateway laisse au moins 1,5 s de marge : 0,3 s (client) + 1,8 s (risque) = 2,1 s, soit 1,9 s de marge sous les 4 s de la route. Ces valeurs sont des points de départ : les tests de charge de P4 les ajustent, et les valeurs finales se notent dans le rapport.

#### Mécanismes

| Mécanisme | Où | Effet |
| --- | --- | --- |
| Timeout court sur chaque appel inter-services | Tous les clients HTTP | Un service lent ne bloque pas le suivant |
| Circuit breaker | `risk-management-service` vers `ml-service` | Repli `REVIEW` au lieu d'une erreur |
| Retry limité | Uniquement sur des appels idempotents, jamais après un timeout | Pas de doublon, pas de latence cumulée |
| Limite de concurrence (bulkhead) | Appels vers `ml-service`, 50 simultanés au plus | Délestage rapide au lieu d'une file qui gonfle |
| Cache d'existence des clients | `transaction-service`, 5 minutes | Une panne de `customer-service` ne renvoie pas tout en revue |
| Idempotence | `transaction-service`, `risk-management-service`, consommateurs d'événements | Un rejeu ne change rien |
| Reprise des `RECEIVED` | `transaction-service`, chaque minute | Aucune transaction oubliée après un arrêt |
| Probes liveness, readiness et startup | Tous les pods | Kubernetes redémarre un pod mort et retire du trafic un pod pas prêt |
| Arrêt gracieux | Tous les services Spring Boot | Les requêtes en cours se terminent pendant un rolling update |
| Plusieurs réplicas par service | Tous sauf bases | Un pod tué ne coupe pas le service |

#### Valeurs de départ du circuit breaker (`risk-management-service` vers `ml-service`)

- Fenêtre glissante de 20 appels, au moins 10 appels avant toute décision d'ouverture.
- Ouverture à 50 % d'échecs, ou à 80 % d'appels plus lents que 300 ms. Le seuil d'appel lent doit rester inférieur au timeout du ML (500 ms) : au-delà, l'appel expire avant d'être compté lent et le critère ne se déclencherait jamais.
- 10 secondes en état ouvert, puis 3 appels d'essai en demi-ouvert.
- Les erreurs 4xx sont ignorées (elles ne comptent ni comme échec ni comme succès).

#### Pools et arrêt

HikariCP est réglé à 10 connexions par réplica. Il faut vérifier que réplicas × 10 × nombre de services reste sous le `max_connections` de l'instance PostgreSQL. Chaque service Spring Boot active l'arrêt gracieux (`server.shutdown=graceful`, délai de 20 s) : les consommateurs RabbitMQ terminent leur message en cours, et la valeur se coordonne avec `terminationGracePeriodSeconds` de P4.

Ces mécanismes sont ceux que démontrent les tests où l'on tue volontairement des pods et où l'on fait monter la charge.

#### Comportement sous charge et en surcharge

Le sujet impose quatre phases : charge normale, charge élevée, surcharge, récupération. Le comportement attendu du backend est défini ici, avant les tests, pour qu'ils puissent réussir ou échouer.

| Phase | Charge | Comportement attendu |
| --- | --- | --- |
| Normal | Charge nominale, bien sous la capacité du déploiement minimal | Latence nominale, aucune erreur, 2 réplicas par service |
| High | Entre 70 % et 90 % de la capacité mesurée du déploiement minimal | Le CPU dépasse le seuil du HPA, des réplicas sont ajoutés, la latence monte un peu, aucune erreur |
| Overload | Au-delà de la capacité maximale, réplicas au plafond | Délestage : refus rapides en `503` ou `429` avec `Retry-After`, latence des requêtes acceptées bornée, aucun crash ni erreur en cascade ; le ML saturé passe en repli `REVIEW` |
| Recovery | Retour à la charge nominale | Les réplicas redescendent après la fenêtre de stabilisation, le taux d'erreur repasse sous 1 %, le retard de l'outbox repasse sous 5 s |

Les niveaux de charge sont fixés avec P4 par rapport à la capacité mesurée à vide, pas par des chiffres inventés ici. Les mécanismes qui produisent ce comportement sont :

- **Limite de requêtes en vol.** Chaque réplica de `transaction-service` et de `risk-management-service` accepte au plus `MAX_IN_FLIGHT` évaluations simultanées (100 au départ, à fixer par mesure). Au-delà, il répond tout de suite `503` avec `Retry-After: 1` et incrémente `fraud_requests_rejected_total{reason="overload"}`. Refuser vite vaut mieux qu'empiler des requêtes qui finiront par expirer.
- **Files bornées.** La file d'attente HTTP (`server.tomcat.accept-count`) et le pool de connexions (`connection-timeout` de 1 s) sont limités : une surcharge ne fait pas grossir une file sans fin.
- **Aucune nouvelle tentative automatique de la Gateway sur `evaluate`.** Une nouvelle tentative doublerait la charge au pire moment. Le client réessaie lui-même avec la même `idempotencyKey` et une attente croissante.
- **HPA.** Il se déclenche à 70 % de CPU au départ, avec au moins 2 réplicas, un maximum fixé par la capacité du cluster de démonstration et une fenêtre de stabilisation de descente de 5 minutes : P4 règle ces valeurs.
- **Pas d'effet domino.** La hiérarchie des timeouts et la limite de concurrence vers le ML empêchent un service lent d'en entraîner un autre.

#### Expériences de panne (suppression volontaire de pods ou de services)

| Cible supprimée | Comportement attendu | Ce qu'on relève |
| --- | --- | --- |
| Un pod de `api-gateway` | Le Service retire le pod ; seules quelques requêtes en cours échouent, les suivantes passent par l'autre pod | Nombre d'erreurs et durée de la salve |
| Un pod de `transaction-service` pendant une évaluation | La requête en cours échoue côté client ; la transaction reste `RECEIVED` ; le rejeu avec la même clé, ou la reprise, la termine avec une seule décision | Une décision unique par transaction |
| Un pod de `risk-management-service` | L'appel échoue en `503` puis le rejeu aboutit ; l'unicité de `transaction_id` évite une double décision | Aucune décision en double |
| Tous les pods de `ml-service` | Décisions `REVIEW` avec le motif `FALLBACK`, aucune erreur `5xx`, circuit breaker ouvert puis refermé après la reprise | Taux de repli, temps de retour à la normale |
| `customer-service` | Les clients déjà vus restent vérifiés par le cache ; les autres partent en `REVIEW` avec `CUSTOMER_UNVERIFIED` | Nombre de décisions `CUSTOMER_UNVERIFIED` |
| `audit-service` ou `notification-service` | Les événements s'accumulent dans RabbitMQ et sont rattrapés au redémarrage | Retard de file, puis retour à zéro |
| RabbitMQ | Les décisions sont toujours rendues ; les événements attendent dans l'outbox (`fraud_outbox_pending` monte) et partent au retour du broker | Retard de l'outbox |
| PostgreSQL d'un service | `503` pour ce service : limite connue, non couverte (section 13) | Durée d'indisponibilité |

Le résultat de chaque expérience (erreurs pendant la panne, temps de récupération) va dans le README, avec la capture Grafana correspondante.

### Sécurité

- **Un seul point d'entrée.** Seule la Gateway est exposée, via l'Ingress en HTTPS. Les services internes ne sont joignables que dans le cluster.
- **JWT vérifié deux fois.** À la Gateway, puis dans chaque service avec `@PreAuthorize` : si la Gateway est contournée, le service refuse quand même. Seul RS256 est accepté, avec `kid`, `iss`, `aud` et `exp` contrôlés.
- **Appels entre services.** `transaction-service` transmet à `risk-management-service` le JWT `SYSTEM` qu'il a reçu, et `risk-management-service` le revérifie comme n'importe quelle requête. `/internal/**` n'est jamais routé par la Gateway, et une NetworkPolicy limite les pods autorisés à l'appeler. `ml-service` n'a pas d'authentification propre : il n'est joignable que par `risk-management-service`, ce que la NetworkPolicy garantit.
- **Comptes.** Mots de passe en BCrypt, verrouillage après 5 échecs, comptes de départ créés depuis des secrets (jamais dans Git ni dans une migration), refresh tokens stockés sous forme de hash avec rotation.
- **Secrets.** Mots de passe de bases, clé privée de signature (pour `auth-service` seul) et identifiants RabbitMQ dans les Secrets Kubernetes, jamais dans le dépôt Git.
- **Entrées validées.** Bean Validation sur tous les DTO, requêtes JPA paramétrées, propriétés inconnues refusées (`FAIL_ON_UNKNOWN_PROPERTIES`), corps limité à 256 Ko, pagination plafonnée à 100, 64 features au plus.
- **Données sensibles.** Aucune donnée personnelle, aucun jeton, aucun mot de passe et aucune liste complète de features dans les logs. Les commentaires d'analyste sont limités à 1 000 caractères.
- **Isolation réseau.** NetworkPolicies : seul `risk-management-service` atteint `ml-service`, chaque base n'est joignable que par son service. Le journal d'audit est protégé par un rôle de base limité à `INSERT` et `SELECT`.
- **Supervision.** Seuls `/actuator/health/**` et `/actuator/prometheus` sont exposés, uniquement sur le réseau interne. La Gateway ne les route pas.
- **Dépendances.** La CI de P4 scanne les dépendances et les images (OWASP Dependency-Check ou Trivy).

Correspondance avec l'OWASP API Security Top 10 (2023), à reprendre dans le rapport :

| Risque | Mesure dans ce backend |
| --- | --- |
| API1, autorisation au niveau objet | Seul l'analyste assigné clôt un cas ; accès aux ressources filtré par rôle |
| API2, authentification défaillante | RS256, access token de 15 minutes, rotation des refresh tokens, limite de débit et verrouillage sur le login |
| API3, autorisation au niveau propriété | DTO explicites, aucune entité exposée, propriétés inconnues refusées |
| API4, consommation de ressources | Limite de débit, taille de corps, pagination plafonnée, timeouts partout |
| API5, autorisation au niveau fonction | `@PreAuthorize` sur chaque endpoint, plus un test automatisé qui parcourt la matrice des droits |
| API6, flux métier sensibles | `evaluate` réservé à `SYSTEM`, seuils réservés à `ADMIN`, clôture réservée à `ANALYST` (séparation des tâches) |
| API7, falsification de requête côté serveur | Aucune URL fournie par le client n'est appelée |
| API8, mauvaise configuration | `/actuator` et `/internal` non exposés, CORS strict, pas de stack trace dans les erreurs, secrets hors Git |
| API9, mauvaise gestion de l'inventaire | OpenAPI versionné, un seul préfixe `/api/v1`, liste complète en section 18 |
| API10, consommation non sûre d'API | La réponse du ML est validée (bornes, version) avant usage |

### Rotation des clés JWT

La Gateway et les services lisent **toutes** les clés publiques présentes dans `JWT_PUBLIC_KEYS_DIR` (un fichier par `kid`) et choisissent la clé d'après le `kid` du jeton. `auth-service` signe avec une seule clé, désignée par `JWT_ACTIVE_KID`. Les refresh tokens sont des valeurs opaques stockées sous forme de hash : ils ne dépendent pas de la clé de signature et survivent à une rotation.

| Étape | Action | Condition pour passer à la suite |
| --- | --- | --- |
| 1 | Générer la nouvelle paire (nouveau `kid`) et ajouter sa clé **publique** au volume de la Gateway et des services, sans changer `JWT_ACTIVE_KID` | Tous les pods ont rechargé le répertoire : ils acceptent alors les deux clés |
| 2 | Monter la nouvelle clé **privée** dans `auth-service` et passer `JWT_ACTIVE_KID` à la nouvelle valeur | Le service signe avec la nouvelle clé ; les jetons déjà émis restent valides |
| 3 | Attendre la durée de vie maximale d'un access token (15 minutes) plus une marge, soit 30 minutes | Plus aucun jeton signé avec l'ancienne clé n'est valide |
| 4 | Retirer l'ancienne clé publique et détruire l'ancienne clé privée | Rotation terminée |

La rotation est planifiée (tous les 90 jours au départ) et immédiate en cas de fuite de la clé privée. Dans ce second cas, on retire l'ancienne clé publique dès l'étape 2 sans attendre l'étape 3, et on révoque tous les refresh tokens (`UPDATE refresh_tokens SET revoked = true`) : tous les utilisateurs doivent se reconnecter. Preuve d'acceptation : un test d'intégration montre qu'un jeton signé avec l'ancienne clé est accepté pendant la coexistence, refusé après le retrait de la clé, et qu'un jeton portant un `kid` inconnu est toujours refusé.

### Compromission du compte `SYSTEM`

Un jeton `SYSTEM` volé permet d'envoyer des évaluations (ce qui pollue l'audit, les profils clients et les cas de revue), de lire statuts et décisions, et, par sondages répétés, de deviner les seuils à partir des probabilités renvoyées. Il ne permet ni de modifier les règles, ni de gérer les utilisateurs, ni de clore un cas de revue.

| Axe | Mesure |
| --- | --- |
| Réduire la portée | Droits limités à `evaluate`, à la lecture d'une transaction et à la lecture d'un client ou de son profil. `GET /transactions/{id}` ne renvoie pas les `features`. Le secret `BOOTSTRAP_SYSTEM_PASSWORD` n'est connu que du système de paiement |
| Limiter les dégâts | Le quota `RATE_LIMIT_SYSTEM_PER_MIN` est élevé mais fini : au-delà, `429` et alerte |
| Détecter | Métrique `auth_logins_total` ; alertes sur un débit `SYSTEM` supérieur à plusieurs fois sa moyenne, une hausse brutale des `422` ou des `409`, une connexion `SYSTEM` depuis une adresse inattendue (journal de la Gateway) |
| Contenir | 1) Désactiver le compte (`PATCH /api/v1/auth/users/{id}/status`) : plus aucun nouveau jeton. 2) Révoquer ses refresh tokens. 3) Changer le secret et redéployer le système de paiement. 4) Les access tokens déjà émis restent valides au plus 15 minutes : c'est la fenêtre maximale d'abus, réductible par une liste de révocation des `jti` dans la Gateway (optionnelle) |
| Prévenir | Restreindre l'accès à `evaluate` aux adresses du système de paiement, par une liste d'adresses autorisées à l'Ingress ou par NetworkPolicy (à étudier) |
| Retrouver les dégâts | Les transactions envoyées pendant la fenêtre se retrouvent par `trace_id` et dans le journal d'audit |

### Migrations et sauvegardes

#### Migrations compatibles avec une mise à jour progressive

Flyway tourne au démarrage du service propriétaire de la base (un seul réplica applique la migration, les autres attendent le verrou). Pendant un rolling update, l'ancienne version N−1 et la nouvelle version N du service lisent donc la même base. Toute migration doit rester compatible avec la version N−1, et un `kubectl rollout undo` doit pouvoir revenir au code N−1 sur le schéma N. Les migrations ne s'annulent pas : on corrige par une migration en avant.

| Changement | Comment le faire sans casser N−1 |
| --- | --- |
| Ajouter une colonne | `ADD COLUMN` nullable ou avec une valeur par défaut : le code N l'écrit, le code N−1 l'ignore |
| Renommer une colonne | Ajouter la nouvelle colonne, copier les données, écrire dans les deux pendant une livraison, puis supprimer l'ancienne à la livraison suivante |
| Supprimer une colonne ou une table | Seulement une livraison après que plus aucun code ne l'utilise |
| Ajouter `NOT NULL` ou `UNIQUE` | Remplir les données d'abord, puis poser la contrainte (en `NOT VALID` puis `VALIDATE` sur une grosse table) |
| Créer un index | `CREATE INDEX CONCURRENTLY`, dans une migration Flyway hors transaction |

Une migration fusionnée n'est jamais modifiée (Flyway contrôle son checksum), `flyway validate` tourne dans la CI, et un test applique les migrations sur un dump du schéma précédent (section 16).

#### Sauvegardes

L'audit append-only protège contre la modification des lignes par l'application : il ne protège ni contre la perte du disque ni contre une erreur d'un administrateur de base. Une sauvegarde est donc nécessaire.

- **Quoi et quand.** Un `CronJob` Kubernetes lance chaque nuit un `pg_dump` de chaque base (`BACKUP_SCHEDULE`), en priorité `audit_db`, `risk_db` (décisions, règles, cas de revue) et `transaction_db`, qui ne se reconstituent pas à partir d'autres sources.
- **Où et combien de temps.** Sur un volume distinct de celui de PostgreSQL, avec une conservation de 7 jours (`BACKUP_RETENTION_DAYS`). Le rôle P4 écrit le `CronJob`, P1 fournit la liste des bases et le rôle de lecture à utiliser.
- **Objectifs.** Perte de données maximale de 24 heures, restauration manuelle. Ces valeurs sont dans les limites de la section 19.
- **Preuve d'acceptation.** Une restauration de `audit_db` et de `risk_db` dans une base vide est réalisée au moins une fois avant la livraison, avec comparaison du nombre de lignes par table. Une sauvegarde jamais restaurée n'est pas une preuve.

### Observabilité du backend

Chaque service expose ses métriques (`/actuator/prometheus` pour Spring Boot, `/metrics` pour FastAPI) et ses probes de santé. En plus des métriques techniques (`http_server_requests_seconds`, `resilience4j_circuitbreaker_state`, `hikaricp_connections_*`, JVM), le backend publie ces métriques métier, dont les noms sont un contrat avec P5 :

| Métrique | Type | Étiquettes | Producteur | Usage |
| --- | --- | --- | --- | --- |
| `fraud_decisions_total` | compteur | `decision`, `reason` | `risk-management-service` | Répartition des décisions par motif |
| `fraud_ml_call_seconds` | histogramme | `outcome` | `risk-management-service` | Latence du ML vue du backend |
| `fraud_ml_calls_total` | compteur | `outcome` (`ok`, `timeout`, `error`, `client_error`, `invalid`, `rejected`) | `risk-management-service` | Santé du lien avec le ML |
| `fraud_ml_fallback_total` | compteur | aucune | `risk-management-service` | Nombre de replis |
| `fraud_ml_uncertainty` | histogramme | aucune | `risk-management-service` | Dérive de l'incertitude |
| `fraud_review_cases_open` | jauge | aucune | `risk-management-service` | Charge de la revue |
| `fraud_review_case_oldest_age_seconds` | jauge | aucune | `risk-management-service` | Retard de la revue |
| `fraud_outbox_pending`, `fraud_outbox_lag_seconds` | jauges | aucune | services avec outbox | Santé de la publication d'événements |
| `fraud_events_consumed_total` | compteur | `queue`, `outcome` (`ok`, `duplicate`, `failed`) | services consommateurs | Succès, doublons et échecs |
| `fraud_customer_check_total` | compteur | `outcome` (`verified`, `suspended`, `closed`, `unknown`, `unavailable`, `cache_hit`) | `transaction-service` | Santé de la vérification client |
| `transactions_failed_total`, `transactions_recovered_total` | compteurs | aucune | `transaction-service` | Efficacité de la reprise |
| `auth_logins_total` | compteur | `role`, `outcome` (`success`, `failure`, `locked`) | `auth-service` | Détection d'une force brute ou d'un usage anormal du compte `SYSTEM` |
| `fraud_review_outcomes_total` | compteur | `reason`, `final_decision` | `risk-management-service` | Décisions finales des analystes par motif : performance du modèle en production |
| `fraud_requests_rejected_total` | compteur | `reason` (`overload`) | `transaction-service`, `risk-management-service` | Délestage sous surcharge |
| `ml_inference_seconds`, `ml_predictions_total`, `ml_uncertainty` | histogramme, compteur, histogramme | `model_version` | `ml-service` (noms proposés à P3) | Temps d'inférence et comportement du modèle côté serving |
| `sim_requests_total`, `sim_decisions_total`, `sim_latency_seconds` | compteurs, résumé | `phase`, `status`, `label`, `decision`, `reason` | simulateur (`--metrics-port`) | Matrice de confusion en direct, avec la vérité terrain que seul le simulateur connaît |

Règle : jamais d'étiquette `transaction_id` ou `customer_id`, à cause de la cardinalité. Les logs sont en JSON, avec `trace_id`, `service` et `role`.

Le `trace_id` créé à la Gateway est propagé dans l'en-tête `X-Trace-Id` et apparaît dans chaque ligne de log de chaque service, ce qui permet de suivre une transaction de bout en bout.

Les noms ci-dessus sont ceux que Prometheus voit. Côté Micrometer, un compteur nommé `fraud.decisions` est exporté sous le nom `fraud_decisions_total`. Chaque service Spring Boot active l'étiquette `application` (`management.metrics.tags.application=${spring.application.name}`) et l'histogramme des requêtes HTTP (`management.metrics.distribution.percentiles-histogram.http.server.requests=true`), sans quoi les percentiles de latence ne se calculent pas.

### Collecte par Prometheus

Le sujet liste ce que Prometheus doit collecter. Chaque ligne a un producteur et un responsable de déploiement.

| Cible exigée par le sujet | Source de métriques | Déployé par |
| --- | --- | --- |
| Nœuds et pods Kubernetes | node-exporter, kubelet et cAdvisor, kube-state-metrics (tous inclus dans le chart `kube-prometheus-stack`) | P4 |
| Microservices Spring Boot | `/actuator/prometheus` (Micrometer), découvert par un `ServiceMonitor` | P1 expose, P4 et P5 configurent |
| FastAPI | `/metrics` (`ml_inference_seconds`, `ml_predictions_total`, `ml_uncertainty`) | P3 |
| Bases de données | `postgres_exporter` (connexions, transactions, taille, disponibilité) | P4 |
| RabbitMQ | plugin `rabbitmq_prometheus` (messages par file, file de messages morts) | P4 |
| CPU, mémoire, réseau | cAdvisor et node-exporter | P4 |
| Débit, latence, erreurs HTTP | `http_server_requests_seconds` (histogramme activé) | P1 |
| Nombre de réplicas, activité du HPA | `kube_deployment_*` et `kube_horizontalpodautoscaler_*` | P4 |
| Temps d'inférence du ML | `ml_inference_seconds` (P3) et `fraud_ml_call_seconds` (P1) | P3 et P1 |
| Décisions et vérité terrain | `fraud_decisions_total` (P1), `sim_decisions_total` (simulateur) | P1 |

### Tableaux de bord Grafana demandés

P5 construit les neuf tableaux de bord du sujet. Voici les métriques qui alimentent chacun.

| Tableau de bord | Métriques principales |
| --- | --- |
| Santé du système | `up`, réplicas disponibles, état des sondes, alertes en cours |
| Performance des microservices | Débit, p50, p95 et p99 par service, taux de `5xx`, pools de connexions |
| Cluster Kubernetes | CPU et mémoire des nœuds, pods par état, redémarrages |
| Charge et scalabilité | Débit, CPU, nombre de réplicas et activité du HPA superposés |
| Haute disponibilité | Réplicas disponibles, pods supprimés, erreurs pendant la panne, temps de récupération |
| Inférence ML | `ml_inference_seconds`, `fraud_ml_call_seconds`, appels par issue, taux de repli |
| Performance du modèle | `sim_decisions_total` (matrice de confusion en direct, avec la vraie étiquette), `fraud_review_outcomes_total` (décisions finales des analystes) |
| Incertitude des prédictions | `fraud_ml_uncertainty`, part des décisions `HIGH_UNCERTAINTY`, cas de revue ouverts |
| Erreurs et alertes | `5xx`, `transactions_failed_total`, file de messages morts, alertes déclenchées |

### Alertes exigées par le sujet

Les six alertes du sujet sont écrites en règles Prometheus dans `monitoring/alert-rules.yml`, avec neuf alertes propres au backend en plus.

| Alerte du sujet | Règle | Seuil | Sévérité |
| --- | --- | --- | --- |
| CPU > 80 % | `HighCpuUsage` | Usage CPU divisé par la limite, supérieur à 0,8 pendant 5 minutes | warning |
| Temps de réponse > 2 s | `HighResponseTime` | p95 supérieur à 2 s pendant 2 minutes | warning |
| Taux d'erreur > 5 % | `HighErrorRate` | `5xx` divisé par le total, supérieur à 0,05 pendant 2 minutes | critical |
| Incertitude ML élevée, revue humaine | Règle de décision et `HighMlUncertainty` | Chaque prédiction incertaine part déjà en `REVIEW` ; l'alerte se déclenche si plus de 20 % des décisions sont dans ce cas pendant 10 minutes | warning |
| Défaillance de pod | `PodFailure` | Pod `Failed` ou `Unknown`, ou plus de 3 redémarrages en 10 minutes | warning |
| Service indisponible | `ServiceUnavailable` | Aucun réplica disponible pendant 1 minute | critical |

Autres alertes du backend : repli ML au-dessus de 10 % sur 2 minutes, circuit breaker ouvert, retard de l'outbox au-dessus de 30 s, file de messages morts non vide, transactions en échec définitif, HPA au maximum de réplicas pendant 5 minutes, cas de revue ouvert depuis plus de 30 minutes, pic d'échecs de connexion. Seule la syntaxe YAML du fichier a été vérifiée : P4 et P5 testent les expressions PromQL sur le cluster avec `promtool check rules` puis `promtool test rules`, car les noms exacts des métriques dépendent de leur installation.

### Mesures des expériences de charge

Le sujet demande de mesurer sept grandeurs pendant les quatre phases. Voici d'où vient chacune.

| Mesure exigée | Source | Lecture |
| --- | --- | --- |
| Débit | `sum(rate(http_server_requests_seconds_count[1m]))` et rapport k6 | Requêtes par seconde, par phase |
| Latence | p50, p95 et p99 par `histogram_quantile`, et k6 | Par phase |
| Taux d'erreur | `5xx`, `429` et `503` divisés par le total ; `http_req_failed` de k6 | Par phase |
| CPU et mémoire | cAdvisor | Pourcentage de la limite, par pod |
| Nombre de réplicas | `kube_horizontalpodautoscaler_status_current_replicas` | Courbe superposée à la charge |
| Temps de scaling | Délai entre le début d'une phase et le premier changement de réplicas | Annotations Grafana posées par le script de test |
| Temps de récupération | Délai entre la fin de la surcharge (ou la suppression d'un pod) et le retour sous le seuil : p95 inférieur à 1,5 fois la valeur nominale et erreurs sous 1 % | Même méthode d'annotation |

### Rétention et confidentialité

Valeurs de départ proposées, à valider en équipe. Chaque durée est une variable d'environnement.

| Donnée | Variable | Valeur proposée | Raison |
| --- | --- | --- | --- |
| Clés d'idempotence | `IDEMPOTENCY_TTL_HOURS` | 48 | Couvre les rejeux raisonnables d'un système de paiement |
| Lignes d'outbox publiées | `OUTBOX_RETENTION_DAYS` | 7 | Diagnostic, puis purge |
| `processed_events` | `PROCESSED_EVENTS_RETENTION_DAYS` | 30 | Au-delà de toute nouvelle livraison plausible |
| Features des transactions | `RETENTION_DAYS` | 90 | Sensibles et peu utiles après la revue ; la décision et son contexte restent dans l'audit |
| `audit_log` | aucune purge pendant le projet | sans objet | Journal en ajout seul ; une durée légale réelle dépasserait le cadre du projet |
| Refresh tokens expirés ou révoqués | purge hebdomadaire | 7 jours après expiration | Hygiène de la table |

## 13. Déploiement Kubernetes et ordre de réalisation

Chaque composant du backend devient un Deployment avec au moins deux réplicas, et seul le chemin critique de la décision est mis à l'échelle automatiquement. Les composants à état (bases, RabbitMQ) restent à une instance.

### Objets Kubernetes par composant

| Composant | Objet | Réplicas | Exposition | HPA (CPU) |
| --- | --- | --- | --- | --- |
| `api-gateway` | Deployment | au moins 2 | Service + Ingress (seul exposé) | oui |
| `transaction-service` | Deployment | au moins 2 | Service interne | oui |
| `risk-management-service` | Deployment | au moins 2 | Service interne | oui |
| `ml-service` | Deployment | au moins 2 | Service interne | oui |
| `auth-service` | Deployment | au moins 2 | Service interne | non |
| `customer-service` | Deployment | au moins 2 | Service interne | oui |
| `audit-service` | Deployment | au moins 2 | Service interne | non |
| `notification-service` | Deployment | au moins 2 | Service interne | non |
| PostgreSQL (6 bases) | StatefulSet + volume | 1 | Service interne | non |
| RabbitMQ | StatefulSet + volume | 1 | Service interne | non |

Les cinq composants avec HPA sont ceux de la chaîne synchrone Gateway → transaction → risque → ML, plus `customer-service`, que `transaction-service` interroge à chaque évaluation : ce sont eux qui saturent sous charge. Les autres traitent peu de requêtes ou travaillent en asynchrone.

Configuration commune à tous les Deployments :

- **ConfigMap** : URLs des services, noms des exchanges et files, niveau de log.
- **Secret** : mots de passe des bases, clé privée de signature JWT (auth-service seul), identifiants RabbitMQ.
- **Probes** : `/actuator/health/liveness` et `/actuator/health/readiness` pour Spring Boot, `/health` et `/ready` pour FastAPI. La readiness de `risk-management-service` vérifie la base ; celle de `ml-service` vérifie que le modèle est chargé.
- **Démarrage et arrêt** : une `startupProbe` laisse 60 s à un service Spring Boot pour démarrer (20 à 40 s en pratique) avant que la liveness ne s'applique. À l'arrêt, un délai `preStop` court laisse le retrait du Service se propager, puis l'arrêt gracieux de Spring termine les requêtes en cours ; `terminationGracePeriodSeconds` doit dépasser les 20 s de l'arrêt gracieux.
- **Sauvegardes** : un `CronJob` quotidien lance un `pg_dump` de chaque base vers un volume dédié, avec 7 jours de conservation (section 12, écrit par P4).
- **Ressources** : requests et limits de CPU et de mémoire sur chaque conteneur. Sans elles, le HPA n'a pas de base de calcul.
- **Mise à jour et retour arrière** : stratégie `RollingUpdate`, les nouveaux pods n'entrent en service qu'une fois prêts ; `kubectl rollout undo` assure le retour arrière, déclenché automatiquement par le pipeline si le déploiement ou les tests d'intégration échouent (pipeline ci-dessous).
- **Répartition de charge** : chaque Service Kubernetes répartit les requêtes entre ses pods. Pour le prouver, chaque service Spring Boot ajoute à ses réponses l'en-tête `X-Served-By` (nom du pod, variable `HOSTNAME`), et le simulateur compte les réponses par pod (`repartition_par_pod` dans `report.json`, section 17).

**Limite à écrire dans le rapport.** PostgreSQL et RabbitMQ en instance unique sont des points uniques de défaillance : la haute disponibilité démontrée porte sur les services applicatifs, pas sur les bases.

| Composant | Réplicas | Panne couverte | Limite connue |
| --- | --- | --- | --- |
| Services Spring Boot | 2 au minimum, avec PodDisruptionBudget | Arrêt d'un pod, mise à jour progressive | Aucune pour une panne d'un seul pod |
| `ml-service` | 2 | Arrêt d'un pod ; si tout est arrêté, repli `REVIEW` | Le repli dégrade le service mais le laisse répondre |
| PostgreSQL | 1 instance, une base par service | Non couvert | Point unique de défaillance, pas de bascule automatique |
| RabbitMQ | 1 instance, files durables | Redémarrage sans perte des messages persistés | Point unique de défaillance |
| Cluster Kubernetes | Cluster de démonstration | Non couvert | Plan de contrôle non redondant |

**Décision retenue.** La démonstration prouve la résilience applicative (pannes de pods, de dépendances, mises à jour sans coupure), pas la haute disponibilité des données ni du broker. Le rapport l'écrit tel quel.

### Pipeline CI/CD et DevSecOps

Le sujet impose la chaîne `Git → Build → Tests → SonarQube → Security Scan → Docker → Kubernetes → Integration Tests`, avec déploiement et retour arrière automatiques. P4 l'écrit ; le backend fournit les points d'accroche listés dans la dernière colonne.

| Étape du sujet | Outil | Condition de réussite | Ce que fournit le backend |
| --- | --- | --- | --- |
| Git | GitHub, branche `main` protégée, pull request avec relecture par un autre rôle (`CODEOWNERS`) | Au moins une relecture approuvée | La matrice de propriété ci-dessous |
| Build | `./mvnw -B -ntp clean verify` par module (JDK 21) ; `pytest` pour `ml-service` | Compilation et tests unitaires verts | Maven wrapper, parent commun |
| Tests | JUnit 5, Testcontainers (profil `integration`), JaCoCo | Tests verts ; couverture de `domain` et `application` d'au moins 80 % | Tests de la section 16 |
| SonarQube | SonarQube (conteneur du `docker-compose` ou SonarCloud), rapport JaCoCo XML (`sonar.coverage.jacoco.xmlReportPaths`) | Quality Gate réussi : couverture du nouveau code d'au moins 80 %, aucun bug ni vulnérabilité bloquant ou critique, duplication sous 3 % | Rapports JaCoCo générés par `verify` |
| Security Scan | OWASP Dependency-Check ou Trivy (dépendances et image), gitleaks (secrets), ZAP de référence après déploiement de test | Aucune vulnérabilité critique non justifiée, aucun secret détecté | Liste des dépendances, aucun secret dans le dépôt |
| Docker | Dockerfile multi-étapes, jar en couches, utilisateur non root, image taguée avec le SHA du commit, poussée vers le registre | Image construite et scannée | Un Dockerfile type, commun aux services Spring Boot |
| Kubernetes | `kubectl apply` ou Helm dans le namespace `fraud`, puis `kubectl rollout status --timeout=180s` | Tous les Deployments sont disponibles | Sondes, variables (section 15), arrêt gracieux |
| Integration Tests | Simulateur en mode rapide (`--rate 5 --duration 30`), tests de contrat, k6 rapide | Aucune erreur `5xx`, décisions attendues sur la vingtaine de transactions connues | `simulator/`, jeu de test, section 17 |
| Retour arrière automatique | `kubectl rollout undo deployment/<nom>` si `rollout status` ou les tests d'intégration échouent ; le pipeline passe en échec et notifie | La version précédente reprend le service ; un retour arrière est montré une fois dans la démonstration | Migrations rétro-compatibles (section 12), sans lesquelles un retour arrière casserait la base |

Si SonarQube est hébergé dans le cluster, il consomme de la mémoire : le placer dans le `docker-compose` de la CI plutôt que dans le cluster de démonstration, ou utiliser SonarCloud sur le dépôt.

### Ordre de réalisation et plan daté

L'échéance est le **10 janvier 2027**. Ce document lit « 10/01/2027 » comme le 10 janvier (jour/mois) : si l'énoncé veut dire le 1er octobre 2027, ce plan se détend d'autant, ce qu'il faut confirmer avec l'encadrant. À partir du lundi 19 octobre 2026, il reste exactement 12 semaines. Les examens et congés ne sont pas pris en compte : à retrancher du calendrier de l'équipe.

L'objectif est d'avoir très tôt une transaction qui traverse tout le chemin, même avec un modèle simpliste, puis d'améliorer chaque maillon.

| Jalon | Date limite | Contenu | Coupable en cas de retard ? |
| --- | --- | --- | --- |
| J1. Contrats et squelettes | dimanche 25 octobre 2026 (semaine 1) | Spécifications OpenAPI et schémas d'événements gelés en version 1.0 ; squelettes de services générés depuis un modèle commun ; `docker-compose` avec PostgreSQL, RabbitMQ et un faux ML | Non |
| J2. Chemin critique | dimanche 8 novembre (semaines 2 et 3) | Simulateur → Gateway → `transaction-service` → `risk-management-service` → `ml-service` avec un modèle simple ; JWT, idempotence | Non |
| J3. Revue humaine et événements | dimanche 22 novembre (semaines 4 et 5) | Cas de revue, outbox, audit, notifications, profil et statut du client, endpoint de visualisation avec les projections de P2 | Notifications et profil client, après le reste |
| J4. Kubernetes et supervision | dimanche 6 décembre (semaines 6 et 7) | Manifests (P4), sondes, métriques, règles d'alerte, tableaux Grafana (P5), modèle retenu intégré (P2 et P3) | Réglage fin du HPA |
| J5. Charge, pannes, sécurité, CI/CD | dimanche 20 décembre (semaines 8 et 9) | Les quatre phases k6, suppression de pods, pentest (section 16), SonarQube, pipeline avec retour arrière | Scan ZAP dans la CI |
| J6. Gel du code | dimanche 27 décembre (semaine 10) | Corrections uniquement, plus aucune nouvelle fonctionnalité | Non |
| J7. README et démonstration | dimanche 3 janvier 2027 (semaine 11) | README final, démonstration de 5 minutes enregistrée et répétée (section 20) | Non |
| Livraison | dimanche 10 janvier 2027 (semaine 12) | Marge : vérification de la section 21, étiquette Git `v1.0`, dépôt propre. La semaine 12 n'est pas du temps de développement | Non |

**Ligne de coupe.** Le minimum démontrable au professeur est : jalons J1 à J3 complets (sans notifications ni profil client si nécessaire), Kubernetes simple (J4 sans réglage fin du HPA), simulateur et tests des garanties. Si le calendrier glisse, on coupe dans cet ordre, du moins au plus coûteux : chaînage des hachages d'audit, canal email, scan ZAP dans la CI, alertes avancées, réglage fin du HPA. On ne coupe jamais l'idempotence, l'outbox, la sécurité JWT et rôles, le repli `REVIEW`, le simulateur, ni les exigences listées en section 21.

**Charge du rôle P1.** Un seul étudiant porte sept services. Pour tenir : générer les squelettes depuis un modèle commun (parent Maven, `fraud-common-web`, Dockerfile type) ; faire en premier les deux services les plus complexes, `transaction-service` et `risk-management-service` ; garder `audit-service`, `notification-service` et `customer-service`, qui sont des consommateurs simples, pour la fin. Si au jalon J3 le retard dépasse une semaine, `audit-service` et `notification-service` passent à un autre rôle, de préférence P5, qui consomme déjà leurs API.

### Répartition des rôles et propriété des services

Ce tableau est la matrice de propriété unique du projet : chaque ligne a un seul responsable d'implémentation et un relecteur d'un autre rôle. Le projet compte cinq étudiants et cinq rôles, à raison d'un rôle par étudiant. Les noms sont à écrire dans le README et dans le fichier `CODEOWNERS` du dépôt ; ils ne sont pas inventés ici.

| Bloc ou service | Rôle | Responsable | Relecteur |
| --- | --- | --- | --- |
| `transaction-service`, `risk-management-service`, `fraud-common-web`, relais de l'outbox, topologie RabbitMQ | P1, backend | À nommer | P3 (contrat avec le ML) |
| `api-gateway`, `auth-service`, `customer-service`, `audit-service`, `notification-service` | P1, backend | À nommer | P4 (déploiement et sécurité) |
| Simulateur, seed des clients, `check_doc.py` | P1, backend | À nommer | P4 |
| Pipeline ML, tests statistiques, incertitude, jeu de test, `feature_schema.json`, projections PCA, t-SNE, UMAP | P2 | À nommer | P3 |
| MLflow et `ml-service` (FastAPI) | P3 | À nommer | P2 |
| Docker, Kubernetes, CI/CD, tests de charge (k6) et de pannes | P4 | À nommer | P1 |
| Dashboard React, Prometheus, Grafana, Alertmanager | P5 | À nommer | P1 |

Le dashboard React consomme les endpoints de revue, de transactions, de notifications, de règles, d'audit et de visualisation listés en section 18 : il est réalisé par le rôle P5 une fois ces contrats figés.

## 14. Décisions issues de la revue DevOps

Le guide de travail DevOps a relevé quatorze points à trancher avant l'implémentation. Ce tableau donne la décision retenue pour chacun et l'endroit du document où elle s'applique. Les décisions marquées « à valider » sont des propositions à confirmer en réunion d'équipe avant d'être définitives.

| # | Point du guide DevOps | Décision retenue | Statut | Où |
| --- | --- | --- | --- | --- |
| 1 | Propriété des services | Matrice unique, un responsable par ligne | À valider (noms) | Section 13 |
| 2 | Signature JWT | RS256 avec `kid`, clé privée dans `auth-service` seul, clés publiques montées ailleurs, rotation par ajout de clé | Tranché | Sections 5, 6 et 12 |
| 3 | Refresh tokens | Hash SHA-256 (`token_hash`), rotation à chaque usage, famille (`family_id`) pour détecter le rejeu | Tranché | Section 6, modèle de données |
| 4 | Noms d'événements et clés de routage | Catalogue canonique, type et clé distincts mais reliés | Tranché | Section 12 |
| 5 | Liaisons RabbitMQ | `audit.q` liée à cinq clés ; test d'intégration par clé | Tranché | Section 12 |
| 6 | Outbox | Tous les producteurs : risque, auth, client, et transaction (événement `TransactionFailed`) | Tranché | Section 12 |
| 7 | Client obligatoire ou profil optionnel | Existence obligatoire (inconnu ou clôturé : `422`, rien d'écrit ; suspendu : traité comme non vérifié). Service client injoignable : cache d'existence de 5 minutes, puis évaluation sans profil avec `customerVerified=false` ; `risk-management-service` convertit une approbation en `REVIEW` (motif `CUSTOMER_UNVERIFIED`) et laisse un blocage inchangé. Profil facultatif | À valider | Sections 7, 8 et 9 |
| 8 | Transactions bloquées en `RECEIVED` | Reprise chaque minute, 5 tentatives, état terminal `FAILED` avec événement `TransactionFailed` | À valider (délais) | Section 4 |
| 9 | Haute disponibilité | Résilience applicative seulement ; base et broker en instance unique | À valider | Section 13 |
| 10 | Priorités des règles | Tableau MoSCoW ci-dessous | Tranché | Section 16 |
| 11 | Rétention et confidentialité | Valeurs de départ proposées (clés d'idempotence 48 h, outbox 7 jours, `processed_events` 30 jours, features 90 jours, audit sans purge), chacune réglable par variable | À valider | Section 12 |
| 12 | Logs et commentaires d'analyste | Commentaire de longueur limitée (1 000 caractères au départ) ; jamais de jeton, mot de passe ni payload complet dans les logs | À valider | Section 12 |
| 13 | Analystes simultanés | Verrou optimiste : colonne `version` sur `review_cases`, le second reçoit `409` et recharge le cas | Tranché | Section 9 |
| 14 | Cibles de performance | Indicateurs définis avant les tests, seuils fixés après une première mesure | Tranché | Section 16 |

Les révisions v2, v3 et v4 ajoutent les décisions suivantes.

| # | Décision | Statut | Où |
| --- | --- | --- | --- |
| 15 | Une clé d'idempotence a trois états (`IN_PROGRESS`, `COMPLETED`, `FAILED`) ; la lecture précède toute écriture, et une clé `IN_PROGRESS` de plus de 120 s est reprise | Tranché | Sections 4 et 8 |
| 16 | Le compte `SYSTEM` lit le statut et la décision finale de ses transactions (`GET /transactions/{id}`) | Tranché | Sections 3, 4 et 18 |
| 17 | Le simulateur appartient au rôle P1 et rejoue le jeu de test de P2 | À valider (noms) | Sections 13 et 17 |
| 18 | Hiérarchie de timeouts, limite de concurrence vers le ML, arrêt gracieux | À valider (valeurs) | Sections 12 et 13 |
| 19 | Verrouillage de compte après 5 échecs, access token de 15 minutes, mots de passe de départ issus de secrets | À valider (valeurs) | Sections 5, 6 et 12 |
| 20 | Un client a un statut (`ACTIVE`, `SUSPENDED`, `CLOSED`) : clôturé ou inconnu donne `422`, suspendu est traité comme non vérifié | À valider | Sections 7 et 8 |
| 21 | Migrations rétro-compatibles (ajouter avant de supprimer) et sauvegarde quotidienne avec restauration testée | À valider | Section 12 |
| 22 | Rotation des clés JWT avec coexistence de deux clés publiques, et procédure de réponse à la compromission du compte `SYSTEM` | À valider | Section 12 |
| 23 | Aucun endpoint de lecture ne renvoie les `features` brutes | À valider | Sections 8 et 18 |
| 24 | Pentest de sa propre API (ZAP, Burp, `jwt_tool`) et plan de livraison avec ligne de coupe | À valider | Sections 13 et 16 |
| 25 | Les projections PCA, t-SNE et UMAP sont précalculées par P2, stockées dans MLflow, chargées par `ml-service` et relayées par `risk-management-service` | À valider (P2, P3, P5) | Sections 10 et 18 |
| 26 | Les six alertes du sujet sont écrites en règles Prometheus dans `monitoring/alert-rules.yml` | À valider (noms de métriques sur le cluster) | Section 12 |
| 27 | Délestage par limite de requêtes en vol (`MAX_IN_FLIGHT`), `503` avec `Retry-After`, aucune nouvelle tentative automatique de `evaluate` par la Gateway | À valider (valeurs) | Section 12 |
| 28 | Pipeline CI/CD dans l'ordre du sujet, SonarQube avec Quality Gate, retour arrière automatique | À valider (P4) | Section 13 |
| 29 | Plan daté sur 12 semaines, gel du code le 27 décembre 2026, livraison le 10 janvier 2027 | À valider (date de l'échéance, examens) | Section 13 |
| 30 | P1 est un seul étudiant : relecteurs d'un autre rôle ; `audit-service` et `notification-service` transférables à P5 en cas de retard | À valider | Section 13 |

## 15. Fiche d'intégration par service

Cette fiche répond à la section 6 du guide DevOps pour les huit composants. Les noms de variables sont des propositions que le responsable de chaque service confirme avant l'intégration ; les valeurs numériques sont des valeurs de départ.

| Service | Port | Sondes | Base | Compte RabbitMQ | Dépend de |
| --- | --- | --- | --- | --- | --- |
| `api-gateway` | 8080 | Actuator (liveness, readiness) | aucune | aucun | Services en HTTP, clés publiques JWT montées en fichiers |
| `auth-service` | 8084 | Actuator (liveness, readiness) | `auth_db` | `svc-auth` (publie `user.created`, `user.status_changed`) | PostgreSQL, RabbitMQ |
| `customer-service` | 8083 | Actuator (liveness, readiness) | `customer_db` | `svc-customer` (consomme `customer-profile.q`, publie `customer.created`, `customer.updated`) | PostgreSQL, RabbitMQ |
| `transaction-service` | 8081 | Actuator (liveness, readiness) | `transaction_db` | `svc-transaction` (consomme `transaction-review.q`, publie `transaction.failed`) | PostgreSQL, `customer-service` et `risk-management-service` en HTTP, RabbitMQ |
| `risk-management-service` | 8082 | Actuator (liveness, readiness) | `risk_db` | `svc-risk` (publie `transaction.evaluated`, `transaction.blocked`, `transaction.review`, `review.completed`, `rules.changed`) | PostgreSQL, `ml-service` en HTTP, RabbitMQ |
| `audit-service` | 8085 | Actuator (liveness, readiness) | `audit_db` | `svc-audit` (consomme `audit.q`) | PostgreSQL, RabbitMQ |
| `notification-service` | 8086 | Actuator (liveness, readiness) | `notification_db` | `svc-notification` (consomme `notification.q`) | PostgreSQL, RabbitMQ |
| `ml-service` | 8000 | `/health`, `/ready`, `/metrics` | aucune | aucun | Modèle chargé depuis l'artefact enregistré dans MLflow |

Pour Spring Boot, les sondes sont `/actuator/health/liveness` et `/actuator/health/readiness`. La readiness de chaque service teste sa base PostgreSQL ; celle de la Gateway vérifie que les clés publiques JWT sont chargées. La readiness de `transaction-service` ne teste ni `customer-service` ni `risk-management-service`, et celle de `risk-management-service` ne teste pas `ml-service`, puisque les replis existent ; celle de `ml-service` vérifie que le modèle est chargé. La liveness ne teste jamais de dépendance externe.

| Service | Variables proposées (ConfigMap) | Secrets |
| --- | --- | --- |
| `api-gateway` | `AUTH_URL`, `TRANSACTION_URL`, `RISK_URL`, `CUSTOMER_URL`, `AUDIT_URL`, `NOTIFICATION_URL`, `JWT_PUBLIC_KEYS_DIR`, `ROUTE_TIMEOUT_MS` (4000), `ALLOWED_ORIGINS`, `RATE_LIMIT_SYSTEM_PER_MIN`, `RATE_LIMIT_USER_PER_MIN`, `RATE_LIMIT_LOGIN_PER_MIN` (5) | aucun (clés publiques montées en fichiers) |
| `auth-service` | `ACCESS_TOKEN_TTL_MINUTES` (15), `REFRESH_TOKEN_TTL_HOURS` (8), `LOGIN_MAX_FAILURES` (5), `LOGIN_LOCK_MINUTES` (15), `JWT_ACTIVE_KID`, `DB_URL`, `DB_USER`, `RABBIT_HOST`, `RABBIT_USER` | `JWT_PRIVATE_KEY_PATH` (clé montée), `BOOTSTRAP_SYSTEM_PASSWORD`, `BOOTSTRAP_ANALYST_PASSWORD`, `BOOTSTRAP_ADMIN_PASSWORD`, `DB_PASSWORD`, `RABBIT_PASSWORD` |
| `customer-service` | `PROCESSED_EVENTS_RETENTION_DAYS` (30), `DB_URL`, `DB_USER`, `RABBIT_HOST`, `RABBIT_USER` | `DB_PASSWORD`, `RABBIT_PASSWORD` |
| `transaction-service` | `RISK_URL`, `CUSTOMER_URL`, `RISK_TIMEOUT_MS` (1800), `CUSTOMER_TIMEOUT_MS` (300), `CUSTOMER_CACHE_TTL_SECONDS` (300), `RECOVERY_AFTER_SECONDS` (120), `RECOVERY_MAX_ATTEMPTS` (5), `MAX_IN_FLIGHT` (100), `IDEMPOTENCY_TTL_HOURS` (48), `RETENTION_DAYS` (90), `OUTBOX_RETENTION_DAYS` (7), `DB_URL`, `DB_USER`, `RABBIT_HOST`, `RABBIT_USER` | `DB_PASSWORD`, `RABBIT_PASSWORD` |
| `risk-management-service` | `ML_URL`, `ML_TIMEOUT_MS` (500), `ML_MAX_CONCURRENT` (50), `MAX_IN_FLIGHT` (100), `RULES_CACHE_TTL_SECONDS` (10), `OUTBOX_POLL_MS` (500), `OUTBOX_RETENTION_DAYS` (7), `COMMENT_MAX_LENGTH` (1000), `DB_URL`, `DB_USER`, `RABBIT_HOST`, `RABBIT_USER` | `DB_PASSWORD`, `RABBIT_PASSWORD` |
| `audit-service` | `DB_URL`, `DB_USER` (rôle limité à `INSERT` et `SELECT`), `DB_MIGRATION_USER` (propriétaire, utilisé par Flyway), `RABBIT_HOST`, `RABBIT_USER` | `DB_PASSWORD`, `DB_MIGRATION_PASSWORD`, `RABBIT_PASSWORD` |
| `notification-service` | `NOTIFY_MAX_ATTEMPTS` (3), `MAIL_HOST` (optionnel, MailHog), `DB_URL`, `DB_USER`, `RABBIT_HOST`, `RABBIT_USER` | `DB_PASSWORD`, `RABBIT_PASSWORD` |
| `ml-service` | `MLFLOW_TRACKING_URI`, `MODEL_NAME`, `MODEL_STAGE` | aucun si MLflow n'exige pas d'authentification |

Commande de build et de test : `./mvnw -pl <module> -am clean verify` pour les modules Java, `pytest` pour `ml-service`, à confirmer par les responsables. Les migrations Flyway tournent au démarrage du service propriétaire de la base. Les ressources de départ sont des estimations à corriger par les tests de charge.

**Définition de « prêt pour l'intégration DevOps ».** Un service est prêt quand il a un responsable confirmé, une commande de build et de test, la liste de ses variables, son port, ses sondes, ses dépendances, son approche de migration, son contrat d'API ou d'événements et son comportement en cas de panne. Ce qui n'existe pas encore est marqué « en attente » par son responsable, jamais inventé.

## 16. Priorités, stratégie de tests et cibles de performance

La conception contient beaucoup de règles. Elles sont classées pour que l'équipe sache quoi livrer d'abord. Une règle différée est consignée dans la section 19, jamais abandonnée en silence.

| Priorité | Contenu | Livré aux jalons |
| --- | --- | --- |
| Indispensable, socle | Sécurité JWT RS256 et rôles ; chaîne complète Gateway, transaction, risque, ML ; repli `REVIEW` ; vérification du client et motif `CUSTOMER_UNVERIFIED` ; lecture du statut par `SYSTEM` ; simulateur, seed des clients et jeu de test | J1 et J2 |
| Indispensable, garanties | Idempotence à trois états ; outbox et livraison des événements ; audit append-only ; reprise des `RECEIVED` et état `FAILED` avec son événement ; sondes ; migrations rétro-compatibles et sauvegarde testée ; tests des garanties (idempotence concurrente, outbox, doublons, course sur les cas de revue) ; endpoint de visualisation ; règles d'alerte du sujet ; délestage sous surcharge ; pipeline avec SonarQube et retour arrière automatique | J3 à J5 |
| Souhaitable | Pentest manuel et scan ZAP en CI ; rotation de clé répétée ; tableaux de bord détaillés ; politiques de nouvelle tentative plus riches ; administration avancée des règles ; chaînage par hachage des lignes d'audit | J4 et J5 |
| Optionnel | Canal email des notifications ; liste de révocation des `jti` ; données de démonstration étendues ; documentation d'API enrichie | Si le temps le permet |

La ligne de coupe en cas de retard est décrite en section 13.

### Stratégie de tests

| Niveau | Outil | Ce qu'on prouve | Responsable |
| --- | --- | --- | --- |
| Unitaire (domaine) | JUnit 5, AssertJ | `DecisionEngine` : table de vérité complète (égalités aux seuils, prédiction absente ou invalide, incertitude haute avec probabilité haute, client non vérifié avec chaque issue) ; niveau de risque d'un client | P1 |
| Sécurité par rôle | `@WebMvcTest`, Spring Security Test | Un test paramétré parcourt la matrice de la section 18 : chaque endpoint × chaque rôle donne `200`, `401` ou `403` comme prévu ; JWT expiré, signé avec une mauvaise clé, `alg=none` ou `kid` inconnu refusés | P1 |
| Intégration | Testcontainers (PostgreSQL, RabbitMQ) | 20 threads avec la même clé : une seule transaction et 20 réponses identiques ; relais arrêté après le commit : l'événement part au redémarrage ; message livré deux fois : un seul effet ; deux analystes sur le même cas : un `409` ; 100 événements parallèles : compteur client exact ; un test par clé de routage | P1 |
| Contrat | WireMock généré depuis l'OpenAPI de `ml-service`, puis `docker-compose` avec le vrai service | Le client lit la réponse ; une réponse hors bornes déclenche le repli ; un changement de contrat casse la CI | P1 et P3 |
| Pannes applicatives | WireMock (délai, `500`, corps invalide), services arrêtés | `ml-service` arrêté : `REVIEW` / `FALLBACK`, ouverture puis fermeture du circuit ; `customer-service` arrêté : `REVIEW` / `CUSTOMER_UNVERIFIED` pour les approbations | P1 |
| Visualisation | Test de contrat | Le JSON servi respecte `visualization.schema.json` ; `503` si `ml-service` est arrêté ; aucun identifiant de client dans les points | P1 et P3 |
| Règles d'alerte | `promtool check rules`, `promtool test rules` | Chaque alerte du sujet se déclenche sur des séries de test et reste muette sur des séries normales | P5 |
| Surcharge | k6, phase Overload | Au-delà de la capacité : refus `503` ou `429` rapides, latence des requêtes acceptées bornée, aucun crash, retour à la normale | P4 |
| Pipeline | Exécution sur une branche de test | Un déploiement volontairement défectueux est annulé automatiquement par `rollout undo` | P4 |
| Données exposées | `@WebMvcTest` | Aucune réponse JSON d'un endpoint de lecture ne contient la clé `features` | P1 |
| Statut du client | Tests d'intégration | `CLOSED` ou inconnu : `422` sans écriture ; `SUSPENDED` : `REVIEW` avec le motif `CUSTOMER_UNVERIFIED` ; client absent du cache et `customer-service` arrêté : même résultat | P1 |
| Migrations | Testcontainers, `flyway validate` | La CI applique les migrations sur un dump du schéma précédent et lance les tests de la version précédente contre le nouveau schéma ; une migration modifiée après fusion est refusée | P1 |
| Rotation de clé | Tests d'intégration | Un jeton signé avec l'ancienne clé est accepté pendant la coexistence, refusé après son retrait ; un `kid` inconnu est refusé | P1 |
| Sauvegarde et restauration | `pg_dump`, `pg_restore` | Restauration de `audit_db` et de `risk_db` dans une base vide, avec comparaison du nombre de lignes | P4 avec P1 |
| Bout en bout | Simulateur (section 17) sur le `docker-compose` | Une vingtaine de transactions connues rejouées : décision attendue pour chacune, repli compris | P1 et P4 |
| Charge et pannes d'infrastructure | k6 (Normal, High, Overload, Recovery), arrêt volontaire de pods | Les cibles ci-dessous, la récupération après l'arrêt d'un pod | P4 |

Couverture visée : au moins 80 % des lignes des paquetages `domain` et `application`. Cet objectif guide l'effort, il ne remplace pas les preuves d'acceptation listées dans les sections 4, 12 et 17.

### Tests de sécurité dynamiques (pentest de sa propre API)

Le tableau OWASP de la section 12 dit ce que le backend est censé faire ; ces tests vérifient qu'il le fait. Ils se pratiquent uniquement sur son propre environnement (`docker-compose` local ou cluster de test), avec des données de test, jamais sur un système appartenant à un tiers.

**Outils.** OWASP ZAP (scan de référence et scan actif, alimenté par l'OpenAPI de la section 18 et par un compte par rôle), Burp Suite Community pour les essais manuels, `jwt_tool` pour fabriquer des jetons hostiles, WireMock pour jouer un faux `ml-service` malveillant.

| Risque OWASP | Essai à réaliser | Résultat attendu |
| --- | --- | --- |
| API1 et API5 | Appeler chaque endpoint avec chaque rôle, sans jeton et avec un jeton expiré (ZAP avec un contexte d'authentification par rôle) | `401` ou `403` conformes à la section 18 |
| API2 | JWT avec `alg=none`, HS256 signé avec la clé publique (confusion d'algorithme), `kid` inconnu ou contenant `../`, mauvais `aud` | Tous refusés avec `401` |
| API2 | 6 tentatives de connexion avec un mauvais mot de passe, puis comparaison des réponses et des temps pour un email inconnu et un email connu | Verrouillage ou `429`, réponses identiques |
| API3 | Ajouter `role`, `status`, `id` dans un corps de requête | Refus `400` (propriété inconnue) |
| API4 | Corps de 10 Mo, `size=100000`, 10 000 features, rafale de requêtes | `413`, plafonnement, `400`, `429` |
| API6 | `ANALYST` qui modifie les règles ; analyste non assigné qui clôt un cas ; double clôture | `403`, `403`, `409` |
| API8 | `/actuator/env`, `/internal/risk/assess` appelés via la Gateway ; origine CORS non autorisée ; erreur provoquée | `404`, refus CORS, aucune stack trace |
| API10 | Faux ML qui renvoie une probabilité de 7, `NaN` ou -1 | Repli `REVIEW` / `FALLBACK` |
| Injection | Caractères spéciaux dans `customerId` et dans le commentaire d'un analyste (SQL, HTML, script) | Requêtes paramétrées, aucune exécution, aucun script rendu par le dashboard (à vérifier avec P5) |

**Livrable.** Un rapport ZAP archivé, avec chaque constat classé par gravité et suivi d'une correction ou d'un risque accepté justifié dans la section 19. Critère de livraison : aucun constat de gravité haute non traité. P1 réalise les essais, P4 branche le scan de référence ZAP dans la CI.

### Cibles de performance

Elles sont mesurées, pas devinées. Les indicateurs sont : latence p50 et p95 de `POST /transactions/evaluate`, débit soutenu, taux d'erreur, et temps de récupération après l'arrêt d'un pod. Une première mesure à vide fixe les seuils d'acceptation, ensuite notés avant chaque scénario k6. Chaque résultat consigne la machine ou le cluster utilisé, le jeu de données, la durée et le profil de charge, pour que l'on puisse l'interpréter honnêtement.

Avant cette première mesure, l'équipe travaille avec des valeurs provisoires, des hypothèses à remplacer et non des engagements : p95 de `evaluate` sous 300 ms et p99 sous 800 ms au régime normal, moins de 0,1 % d'erreurs `5xx`, aucune décision `FALLBACK` hors panne du ML, retour à un fonctionnement normal en moins de 30 s après l'arrêt d'un pod.

## 17. Simulateur de transactions et jeux de données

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

```
export SIM_USER=...  SIM_PASSWORD=...          # compte SYSTEM
export SEED_USER=... SEED_PASSWORD=...         # compte ADMIN
python seed_customers.py --count 1000
python prepare_sample.py --input test.csv --exclude Time --n-legit 2000 --n-fraud 200
python simulator.py --dry-run                  # affiche 3 requêtes sans rien envoyer
python simulator.py --scenario demo
```

Déroulé du scénario `demo` : 30 s de trafic normal, 20 s de pic de fraude, 30 s pendant lesquelles on arrête `ml-service` (le script l'indique ; les décisions passent en `REVIEW` / `FALLBACK`), puis 30 s après sa relance (le circuit breaker se referme et le taux de repli retombe à zéro). Pendant ce temps, un analyste clôt un cas dans le dashboard, et le système de paiement relit la décision finale par `GET /transactions/{id}`.

Preuves d'acceptation : le rapport montre 100 % de rejeux avec une décision identique ; les fraudes manquées, bloquées et envoyées en revue sont comptées séparément ; pendant la panne, le taux de repli approche 100 % et aucune requête ne reçoit d'erreur `5xx`.

Le scénario `demo` ne couvre que le backend. La démonstration de 5 minutes de tout le projet est décrite en section 20.

**Limites.** Le simulateur ne remplace pas k6 pour la charge (connexions persistantes par thread, mais un seul processus). Il n'a qu'un compte `SYSTEM`, donc il ne teste pas plusieurs systèmes de paiement. Les données qu'il rejoue sont réelles, mais le trafic est simulé.

## 18. Référence des API

Cette section liste tous les endpoints exposés ou internes. Elle est la référence de P5 pour le dashboard et de la CI pour le test des rôles de la section 16.

### Conventions

- Toutes les routes passent par la Gateway (port 8080, Ingress) sous le préfixe `/api/v1`, sauf les endpoints internes.
- Les corps de requête et de réponse REST sont en `camelCase` ; les événements sont en `snake_case`. Les dates sont en ISO-8601 UTC.
- `Authorization: Bearer <JWT>` partout, sauf sur `login` et `refresh`. La Gateway ajoute `X-Trace-Id` à chaque réponse.
- La clé d'idempotence est le champ `idempotencyKey` du corps de `evaluate`, pas un en-tête.
- Chaque service Spring Boot ajoute à ses réponses l'en-tête `X-Served-By` (nom du pod). Il sert à prouver la répartition de charge de Kubernetes (section 13).
- Aucun endpoint de lecture ne renvoie les `features` brutes. Le détail d'un cas de revue montre le montant, le client, le motif, la probabilité et l'incertitude, ce qui suffit à l'analyste pour trancher.
- Les listes sont paginées : `page` (à partir de 0), `size` (20 par défaut, 100 au plus) ; la réponse contient `content`, `page`, `size` et `totalElements`.
- Les erreurs suivent le format Problem Details (RFC 9457) : `type`, `title`, `status`, `detail`, `traceId`, et pour un `400` une liste `errors` de couples `field` et `message`. Aucune stack trace.

### Endpoints

| Service | Méthode et chemin | Rôles | Réponses principales |
| --- | --- | --- | --- |
| `auth-service` | `POST /api/v1/auth/login` | public | `200`, `400`, `401`, `429` |
| `auth-service` | `POST /api/v1/auth/refresh` | public | `200`, `401` |
| `auth-service` | `POST /api/v1/auth/logout` | JWT valide | `204`, `401` |
| `auth-service` | `POST /api/v1/auth/users` | `ADMIN` | `201`, `400`, `409` |
| `auth-service` | `GET /api/v1/auth/users` | `ADMIN` | `200` |
| `auth-service` | `PATCH /api/v1/auth/users/{id}/status` | `ADMIN` | `200`, `404` |
| `customer-service` | `POST /api/v1/customers` | `ADMIN` | `201`, `400`, `409` |
| `customer-service` | `PUT /api/v1/customers/{customerId}` | `ADMIN` | `200`, `400`, `404` |
| `customer-service` | `GET /api/v1/customers/{customerId}` | `SYSTEM`, `ANALYST`, `ADMIN` | `200`, `404` |
| `customer-service` | `GET /api/v1/customers` | `ANALYST`, `ADMIN` | `200` |
| `customer-service` | `GET /api/v1/customers/{customerId}/risk-profile` | `SYSTEM`, `ANALYST`, `ADMIN` | `200`, `404` |
| `transaction-service` | `POST /api/v1/transactions/evaluate` | `SYSTEM` | `200`, `400`, `401`, `403`, `409`, `422`, `429`, `503` |
| `transaction-service` | `GET /api/v1/transactions/{transactionId}` | `SYSTEM`, `ANALYST`, `ADMIN` | `200`, `404` |
| `transaction-service` | `GET /api/v1/transactions` | `ANALYST`, `ADMIN` | `200` |
| `risk-management-service` | `POST /internal/risk/assess` | interne (JWT `SYSTEM` propagé) | `200`, `400`, `401`, `403` |
| `risk-management-service` | `GET /api/v1/review-cases` | `ANALYST`, `ADMIN` | `200` |
| `risk-management-service` | `GET /api/v1/review-cases/{id}` | `ANALYST`, `ADMIN` | `200`, `404` |
| `risk-management-service` | `POST /api/v1/review-cases/{id}/claim` | `ANALYST` | `200`, `404`, `409` |
| `risk-management-service` | `PUT /api/v1/review-cases/{id}` | `ANALYST` (assigné) | `200`, `400`, `403`, `404`, `409` |
| `risk-management-service` | `GET /api/v1/decision-rules` | `ANALYST`, `ADMIN` | `200` |
| `risk-management-service` | `PUT /api/v1/decision-rules` | `ADMIN` | `200`, `400` |
| `risk-management-service` | `GET /api/v1/ml/visualizations` | `ANALYST`, `ADMIN` | `200`, `503` |
| `risk-management-service` | `GET /api/v1/ml/visualizations/{method}` | `ANALYST`, `ADMIN` | `200`, `404`, `503` |
| `audit-service` | `GET /api/v1/audit` | `ADMIN` | `200` |
| `audit-service` | `GET /api/v1/audit/transactions/{transactionId}` | `ADMIN` | `200` |
| `notification-service` | `GET /api/v1/notifications` | `ANALYST`, `ADMIN` | `200` |
| `notification-service` | `PATCH /api/v1/notifications/{id}/read` | `ANALYST`, `ADMIN` | `200`, `404` |
| `ml-service` | `POST /predict` | interne (`risk-management-service`) | `200`, `422` |
| `ml-service` | `GET /visualizations`, `GET /visualizations/{method}` | interne (`risk-management-service`) | `200`, `404` |
| `ml-service` | `GET /health`, `GET /ready`, `GET /metrics` | interne (Kubernetes, Prometheus) | `200`, `503` pour `/ready` |
| Services Spring Boot | `/actuator/health/liveness`, `/actuator/health/readiness`, `/actuator/prometheus` | interne (Kubernetes, Prometheus) | `200` |

## 19. Limites connues et journal des révisions

### Limites à écrire dans le rapport

- PostgreSQL et RabbitMQ sont en instance unique : la haute disponibilité démontrée porte sur les services applicatifs (section 13).
- Le quota de débit s'applique par réplica de Gateway, sans compteur partagé.
- L'ordre global des événements n'est pas garanti ; les consommateurs n'en dépendent pas.
- Un changement de seuil met jusqu'à 10 s à s'appliquer sur tous les réplicas ; un client suspendu ou clôturé reste considéré comme vérifié pendant 5 minutes au plus (durée du cache d'existence).
- Le compte `SYSTEM` est unique : la plateforme ne distingue pas plusieurs systèmes de paiement.
- Un access token ne se révoque pas avant son expiration (15 minutes) : désactiver un compte coupe les nouveaux jetons, pas ceux déjà émis. Une liste de révocation des `jti` est une amélioration optionnelle.
- Les sauvegardes restent sur le même cluster : elles protègent contre une erreur de données, pas contre la perte du cluster entier.
- La rotation des clés JWT est manuelle, selon la procédure de la section 12.
- Les projections de visualisation sont calculées hors ligne : elles ne se mettent pas à jour en temps réel.
- Les règles d'alerte n'ont été vérifiées que pour leur syntaxe YAML : leurs expressions PromQL restent à tester sur le cluster réel.
- Le plan daté suppose que « 10/01/2027 » désigne le 10 janvier 2027 et ne tient pas compte des examens ni des congés.
- Le simulateur rejoue des données réelles mais le trafic est simulé ; les seuils de décision dépendent de la calibration faite par P2.

### Journal des corrections (version 1 vers version 2)

| # | Correction | Sections |
| --- | --- | --- |
| 1 | `CUSTOMER_UNVERIFIED` appliqué de bout en bout : décision prise par `risk-management-service`, motif ajouté, branche dans l'arbre de décision, cas de revue créé | 4, 7, 8, 9, 14 |
| 2 | Diagramme de séquence refait : appel à `customer-service`, lecture de l'idempotence avant l'écriture, outbox au lieu d'une publication directe | 4 |
| 3 | Idempotence complète : trois états de clé, reprise après 120 s, purge | 4, 8, 12 |
| 4 | `SYSTEM` peut lire le statut et la décision finale de ses transactions | 3, 4, 8, 18 |
| 5 | État `FAILED` ajouté à l'énumération, événement `TransactionFailed` (audit et notification) à la place de l'appel d'Alertmanager vers `notification-service` | 4, 8, 11, 12 |
| 6 | Audit aligné sur le catalogue d'événements (utilisateurs, clients, échecs) | 11, 12 |
| 7 | Références à des documents absents supprimées ; fiche d'intégration étendue aux huit composants | 14, 15, 16 |
| 8 | Matrice d'équipe par rôle, sans effectif supposé | 3, 13 |
| 9 | Simulateur, jeu de test et seed des clients ajoutés avec un propriétaire | 13, 17 |
| 10 | Stratégie de tests ajoutée | 16 |
| 11 | Contrat avec le ML précisé : réponse validée, erreurs 4xx, champ `prediction` informatif, schéma de features | 9, 10 |
| 12 | Sécurité : verrouillage de compte, durées des jetons, liste blanche d'algorithme, appels internes, comptes de départ issus de secrets, correspondance OWASP | 5, 6, 12 |
| 13 | Résilience : budget de temps, bulkhead, arrêt gracieux, cache d'existence des clients | 12, 13 |
| 14 | Concurrence : compteurs de profil atomiques, une seule version de règles active, propagation des seuils | 7, 9, 12 |
| 15 | Observabilité : métriques nommées, alertes proposées | 12 |
| 16 | Rétention et confidentialité : valeurs de départ proposées | 12, 14 |
| 17 | Cohérences mineures : `merchantCategory`, matrice des droits, HPA de `customer-service`, sections 17 et 18 qui manquaient, diagrammes remplaçant les deux placeholders | 0 à 3, 8, 13 |

### Journal des corrections (version 2 vers version 3)

| # | Correction | Sections |
| --- | --- | --- |
| 1 | Diagrammes de cas d'utilisation recalés sur les tableaux : lecture par `SYSTEM` et reprise en section 8, liste des cas de revue pour `ADMIN` en section 9 | 8, 9 |
| 2 | Seuil d'appel lent du circuit breaker abaissé à 300 ms, sous le timeout du ML | 12 |
| 3 | Budget de temps recalculé : timeout du risque ramené à 1,8 s, marge de 1,9 s sous la Gateway | 12, 15 |
| 4 | Une seule source par sujet : tableau des sources, matrice des droits et événements du §9 supprimés, codes de la section 8 remplacés par un renvoi, script `check_doc.py` qui compare les endpoints des services à la section 18 | 1, 3, 8, 9 |
| 5 | Migrations compatibles avec un rolling update, et sauvegardes avec restauration testée | 12, 13 |
| 6 | Procédure de rotation des clés JWT sans coupure, et réponse à la compromission du compte `SYSTEM` | 12 |
| 7 | Section de pentest de sa propre API, avec outils, essais par risque OWASP et critère de livraison | 16 |
| 8 | Statut du client (`ACTIVE`, `SUSPENDED`, `CLOSED`) et son traitement | 4, 7, 8, 12 |
| 9 | `TransactionDto` défini, sans `features` ; règle générale en section 18 | 8, 18 |
| 10 | Priorisation en quatre niveaux, durées indicatives par étape et ligne de coupe | 13, 16 |

### Journal des corrections (version 3 vers version 4)

| # | Correction | Sections |
| --- | --- | --- |
| 1 | Données de visualisation PCA, t-SNE, UMAP : chemin P2, MLflow, `ml-service`, `risk-management-service`, dashboard ; format et endpoints | 5, 9, 10, 18 |
| 2 | Supervision complète : sources Prometheus, neuf tableaux Grafana, mesures des expériences, métrique de performance du modèle | 12 |
| 3 | Six alertes du sujet traduites en règles Prometheus (`monitoring/alert-rules.yml`) | 12 |
| 4 | Comportement défini pour les quatre phases de charge, délestage, et résultat attendu de chaque suppression de pod | 12 |
| 5 | Pipeline CI/CD dans l'ordre du sujet : SonarQube, scans, retour arrière automatique | 13 |
| 6 | Répartition de charge prouvée par l'en-tête `X-Served-By` et le comptage par pod du simulateur | 13, 17, 18 |
| 7 | Simulateur : métriques Prometheus et répartition par pod | 17 |
| 8 | Équipe de cinq étudiants : relecteurs d'un autre rôle, charge de P1 et plan de secours | 13 |
| 9 | Plan daté sur 12 semaines jusqu'au 10 janvier 2027, avec gel du code | 13 |
| 10 | Livrables : dépôt GitHub, plan du README, démonstration de 5 minutes minutée | 20 |
| 11 | Matrice de conformité au sujet avec preuves et vérificateurs, et contrôle automatique des mots-clés | 21 |

### Journal des corrections (version 4 vers version 5)

| # | Correction | Sections |
| --- | --- | --- |
| 1 | Chapitre 22 : catalogue complet des diagrammes UML, avec 32 diagrammes ajoutés (cas d'utilisation global, composants, classes, séquences, états, activités, déploiement) | 22 |
| 2 | La classe `User` porte les champs du verrouillage de compte (`failedLoginCount`, `lockedUntil`) déjà décrits en section 6 | 6 |
| 3 | Export des diagrammes en SVG et PNG avec un index, par un script (`extract_diagrams.py`) | 22 |
| 4 | Contrôle automatique du nombre de diagrammes par famille (`check_doc.py --diagrammes`) | 22 |

## 20. Livrables du projet : dépôt GitHub, README et démonstration de 5 minutes

Le sujet demande trois livrables : un dépôt GitHub, un rapport complet en Markdown (le README) et une démonstration de 5 minutes au plus qui explique toutes les étapes. Cette section dit à quoi ils ressemblent, pour que chaque rôle sache ce qu'il doit y déposer.

### Dépôt GitHub

Un seul dépôt, une seule histoire de commits, des dossiers par rôle :

```
fraud-mlops-platform/
├─ README.md            rapport complet (voir plus bas)
├─ backend/             P1 : modules Maven, contracts/ (OpenAPI et événements), simulator/
├─ ml/                  P2 : jeux de données, notebooks, benchmark, tests statistiques, incertitude, projections
├─ mlops/               P3 : pipeline MLflow, ml-service (FastAPI)
├─ frontend/            P5 : dashboard React
├─ deploy/              P4 : Dockerfiles, manifests Kubernetes, CI/CD, tests de charge k6
├─ monitoring/          P5 : règles d'alerte, tableaux de bord Grafana exportés en JSON
├─ docs/                documents de conception, schémas, captures d'écran des résultats
└─ tools/               check_doc.py
```

Le dépôt doit se lancer depuis un clone propre avec une seule commande documentée (`docker compose up`), et un déploiement Kubernetes avec une seconde. L'étiquette Git `v1.0` est posée au plus tard le 10 janvier 2027.

### README : plan du rapport

Le README est le rapport. Il suit l'ordre du sujet pour que le correcteur retrouve chaque tâche :

1. Résumé, objectif et schéma de l'architecture globale (section 2 de ce document).
2. Démarrage rapide : prérequis, commandes, comptes de démonstration.
3. Une section par tâche du sujet, numérotée de 1 à 11. Chacune contient : ce qui a été fait, le résultat chiffré ou la capture, la commande pour le reproduire, et le rôle qui en est responsable.
4. Résultats synthétiques : tableau du benchmark, résultat des tests statistiques, courbes de charge, temps de récupération.
5. Limites et perspectives (section 19 de ce document).
6. Équipe et rôles (la matrice de la section 13, avec les noms).
7. Annexes : conceptions détaillées dans `docs/`, référence des API (section 18), journal des révisions.

### Démonstration de 5 minutes

Le temps est court : il faut une démonstration préenregistrée, répétée au chronomètre, avec 4 minutes 45 visées pour garder de la marge.

| Temps | Contenu | Montré par | À l'écran |
| --- | --- | --- | --- |
| 0:00 à 0:30 | Contexte et architecture globale | P1 | Schéma de la section 2 |
| 0:30 à 1:15 | Benchmark, preuves statistiques, incertitude, enregistrement dans MLflow | P2 et P3 | Tableau du benchmark, p-values corrigées, interface MLflow avec l'alias `champion` |
| 1:15 à 1:45 | CI/CD : pipeline vert, Quality Gate SonarQube, scans, déploiement | P4 | Exécution GitHub Actions, rapport SonarQube |
| 1:45 à 2:30 | Fonctionnement : le simulateur envoie le trafic, le dashboard affiche les décisions, les projections PCA et UMAP, un analyste clôt un cas de revue | P5 et P1 | Dashboard React |
| 2:30 à 3:30 | Charge : normal, élevée, surcharge, récupération ; alertes qui se déclenchent | P4 et P5 | Grafana : réplicas, latence, erreurs, alerte |
| 3:30 à 4:30 | Pannes : arrêt de `ml-service` (décisions `FALLBACK`), arrêt d'un pod de `transaction-service`, alerte de pod, déploiement défectueux annulé par `rollout undo` | P4 et P1 | Grafana, `kubectl get pods` |
| 4:30 à 4:45 | Conclusion : résultats chiffrés et limites | Tous | Tableau de synthèse |

### Liste de vérification avant livraison (semaine 12)

- Clone propre du dépôt, puis `docker compose up` : tout démarre, les comptes de démonstration fonctionnent.
- Chaque commande du README est exécutée une fois, par un autre étudiant que son auteur.
- `python tools/check_doc.py <conception> --conformite` ne signale aucun mot-clé manquant, et chaque ligne de la section 21 est signée par son vérificateur.
- La démonstration dure moins de 5 minutes, chronométrée.
- L'étiquette `v1.0` est posée et le dépôt est accessible au correcteur.

## 21. Conformité au sujet : preuves et vérificateurs

Cette section relie chaque exigence de l'énoncé à sa preuve et à la personne qui la vérifie. Le vérificateur d'une ligne est toujours un autre rôle que son responsable. Ce document ne décrit que le backend : les exigences des autres rôles (T2, T3, T5, et la plus grande partie de T7 à T11) sont suivies ici mais leur conception doit être écrite par P2, P3, P4 et P5.

### Exigences du sujet

| ID | Exigence | Rôle | Sections | Preuve attendue | Vérificateur |
| --- | --- | --- | --- | --- | --- |
| T1 | Microservices Spring Boot (customer, transaction, authentification, risk-management, notification, audit), API REST, Gateway, communication sécurisée entre services | P1 | 3 à 9, 11, 12, 18 | Les sept services démarrent avec `docker-compose` ; la matrice des rôles passe son test ; les tests d'intégration sont verts | P3 |
| T2 | Benchmark de LogReg, Random Forest, Gradient Boosting ou XGBoost, SVM et MLP avec Accuracy, Precision, Recall, F1, ROC-AUC, PR-AUC, MCC, calibration et temps d'inférence | P2 | Hors de ce document | Tableau comparatif complet dans le README | P3 |
| T3 | Validation statistique : plusieurs graines, Friedman et Wilcoxon, correction de Holm, intervalles de confiance, tailles d'effet | P2 | Hors de ce document | Tableau des p-values corrigées et des intervalles, scripts rejouables | P3 |
| T4 | Incertitude intégrée à la décision, transfert vers la revue humaine | P2 pour le calcul, P1 pour la décision | 9, 10 | Un cas `REVIEW` avec le motif `HIGH_UNCERTAINTY` dans la démonstration ; test de la table de vérité | P3 |
| T5 | MLflow et pipeline reproductible : Training, Evaluation, Statistical Validation, Model Registry, Deployment | P3 | 10 | Run MLflow avec paramètres, métriques, artefacts et version ; pipeline rejouable de bout en bout | P2 |
| T6 | FastAPI renvoyant prédiction, probabilité, incertitude et version, intégré à `risk-management-service` | P3 pour le service, P1 pour le client | 9, 10, 18 | Test de contrat vert ; chaque décision porte `modelVersion` | P2 |
| T7 | Visualisation PCA, t-SNE, UMAP dans le dashboard React | P2, P3, P1 et P5 | 10, 12, 18 | Écran du dashboard avec les trois projections ; test du schéma | P4 |
| T8 | Docker et Kubernetes (liste détaillée plus bas) | P4 | 13, 15 | `kubectl get` montrant réplicas, HPA et Ingress ; rolling update puis retour arrière montrés | P1 |
| T9 | Expériences de charge, de surcharge et de haute disponibilité, suppression de pods | P4 | 12, 16, 17 | Rapports k6 des quatre phases, captures Grafana, tableau des suppressions de pods | P5 |
| T10 | Supervision Prometheus et Grafana, alertes à seuils | P5 avec P4 | 12 | Neuf tableaux de bord exportés, `alert-rules.yml`, alertes déclenchées pendant la démonstration | P1 |
| T11 | CI/CD et DevSecOps, déploiement et retour arrière automatiques | P4 | 13, 16 | Pipeline vert avec Quality Gate SonarQube et scans ; un retour arrière automatique démontré | P1 |
| L1 | Dépôt GitHub | Tous | 20 | Dépôt accessible, étiquette `v1.0` | P4 |
| L2 | Rapport complet en Markdown (README) | Tous | 20 | README suivant le plan de la section 20 | P2 |
| L3 | Démonstration de 5 minutes au plus | Tous | 20 | Enregistrement chronométré | P5 |
| L4 | Échéance du 10 janvier 2027 | Tous | 13 | Étiquette `v1.0` posée au plus tard ce jour-là | P3 |
| L5 | Équipe de cinq étudiants | Tous | 13 | Cinq noms dans `CODEOWNERS`, un par rôle | Équipe |

### Listes détaillées de l'énoncé

| Liste du sujet | Éléments | Où c'est traité |
| --- | --- | --- |
| Kubernetes (tâche 8) | Deployments et Services, Ingress, plusieurs réplicas, répartition de charge, ConfigMaps et Secrets, health checks, sondes liveness et readiness, limites de ressources, HPA, rolling update et retour arrière | Section 13 (objets, configuration, pipeline) et section 15 |
| Expériences (tâche 9) | Phases Normal, High, Overload, Recovery ; débit, latence, taux d'erreur, CPU et mémoire, nombre de réplicas, temps de scaling, temps de récupération ; suppression de pods | Section 12 (comportement en surcharge, mesures, pannes), sections 16 et 17 |
| Collecte Prometheus (tâche 10) | Nœuds et pods, Spring Boot, FastAPI, bases de données, CPU, mémoire et réseau, débit, latence, erreurs HTTP, réplicas, activité du HPA, temps d'inférence | Section 12, « Collecte par Prometheus » |
| Tableaux Grafana (tâche 10) | Santé du système, performance des microservices, cluster Kubernetes, charge et scalabilité, haute disponibilité, inférence ML, performance du modèle, incertitude, erreurs et alertes | Section 12, « Tableaux de bord Grafana demandés » |
| Alertes (tâche 10) | CPU au-dessus de 80 %, réponse au-dessus de 2 s, erreurs au-dessus de 5 %, incertitude élevée, défaillance de pod, service indisponible | Section 12, « Alertes exigées par le sujet », et `monitoring/alert-rules.yml` |
| Pipeline (tâche 11) | Git, Build, Tests, SonarQube, Security Scan, Docker, Kubernetes, Integration Tests, déploiement et retour arrière automatiques | Section 13, « Pipeline CI/CD et DevSecOps » |
| Livrables | GitHub, README en Markdown, démonstration de 5 minutes | Section 20 |

### Comment la conformité est vérifiée

1. **Contrôle automatique des mots-clés.** `python tools/check_doc.py <conception> --conformite` vérifie, pour chaque exigence que ce document traite, que les sections citées contiennent bien les mots-clés attendus (par exemple `SonarQube`, `HPA`, `UMAP`, `rollout undo`). Il détecte une exigence oubliée ; il ne juge pas la qualité de la réponse.
2. **Contrôle croisé par les vérificateurs.** Avant le jalon J7, le vérificateur de chaque ligne du premier tableau exécute la preuve attendue et signe la ligne (case cochée dans le suivi du projet).
3. **Répétition finale.** La liste de vérification de la section 20, exécutée par une personne qui n'a pas écrit le code, en semaine 12.

## 22. Modélisation UML complète : catalogue des diagrammes

Ce chapitre rassemble tous les diagrammes dont une équipe a besoin pour comprendre, programmer et défendre le backend. Les diagrammes déjà présents dans les sections 2 à 12 ne sont pas recopiés : ils sont référencés. Les diagrammes qui manquaient sont ici. Chaque diagramme porte un identifiant (`UC-01`, `SQ-03`…) que le rapport et la démonstration peuvent citer.

### Où trouver chaque type de diagramme

| Type | Ce qu'il montre | Déjà dans les sections | Ajouté dans ce chapitre |
| --- | --- | --- | --- |
| Cas d'utilisation | Qui peut faire quoi | 5, 6, 7, 8, 9, 10, 11 (un par service) | UC-01, global |
| Composants et architecture | Les blocs et leurs liens | Début du document (rôles), 2 (architecture globale) | CP-01 à CP-06 : modules, couches, topologie RabbitMQ, supervision, frontières de confiance, chemin des visualisations |
| Classes | La structure du code et du domaine | 5, 6, 7, 8, 9, 10, 11 (un par service) | CL-01 à CL-03 : domaine global, événements, bibliothèques communes |
| Séquence | Les échanges dans le temps | 4 (évaluation d'une transaction) | SQ-01 à SQ-09 |
| États | Le cycle de vie d'un objet | 4 (transaction) | ST-01 à ST-08 |
| Activité | L'enchaînement des décisions d'un algorithme | 9 (règle de décision) | AC-01 à AC-03 |
| Déploiement | Où tourne chaque élément | Aucun | DP-01 et DP-02 : Kubernetes et pipeline CI/CD |
| Entité-relation | Les tables et leurs liens | 12 (modèle de données global) | Aucun |

Le dossier `diagrams/` du dépôt contient chaque diagramme en SVG et en PNG, avec un fichier `INDEX.md` qui les liste. Il est généré, jamais modifié à la main : `python tools/extract_diagrams.py <conception> diagrams/`. GitHub affiche directement les diagrammes Mermaid de ce document ; les images servent aux diapositives et au rapport imprimé.

Contrôle automatique : le nombre de diagrammes par famille Mermaid doit rester celui de ce tableau (`python tools/check_doc.py <conception> --diagrammes`).

| Famille Mermaid | Nombre |
| --- | --- |
| `flowchart` (cas d'utilisation, composants, activité, déploiement) | 23 |
| `classDiagram` | 11 |
| `sequenceDiagram` | 10 |
| `stateDiagram-v2` | 9 |
| `erDiagram` | 1 |

### 22.1 Cas d'utilisation global

**UC-01. Cas d'utilisation de la plateforme, vus par les trois acteurs**

```mermaid
flowchart LR
    SYS(["Système de paiement<br/>rôle SYSTEM"])
    ANA(["Analyste<br/>rôle ANALYST"])
    ADM(["Administrateur<br/>rôle ADMIN"])
    subgraph PLAT["Plateforme antifraude (backend)"]
        U0(["S'authentifier"])
        subgraph S1["Décision"]
            U1(["Soumettre une transaction à évaluer"])
            U2(["Consulter le statut et la décision finale d'une transaction"])
            U3(["Lire les projections PCA, t-SNE, UMAP"])
        end
        subgraph S2["Revue humaine"]
            U4(["Lister et consulter les cas de revue"])
            U5(["Prendre en charge un cas"])
            U6(["Clore un cas avec une décision finale"])
            U7(["Consulter les notifications"])
        end
        subgraph S3["Règles et administration"]
            U13(["Consulter les règles de décision"])
            U10(["Modifier les seuils de décision"])
            U8(["Gérer les utilisateurs"])
            U9(["Gérer les clients et leur statut"])
            U11(["Consulter le journal d'audit"])
        end
        U12(["Consulter un client et son profil de risque"])
    end
    SYS --- U0
    SYS --- U1
    SYS --- U2
    SYS --- U12
    ANA --- U0
    ANA --- U2
    ANA --- U3
    ANA --- U4
    ANA --- U5
    ANA --- U6
    ANA --- U7
    ANA --- U12
    ANA --- U13
    ADM --- U0
    ADM --- U2
    ADM --- U3
    ADM --- U4
    ADM --- U7
    ADM --- U8
    ADM --- U9
    ADM --- U10
    ADM --- U11
    ADM --- U12
    ADM --- U13
```

Lecture : les trois acteurs correspondent aux trois rôles du JWT. Seul `ANALYST` prend en charge et clôt un cas, seul `ADMIN` modifie les seuils et gère utilisateurs et clients : c'est la séparation des tâches de la section 12. Ce diagramme est la version lisible de la référence d'API de la section 18, qui reste la source des droits.

### 22.2 Composants, architecture et flux

**CP-01. Modules Maven et bibliothèques communes**

```mermaid
flowchart TB
    PARENT["pom.xml parent<br/>versions centralisées"]
    COMMON["fraud-common<br/>enveloppe d'événement, constantes d'en-têtes, format d'erreur"]
    WEB["fraud-common-web<br/>filtre X-Trace-Id, en-tête X-Served-By, gestionnaire d'erreurs"]
    subgraph MVC["Services Spring MVC"]
        AUTH["auth-service"]
        CUS["customer-service"]
        TX["transaction-service"]
        RISK["risk-management-service"]
        AUD["audit-service"]
        NOT["notification-service"]
    end
    GW["api-gateway<br/>Spring Cloud Gateway, réactif"]
    PARENT --> COMMON
    PARENT --> WEB
    COMMON --> WEB
    WEB --> AUTH
    WEB --> CUS
    WEB --> TX
    WEB --> RISK
    WEB --> AUD
    WEB --> NOT
    COMMON --> GW
```

Lecture : un seul module est partagé par tous, et il ne contient jamais d'entités (décision d'architecture n°1). La Gateway est réactive : elle n'utilise que `fraud-common`, les filtres de `fraud-common-web` étant des filtres de servlet.

**CP-02. Couches d'un service (architecture hexagonale légère)**

```mermaid
flowchart LR
    subgraph SVC["Un service"]
        API["api<br/>controllers, DTO, validation"]
        APP["application<br/>cas d'utilisation, transactions"]
        DOM["domain<br/>entités, règles, ports<br/>sans dépendance Spring"]
        INF["infrastructure<br/>JPA, RabbitMQ, clients HTTP"]
    end
    API --> APP
    APP --> DOM
    INF -. implémente les ports du domaine .-> DOM
```

Lecture : les dépendances pointent vers le domaine, jamais l'inverse. C'est ce qui permet de tester `DecisionEngine` sans Spring ni base de données.

**CP-03. Topologie RabbitMQ : exchange, files, liaisons et file de messages morts**

```mermaid
flowchart LR
    subgraph PROD["Producteurs, via l'outbox"]
        PA["auth-service"]
        PC["customer-service"]
        PR["risk-management-service"]
        PT["transaction-service"]
    end
    EX{{"exchange fraud.events<br/>type topic"}}
    subgraph FILES["Files durables"]
        QA["audit.q"]
        QC["customer-profile.q"]
        QN["notification.q"]
        QT["transaction-review.q"]
    end
    DLX{{"exchange fraud.events.dlx"}}
    DLQ["fraud.events.dlq"]
    subgraph CONS["Consommateurs"]
        CA["audit-service"]
        CC["customer-service"]
        CN["notification-service"]
        CT["transaction-service"]
    end
    PA -- "user.created, user.status_changed" --> EX
    PC -- "customer.created, customer.updated" --> EX
    PR -- "transaction.evaluated, transaction.blocked, transaction.review, review.completed, rules.changed" --> EX
    PT -- "transaction.failed" --> EX
    EX -- "user.#, customer.#, transaction.evaluated, transaction.failed, review.completed, rules.changed" --> QA
    EX -- "transaction.evaluated" --> QC
    EX -- "transaction.blocked, transaction.review, transaction.failed" --> QN
    EX -- "review.completed" --> QT
    QA --> CA
    QC --> CC
    QN --> CN
    QT --> CT
    QA -. "échec après les essais" .-> DLX
    QC -. "échec" .-> DLX
    QN -. "échec" .-> DLX
    QT -. "échec" .-> DLX
    DLX --> DLQ
```

Lecture : chaque consommateur a sa file, donc un consommateur lent n'en gêne pas un autre. Le catalogue de la section 12 reste la source des clés de routage.

**CP-04. Architecture de supervision**

```mermaid
flowchart LR
    subgraph APPS["Applications du namespace fraud"]
        SPR["Services Spring Boot<br/>/actuator/prometheus"]
        FAS["ml-service<br/>/metrics"]
        SIM["Simulateur<br/>/metrics, option --metrics-port"]
    end
    subgraph INFRA["Infrastructure"]
        NODE["node-exporter"]
        KSM["kube-state-metrics"]
        CAD["cAdvisor, via le kubelet"]
        PGE["postgres_exporter"]
        RMQ["rabbitmq_prometheus"]
    end
    PROM["Prometheus<br/>collecte, stockage, règles"]
    RULES["monitoring/alert-rules.yml"]
    AM["Alertmanager"]
    GRA["Grafana<br/>neuf tableaux de bord"]
    OPS(["Équipe<br/>e-mail ou webhook"])
    PROM -- "scrape" --> SPR
    PROM -- "scrape" --> FAS
    PROM -- "scrape" --> SIM
    PROM -- "scrape" --> NODE
    PROM -- "scrape" --> KSM
    PROM -- "scrape" --> CAD
    PROM -- "scrape" --> PGE
    PROM -- "scrape" --> RMQ
    RULES --> PROM
    PROM -- "alertes déclenchées" --> AM
    AM --> OPS
    GRA -- "requêtes PromQL" --> PROM
```

**CP-05. Frontières de confiance et authentification**

```mermaid
flowchart LR
    EXT(["Client externe<br/>dashboard ou système de paiement"])
    KEYS["Clés publiques JWT<br/>fichiers montés, un par kid"]
    subgraph Z1["Zone exposée"]
        ING["Ingress, HTTPS"]
        GW["api-gateway<br/>JWT RS256, rôle, quota de débit"]
    end
    subgraph Z2["Zone interne, NetworkPolicy"]
        SVC["Services Spring Boot<br/>revérifient le JWT, @PreAuthorize"]
        AUTH["auth-service<br/>seul détenteur de la clé privée"]
        ML["ml-service<br/>joignable par risk-management-service seul"]
        DB[("PostgreSQL<br/>un rôle de base par service")]
        MQ{{"RabbitMQ<br/>un compte par service"}}
    end
    EXT -- "HTTPS" --> ING
    ING --> GW
    GW -- "JWT transmis tel quel" --> SVC
    GW -- "login, refresh" --> AUTH
    KEYS -.-> GW
    KEYS -.-> SVC
    SVC -- "appel interne, JWT SYSTEM propagé" --> SVC
    SVC -- "risk-management-service seul" --> ML
    SVC --> DB
    SVC --> MQ
```

Lecture : le JWT est vérifié à deux endroits, la Gateway et chaque service. `ml-service` n'a pas d'authentification propre : seule la NetworkPolicy le protège, ce qui est écrit comme limite en section 12.

**CP-06. Chemin des données de visualisation**

```mermaid
flowchart LR
    P2["P2 calcule PCA, t-SNE, UMAP<br/>sur un échantillon du jeu de test"]
    MLF["MLflow<br/>artefacts viz/pca.json, viz/tsne.json, viz/umap.json"]
    ML["ml-service<br/>charge au démarrage, sert en lecture seule"]
    R["risk-management-service<br/>relais, 503 si ml-service est arrêté"]
    GW["api-gateway<br/>/api/v1/ml/**, ANALYST et ADMIN"]
    UI["Dashboard React, P5<br/>nuage de points par classe, issue, incertitude"]
    P2 -- "enregistre dans le run du modèle" --> MLF
    MLF -- "chargement avec le modèle" --> ML
    ML -- "GET /visualizations/method" --> R
    R --> GW
    GW --> UI
```

### 22.3 Classes

**CL-01. Modèle de domaine global, par service**

```mermaid
classDiagram
    direction LR
    namespace auth_service {
        class User {
            -String email
            -Role role
            -boolean active
            -int failedLoginCount
            -Instant lockedUntil
        }
        class RefreshToken {
            -String tokenHash
            -String familyId
            -Instant expiresAt
            -boolean revoked
        }
    }
    namespace customer_service {
        class Customer {
            -String customerId
            -String fullName
            -Segment segment
            -CustomerStatus status
        }
        class CustomerRiskProfile {
            -RiskLevel riskLevel
            -int transactionCount
            -int alertCount
        }
    }
    namespace transaction_service {
        class Transaction {
            -String transactionId
            -String customerId
            -BigDecimal amount
            -boolean customerVerified
            -TransactionStatus status
            -String decision
            -String finalDecision
        }
        class IdempotencyRecord {
            -String idempotencyKey
            -String requestHash
            -IdempotencyState state
        }
    }
    namespace risk_management_service {
        class RiskDecision {
            -String transactionId
            -Decision decision
            -Double fraudProbability
            -Double uncertainty
            -DecisionReason reason
            -int rulesVersion
        }
        class ReviewCase {
            -String transactionId
            -CaseStatus status
            -String assignedAnalyst
            -FinalDecision finalDecision
        }
        class DecisionRules {
            -int version
            -double probabilityThreshold
            -double uncertaintyThreshold
            -boolean active
        }
    }
    namespace audit_service {
        class AuditEntry {
            -String eventId
            -AuditAction action
            -String transactionId
        }
    }
    namespace notification_service {
        class Notification {
            -String eventId
            -NotificationType type
            -DeliveryStatus status
            -boolean read
        }
    }
    RefreshToken "*" --> "1" User : appartient à
    Customer "1" --> "1" CustomerRiskProfile : possède
    Transaction "1" --> "1" IdempotencyRecord : protégée par
    Transaction ..> Customer : customerId, référence logique
    RiskDecision ..> Transaction : transactionId, référence logique
    ReviewCase ..> RiskDecision : ouvert si REVIEW
    RiskDecision ..> DecisionRules : rulesVersion
    AuditEntry ..> Transaction : transactionId, référence logique
    Notification ..> Transaction : transactionId, référence logique
```

Lecture : les flèches pleines sont des liens internes à une base ; les flèches pointillées sont des références logiques entre bases. Aucune clé étrangère n'existe entre deux services (principe de base par service) : la cohérence entre eux passe par les événements.

**CL-02. Événements : enveloppe, charges utiles et outbox**

```mermaid
classDiagram
    class EventEnvelope {
        +UUID event_id
        +String type
        +int schema_version
        +Instant occurred_at
        +String trace_id
        +Payload payload
    }
    class Payload {
        <<interface>>
    }
    class UserCreated {
        +user_id
        +role
        +created_by
    }
    class UserStatusChanged {
        +user_id
        +old_active
        +new_active
        +changed_by
    }
    class CustomerCreated {
        +customer_id
        +created_by
    }
    class CustomerUpdated {
        +customer_id
        +changed_fields
        +updated_by
    }
    class TransactionEvaluated {
        +transaction_id
        +customer_id
        +decision
        +fraud_probability
        +uncertainty
        +model_version
        +rules_version
        +reason
    }
    class TransactionBlocked {
        +transaction_id
        +customer_id
        +reason
    }
    class TransactionReview {
        +transaction_id
        +case_id
        +reason
    }
    class ReviewCompleted {
        +transaction_id
        +case_id
        +final_decision
        +analyst
        +comment
    }
    class RulesChanged {
        +version
        +anciennes et nouvelles valeurs
        +author
    }
    class TransactionFailed {
        +transaction_id
        +customer_id
        +attempts
        +last_error
    }
    class OutboxEvent {
        -Long id
        -String eventId
        -String routingKey
        -String payloadJson
        -Instant createdAt
        -Instant publishedAt
    }
    class OutboxRelay {
        +publishPending() void
    }
    class ProcessedEvent {
        -String eventId
        -Instant processedAt
    }
    EventEnvelope "1" --> "1" Payload
    Payload <|.. UserCreated
    Payload <|.. UserStatusChanged
    Payload <|.. CustomerCreated
    Payload <|.. CustomerUpdated
    Payload <|.. TransactionEvaluated
    Payload <|.. TransactionBlocked
    Payload <|.. TransactionReview
    Payload <|.. ReviewCompleted
    Payload <|.. RulesChanged
    Payload <|.. TransactionFailed
    OutboxRelay --> OutboxEvent : lit et marque
    OutboxEvent ..> EventEnvelope : sérialise
    ProcessedEvent ..> EventEnvelope : déduplique par event_id
```

Lecture : dix types d'événements, tous au format `snake_case`. Le catalogue de la section 12 fixe leur clé de routage, leur producteur et leurs consommateurs. `OutboxEvent` existe chez chaque producteur, `ProcessedEvent` chez les consommateurs dont l'effet n'est pas naturellement idempotent (profil client).

**CL-03. Bibliothèques communes `fraud-common` et `fraud-common-web`**

```mermaid
classDiagram
    namespace fraud_common {
        class Headers {
            <<constants>>
            +TRACE_ID = X-Trace-Id
            +SERVED_BY = X-Served-By
            +AUTHORIZATION = Authorization
        }
        class ApiError {
            <<record>>
            +String type
            +String title
            +int status
            +String detail
            +String traceId
            +List errors
        }
        class FieldError {
            <<record>>
            +String field
            +String message
        }
        class EventEnvelope {
            <<record>>
            +UUID eventId
            +String type
            +int schemaVersion
            +Instant occurredAt
            +String traceId
        }
    }
    namespace fraud_common_web {
        class TraceIdFilter {
            +doFilter() void
        }
        class ServedByFilter {
            +doFilter() void
        }
        class GlobalExceptionHandler {
            +handle(exception) ApiError
        }
    }
    ApiError "1" --> "*" FieldError
    TraceIdFilter ..> Headers : lit et écrit
    ServedByFilter ..> Headers : écrit
    GlobalExceptionHandler ..> ApiError : produit
```

### 22.4 Séquences

**SQ-01. Connexion, jeton d'accès et renouvellement avec rotation**

```mermaid
sequenceDiagram
    participant U as Client (dashboard ou système de paiement)
    participant G as API Gateway
    participant A as auth-service
    participant DB as auth_db

    U->>G: POST /auth/login (email, mot de passe)
    G->>G: limite de débit par adresse IP (5 par minute)
    G->>A: transmet
    A->>DB: lit l'utilisateur
    alt compte verrouillé, désactivé, inconnu ou mauvais mot de passe
        A->>DB: compte l'échec (verrouillage à 5 échecs)
        A-->>U: 401, même réponse dans tous ces cas
    else identifiants valides
        A->>A: signe l'access token en RS256 (15 minutes, kid actif)
        A->>DB: stocke le hash du refresh token (nouvelle famille)
        A-->>U: 200 avec accessToken et refreshToken
    end
    Note over U,A: le jeton d'accès expire au bout de 15 minutes
    U->>G: POST /auth/refresh (refreshToken)
    G->>A: transmet
    A->>DB: cherche le hash du refresh token
    alt jeton déjà révoqué, donc réutilisé
        A->>DB: révoque toute la famille
        A-->>U: 401, il faut se reconnecter
    else jeton valide
        A->>DB: révoque l'ancien jeton, enregistre le suivant
        A-->>U: 200 avec de nouveaux jetons
    end
```

**SQ-02. Revue humaine : prise en charge, clôture et finalisation de la transaction**

```mermaid
sequenceDiagram
    participant AN as Analyste (dashboard)
    participant G as API Gateway
    participant R as risk-management-service
    participant RD as risk_db
    participant Q as RabbitMQ
    participant T as transaction-service
    participant A as audit-service

    AN->>G: GET /review-cases?status=OPEN
    G->>R: transmet
    R-->>AN: liste des cas ouverts
    AN->>G: POST /review-cases/id/claim
    G->>R: transmet
    R->>RD: UPDATE assigned_analyst WHERE assigned_analyst IS NULL
    alt aucune ligne modifiée
        R-->>AN: 409, un autre analyste a pris le cas
    else une ligne modifiée
        R-->>AN: 200, cas assigné
    end
    AN->>G: PUT /review-cases/id (décision finale, commentaire de 10 à 1000 caractères)
    G->>R: transmet
    alt analyste non assigné ou commentaire invalide
        R-->>AN: 403 ou 400
    else version du cas périmée
        R-->>AN: 409, recharger le cas
    else clôture valide
        R->>RD: une transaction SQL : clôture du cas et outbox_events ReviewCompleted
        R-->>AN: 200
        R-)Q: le relais publie review.completed
        Q-)T: review.completed
        T->>T: UPDATE conditionnel : FINALIZED et décision finale
        Q-)A: review.completed
        A->>A: écrit une ligne dans audit_log
    end
```

**SQ-03. Modification des seuils de décision et propagation**

```mermaid
sequenceDiagram
    participant AD as Administrateur
    participant G as API Gateway
    participant R as risk-management-service
    participant RD as risk_db
    participant Q as RabbitMQ
    participant A as audit-service

    AD->>G: PUT /decision-rules (nouveaux seuils)
    G->>R: transmet (rôle ADMIN exigé)
    R->>R: vérifie que chaque seuil est strictement entre 0 et 1
    alt seuil invalide
        R-->>AD: 400
    else seuils valides
        R->>RD: une transaction SQL : désactive l'ancienne version, insère la nouvelle, outbox_events RulesChanged
        R-->>AD: 200 avec le numéro de la nouvelle version
        R-)Q: le relais publie rules.changed
        Q-)A: rules.changed
        A->>A: écrit une ligne dans audit_log
    end
    Note over R: chaque réplica relit la version active au plus toutes les 10 secondes
    Note over R: chaque décision enregistre la version de règles réellement appliquée
```

**SQ-04. Repli quand le ML est indisponible : le circuit breaker en action**

```mermaid
sequenceDiagram
    participant T as transaction-service
    participant R as risk-management-service
    participant CB as circuit breaker
    participant M as ml-service

    T->>R: assess (transaction 1)
    R->>CB: l'appel est-il autorisé ?
    CB-->>R: oui, circuit fermé
    R->>M: POST /predict
    M--x R: timeout après 500 ms
    R->>CB: échec compté
    R->>R: prédiction absente, DecisionEngine
    R-->>T: REVIEW avec le motif FALLBACK
    Note over CB: 50 % d'échecs sur une fenêtre de 20 appels, 10 au minimum : le circuit s'ouvre 10 secondes
    T->>R: assess (transaction 2)
    R->>CB: l'appel est-il autorisé ?
    CB-->>R: non, circuit ouvert
    R->>R: REVIEW avec le motif FALLBACK, sans appel réseau
    R-->>T: REVIEW avec le motif FALLBACK
    Note over CB: après 10 secondes : demi-ouvert, 3 appels d'essai
    T->>R: assess (transaction 3)
    R->>CB: l'appel est-il autorisé ?
    CB-->>R: oui, appel d'essai
    R->>M: POST /predict
    M-->>R: réponse valide
    R->>CB: succès : retour à l'état fermé après 3 essais réussis
    R-->>T: décision normale
```

**SQ-05. Outbox, publication et consommation idempotente**

```mermaid
sequenceDiagram
    participant S as service producteur
    participant DB as base du producteur
    participant RL as relais de l'outbox
    participant Q as RabbitMQ
    participant C as consommateur
    participant CDB as base du consommateur

    S->>DB: une transaction SQL : état métier et outbox_events (published_at vide)
    loop toutes les 500 ms
        RL->>DB: lit les lignes non publiées, FOR UPDATE SKIP LOCKED, 100 au plus
        RL->>Q: publie avec confirmation du broker
        Q-->>RL: confirmé
        RL->>DB: renseigne published_at
    end
    Q->>C: message, livré au moins une fois
    C->>CDB: enregistre event_id (clé unique)
    alt event_id déjà présent
        C-->>Q: ack, message ignoré
    else nouvel événement
        C->>CDB: traite et écrit, dans la même transaction
        C-->>Q: ack
    end
    Note over C,Q: après les essais prévus, le message part dans fraud.events.dlq
```

**SQ-06. Reprise des transactions restées en `RECEIVED`**

```mermaid
sequenceDiagram
    participant J as RecoveryJob (transaction-service)
    participant TDB as transaction_db
    participant R as risk-management-service

    loop chaque minute
        J->>TDB: lit les RECEIVED de plus de 2 minutes, FOR UPDATE SKIP LOCKED
        J->>R: assess avec les mêmes données et customerVerified conservé
        alt décision obtenue
            R-->>J: décision, idempotente grâce à l'unicité de transaction_id
            J->>TDB: UPDATE statut WHERE status = RECEIVED, clé COMPLETED
        else échec et moins de 5 tentatives
            J->>TDB: attempts + 1, clé FAILED
        else cinquième échec
            J->>TDB: statut FAILED et outbox_events TransactionFailed, même transaction SQL
        end
    end
```

**SQ-07. Deux requêtes simultanées avec la même clé d'idempotence**

```mermaid
sequenceDiagram
    participant PA as Requête A
    participant PB as Requête B (même clé)
    participant T as transaction-service
    participant DB as transaction_db

    PA->>T: evaluate (clé K)
    PB->>T: evaluate (clé K)
    T->>DB: A lit la clé K : absente
    T->>DB: B lit la clé K : absente
    T->>DB: A insère K en IN_PROGRESS et la transaction RECEIVED
    DB-->>T: succès pour A
    T->>DB: B insère K
    DB-->>T: violation d'unicité pour B
    T->>DB: B relit K : IN_PROGRESS
    T-->>PB: 409 avec Retry-After : 1
    T->>T: A obtient la décision et passe K à COMPLETED
    T-->>PA: 200 avec la décision
    PB->>T: evaluate (clé K), nouvel essai
    T->>DB: lit K : COMPLETED, même contenu
    T-->>PB: 200 avec la décision stockée
```

**SQ-08. Le système de paiement suit une décision `REVIEW` jusqu'à son terme**

```mermaid
sequenceDiagram
    participant P as Système de paiement
    participant G as API Gateway
    participant T as transaction-service
    participant AN as Analyste

    P->>G: POST /transactions/evaluate
    G->>T: transmet
    T-->>P: 200 decision REVIEW
    loop tant que la décision finale est absente
        P->>G: GET /transactions/id
        G->>T: transmet
        T-->>P: status PENDING_REVIEW, decision REVIEW, finalDecision absente
    end
    AN->>AN: clôt le cas de revue (voir SQ-02)
    P->>G: GET /transactions/id
    G->>T: transmet
    T-->>P: status FINALIZED, finalDecision APPROVED ou REJECTED
```

**SQ-09. Affichage d'une projection de visualisation**

```mermaid
sequenceDiagram
    participant UI as Dashboard React
    participant G as API Gateway
    participant R as risk-management-service
    participant M as ml-service
    participant MLF as MLflow

    Note over M,MLF: au démarrage de ml-service
    M->>MLF: charge le modèle et les artefacts viz/pca, tsne, umap
    UI->>G: GET /api/v1/ml/visualizations/umap
    G->>G: vérifie le JWT, rôle ANALYST ou ADMIN
    G->>R: transmet
    R->>M: GET /visualizations/umap
    alt projection disponible
        M-->>R: JSON (modelVersion, points, outcome, outlier)
        R-->>UI: 200 avec Cache-Control max-age 300
    else artefact absent
        M-->>R: 404
        R-->>UI: 404
    else ml-service arrêté
        R-->>UI: 503 avec un message clair
    end
```

### 22.5 États

**ST-01. Clé d'idempotence**

```mermaid
stateDiagram-v2
    [*] --> IN_PROGRESS : requête nouvelle, clé écrite avec la transaction RECEIVED
    IN_PROGRESS --> COMPLETED : décision obtenue et réponse stockée
    IN_PROGRESS --> FAILED : appel au risque échoué ou expiré
    FAILED --> IN_PROGRESS : rejeu avec la même clé, ou reprise automatique
    IN_PROGRESS --> IN_PROGRESS : clé de plus de 120 secondes jugée abandonnée, reprise
    COMPLETED --> [*] : purge après 48 heures
```

**ST-02. Cas de revue**

```mermaid
stateDiagram-v2
    [*] --> OPEN : décision REVIEW enregistrée
    state OPEN {
        [*] --> NonAssigne
        NonAssigne --> Assigne : prise en charge, UPDATE conditionnel
    }
    OPEN --> CLOSED : clôture par l'analyste assigné, APPROVED ou REJECTED
    CLOSED --> [*]
```

**ST-03. Circuit breaker du `ml-service`**

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN : 50 pour cent d'échecs ou 80 pour cent d'appels lents sur 20 appels
    OPEN --> HALF_OPEN : après 10 secondes
    HALF_OPEN --> CLOSED : les 3 appels d'essai réussissent
    HALF_OPEN --> OPEN : le taux d'échec des 3 essais atteint le seuil
```

**ST-04. Statut d'un client**

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : création par un ADMIN
    ACTIVE --> SUSPENDED : suspension
    SUSPENDED --> ACTIVE : réactivation
    ACTIVE --> CLOSED : clôture
    SUSPENDED --> CLOSED : clôture
    CLOSED --> [*] : état définitif
```

Lecture : un client `ACTIVE` est vérifié, un client `SUSPENDED` est évalué mais part en revue, un client `CLOSED` reçoit un `422`. Le caractère définitif de `CLOSED` est une proposition à valider (décision 20 de la section 14).

**ST-05. Compte utilisateur**

```mermaid
stateDiagram-v2
    [*] --> ACTIF : création par un ADMIN
    ACTIF --> VERROUILLE : 5 échecs de connexion consécutifs
    VERROUILLE --> ACTIF : 15 minutes écoulées
    ACTIF --> DESACTIVE : désactivation par un ADMIN
    VERROUILLE --> DESACTIVE : désactivation par un ADMIN
    DESACTIVE --> ACTIF : réactivation par un ADMIN
```

Lecture : « verrouillé » n'est pas stocké comme un état, il se déduit de `lockedUntil` ; « désactivé » correspond à `active = false`.

**ST-06. Refresh token**

```mermaid
stateDiagram-v2
    [*] --> VALIDE : émis à la connexion ou à une rotation
    VALIDE --> EXPIRE : 8 heures écoulées
    VALIDE --> REVOQUE : rotation, déconnexion ou désactivation du compte
    REVOQUE --> REVOQUE : présenté à nouveau, toute la famille est révoquée
```

**ST-07. Notification**

```mermaid
stateDiagram-v2
    [*] --> PENDING : événement consommé, ligne créée (event_id unique)
    PENDING --> SENT : envoi réussi
    PENDING --> FAILED : 3 essais épuisés
    SENT --> [*]
    FAILED --> [*]
```

**ST-08. Ligne d'outbox**

```mermaid
stateDiagram-v2
    [*] --> EN_ATTENTE : écrite avec l'état métier, published_at vide
    EN_ATTENTE --> EN_ATTENTE : échec de publication, nouvel essai au tour suivant
    EN_ATTENTE --> PUBLIE : le relais publie et le broker confirme
    PUBLIE --> PURGE : après 7 jours
    PURGE --> [*]
```

### 22.6 Activités

**AC-01. Algorithme complet de `POST /transactions/evaluate`**

```mermaid
flowchart TD
    A(["Requête POST /transactions/evaluate"]) --> B{"Requêtes en vol sous MAX_IN_FLIGHT ?"}
    B -- non --> E1["503 avec Retry-After : 1"]
    B -- oui --> C{"Champs valides ?"}
    C -- non --> E2["400 avec le détail des erreurs"]
    C -- oui --> D["Lire la clé d'idempotence"]
    D --> D1{"État de la clé"}
    D1 -- "COMPLETED, même contenu" --> R1["200 : décision stockée"]
    D1 -- "contenu différent, ou transactionId déjà vu avec une autre clé" --> E3["409"]
    D1 -- "IN_PROGRESS depuis moins de 120 s" --> E4["409 avec Retry-After : 1"]
    D1 -- "absente, FAILED, ou IN_PROGRESS abandonnée" --> F["Vérifier le client : cache, puis customer-service en 300 ms"]
    F --> F1{"Statut du client"}
    F1 -- "inconnu ou CLOSED" --> E5["422 : rien n'est écrit"]
    F1 -- "ACTIVE" --> G["customerVerified = true"]
    F1 -- "SUSPENDED, ou injoignable sans cache" --> H["customerVerified = false"]
    G --> I["Une transaction SQL : clé IN_PROGRESS et transaction RECEIVED"]
    H --> I
    I --> I1{"Contrainte d'unicité respectée ?"}
    I1 -- non --> D
    I1 -- oui --> J["Appeler risk-management-service, 1,8 s, hors transaction SQL"]
    J --> J1{"Réponse reçue ?"}
    J1 -- non --> K["Clé FAILED, transaction restée RECEIVED"]
    K --> E6["503"]
    J1 -- oui --> L["UPDATE conditionnel du statut, clé COMPLETED avec la réponse"]
    L --> R2["200 : décision"]
```

**AC-02. Algorithme de `assess` dans `risk-management-service`**

```mermaid
flowchart TD
    A(["POST /internal/risk/assess"]) --> B{"Décision déjà enregistrée pour ce transactionId ?"}
    B -- oui --> R1["Renvoyer la décision existante"]
    B -- non --> C["Lire les règles actives, cache de 10 s"]
    C --> D{"Circuit breaker et limite de 50 appels acceptent l'appel ?"}
    D -- non --> P0["Prédiction absente"]
    D -- oui --> E["POST /predict, timeout de 500 ms"]
    E --> F{"Réponse valide : bornes de 0 à 1, model_version non vide ?"}
    F -- non --> P0
    F -- oui --> P1["Prédiction disponible"]
    P0 --> G["DecisionEngine, règle de la section 9"]
    P1 --> G
    G --> H["Une transaction SQL : risk_decision, review_case si REVIEW, outbox_events"]
    H --> R2["Renvoyer la décision"]
```

**AC-03. Protections successives en cas de surcharge**

```mermaid
flowchart TD
    A(["Requête entrante"]) --> B{"Quota de débit de l'identité respecté ? Gateway"}
    B -- non --> X1["429 avec Retry-After"]
    B -- oui --> C{"Requêtes en vol sous MAX_IN_FLIGHT ? service"}
    C -- non --> X2["503 avec Retry-After : 1"]
    C -- oui --> D{"Connexion SQL obtenue en moins de 1 s ?"}
    D -- non --> X3["503"]
    D -- oui --> E{"ml-service accepte l'appel ? bulkhead de 50 et circuit breaker"}
    E -- non --> F["Repli REVIEW avec le motif FALLBACK, sans erreur"]
    E -- oui --> G["Traitement normal"]
```

Lecture : chaque couche refuse vite plutôt que d'empiler. Seul le ML a un repli qui ne produit pas d'erreur ; les autres refus sont visibles du client, qui réessaie avec la même `idempotencyKey`.

### 22.7 Déploiement

**DP-01. Déploiement Kubernetes**

```mermaid
flowchart TB
    USER(["Client externe"])
    MLF["MLflow, P3"]
    subgraph CLUSTER["Cluster Kubernetes"]
        ING["Ingress"]
        subgraph NSF["namespace fraud"]
            subgraph APPS["Deployments applicatifs, chacun derrière un Service"]
                GW["api-gateway<br/>2 réplicas ou plus, HPA"]
                TX["transaction-service<br/>2 réplicas ou plus, HPA"]
                RISK["risk-management-service<br/>2 réplicas ou plus, HPA"]
                ML["ml-service<br/>2 réplicas ou plus, HPA"]
                CUS["customer-service<br/>2 réplicas ou plus, HPA"]
                AUTH["auth-service<br/>2 réplicas"]
                AUD["audit-service<br/>2 réplicas"]
                NOT["notification-service<br/>2 réplicas"]
            end
            PG[("StatefulSet PostgreSQL<br/>6 bases, 1 instance")]
            MQ{{"StatefulSet RabbitMQ<br/>1 instance, files durables"}}
            CFG["ConfigMap et Secrets"]
            CRON["CronJob pg_dump quotidien"]
        end
        subgraph NSM["namespace monitoring"]
            PROM["Prometheus"]
            AM["Alertmanager"]
            GRA["Grafana"]
            EXP["node-exporter, kube-state-metrics, postgres_exporter"]
        end
    end
    USER --> ING
    ING --> GW
    GW --> AUTH
    GW --> TX
    GW --> RISK
    GW --> CUS
    GW --> AUD
    GW --> NOT
    TX --> CUS
    TX --> RISK
    RISK --> ML
    MLF -.-> ML
    APPS -- "une base par service" --> PG
    APPS -- "un compte par service" --> MQ
    CRON --> PG
    CFG -.-> APPS
    PROM -. "scrape" .-> APPS
    PROM --> AM
    GRA --> PROM
    EXP --> PROM
```

Lecture : seule la Gateway est exposée par l'Ingress. PostgreSQL et RabbitMQ sont les deux points uniques de défaillance assumés (section 13). Chaque Deployment est derrière un Service Kubernetes qui répartit la charge entre ses pods.

**DP-02. Pipeline CI/CD et retour arrière automatique**

```mermaid
flowchart LR
    G["Git : pull request relue"] --> B["Build : mvnw verify, pytest"]
    B --> T["Tests : JUnit, Testcontainers, JaCoCo"]
    T --> S["SonarQube : Quality Gate"]
    S --> SEC["Security Scan : Dependency-Check ou Trivy, gitleaks"]
    SEC --> D["Docker : image multi-étapes, étiquette SHA du commit"]
    D --> K["Kubernetes : apply, rollout status en 180 s"]
    K --> I["Integration Tests : simulateur, contrats, k6 rapide"]
    I --> OK(["Déploiement validé"])
    K -- "échec du déploiement" --> RB["kubectl rollout undo"]
    I -- "échec des tests" --> RB
    RB --> FAIL(["Pipeline en échec et notification"])
    T -- "tests rouges" --> FAIL
    S -- "Quality Gate refusé" --> FAIL
    SEC -- "vulnérabilité critique ou secret détecté" --> FAIL
```

Lecture : le retour arrière ne concerne que les étapes qui ont touché le cluster. Il n'est sûr que parce que les migrations sont rétro-compatibles (section 12).
