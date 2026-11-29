# GameVault deployment

The API stores games in **DynamoDB**. The table design, indexes, consistency
rules and pagination contract are in [`docs/dynamodb-design.md`](../docs/dynamodb-design.md).

| Where | Database | How |
|---|---|---|
| Local development | DynamoDB Local (in memory) | [`local/docker-compose.yml`](local/docker-compose.yml) |
| Tests and CI | DynamoDB Local via Testcontainers | `./mvnw verify` |
| AWS | DynamoDB on-demand | [`infra/`](../infra/README.md) (Terraform) + [`aws-deploy.sh`](aws-deploy.sh): API Gateway → VPC Link → Cloud Map → ECS Fargate |

## Local development

```bash
docker compose -f deploy/local/docker-compose.yml up -d --build --wait
curl -s localhost:8080/whoami
curl -s -X POST localhost:8080/api/games -H 'Content-Type: application/json' \
  -d '{"title":"Hollow Path","developer":"Moss Studio","genre":"ADVENTURE","releaseYear":2024}'
curl -s 'localhost:8080/api/games?size=20'        # next page: &cursor=<nextCursor>
docker compose -f deploy/local/docker-compose.yml down
```

To run the API from the IDE, start only DynamoDB Local and pass two env vars:

```bash
docker compose -f deploy/local/docker-compose.yml up -d dynamodb
APP_DYNAMODB_ENDPOINT=http://localhost:8000 APP_DYNAMODB_CREATE_TABLE=true ./mvnw spring-boot:run
```

If port 8080 is taken: `GAMEVAULT_PORT=8088 docker compose -f deploy/local/docker-compose.yml up -d`.

## Configuration

| Env var | Default | Meaning |
|---|---|---|
| `APP_DYNAMODB_TABLE` | `gamevault-games` | table name |
| `AWS_REGION` | `eu-north-1` | set automatically on ECS |
| `APP_DYNAMODB_ENDPOINT` | (unset) | DynamoDB Local URL. When set, dummy credentials are used |
| `APP_DYNAMODB_CREATE_TABLE` | `false` | create the table on startup (local and tests only; Terraform owns it on AWS) |
| `APP_INSTANCE_ID` | `api-1` | returned in `X-Instance-Id` and `/whoami` |

On AWS no credentials are configured: the AWS SDK uses the ECS task role.

## Reverse proxy

[`nginx/gamevault`](nginx/gamevault) is the host nginx config for API
instances on `127.0.0.1:8080/8081`. On AWS, API Gateway takes its place
(throttling instead of `limit_req`).

## The earlier MongoDB replica-set setup

The one-MongoDB-per-API deployment (Compose generator, Kubernetes StatefulSet,
replica-set controller) was removed when the API moved to DynamoDB. It's in
git history, for example on branch `feature/db-per-api-replication` or at
commit `699ef7c`.
