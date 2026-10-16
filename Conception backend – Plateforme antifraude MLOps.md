# Conception backend – Plateforme antifraude MLOps

Oct 10, 2026 · @adnane biyoud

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

Une transaction suit une chaîne synchrone de quatre composants (Gateway, `transaction-service`, `risk-management-service`, `ml-service`), tandis que l'audit, les notifications et le profil client se mettent à jour par événements.

&#91;embedded content: architecture globale du backend · 8 composants, 3 outils externes\]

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

- **Messagerie asynchrone : RabbitMQ.** Pour une équipe de cinq étudiants, il est plus simple à installer et à exploiter que Kafka, et suffit pour quelques événements par transaction.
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

Matrice des droits sur les endpoints principaux :

| Endpoint | SYSTEM | ANALYST | ADMIN |
| --- | --- | --- | --- |
| `POST /api/v1/transactions/evaluate` | oui | non | non |
| `GET /api/v1/transactions/{id}` | non | oui | oui |
| `GET /api/v1/review-cases` | non | oui | oui |
| `PUT /api/v1/review-cases/{id}` | non | oui | non |
| `GET /api/v1/decision-rules` | non | oui | oui |
| `PUT /api/v1/decision-rules` | non | non | oui |
| `GET /api/v1/customers/{id}` | oui (interne) | oui | oui |
| `POST /api/v1/customers` | non | non | oui |
| `GET /api/v1/audit` | non | non | oui |
| `POST /api/v1/auth/login` | public | public | public |

Seul un analyste clôt un cas de revue : un administrateur configure le système mais ne tranche pas les cas, ce qui sépare la configuration de la décision.

## 4. Cycle de vie d'une transaction

Une transaction traverse quatre composants en appels synchrones, puis deux événements asynchrones alimentent l'audit et les notifications. Les diagrammes de ce document sont écrits en Mermaid : GitHub les affiche directement dans un `README.md`.

### Diagramme de séquence

```mermaid
sequenceDiagram
    autonumber
    participant P as Système de paiement (simulateur)
    participant G as API Gateway
    participant T as transaction-service
    participant R as risk-management-service
    participant M as ml-service (FastAPI)
    participant Q as RabbitMQ
    participant A as audit-service
    participant N as notification-service

    P->>G: POST /transactions/evaluate (JWT rôle SYSTEM)
    G->>G: vérifie le JWT, le rôle et la limite de débit
    G->>T: transmet la requête
    T->>T: valide les champs
    T->>T: cherche l'idempotency_key
    alt clé déjà vue
        T-->>G: renvoie la décision stockée
    else nouvelle clé
        T->>T: enregistre la transaction (RECEIVED)
        T->>R: POST /internal/risk/assess
        R->>M: POST /predict (features)
        M-->>R: probabilité, incertitude, model_version
        R->>R: applique les règles de décision
        R->>R: enregistre risk_decision (et review_case si REVIEW)
        R-)Q: publie TransactionEvaluated (et Blocked ou Review)
        R-->>T: décision
        T->>T: statut EVALUATED ou PENDING_REVIEW, mémorise la réponse
        T-->>G: décision
    end
    G-->>P: 200 decision, probability, uncertainty, model_version
    Q-)A: TransactionEvaluated, écrit dans audit_log
    Q-)N: TransactionBlocked ou Review, envoie l'alerte
```

### Lecture étape par étape

1. **Gateway (étapes 1 à 3).** Elle rejette tout ce qui n'a pas un JWT valide de rôle `SYSTEM`. Pourquoi ici : les services internes ne reçoivent jamais de requête non authentifiée.
2. **Validation et idempotence (étapes 4 et 5).** Le système de paiement peut renvoyer la même requête après un timeout. Avec la clé d'idempotence, il reçoit la même décision au lieu de créer un doublon.
3. **Enregistrement avant décision (étape 7).** La transaction est écrite en `RECEIVED` avant tout appel au risque : si la suite plante, la trace existe.
4. **Inférence (étapes 9 et 10).** Seul `risk-management-service` appelle le modèle. `ml-service` ne connaît ni clients ni règles : il note des features.
5. **Décision (étapes 11 et 12).** Les règles sont lues dans la table `decision_rules`, pas écrites en dur : un administrateur peut les modifier sans redéployer.
6. **Événements (étape 13).** Publiés sans attendre de réponse : un audit ou une notification lent ne ralentit jamais le paiement.
7. **Réponse (étapes 16 et 17).** Le système de paiement reçoit sa décision pendant que l'audit et les notifications se terminent en arrière-plan.

### Cas d'erreur et comportement attendu

| Situation | Détectée par | Résultat |
| --- | --- | --- |
| JWT absent ou invalide | Gateway | `401`, aucun service appelé |
| Rôle autre que `SYSTEM` | Gateway / `transaction-service` | `403` |
| Champ manquant, montant négatif | `transaction-service` | `400` avec le détail des erreurs |
| Trop de requêtes | Gateway | `429` |
| Même `idempotency_key` renvoyée | `transaction-service` | `200`, même décision qu'avant, rien recalculé |
| `ml-service` lent ou en panne | Circuit breaker de `risk-management-service` | `200`, décision `REVIEW`, motif `FALLBACK` |
| `risk-management-service` indisponible | Timeout de `transaction-service` | `503` : la transaction reste `RECEIVED`, le système de paiement décide de réessayer |
| `audit-service` ou `notification-service` en panne | File RabbitMQ | Aucun impact sur la réponse, rattrapage au redémarrage |

### Machine à états de la transaction

```mermaid
stateDiagram-v2
    [*] --> RECEIVED : requête valide, clé nouvelle
    RECEIVED --> EVALUATED : décision APPROVE ou BLOCK
    RECEIVED --> PENDING_REVIEW : décision REVIEW (incertitude haute ou repli)
    PENDING_REVIEW --> FINALIZED : un analyste valide ou refuse
    EVALUATED --> [*]
    FINALIZED --> [*]
```

Une transaction en `PENDING_REVIEW` n'est ni validée ni bloquée tant qu'un analyste n'a pas tranché. L'événement `ReviewCompleted` fait passer son statut à `FINALIZED`.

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
| Limiter le débit | tous | `429` au-delà du quota par client |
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
        -secretKey : Key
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
| `/api/v1/review-cases/**`, `/api/v1/decision-rules/**` | `risk-management-service` | JWT requis |
| `/api/v1/customers/**` | `customer-service` | JWT requis |
| `/api/v1/audit/**` | `audit-service` | JWT requis, `ADMIN` |
| `/api/v1/notifications/**` | `notification-service` | JWT requis |

`ml-service` n'apparaît pas : il n'est jamais exposé à l'extérieur, seul `risk-management-service` l'appelle sur le réseau interne.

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
| Se connecter | Vérifie l'email et le mot de passe hashé (BCrypt), refuse un compte désactivé, renvoie un access token court et un refresh token |
| Rafraîchir le token | Accepte un refresh token non expiré et non révoqué, en émet un nouveau |
| Se déconnecter | Révoque le refresh token |
| Créer un utilisateur | `ADMIN` uniquement : email unique, rôle parmi `SYSTEM`, `ANALYST`, `ADMIN` |
| Activer ou désactiver | `ADMIN` uniquement : un compte désactivé ne peut plus se connecter et ses refresh tokens sont révoqués |

Le compte `SYSTEM` est un compte technique créé par le seed de la base. Le simulateur se connecte avec ce compte, comme n'importe quel utilisateur, et renouvelle son token avant expiration.

### Diagramme de classes

```mermaid
classDiagram
    class User {
        -Long id
        -String email
        -String passwordHash
        -Role role
        -boolean active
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
        -String token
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
        +findByToken(token) Optional~RefreshToken~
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

Le JWT contient l'identifiant de l'utilisateur, son rôle et sa date d'expiration. Choix recommandé : signature asymétrique (RS256), pour que seule `auth-service` détienne la clé privée et que la Gateway n'ait besoin que de la clé publique. Le mot de passe n'est jamais stocké en clair ni renvoyé dans une réponse.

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
| Créer / modifier un client | `ADMIN` uniquement, `customer_id` unique (ex. `C-4521`) |
| Consulter un client | Lecture seule pour `ANALYST` et pour `transaction-service` (compte `SYSTEM`) |
| Mettre à jour le profil de risque | Déclenché par l'événement `TransactionEvaluated` : incrémente le nombre de transactions, et le nombre d'alertes si la décision est `BLOCK` ou `REVIEW`, puis recalcule le niveau de risque |

Le niveau de risque suit une règle simple et documentée dans le rapport (par exemple des seuils sur le nombre d'alertes). Il sert à l'analyste pour juger un dossier, pas d'entrée obligatoire du modèle ML.

### Diagramme de classes

```mermaid
classDiagram
    class Customer {
        -Long id
        -String customerId
        -String fullName
        -String country
        -Segment segment
        -Instant createdAt
    }
    class CustomerRiskProfile {
        -Long id
        -RiskLevel riskLevel
        -int transactionCount
        -int alertCount
        -Instant updatedAt
        +registerDecision(decision) void
        +recomputeLevel() void
    }
    class Segment {
        <<enumeration>>
        RETAIL
        PREMIUM
        BUSINESS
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
    Customer "1" --> "1" CustomerRiskProfile
    Customer --> Segment
    CustomerRiskProfile --> RiskLevel
    CustomerController --> CustomerService
    CustomerService --> CustomerRepository
    RiskProfileUpdater --> CustomerRepository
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

- Un `customer_id` inconnu fait répondre `422` par `transaction-service` : on n'évalue pas une transaction pour un client qui n'existe pas. Le simulateur n'utilise que des clients présents dans le seed.
- L'enrichissement est facultatif : si `customer-service` est indisponible, la transaction est évaluée sans profil. Le modèle ne dépend pas de lui, donc sa panne ne doit pas bloquer le paiement.

## 8. transaction-service

`transaction-service` est l'entrée métier du système : il valide chaque transaction, l'enregistre avant toute décision et garantit qu'une requête rejouée ne crée jamais de doublon. Il ne décide rien lui-même, il délègue à `risk-management-service`.

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    EVT(["Événement ReviewCompleted"])
    subgraph TX["transaction-service"]
        U1(["Soumettre une transaction à évaluer"])
        U2(["Rejouer une requête sans doublon"])
        U3(["Consulter une transaction"])
        U4(["Lister les transactions"])
        U5(["Finaliser après revue humaine"])
    end
    SYS --- U1
    U1 -. étend .-> U2
    ANA --- U3
    ANA --- U4
    ADM --- U3
    ADM --- U4
    EVT --- U5
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Soumettre une transaction | `SYSTEM` uniquement. Valide les champs, vérifie le client, enregistre en `RECEIVED`, appelle le risque, met à jour le statut |
| Rejouer une requête | Même `idempotency_key` et même contenu : renvoie la décision d'origine. Même clé avec un contenu différent : `409` |
| Consulter / lister | `ANALYST` et `ADMIN`, filtres par statut et par client |
| Finaliser après revue | Sur `ReviewCompleted`, passe le statut de `PENDING_REVIEW` à `FINALIZED` |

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
    }
    class IdempotencyRecord {
        -String idempotencyKey
        -String requestHash
        -String responseJson
        -Instant createdAt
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
        +exists(customerId) boolean
    }
    class ReviewCompletedListener {
        +onReviewCompleted(event) void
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
    IdempotencyRepository ..> IdempotencyRecord
```

### Ordre des opérations dans `evaluate`

1. **Valider** les champs (montant positif, devise sur trois lettres, date présente, features présentes). Sinon `400`.
2. **Vérifier le client** auprès de `customer-service`. Client inconnu : `422`. Service injoignable : on continue sans profil.
3. **Consulter l'idempotence.** Clé connue avec réponse stockée : on renvoie cette réponse. Clé connue avec un contenu différent (hash différent) : `409`.
4. **Enregistrer** la transaction en `RECEIVED` et la clé d'idempotence, dans une même transaction de base de données.
5. **Appeler** `risk-management-service`.
6. **Mettre à jour** le statut (`EVALUATED` ou `PENDING_REVIEW`) et stocker la réponse avec la clé.

Deux requêtes simultanées avec la même clé sont départagées par une contrainte d'unicité sur `idempotency_key` : la seconde est rejetée ou rejouée, jamais traitée en double. Si l'appel au risque échoue, la transaction reste `RECEIVED` et un nouvel essai avec la même clé relance l'évaluation. `risk-management-service` est lui aussi idempotent, via l'unicité de `transaction_id` dans `risk_decisions`.

### Endpoints

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `POST /api/v1/transactions/evaluate` | `SYSTEM` | Évalue une transaction, renvoie la décision |
| `GET /api/v1/transactions/{transactionId}` | `ANALYST`, `ADMIN` | Détail et statut |
| `GET /api/v1/transactions` | `ANALYST`, `ADMIN` | Liste paginée, filtres `status` et `customerId` |

Codes de réponse de `evaluate` : `200` décision, `400` requête invalide, `401` / `403` accès refusé, `409` clé réutilisée avec un autre contenu, `422` client inconnu, `429` trop de requêtes, `503` risque indisponible.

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
    ANA --- U6
    ANA --- U7
    ANA --- U8
    ADM --- U8
    ADM --- U9
    U7 -. inclut .-> U4
```

| Cas d'utilisation | Règle métier |
| --- | --- |
| Évaluer le risque | Appelle `ml-service`, applique les règles, enregistre `risk_decisions`, ouvre un `review_case` si la décision est `REVIEW` |
| Basculer en repli | Timeout ou circuit breaker ouvert : décision `REVIEW` avec le motif `FALLBACK`, sans probabilité ni incertitude |
| Prendre en charge un cas | Un analyste s'assigne un cas `OPEN` ; un cas déjà assigné à un autre analyste est refusé |
| Clore un cas | Seul l'analyste assigné clôt, avec une décision finale (`APPROVED` ou `REJECTED`) et un commentaire obligatoire |
| Modifier les seuils | `ADMIN` uniquement. Crée une nouvelle version des règles, l'ancienne est conservée |

### Règle de décision

```mermaid
flowchart TD
    A(["Transaction à décider"]) --> B{"Prédiction disponible ?"}
    B -- non --> R1["REVIEW, motif FALLBACK"]
    B -- oui --> C{"incertitude supérieure au seuil d'incertitude ?"}
    C -- oui --> R2["REVIEW, motif HIGH_UNCERTAINTY"]
    C -- non --> D{"probabilité de fraude supérieure ou égale au seuil de blocage ?"}
    D -- oui --> R3["BLOCK, motif HIGH_PROBABILITY"]
    D -- non --> R4["APPROVE, motif LOW_RISK"]
```

L'incertitude est testée avant la probabilité : c'est le principe central du projet. Une prédiction incertaine, même avec une probabilité élevée, ne bloque jamais seule un paiement. Les deux seuils viennent de la table `decision_rules`. Chaque décision enregistre le numéro de version des règles appliquées, ce qui permet de rejouer et d'expliquer la décision plus tard.

Exemple : probabilité 0,47 et incertitude 0,31 avec un seuil d'incertitude de 0,25 donnent `REVIEW`, motif `HIGH_UNCERTAINTY`. Les valeurs de seuil réelles se fixent à partir des courbes de calibration et de la couverture conforme obtenues dans la partie ML.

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
        +decide(prediction, rules) Decision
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
    MlClient ..> Prediction : renvoie
```

### Appel au modèle et repli

`MlClient` appelle `POST /predict` derrière un circuit breaker Resilience4j avec un timeout court. Si le timeout expire ou si le circuit est ouvert, la méthode de repli renvoie une prédiction vide, et `DecisionEngine` produit `REVIEW` avec le motif `FALLBACK`. Les valeurs de timeout et de seuil d'ouverture du circuit se règlent pendant les tests de charge et de pannes, puis se notent dans le rapport.

Pourquoi `REVIEW` plutôt que `APPROVE` ou `BLOCK` : approuver à l'aveugle laisse passer la fraude, bloquer à l'aveugle refuse des paiements légitimes. Le repli met la décision entre les mains d'un humain et garde le service disponible.

### Événements publiés

| Événement | Quand | Contenu principal |
| --- | --- | --- |
| `TransactionEvaluated` | Après chaque décision | `transaction_id`, `customer_id`, décision, probabilité, incertitude, `model_version`, version des règles |
| `TransactionBlocked` | Décision `BLOCK` | `transaction_id`, motif |
| `TransactionReview` | Décision `REVIEW` | `transaction_id`, `case_id`, motif |
| `ReviewCompleted` | Clôture d'un cas | `transaction_id`, décision finale, analyste |
| `RulesChanged` | Nouvelle version des règles | ancienne et nouvelle valeurs, auteur |

### Endpoints

| Méthode et chemin | Rôle requis | Description |
| --- | --- | --- |
| `POST /internal/risk/assess` | interne (`SYSTEM`) | Appelé par `transaction-service` uniquement, non routé par la Gateway |
| `GET /api/v1/review-cases` | `ANALYST`, `ADMIN` | Liste paginée, filtre `status` |
| `GET /api/v1/review-cases/{id}` | `ANALYST`, `ADMIN` | Détail d'un cas |
| `POST /api/v1/review-cases/{id}/claim` | `ANALYST` | Prend le cas en charge |
| `PUT /api/v1/review-cases/{id}` | `ANALYST` | Clôt avec décision finale et commentaire |
| `GET /api/v1/decision-rules` | `ANALYST`, `ADMIN` | Règles actives et historique |
| `PUT /api/v1/decision-rules` | `ADMIN` | Publie une nouvelle version des seuils |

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

La probabilité est celle de la classe fraude, calibrée. L'incertitude est un nombre entre 0 et 1, plus il est haut, moins le modèle est sûr. La méthode (ensemble, bootstrap ou prédiction conforme) est choisie et validée dans la partie ML ; le service l'applique sans la réinventer, et sa définition exacte est à écrire dans le rapport.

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

### Endpoints

| Méthode et chemin | Appelant | Description |
| --- | --- | --- |
| `POST /predict` | `risk-management-service` | Inférence |
| `GET /health` | Kubernetes (liveness) | Le processus est vivant |
| `GET /ready` | Kubernetes (readiness) | Le modèle est chargé, le pod peut recevoir du trafic |
| `GET /metrics` | Prometheus | Métriques au format Prometheus |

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
| Enregistrer un événement | Écoute `TransactionEvaluated`, `ReviewCompleted` et `RulesChanged`, écrit une ligne dans `audit_log` |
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
        REVIEW_COMPLETED
        RULES_CHANGED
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

`notification-service` alerte l'équipe d'analystes quand une transaction est bloquée ou doit être revue. Les notifications sont stockées et affichées dans le dashboard React ; un envoi par email vers un serveur de test (par exemple MailHog) est un canal optionnel.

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
| Créer une alerte | Sur `TransactionBlocked` ou `TransactionReview`, crée une notification pour l'équipe d'analystes |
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

Tous les événements passent par un exchange de type topic nommé `fraud.events`. Chaque consommateur a sa propre file, donc un consommateur lent ou en panne n'affecte pas les autres.

| Événement (clé de routage) | Producteur | Consommateurs (file) |
| --- | --- | --- |
| `transaction.evaluated` | `risk-management-service` | `audit-service` (`audit.q`), `customer-service` (`customer-profile.q`) |
| `transaction.blocked` | `risk-management-service` | `notification-service` (`notification.q`) |
| `transaction.review` | `risk-management-service` | `notification-service` (`notification.q`) |
| `review.completed` | `risk-management-service` | `audit-service` (`audit.q`), `transaction-service` (`transaction-review.q`) |
| `rules.changed` | `risk-management-service` | `audit-service` (`audit.q`) |

Chaque message porte la même enveloppe : `event_id` (UUID unique), `type`, `occurred_at`, `trace_id` et `payload`. Trois règles s'appliquent partout :

- **Livraison au moins une fois.** RabbitMQ peut renvoyer un message. Chaque consommateur ignore un `event_id` déjà traité, pour que le traitement soit idempotent.
- **File d'échecs.** Un message qui échoue après les essais prévus part dans une file de messages morts (`fraud.events.dlx`), consultable et rejouable.
- **Écriture et publication cohérentes.** Recommandé : le modèle transactional outbox. `risk-management-service` écrit la décision et l'événement dans la même transaction de base de données, puis un processus publie les événements écrits. Sans cela, un arrêt entre l'écriture et la publication perd silencieusement un événement d'audit.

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
        string token UK
        timestamp expires_at
        boolean revoked
    }
    CUSTOMERS {
        bigint id PK
        string customer_id UK
        string full_name
        string country
        string segment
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
        jsonb features
        string status
    }
    IDEMPOTENCY_KEYS {
        string idempotency_key PK
        string request_hash
        jsonb response_json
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
| `customer_db` | `customers`, `customer_risk_profile` | `customer-service` |
| `transaction_db` | `transactions`, `idempotency_keys` | `transaction-service` |
| `risk_db` | `risk_decisions`, `review_cases`, `decision_rules`, `outbox_events` | `risk-management-service` |
| `audit_db` | `audit_log` | `audit-service` |
| `notification_db` | `notifications` | `notification-service` |

### Résilience

| Mécanisme | Où | Effet |
| --- | --- | --- |
| Timeout court sur chaque appel inter-services | Tous les clients HTTP | Un service lent ne bloque pas le suivant |
| Circuit breaker | `risk-management-service` vers `ml-service` | Repli `REVIEW` au lieu d'une erreur |
| Retry limité | Uniquement sur des appels idempotents | Pas de doublon de transaction |
| Idempotence | `transaction-service`, `risk-management-service`, consommateurs d'événements | Un rejeu ne change rien |
| Probes liveness et readiness | Tous les pods | Kubernetes redémarre un pod mort et retire du trafic un pod pas prêt |
| Plusieurs réplicas par service | Tous sauf bases | Un pod tué ne coupe pas le service |

Ces mécanismes sont ceux que démontrent les tests où l'on tue volontairement des pods et où l'on fait monter la charge.

### Sécurité

- **Un seul point d'entrée.** Seule la Gateway est exposée, via l'Ingress en HTTPS. Les services internes ne sont joignables que dans le cluster.
- **JWT vérifié deux fois.** À la Gateway, puis dans chaque service avec `@PreAuthorize` : si la Gateway est contournée, le service refuse quand même.
- **Secrets.** Mots de passe de bases et clé de signature dans les Secrets Kubernetes, jamais dans le dépôt Git.
- **Entrées validées.** Bean Validation sur tous les DTO, requêtes JPA paramétrées.
- **Données sensibles.** Mots de passe hashés avec BCrypt, aucune donnée personnelle ni feature complète dans les logs.
- **Isolation réseau.** NetworkPolicies : seul `risk-management-service` atteint `ml-service`, chaque base n'est joignable que par son service.

### Observabilité du backend

Chaque service expose ses métriques (`/actuator/prometheus` pour Spring Boot, `/metrics` pour FastAPI) et ses probes de santé. En plus des métriques techniques, le backend publie des métriques métier :

- nombre de décisions par type (`APPROVE`, `BLOCK`, `REVIEW`) et par motif ;
- nombre de cas de revue ouverts ;
- durée d'inférence et distribution des incertitudes ;
- état du circuit breaker et nombre de replis.

Le `trace_id` créé à la Gateway est propagé dans l'en-tête `X-Trace-Id` et apparaît dans chaque ligne de log de chaque service, ce qui permet de suivre une transaction de bout en bout.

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
| `customer-service` | Deployment | au moins 2 | Service interne | non |
| `audit-service` | Deployment | au moins 2 | Service interne | non |
| `notification-service` | Deployment | au moins 2 | Service interne | non |
| PostgreSQL (6 bases) | StatefulSet + volume | 1 | Service interne | non |
| RabbitMQ | StatefulSet + volume | 1 | Service interne | non |

Les quatre composants avec HPA sont ceux de la chaîne synchrone Gateway → transaction → risque → ML : ce sont eux qui saturent sous charge. Les autres traitent peu de requêtes ou travaillent en asynchrone.

Configuration commune à tous les Deployments :

- **ConfigMap** : URLs des services, noms des exchanges et files, niveau de log.
- **Secret** : mots de passe des bases, clé de signature JWT, identifiants RabbitMQ.
- **Probes** : `/actuator/health/liveness` et `/actuator/health/readiness` pour Spring Boot, `/health` et `/ready` pour FastAPI. La readiness de `risk-management-service` vérifie la base ; celle de `ml-service` vérifie que le modèle est chargé.
- **Ressources** : requests et limits de CPU et de mémoire sur chaque conteneur. Sans elles, le HPA n'a pas de base de calcul.
- **Mise à jour** : stratégie `RollingUpdate`, les nouveaux pods n'entrent en service qu'une fois prêts ; `kubectl rollout undo` assure le retour arrière.

**Limite à écrire dans le rapport.** PostgreSQL et RabbitMQ en instance unique sont des points uniques de défaillance : la haute disponibilité démontrée porte sur les services applicatifs, pas sur les bases.

### Ordre de réalisation conseillé

L'objectif est d'avoir très tôt une transaction qui traverse tout le chemin, même avec un modèle simpliste, puis d'améliorer chaque maillon.

1. **Contrats d'abord.** Écrire les spécifications OpenAPI de chaque service et les schémas des événements. Chacun peut ensuite travailler en parallèle contre des maquettes (mocks).
2. **Environnement local.** Un `docker-compose.yml` avec PostgreSQL, RabbitMQ et les services, pour que tous les étudiants testent sans Kubernetes.
3. **Chemin critique.** Simulateur → Gateway → `transaction-service` → `risk-management-service` → `ml-service`, avec un modèle simple. La décision de bout en bout fonctionne dès cette étape.
4. **Revue humaine, audit, notifications.** Cas de revue, événements RabbitMQ, `audit-service`, `notification-service`, mise à jour du profil client.
5. **Remplacer le modèle** par le modèle retenu après benchmark et validation statistique, avec incertitude, chargé depuis MLflow.
6. **Kubernetes.** Manifests, probes, HPA, rolling update.
7. **Supervision, charge et pannes.** Métriques, alertes, scénarios de charge, destruction volontaire de pods.
8. **CI/CD.** Pipeline complet, tests d'intégration rejouant des transactions connues.

### Répartition proposée à cinq

Cette répartition est une proposition à ajuster selon les compétences de l'équipe. Elle sépare les blocs qui se parlent uniquement par contrat.

| Étudiant | Bloc principal |
| --- | --- |
| 1 | `api-gateway`, `auth-service`, sécurité JWT et rôles |
| 2 | `transaction-service`, `customer-service`, simulateur de paiements |
| 3 | `risk-management-service`, `audit-service`, `notification-service`, RabbitMQ |
| 4 | Pipeline ML : benchmark, tests statistiques, incertitude, MLflow, `ml-service`, visualisations |
| 5 | Docker, Kubernetes, CI/CD, Prometheus, Grafana, tests de charge et de pannes |

Le dashboard React consomme les endpoints de revue, de transactions, de notifications, de règles et d'audit décrits plus haut : il se répartit entre les étudiants 1 et 2 une fois ces contrats figés.
