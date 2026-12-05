# Conception détaillée – partie B

Oct 11, 2026 · @adnane biyoud

## 1. Vue d'ensemble de ta partie

Ta partie remplit quatre fonctions que le reste du système suppose acquises : **contrôler qui entre** (Gateway, authentification), **connaître les clients** (référentiel et profil de risque), **se souvenir de tout** (audit) et **prévenir les humains** (notifications). Aucun de ces services ne décide si une transaction est frauduleuse : c'est le rôle du service de risque. Ils rendent possible, sûre et traçable cette décision.

Ce document est la **référence de conception** de tes cinq services. Il remplace, en cas de différence, le guide de réalisation de la Personne B et la conception initiale ; le guide reste la source des extraits de code et des listes de contrôle.

### Ce que tu possèdes

| Composant | Port | Base | En une phrase |
| --- | --- | --- | --- |
| `api-gateway` | 8080 (Actuator 9090) | aucune | Seule porte exposée : vérifie le JWT, limite le débit, route |
| `auth-service` | 8084 | `auth_db` (`users`) | Seul à connaître les mots de passe, seul à signer les tokens |
| `customer-service` | 8083 | `customer_db` (`customers`) | Référentiel des clients et profil de risque tenu à jour par événements |
| `audit-service` | 8085 | `audit_db` (`audit_log`) | Journal immuable de toutes les décisions et actions d'administration |
| `notification-service` | 8086 | `notification_db` (`notifications`) | Alertes à l'équipe d'analystes, y compris les alertes système |
| `fraud-common-core`, `fraud-common-web` | sans objet | sans objet | Code commun : erreurs, enveloppe d'événement, filtre `trace_id`, sécurité JWT |

### Ce que tu ne possèdes pas

| Élément | Propriétaire | Ton lien avec lui |
| --- | --- | --- |
| `transaction-service`, `risk-management-service` | Personne A | Il appelle `customer-service`. Tu consommes ses événements. Ta Gateway route vers lui |
| Relais outbox | Personne A | Tu l'intègres dans `auth-service` et `customer-service` |
| `ml-service` et pipeline ML | P3 et P2 | Aucun lien direct : seul le service de risque l'appelle |
| Kubernetes, CI/CD, tests de charge | P4 | Tu leur livres Dockerfile, ports, variables, probes, secrets |

### Impact de garder `customer-service`

Le plan de travail proposait de le confier à A. Tu le gardes : c'est possible, et ce document le décrit en entier. La conséquence est une charge plus lourde en phase 1 (25 points contre 22 pour A, dans l'unité de taille du plan de travail). Pour rééquilibrer, **propose à A d'écrire aussi `fraud-common-web`**, dont il dépend dès la semaine 2 : cela donne 23 points pour toi et 24 pour lui. Comme `customer-service` est appelé de façon synchrone par `transaction-service`, **livre sa lecture rapide (`GET /customers/{id}`) en premier**, avant le reste du service : c'est ce qui débloque A.

### Contexte

```mermaid
flowchart LR
    SIM(["Simulateur, rôle SYSTEM"])
    DASH(["Dashboard React, ANALYST et ADMIN"])
    subgraph B["Ta partie"]
        GW["api-gateway"]
        AUTH["auth-service"]
        CUS["customer-service"]
        AUD["audit-service"]
        NOT["notification-service"]
    end
    subgraph A["Partie de A"]
        TX["transaction-service"]
        RISK["risk-management-service"]
    end
    MQ{{"RabbitMQ"}}
    PRO(["Prometheus et Alertmanager"])
    SIM --> GW
    DASH --> GW
    GW --> AUTH
    GW --> CUS
    GW --> AUD
    GW --> NOT
    GW --> TX
    GW --> RISK
    TX --> CUS
    RISK -.-> MQ
    AUTH -.-> MQ
    CUS -.-> MQ
    MQ -.-> AUD
    MQ -.-> NOT
    MQ -.-> CUS
    PRO -.->|"webhook d'alertes"| NOT
```

### Droits sur les endpoints de ta partie

| Endpoint | SYSTEM | ANALYST | ADMIN |
| --- | --- | --- | --- |
| `POST /auth/login`, `POST /auth/refresh` | public | public | public |
| `POST /auth/logout` | oui | oui | oui |
| `POST` et `GET /auth/users`, `PATCH /auth/users/{id}/status` | non | non | oui |
| `POST /customers`, `PUT /customers/{id}` | non | non | oui |
| `GET /customers/{id}` et `/risk-profile` | oui | oui | oui |
| `GET /customers` | non | oui | oui |
| `GET /audit`, `GET /audit/transactions/{id}` | non | non | oui |
| `GET /notifications`, `/unread-count`, `PATCH /{id}/read` | non | oui | oui |
| `POST /internal/alerts` | jeton d'Alertmanager, hors Gateway |  |  |

Le préfixe `/api/v1` est omis ci-dessus. Seul un `ANALYST` clôt un dossier de revue (service de A) : un administrateur configure le système sans trancher les cas, ce qui sépare configuration et décision.

### Six principes de conception communs

| Principe | Conséquence concrète |
| --- | --- |
| **Défense en profondeur** | Le JWT est vérifié à la Gateway puis dans chaque service. Aucun service ne se fie à la Gateway |
| **Vérifiable hors ligne** | Les services valident un token avec la clé publique sans appeler `auth-service` : sa panne n'arrête pas les utilisateurs connectés |
| **Le journal ne se réécrit pas** | `audit_log` est en ajout seul à trois niveaux : code, déclencheur, droits de base |
| **Consommateurs idempotents** | RabbitMQ livre au moins une fois : chaque consommateur ignore ce qu'il a déjà traité |
| **Aucune donnée personnelle dans les événements, les logs ni l'audit** | Seulement des identifiants. L'audit dit qui a fait quoi sur quel objet, sans copier de nom ni d'email |
| **Échouer vite et clairement** | Délais courts, pool de connexions borné, erreurs au format commun avec `traceId` |

## 2. api-gateway

### Rôle et frontières

La Gateway est la seule porte exposée à l'extérieur du cluster. Elle **authentifie, autorise grossièrement, limite, trace et route**. Elle ne contient aucune règle métier, ne lit aucune base et ne transforme aucun corps de requête.

| Elle fait | Elle ne fait pas |
| --- | --- |
| Vérifier la signature, l'expiration et le rôle du JWT | Émettre des tokens (c'est `auth-service`) |
| Refuser tout chemin non prévu | Décider des droits fins (chaque service le refait) |
| Limiter le débit par utilisateur, et les connexions par IP | Stocker un état partagé entre réplicas |
| Créer ou valider le `trace_id` | Réécrire ou enrichir les corps de requête |
| Router vers le service par préfixe d'URL | Réessayer un `POST` à la place du client |
| Répondre aux erreurs au format commun | Exposer les services internes, Actuator ou `ml-service` |

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    ANO(["Client non authentifié"])
    PRO(["Prometheus"])
    subgraph GW["api-gateway"]
        U1(["Valider le JWT et le rôle"])
        U2(["Refuser un chemin non prévu"])
        U3(["Limiter le débit par utilisateur"])
        U4(["Limiter les connexions par IP"])
        U5(["Créer ou valider le trace_id"])
        U6(["Limiter la taille des requêtes"])
        U7(["Router vers le service"])
        U8(["Répondre aux erreurs au format commun"])
        U9(["Exposer les métriques"])
    end
    SYS --- U1
    ANA --- U1
    ADM --- U1
    ANO --- U4
    U1 -. inclut .-> U2
    U3 -. suit .-> U1
    U7 -. suit .-> U6
    U5 -. précède .-> U1
    U1 -. déclenche .-> U8
    PRO --- U9
```

| Cas d'utilisation | Acteur | Résultat |
| --- | --- | --- |
| Valider le JWT et le rôle | `SYSTEM`, `ANALYST`, `ADMIN` | Requête acceptée, ou `401` / `403` |
| Limiter les connexions par IP | Client non authentifié | `429` au-delà du quota sur `/auth/login` et `/auth/refresh` |
| Limiter le débit par utilisateur | Utilisateur authentifié | `429` au-delà du quota de son rôle |
| Créer ou valider le `trace_id` | Tous | Identifiant présent dans les logs et la réponse |
| Router | Tous | Requête transmise avec `Authorization` et `X-Trace-Id` |
| Exposer les métriques | Prometheus | Débit, latence et erreurs par route, sur le port 9090 |

### Ordre de traitement d'une requête

L'ordre compte : le `trace_id` doit exister **avant** la sécurité, pour que même une réponse `401` le porte.

| # | Étape | Type Spring | Pourquoi à cette place |
| --- | --- | --- | --- |
| 1 | `TraceIdFilter` | `WebFilter`, priorité la plus haute | Les erreurs de sécurité doivent déjà avoir un `traceId` |
| 2 | CORS | Configuration de sécurité | Les requêtes de pré-vérification du navigateur ne portent pas de token |
| 3 | Sécurité : chemin, JWT, rôle | `SecurityWebFilterChain` | Refuser avant de dépenser des ressources |
| 4 | `LoginRateLimitFilter` | `GlobalFilter` | Uniquement `/auth/login` et `/auth/refresh`, clé = IP |
| 5 | `RateLimitFilter` | `GlobalFilter` | Tout le reste, clé = identifiant utilisateur |
| 6 | Limite de taille | Filtre `RequestSize` par défaut | Refuser un corps trop gros avant de le transmettre |
| 7 | Routage | Routes de `application.yml` | Choix du service par préfixe |
| 8 | `ServedByFilter` | `GlobalFilter` sur la réponse | Démonstration du load balancing, activé par option |

### Diagramme de classes

```mermaid
classDiagram
    class SecurityConfig {
        +securityWebFilterChain(http) SecurityWebFilterChain
        +corsSource() CorsConfigurationSource
    }
    class PublicKeyStore {
        +load(directory) Map
        +findByKid(kid) RSAPublicKey
    }
    class JwtDecoderConfig {
        +reactiveJwtDecoder(store) ReactiveJwtDecoder
    }
    class RoleClaimConverter {
        +convert(jwt) Mono
    }
    class TraceIdFilter {
        +filter(exchange, chain) Mono
        -isValid(candidate) boolean
        -generate() String
    }
    class ClientIpResolver {
        +resolve(exchange) String
    }
    class LoginRateLimitFilter {
        +filter(exchange, chain) Mono
    }
    class RateLimitFilter {
        +filter(exchange, chain) Mono
        -bucketFor(subject, role) Bucket
    }
    class RateLimitProperties {
        +perMinute : int
        +systemPerMinute : int
        +loginPerMinute : int
    }
    class ServedByFilter {
        +filter(exchange, chain) Mono
    }
    class GatewayErrorHandler {
        +handle(exchange, ex) Mono
    }
    class ErrorResponse {
        <<record, fraud-common-core>>
        +timestamp
        +status
        +error
        +message
        +path
        +traceId
    }
    SecurityConfig --> JwtDecoderConfig
    SecurityConfig --> RoleClaimConverter
    JwtDecoderConfig --> PublicKeyStore
    LoginRateLimitFilter --> ClientIpResolver
    LoginRateLimitFilter --> RateLimitProperties
    RateLimitFilter --> RateLimitProperties
    GatewayErrorHandler --> ErrorResponse
    SecurityConfig --> GatewayErrorHandler
```

| Classe | Responsabilité |
| --- | --- |
| `PublicKeyStore` | Charge toutes les clés publiques d'un dossier monté (`k1.pem`, `k2.pem`) et les indexe par `kid`. C'est ce qui permet la rotation sans coupure |
| `JwtDecoderConfig` | Construit le décodeur qui choisit la clé selon le `kid` de l'en-tête et impose RS256 |
| `RoleClaimConverter` | Transforme la claim `role` en autorité `ROLE_<role>` |
| `TraceIdFilter` | Accepte le `X-Trace-Id` du client seulement s'il respecte `^[A-Fa-f0-9-]{16,36}$`, sinon en génère un |
| `ClientIpResolver` | Lit `X-Forwarded-For` en ne faisant confiance qu'à l'Ingress (un seul proxy) |
| `RateLimitFilter` | Un seau de jetons par utilisateur, avec un quota distinct pour le rôle `SYSTEM` |
| `LoginRateLimitFilter` | Un seau par IP cliente, plus strict, pour la connexion et le rafraîchissement |
| `GatewayErrorHandler` | Convertit toute exception en `ErrorResponse`, sans trace de pile |

### Règles de conception

| ID | Règle | Test |
| --- | --- | --- |
| GW-R1 | Tout chemin non listé dans la configuration est refusé (`denyAll`) | `GET /inconnu` avec un token valide : refusé |
| GW-R2 | Seuls `/auth/login`, `/auth/refresh` et `/actuator/health/**` sont publics | Les autres chemins sans token : `401` |
| GW-R3 | Seul RS256 est accepté. Le `kid` choisit la clé. Un `kid` inconnu ou absent donne `401` | Token `alg: none`, token signé par une autre clé, token sans `kid` : `401` |
| GW-R4 | `/audit/**` exige le rôle `ADMIN` dès la Gateway. Les autres droits fins restent dans les services | `ANALYST` sur `/audit` : `403` |
| GW-R5 | `Authorization` est transmis tel quel. Les en-têtes `X-User-*` envoyés par le client sont supprimés | Un `X-User-Role: ADMIN` envoyé n'atteint jamais le service |
| GW-R6 | `X-Trace-Id` invalide est remplacé. Il est toujours renvoyé dans la réponse, y compris sur les erreurs | Valeur avec saut de ligne : remplacée, présente sur un `401` |
| GW-R7 | Quota par utilisateur (clé = `sub`), avec un quota distinct et plus élevé pour `SYSTEM`, tous configurables | Dépassement : `429` avec `Retry-After` |
| GW-R8 | Le quota de connexion s'applique par IP cliente réelle, jamais par IP de l'Ingress, et ne s'applique qu'à `/auth/login` et `/auth/refresh` | Deux clients différents ne partagent pas le même quota |
| GW-R9 | Corps de requête limité en taille, en-têtes aussi | Corps trop gros : `413` |
| GW-R10 | Aucun retry automatique sur `POST` | Service aval arrêté : une seule tentative |
| GW-R11 | Délais de connexion et de réponse courts et configurables | Service lent : `504`. Service arrêté : `503` |
| GW-R12 | Toute erreur suit `ErrorResponse`. Aucune trace de pile n'est renvoyée | Tous les cas d'erreur : même structure |
| GW-R13 | Actuator sur le port 9090, limité à `health` et `prometheus` | `/actuator/env` sur 8080 et sur 9090 : `404` |
| GW-R14 | `X-Served-By` (nom du pod) n'est ajouté que si l'option de démonstration est activée, parce qu'il révèle l'infrastructure | Option désactivée : en-tête absent |
| GW-R15 | Origines CORS lues dans une variable d'environnement, jamais `*` | Origine non autorisée : requête bloquée |
| GW-R16 | La readiness dépend seulement de l'état de l'application, jamais des services aval | `auth-service` arrêté : la Gateway reste prête |

### Routes

| Préfixe | Cible | Accès |
| --- | --- | --- |
| `/api/v1/auth/**` | `auth-service` | `login` et `refresh` publics, le reste avec JWT |
| `/api/v1/transactions/**` | `transaction-service` | JWT |
| `/api/v1/review-cases/**`, `/api/v1/decision-rules/**`, `/api/v1/risk-decisions/**` | `risk-management-service` | JWT |
| `/api/v1/customers/**` | `customer-service` | JWT |
| `/api/v1/audit/**` | `audit-service` | JWT et `ADMIN` |
| `/api/v1/notifications/**` | `notification-service` | JWT |

`/internal/**` n'est jamais routé : le webhook d'alertes n'est joignable qu'à l'intérieur du cluster.

### Erreurs

| Situation | Code | `error` |
| --- | --- | --- |
| Token absent, expiré, signature ou `kid` invalide | `401` | `UNAUTHORIZED` |
| Rôle insuffisant | `403` | `FORBIDDEN` |
| Aucune route | `404` | `NOT_FOUND` |
| Corps trop gros | `413` | `VALIDATION_ERROR` |
| Quota dépassé | `429` | `RATE_LIMITED` |
| Service aval injoignable | `503` | `UPSTREAM_UNAVAILABLE` |
| Service aval trop lent | `504` | `UPSTREAM_TIMEOUT` |

### Configuration par variables d'environnement

| Variable | Rôle |
| --- | --- |
| `AUTH_URL`, `TRANSACTION_URL`, `RISK_URL`, `CUSTOMER_URL`, `AUDIT_URL`, `NOTIFICATION_URL` | Adresse de chaque service aval |
| `JWT_PUBLIC_KEYS_DIR` | Dossier monté contenant une clé publique par `kid` |
| `RATE_LIMIT_PER_MINUTE`, `RATE_LIMIT_SYSTEM_PER_MINUTE`, `LOGIN_RATE_LIMIT_PER_MINUTE` | Trois quotas |
| `MAX_REQUEST_BYTES` | Taille maximale du corps |
| `CORS_ALLOWED_ORIGINS` | Origines du dashboard, séparées par des virgules |
| `GATEWAY_EXPOSE_SERVED_BY` | `true` seulement pour la démonstration |

## 3. auth-service

### Rôle et frontières

`auth-service` est la **seule source de vérité sur les identités** : il connaît les mots de passe, il est le seul à posséder la clé privée, et il est le seul à émettre des tokens. Tout le système en dépend pour **se connecter**, mais pas pour **fonctionner** : les autres services valident les tokens sans l'appeler.

| Il fait | Il ne fait pas |
| --- | --- |
| Vérifier les identifiants et émettre access et refresh tokens | Valider les tokens des autres services à chaque requête |
| Gérer le cycle de vie des comptes (création, activation, désactivation) | Décider des droits métier d'un endpoint d'un autre service |
| Faire tourner les refresh tokens et détecter leur rejeu | Stocker un token en clair |
| Publier les événements d'administration | Gérer les clients : un client n'est pas un utilisateur |

### Cas d'utilisation

```mermaid
flowchart LR
    ANO(["Client non authentifié"])
    USR(["SYSTEM, ANALYST, ADMIN"])
    ADM(["ADMIN"])
    BOO(["Démarrage du service"])
    subgraph AUTH["auth-service"]
        U1(["Se connecter"])
        U2(["Rafraîchir le token"])
        U3(["Se déconnecter"])
        U4(["Créer un utilisateur"])
        U5(["Activer ou désactiver un utilisateur"])
        U6(["Lister les utilisateurs"])
        U7(["Créer les comptes initiaux"])
        U8(["Publier un événement d'administration"])
        U9(["Révoquer les refresh tokens"])
    end
    ANO --- U1
    ANO --- U2
    USR --- U3
    ADM --- U4
    ADM --- U5
    ADM --- U6
    BOO --- U7
    U4 -. inclut .-> U8
    U5 -. inclut .-> U8
    U5 -. inclut .-> U9
    U3 -. inclut .-> U9
    U2 -. étend .-> U9
```

| Cas d'utilisation | Résultat |
| --- | --- |
| Se connecter | Une paire de tokens, ou `401` avec un message unique |
| Rafraîchir | Nouvelle paire, ancien refresh token révoqué. Un token déjà révoqué qui revient révoque tous ceux de l'utilisateur |
| Se déconnecter | Le refresh token présenté est révoqué |
| Créer un utilisateur | `ADMIN` seul. Événement `user.created` |
| Activer ou désactiver | `ADMIN` seul. Événement `user.status_changed` si la valeur change. Désactivation : tous ses refresh tokens sont révoqués |
| Créer les comptes initiaux | `ADMIN`, `ANALYST` et `SYSTEM` créés s'ils n'existent pas, mots de passe lus dans l'environnement |

### États

Un compte est actif ou inactif. Un refresh token a un cycle de vie court, dont les étapes se déduisent de deux champs (`revoked` et `expires_at`) sans colonne d'état.

```mermaid
stateDiagram-v2
    [*] --> ACTIF : création par un ADMIN
    ACTIF --> INACTIF : désactivation, refresh tokens révoqués
    INACTIF --> ACTIF : réactivation
```

```mermaid
stateDiagram-v2
    [*] --> VALIDE : émis à la connexion ou au rafraîchissement
    VALIDE --> REVOQUE : rotation, déconnexion, désactivation du compte, ou rejeu d'un token de la même série
    VALIDE --> EXPIRE : date d'expiration atteinte
    REVOQUE --> [*]
    EXPIRE --> [*]
```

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
        +activate() boolean
        +deactivate() boolean
    }
    class Role {
        <<enumeration>>
        SYSTEM
        ANALYST
        ADMIN
    }
    class RefreshToken {
        -Long id
        -Long userId
        -String tokenHash
        -Instant expiresAt
        -boolean revoked
        +isUsable(now) boolean
    }
    class AuthController {
        +login(LoginRequest) TokenResponse
        +refresh(RefreshRequest) TokenResponse
        +logout(RefreshRequest) void
    }
    class UserAdminController {
        +create(CreateUserRequest) UserDto
        +list(page) Page
        +setStatus(id, StatusRequest) UserDto
    }
    class AuthService {
        +login(email, password) TokenResponse
        +refresh(rawToken) TokenResponse
        +logout(rawToken) void
    }
    class UserAdminService {
        +create(request, actorId) User
        +setStatus(id, active, actorId) User
    }
    class RefreshTokenService {
        +issue(user) String
        +rotate(rawToken) RotationResult
        +revokeAllFor(userId) int
    }
    class JwtService {
        +generateAccessToken(user) String
    }
    class SigningKeyProvider {
        +privateKey() RSAPrivateKey
        +publicKey() RSAPublicKey
        +kid() String
    }
    class PasswordService {
        +encode(raw) String
        +matches(raw, hash) boolean
        +matchesDummy(raw) void
    }
    class TokenHasher {
        +sha256(raw) String
        +newRawToken() String
    }
    class UserEventWriter {
        +userCreated(user, actorId) void
        +statusChanged(user, old, actorId) void
    }
    class OutboxWriter {
        <<fraud-common-web>>
        +write(routingKey, payload) void
    }
    class BootstrapRunner {
        +run(args) void
    }
    User --> Role
    RefreshToken --> User : appartient à
    AuthController --> AuthService
    UserAdminController --> UserAdminService
    AuthService --> PasswordService
    AuthService --> JwtService
    AuthService --> RefreshTokenService
    RefreshTokenService --> TokenHasher
    JwtService --> SigningKeyProvider
    UserAdminService --> RefreshTokenService
    UserAdminService --> UserEventWriter
    UserEventWriter --> OutboxWriter
    BootstrapRunner --> UserAdminService
```

| Classe | Responsabilité |
| --- | --- |
| `SigningKeyProvider` | Charge la clé privée depuis un fichier monté et expose le `kid` de la clé courante |
| `PasswordService` | BCrypt. `matchesDummy` compare à un hash factice quand l'email est inconnu, pour que la durée de réponse ne révèle rien |
| `TokenHasher` | Génère un refresh token de 256 bits avec `SecureRandom` et calcule son SHA-256 |
| `RefreshTokenService` | Seule classe qui crée, remplace ou révoque des refresh tokens |
| `UserEventWriter` | Écrit l'événement dans l'outbox **dans la transaction de l'opération** |
| `BootstrapRunner` | Crée les trois comptes initiaux au démarrage, de façon idempotente |

### Règles de conception

| ID | Règle | Test |
| --- | --- | --- |
| AUTH-R1 | Les mots de passe sont hashés avec BCrypt. Ils ne sont jamais renvoyés ni journalisés | Aucune réponse ni ligne de log ne contient le mot de passe ou son hash |
| AUTH-R2 | L'email est mis en minuscules avant écriture. L'unicité est insensible à la casse | `Amina@x.ma` puis `amina@x.ma` : `409` |
| AUTH-R3 | Email inconnu, mauvais mot de passe et compte désactivé donnent la même réponse `401`, avec une durée comparable | Trois requêtes, corps identiques |
| AUTH-R4 | L'access token est signé en RS256, avec `kid`, et porte `iss`, `sub`, `email`, `role`, `iat`, `exp`. Sa durée est configurable et courte | Token décodé avec la clé publique : claims attendues |
| AUTH-R5 | Le refresh token est une valeur aléatoire opaque de 256 bits, stockée uniquement sous forme de SHA-256 | Aucune colonne ne contient le token en clair |
| AUTH-R6 | Chaque rafraîchissement révoque l'ancien token et en émet un nouveau **dans la même transaction** | L'ancien token échoue après usage |
| AUTH-R7 | Un token déjà révoqué qui est présenté révoque tous les refresh tokens de l'utilisateur et renvoie `401` | Rejeu : tous les tokens de l'utilisateur sont révoqués |
| AUTH-R8 | Désactiver un compte révoque tous ses refresh tokens dans la même transaction. Ses access tokens restent valides jusqu'à leur expiration | Après désactivation, `refresh` échoue |
| AUTH-R9 | Un `ADMIN` ne peut pas désactiver son propre compte ni le dernier `ADMIN` actif (`409`) | Les deux cas renvoient `409` |
| AUTH-R10 | Seul un `ADMIN` crée un compte et choisit son rôle. Le rôle ne vient jamais d'un autre acteur | `ANALYST` qui crée un compte : `403` |
| AUTH-R11 | Le mot de passe respecte une longueur minimale configurable | Mot de passe trop court : `400` avec le champ en cause |
| AUTH-R12 | `user.created` et `user.status_changed` s'écrivent dans l'outbox dans la même transaction que la donnée. Rien n'est publié si rien ne change. Le payload ne contient ni email ni nom | Créer un compte : une ligne d'outbox. Désactiver un compte déjà inactif : aucune |
| AUTH-R13 | Les comptes initiaux sont créés au démarrage s'ils n'existent pas, avec des mots de passe lus dans l'environnement. Deux démarrages ne créent rien de plus | Démarrer deux fois : trois comptes |
| AUTH-R14 | La clé privée n'existe que dans ce service. Elle se lit depuis un fichier monté, jamais depuis le dépôt ni l'image | `gitleaks` en CI. Aucune clé dans l'image |
| AUTH-R15 | La déconnexion révoque le refresh token présenté. Une déconnexion répétée renvoie aussi `204` | Deux appels de suite : `204` les deux fois |

### Interfaces

| Méthode et chemin | Rôle | Corps | Succès | Erreurs |
| --- | --- | --- | --- | --- |
| `POST /api/v1/auth/login` | public | `email`, `password` | `200` `accessToken`, `refreshToken`, `tokenType`, `expiresIn` | `400`, `401`, `429` |
| `POST /api/v1/auth/refresh` | public | `refreshToken` | `200` nouvelle paire | `401`, `429` |
| `POST /api/v1/auth/logout` | JWT | `refreshToken` | `204` | `401` |
| `POST /api/v1/auth/users` | `ADMIN` | `email`, `password`, `role` | `201` utilisateur sans mot de passe | `400`, `403`, `409` |
| `GET /api/v1/auth/users` | `ADMIN` | aucun | `200` page | `403` |
| `PATCH /api/v1/auth/users/{id}/status` | `ADMIN` | `active` | `200` | `403`, `404`, `409` |

| Événement publié | Clé de routage | Contenu |
| --- | --- | --- |
| Utilisateur créé | `user.created` | `user_id`, `role`, `created_by` |
| Statut modifié | `user.status_changed` | `user_id`, `old_active`, `new_active`, `changed_by` |

### Cas limites

| Cas | Comportement | Raison |
| --- | --- | --- |
| Deux rafraîchissements simultanés avec le même token | Le premier réussit. Le second est traité comme un rejeu : tous les tokens de l'utilisateur sont révoqués | La mise à jour atomique `revoked = false` vers `true` ne réussit qu'une fois. Un client légitime peut ainsi être déconnecté : **le dashboard doit sérialiser ses appels de rafraîchissement** |
| Rafraîchissement d'un compte désactivé | `401` | La désactivation révoque déjà les tokens, et la vérification de `active` ajoute une seconde barrière |
| Désactivation d'un compte pendant que son access token circule | Le token reste valide jusqu'à `exp` | Choix de l'ADR-02, atténué par une durée courte. À écrire comme limite |
| Création d'un compte `SYSTEM` | Autorisée à `ADMIN`, auditée comme les autres | C'est le compte du simulateur |
| Clé privée absente ou illisible au démarrage | Le service refuse de démarrer | Mieux vaut un échec visible qu'un service qui émet des tokens invalides |

### Configuration

| Variable | Rôle |
| --- | --- |
| `JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH`, `JWT_SIGNING_KID` | Clé de signature courante et son identifiant |
| `JWT_ACCESS_TTL_MINUTES`, `JWT_REFRESH_TTL_DAYS` | Durées de vie |
| `PASSWORD_MIN_LENGTH` | Longueur minimale |
| `BOOTSTRAP_ADMIN_PASSWORD`, `BOOTSTRAP_ANALYST_PASSWORD`, `BOOTSTRAP_SYSTEM_PASSWORD` | Mots de passe initiaux |
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `RABBIT_HOST`, `RABBIT_USER`, `RABBIT_PASSWORD` | Infrastructure |

## 4. customer-service

### Rôle et frontières

`customer-service` est le **référentiel des clients** et le gardien de leur **profil de risque**. Il est à la fois sur le chemin critique de chaque paiement (la Personne A l'appelle pour vérifier qu'un client existe) et consommateur d'événements (il compte les décisions pour construire le profil). C'est aussi le seul service de ta partie qui est consommateur **et** producteur : c'est celui qui demande le plus de rigueur.

| Il fait | Il ne fait pas |
| --- | --- |
| Dire si un client existe, vite | Authentifier un client : un client n'a pas de compte |
| Tenir à jour compteurs et niveau de risque | Décider d'une transaction : le niveau de risque est une information pour l'analyste |
| Publier les créations et modifications de clients | Stocker autre chose que l'identité minimale du client |
| Ignorer les événements déjà traités | Supprimer un client |

### Cas d'utilisation

```mermaid
flowchart LR
    SYS(["SYSTEM, appelé par transaction-service"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    EVT(["Événement transaction.evaluated"])
    subgraph CUS["customer-service"]
        U1(["Créer un client"])
        U2(["Modifier un client"])
        U3(["Consulter un client"])
        U4(["Lister les clients"])
        U5(["Consulter le profil de risque"])
        U6(["Mettre à jour le profil de risque"])
        U7(["Ignorer un événement déjà traité"])
        U8(["Publier un événement d'administration"])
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
    U6 -. inclut .-> U7
    U1 -. inclut .-> U8
    U2 -. inclut .-> U8
```

| Cas d'utilisation | Résultat |
| --- | --- |
| Consulter un client | `200`, ou `404` si le client est inconnu. C'est l'appel que `transaction-service` fait à chaque transaction |
| Créer un client | Client et profil de risque créés ensemble. Événement `customer.created` |
| Modifier un client | `customer.updated` avec la **liste des champs modifiés**, seulement si quelque chose a changé |
| Mettre à jour le profil de risque | Compteurs incrémentés, niveau recalculé, une seule fois par événement |

### Niveau de risque

Le niveau ne baisse jamais : les compteurs ne font qu'augmenter, et le niveau est une fonction de ces compteurs. Une remise à zéro automatique n'est pas prévue (limite à écrire dans le rapport).

```mermaid
stateDiagram-v2
    [*] --> LOW : création du client
    LOW --> MEDIUM : seuil moyen d'alertes atteint
    MEDIUM --> HIGH : seuil haut d'alertes atteint
    HIGH --> [*]
```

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
        -Instant updatedAt
        +changedFields(update) List
        +apply(update) void
    }
    class CustomerRiskProfile {
        -Long id
        -RiskLevel riskLevel
        -int transactionCount
        -int alertCount
        -Instant updatedAt
        +registerDecision(decision) void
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
    class ProcessedEvent {
        -String eventId
        -Instant processedAt
    }
    class CustomerController {
        +create(CreateCustomerRequest) CustomerDto
        +update(customerId, UpdateCustomerRequest) CustomerDto
        +get(customerId) CustomerDto
        +list(filter, page) Page
        +riskProfile(customerId) RiskProfileDto
    }
    class CustomerService {
        +create(request, actorId) Customer
        +update(customerId, request, actorId) Customer
        +find(customerId) Customer
    }
    class RiskProfileService {
        +applyEvaluation(event) void
    }
    class RiskLevelPolicy {
        +levelFor(profile) RiskLevel
    }
    class TransactionEvaluatedListener {
        +onEvent(envelope) void
    }
    class CustomerEventWriter {
        +created(customer, actorId) void
        +updated(customer, fields, actorId) void
    }
    class OutboxWriter {
        <<fraud-common-web>>
        +write(routingKey, payload) void
    }
    Customer "1" --> "1" CustomerRiskProfile
    Customer --> Segment
    CustomerRiskProfile --> RiskLevel
    CustomerController --> CustomerService
    CustomerService --> CustomerEventWriter
    CustomerEventWriter --> OutboxWriter
    TransactionEvaluatedListener --> RiskProfileService
    RiskProfileService --> RiskLevelPolicy
    RiskProfileService --> ProcessedEvent
```

| Classe | Responsabilité |
| --- | --- |
| `RiskLevelPolicy` | Fonction pure : à partir des compteurs et des seuils configurés, renvoie le niveau. Se teste sans base ni Spring |
| `RiskProfileService` | Seule classe qui modifie un profil. Porte l'anti-doublon et le verrou |
| `Customer.changedFields` | Compare l'état actuel et la mise à jour demandée, renvoie les **noms** des champs différents |
| `CustomerEventWriter` | Écrit l'événement dans l'outbox dans la transaction de l'opération |

### Règles de conception

| ID | Règle | Test |
| --- | --- | --- |
| CUS-R1 | `customerId` suit `C-` suivi de chiffres, est unique et **ne change jamais** : un `PUT` ne le modifie pas | Doublon : `409`. `PUT` avec un autre identifiant dans le corps : ignoré ou `400` |
| CUS-R2 | `country` est un code de deux lettres majuscules, `segment` une des trois valeurs | Pays de trois lettres : `400` avec le champ en cause |
| CUS-R3 | `GET /customers/{id}` lit par l'index unique, sans charger le profil. Client inconnu : `404` | Test de charge S2 sans dégradation anormale |
| CUS-R4 | Créer un client crée son profil (`LOW`, compteurs à zéro) dans la même transaction | Après création, le profil existe |
| CUS-R5 | Un `PUT` qui ne change rien répond `200` et ne publie rien | Même corps deux fois : une seule entrée d'outbox |
| CUS-R6 | `customer.created` et `customer.updated` s'écrivent dans l'outbox dans la même transaction. Le payload contient `customer_id`, l'auteur et les **noms** des champs modifiés, jamais leurs valeurs | Le nom du client est absent de l'événement |
| CUS-R7 | L'auteur d'un changement vient de la claim `sub` du JWT, jamais du corps | Un `createdBy` envoyé dans le corps est ignoré |
| CUS-R8 | Traitement de `transaction.evaluated` en une seule transaction : insertion dans `processed_events` avec `ON CONFLICT DO NOTHING`, puis, si une ligne a été insérée, verrou d'écriture sur le profil, incrément, recalcul. L'acquittement vient après la validation | Même événement deux fois : un seul incrément |
| CUS-R9 | `transaction_count` augmente à chaque événement, `alert_count` aussi quand la décision est `BLOCK` ou `REVIEW` | Trois événements `APPROVE`, `REVIEW`, `BLOCK` : 3 et 2 |
| CUS-R10 | Le niveau suit `RiskLevelPolicy`, avec des seuils lus dans l'environnement et documentés dans le rapport | Seuil atteint : niveau attendu |
| CUS-R11 | Un événement pour un client inconnu est une erreur de données : rejet sans remise en file, message dans la file d'échecs | Client inconnu : message dans `customer-profile.q.dlq` |
| CUS-R12 | Une erreur d'infrastructure (base indisponible) fait réessayer le consommateur sans limite, avec un intervalle plafonné. Aucun message n'est perdu ni envoyé en file d'échecs | Base arrêtée une minute : tous les événements sont comptés après le retour |
| CUS-R13 | Deux événements simultanés du même client sont tous deux comptés | Test avec deux threads |
| CUS-R14 | Aucun nom de client dans les logs ni dans les événements | Revue des logs d'un scénario complet |
| CUS-R15 | La readiness dépend de l'application et de la base, **pas de RabbitMQ** : une panne du broker ne doit pas retirer ce service du trafic de paiement | RabbitMQ arrêté : `GET /customers/{id}` répond toujours |

### Interfaces

| Méthode et chemin | Rôle | Succès | Erreurs |
| --- | --- | --- | --- |
| `POST /api/v1/customers` | `ADMIN` | `201` | `400`, `403`, `409` |
| `PUT /api/v1/customers/{customerId}` | `ADMIN` | `200` | `400`, `403`, `404` |
| `GET /api/v1/customers/{customerId}` | `SYSTEM`, `ANALYST`, `ADMIN` | `200` | `404` |
| `GET /api/v1/customers` | `ANALYST`, `ADMIN` | `200` page, filtres `segment` et `riskLevel` | `400`, `403` |
| `GET /api/v1/customers/{customerId}/risk-profile` | `SYSTEM`, `ANALYST`, `ADMIN` | `200` | `404` |

| Événement | Sens | Clé de routage | Contenu |
| --- | --- | --- | --- |
| Client créé | Publié | `customer.created` | `customer_id`, `created_by` |
| Client modifié | Publié | `customer.updated` | `customer_id`, `changed_fields`, `updated_by` |
| Transaction évaluée | Consommé | `transaction.evaluated` (file `customer-profile.q`) | `customer_id`, `decision`, `event_id` |

### Cas limites

| Cas | Comportement | Raison |
| --- | --- | --- |
| Suppression d'un client | **Non prévue** : il n'y a pas d'endpoint `DELETE` | L'audit et les décisions référencent déjà l'identifiant. Le droit à l'effacement n'est pas couvert, à écrire comme limite |
| Événement arrivé avant la fin de la transaction de création | Ne peut pas arriver : le service de A vérifie l'existence du client avant d'évaluer | Contrat entre les deux services |
| Rejeu d'un même événement après une panne du broker | Compté une fois | `processed_events` |
| Doublon de création en parallèle | Un seul réussit, l'autre reçoit `409` | Contrainte d'unicité sur `customer_id` |
| Lecture pendant une mise à jour du profil | Valeur d'avant ou d'après, jamais mélangée | Transaction et verrou d'écriture |

### Configuration

| Variable | Rôle |
| --- | --- |
| `RISK_MEDIUM_THRESHOLD`, `RISK_HIGH_THRESHOLD` | Seuils d'alertes pour les niveaux `MEDIUM` et `HIGH` |
| `PAGE_MAX_SIZE` | Taille maximale d'une page |
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `RABBIT_HOST`, `RABBIT_USER`, `RABBIT_PASSWORD` | Infrastructure |
| `SEED_ENABLED` | Charge les 500 clients de démonstration (`C-0` à `C-499`), jamais en production |

## 5. audit-service

### Rôle et frontières

`audit-service` est la **mémoire du système** : il permet d'expliquer, des semaines plus tard, pourquoi une transaction a été bloquée, qui a changé les seuils et qui a créé un compte. Sa valeur repose sur une seule propriété : **le passé ne peut pas être réécrit**. Il n'appelle aucun autre service et ne participe jamais à une décision, donc sa panne ou sa lenteur n'affecte aucun paiement.

| Il fait | Il ne fait pas |
| --- | --- |
| Enregistrer chaque événement d'audit, une seule fois | Modifier ou supprimer une ligne, sous aucune forme |
| Ne retenir que les champs autorisés de chaque événement | Copier le payload tel quel : une donnée personnelle ajoutée par erreur par un producteur n'entre pas dans le journal |
| Restituer le journal et l'historique d'une transaction à un administrateur | Accepter une écriture par l'API : il n'a aucun endpoint d'écriture |
| Rejeter un message illisible vers la file d'échecs | Modifier une entrée pour corriger une erreur : une rectification passerait par une nouvelle entrée, donc par une nouvelle action (voir AUD-R12) |

### Cas d'utilisation

```mermaid
flowchart LR
    EVT(["Événements du backend"])
    ADM(["ADMIN"])
    subgraph AUD["audit-service"]
        U1(["Enregistrer un événement d'audit"])
        U2(["Retenir seulement les champs autorisés"])
        U3(["Ignorer un doublon"])
        U4(["Rejeter un message invalide"])
        U5(["Consulter le journal"])
        U6(["Retracer une transaction"])
    end
    EVT --- U1
    U1 -. inclut .-> U2
    U1 -. inclut .-> U3
    U1 -. étend .-> U4
    ADM --- U5
    ADM --- U6
```

| Cas d'utilisation | Résultat |
| --- | --- |
| Enregistrer un événement | Une ligne dans `audit_log`, avec acteur, action, objet et détails filtrés |
| Ignorer un doublon | Aucune écriture, acquittement, compteur de doublons incrémenté |
| Rejeter un message invalide | Pas de remise en file, le message va dans `audit.q.dlq` |
| Consulter le journal | Page filtrée par action, transaction et période, plus récent d'abord |
| Retracer une transaction | Toutes les entrées d'un même `transaction_id`, dans l'ordre chronologique |

### Correspondance événement, action et acteur

| Clé de routage | Action | `actor_type` et `actor` | `transaction_id` | Champs retenus dans `details_json` |
| --- | --- | --- | --- | --- |
| `transaction.evaluated` | `TRANSACTION_EVALUATED` | `SERVICE`, `risk-management-service` | oui | `decision`, `fraud_probability`, `uncertainty`, `model_version`, `rules_version`, `reason` |
| `review.completed` | `REVIEW_COMPLETED` | `USER`, `analyst` | oui | `case_id`, `final_decision`, `comment` |
| `rules.changed` | `RULES_CHANGED` | `USER`, `author` | non | `version`, anciens et nouveaux seuils |
| `user.created` | `USER_CREATED` | `USER`, `created_by` | non | `user_id`, `role` |
| `user.status_changed` | `USER_STATUS_CHANGED` | `USER`, `changed_by` | non | `user_id`, `old_active`, `new_active` |
| `customer.created` | `CUSTOMER_CREATED` | `USER`, `created_by` | non | `customer_id` |
| `customer.updated` | `CUSTOMER_UPDATED` | `USER`, `updated_by` | non | `customer_id`, `changed_fields` |

### Diagramme de classes

```mermaid
classDiagram
    class AuditEntry {
        <<immutable>>
        -Long id
        -String eventId
        -Instant occurredAt
        -Instant recordedAt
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
        +onEvent(envelope) void
    }
    class AuditEventMapper {
        <<interface>>
        +supports(type) boolean
        +map(envelope) AuditDraft
    }
    class FieldWhitelist {
        +project(type, payload) Map
    }
    class AuditDraft {
        <<record>>
        +action
        +actorType
        +actor
        +transactionId
        +details
    }
    class AuditWriter {
        +insertIfAbsent(eventId, occurredAt, draft) boolean
    }
    class AuditQueryService {
        +search(filter, page) Page
        +trace(transactionId) List
    }
    class AuditController {
        +search(filter, page) Page
        +trace(transactionId) List
    }
    class AuditRepository {
        <<read-only interface>>
        +findAll(spec, pageable) Page
        +findByTransactionIdOrderByOccurredAtAscIdAsc(id) List
    }
    AuditEntry --> AuditAction
    AuditEntry --> ActorType
    AuditEventListener --> AuditEventMapper
    AuditEventMapper --> FieldWhitelist
    AuditEventMapper --> AuditDraft
    AuditEventListener --> AuditWriter
    AuditController --> AuditQueryService
    AuditQueryService --> AuditRepository
    note for AuditEventMapper "sept implémentations, une par clé de routage"
```

| Classe | Responsabilité |
| --- | --- |
| `FieldWhitelist` | Pour chaque type d'événement, ne garde que les champs de la liste blanche. **Une liste blanche protège mieux qu'une liste noire** : un champ ajouté demain par un producteur n'entre pas dans le journal tant que tu ne l'as pas autorisé |
| `AuditEventMapper` | Une implémentation par type : calcule l'action, l'acteur et les détails retenus |
| `AuditWriter` | Seule classe qui écrit : insertion native avec `ON CONFLICT (event_id) DO NOTHING`, renvoie si une ligne a été créée |
| `AuditRepository` | Étend `Repository` (et non `JpaRepository`) et ne déclare que des lectures : il n'existe pas de méthode de suppression à appeler par erreur |

### Règles de conception

| ID | Règle | Test |
| --- | --- | --- |
| AUD-R1 | `audit_log` est en ajout seul à trois niveaux : code (entité immuable, dépôt en lecture seule), déclencheur qui refuse `UPDATE`, `DELETE` et `TRUNCATE`, droits `SELECT` et `INSERT` seulement pour l'utilisateur applicatif | `UPDATE`, `DELETE`, `TRUNCATE` en SQL refusés, y compris par le propriétaire. `DELETE` avec `audit_app` refusé |
| AUD-R2 | L'application tourne avec `audit_app`. Les migrations tournent avec le propriétaire, dans un job séparé | Le pod applicatif ne détient pas le mot de passe du propriétaire |
| AUD-R3 | Chaque événement donne au plus une ligne : insertion avec `ON CONFLICT (event_id) DO NOTHING`, zéro ligne signifie doublon | Même `event_id` deux fois : une ligne |
| AUD-R4 | `details_json` est construit uniquement avec la liste blanche du type d'événement. Aucune feature de transaction, aucun email, aucun nom | Un événement contenant un champ `email` : le champ n'apparaît pas |
| AUD-R5 | `actor` est un identifiant, jamais un nom ni un email | Revue des lignes produites par chacun des sept types |
| AUD-R6 | `occurred_at` vient de l'enveloppe, `recorded_at` de l'horloge du service, les deux avec fuseau | Deux dates distinctes sur chaque ligne |
| AUD-R7 | Un message sans `event_id` ou `type`, ou de type inconnu, est une erreur de données : rejet sans remise en file, file d'échecs | Message invalide : pas de boucle, message dans `audit.q.dlq` |
| AUD-R8 | Une erreur d'infrastructure fait réessayer le consommateur sans limite, avec un intervalle plafonné, sans file d'échecs | Base arrêtée : aucune perte, reprise au retour |
| AUD-R9 | Les événements peuvent arriver dans le désordre : l'historique d'une transaction est trié par `occurred_at`, puis par `id` | Deux événements inversés : ordre chronologique restitué |
| AUD-R10 | Aucun endpoint d'écriture : ni `POST`, ni `PUT`, ni `PATCH`, ni `DELETE`. Lecture réservée à `ADMIN` | Ces verbes renvoient `405` ou `404` |
| AUD-R11 | `from` ne dépasse pas `to`, `size` est plafonné | `from` après `to` : `400` |
| AUD-R12 | Ajouter une action exige une migration (contrainte `CHECK`), un mapper, une entrée dans la liste blanche et un test | Action inconnue de la base : insertion refusée |
| AUD-R13 | `audit-service` n'appelle aucun autre service | Panne de tous les autres services : l'audit continue de consommer |

### Interfaces

| Méthode et chemin | Rôle | Succès | Erreurs |
| --- | --- | --- | --- |
| `GET /api/v1/audit` | `ADMIN` | `200` page. Filtres `action`, `transactionId`, `from`, `to` | `400`, `403` |
| `GET /api/v1/audit/transactions/{transactionId}` | `ADMIN` | `200` liste chronologique | `403`, `404` si aucune entrée |

### Cas limites

| Cas | Comportement | Raison |
| --- | --- | --- |
| Entrée erronée à corriger | Impossible à modifier. Une rectification passerait par une nouvelle entrée, donc par une nouvelle action (AUD-R12) | C'est ce qui lui donne sa valeur de preuve. Limite à écrire dans le rapport |
| Consultation du journal | Elle n'est pas elle-même auditée | Limite assumée à noter |
| Accumulation de messages pendant une panne | Traités dans l'ordre au retour, le retard est visible dans la métrique | Retard entre `occurred_at` et `recorded_at` |
| Rejeu d'un message de la file d'échecs | Sans effet si déjà enregistré | AUD-R3 |
| Volume du journal | Il grandit sans purge | L'index sur `occurred_at` garde les lectures rapides. La rétention est hors périmètre |

### Configuration

| Variable | Rôle |
| --- | --- |
| `DB_URL`, `DB_USER` (`audit_app`), `DB_PASSWORD` | Connexion applicative en lecture et insertion |
| `FLYWAY_URL`, `FLYWAY_USER` (propriétaire), `FLYWAY_PASSWORD` | Utilisés uniquement par le job de migration |
| `RABBIT_HOST`, `RABBIT_USER` (`svc-audit`), `RABBIT_PASSWORD` | Compte avec le seul droit de lire `audit.q` |
| `PAGE_MAX_SIZE` | Taille maximale d'une page |

## 6. notification-service

### Rôle et frontières

`notification-service` **prévient les humains** : il transforme les événements du backend et les alertes de supervision en notifications que l'équipe d'analystes voit dans le dashboard. Il ne décide de rien et n'est jamais appelé par un autre service : il réagit à des événements et à un webhook. Sa panne n'a donc aucun effet sur un paiement.

| Il fait | Il ne fait pas |
| --- | --- |
| Créer une notification quand une transaction est bloquée ou envoyée en revue | Décider quoi bloquer ou revoir |
| Créer une notification système à partir d'une alerte Prometheus | Appliquer des règles d'alerte : elles vivent dans Prometheus |
| Réessayer un envoi raté, puis isoler le message en échec | Gérer des préférences par analyste : l'état « lue » est partagé |
| Fournir la liste, le nombre de non-lues et le marquage « lue » au dashboard | Mettre des données personnelles dans un message |

### Cas d'utilisation

```mermaid
flowchart LR
    EVT(["Événements transaction.blocked et transaction.review"])
    ALM(["Alertmanager"])
    ANA(["ANALYST"])
    ADM(["ADMIN"])
    subgraph NOT["notification-service"]
        U1(["Créer une alerte BLOCK ou REVIEW"])
        U2(["Créer une alerte SYSTEM"])
        U3(["Ignorer un doublon"])
        U4(["Envoyer par les canaux actifs"])
        U5(["Réessayer un envoi raté"])
        U6(["Lister les notifications"])
        U7(["Compter les non-lues"])
        U8(["Marquer comme lue"])
        U9(["Purger les notifications lues anciennes"])
    end
    EVT --- U1
    ALM --- U2
    U1 -. inclut .-> U3
    U2 -. inclut .-> U3
    U1 -. inclut .-> U4
    U2 -. inclut .-> U4
    U5 -. étend .-> U4
    ANA --- U6
    ANA --- U7
    ANA --- U8
    ADM --- U6
    ADM --- U7
```

| Cas d'utilisation | Résultat |
| --- | --- |
| Créer une alerte BLOCK ou REVIEW | Une notification par événement. Les alertes `REVIEW` portent le numéro du dossier |
| Créer une alerte SYSTEM | Une notification par alerte déclenchée, jamais pour une alerte résolue |
| Réessayer | Un envoi qui échoue est réessayé un nombre limité de fois, puis le message va dans la file d'échecs |
| Compter les non-lues | Un nombre, pour le badge du dashboard, par une requête légère |

### États de livraison

Le statut décrit l'envoi par les canaux actifs. Il est indépendant de l'état « lue », qui est un indicateur booléen distinct.

```mermaid
stateDiagram-v2
    [*] --> PENDING : notification créée
    PENDING --> SENT : tous les canaux actifs ont réussi
    PENDING --> FAILED : un canal a échoué
    FAILED --> SENT : un réessai réussit
    FAILED --> FAILED : un réessai échoue
    FAILED --> [*] : essais épuisés, message en file d'échecs
    SENT --> [*]
```

### Diagramme de classes

```mermaid
classDiagram
    class Notification {
        -Long id
        -String eventId
        -NotificationType type
        -String transactionId
        -Long caseId
        -String message
        -DeliveryStatus status
        -boolean read
        -Instant createdAt
        -Instant sentAt
        +markSent(now) void
        +markFailed() void
        +markRead() boolean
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
        +onBlocked(envelope) void
        +onReview(envelope) void
    }
    class AlertWebhookController {
        +receive(AlertmanagerPayload) void
    }
    class WebhookTokenFilter {
        +doFilter(request, response, chain) void
    }
    class AlertMapper {
        +toDrafts(payload) List
        -eventIdFor(alert) String
    }
    class MessageFactory {
        +forBlocked(payload) String
        +forReview(payload) String
        +forAlert(alert) String
    }
    class NotificationService {
        +createIfAbsent(draft) Notification
        +deliver(notification) void
        +list(filter, page) Page
        +countUnread() long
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
        +list(filter, page) Page
        +unreadCount() CountDto
        +markRead(id) NotificationDto
    }
    class RetentionJob {
        +purgeOldRead() int
    }
    Notification --> NotificationType
    Notification --> DeliveryStatus
    NotificationListener --> MessageFactory
    NotificationListener --> NotificationService
    AlertWebhookController --> AlertMapper
    AlertWebhookController --> NotificationService
    AlertMapper --> MessageFactory
    WebhookTokenFilter --> AlertWebhookController
    NotificationService --> NotificationSender
    InAppSender ..|> NotificationSender
    EmailSender ..|> NotificationSender
    NotificationController --> NotificationService
    RetentionJob --> NotificationService
```

| Classe | Responsabilité |
| --- | --- |
| `MessageFactory` | Seul endroit où un texte de notification est construit, à partir d'**identifiants et de motifs** uniquement |
| `AlertMapper` | Transforme une alerte Alertmanager en notification, et calcule un identifiant d'événement stable à partir de l'empreinte et de la date de début de l'alerte |
| `WebhookTokenFilter` | Compare le jeton reçu au jeton attendu **en temps constant**, sans fuite d'information par la durée |
| `NotificationService.deliver` | Appelle chaque canal actif, met le statut à jour, lève une exception si un envoi échoue pour déclencher le réessai |
| `RetentionJob` | Supprime les notifications **lues** de plus d'un certain âge, jamais les non-lues |

### Règles de conception

| ID | Règle | Test |
| --- | --- | --- |
| NOT-R1 | `transaction.blocked` crée une notification `BLOCK`, `transaction.review` une notification `REVIEW` avec `case_id` | Un événement de chaque type : un type et un `caseId` attendus |
| NOT-R2 | Anti-doublon : insertion avec `ON CONFLICT (event_id) DO NOTHING`, relecture par `event_id`. Un statut déjà `SENT` signifie doublon, acquittement sans rien faire | Même événement deux fois : une ligne |
| NOT-R3 | Un échec d'envoi met le statut à `FAILED` et déclenche un réessai. Les essais sont bornés et configurables. Une fois épuisés, le message va dans la file d'échecs | Échec puis réussite : `SENT`, une ligne. Échec permanent : message dans `notification.q.dlq` |
| NOT-R4 | Le canal du dashboard est toujours actif : la ligne en base **est** la notification. Une notification `FAILED` à cause d'un autre canal reste visible dans la liste | Email en panne : la notification apparaît quand même dans `GET /notifications` |
| NOT-R5 | L'état « lue » est partagé par toute l'équipe. Le marquer deux fois renvoie `200` sans erreur | Deux `PATCH` de suite : `200` les deux fois |
| NOT-R6 | La liste est triée par date décroissante, filtrable par `unread` et `type`, avec une taille plafonnée. Le compteur de non-lues passe par un index | `GET` avec `unread=true` : seulement les non-lues |
| NOT-R7 | Le webhook `POST /internal/alerts` n'est jamais routé par la Gateway. Il exige un jeton secret comparé en temps constant et n'est joignable que depuis Alertmanager (NetworkPolicy) | Appel sans jeton ou avec un mauvais jeton : `401`. Appel via la Gateway : `404` |
| NOT-R8 | Seules les alertes au statut `firing` créent une notification. Une alerte résolue est ignorée | Une alerte `resolved` : aucune ligne |
| NOT-R9 | L'`event_id` d'une alerte est dérivé de son empreinte et de sa date de début : la même alerte renvoyée n'est créée qu'une fois, une nouvelle occurrence est une nouvelle notification | Même alerte deux fois : une ligne. Même alerte avec une autre date de début : deux lignes |
| NOT-R10 | Aucune donnée personnelle dans un message : identifiants de transaction et de dossier, motifs seulement. Le dashboard affiche le message comme **texte**, jamais comme HTML | Un message contenant `<script>` s'affiche tel quel |
| NOT-R11 | Le texte d'une alerte est tronqué à 500 caractères et débarrassé des caractères de contrôle | Annotation de 2000 caractères : message de 500 |
| NOT-R12 | Erreur de données (message illisible, champ obligatoire absent) : rejet sans remise en file, file d'échecs. Erreur d'infrastructure (base indisponible) : réessai sans limite, intervalle plafonné | Base arrêtée : aucune perte |
| NOT-R13 | Une tâche planifiée supprime les notifications lues de plus de `RETENTION_DAYS` jours, jamais les non-lues | Notification lue ancienne : supprimée. Non lue ancienne : conservée |
| NOT-R14 | Aucun service n'appelle `notification-service` de façon synchrone dans une opération métier | Service arrêté : aucune transaction ne change de comportement |
| NOT-R15 | La readiness dépend de l'application et de la base | Base arrêtée : le pod sort du trafic |

### Interfaces

| Méthode et chemin | Rôle | Succès | Erreurs |
| --- | --- | --- | --- |
| `GET /api/v1/notifications` | `ANALYST`, `ADMIN` | `200` page. Filtres `unread`, `type` | `400`, `403` |
| `GET /api/v1/notifications/unread-count` | `ANALYST`, `ADMIN` | `200` | `403` |
| `PATCH /api/v1/notifications/{id}/read` | `ANALYST`, `ADMIN` | `200` | `403`, `404` |
| `POST /internal/alerts` | Jeton d'Alertmanager | `204` | `401`, `400` |

| Événement | Sens | Clé de routage | Contenu lu |
| --- | --- | --- | --- |
| Transaction bloquée | Consommé | `transaction.blocked` | `transaction_id`, `reason` |
| Transaction en revue | Consommé | `transaction.review` | `transaction_id`, `case_id`, `reason` |

Le webhook reçoit le format standard d'Alertmanager : un tableau `alerts`, chacun avec `status`, `labels`, `annotations`, `startsAt` et `fingerprint`.

### Cas limites

| Cas | Comportement | Raison |
| --- | --- | --- |
| Alerte qui alterne entre déclenchée et résolue | Une notification par occurrence, jamais plus d'une par date de début | NOT-R9 |
| Pic de transactions en revue pendant un test de charge | Beaucoup de notifications : listes paginées, index, purge des lues | NOT-R6, NOT-R13 |
| Serveur d'email arrêté | Statut `FAILED`, réessais bornés, puis file d'échecs. Le dashboard continue d'afficher l'alerte | NOT-R3, NOT-R4 |
| RabbitMQ arrêté | Aucune nouvelle notification d'événement, le webhook et les lectures continuent | Séparation des deux sources |
| Webhook rejoué par Alertmanager | Pas de doublon | NOT-R9 |

### Configuration

| Variable | Rôle |
| --- | --- |
| `NOTIFICATIONS_EMAIL_ENABLED`, `MAIL_HOST`, `MAIL_PORT` | Canal email optionnel vers un serveur de test |
| `ALERT_WEBHOOK_TOKEN` | Jeton attendu par le webhook (Secret Kubernetes) |
| `SEND_MAX_ATTEMPTS` | Nombre d'essais d'un envoi avant la file d'échecs |
| `RETENTION_DAYS` | Âge au-delà duquel une notification lue est purgée |
| `PAGE_MAX_SIZE` | Taille maximale d'une page |
| `DB_URL`, `DB_USER`, `DB_PASSWORD`, `RABBIT_HOST`, `RABBIT_USER` (`svc-notification`), `RABBIT_PASSWORD` | Infrastructure |

## 7. Mécanismes communs

Ces éléments sont partagés par tes cinq services, et en partie par ceux de la Personne A. Les écrire une seule fois garantit que les cinq services se comportent de la même façon : une erreur a toujours la même forme, un message est toujours traité selon la même politique, un événement est toujours publié par le même chemin.

### Modules partagés

Trois modules, dont un seulement pour les tests :

| Module | Contenu | Utilisé par |
| --- | --- | --- |
| `fraud-common-core` | Modèle d'erreur, codes d'erreur, enveloppe d'événement, constantes (exchange, clés de routage, rôles), enveloppe de pagination. **Aucune dépendance à Spring MVC** | Tous les services, y compris la Gateway réactive |
| `fraud-common-web` | Filtre servlet de `trace_id`, gestionnaire d'erreurs unique, configuration du Resource Server JWT (plusieurs clés par `kid`), outbox, politique d'erreur des consommateurs, convertisseur JSON des messages, réglages par défaut | Tous les services sauf la Gateway |
| `fraud-test-support` (proposé) | Classes de base Testcontainers (PostgreSQL, RabbitMQ), générateur de JWT de test signé avec une clé de test, chargeur des exemples de `samples/events/` | Les tests de tous les services |

La séparation entre `core` et `web` existe parce que la Gateway est réactive : un filtre servlet n'y fonctionne pas.

```mermaid
classDiagram
    class ErrorResponse {
        <<core>>
        +timestamp
        +status
        +error
        +message
        +path
        +traceId
        +details
    }
    class ErrorCode {
        <<core, enumeration>>
        VALIDATION_ERROR
        UNAUTHORIZED
        FORBIDDEN
        NOT_FOUND
        CONFLICT
        RATE_LIMITED
        UPSTREAM_UNAVAILABLE
        UPSTREAM_TIMEOUT
        INTERNAL_ERROR
    }
    class EventEnvelope {
        <<core>>
        +eventId
        +type
        +schemaVersion
        +occurredAt
        +traceId
        +payload
    }
    class RoutingKeys {
        <<core, constants>>
    }
    class PageResponse {
        <<core>>
        +content
        +page
        +size
        +totalElements
        +totalPages
    }
    class TraceIdFilter {
        <<web>>
        +doFilter(request, response, chain) void
    }
    class GlobalExceptionHandler {
        <<web>>
        +handle(exception) ErrorResponse
    }
    class JwtSecurityConfig {
        <<web>>
        +jwtDecoder(keyStore) JwtDecoder
    }
    class OutboxEvent {
        <<web, entity>>
        -eventId
        -routingKey
        -payload
        -publishedAt
    }
    class OutboxWriter {
        <<web>>
        +write(routingKey, payload) void
    }
    class OutboxRelay {
        <<web>>
        +relayBatch() int
        +cleanup() int
    }
    class ConsumerErrorPolicy {
        <<web>>
        +retryTemplate() RetryTemplate
    }
    class MessageConverterConfig {
        <<web>>
        +jsonMessageConverter() MessageConverter
    }
    GlobalExceptionHandler --> ErrorResponse
    ErrorResponse --> ErrorCode
    OutboxWriter --> OutboxEvent
    OutboxRelay --> OutboxEvent
    OutboxWriter --> EventEnvelope
    OutboxRelay --> RoutingKeys
```

### Outbox

L'outbox garantit qu'un événement n'est jamais perdu : il s'écrit **dans la même transaction que la donnée**, puis un relais le publie. Le relais est écrit par la Personne A (lot L05) ; tu l'intègres dans `auth-service` et `customer-service`.

| Aspect | Conception |
| --- | --- |
| Écriture | `OutboxWriter.write` ajoute une ligne dans `outbox_events` **dans la transaction en cours**. Il échoue si aucune transaction n'est ouverte, pour qu'on ne puisse pas l'appeler hors transaction par erreur |
| Relais | Tâche planifiée qui lit un lot de lignes non publiées avec `FOR UPDATE SKIP LOCKED`, publie, **attend la confirmation du broker**, puis marque la ligne comme publiée |
| Plusieurs réplicas | `SKIP LOCKED` leur permet de relayer en parallèle sans publier deux fois la même ligne |
| Garantie | Au moins une fois : un arrêt entre la publication et le marquage publie deux fois. Tous les consommateurs sont idempotents |
| Ordre | Non garanti entre plusieurs réplicas. Aucun consommateur ne s'appuie sur l'ordre (l'audit trie par date) |
| Nettoyage | Une seconde tâche supprime les lignes publiées depuis plus de `OUTBOX_RETENTION_DAYS` jours |
| Supervision | Jauge `outbox_pending_events` (alerte si elle ne retombe pas à zéro), compteur `outbox_publish_failures_total` |

### Topologie RabbitMQ

La topologie est décrite **dans un seul fichier**, `definitions.json`, chargé au démarrage de RabbitMQ : vhost `fraud`, exchange, files avec leur file d'échecs, liaisons, comptes et permissions. Les services ne déclarent rien, ce qui évite les erreurs `PRECONDITION_FAILED` entre deux déclarations différentes, et leur retire le droit de créer des objets. Désactive la déclaration automatique côté Spring (`RabbitAdmin` à `autoStartup: false`). Le même fichier est monté dans Docker Compose pour que le local ressemble au cluster.

| Compte | Créer | Publier (exchange) | Consommer (file) | Clés de routage autorisées |
| --- | --- | --- | --- | --- |
| `svc-auth` | aucun droit | `fraud.events` | aucune | `user.*` |
| `svc-customer` | aucun droit | `fraud.events` | `customer-profile.q` | `customer.*` |
| `svc-audit` | aucun droit | rien | `audit.q` | sans objet |
| `svc-notification` | aucun droit | rien | `notification.q` | sans objet |
| `svc-risk` (A) | aucun droit | `fraud.events` | aucune | `transaction.*`, `review.*`, `rules.*` |
| `svc-transaction` (A) | aucun droit | rien | `transaction-review.q` | sans objet |

Le compte `guest` est supprimé. Extrait de structure du fichier :

```json
{
  "vhosts": [ { "name": "fraud" } ],
  "users": [ { "name": "svc-audit", "password_hash": "<hash>", "hashing_algorithm": "rabbit_password_hashing_sha256", "tags": [] } ],
  "permissions": [ { "user": "svc-audit", "vhost": "fraud", "configure": "^$", "write": "^$", "read": "^audit\\.q$" } ],
  "topic_permissions": [ { "user": "svc-auth", "vhost": "fraud", "exchange": "fraud.events", "write": "^user\\..*", "read": "^$" } ],
  "exchanges": [ { "name": "fraud.events", "vhost": "fraud", "type": "topic", "durable": true, "auto_delete": false, "internal": false, "arguments": {} } ],
  "queues": [ { "name": "audit.q", "vhost": "fraud", "durable": true, "auto_delete": false,
                "arguments": { "x-dead-letter-exchange": "fraud.events.dlx", "x-dead-letter-routing-key": "audit.q" } } ],
  "bindings": [ { "source": "fraud.events", "vhost": "fraud", "destination": "audit.q", "destination_type": "queue", "routing_key": "user.#", "arguments": {} } ]
}
```

Le fichier contient des hashs de mots de passe : en Kubernetes, il vient d'un Secret. Pour le produire, utilise `rabbitmqctl hash_password`.

### Politique d'erreur des consommateurs

Trois familles d'erreurs, trois comportements, identiques dans `audit`, `notification` et `customer` :

| Famille | Exemples | Comportement |
| --- | --- | --- |
| **Donnée** | Message illisible, champ obligatoire absent, client inconnu | Rejet immédiat sans remise en file, le message va dans la file d'échecs. Le réessayer ne le réparera jamais |
| **Infrastructure** | Base ou réseau indisponible | Réessai sans limite avec un intervalle croissant plafonné. Aucun message perdu, rien n'arrive en file d'échecs |
| **Livraison externe** | Serveur d'email arrêté | Nombre d'essais borné et configurable, puis file d'échecs |

En Spring, un `RetryTemplate` doté d'un `ExceptionClassifierRetryPolicy` choisit la politique selon le type de l'exception. Pour que cela fonctionne, **déclare tes propres exceptions** (`DataErrorException`, `DeliveryException`) et fais-les lever par le code métier, plutôt que de s'appuyer sur des exceptions techniques variées.

Chaque consommateur recopie le `trace_id` de l'enveloppe dans le contexte de journalisation (MDC) dès la réception : c'est ce qui permet de suivre une transaction de la Gateway jusqu'à l'audit dans les logs, malgré le passage par RabbitMQ.

### Convertisseur JSON des messages

Le convertisseur doit lire le type à partir du **paramètre de la méthode d'écoute** et non de l'en-tête de type écrit par l'expéditeur : la Personne A et toi n'avez pas les mêmes classes Java. Sans cela, la lecture échoue avec une erreur de classe introuvable. La stratégie de nommage des événements est `snake_case`, celle des API REST `camelCase`, avec un lecteur tolérant qui ignore les champs inconnus.

### Réglages imposés par le module commun

Un fichier de configuration par défaut dans `fraud-common-web` applique ces réglages à tous les services, pour qu'aucun service n'y déroge par oubli :

| Réglage | Valeur | Pourquoi |
| --- | --- | --- |
| `spring.jpa.hibernate.ddl-auto` | `validate` | Hibernate ne modifie jamais le schéma |
| `spring.jpa.open-in-view` | `false` | Pas de requêtes cachées hors transaction |
| Fuseau | UTC, avec `Instant` | Dates sans ambiguïté |
| `server.shutdown` | `graceful` | Aucune requête en cours coupée par un déploiement |
| `hikari.maximum-pool-size`, `minimum-idle` | 5 et 5 | Budget de connexions de la base |
| `hikari.connection-timeout` | 2 s | Échouer vite si le pool est plein |
| `management.endpoints.web.exposure.include` | `health,prometheus` | Jamais `env` ni `heapdump` |
| `management.endpoint.health.show-details` | `never` | Pas de fuite d'information |
| `server.error.include-stacktrace` | `never` | Aucune trace de pile dans une réponse |
| `FAIL_ON_UNKNOWN_PROPERTIES` | `false` | Lecteur tolérant |
| Format des logs | JSON avec `traceId` | Retrouver une transaction dans cinq services |

### Conventions de configuration

- Toute valeur qui change entre les environnements est une **variable d'environnement** en `MAJUSCULES_AVEC_TIRETS_BAS`.
- Une valeur par défaut est permise pour un réglage non sensible (`${PAGE_MAX_SIZE:50}`). **Un secret n'a jamais de valeur par défaut** : s'il manque, le service refuse de démarrer.
- Deux profils : `local` (Docker Compose, mots de passe de développement dans `.env`, jamais commité) et `k8s` (valeurs fournies par ConfigMap et Secret).
- Aucun fichier de configuration propre à un environnement n'est commité avec des secrets.

## 8. Dictionnaire de données

Quatre tables principales (`users`, `customers`, `audit_log`, `notifications`) et quatre tables techniques qui les protègent ou les alimentent. Toutes les dates sont en `TIMESTAMPTZ`, lues et écrites en UTC. Le schéma SQL complet est dans la conception finale de la partie B : ce dictionnaire en donne le sens, les règles et le cycle de vie.

### Qui écrit, qui lit

| Table | Base | Écrite par | Lue par | Compte de base |
| --- | --- | --- | --- | --- |
| `users` | `auth_db` | `auth-service` | `auth-service` | `auth_app` |
| `refresh_tokens` | `auth_db` | `auth-service` | `auth-service` | `auth_app` |
| `outbox_events` | `auth_db` | `auth-service` (écriture), relais (marquage) | relais | `auth_app` |
| `customers` | `customer_db` | `customer-service` | `customer-service` | `customer_app` |
| `customer_risk_profile` | `customer_db` | `customer-service` (consommateur) | `customer-service` | `customer_app` |
| `processed_events` | `customer_db` | `customer-service` (consommateur) | `customer-service` | `customer_app` |
| `outbox_events` | `customer_db` | `customer-service`, relais | relais | `customer_app` |
| `audit_log` | `audit_db` | `audit-service` (insertion seule) | `audit-service` | `audit_app` (`SELECT`, `INSERT`) |
| `notifications` | `notification_db` | `notification-service` | `notification-service` | `notification_app` |

Aucun service ne lit la base d'un autre : un lien entre deux bases est un identifiant (`customer_id`, `transaction_id`), jamais une clé étrangère.

### users

Les comptes qui peuvent se connecter au système. Un client n'y figure pas.

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire | Identifiant, repris dans la claim `sub` du JWT |
| `email` | `VARCHAR(255)` | Non nul, index unique sur `lower(email)` | Mis en minuscules avant écriture |
| `password_hash` | `VARCHAR(100)` | Non nul | Hash BCrypt, jamais renvoyé par l'API ni journalisé |
| `role` | `VARCHAR(20)` | Non nul, `CHECK` sur `SYSTEM`, `ANALYST`, `ADMIN` | Choisi uniquement par un `ADMIN` |
| `active` | `BOOLEAN` | Non nul, vaut `TRUE` par défaut | Un compte inactif ne peut ni se connecter ni rafraîchir |
| `created_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut |  |

**Invariant applicatif** : il reste toujours au moins un `ADMIN` actif (règle AUTH-R9). Une contrainte SQL ne l'exprime pas simplement, c'est donc le service qui le garantit, avec un test. **Cycle de vie** : un compte n'est jamais supprimé, il est désactivé.

### refresh\_tokens

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire |  |
| `user_id` | `BIGINT` | Non nul, clé étrangère vers `users` |  |
| `token_hash` | `CHAR(64)` | Non nul, unique | SHA-256 en hexadécimal. Le token en clair n'existe nulle part en base |
| `expires_at` | `TIMESTAMPTZ` | Non nul | Calculé à partir de `JWT_REFRESH_TTL_DAYS` |
| `revoked` | `BOOLEAN` | Non nul, `FALSE` par défaut | Passe à `TRUE` une seule fois, par une mise à jour atomique |
| `created_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut |  |

Index sur `user_id`, pour révoquer rapidement tous les tokens d'un utilisateur. **Cycle de vie** : une tâche planifiée supprime les lignes dont `expires_at` est dépassée depuis plus d'une journée. Un token expiré est de toute façon refusé, donc le supprimer ne change aucun comportement. Les lignes **révoquées mais non expirées restent**, parce que la détection de rejeu en a besoin.

### customers

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire | Interne, jamais exposé |
| `customer_id` | `VARCHAR(30)` | Non nul, unique | `C-` suivi de chiffres. **Immuable** après création. C'est la clé utilisée par tous les services |
| `full_name` | `VARCHAR(200)` | Non nul | Donnée personnelle : absente des événements, des logs et de l'audit |
| `country` | `CHAR(2)` | Non nul | Code ISO en majuscules |
| `segment` | `VARCHAR(20)` | Non nul, `CHECK` sur `RETAIL`, `PREMIUM`, `BUSINESS` |  |
| `created_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut |  |
| `updated_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut | Mis à jour par le service à chaque modification effective |

L'index unique sur `customer_id` sert la lecture rapide du chemin critique. **Cycle de vie** : pas de suppression (limite assumée sur le droit à l'effacement).

### customer\_risk\_profile

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire |  |
| `customer_ref` | `BIGINT` | Non nul, unique, clé étrangère vers `customers` | Relation un pour un |
| `risk_level` | `VARCHAR(10)` | Non nul, `LOW` par défaut, `CHECK` sur `LOW`, `MEDIUM`, `HIGH` | Recalculé par `RiskLevelPolicy`, ne baisse jamais |
| `transaction_count` | `INT` | Non nul, 0 par défaut | Ne décroît jamais |
| `alert_count` | `INT` | Non nul, 0 par défaut | Incrémenté pour `BLOCK` et `REVIEW`, ne décroît jamais |
| `updated_at` | `TIMESTAMPTZ` | Non nul |  |

La ligne est lue avec un **verrou d'écriture** (`SELECT ... FOR UPDATE`) pendant le traitement d'un événement, pour que deux événements du même client ne s'écrasent pas.

### processed\_events

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `event_id` | `VARCHAR(36)` | Clé primaire | Identifiant de l'événement traité |
| `processed_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut |  |

La clé primaire fait l'anti-doublon : l'insertion avec `ON CONFLICT DO NOTHING` renvoie zéro ligne si l'événement a déjà été traité. **Cycle de vie** : une tâche planifiée supprime les lignes anciennes. La durée de conservation (`PROCESSED_EVENTS_RETENTION_DAYS`) doit **dépasser le délai maximal de rejeu possible**, en particulier celui d'un message resté dans la file d'échecs : purger trop tôt rend un doublon possible.

### outbox\_events (dans `auth_db` et `customer_db`)

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire | Sert à lire dans l'ordre |
| `event_id` | `UUID` | Non nul, unique | Repris dans l'enveloppe publiée |
| `routing_key` | `VARCHAR(100)` | Non nul | Par exemple `user.created` |
| `payload` | `JSONB` | Non nul | Enveloppe complète, sans donnée personnelle |
| `created_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut |  |
| `published_at` | `TIMESTAMPTZ` | Nul tant que non publié | Renseigné après la confirmation du broker |

Un index partiel sur `id` où `published_at IS NULL` garde la lecture du relais rapide même quand la table grossit. **Cycle de vie** : les lignes publiées sont supprimées après `OUTBOX_RETENTION_DAYS` jours.

### audit\_log

Le journal immuable. Chaque ligne est une preuve : elle ne se modifie ni ne se supprime.

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire | Départage l'ordre de deux événements de même date |
| `event_id` | `VARCHAR(36)` | Non nul, unique | Anti-doublon par `ON CONFLICT DO NOTHING` |
| `occurred_at` | `TIMESTAMPTZ` | Non nul | Date de l'événement, venant de l'enveloppe |
| `recorded_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut | Date d'écriture. L'écart avec `occurred_at` mesure le retard de la file |
| `actor_type` | `VARCHAR(10)` | Non nul, `CHECK` sur `SERVICE`, `USER` |  |
| `actor` | `VARCHAR(100)` | Non nul | Un identifiant, jamais un nom ni un email |
| `action` | `VARCHAR(40)` | Non nul, `CHECK` sur les sept actions | Ajouter une action exige une migration (AUD-R12) |
| `transaction_id` | `VARCHAR(50)` | Peut être nul | Nul pour les actions qui ne concernent pas une transaction |
| `details_json` | `JSONB` | Non nul | Uniquement les champs de la liste blanche de l'action |

Index : sur `transaction_id`, sur `(action, occurred_at DESC)` et sur `occurred_at DESC`. **Protections** : déclencheur qui refuse `UPDATE`, `DELETE` et `TRUNCATE`, droits `SELECT` et `INSERT` seulement pour `audit_app`. **Cycle de vie** : aucune suppression, aucune purge. La rétention est hors périmètre et à noter comme limite.

### notifications

| Colonne | Type | Contraintes | Règle |
| --- | --- | --- | --- |
| `id` | `BIGSERIAL` | Clé primaire |  |
| `event_id` | `VARCHAR(36)` | Non nul, unique | Pour les alertes système, dérivé de l'empreinte et de la date de début de l'alerte |
| `type` | `VARCHAR(10)` | Non nul, `CHECK` sur `BLOCK`, `REVIEW`, `SYSTEM` |  |
| `transaction_id` | `VARCHAR(50)` | Peut être nul | Nul pour `SYSTEM` |
| `case_id` | `BIGINT` | Peut être nul | Renseigné pour `REVIEW`, sert au dashboard pour ouvrir le dossier |
| `message` | `VARCHAR(500)` | Non nul | Identifiants et motifs seulement. Affiché comme texte |
| `status` | `VARCHAR(10)` | Non nul, `PENDING` par défaut, `CHECK` sur `PENDING`, `SENT`, `FAILED` | État de livraison |
| `is_read` | `BOOLEAN` | Non nul, `FALSE` par défaut | Partagé par toute l'équipe. `READ` est un mot-clé SQL, d'où le nom |
| `created_at` | `TIMESTAMPTZ` | Non nul, `now()` par défaut |  |
| `sent_at` | `TIMESTAMPTZ` | Peut être nul | Renseigné au passage à `SENT` |

Index sur `(is_read, created_at DESC)` pour la liste des non-lues et le compteur, et sur `created_at DESC` pour la liste complète. **Cycle de vie** : les notifications lues de plus de `RETENTION_DAYS` jours sont supprimées ; les non-lues ne le sont jamais.

### Migrations Flyway

| Service | Migrations | Remarque |
| --- | --- | --- |
| `auth-service` | `V1__init.sql` (`users`, `refresh_tokens`), `V2__outbox.sql` | Les comptes initiaux ne sont **pas** dans une migration : ils viennent d'un runner |
| `customer-service` | `V1__init.sql`, `V2__outbox.sql`, `V100__seed.sql` (dossier séparé) | Le seed n'est activé que dans les environnements de démonstration |
| `audit-service` | `V1__init.sql` (table, index, déclencheurs), `V2__grants.sql` | Appliquées par le propriétaire dans un job. Le rôle `audit_app` est créé avant, par le script d'initialisation de PostgreSQL |
| `notification-service` | `V1__init.sql` |  |

Règle d'or : **une migration appliquée ne se modifie jamais.** Un changement passe par une nouvelle migration, et reste additif (ajouter une colonne, jamais renommer ni supprimer sans plan en deux temps).

### Sensibilité des données

| Donnée | Table | Niveau | Règle |
| --- | --- | --- | --- |
| Email | `users` | Personnelle | Jamais dans les logs, les événements ni l'audit |
| Hash du mot de passe | `users` | Secrète | Jamais renvoyé ni journalisé |
| Hash du refresh token | `refresh_tokens` | Secrète | Le token en clair n'existe pas en base |
| Nom du client | `customers` | Personnelle | Absent des événements, logs et audit |
| Détails des décisions | `audit_log` | Interne | Liste blanche, aucune feature de transaction |
| Message d'alerte | `notifications` | Interne | Identifiants et motifs seulement |

## 9. Exigences non fonctionnelles et traçabilité

Cette dernière section rassemble ce qui permet de **prouver** que la conception est respectée : les exigences non fonctionnelles de chaque service, les indicateurs à mesurer, et le lien entre chacune des 74 règles numérotées et un test.

### Exigences non fonctionnelles par service

| Service | Réplicas | Autoscaling | Dépend de | Panne qui n'a aucun effet sur lui | Lui, en panne, n'arrête pas |
| --- | --- | --- | --- | --- | --- |
| `api-gateway` | Au moins 2 | Oui, sur le CPU | Les services aval, pour router | `auth-service` : les tokens se vérifient hors ligne | Rien d'autre : sa panne coupe l'accès extérieur, d'où le `PodDisruptionBudget` |
| `auth-service` | Au moins 2 | Non | PostgreSQL | RabbitMQ : les événements s'accumulent dans l'outbox | Les utilisateurs déjà connectés, jusqu'à l'expiration de leur token |
| `customer-service` | Au moins 2 | Non | PostgreSQL | RabbitMQ, parce que sa readiness ne l'inclut pas | Les événements de décision attendent dans la file |
| `audit-service` | Au moins 2 | Non | PostgreSQL, RabbitMQ | Tous les autres services | Tout : il n'est jamais appelé de façon synchrone |
| `notification-service` | Au moins 2 | Non | PostgreSQL, RabbitMQ | Le serveur d'email | Tout : il n'est jamais appelé de façon synchrone |

La colonne « dépend de » liste les seules dépendances qui influencent la readiness. Les probes suivent les règles de la conception finale : la liveness ne contient aucune dépendance externe, et la readiness ne contient que ce qui est nécessaire pour servir une requête.

### Indicateurs à mesurer

Le sujet donne trois seuils : plus de 5 % d'erreurs, plus de 2 secondes de latence, plus de 80 % de CPU. Les autres objectifs chiffrés se **fixent après une mesure de référence**, pas avant : un chiffre inventé n'a aucune valeur. Le protocole : à la fin de la semaine 6, joue le profil k6 « normal » de la conception finale sur une machine connue, relève les percentiles, puis fixe l'objectif avec une marge.

| Indicateur | Où | Mesuré par | Objectif |
| --- | --- | --- | --- |
| Latence p50 et p95 de `GET /customers/{id}` via la Gateway | Chemin critique | k6 | À fixer après la mesure de référence |
| Latence p95 de `POST /auth/login` | Connexion | k6 | À fixer. Attendu plus élevé que les autres routes à cause de BCrypt |
| Taux d'erreurs `5xx` de la Gateway | Gateway | Prometheus | Moins de 5 % (sujet) |
| Latence p95 de la Gateway | Gateway | Prometheus | Moins de 2 s (sujet) |
| Retard de l'audit (`recorded_at` moins `occurred_at`) | `audit-service` | Métrique | À fixer après mesure |
| Taille de l'outbox non publiée | `auth`, `customer` | Jauge | Retombe à zéro quand le broker fonctionne |
| Messages en file d'échecs | Les trois consommateurs | RabbitMQ | Zéro en fonctionnement normal |
| Connexions utilisées contre `max_connections` | PostgreSQL | `postgres_exporter` | Moins de 80 % |

### 74 règles, un test chacune

Les sections 2 à 6 numérotent leurs règles de conception :

| Service | Règles | Nombre |
| --- | --- | --- |
| `api-gateway` | GW-R1 à GW-R16 | 16 |
| `auth-service` | AUTH-R1 à AUTH-R15 | 15 |
| `customer-service` | CUS-R1 à CUS-R15 | 15 |
| `audit-service` | AUD-R1 à AUD-R13 | 13 |
| `notification-service` | NOT-R1 à NOT-R15 | 15 |
| **Total** |  | **74** |

Une règle qui n'a pas de test est un souhait. Pour que ce lien soit vérifiable par une machine, **nomme chaque test avec l'identifiant de la règle** (par exemple `@DisplayName("AUTH-R7 : le rejeu révoque toute la série")`, ou une annotation `@Tag("AUTH-R7")`). Copie la liste des règles dans un fichier `docs/rules.md`, puis ajoute au pipeline cette vérification qui échoue si une règle n'apparaît dans aucun test :

```bash
#!/bin/bash
missing=0
for id in $(grep -ohE '(GW|AUTH|CUS|AUD|NOT)-R[0-9]+' docs/rules.md | sort -u); do
  if ! grep -rq "$id" --include='*Test*.java' .; then
    echo "Règle sans test : $id"
    missing=1
  fi
done
exit $missing
```

Au début, le script échouera pour presque toutes les règles : c'est normal, il sert de liste de ce qui reste à faire. Tu peux l'exécuter en mode information pendant les semaines 2 à 6, puis le rendre bloquant à partir de la semaine 7.

### Quel type de test pour quelle règle

| Type de test | Outil | Règles typiquement concernées |
| --- | --- | --- |
| **Unitaire**, sans Spring ni base | JUnit | Fonctions pures : `RiskLevelPolicy` (CUS-R10), `FieldWhitelist` (AUD-R4), `MessageFactory` (NOT-R10, NOT-R11), validation du `X-Trace-Id` (GW-R6), `TokenHasher` (AUTH-R5) |
| **Tranche web**, sans base réelle | `MockMvc`, `WebTestClient`, faux service aval | Sécurité et erreurs : GW-R1 à GW-R5, GW-R9 à GW-R12, AUTH-R10, CUS-R1, CUS-R2, NOT-R7 |
| **Intégration avec vraie base et vrai broker** | Testcontainers | Contraintes et consommateurs : AUTH-R2 à AUTH-R9, AUTH-R12, CUS-R4 à CUS-R9, CUS-R11 à CUS-R13, AUD-R1 à AUD-R3, AUD-R7 à AUD-R9, NOT-R2 à NOT-R5, NOT-R8, NOT-R9, NOT-R12 |
| **Bout en bout** sur le cluster ou Compose | Scripts avec attente | GW-R13 à GW-R16, CUS-R15, AUD-R13, NOT-R14, NOT-R15, et les scénarios de panne de la conception finale |

Trois tests valent une attention particulière, parce qu'ils démontrent des propriétés fortes : **le rejeu d'un refresh token** (AUTH-R7), **l'interdiction de modifier le journal** (AUD-R1, y compris par le propriétaire de la base) et **la lecture d'un client alors que RabbitMQ est arrêté** (CUS-R15).

### Définition de « terminé » pour la conception de chaque service

- [ ] Toutes les règles numérotées du service ont un test qui porte leur identifiant
- [ ] Le diagramme de classes du document correspond au code : une classe renommée ou supprimée est corrigée ici dans la même pull request
- [ ] L'OpenAPI générée correspond aux tables d'interfaces de ce document
- [ ] Les événements publiés et consommés correspondent aux exemples de `samples/events/`
- [ ] Les variables de configuration listées sont toutes documentées dans le `README.md` du service
- [ ] Les limites assumées du service sont écrites dans le rapport

### Points à confirmer

Ce document repose sur quatre hypothèses. Écris leur réponse à côté, puis reporte-les dans `CONTRATS.md` :

- [ ] **Le relais outbox** est écrit par la Personne A (lot L05), et tu l'intègres. Si A n'a pas fini en semaine 4, le plan de travail prévoit que B écrive une première version minimale
- [ ] **`fraud-common-web`** : A l'écrit, pour rééquilibrer la charge de ta partie
- [ ] **`fraud-test-support`** : A et toi acceptez ce troisième module
- [ ] **Durées de rétention** (`RETENTION_DAYS`, `OUTBOX_RETENTION_DAYS`, `PROCESSED_EVENTS_RETENTION_DAYS`) : à fixer ensemble, avec `PROCESSED_EVENTS_RETENTION_DAYS` supérieur à tout délai de rejeu

### Ce qu'il reste à écrire

La conception de ta partie est complète. Il reste le guide détaillé de la partie de A (le même niveau de détail pour `transaction-service`, `risk-management-service`, l'outbox et le simulateur), et les fichiers du dépôt qui matérialisent ce document : `CONTRATS.md`, `docs/rules.md`, les seize ADR et `samples/events/`.
