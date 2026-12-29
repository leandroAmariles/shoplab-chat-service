# shoplab-chat-service

Orquestador conversacional de **ShopLab Helpdesk** extraído del monolito en **LAB-59**.

## Responsabilidades
- Streaming SSE de respuestas (`POST /api/chat`) con citas RAG contra `retrieval-service` (LAB-129).
- Conversación de cortesía acotada (LAB-114) y memoria multi-turno en PostgreSQL (`chat.conversation_turn`, LAB-24).
- Valoración de respuestas y promoción a dataset golden (`PUT /api/chat/feedback/{turnId}`, `GET /api/chat/feedback`, `POST /api/chat/feedback/{turnId}/promote`, LAB-33).
- Instantánea de configuración del asistente (`GET /api/assistant/settings`) consumida por `eval` con contrato en `shoplab-contracts` y stubs Spring Cloud Contract.
- Gestión de prompts versionados (LAB-85) y trazas OTLP en Langfuse (LAB-64), y generación de modelos a través de LiteLLM (LAB-84).

## Persistencia: R2DBC y vuelta a JDBC (LAB-137, ADR-0041)

La memoria de conversación y el feedback se leen y escriben con R2DBC. JDBC se conserva como vuelta atrás mientras
conviven (se retira en LAB-142) y para Flyway, que migra al arrancar antes de la primera conexión reactiva.

| Variable | Para qué | Por defecto |
| --- | --- | --- |
| `SHOPLAB_PERSISTENCE_MODE` | adaptadores que se usan: `r2dbc` o `jdbc`; otro valor impide arrancar | `r2dbc` |
| `R2DBC_URL` | conexión reactiva | `r2dbc:postgresql://localhost:5432/chat` |
| `POSTGRES_URL` | conexión JDBC (Flyway y modo `jdbc`) | `jdbc:postgresql://localhost:5432/chat` |
| `POSTGRES_USER`, `POSTGRES_PASSWORD` | credenciales de las dos | `chat` |

- **Volver atrás**: `SHOPLAB_PERSISTENCE_MODE=jdbc` y reiniciar. No hay migraciones; las filas de un modo se leen
  igual en el otro. El modo activo se escribe en el log de arranque (`Persistence mode: ...`).
- **Readiness** (`/actuator/health/readiness`) depende de `R2DBC_URL` **en los dos modos** y no vigila el pool JDBC:
  en modo `jdbc` la URL reactiva también debe ser correcta.
- **Cancelación** (solo `r2dbc`): si el cliente corta mientras se lee el historial, se cancela la sentencia en
  PostgreSQL (`cancelRequest()`) y la conexión se descarta en vez de volver al pool. En `jdbc` la consulta termina.
- **Métricas**: cada consulta reactiva aparece como `r2dbc_query_seconds_*` (sin valores de parámetros) y el pool
  como `r2dbc_pool_*`. Las consultas no generan spans: las trazas de Langfuse no cambian.

## Verificación local
```bash
./mvnw -s .mvn/ci-settings.xml verify
```
