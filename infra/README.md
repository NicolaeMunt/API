# GameVault on AWS (setup B)

```
Client ─► API Gateway (HTTP API, throttling 20 r/s, burst 40)
            │ VPC Link (free)
            ▼
       Cloud Map  api.gamevault.internal (SRV → task IP:8080)
            │
            ▼
   ECS Fargate task, ARM64, 0.25 vCPU / 1 GB, public subnet
   (security group: 8080 from the VPC Link only)
            │ gateway VPC endpoint (free)
            ▼
       DynamoDB gamevault-games (on-demand)
```

No load balancer and no NAT gateway, so everything billed by the hour
belongs to the task. Scheduled scaling runs it 09:00–23:00
(Europe/Chisinau) and stops it at night. Expected cost is about
$8–10/month, so roughly $50–60 over 6 months.

| Folder | State | Contains |
|---|---|---|
| `bootstrap/` | local file | S3 state bucket, ECR repository, GitHub OIDC provider. Applied once, never destroyed |
| `.` (this folder) | S3 | VPC, DynamoDB, ECS, Cloud Map, API Gateway, IAM roles, schedule, budget |

## First deploy

Run from the repo root in WSL, logged in with `aws login` (region `eu-north-1`).

**1. Bootstrap (once):**

```bash
terraform -chdir=infra/bootstrap init
terraform -chdir=infra/bootstrap apply
terraform -chdir=infra/bootstrap output -raw backend_config > infra/backend.hcl
```

**2. Push the first image.** ECS needs an image before it can start a task:

```bash
REPO=$(terraform -chdir=infra/bootstrap output -raw ecr_repository_url)
TAG=$(git rev-parse --short=12 HEAD)
export DOCKER_CONFIG=$(mktemp -d); echo '{}' > "$DOCKER_CONFIG/config.json"   # see note
aws ecr get-login-password | docker login --username AWS --password-stdin "${REPO%%/*}"
docker buildx build --platform linux/arm64 --provenance=false -t "$REPO:$TAG" --push .
rm -rf "$DOCKER_CONFIG"; unset DOCKER_CONFIG
echo "$TAG"
```

The temporary `DOCKER_CONFIG` avoids `error saving credentials ... The stub
received bad data`: ECR's login token is too long for the Windows credential
store that Docker Desktop uses from WSL. `deploy/aws-deploy.sh` does the same.

**3. Main stack:**

```bash
cp infra/terraform.tfvars.example infra/terraform.tfvars
#   edit: alert_email, and image_tag = the tag printed above
terraform -chdir=infra init -backend-config=backend.hcl
terraform -chdir=infra plan
terraform -chdir=infra apply
```

**4. Check it:**

```bash
API=$(terraform -chdir=infra output -raw api_url)
curl -i "$API/whoami"
curl -s -X POST "$API/api/games" -H 'Content-Type: application/json' \
  -d '{"title":"Hollow Path","developer":"Moss Studio","genre":"ADVENTURE","releaseYear":2024}'
curl -s "$API/api/games"
aws logs tail /ecs/gamevault-api --follow
```

The first task takes 1–2 minutes to start and pass its health check.
Until then API Gateway answers `503`.

## Deploying new versions

**Automatically:** every push to `main` (i.e. every merged PR) that passes
`test` and `e2e` is deployed by the `deploy` job in
`.github/workflows/ci-pipeline.yaml`, followed by a read-only smoke test
against the live URL.

| GitHub repository secret | Value | Set with |
|---|---|---|
| `AWS_DEPLOY_ROLE_ARN` | output `github_deploy_role_arn` | `terraform -chdir=infra output -raw github_deploy_role_arn \| gh secret set AWS_DEPLOY_ROLE_ARN` |
| `API_URL` | output `api_url` | `terraform -chdir=infra output -raw api_url \| gh secret set API_URL` |

No AWS keys are stored anywhere. The job exchanges GitHub's OIDC token for
the `gamevault-github-deploy` role, which trusts only `refs/heads/main` of
this repository. That role may only push to the ECR repository and update
the one ECS service. The account id is masked in the (public) logs.

**By hand** (same script the job runs):

```bash
deploy/aws-deploy.sh             # build the current commit, push, roll out
deploy/aws-deploy.sh <old-tag>   # roll back to an image already in ECR
```

The script registers a new task definition revision with the new image and
updates the service. ECS starts the new task, waits for its health check,
then stops the old one. If the health check never passes, the circuit
breaker rolls back automatically, and the script (and the CI job) fails
with an error instead of reporting success.

A merge between 23:00 and 09:00 registers the new version, but the service
is scaled to 0. The new version starts at the next scheduled start, and the
job skips the smoke test with a notice.

## MCP endpoint

`<api_url>/mcp` serves the catalog as MCP tools (stateless Streamable HTTP,
read-only: `list_games`, `get_game`). Every request needs
`Authorization: Bearer <token>`; the app reads the token from SSM Parameter
Store into `MCP_TOKEN` at task start.

In a Claude custom connector (Customize → Connectors → Add custom
connector): URL `<api_url>/mcp`, sign-in method **API key**, the token as
the key. Not protocol 2026-07-28 (`MODERN`) yet: the connectors still speak
the older protocol and a `MODERN` server rejects them with `400`.

**Create the token once, before the first apply that includes it** (ECS
cannot start a task whose secret is missing). Created by hand so the value
stays out of the Terraform state:

```bash
aws ssm put-parameter --name /gamevault/mcp-token --type SecureString \
  --value "$(openssl rand -hex 32)"
```

Then `terraform -chdir=infra apply` and a deploy (push to `main`, or
`deploy/aws-deploy.sh`): see the first gotcha below for why apply alone does
not reach the running task.

| Task | Command |
|---|---|
| Read the token | `aws ssm get-parameter --name /gamevault/mcp-token --with-decryption --query Parameter.Value --output text` |
| Rotate it | `put-parameter` as above with `--overwrite`, then `aws ecs update-service --cluster gamevault --service gamevault-api --force-new-deployment` (a new task reads the new value) |
| Check it is closed | `curl -s -o /dev/null -w '%{http_code}' -X POST "$API/mcp"` → `401` |

## Day to day

| Task | Command |
|---|---|
| Start now (outside the schedule) | `aws application-autoscaling register-scalable-target --service-namespace ecs --scalable-dimension ecs:service:DesiredCount --resource-id service/gamevault/gamevault-api --min-capacity 1 --max-capacity 1` |
| Stop now | the same with `--min-capacity 0 --max-capacity 0` |
| Logs | `aws logs tail /ecs/gamevault-api --follow` (API Gateway: `/apigateway/gamevault`) |
| Status | `aws ecs describe-services --cluster gamevault --services gamevault-api --query 'services[0].{desired:desiredCount,running:runningCount,events:events[0:3].message}'` |
| Remove everything except bootstrap | `terraform -chdir=infra destroy` (**deletes the DynamoDB data**) |

The next scheduled start or stop overrides a manual start or stop.

## Gotchas

- **Changing task settings** (CPU, memory, env vars) in Terraform creates a
  new task definition revision, but the service ignores it on purpose (CI
  owns the image). Apply, then run `deploy/aws-deploy.sh <current-tag>` to
  roll the new settings out.
- **`terraform destroy` deletes the table and its data.** Export it first if
  you need it.
- **Budget alerts** go to `alert_email`. They count usage before credits, so
  they show what you'd pay without them.
- The task's public IP costs about $3.60/month while it runs. It's there
  only so the task can reach ECR and AWS APIs without a NAT gateway; the
  security group blocks all inbound traffic except from the VPC Link.
