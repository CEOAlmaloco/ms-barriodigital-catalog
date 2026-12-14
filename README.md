# ms-barriodigital-catalog

Catálogo de **tipos de trámite** (BarrioDigital).

Puerto: **8082**

## Base de datos: migraciones Flyway (EP3.5-06)

- Esquema propio `BD_CATALOG`: dueño `BD_CATALOG` (solo migra) y usuario de aplicación `BD_CATALOG_APP`. Los crea un ADMIN con `barriodigital-infra/db/create-users.sql`.
- Los SQL versionados están en `src/main/resources/db/migration` (`V1__baseline.sql` y `R__grants.sql`). Hibernate corre con `ddl-auto: ${JPA_DDL_AUTO:validate}`: valida, no crea ni cambia tablas.
- Cambio de esquema = nuevo `V<n>__descripcion.sql`; nunca se edita uno ya aplicado. Si se agrega una tabla, se agrega su `GRANT` en `R__grants.sql`.
- Aplicar: `barriodigital-infra/apps/secrets/migrate-db.sh` (lee los SQL del jar) o el contenedor `flyway/flyway` con `-placeholders.app_user=BD_CATALOG_APP`. Un entorno nuevo queda listo solo con las migraciones.
- Historial (conectado como dueño): `SELECT "installed_rank","version","description","success" FROM "flyway_schema_history" ORDER BY "installed_rank";`
- `ORACLE_SCHEMA` (por defecto `BD_CATALOG`) fija el esquema de la sesión (`ALTER SESSION SET CURRENT_SCHEMA`); `ORACLE_USER` es `BD_CATALOG_APP`.
- Requiere Oracle 23ai o superior. El job `migrations` de CI aplica las migraciones a un Oracle Free y corre `OracleSchemaValidationTest` (Hibernate `validate`); en local se omite sin `ORACLE_IT_URL`.

## Contratos

Contratos vigentes en `barriodigital-infra` ([índice](https://github.com/CEOAlmaloco/barriodigital-infra/blob/develop/docs/contratos/README.md)):

- [Tipos de trámite](https://github.com/CEOAlmaloco/barriodigital-infra/blob/develop/docs/contratos/catalog-tipos.md)
- [Cupos diarios](https://github.com/CEOAlmaloco/barriodigital-infra/blob/develop/docs/contratos/catalog-cupos.md)
- [Cupo nulo / día Chile](https://github.com/CEOAlmaloco/barriodigital-infra/blob/develop/docs/contratos/catalog-cupos-chile.md)

## Persistencia (EP1.5-09)

Oracle Autonomous, el mismo patrón que `ms-barriodigital-requests`: `.env` local, wallet fuera del repo, Hibernate con `ddl-auto: validate` (esquema por Flyway).

La tabla es `procedure_types`; la define `db/migration/V1__baseline.sql` (ver *Base de datos* abajo).

| Columna | Qué es |
|---|---|
| `value` | Código (`bache`, `alumbrado`, `basura`, `agua`, `ruido`, `otro`). Es la clave y no se cambia. |
| `label` | Texto visible. |
| `active` | Si el tipo se ofrece. El seed lo deja en true. |
| `daily_quota` | Cupo del día. Null es sin límite. El seed y el POST lo dejan en null. |
| `remaining_quota` | Cupo que queda. Null si no hay límite. |
| `quota_reset_date` | Día del contador, en America/Santiago. No sale en el JSON. |

Al arrancar, si falta una fila de esos seis códigos, se inserta. Si ya existe, no se toca.

`GET /api/catalog/procedures` lee `procedure_types` en cada llamada (EP1.5-10). No hay lista fija en el controlador: un tipo nuevo guardado en la tabla aparece en el siguiente GET sin reiniciar.

## Alta (EP1.5-11)

`POST /api/catalog/procedures` crea un tipo. Solo Admin: el header `X-User-Roles` tiene que traer `Admin` (lo pone el BFF después de validar el JWT). Otro rol, o sin header, responde **403**.

```json
{ "value": "semaforo", "label": "Semáforo en mal estado", "active": true }
```

`active` es opcional y vale `true` si se omite. `value` va en minúsculas, números, guion o guion bajo, hasta 40 caracteres. Si ese código ya está en la tabla, responde **409** y no modifica la fila. El alta es un insert: dos POST simultáneos con el mismo `value` no se pisan. `value` o `label` vacíos, o un `value` que no cumple el formato, responden **400**.

El cupo no se manda en este POST. La fila nace con `daily_quota` y `remaining_quota` en null: sin límite, hasta que el Admin lo ponga con el PUT. La respuesta es **201** con la misma forma que un ítem del GET.

## Edición (EP1.5-12)

`PUT /api/catalog/procedures/{value}` reemplaza etiqueta, activo y cupo. El código va en la URL y no se puede cambiar: si el cuerpo trae otro `value`, responde **400**. Solo Admin, con el mismo header `X-User-Roles`. Otro rol responde **403**. Si el código no está en la tabla, **404**.

```json
{ "label": "Semáforo intermitente", "active": false, "dailyQuota": 4 }
```

`label` y `active` son obligatorios. `dailyQuota` es opcional: si no viene, el tipo pasa a sin límite (`null`). Si viene, es un entero de 1 o más. Lo ya usado en el día se conserva cuando había límite: si el cupo nuevo no alcanza para eso, `remainingQuota` queda en 0. El frontend tiene que mandar siempre `dailyQuota` cuando quiere conservar el límite; si lo omite, lo saca. La respuesta es **200** con la misma forma que un ítem del GET.

## Cupo del día (EP1.5-16)

`dailyQuota` lo cambia el Admin con el PUT de arriba. Null es sin límite y `reserve` no descuenta ni responde 409. Si hay número, `remainingQuota` se repone solo: en el primer GET (o PUT) de un día nuevo, si `quota_reset_date` no es hoy en America/Santiago, pasa a valer `dailyQuota` y se guarda la fecha. Un segundo uso el mismo día no vuelve a llenar el cupo. No hay job ni consulta a requests.

El JSON de GET, POST y PUT trae `dailyQuota` y `remainingQuota`. `quotaResetDate` se queda en la tabla.

## Reservar y liberar (EP1.5-17)

El BFF llama estos dos POST. No llevan body y no miran `X-User-Roles`: catalog confía en la red interna.

```
POST /api/catalog/procedures/{value}/reserve
POST /api/catalog/procedures/{value}/release
```

`reserve` aplica el reset del día y después descuenta 1. Si después del reset no queda cupo, responde **409** y no deja el contador en negativo. Si `dailyQuota` es null (sin límite), responde **200** y no descuenta. `release` suma 1 sin pasar de `dailyQuota` (una compensación repetida no infla el cupo) y nunca responde 409; sin límite tampoco cambia el contador. Si el código no existe, **404**.

Los dos corren en una transacción con candado de escritura sobre la fila, así dos reservas a la vez no descuentan el mismo cupo. La respuesta **200** tiene la misma forma que un ítem del GET.

## Auditoría en audit.timeline (EP3-26 + EP3-68)

Tras un alta o edición exitosa, catalog escribe `procedure-type.created` o `procedure-type.updated` en `outbox_events` **en la misma transacción** del cambio. Un relay publica después a `audit.timeline` (`acks=all`, idempotencia). El JSON lleva `before`/`after` con `label`, `active`, `dailyQuota` y `slaBusinessDays`. El actor sale de `X-User-Id`, `X-User-Name` (URL-decoded), `X-User-Roles` y `X-Source-Ip`.

`reserve` y `release` **no se auditan**: son operaciones de alta frecuencia del flujo de admisión; el cambio de estado que las provoca ya queda en `requests.events`.

Si Kafka falla, el HTTP responde normal y los eventos quedan pendientes en el outbox hasta que el relay los publique en orden. Ya no hay cola en memoria ni el límite K2 de publicación directa. Catalog no declara `NewTopic` y `spring.kafka.admin.auto-create=false`. La tabla `outbox_events` la crea `V1__baseline.sql`.

Variable: `KAFKA_BOOTSTRAP_SERVERS` (local: `localhost:9092`). El health de Kafka está desactivado: Kafka caído no tumba el servicio.

## Arranque

1. Copiá `.env.example` a `.env` y completá Oracle (podés copiar los valores de requests).
2. El wallet queda **fuera** del repo.

```powershell
copy .env.example .env
.\mvnw.cmd spring-boot:run
```

En el log tiene que aparecer `Oracle OK: pool conectado` y `Catalogo: seed de tipos de tramite`.

```powershell
curl http://localhost:8082/actuator/health
```

Si la tabla ya existía con `daily_quota` y `remaining_quota` en NOT NULL, Hibernate no se los saca. Hay que correrlo una vez en Oracle:

```sql
ALTER TABLE procedure_types MODIFY (daily_quota NULL);
ALTER TABLE procedure_types MODIFY (remaining_quota NULL);
```

Las filas que el seed viejo dejó en 10 siguen en 10. Un tipo nuevo, o un PUT sin `dailyQuota`, queda sin límite.

Las columnas de cupo ya nacen NULLABLE en `V1__baseline.sql` (`allow-unlimited-quota.sql` quedó absorbido).

Los errores de persistencia devuelven un 500 genérico; el detalle de Oracle/Hibernate se registra únicamente en el servidor. Los errores de negocio 400/403/404/409 conservan sus mensajes controlados. La respuesta de error predeterminada no incluye mensajes internos, stack traces, excepciones ni errores de binding.

```sql
SELECT value, label, active, daily_quota, remaining_quota, quota_reset_date
FROM procedure_types
ORDER BY value;
```

## Docker

Catalog se levanta solo, sin el BFF ni requests. Puerto **8082**. La imagen no lleva el wallet ni el `.env`: el wallet entra como volumen de solo lectura y Oracle llega por variables. `.dockerignore` deja fuera `target/`, `.env` y el wallet, así que tampoco entran en el contexto de build.

| Variable | Dentro del contenedor |
|---|---|
| `ORACLE_URL` | `jdbc:oracle:thin:@<alias>?TNS_ADMIN=/wallet` |
| `ORACLE_USER` | Usuario de la aplicación |
| `ORACLE_PASSWORD` | Contraseña de ese usuario |
| `ORACLE_WALLET_DIR` | `/wallet` |
| `KAFKA_BOOTSTRAP_SERVERS` | Brokers de Kafka (audit.timeline) |

El `<alias>` tiene que existir en el `tnsnames.ora` del wallet. La carpeta del host es la misma que usa el arranque con Maven, y queda fuera del repo.

```powershell
docker build -t bd-catalog .

docker run --rm -p 8082:8082 `
  -e ORACLE_URL="jdbc:oracle:thin:@barriodig_low?TNS_ADMIN=/wallet" `
  -e ORACLE_USER=barriodigital `
  -e ORACLE_PASSWORD=******** `
  -e ORACLE_WALLET_DIR=/wallet `
  -e KAFKA_BOOTSTRAP_SERVERS=host.docker.internal:9092 `
  -v "C:/ruta/a/Wallet_BARRIODIG:/wallet:ro" `
  bd-catalog
```

`GET http://localhost:8082/actuator/health` responde `{"status":"UP"}` cuando Oracle conectó. Si el wallet o las credenciales fallan, el estado no queda UP.

## Git

`.gitignore` cubre `target/`, `.env` y el wallet. Los secretos solo van en `.env`.

## Contratos verificables

- `contracts/openapi.json`: contrato HTTP del servicio, generado desde los controladores. `OpenApiContractTest` falla si una ruta, un parámetro o un cuerpo cambia sin actualizarlo. Para regenerarlo después de revisar el cambio: `./mvnw test -Dtest=OpenApiContractTest -Dopenapi.update=true`.
- `contracts/events/`: JSON Schema de cada `eventType` que el servicio publica en `audit.timeline`, con su versión en el nombre del archivo. `EventSchemaContractTest` valida contra ellos el JSON real del evento. Un cambio de campos obliga a actualizar el esquema y a decidir si sube `schemaVersion` (`kafka-topicos.md`, sección 11).
- La CI corre las pruebas, busca secretos en los commits nuevos con gitleaks y escanea la imagen con Trivy. Falla si el cambio agrega una vulnerabilidad crítica que la rama destino no tenía; las existentes quedan en el resumen del job.

## Identidad firmada entre servicios (EP3.5-07)

Todo, salvo `/actuator/health`, exige `Authorization: Bearer` emitido por el BFF con audiencia `:` (`ServiceIdentityFilter`). Sin token válido responde 401 y no se lee ningún `X-User-*`; con token válido esos headers salen del claim, no de la red. Un token emitido para otro servicio no sirve. Las claves se leen de `BFF_JWKS_URL` (por defecto `http://bff:8080/internal/jwks.json`) y se refrescan al ver un `kid` nuevo, así una rotación no corta el servicio. Solo local: `EDGE_IDENTITY_REQUIRED=false`.
